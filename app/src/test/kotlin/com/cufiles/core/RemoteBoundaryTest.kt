package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.1.24 t8 用户第 ③ 条：**网络存储的"上一级"边界** —— 验收测试。
 *
 * ## 用户原话（每一组断言都对着它一句）
 *
 * > 「边界是该连接**实际对用户开放的远端根**，不一定是字符串 `/`。例如配置只开放某个
 * > 共享目录或路径前缀，**该位置就是这次浏览的根**。从后台恢复到子目录时，
 * > **也不能误把该子目录重新当成根**。」
 *
 * ## 这个文件在守什么（三件事，缺一件就不算过）
 *
 * | # | 断言 | 防的是 |
 * |---|---|---|
 * | A | 到根 ⇒ `isAtRoot=true` ⇒ `parentOf=null` | 远端根上还能"上一级"，跳到服务端的 `/`（越界） |
 * | B | **无 resolver / resolver 返回 null ⇒ 与改前逐位相同** | 把本地路径的"上一级"也弄灰了（1.4.0 用户明确要求内部存储**能**继续往上） |
 * | C | 父级**永不跨过根** | 根是 `/share`、位置在 `/share` 的兄弟路径时算出根之上的父级 |
 *
 * ## ⚠️ B 组是本轮的**零行为变化守门**（队长明确要求）
 *
 * `RemoteBoundary` 只有一个入口参数 `resolver`，默认 [RemoteBoundary.UNBOUNDED]。
 * 因此"没有远端会话"的所有路径（全部本地路径、全部既有单测、`@Preview`）
 * 走的都是**同一个分支** —— 这不是靠测试保证，是**结构上**保证的。
 * 但结构保证也需要一条测试来钉住，否则将来有人改默认值就没人知道。
 */
class RemoteBoundaryTest {

    /** 一条"实际开放根 = /share"的会话（模拟 SMB 共享或 `rootDir=/share` 的 FTP）。 */
    private val shareRoot: RemoteBoundary.RootResolver = RemoteBoundary.RootResolver { location ->
        if (location is FileLocation.RemotePath) "/share" else null
    }

    /** 一条 chroot 到服务器 `/` 的会话（vsftpd `chroot_local_user` 的典型结果）。 */
    private val fsRoot: RemoteBoundary.RootResolver = RemoteBoundary.RootResolver { location ->
        if (location is FileLocation.RemotePath) "/" else null
    }

    /**
     * 测试用的远端位置。
     *
     * ⚠️ **`configId` 默认非空是刻意的**（`remote-engineer` 抓到的脚手架缺陷）：
     *
     * 「断言某字段被**传播**」的测试，必须让该字段在**输入**上非空 ——
     * 否则它测的是"null 传 null"，而那是**永远正确**的。
     *
     * 更糟的是反过来：实现写成 `configId = parent.configId`（正确），
     * 而输入是 null ⇒ 输出 null ⇒ **测试红，但实现是对的**。
     * 这类红最容易被误判成"实现有问题" —— 我第一版就是 `remote(path)` 只有两参，
     * 于是三条"configId 必须还在"的测试全红，而三处实现都已补好。
     *
     * 需要测"没有 configId"的用例（例如"保守不回落"）**显式传 `null`**。
     */
    private fun remote(path: String, configId: String? = "config-a") =
        FileLocation.RemotePath(GrantMethod.NATIVE, path, configId)
    private fun local(path: String) = FileLocation.LocalPath.of(path)

    // ═══════════════════════════════════════ A 组：到根即到顶

    /**
     * **用户给的核心场景**：根是 `/share`（不是 `/`），到根就必须到顶。
     *
     * 改前 `parentLocation` 用纯词法父目录 ⇒ `/share` 的父级是 `/` ⇒ 越界到服务端根。
     */
    @Test
    fun `remote root is the top even when it is not slash`() {
        assertTrue("在 /share 上就是到根", RemoteBoundary.isAtRoot(remote("/share"), shareRoot))
        assertNull(
            "到根时 parentOf 必须返回 null（= 到顶，不是返回根自己）",
            RemoteBoundary.parentOf(remote("/share"), shareRoot),
        )
        // 对照：改前的词法父级会算出 `/` —— 那正是用户禁的越界。
        assertEquals("/", PathBreadcrumb.normalizeRemotePath("/").also { })
    }

