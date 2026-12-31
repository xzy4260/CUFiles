package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.1.24 t3 用户第 ③ 条：**`/sdcard` 逻辑路径**的验收测试。
 *
 * ## 用户原话（本文件每一组断言都对应它的一句）
 *
 * > 「『内部存储』**只用于表示** /storage/emulated/0 这个路径节点。**从 /sdcard 进入，
 * > 就显示 /sdcard 这条逻辑路径**，不因它与内部存储指向同一位置而改名。」
 *
 * > 「**从 /sdcard/Download 点"上一级"到 /sdcard，再点到 /，不能跳到 /storage/emulated**」
 *
 * > 「**区分"逻辑上一级"和"按浏览历史返回"**」
 *
 * > 「展示、面包屑、导航**保留用户进入的路径**；**权限判断、防循环、同一文件判断
 * > 仍可用解析后的真实身份**」
 *
 * ## 两组口径必须**同时**成立（这是本文件的结构）
 *
 * | 组 | 口径 | 断言什么 |
 * |---|---|---|
 * | A | **逻辑路径**（展示 / 面包屑 / 上一级） | 保留 `/sdcard`，不改名 |
 * | B | **解析后的真实身份**（权限 / 防循环 / 同一文件） | `LocalPath.of("/sdcard") == LocalPath.of("/storage/emulated/0")` **仍然是 true** |
 *
 * B 组是**反向断言**：若哪天有人为了修 A 而把 `LocalPath` 的 `equals` 改掉
 * （那是"更漂亮"的改法，也是最危险的），B 组会红 —— 因为同目录不重复入栈、
 * 按位置取列表内容、按位置找面包屑高亮段全部依赖它。
 */
class LogicalPathTest {

    private val home = FileLocation.LocalPath(Paths.PRIMARY_STORAGE)
    private val sdcard = FileLocation.LocalPath.of(LogicalPath.SDCARD)
    private val download = FileLocation.LocalPath.of("/sdcard/Download")

    // ══════════════════════════════════════════════════════ A 组：逻辑路径

    /**
     * 词法规整：去掉多余 `/`、`.`、`..`，但**不展开别名**。
     *
     * 这一条是整个口径的地基 —— 若这里就开始 `Paths.normalize`，后面全都是规范路径。
     */
    @Test
    fun `lexical normalize keeps aliases but removes redundant segments`() {
        assertEquals("/sdcard", LogicalPath.lexicalNormalize("/sdcard"))
        assertEquals("/sdcard/Download", LogicalPath.lexicalNormalize("/sdcard//Download/./"))
        assertEquals("/sdcard", LogicalPath.lexicalNormalize("/sdcard/Download/.."))
        assertEquals("/", LogicalPath.lexicalNormalize("/sdcard/.."))
        assertEquals("/storage/self/primary/x", LogicalPath.lexicalNormalize("/storage/self/primary/x"))
        // 对照：`Paths.normalize` 会把同一条输入展开成本地别名。
        assertEquals("/storage/emulated/0/Download", Paths.normalize("/sdcard/Download"))
    }

    @Test
    fun `alias roots are matched by path segment not by string prefix`() {
        assertTrue(LogicalPath.isAliasRooted("/sdcard"))
        assertTrue(LogicalPath.isAliasRooted("/sdcard/Download"))
        assertTrue(LogicalPath.isAliasRooted("/storage/self/primary"))
        assertTrue(LogicalPath.isAliasRooted("/storage/self/primary/DCIM"))
        // 按**段**比较：`/sdcardx` 不是 `/sdcard` 的子树。
        assertFalse("`/sdcardx` 不能算别名子树", LogicalPath.isAliasRooted("/sdcardx"))
        assertFalse(LogicalPath.isAliasRooted("/storage/emulated/0"))
        assertEquals(LogicalPath.SDCARD, LogicalPath.aliasRootOf("/sdcard/Download"))
        assertNull(LogicalPath.aliasRootOf("/storage/emulated/0/Download"))
    }

    /**
     * **用户给的验收例**：`/sdcard/Download → /sdcard → /`（**不得**出现 `/storage/emulated`）。
     *
     * 这是整个任务的第一判据，因此单独一条、逐级断言。
     */
    @Test
    fun `logical parent walks sdcard download to sdcard to root`() {
        assertEquals("/sdcard", LogicalPath.lexicalParentOrNull("/sdcard/Download"))
        assertEquals("/", LogicalPath.lexicalParentOrNull("/sdcard"))
        assertNull("`/` 没有上级", LogicalPath.lexicalParentOrNull("/"))
        // 对照：规范口径下 `/sdcard` 的上级是 `/storage/emulated` —— 正是用户禁的那一跳。
        assertEquals("/storage/emulated", Paths.parentOrNull("/sdcard"))
    }

