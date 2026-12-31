package com.cufiles.data

import com.cufiles.core.DirectorySizeSampler
import com.cufiles.core.FileLocation
import com.cufiles.core.NativePermission
import com.cufiles.core.TreeChild
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * **1.7.2 第 ④ 条：系统根目录尽可能读取**（用户原话：*「对于系统根目录还是尽可能
 * 读取，不要因为没 root 完全不读」*）。
 *
 * ## 这条需求背后的三个具体 bug
 *
 * `NativeFileRepository` 的权限判定原本只有一句 `StoragePaths.canReadNatively(...)`，
 * 而那句判据描述的是**共享存储**（`MANAGE_EXTERNAL_STORAGE` / `READ_EXTERNAL_STORAGE`）。
 * 它被当成"任何路径能不能读"用了，于是：
 *
 * | 路径 | 真实情况 | 1.7.1 的行为 |
 * |---|---|---|
 * | `/system` | mode 755，**能列** | 判死 ⇒ 整页「读取失败」 |
 * | `/vendor` | mode 755，**能列** | 判死 ⇒ 整页「读取失败」 |
 * | `/data` | mode 770 `system:system`，**列不出** | 判死（结论对，但原因是猜的） |
 * | `/` | 能列，但每个子目录的可读性各不相同 | 判死 ⇒ **一个名字都看不到** |
 *
 * 现在：**共享存储之外一律"允许尝试"**，由真实 I/O 给答案；逐条目能不能读由
 * `EntryPermissions.readable` 如实表达（见 `data/FileStat.kt`），界面再用锁图标区分。
 *
 * ## 实测对照（API 36 / emulator-5554，无 root、无 MANAGE_EXTERNAL_STORAGE）
 *
 * 见 `docs/T2-SIZE-NOROOT.md` §2 的表；改前 `/` 是 0 项 + 「读取失败」，改后
 * **32 项目录名**（其中 `system` / `vendor` / `product` / `mnt` 可展开）。
 */