    /** 子目录**必须**能正常逐级向上，且逐级都到 `/share` 为止。 */
    @Test
    fun `subdirectories can walk up step by step until the remote root`() {
        assertEquals("/share/sub", RemoteBoundary.parentOf(remote("/share/sub/x"), shareRoot))
        assertEquals("/share", RemoteBoundary.parentOf(remote("/share/sub"), shareRoot))
        assertNull("到了 /share 就停", RemoteBoundary.parentOf(remote("/share"), shareRoot))
        // 全程 isAtRoot 只在最后一层为 true
        assertFalse(RemoteBoundary.isAtRoot(remote("/share/sub"), shareRoot))
        assertFalse(RemoteBoundary.isAtRoot(remote("/share/sub/x"), shareRoot))
    }

    /** chroot 到服务器 `/` 的会话：根就是 `/`，到 `/` 到顶（与本地 `/` 语义一致，但**由会话给出**）。 */
    @Test
    fun `a session rooted at slash stops at slash`() {
        assertTrue(RemoteBoundary.isAtRoot(remote("/"), fsRoot))
        assertNull(RemoteBoundary.parentOf(remote("/"), fsRoot))
        assertEquals("/", RemoteBoundary.parentOf(remote("/sdcard"), fsRoot))
        assertTrue(RemoteBoundary.isAtRoot(remote("/"), fsRoot))
    }

    /**
     * **用户特别强调的那一句**：「从后台恢复到子目录时，也不能误把该子目录重新当成根」。
     *
     * 判据只能是"连接实际给的根"，**绝不能**是"当前 path"。这条用一个"根是 `/share`、
     * 当前在 `/share/sub`"的会话把两种口径分开：
     *
     * - 正确口径（本实现）：`/share/sub` **不是**根 ⇒ 能继续往上；
     * - 错误口径（把当前目录当根）：`/share/sub` 会被判成根 ⇒ **永远退不回 `/share`**。
     */
    @Test
    fun `restoring into a subdirectory does not turn that subdirectory into the root`() {
        assertFalse(
            "恢复到的子目录不是根 —— 否则用户再也退不回真正的根",
            RemoteBoundary.isAtRoot(remote("/share/sub"), shareRoot),
        )
        assertEquals(
            "从子目录能回到真正的根",
            "/share",
            RemoteBoundary.parentOf(remote("/share/sub"), shareRoot),
        )
    }

    // ══════════════ A′ 组：**成对判据**（置灰是"边界生效"而不是"一刀切置灰"）

    /**
     * **`fileops-engineer` 提的成对判据**：根 `/` ⇒ ↑ 置灰；子目录 `/photos` ⇒ ↑ **必须可用**。
     *
     * ## 为什么必须成对
     *
     * 只验"根上置灰"**证明不了边界生效** —— 一个"无脑全部置灰"的实现也能通过那一条。
     * 只有成对（根置灰 + 子目录可用）才证明**区分**成立。
     *
     * ## 它同时钉住一个容易写错的语义边界
     *
     * **「当前是根」与「父级是根」是两件事**：
     *
     * | 当前 | 期望 |
     * |---|---|
     * | `/`（当前**是**根） | `parentOf` = **null** ⇒ 置灰 |
     * | `/photos`（父级**是**根） | `parentOf` = **`/`** ⇒ 可用，按下去回到根 |
     *
     * 若把两者混成一个条件（例如"父级是根 ⇒ 到顶"），`/photos` 会被误置灰 ——
     * 用户就再也退回不去根了。
     */
    @Test
    fun `root is disabled while a subdirectory is still allowed to go up`() {
        // 会话根 = `/`（最常见的 chroot 结果）
        assertEquals("当前就在根 ⇒ 置灰（parentOf 为 null）", null, RemoteBoundary.parentOf(remote("/"), fsRoot))
        assertTrue(RemoteBoundary.isAtRoot(remote("/"), fsRoot))

        // 子目录 ⇒ **必须可用**，且目标是根
        assertFalse("`/photos` 不在根上 ⇒ 不能置灰", RemoteBoundary.isAtRoot(remote("/photos"), fsRoot))
        assertEquals("父级是根 ⇒ 返回根（不是 null）", "/", RemoteBoundary.parentOf(remote("/photos"), fsRoot))

        // 更深的层：逐级向上，每级都可用
        assertEquals("/a", RemoteBoundary.parentOf(remote("/a/b"), fsRoot))
        assertEquals("/", RemoteBoundary.parentOf(remote("/a"), fsRoot))
    }