    /**
     * 投影：把规范身份映射回用户那条路径。
     *
     * 这是"进入 `/sdcard` 后点进 `Download`"那一步 —— 仓库层给的子项路径是规范的，
     * 不投影就会把用户刚进来的 `/sdcard` 丢掉。
     */
    @Test
    fun `project maps canonical children back onto the logical prefix`() {
        assertEquals("/sdcard/Download", LogicalPath.project("/sdcard", "/storage/emulated/0/Download"))
        assertEquals("/sdcard", LogicalPath.project("/sdcard", "/storage/emulated/0"))
        // 前缀自身不是别名 ⇒ 不投影，原样返回。
        assertEquals("/storage/emulated/0/DCIM", LogicalPath.project("/storage/emulated/0", "/storage/emulated/0/DCIM"))
        // 已在别名里 ⇒ 幂等。
        assertEquals("/sdcard/Download", LogicalPath.project("/sdcard", "/sdcard/Download"))
    }

    /**
     * **不在别名子树里就不投影** —— 否则会伪造出 `/sdcard/storage` 这种怪路径。
     *
     * 用户从 `/sdcard` 退到 `/storage/emulated` 时，逻辑前缀必须作废。
     */
    @Test
    fun `project refuses to fake a path outside the alias subtree`() {
        assertEquals("/storage/emulated", LogicalPath.project("/sdcard", "/storage/emulated"))
        assertEquals("/", LogicalPath.project("/sdcard", "/"))
        // ⚠️ 卷根本身（`/storage/emulated/0`）**在**别名子树里 ⇒ 投影回 `/sdcard`。
        // 这正是用户要的："我从 /sdcard 进来的，看到的就是 /sdcard"，
        // 哪怕它与「内部存储」是同一个物理目录。
        assertEquals("/sdcard", LogicalPath.project("/sdcard", "/storage/emulated/0"))
        assertFalse(LogicalPath.keepsPrefix("/sdcard", "/storage/emulated"))
        assertFalse(LogicalPath.keepsPrefix("/sdcard", "/"))
        assertTrue(LogicalPath.keepsPrefix("/sdcard", "/storage/emulated/0/Download"))
        assertTrue(LogicalPath.keepsPrefix("/sdcard", "/storage/emulated/0"))
    }

    /** 前缀与真实身份必须指同一个目录，否则"按逻辑算父级"不安全。 */
    @Test
    fun `same target compares resolved identity not raw text`() {
        assertTrue(LogicalPath.sameTarget("/sdcard", home))
        assertTrue(LogicalPath.sameTarget("/sdcard/Download", download))
        // `/sdcard` 与 `/sdcard/Download` **不是**同一个目录 —— 闸门要能分辨。
        assertFalse(LogicalPath.sameTarget("/sdcard", download))
        assertFalse(LogicalPath.sameTarget("/storage/emulated/0/DCIM", download))
        // 非本地路径没有"真实身份"这个概念 ⇒ 安全侧返回 false。
        assertFalse(LogicalPath.sameTarget("/sdcard", FileLocation.SafUri("content://t/1", "doc-1")))
    }

    // ══════════════════════════════════ B 组：真实身份口径**不许**被改掉

    /**
     * **反向断言**：`LocalPath` 的 `equals` 必须仍然按规范路径比较。
     *
     * 这是"权限判断、防循环、同一文件判断仍可用解析后的真实身份"（用户原话）在
     * 类型层面的体现。若有人为了修 `/sdcard` 的显示而让它保留别名，这条会红。
     */
    @Test
    fun `local path identity still canonicalizes aliases`() {
        assertEquals(home, sdcard)
        assertEquals(FileLocation.LocalPath("/storage/emulated/0/Download"), download)
        assertEquals(download, FileLocation.LocalPath.of("/storage/self/primary/Download"))
        // 哈希也要一致（`Set` / `Map` 去重依赖它）。
        assertEquals(home.hashCode(), sdcard.hashCode())
        assertEquals(1, setOf(home, sdcard, FileLocation.LocalPath("/storage/emulated/0")).size)
    }