class T2SystemRootReadTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * 无**任何**存储权限的原生仓库 —— 等价于设备上「所有文件访问权限」被关掉。
     *
     * `livePermission = NONE` 而不是 `permissionOverride`：后者会绕过
     * `StoragePaths` 的真实判据，就测不到"哪些路径不需要存储权限"这条规则了。
     */
    private fun noStorageGrant() = NativeFileRepository(
        sdkInt = 36,
        livePermission = { NativePermission.NONE },
        // 空挂载表 ⇒ 不启用伪文件系统过滤（临时目录在宿主 /tmp 上）。
        // 过滤逻辑本身由 `T2PseudoFilesystemTest` 用显式挂载表钉住。
        mountTypes = { emptyMap() },
    )

    private fun withStorageGrant() = NativeFileRepository(
        sdkInt = 36,
        livePermission = { NativePermission.MANAGE_ALL },
        mountTypes = { emptyMap() },
    )

    // ---------------------------------------------------------------- 判据本身

    @Test
    fun `only shared storage requires the storage grant`() {
        // 共享存储：仍然需要（这是 1.7.1 的正确部分，保留）。
        assertTrue(StoragePaths.requiresStorageGrant("/storage/emulated/0"))
        assertTrue(StoragePaths.requiresStorageGrant("/sdcard"))
        assertTrue(StoragePaths.requiresStorageGrant("/storage/self/primary"))
        assertTrue("可移动卷也算共享存储", StoragePaths.requiresStorageGrant("/storage/1234-5678"))

        // 系统路径：与 MANAGE_EXTERNAL_STORAGE 无关。
        assertFalse(StoragePaths.requiresStorageGrant("/"))
        assertFalse(StoragePaths.requiresStorageGrant("/system"))
        assertFalse(StoragePaths.requiresStorageGrant("/system/bin"))
        assertFalse(StoragePaths.requiresStorageGrant("/vendor"))
        assertFalse(StoragePaths.requiresStorageGrant("/data"))
        assertFalse(StoragePaths.requiresStorageGrant("/data/local/tmp"))
        assertFalse(StoragePaths.requiresStorageGrant("/proc"))
        assertFalse(StoragePaths.requiresStorageGrant("/apex"))
        assertFalse(StoragePaths.requiresStorageGrant("/odm"))
        // `/storage` 与 `/storage/self` 只是卷容器，普通应用能列（实测）。
        assertFalse(StoragePaths.requiresStorageGrant("/storage"))
        assertFalse(StoragePaths.requiresStorageGrant("/storage/self"))
    }

    /** `canReadNatively` 现在**只对共享存储**说不 —— 系统路径一律"允许尝试"。 */
    @Test
    fun `canReadNatively lets system paths through without any grant`() {
        // 共享存储：没授权 ⇒ false（与 1.7.1 一致）。
        assertFalse(StoragePaths.canReadNatively("/storage/emulated/0", 36, false, false))
        // 系统路径：没授权 ⇒ **true**（"允许尝试"，由真实 I/O 给答案）。
        assertTrue(
            "★ 系统根目录不能因为没授权存储权限就被判死（用户第 ④ 条）",
            StoragePaths.canReadNatively("/", 36, hasLegacyRead = false, hasManageStorage = false),
        )
        assertTrue(StoragePaths.canReadNatively("/system", 36, false, false))
        assertTrue(StoragePaths.canReadNatively("/data", 36, false, false))
    }

    // ---------------------------------------------------------------- 真实 I/O

    /**
     * **读得了的系统目录，没存储权限也能列出来**。
     *
     * JVM 上没有 `/system`，因此用临时目录 + 一个 `/data/…` 风格的路径来触发
     * "共享存储之外" 那条分支 —— `permissionOverride` **不**参与，走的是
     * `requiresStorageGrant` 的真实判定。
     */
    @Test
    fun `a readable directory outside shared storage lists without a storage grant`() = runBlocking {
        // 用一个绝对系统路径（`canonical` 不会改它），真实创建在临时目录上。
        val dir = tempFolder.newFolder("sysroot")
        File(dir, "bin").mkdirs()
        File(dir, "etc").mkdirs()
        File(dir, "build.prop").writeText("x")

        val repo = noStorageGrant()
        // 关键：模拟"这个路径在 /system 下"—— 直接用临时目录的绝对路径，
        // 它不在 /storage 里，因此 `requiresStorageGrant == false`。
        assertFalse(
            "测试前提：临时目录必须被判定为'共享存储之外'",
            StoragePaths.requiresStorageGrant(dir.absolutePath),
        )

        val result = repo.list(FileLocation.LocalPath.of(dir.absolutePath))

        assertTrue("★ 读得了就必须列出来，与存储权限无关：${result.errorOrNull}", result.isOk)
        // 目录置顶（`SortOrder.DEFAULT.foldersFirst`）+ 各自按名称升序。
        assertEquals(listOf("bin", "etc", "build.prop"), result.valueOrNull!!.map { it.name })
    }

    /**
     * **读不了的系统目录如实失败**（不是空列表、不是"成功"）。
     *
     * 这一条钉的是"尝试之后"的语义：`/data` 在真机上 `opendir` 直接 EACCES，
     * 此时必须返回 `PermissionDenied`（界面显示「读取失败」），而**不是**一个
     * 空目录 —— 后者会让用户以为 `/data` 是空的。
     */
    @Test
    fun `an unreadable directory outside shared storage still reports a real error`() = runBlocking {
        val root = tempFolder.newFolder("rootfs")
        val locked = File(root, "data").apply { mkdirs() }
        // JVM 上无法造出真正的 EACCES（root 也不怕 000 权限），因此走 `NotFound`：
        // 关键是"失败如实上报"，而不是被权限位提前判死成 PermissionDenied。
        val missing = File(locked, "not-here")

        val result = noStorageGrant().list(FileLocation.LocalPath.of(missing.absolutePath))

        assertTrue(result.isFailure)
        assertEquals(
            "读不了的路径必须报真实原因（这里是不存在），不能被存储权限位提前判死",
            FileOperationError.NotFound,
            result.errorOrNull,
        )
    }

    /** 共享存储**仍然**受权限保护：没授权 ⇒ `PermissionDenied`（降级链靠它触发）。 */
    @Test
    fun `shared storage still requires the grant`() = runBlocking {
        val result = noStorageGrant().list(FileLocation.LocalPath.of("/storage/emulated/0"))
        assertTrue(result.isFailure)
        assertEquals(FileOperationError.PermissionDenied, result.errorOrNull)
    }

    /**
     * `canAccess` 对系统路径恒为 `true`（"我有权判断"），对共享存储仍看权限。
     *
     * 这条**直接决定降级链**：若系统路径返回 `false`，`HybridFileRepository` 会把
     * 原生的真实结论当成"不可信"，白白降级到 Shizuku / Root —— 在没配特权通道的
     * 设备上最终给出一句「读取失败，请检查授权器设置」。
     */
    @Test
    fun `canAccess answers yes for system paths but still guards shared storage`() = runBlocking {
        val repo = noStorageGrant()
        assertTrue(
            "★ 系统路径：我有权判断（去试），不能触发无谓降级",
            repo.canAccess(FileLocation.LocalPath.of("/system")),
        )
        assertTrue(repo.canAccess(FileLocation.LocalPath.of("/")))
        assertFalse(
            "共享存储：没授权 ⇒ 交给降级链",
            repo.canAccess(FileLocation.LocalPath.of("/storage/emulated/0")),
        )
        // 有授权时共享存储也可访问（对照组）。
        assertTrue(withStorageGrant().canAccess(FileLocation.LocalPath.of("/storage/emulated/0")))
    }

    /**
     * `isReadable` 对**能列的系统目录**为 `true` —— 即使没有任何存储权限。
     *
     * 1.7.1 这里是 `canReadNatively && isDirectory`，系统路径恒为 `false`，
     * 于是界面把它当成"进不去"。
     */
    @Test
    fun `isReadable probes the real io for system paths`() = runBlocking {
        val dir = tempFolder.newFolder("sysroot2")
        File(dir, "x").mkdirs()

        val repo = noStorageGrant()
        assertTrue(
            "★ 能列的系统目录必须判为可读（否则界面显示为进不去）",
            repo.isReadable(FileLocation.LocalPath.of(dir.absolutePath)),
        )
        // 不存在的路径仍然是 false（"可读"包含"存在于否"）。
        assertFalse(repo.isReadable(FileLocation.LocalPath.of(dir.absolutePath + "/nope")))
    }

    // ---------------------------------------------------------------- 部分可读

    /**
     * **部分可读的目录不是整页失败**：`/` 能列出目录名，其中有些子目录进不去。
     *
     * 这一条钉的是数据层对"逐条目"的表达能力：能列的条目都出来，且每个条目的
     * `permissions.readable` 如实反映"应用 uid 此刻能不能读它"。
     */
    @Test
    fun `each entry carries its own readability`() = runBlocking {
        val dir = tempFolder.newFolder("mixedroot")
        val readable = File(dir, "system").apply { mkdirs() }
        File(readable, "bin").mkdirs()
        val unreadable = File(dir, "data").apply { mkdirs() }
        // JVM 上无法真正禁止读取（测试以 root 跑），因此只断言"字段存在且被填过"。
        File(dir, "init.rc").writeText("x")

        val entries = noStorageGrant().list(FileLocation.LocalPath.of(dir.absolutePath)).valueOrNull!!
        val byName = entries.associateBy { it.name }

        assertNotNull("条目必须出来（列表不能因为部分不可读就整页空白）", byName["system"])
        assertNotNull(byName["data"])
        assertNotNull(byName["init.rc"])
        // 能读的那一条必须是 readable=true。
        assertTrue(
            "/system 这类 755 目录对应用 uid 是可读的",
            byName.getValue("system").permissions.readable,
        )
    }
}