    /**
     * **端到端**（走 navigator，不只是纯函数）：`/photos` 按 ↑ 回到 `/`，然后在 `/` 上置灰。
     *
     * 这条用真实 `DualPaneNavigator` + 注入 resolver 跑一遍 `canGoUp`/`goUp`，
     * 证明"同一条判据"在两个入口上给出一致结论 —— 而 B 档实机验收测的正是这两个方法。
     */
    @Test
    fun `navigator goes up from a subdirectory to the root then stops`() {
        val nav = DualPaneNavigator(
            leftInitial = remote("/photos"),
            rightInitial = remote("/photos"),
            remoteRootResolver = fsRoot,
        )
        assertTrue("`/photos` 上 ↑ 必须可用（成对判据的一半）", nav.canGoUp(Slot.LEFT))
        assertTrue(nav.goUp(Slot.LEFT))
        assertEquals("回到根", "/", (nav.current(Slot.LEFT) as FileLocation.RemotePath).path)

        assertFalse("到根后 ↑ 必须置灰（另一半）", nav.canGoUp(Slot.LEFT))
        assertFalse("到根后 goUp 必须拒绝", nav.goUp(Slot.LEFT))
        assertEquals(
            "拒绝时**位置不变**（不越界、不跳系统 `/`、不切存储类型）",
            "/",
            (nav.current(Slot.LEFT) as FileLocation.RemotePath).path,
        )
    }

    // ════════════════ E 组：`configId` 必须**沿传播路径**一直保留（t8 回归）

    /**
     * **按「上一级」之后 `configId` 必须还在**（这条钉的是 `parentLocation` 那一处）。
     *
     * ## 为什么这条必须存在（`acceptance-engineer` 实机抓到的 P0）
     *
     * 实测日志：
     * ```
     * [RemoteOpen] 打开成功…导航到 RemotePath(channel=NATIVE, path=/, configId=null)
     *                                                                  ↑ 入口就丢了
     * ```
     * 而即使入口补上，**只要用户按一次「上一级」或点一次面包屑，`configId` 又会丢** ——
     * 因为那两条路径各自 `RemotePath(channel, path)` 造了新实例、没带第三个参数。
     *
     * **后果不是"少个字段"**：`BrowserState.belongsTo` 用 `configId` 判"这一栏属于哪条配置"，
     * `null` ⇒ 恒 false ⇒ 断开时**两栏都不回落** ⇒ 栏位卡在已断开的会话上。
     *
     * ## 为什么测"goUp 之后"而不是只测"入口"
     *
     * 入口那一处由 `remoteRootLocation` 负责（`remote-engineer` 的文件）。
     * **本文件能守的是"传播不丢"** —— 而传播丢的地方正是 `parentLocation`。
     */
    @Test
    fun `navigating into a subdirectory keeps the configId`() {
        val nav = DualPaneNavigator(
            leftInitial = remote("/"),
            rightInitial = remote("/"),
            remoteRootResolver = fsRoot,
        )
        // ⚠️ 必须走 **`enterChild`**（= 用户点文件夹的真实路径），
        // 不能用 `navigateTo(slot, remote("/sub"))` —— 后者自己造一个新 `RemotePath`，
        // **绕过了被测代码**（`childLocation`），测试就失去了意义。
        // 我第一版正是这么写的，于是"实现已修好、测试仍红"。
        assertTrue(nav.enterChild(Slot.LEFT, "sub"))
        assertEquals(
            "进子目录后 configId 必须还在",
            "config-a",
            (nav.current(Slot.LEFT) as FileLocation.RemotePath).configId,
        )

        // 按「上一级」回根 —— **这正是 parentLocation 造新实例的地方**
        assertTrue(nav.canGoUp(Slot.LEFT))
        assertTrue(nav.goUp(Slot.LEFT))
        val after = nav.current(Slot.LEFT) as FileLocation.RemotePath
        assertEquals("上一级回到根", "/", after.path)
        assertEquals(
            "⚠️ 按一次「上一级」后 configId **不得丢** —— " +
                "丢了 ⇒ 断开花落不回落（实机 P0）",
            "config-a",
            after.configId,
        )
    }