    // ══════════════════════════════════════════════════ 栈：逻辑路径随历史走

    /**
     * 进别名目录 → 逐级「上一级」：**显示路径**与**真实位置**各自正确。
     *
     * 这就是用户验收例在导航层的样子。
     */
    @Test
    fun `goUp from the sdcard alias walks the logical parent chain`() {
        val nav = DualPaneNavigator(leftInitial = download, rightInitial = home)
        // 进入时就把逻辑路径登记上（模拟 BrowserState 的投影结果）。
        nav.navigateTo(Slot.LEFT, download, "/sdcard/Download")

        val steps = mutableListOf<String>()
        val logicals = mutableListOf<String?>()
        while (nav.canGoUp(Slot.LEFT)) {
            assertTrue(nav.goUp(Slot.LEFT))
            steps += (nav.current(Slot.LEFT) as FileLocation.LocalPath).path
            logicals += nav.logicalOf(Slot.LEFT)
        }

        // 真实位置：`/sdcard` 规范化后 = 卷根 ⇒ 再上一级是 `/`。
        assertEquals(listOf("/storage/emulated/0", "/"), steps)
        // 显示路径：`/sdcard` → 然后退到 `/` 时前缀作废（按规范显示「设备根目录」）。
        assertEquals(listOf("/sdcard", null), logicals)
        // 关键：**全程没有出现 `/storage/emulated`** —— 用户给的判据。
        assertFalse(
            "上一级不得跳到 /storage/emulated（用户验收例）",
            steps.any { it == "/storage/emulated" },
        )
        assertFalse(nav.canGoUp(Slot.LEFT))
    }

    /**
     * **「逻辑上一级」≠「按浏览历史返回」**（用户第 ③ 条要求"区分"）。
     *
     * 场景：用户在 `/sdcard/Download` 里进过 `DCIM`，再按"按历史返回"回 `Download`。
     * 之后按「上一级」应当去 `/sdcard`（层级），**不是**再回 `DCIM`（历史）。
     */
    @Test
    fun `goUp is hierarchy and back is history`() {
        val nav = DualPaneNavigator(leftInitial = download, rightInitial = home)
        nav.navigateTo(Slot.LEFT, download, "/sdcard/Download")
        val dcim = FileLocation.LocalPath.of("/sdcard/Download/DCIM")
        assertTrue(nav.navigateTo(Slot.LEFT, dcim, "/sdcard/Download/DCIM"))

        // 历史返回：回到 Download。
        assertTrue(nav.back(Slot.LEFT))
        assertEquals(download, nav.current(Slot.LEFT))
        assertEquals("/sdcard/Download", nav.logicalOf(Slot.LEFT))

        // 逻辑上一级：去 `/sdcard`（而不是历史里的 DCIM）。
        assertTrue(nav.goUp(Slot.LEFT))
        assertEquals(sdcard, nav.current(Slot.LEFT))
        assertEquals("/sdcard", nav.logicalOf(Slot.LEFT))

        // 「上一级」是**新导航**，因此它清空了 forward（`navigateTo` 的既有契约：
        // 新分支覆盖了未来）。所以此刻前进不动 —— 这与"逻辑路径"无关，是 1.4.0
        // 就定下的历史语义，本版一个字都没改。
        assertFalse(
            "goUp 是新导航 ⇒ forward 必须被清空（既有契约，本版未改）",
            nav.forward(Slot.LEFT),
        )
        assertEquals(sdcard, nav.current(Slot.LEFT))
    }