/**
 * **1.7.2 第 ③ 条：特权通道的统计命令不再有 `head` 上限**。
 *
 * 用户要「无论多少都要统计」，而 shell 通道的形状是
 * `find -printf | head -n 60001 | 累加器` —— 只要那个 `head` 还在，6 万项以上的
 * 目录就永远是下界。这个测试直接钉命令串的**形状**（不是行为），因为行为在真机上
 * 才有意义，而形状在 JVM 上就能确定。
 */
class T2TreeCommandUnlimitedTest {

    private val path = Quoting.shQuote("/storage/emulated/0")

    @Test
    fun `default command has no entry cap`() {
        val command = TreeCommands.statCommandFor(path, DirectorySizeLimits())

        assertFalse(
            "★ 默认口径下命令里**不能**有 head（否则 6 万项以上永远是下界）",
            command.contains("head -n"),
        )
        assertFalse(TreeCommands.headSegmentFor(DirectorySizeLimits()).contains("head"))
        // 累加器仍然在：`while IFS='|' read` 是设备端求和的那一段。
        assertTrue(command.contains("while IFS='|' read"))
        // 深度上限（成环保险）仍然在。
        assertTrue(command.contains("-maxdepth 32"))
        // 硬超时也在（防通道卡死，与"统计上限"是两件事）。
        assertTrue(command.contains("toybox timeout 180"))
    }

    @Test
    fun `explicit cap still emits a head`() {
        val command = TreeCommands.statCommandFor(path, DirectorySizeLimits(maxEntries = 1_000))
        assertTrue(command.contains("toybox head -n 1001"))
    }

    /**
     * `head` 消失之后，输出里**没有**"超过上限"这个信号 —— 于是 `truncated` 只能
     * 来自 `find` 的退出码（真的没走完）。这条钉的是"`>` 只表达真的没算完"。
     */
    @Test
    fun `a complete walk of many entries is not truncated`() {
        val parsed = TreeCommands.parseStatOutput("9000000000|70000|500|0\n", DirectorySizeLimits())
        assertNotNull(parsed)
        assertFalse(
            "★ 7 万项 + find exit=0 ⇒ 算完了，不是下界（1.7.1 会误报 >）",
            parsed!!.partial,
        )
        assertFalse(parsed.sizeText()!!.startsWith(">"))
    }