    /**
     * 深层目录连按多次「上一级」—— 每一层都必须带 configId。
     *
     * 只测一层不足以发现"在某个特定分支丢"（例如根那一段走的是另一个 `if`）。
     */
    @Test
    fun `repeated goUp keeps the configId at every step`() {
        val nav = DualPaneNavigator(
            leftInitial = remote("/"),
            rightInitial = remote("/"),
            remoteRootResolver = fsRoot,
        )
        // 逐级 enterChild 进到 /a/b/c（都走 childLocation，这正是被测路径）
        assertTrue(nav.enterChild(Slot.LEFT, "a"))
        assertTrue(nav.enterChild(Slot.LEFT, "b"))
        assertTrue(nav.enterChild(Slot.LEFT, "c"))
        assertEquals("/a/b/c", (nav.current(Slot.LEFT) as FileLocation.RemotePath).path)
        var guard = 0
        while (nav.canGoUp(Slot.LEFT) && guard++ < 10) {
            assertTrue(nav.goUp(Slot.LEFT))
            assertEquals(
                "第 $guard 次「上一级」后 configId 丢了",
                "config-a",
                (nav.current(Slot.LEFT) as FileLocation.RemotePath).configId,
            )
        }
        assertEquals("最终应到根", "/", (nav.current(Slot.LEFT) as FileLocation.RemotePath).path)
    }

    /**
     * **面包屑**造出的每一段都必须带 configId（`PathBreadcrumb.splitRemote` 两处）。
     *
     * 面包屑是"点某一段就导航到那里"的入口 —— 它造的 `RemotePath` 丢 configId，
     * 用户点一次面包屑就会让断开花落失去判据。
     */
    @Test
    fun `breadcrumb navigation keeps the configId`() {
        // 分支 ①：根（`splitRemote` 的 `normalized == "/"` 那一支）
        val rootSegments = PathBreadcrumb.split(remote("/"))
        assertEquals(1, rootSegments.size)
        assertEquals(
            "面包屑的根段必须带 configId",
            "config-a",
            (rootSegments[0].location as FileLocation.RemotePath).configId,
        )

        // 分支 ②：逐段（`for` 循环那一支）
        val segments = PathBreadcrumb.split(remote("/a/b"))
        assertEquals(2, segments.size)
        segments.forEachIndexed { index, segment ->
            assertEquals(
                "面包屑第 ${index + 1} 段丢了 configId",
                "config-a",
                (segment.location as FileLocation.RemotePath).configId,
            )
        }
        // 且各段路径正确（确认我们改的是同一处、没有把 cursor 弄错）
        assertEquals("/a", (segments[0].location as FileLocation.RemotePath).path)
        assertEquals("/a/b", (segments[1].location as FileLocation.RemotePath).path)
    }

    // ═══════════════════════════════════ B 组：无边界信息 ⇒ 行为与改前逐位相同

    /**
     * **零行为变化守门**：没有 resolver（= 全部既有调用点）时，远端路径按**词法父级**走，
     * 与 1.4.0 起的口径逐位相同。
     *
     * `RemoteBoundary.UNBOUNDED` 是默认值 —— 这条断言钉住"默认不改变任何行为"。
     */
    @Test
    fun `without a resolver remote paths keep the legacy lexical parent`() {
        // 默认参数：UNBOUNDED ⇒ 没有边界 ⇒ 一切都是"不在根上"
        assertFalse(RemoteBoundary.isAtRoot(remote("/share")))
        assertFalse(RemoteBoundary.isAtRoot(remote("/")))
        // 词法父级与 PathBreadcrumb 的既有口径一致
        assertEquals("/share", RemoteBoundary.parentOf(remote("/share/sub")))
        assertEquals("/", RemoteBoundary.parentOf(remote("/share")))
        assertNull("`/` 没有上级（既有口径）", RemoteBoundary.parentOf(remote("/")))
    }