    /** 逻辑路径必须**随历史一起搬**：回退 / 前进后显示路径与位置逐项对齐。 */
    @Test
    fun `logical path travels with the history stacks`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home)
        nav.navigateTo(Slot.LEFT, download, "/sdcard/Download")
        nav.navigateTo(Slot.LEFT, home, null)   // 例如点面包屑回到「内部存储」

        assertEquals(null, nav.logicalOf(Slot.LEFT))
        assertTrue(nav.back(Slot.LEFT))
        assertEquals(download, nav.current(Slot.LEFT))
        assertEquals("/sdcard/Download", nav.logicalOf(Slot.LEFT))
        assertTrue(nav.back(Slot.LEFT))
        assertEquals(home, nav.current(Slot.LEFT))
        assertEquals(null, nav.logicalOf(Slot.LEFT))
    }

    /** 快照往返：逻辑路径（含各站）不能丢 —— 否则进设置页再返回就退回规范显示。 */
    @Test
    fun `snapshot round trips logical paths`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home)
        nav.navigateTo(Slot.LEFT, download, "/sdcard/Download")

        val snapshot = nav.snapshot()
        assertEquals("/sdcard/Download", snapshot.left.logical)

        val restored = DualPaneNavigator(leftInitial = home, rightInitial = home)
        restored.restore(snapshot)
        assertEquals("/sdcard/Download", restored.logicalOf(Slot.LEFT))

        assertTrue(restored.back(Slot.LEFT))
        assertEquals(home, restored.current(Slot.LEFT))
        assertNull(restored.logicalOf(Slot.LEFT))
    }

    /** 旧快照（没有逻辑路径字段）恢复后按规范路径展示 —— 向后兼容，不得崩。 */
    @Test
    fun `legacy snapshot without logical paths still restores`() {
        val legacy = DualPaneSnapshot(
            activePane = Slot.LEFT,
            left = NavigationSnapshot(current = download, backEntries = listOf(home)),
            right = NavigationSnapshot(current = home),
        )
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home)
        nav.restore(legacy)
        assertEquals(download, nav.current(Slot.LEFT))
        assertNull("旧存档没有逻辑路径 ⇒ 按规范路径展示", nav.logicalOf(Slot.LEFT))
        assertTrue(nav.back(Slot.LEFT))
        assertEquals(home, nav.current(Slot.LEFT))
    }

    /** 归一化坐标：`sync` 把源栏的**显示路径**一起搬过去。 */
    @Test
    fun `sync carries the source logical path to the other pane`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home, activePane = Slot.LEFT)
        nav.navigateTo(Slot.LEFT, download, "/sdcard/Download")
        assertTrue(nav.syncFromActiveToOther())
        assertEquals(download, nav.current(Slot.RIGHT))
        assertEquals("/sdcard/Download", nav.logicalOf(Slot.RIGHT))
    }

    // ══════════════════════════════════════════════════ 面包屑：显示用户那条路径

    /**
     * **从 `/sdcard` 进来的那一栏，面包屑显示 `/sdcard` 而不是「内部存储」**。
     *
     * 用户原话的后半句：「『内部存储』**只用于表示** /storage/emulated/0 这个节点」——
     * 反过来，`/sdcard` 这个节点就该显示成 `/sdcard`。
     */
    @Test
    fun `breadcrumb shows the logical alias instead of the friendly name`() {
        val viaAlias = PathBreadcrumb.split(download, "/sdcard/Download")
        assertEquals(listOf("/sdcard", "Download"), viaAlias.map { it.name })
        // 每段都带逻辑前缀，点面包屑不会把用户送回规范路径。
        assertEquals(listOf("/sdcard", "/sdcard/Download"), viaAlias.map { it.logical })
        // 点「/sdcard」段导航到的**真实位置**仍是卷根。
        assertEquals(home, viaAlias[0].location)

        // 对照：不带逻辑路径（绝大多数调用）⇒ 仍是「内部存储」，1.4.0 的口径一个字没改。
        val canonical = PathBreadcrumb.split(download)
        assertEquals(listOf(PathBreadcrumb.ROOT_NAME, "Download"), canonical.map { it.name })
    }

    /** `/sdcard` 自身作为一层：一段 `/sdcard`，不是「内部存储」。 */
    @Test
    fun `breadcrumb at the alias root is a single sdcard segment`() {
        val segments = PathBreadcrumb.split(home, "/sdcard")
        assertEquals(1, segments.size)
        assertEquals("/sdcard", segments[0].name)
        assertEquals("/sdcard", segments[0].logical)
        assertEquals(home, segments[0].location)

        // 规范路径那一档仍然是「内部存储」（用户同一条需求的前半句）。
        assertEquals(PathBreadcrumb.ROOT_NAME, PathBreadcrumb.split(home)[0].name)
    }

    /** `BreadcrumbTrail` 把逻辑路径一路传下去。 */
    @Test
    fun `breadcrumb trail keeps the logical path`() {
        val view = BreadcrumbTrail.build(download, pinned = null, logical = "/sdcard/Download")
        assertEquals(listOf("/sdcard", "Download"), view.segments.map { it.name })
        assertEquals(1, view.highlightIndex)
    }
}