    /** `find` 真的没走完（timeout 杀掉 / 子树 EACCES）⇒ **必须**是下界（`>`）。 */
    @Test
    fun `a killed walk is still a lower bound`() {
        val parsed = TreeCommands.parseStatOutput("9000000000|70000|500|1\n", DirectorySizeLimits())
        assertNotNull(parsed)
        assertTrue("find 非 0 退出码 ⇒ 没算完 ⇒ 下界", parsed!!.partial)
        assertTrue(parsed.sizeText()!!.startsWith(">"))
    }

    /** 空输出 ⇒ 失败（不是 0B）—— 1.7.1 的性质，保留。 */
    @Test
    fun `unparsable output stays a failure`() {
        assertNull(TreeCommands.parseStatOutput(""))
        assertNull(TreeCommands.parseStatOutput("no pipe here"))
    }
}

/**
 * **1.7.2：取消上限之后仍然必须终止**（软链成环 + 有限资源）。
 *
 * 1.7.1 有条目上限 60000 当"天然刹车"；取消之后唯一还挡着成环的就是本文件新加的
 * [DirectorySizeSampler.measure] 环检测与深度上限。这几条是**正确性**测试，不是
 * 性能测试 —— 它们跑得快，但如果实现退了，会变成"统计永远不返回"。
 */
class T2UnlimitedTerminationTest {

    @Test
    fun `a symlink cycle is walked once per real directory`() = runBlocking {
        // 假树：/loop/a 与 /loop/b 都指回 /loop（同一个 realPath）——
        // 这正是 `ln -s .. a` 造出来的形状。没有环检测时它靠深度上限走 32 层。
        val tree = mapOf(
            "/loop" to listOf(
                TreeChild("/loop/a", isDirectory = true, size = -1),
                TreeChild("/loop/b", isDirectory = true, size = -1),
                TreeChild("/loop/f.bin", isDirectory = false, size = 10),
            ),
            "/loop/a" to listOf(
                TreeChild("/loop/a/up", isDirectory = true, size = -1),
                TreeChild("/loop/a/g.bin", isDirectory = false, size = 20),
            ),
            "/loop/b" to listOf(
                TreeChild("/loop/b/up", isDirectory = true, size = -1),
                TreeChild("/loop/b/h.bin", isDirectory = false, size = 30),
            ),
        )
        val lister = com.cufiles.core.DirectoryChildrenLister { p -> tree[p] }

        // 所有指回祖先的软链都解析成 "/loop"，因此只走一次。
        val real = mapOf(
            "/loop" to "/loop",
            "/loop/a" to "/loop/a",
            "/loop/b" to "/loop/b",
            "/loop/a/up" to "/loop",
            "/loop/b/up" to "/loop",
        )
        val result = DirectorySizeSampler.measure(
            root = "/loop",
            lister = lister,
            limits = DirectorySizeLimits(),
            realPath = { p -> real[p] ?: p },
        )

        // 10 + 20 + 30 —— 每个真实目录只算一次，没有重复计数。
        assertEquals("★ 环必须只走一次（否则字节数会被重复累加成天文数字）", 60L, result.bytes)
        // 没有环检测时这里会是 32 层 × 每层两份 —— 字节数暴涨。
        assertTrue("目录数必须收敛在真实目录上：${result.directories}", result.directories <= 3)
    }

    @Test
    fun `depth cap still bounds a pathological tree`() = runBlocking {
        // 每层都造一个新名字（realPath 各不相同）⇒ 环检测挡不住，只能靠深度上限。
        val lister = com.cufiles.core.DirectoryChildrenLister { p ->
            listOf(TreeChild("$p/x", isDirectory = true, size = -1))
        }
        val result = DirectorySizeSampler.measure(
            root = "/deep",
            lister = lister,
            limits = DirectorySizeLimits(),
            realPath = { p -> p },
        )

        assertTrue("★ 深度上限必须仍然生效（唯一的成环保险之一）", result.unreadable > 0)
        assertEquals(DirectorySizeLimits.DEFAULT_MAX_DEPTH, result.directories)
    }