    /**
     * **本地路径一律无边界** —— 这是 resolver 契约的第一条，也是 1.4.0 用户要求的保护。
     *
     * 用户原话（1.4.0 第 ④ 条）：「位于内部存储时**仍可返回上一级，不要置灰**」。
     * 若 `RemoteBoundary` 对本地路径返回"到顶"，那个需求会被本轮的改动**反向打穿**。
     */
    @Test
    fun `local paths never get a remote boundary`() {
        listOf(
            "/storage/emulated/0",
            "/storage/emulated/0/Download",
            "/",
            "/system",
        ).forEach { path ->
            assertFalse(
                "本地 $path 不能有远端边界（1.4.0 要求内部存储仍可上一级）",
                RemoteBoundary.isAtRoot(local(path), shareRoot),
            )
            assertNull(
                "本地路径不走 RemoteBoundary.parentOf（父级由 navigator 的词法口径管）",
                RemoteBoundary.parentOf(local(path), shareRoot),
            )
        }
        // resolver 收到的也必须是本地路径 ⇒ 契约要求实现方返回 null
        val mustReturnNull = RemoteBoundary.RootResolver { location ->
            if (location is FileLocation.RemotePath) "/share" else null
        }
        assertNull(mustReturnNull.rootPathOf(local("/storage/emulated/0")))
        assertNull(mustReturnNull.rootPathOf(FileLocation.SafUri("content://t/1", "doc-1")))
    }

    /** SAF 没有层级概念 ⇒ 永远无边界、无父级。 */
    @Test
    fun `saf locations have no boundary and no parent`() {
        val saf = FileLocation.SafUri("content://tree/1", "doc-1")
        assertFalse(RemoteBoundary.isAtRoot(saf, shareRoot))
        assertNull(RemoteBoundary.parentOf(saf, shareRoot))
    }

    // ═══════════════════════════════════ C 组：父级永不跨过根

    /**
     * 父级**不得跨过根**：位置在根的兄弟子树时，宁可到顶也不许算出一个根之外的父级。
     *
     * 场景（真实存在）：会话根是 `/share`，而用户通过路径栏跳到了 `/other`。
     * 词法父级是 `/`，但那**在根之外** —— 此时"上一级"必须不可用，
     * 否则用户会从一条"只开放 /share"的连接里退到 `/`（越界）。
     */
    @Test
    fun `parent never crosses above the configured root`() {
        // `/other` 不在 `/share` 之下 ⇒ 到顶
        assertNull(
            "在根之外的路径上不允许再往上（否则越界到服务端根）",
            RemoteBoundary.parentOf(remote("/other"), shareRoot),
        )
        assertFalse(RemoteBoundary.isAtRoot(remote("/other"), shareRoot))
        // 而在根之内的兄弟目录仍可正常向上
        assertEquals("/share", RemoteBoundary.parentOf(remote("/share/a"), shareRoot))
    }

    /** 根与位置都做**远程口径**规整：尾斜杠 / 双斜杠 / 空串都要认成同一个。 */
    @Test
    fun `root and path are normalized with the remote rules`() {
        assertTrue(RemoteBoundary.isAtRoot(remote("/share/"), shareRoot))
        assertTrue(RemoteBoundary.isAtRoot(remote("//share"), shareRoot))
        assertTrue(RemoteBoundary.isAtRoot(remote("/share//"), shareRoot))
        // 根自身带尾斜杠的会话（个别服务器 pwd 会带）
        val rootWithSlash = RemoteBoundary.RootResolver { if (it is FileLocation.RemotePath) "/share/" else null }
        assertTrue(RemoteBoundary.isAtRoot(remote("/share"), rootWithSlash))
        assertNull(RemoteBoundary.parentOf(remote("/share"), rootWithSlash))
    }

    // ═══════════════════ D 组：`RemotePath` 带上 configId 后的身份语义