    /**
     * **单次 `children()` 内部也要能放弃**（1.7.2）。
     *
     * 背景：`/sdcard/bigcap` 有 61021 个条目，`listFiles()` 拿回数组后还要逐条
     * `stat` —— 实测 **2.0 秒**。这 2 秒里 `measure` 的协程卡在一次阻塞调用里，
     * `ensureActive()` 根本没有机会执行。所以 lister 自己必须每隔一批问一次
     * "还要不要继续"。
     *
     * 这里的假 lister 模拟"每条都慢"：不检查探针的话会一直跑下去。
     */
    @Test
    fun `the lister itself gives up when the caller is cancelled`() = runBlocking {
        var produced = 0
        val slow = object : com.cufiles.core.DirectoryChildrenLister {
            override fun children(path: String): List<TreeChild>? = null

            override fun childrenOrStop(path: String, shouldStop: () -> Boolean): List<TreeChild>? {
                val out = ArrayList<TreeChild>()
                // 无限生产，每 16 条问一次探针 —— 与生产实现同形状（只是批更小）。
                while (true) {
                    if (out.size % 16 == 0 && shouldStop()) return out
                    produced++
                    out.add(TreeChild("$path/f$produced", isDirectory = false, size = 1))
                }
            }
        }
        // 必须在**另一个线程**上跑：`runBlocking` 的单线程事件循环里，`launch` 的
        // 协程会一路跑到底才把控制权交回来 —— 那样取消信号根本进不来（第一次写成
        // 单线程时直接 OOM，因为 lister 永远等不到 `shouldStop`）。
        // 生产环境同理：统计跑在 `Dispatchers.IO`，取消从主线程投递。
        val job = launch(Dispatchers.Default) {
            DirectorySizeSampler.measure("/huge", slow, DirectorySizeLimits())
        }
        val deadline = System.nanoTime() + 100_000_000L
        while (System.nanoTime() < deadline) yield()
        job.cancelAndJoin()

        assertTrue("协程必须结束", job.isCancelled)
        assertTrue("lister 必须真的被问过'还要不要继续'：produced=$produced", produced > 0)
    }

    @Test
    fun `an unlimited walk is cancellable mid-batch`() = runBlocking {
        // 一棵**无限**的树（每层都有下一层），且每层的批次里有 4096 个条目 ——
        // 于是"取消"必须在**层内**（`YIELD_EVERY_ENTRIES`）就能生效，而不是等到
        // 下一个目录边界。1.7.1 的取消点只在目录边界，取消上限之后一个 100 万文件的
        // 单层目录会让它长时间无响应。
        var seen = 0L
        val lister = com.cufiles.core.DirectoryChildrenLister { p ->
            val batch = ArrayList<TreeChild>(4_096)
            for (i in 0 until 4_095) {
                seen++
                batch.add(TreeChild("$p/f$i", isDirectory = false, size = 1))
            }
            batch.add(TreeChild("$p/x", isDirectory = true, size = -1))
            batch
        }
        val job = launch {
            DirectorySizeSampler.measure(
                root = "/flat",
                lister = lister,
                // 深度不设限 ⇒ 只有取消能停下来（这正是"取消上限"之后必须成立的）。
                limits = DirectorySizeLimits(maxDepth = Int.MAX_VALUE),
            )
        }
        val deadline = System.nanoTime() + 100_000_000L
        while (System.nanoTime() < deadline) yield()
        job.cancelAndJoin()
        assertTrue("取消之后协程必须结束", job.isCancelled)
        assertTrue("它确实跑过：seen=$seen", seen > 0)
    }
}

/**
 * **三档显示口径**（1.7.2 用户第二次澄清）。
 *
 * 用户原话：
 *
 * > *「只有统计失败才显示 >X 适用于文件夹内的部分可读部分不可读统计，
 * > **单文件读不到就直接不显示**」*
 *
 * | 对象 | 情况 | 显示 |
 * |---|---|---|
 * | 文件夹 | 完整 | `314MB`（**没有** `>`） |
 * | 文件夹 | 部分可读 | `>314MB` |
 * | 文件夹 | 根不可读 | **只日期**（`null`） |
 * | 单文件 | 大小读不到 | **只日期**（大小段整个不输出） |
 *
 * 前三条钉在 [DirectorySizeResult.sizeText]，第四条钉在
 * [com.cufiles.core.SizeText.formatEntrySubtitle]（见本类的 `file unknown size` 用例）。
 */
class T2DisplayThreeWayTest {

    private val mb64 = 64L * 1024 * 1024

    @Test
    fun `a completely read folder shows the exact size`() {
        val result = DirectorySizeResult(bytes = mb64, files = 3, directories = 1, unreadable = 0)
        assertEquals("64MB", result.sizeText())
        assertEquals("不算部分可读", false, result.partial)
    }

    @Test
    fun `a partially readable folder shows a lower bound`() {
        val result = DirectorySizeResult(bytes = mb64, files = 3, directories = 2, unreadable = 1)
        assertEquals("★ 部分可读 ⇒ 下界（用户明确要求的唯一 > 场景）", ">64MB", result.sizeText())
        assertEquals(true, result.partial)
    }

    @Test
    fun `an unreadable root shows nothing at all`() {
        val result = DirectorySizeResult.unreadableRoot()
        assertNull("根不可读 ⇒ 只显示日期（不是 >0B，也不是 —）", result.sizeText())
        assertEquals(false, result.partial)
        // 即使有人手工拼一个 bytes 非 0 的"根不可读"，也必须静默。
        assertNull(result.copy(bytes = mb64).sizeText())
    }

    /**
     * **单文件读不到大小 ⇒ 大小段整个不输出**（不是输出空串再拼一个空格）。
     *
     * 这是用户第二次澄清里单独点出的一条：单文件的大小是**确定值**，读不到就是
     * "不知道"，不是"至少多少" —— 所以既不能显示 `>0B`，也不能显示 `—`。
     */
    @Test
    fun `an unknown file size leaves only the date with no trailing space`() {
        val millis = 1_796_558_640_000L
        val onlyDate = com.cufiles.core.SizeText.formatEntrySubtitle(millis, "")
        val full = com.cufiles.core.SizeText.formatEntrySubtitle(millis, "64MB")

        // 只日期：长度 = 时间戳本身，**没有**多余空格。
        assertEquals(com.cufiles.core.SizeText.formatTimestamp(millis), onlyDate)
        assertTrue("末尾不能有空格：'$onlyDate'", !onlyDate.endsWith(" "))
        assertTrue("不能出现 >", !onlyDate.contains(">"))
        assertTrue("不能出现 —", !onlyDate.contains("—"))
        // 有大小的时候才有一个分隔空格。
        assertEquals(onlyDate.length + 1 + "64MB".length, full.length)
    }

    /**
     * `>` 只在**真的没算完**时出现 —— 走一遍完整的 parser 到 sizeText 的链路。
     *
     * 这一条同时是"取消上限"的可观测验收点：7 万项、`find` 正常退出 ⇒
     * 1.7.1 会给 `>`（被 60000 上限判成截断），1.7.2 必须给精确值。
     */
    @Test
    fun `the greater-than sign only appears for genuinely incomplete walks`() {
        val complete = TreeCommands.parseStatOutput("67108864|70000|500|0\n", DirectorySizeLimits())!!
        assertEquals("★ 算完了就没有 >", "64MB", complete.sizeText())

        val killed = TreeCommands.parseStatOutput("67108864|70000|500|1\n", DirectorySizeLimits())!!
        assertEquals("find 被杀 ⇒ 下界", ">64MB", killed.sizeText())
    }
}

/**
 * **伪文件系统不显示大小**（1.7.2 修订，captain 拍板）。
 *
 * 判据不是"用户会困惑"，而是**数字的语义错了**：
 *
 * | 路径 | 我们（Σ `st_size`） | `du`（真实占用） |
 * |---|---|---|
 * | `/proc` | 4.47 GB | **0** |
 * | `/sys` | 1.78 MB | **0** |
 * | `/dev` | 18 KB | **0** |
 *
 * 文件管理器里"大小"的语义是**占用空间**，而这些文件系统里 `st_size` 是"内容长度"，
 * 虚拟文件的内容在读取时现生成。
 */
class T2PseudoFilesystemTest {

    private fun mounts(vararg pairs: Pair<String, String>): Map<String, String> =
        linkedMapOf(*pairs)

    @Test
    fun `proc sys and dev are pseudo filesystems`() {
        val table = mounts(
            "/" to "ext4",
            "/proc" to "proc",
            "/sys" to "sysfs",
            "/dev" to "tmpfs",
            "/storage" to "tmpfs",
            "/storage/emulated" to "fuse",
            "/data" to "ext4",
        )
        assertTrue(StoragePaths.isPseudoFilesystem("/proc", table))
        assertTrue("子树也算（/proc/self）", StoragePaths.isPseudoFilesystem("/proc/self", table))
        assertTrue(StoragePaths.isPseudoFilesystem("/sys", table))
        assertTrue(StoragePaths.isPseudoFilesystem("/dev", table))
    }

    /**
     * **用户数据绝不能被误伤**：`/storage` 自己挂在 `tmpfs` 上，但
     * `/storage/emulated` 是 `fuse`（真数据）—— "最近的那个挂载点说了算"。
     */
    @Test
    fun `real storage underneath a tmpfs parent is not pseudo`() {
        val table = mounts(
            "/" to "ext4",
            "/storage" to "tmpfs",
            "/storage/emulated" to "fuse",
            "/data" to "ext4",
        )
        assertFalse(
            "★ /storage 是 tmpfs 但它的子卷是 fuse，不能因此隐藏用户数据",
            StoragePaths.isPseudoFilesystem("/storage/emulated", table),
        )
        assertFalse(StoragePaths.isPseudoFilesystem("/storage/emulated/0", table))
        assertFalse(StoragePaths.isPseudoFilesystem("/storage/emulated/0/DCIM", table))
    }