    /**
     * **`equals` 变严的证据**（0.1.24 t8 队长要求的那条）。
     *
     * ## 为什么这条必须有
     *
     * 给 `RemotePath` 加 `configId` 会**改变它的 `equals`**。而"跑绿了"**不能**证明
     * "没有依赖旧语义" —— 既有 33 处测试构造**全部不传 `configId`**（默认 `null`），
     * 于是 `null == null` 仍然成立、它们照旧绿。**那是"没受影响"，不是"变严被验证"。**
     *
     * 所以这里显式构造**同一个 path、不同 configId** 的两个位置，断言它们**不相等**。
     * 没有这条，"`equals` 变严"就只是一个**未被验证的声明**。
     *
     * ## 为什么"不相等"才是**对**的（不是改坏语义）
     *
     * 改前 `RemotePath(NATIVE, "/share")` 在两台**不同服务器**上是相等的 ——
     * 但它们是**两个不同物理目录**。那是**假相等**：信息不足时 `equals` 给出了 `true`。
     * 于是「断开配置 A 时让哪一栏回落」只能拿 `path` 比 ⇒ **两条配置同根时必然误伤另一栏**
     * （用户原话禁的就是这一条）。带上 `configId` 后它们不相等，`Set` / `Map` /
     * 导航栈去重才开始说真话。
     */
    @Test
    fun `two remote paths with the same path but different configs are not equal`() {
        val a = FileLocation.RemotePath(GrantMethod.NATIVE, "/share", "config-a")
        val b = FileLocation.RemotePath(GrantMethod.NATIVE, "/share", "config-b")
        assertNotEquals(
            "同一个 path、不同配置 ⇒ **不相等**（改前它们假相等，才会误伤另一栏）",
            a, b,
        )
        assertEquals(
            "同一配置、同一 path ⇒ 相等（栈去重 / Set 依赖它）",
            a, FileLocation.RemotePath(GrantMethod.NATIVE, "/share", "config-a"),
        )
        // hashCode 必须跟着变（`data class` 自动，但这条钉住"没有被手写覆盖"）
        assertNotEquals(
            "hashCode 必须随 configId 变化（否则 HashMap/HashSet 会串）",
            a.hashCode(), b.hashCode(),
        )
        assertEquals(a.hashCode(), FileLocation.RemotePath(GrantMethod.NATIVE, "/share", "config-a").hashCode())

        // 放进 Set：两个配置的同名根必须是**两项**
        val set = setOf(a, b, FileLocation.RemotePath(GrantMethod.NATIVE, "/share", "config-a"))
        assertEquals("Set 里应是 2 项（config-a 去重、config-b 独立）", 2, set.size)
    }

    /**
     * **零行为变化的反向证据**：不传 `configId` 时（既有 33 处构造点）语义与改前**逐位相同**。
     *
     * `configId` 的默认值是 `null`，因此 `null == null` 仍成立 —— 这条断言把
     * "默认值保持旧语义"这件事**钉成可执行的事实**，而不是注释里的承诺。
     */
    @Test
    fun `omitting configId keeps the legacy equality`() {
        val withoutId1 = FileLocation.RemotePath(GrantMethod.NATIVE, "/share")
        val withoutId2 = FileLocation.RemotePath(GrantMethod.NATIVE, "/share")
        assertEquals("默认 configId=null ⇒ 既有构造点语义不变", withoutId1, withoutId2)
        assertEquals(withoutId1.hashCode(), withoutId2.hashCode())
        // 而"有 id"与"无 id"是不同位置（不猜、不补默认）
        assertNotEquals(
            withoutId1,
            FileLocation.RemotePath(GrantMethod.NATIVE, "/share", "config-a"),
        )
    }

    /**
     * **按段比较**，不是字符串前缀：`/sharex` 不是 `/share` 的子树。
     *
     * 与 `BreadcrumbTrail.isPathPrefix` / `LogicalPath` 同一口径 —— 用 `startsWith` 会误判。
     */
    @Test
    fun `root containment compares by path segment not by string prefix`() {
        assertNull(
            "`/sharex` 不在 `/share` 之下 ⇒ 不允许向上越过根",
            RemoteBoundary.parentOf(remote("/sharex"), shareRoot),
        )
        assertEquals(
            "`/share/x` 在 `/share` 之下 ⇒ 正常向上",
            "/share",
            RemoteBoundary.parentOf(remote("/share/x"), shareRoot),
        )
    }
}