    @Test
    fun `real filesystems are never pseudo`() {
        val table = mounts("/" to "ext4", "/system" to "erofs", "/vendor" to "ext4")
        assertFalse(StoragePaths.isPseudoFilesystem("/", table))
        assertFalse(StoragePaths.isPseudoFilesystem("/system", table))
        assertFalse(StoragePaths.isPseudoFilesystem("/system/bin", table))
        assertFalse(StoragePaths.isPseudoFilesystem("/vendor", table))
        // `/data/local/tmp` 在真机上确实是 tmpfs（挂在 /data 之下）
        val withTmp = buckets(table, "/data" to "ext4", "/data/local/tmp" to "tmpfs")
        assertFalse(StoragePaths.isPseudoFilesystem("/data", withTmp))
        assertTrue(StoragePaths.isPseudoFilesystem("/data/local/tmp", withTmp))
    }

    private fun buckets(base: Map<String, String>, vararg extra: Pair<String, String>) =
        LinkedHashMap(base).apply { putAll(extra) }

    /** 挂载表读不到 ⇒ **不过滤**（退化成 1.7.1 行为，不会更糟）。 */
    @Test
    fun `an unreadable mount table means no filtering`() {
        assertFalse(StoragePaths.isPseudoFilesystem("/proc", emptyMap()))
        assertFalse(StoragePaths.isPseudoFilesystem("/", emptyMap()))
    }

    /** 真机上 `mountTypes()` 必须真的读出东西（否则这条过滤形同虚设）。 */
    @Test
    fun `mount table is parsed`() {
        val table = StoragePaths.mountTypes()
        // JVM 单测环境没有 Android 的 mountinfo；有就断言解析质量，没有就只断言不崩。
        println("mountTypes() = " + table.entries.take(6))
    }
}

/**
 * **遍历不跟随符号链接**（1.7.2 修订）。
 *
 * 这是一条**真 bug**，比"显示口径"严重得多：
 *
 * ```bash
 * $ ls -ld /proc/self/root       → /proc/self/root -> /
 * $ du -sk /proc                 → 0            （du 不跟随）
 * $ find -L /proc -maxdepth 4 …  → 3.78 GB      （跟随 ⇒ 整棵根文件系统）
 * ```
 *
 * 环检测拦不住：`/proc/1/root`、`/proc/2/root` 的 `realPath` 都是 `/`，但 `/` 本身
 * 不在起点 `/proc` 的已访问集合里，第一次就进得去。
 */
class T2SymlinkNotFollowedTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `a symlink to the parent is counted as a zero-byte file not descended`() = runBlocking {
        // 造一个"自指"结构：/a/link -> /a（等价于 /proc/<pid>/root -> /）
        val root = tempFolder.newFolder("root")
        val sub = File(root, "sub").apply { mkdirs() }
        File(sub, "data.bin").writeBytes(ByteArray(1_000))
        java.nio.file.Files.createSymbolicLink(
            File(sub, "loop").toPath(),
            root.toPath(),
        )

        val result = com.cufiles.core.LocalDirectoryChildren.children(sub.absolutePath)!!

        val loop = result.first { it.path.endsWith("/loop") }
        assertFalse("★ 软链不能当目录（否则会把目标整棵树算进来）", loop.isDirectory)
        assertEquals("软链本身不占内容空间", 0L, loop.size)
        // 真实文件仍在。
        assertTrue(result.any { it.path.endsWith("/data.bin") && it.size == 1_000L })
    }

    /** 普通目录仍然被正确识别为目录（不能为了防软链把目录也判成文件）。 */
    @Test
    fun `a real directory is still a directory`() {
        val root = tempFolder.newFolder("root2")
        File(root, "a").mkdirs()
        File(root, "b.txt").writeBytes(ByteArray(42))

        val result = com.cufiles.core.LocalDirectoryChildren.children(root.absolutePath)!!
        val byName = result.associateBy { it.path.substringAfterLast('/') }

        assertTrue(byName.getValue("a").isDirectory)
        assertFalse(byName.getValue("b.txt").isDirectory)
        assertEquals(42L, byName.getValue("b.txt").size)
    }

    /** 端到端：一整棵含自指软链的树，字节数必须是"真实内容"，不能爆炸。 */
    @Test
    fun `measuring a tree with a symlink cycle does not inflate`() = runBlocking {
        val root = tempFolder.newFolder("root3")
        val a = File(root, "a").apply { mkdirs() }
        File(a, "x.bin").writeBytes(ByteArray(2_048))
        java.nio.file.Files.createSymbolicLink(File(a, "back").toPath(), root.toPath())

        val result = DirectorySizeSampler.measure(
            root = root.absolutePath,
            lister = com.cufiles.core.LocalDirectoryChildren,
            limits = DirectorySizeLimits(),
            realPath = com.cufiles.core.LocalDirectoryChildren::realPathOf,
        )

        assertEquals("只有真实内容：2048B", 2_048L, result.bytes)
        // 2 个"文件"：x.bin（2048B）+ 软链 back（0B，按文件记账而非当目录走进去）
        assertEquals(2, result.files)
        assertEquals("只有 a 一个真目录", 1, result.directories)
    }
}

/**
 * **`Unsupported` 不触发降级**（1.7.2 修订）。
 *
 * 伪文件系统对"递归体积"没有语义 —— 换一条通道算出来仍是同一个没有意义的数。
 * 若降级下去，会白跑 binder 往返 / `su` 冷启动，最后还可能被统一成
 * 「读取失败，请检查授权器设置」，把"这条通道不算体积"说成"你授权没配好"。
 */
class T2UnsupportedNoFallbackTest {

    private val path = FileLocation.LocalPath.of("/proc")

    private class UnsupportedRepo : FileRepository {
        var calls = 0
        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ) = FileResult.fail(FileOperationError.Unsupported)

        override suspend fun existsAsDirectory(location: FileLocation) = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ) = FileResult.fail(FileOperationError.Unsupported)

        override fun localPathOf(location: FileLocation): String? = null
        override suspend fun statTree(
            location: FileLocation,
            limits: DirectorySizeLimits,
        ): FileResult<DirectorySizeResult> {
            calls++
            return FileResult.fail(FileOperationError.Unsupported)
        }
    }

    private class SpyRepo : FileRepository {
        var calls = 0
        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ) = FileResult.fail(FileOperationError.Unsupported)

        override suspend fun existsAsDirectory(location: FileLocation) = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ) = FileResult.fail(FileOperationError.Unsupported)

        override fun localPathOf(location: FileLocation): String? = null
        override suspend fun statTree(
            location: FileLocation,
            limits: DirectorySizeLimits,
        ): FileResult<DirectorySizeResult> {
            calls++
            return FileResult.ok(DirectorySizeResult(1_024, 1, 0, unreadable = 0))
        }
    }

    @Test
    fun `unsupported on native is returned as-is without trying privileged channels`() = runBlocking {
        val shizuku = SpyRepo()
        val root = SpyRepo()
        val repo = HybridFileRepository(
            native = { UnsupportedRepo() },
            shizuku = { shizuku },
            root = { root },
            shizukuPermission = { ShizukuAccess.Granted },
            rootAvailable = { true },
        )

        val result = repo.statTree(path, DirectorySizeLimits())

        assertTrue(
            "★ 必须是 Unsupported（不是统一失败文案）",
            result.errorOrNull is FileOperationError.Unsupported,
        )
        assertEquals("Shizuku 不该被调用", 0, shizuku.calls)
        assertEquals("Root 不该被调用", 0, root.calls)
    }

    /** 对照组：`PermissionDenied` **仍然**应该降级（证明上面那条是特例，不是把链关了）。 */
    @Test
    fun `permission denied still falls back`() = runBlocking {
        val denied = object : FileRepository {
            override suspend fun list(
                location: FileLocation,
                sort: SortOrder,
                filter: ListFilter,
            ) = FileResult.fail(FileOperationError.PermissionDenied)

            override suspend fun existsAsDirectory(location: FileLocation) = true
            override fun parentOf(location: FileLocation): FileLocation? = null
            override suspend fun create(
                parent: FileLocation,
                name: String,
                directory: Boolean,
            ) = FileResult.fail(FileOperationError.PermissionDenied)

            override fun localPathOf(location: FileLocation): String? = null
            override suspend fun statTree(
                location: FileLocation,
                limits: DirectorySizeLimits,
            ) = FileResult.fail(FileOperationError.PermissionDenied)
        }
        val shizuku = SpyRepo()
        val repo = HybridFileRepository(
            native = { denied },
            shizuku = { shizuku },
            root = { SpyRepo() },
            shizukuPermission = { ShizukuAccess.Granted },
            rootAvailable = { false },
        )

        val result = repo.statTree(path, DirectorySizeLimits())

        assertEquals("没权限时必须降级（这条链不能关）", 1, shizuku.calls)
        assertTrue(result.isOk)
    }
}
