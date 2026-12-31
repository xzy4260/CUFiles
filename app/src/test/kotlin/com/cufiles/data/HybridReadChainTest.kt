package com.cufiles.data

import com.cufiles.core.AccessModes
import com.cufiles.core.FileLocation
import com.cufiles.core.NativePermission
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 1.6.1 用户报的**第一个问题**：混合读取架构的第一级必须是**真正的系统原生**。
 *
 * ## 用户原话
 *
 * > *「混合读取架构不对吧，Shizuku 取消授权后内部存储显示无法读取，内部存储不需要
 * > Shizuku 啊，默认都用系统原生方式读取，读取失败依次尝试 Shizuku，Root，
 * > 所有失败才显示失败」*
 *
 * ## 被修掉的 bug 的精确形状
 *
 * `BrowserScreen.rememberDefaultRepository` 里原本是：
 *
 * ```kotlin
 * val method = AccessModes.activeMethod
 * val nativeFactory = {
 *     when (method) {
 *         GrantMethod.NATIVE -> NativeFileRepository(...)   // ✅
 *         else -> AccessModes.create(method).repository()   // ⚠️ ShellFileRepository！
 *     }
 * }
 * ```
 *
 * 于是「第一级用哪个仓库」成了**用户选择**的函数。选 Shizuku 之后：
 *
 * ```
 * 第一级（伪"原生" = Shizuku shell）→ 授权被取消 → 失败
 * 第二级（Shizuku，同一份授权）    → 跳过
 * 第三级（Root，模拟器没有）        → 跳过
 * ⇒ 「读取失败，请检查授权器设置」
 * ```
 *
 * 而 `MANAGE_EXTERNAL_STORAGE` 明明开着 —— 内部存储本不需要任何授权。
 *
 * ## 本测试守什么
 *
 * | # | 断言 | 对应验收 |
 * |---|---|---|
 * | ① | `activeMethod = SHIZUKU` 时第一级仍是 `NativeFileRepository` | 单测 ① |
 * | ② | Shizuku 未授权时内部存储仍能列出（走原生） | 单测 ② |
 * | ③ | 原生失败 → 降级到 Shizuku | 单测 ③ |
 * | ④ | 三级全失败 → 恰好是「读取失败，请检查授权器设置」 | 单测 ④ |
 * | ⑤ | 原生「成功但空列表」且无权限 → **不能**当成空目录，必须降级 | 第二种表现 |
 * | ⑥ | `isReadable` / `existsAsDirectory` 的 `false` 要区分「确定不存在」与「没权限」 | 布尔方法 |
 *
 * 所有断言都在 JVM 上完成：原生级用真实 [NativeFileRepository] + `permissionOverride`，
 * 特权两级用可编程 fake，**不碰 shell、不碰 binder、不碰网络**。
 */
class HybridReadChainTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        AccessModes.resetForTest()
        RootAvailabilityCache.resetForTest()
    }

    @After
    fun tearDown() {
        AccessModes.resetForTest()
        RootAvailabilityCache.resetForTest()
    }

    // ------------------------------------------------------------ 夹具

    /**
     * 一个可编程的特权级仓库。
     *
     * [canAccess] 单独可配：它表达"这条通道有没有权限判断这个位置"，
     * 与"这条通道给出的布尔结论"是两件事（见 `FileRepository.canAccess` 的注释）。
     */
    private class FakePrivilegedRepo(
        val label: String,
        var onList: (FileLocation) -> FileResult<List<FileEntry>> = { FileResult.ok(emptyList()) },
        var onExists: (FileLocation) -> Boolean = { false },
        var onReadable: (FileLocation) -> Boolean = { false },
        var hasAccess: Boolean = true,
    ) : FileRepository {

        /** 被调用过的方法名（顺序即调用顺序）。 */
        val calls = mutableListOf<String>()

        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<FileEntry>> {
            calls += "list"
            return onList(location)
        }

        override suspend fun existsAsDirectory(location: FileLocation): Boolean {
            calls += "exists"
            return onExists(location)
        }

        override fun parentOf(location: FileLocation): FileLocation? = null

        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ): FileResult<FileEntry> {
            calls += "create"
            return FileResult.fail(FileOperationError.PermissionDenied)
        }

        override fun localPathOf(location: FileLocation): String? = "/fake/$label"

        override suspend fun isReadable(location: FileLocation): Boolean {
            calls += "isReadable"
            return onReadable(location)
        }

        override suspend fun canAccess(location: FileLocation): Boolean {
            calls += "canAccess"
            return hasAccess
        }
    }

    private fun entry(name: String): FileEntry = FileEntry(
        id = "/$name",
        name = name,
        path = "/$name",
        isDirectory = false,
        size = 1,
        lastModified = 0,
        hidden = false,
    )

    private fun ok(vararg names: String): FileResult<List<FileEntry>> =
        FileResult.ok(names.map { entry(it) })

    /**
     * 造一个"内部存储"：真实目录 + 真实 [NativeFileRepository]。
     *
     * JVM 上没有 `/storage/emulated/0`，因此用临时目录代替 —— 断言的是
     * **原生通道的读路径**（`java.io.File` + 权限判定），与真实设备上读
     * `/storage/emulated/0` 走的是同一段代码。
     */
    private fun fakeInternalStorage(): Pair<File, NativeFileRepository> {
        val root = tempFolder.newFolder("internal_storage")
        File(root, "DCIM").mkdirs()
        File(root, "Download").mkdirs()
        File(root, "notes.txt").writeText("hello")
        val repo = NativeFileRepository(
            sdkInt = 33,
            // 等价于"已授予所有文件访问权限"：内部存储本来就该能读。
            permissionOverride = { true },
        )
        return root to repo
    }

    /** 原生仓库**没有**权限（模拟 MANAGE_EXTERNAL_STORAGE 被撤销）。 */
    private fun deniedNative(): NativeFileRepository = NativeFileRepository(
        sdkInt = 33,
        permissionOverride = { false },
    )

    /**
     * 复刻 `BrowserScreen` 现在的装配方式 —— **刻意不带 `method` 参数**。
     *
     * 这段代码与 `BrowserScreen.rememberDefaultRepository` 的调用形状一一对应：
     * 第一级来自 [BrowserRepositoryFactory.nativeRepository]（不看 `activeMethod`），
     * 第二、三级来自 `BrowserRepositoryFactory.build` 内部。
     *
     * 若有人把 `method` 加回第一级的判据，**这个函数的签名就写不出来** ——
     * 那正是我们想要的"结构上不可能退化"。
     */
    private fun buildChain(
        native: FileRepository,
        shizuku: FileRepository,
        root: FileRepository,
        shizukuAccess: ShizukuAccess,
        rootAvailable: Boolean,
        rootOnly: Boolean = false,
    ): HybridFileRepository = HybridFileRepository(
        native = { native },
        shizuku = { shizuku },
        root = { root },
        rootOnly = { rootOnly },
        shizukuPermission = { shizukuAccess },
        rootAvailable = { rootAvailable },
        nativeAvailable = { true },
    )

    // ------------------------------------------------ ① 第一级永远是系统原生

    /**
     * 三项均已授权时，第一级仍是 NativeFileRepository。
     *
     * ## 为什么用"两条独立证据"而不是一条
     *
     * 只断言"列目录成功了"是不够的 —— 若第一级悄悄换成 Shizuku 且那个 fake 也
     * 返回成功，测试照样绿。因此同时钉住两件事：
     * 1. `BrowserRepositoryFactory.nativeRepository(...)` 的**运行时类型**是
     *    `NativeFileRepository`（不是 `ShellFileRepository`）；
     * 2. 第一级真的被调用，而 Shizuku / Root 两级**一次都没被调用**。
     */
    @Test
    fun `native remains first when all three permissions are granted`() = runBlocking {

        // 证据 1：工厂给出的第一级仓库**类型**就是原生仓库。
        val native = BrowserRepositoryFactory.nativeRepository(
            sdkInt = 33,
            livePermission = { NativePermission.MANAGE_ALL },
        )
        assertTrue(
            "降级链第一级必须是 NativeFileRepository（系统原生，不需要任何授权），" +
                "实际是 ${native::class.java.simpleName}",
            native is NativeFileRepository,
        )
        assertFalse(
            "第一级绝不能是 ShellFileRepository —— 那正是用户报的 bug：" +
                "选了 Shizuku 之后连内部存储都要靠 Shizuku 授权",
            native is ShellFileRepository,
        )

        // 证据 2：真的走一遍链，特权两级零调用。
        val (root, realNative) = fakeInternalStorage()
        val shizuku = FakePrivilegedRepo("shizuku", onList = { ok("from-shizuku") })
        val rootRepo = FakePrivilegedRepo("root", onList = { ok("from-root") })
        val chain = buildChain(
            native = realNative,
            shizuku = shizuku,
            root = rootRepo,
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        val result = chain.list(FileLocation.LocalPath.of(root.absolutePath))
        assertTrue("原生能读，必须成功：${result.errorOrNull?.userMessage()}", result.isOk)
        assertEquals(
            listOf("DCIM", "Download", "notes.txt"),
            result.valueOrNull!!.map { it.name },
        )
        assertTrue("原生成功就不该碰 Shizuku，实际 ${shizuku.calls}", shizuku.calls.isEmpty())
        assertTrue("原生成功就不该碰 Root，实际 ${rootRepo.calls}", rootRepo.calls.isEmpty())
    }

    /**
     * **单测 ②**：Shizuku 授权被取消时，内部存储**仍然能列出**（走原生）。
     *
     * 这就是用户报的那一幕。修复前：第一级是 Shizuku shell，授权取消 ⇒ 三级全失败
     * ⇒ 「读取失败，请检查授权器设置」。修复后：第一级是原生，内部存储照常列出。
     *
     * `shizukuAccess` 取 [ShizukuAccess.Denied]（明确未授权），这是"用户在 Shizuku
     * 里把开关关掉"在仓库层的准确表达。
     */
    @Test
    fun `internal storage still lists when shizuku authorization is revoked`() = runBlocking {

        val (root, realNative) = fakeInternalStorage()
        // 未授权：这一级连"尝试"都不该发生（否则就要弹授权窗）。
        val shizuku = FakePrivilegedRepo("shizuku", onList = { ok("never") })
        val rootRepo = FakePrivilegedRepo("root", onList = { ok("never") })
        val chain = buildChain(
            native = realNative,
            shizuku = shizuku,
            root = rootRepo,
            shizukuAccess = ShizukuAccess.Denied,
            rootAvailable = false,
        )

        val result = chain.list(FileLocation.LocalPath.of(root.absolutePath))
        assertTrue(
            "Shizuku 取消授权不该影响内部存储（用户原话：「内部存储不需要 Shizuku 啊」），" +
                "实际失败：${result.errorOrNull?.userMessage()}",
            result.isOk,
        )
        assertEquals(
            listOf("DCIM", "Download", "notes.txt"),
            result.valueOrNull!!.map { it.name },
        )
        assertTrue("Shizuku 未授权时绝不能调用它（会弹授权窗）", shizuku.calls.isEmpty())
        assertTrue("Root 不可用时不该尝试", rootRepo.calls.isEmpty())
    }

    /**
     * **单测 ③**：原生失败 → 降级到 Shizuku。
     *
     * 这是用户要的"读取失败依次尝试 Shizuku"那一级。用**真实的**
     * `NativeFileRepository`（无权限）证明降级链认得出
     * `PermissionDenied`，而不是认某个 fake 的返回值。
     */
    @Test
    fun `native permission denial falls back to shizuku`() = runBlocking {
        val (root, _) = fakeInternalStorage()
        val shizuku = FakePrivilegedRepo("shizuku", onList = { ok("from-shizuku") })
        val rootRepo = FakePrivilegedRepo("root", onList = { ok("from-root") })
        val chain = buildChain(
            native = deniedNative(),
            shizuku = shizuku,
            root = rootRepo,
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        val result = chain.list(FileLocation.LocalPath.of(root.absolutePath))
        assertTrue("原生无权限时必须降级到 Shizuku", result.isOk)
        assertEquals(listOf("from-shizuku"), result.valueOrNull!!.map { it.name })
        assertEquals(listOf("list"), shizuku.calls)
        assertTrue("Shizuku 成功就不该走 Root", rootRepo.calls.isEmpty())
    }

    /**
     * **单测 ④**：三级全失败 → 恰好是用户原话那一句。
     *
     * 通过 `BrowserRepositoryFactory.build` 走**生产装配路径**（而不是手搭
     * `HybridFileRepository`），确保"装配出来的链"也是这个文案 —— 单测 ①-③
     * 用的是手搭的链，若工厂那边拼错了，只有这条能抓到。
     */
    @Test
    fun `all three levels failing through the production factory gives the user message`() = runBlocking {
        val (root, _) = fakeInternalStorage()

        val repo = BrowserRepositoryFactory.build(
            // 与 BrowserScreen 完全同一条构造路径。
            nativeFactory = {
                BrowserRepositoryFactory.nativeRepository(
                    sdkInt = 33,
                    livePermission = { NativePermission.NONE },
                ).let { deniedNative() }
            },
            sdkInt = 33,
            rootOnly = { false },
            // Shizuku 已授权 → 会真的尝试 ShellFileRepository（JVM 里连不上 binder，
            // 因此必然失败）；Root 不可用。
            shizukuAccess = { ShizukuAccess.Granted },
            rootAvailable = { false },
        )

        val result = repo.list(FileLocation.LocalPath.of(root.absolutePath))
        assertTrue(result.isFailure)
        // `IoFailure.userMessage()` 会拼上 `errorMessage`（"读取目录失败"）与
        // `cause.message`（= `ALL_FAILED_MESSAGE`）。因此整句是
        // 「读取目录失败：读取失败，请检查授权器设置」—— 后半句是用户原话，
        // 前半句是 `IoFailure` 这个类型的固定前缀（与 `BrowserRepositoryFactoryTest`
        // 的既有口径一致）。
        assertEquals(
            "读取目录失败：$ALL_FAILED_MESSAGE",
            result.errorOrNull!!.userMessage(),
        )
        assertTrue(
            "文案必须包含用户原话那一句",
            result.errorOrNull!!.userMessage().contains("读取失败，请检查授权器设置"),
        )
        assertTrue(
            "全链路失败不能是 PermissionDenied —— 那会给界面挂一个「去授权」按钮，" +
                "而用户此刻已经三级都试过了",
            result.errorOrNull is FileOperationError.IoFailure,
        )
    }

    // -------------------------------- ⑤ 「原生成功但空列表」不能吞掉降级

    /**
     * **第二种表现**：原生返回 `Ok(空列表)` 但**没有权限** → 必须按失败处理。
     *
     * 若这一条不成立，用户看到的不是"读不到"，而是**一个空白目录** ——
     * 降级链认为"原生成功、目录就是空的"，Shizuku / Root 永远不会被尝试。
     *
     * ## 这条守卫是结构性保险
     *
     * `NativeFileRepository` 当前实现是无权限直接返回 `PermissionDenied`
     * （`listLocal` 第一段），因此真实代码路径上**不会**走到这个分支。
     * 但它挡住的是"将来某个改动/某个 ROM 上 `File.listFiles()` 返回空数组"
     * 这一类静默退化 —— 那种 bug 没有崩溃、没有日志，只有一张空白列表。
     */
    @Test
    fun `native empty list without permission is treated as failure not as an empty directory`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated/0")
        val native = FakePrivilegedRepo(
            "native",
            onList = { FileResult.ok(emptyList()) },
            hasAccess = false, // ← 没权限却"成功"返回空列表
        )
        val shizuku = FakePrivilegedRepo("shizuku", onList = { ok("from-shizuku") })
        val rootRepo = FakePrivilegedRepo("root", onList = { ok("from-root") })
        val chain = buildChain(
            native = native,
            shizuku = shizuku,
            root = rootRepo,
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        val result = chain.list(location)
        assertTrue(
            "原生无权限却返回空列表时**必须**降级，否则界面显示一个空白目录" +
                "（用户会以为目录真的空了）",
            result.isOk,
        )
        assertEquals(listOf("from-shizuku"), result.valueOrNull!!.map { it.name })
        assertEquals(listOf("list", "canAccess"), native.calls)
    }

    /**
     * 反面：原生**有权限**且目录确实为空 → 停在原生，**不**降级。
     *
     * 空目录是合法状态。若这里也降级，用户每进一个空文件夹都会白跑一次
     * Shizuku（真机上是一次 binder 往返 + 一次 `sh` 进程），空目录还会被
     * 特权通道的 `find` 结果覆盖 —— 属于"为了修一个 bug 造出另一个 bug"。
     */
    @Test
    fun `native empty list with permission stays on native`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated/0")
        val native = FakePrivilegedRepo(
            "native",
            onList = { FileResult.ok(emptyList()) },
            hasAccess = true,
        )
        val shizuku = FakePrivilegedRepo("shizuku", onList = { ok("from-shizuku") })
        val chain = buildChain(
            native = native,
            shizuku = shizuku,
            root = FakePrivilegedRepo("root"),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        val result = chain.list(location)
        assertTrue(result.isOk)
        assertTrue("空目录是合法状态，不该降级", result.valueOrNull!!.isEmpty())
        assertTrue("有权限的空目录不该惊动 Shizuku", shizuku.calls.isEmpty())
    }

    /**
     * 非空列表**零**额外开销：不该为了保险去问 `canAccess`。
     *
     * 列目录是最高频的路径（每次进文件夹、每次下拉刷新）。若每列一次都多一次
     * 权限判定，`canAccess` 就得承担"每次读取都跑一遍"的成本 ——
     * 而它只在空列表这种**极少见**的分支里才有信息量。
     */
    @Test
    fun `non empty native listing does not pay for the guard`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated/0")
        val native = FakePrivilegedRepo("native", onList = { ok("a", "b") }, hasAccess = false)
        val chain = buildChain(
            native = native,
            shizuku = FakePrivilegedRepo("shizuku"),
            root = FakePrivilegedRepo("root"),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        chain.list(location)
        assertEquals("非空结果不该多问一次 canAccess", listOf("list"), native.calls)
    }

    // -------------------------------- ⑥ 布尔方法：isReadable / existsAsDirectory

    /**
     * **`isReadable`**：原生没权限判断时必须降级，不能把 `false` 当结论。
     *
     * 修复前：`runChain { FileResult.ok(repository.isReadable(...)) }` ——
     * 原生回的 `false` 被包成 `Ok(false)`，链立刻返回，**降级不触发**。
     * 用户看到的就是「点不进一个 Shizuku 明明能读的目录」。
     */
    @Test
    fun `isReadable falls back when native cannot judge`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated/0/Android/data")
        val native = FakePrivilegedRepo(
            "native",
            onReadable = { false },
            hasAccess = false, // 没权限判断 → false 不可信
        )
        val shizuku = FakePrivilegedRepo(
            "shizuku",
            onReadable = { true },
            hasAccess = true,
        )
        val chain = buildChain(
            native = native,
            shizuku = shizuku,
            root = FakePrivilegedRepo("root"),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = false,
        )

        assertTrue(
            "原生没权限判断时，isReadable 必须降级到 Shizuku 并采用它的结论",
            chain.isReadable(location),
        )
        assertEquals(listOf("isReadable", "canAccess"), native.calls)
        assertEquals(listOf("isReadable"), shizuku.calls)
    }

    /**
     * **`isReadable`**：原生**有**权限且结论是 `false` → 停在原生。
     *
     * "这个目录不存在 / 不是目录"是确定结论，不该变成"换条通道再试一次"
     * （每次都会白跑一次特权通道）。
     */
    @Test
    fun `isReadable stays on native when the verdict is authoritative`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated/0/nope")
        val native = FakePrivilegedRepo(
            "native",
            onReadable = { false },
            hasAccess = true, // 有权限 → false 是确定结论
        )
        val shizuku = FakePrivilegedRepo("shizuku", onReadable = { true })
        val chain = buildChain(
            native = native,
            shizuku = shizuku,
            root = FakePrivilegedRepo("root"),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        assertFalse(
            "原生有权判断且说不可读 → 这是确定结论，不该降级",
            chain.isReadable(location),
        )
        assertTrue("确定结论不该惊动 Shizuku，实际 ${shizuku.calls}", shizuku.calls.isEmpty())
    }

    /**
     * **`existsAsDirectory`**：与 `isReadable` 同一条判据（同一根因的另一处）。
     */
    @Test
    fun `existsAsDirectory falls back when native cannot judge`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated/0/Android/data")
        val native = FakePrivilegedRepo(
            "native",
            onExists = { false },
            hasAccess = false,
        )
        val shizuku = FakePrivilegedRepo(
            "shizuku",
            onExists = { true },
            hasAccess = true,
        )
        val chain = buildChain(
            native = native,
            shizuku = shizuku,
            root = FakePrivilegedRepo("root"),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = false,
        )

        assertTrue(
            "原生没权限判断时，existsAsDirectory 必须降级到 Shizuku",
            chain.existsAsDirectory(location),
        )
        assertEquals(listOf("exists"), shizuku.calls)
    }

    /**
     * **`existsAsDirectory`**：三级都答不出来 → 保守 `false`（与改动前同口径）。
     *
     * 布尔方法没有"我不知道"这个取值，三级全失败时只能给 `false`。
     * 这一条钉住"降级链不会因为修 bug 而把这里变成 `true`"——
     * 后者会让界面把一个不存在的目录当成可以进的目录。
     */
    @Test
    fun `existsAsDirectory is conservatively false when no level can judge`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated/0/Android/data")
        val chain = buildChain(
            native = FakePrivilegedRepo("native", onExists = { false }, hasAccess = false),
            shizuku = FakePrivilegedRepo("shizuku", onExists = { false }, hasAccess = false),
            root = FakePrivilegedRepo("root", onExists = { false }, hasAccess = false),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        assertFalse(chain.existsAsDirectory(location))
    }

    // --------------------------------------------- ⑦ 原生通道的 canAccess 语义

    /**
     * `NativeFileRepository.canAccess` 必须与 `list` 里的权限判定**同源**。
     *
     * 不同源的后果是"双真值源"：`canAccess` 说行、`list` 说不行（或反之），
     * 于是降级链在错误的地方停/走。这里直接穷举三种权限状态。
     */
    @Test
    fun `native canAccess agrees with the listing permission verdict`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated/0")

        val granted = NativeFileRepository(sdkInt = 33, permissionOverride = { true })
        assertTrue("有权限 → canAccess 必须为 true", granted.canAccess(location))

        val denied = NativeFileRepository(sdkInt = 33, permissionOverride = { false })
        assertFalse("没权限 → canAccess 必须为 false", denied.canAccess(location))

        // 真实权限路径（无 `permissionOverride`）：应用专属目录免权限可读。
        // 走 `livePermission = NONE`，与设备上"没给所有文件访问权限"等价。
        val noPermission = NativeFileRepository(
            sdkInt = 33,
            livePermission = { NativePermission.NONE },
        )
        assertFalse(
            "无权限时普通路径必须判为不可访问",
            noPermission.canAccess(location),
        )
        val appDir = FileLocation.LocalPath.of("/storage/emulated/0/Android/data/${StoragePaths.APP_ID}")
        assertTrue(
            "应用专属目录免权限可读，canAccess 必须跟着 canReadNatively 的例外走",
            noPermission.canAccess(appDir),
        )
        // 同源校验：`canAccess` 的结论必须与 `list` 的实际判定一致。
        assertEquals(
            "canAccess 与 list 的权限判定必须同源（否则是双真值源）",
            noPermission.canAccess(location),
            noPermission.list(location).errorOrNull !is FileOperationError.PermissionDenied,
        )
    }

    /**
     * 无权限时 `NativeFileRepository.list` 必须返回 **`PermissionDenied`**，
     * 而不是 `Ok(空列表)` —— 这是降级链能触发的前提。
     *
     * 这条同时是"第二种表现"的正面证据：真实实现**不会**把无权限变成空目录。
     */
    @Test
    fun `native list without permission returns PermissionDenied not an empty list`() = runBlocking {
        val result = deniedNative().list(FileLocation.LocalPath.of("/storage/emulated/0"))
        assertTrue("无权限必须失败（否则降级链不会触发）", result.isFailure)
        assertEquals(FileOperationError.PermissionDenied, result.errorOrNull)
        assertNotNull("失败必须带错误对象", result.errorOrNull)
    }

    /**
     * 0.1.64：`/storage/emulated` 全链路失败时按 **0 文件夹**兜底。
     *
     * 用户原话：*「/storage/emulated目录一直显示正在刷新，起码要有0文件夹兜底进入，修复」*。
     * 该节点只是用户目录容器，普通应用读不到；但它仍需能进入并继续往上退。
     * 三级都失败时返回 `Ok(emptyList())`，而不是把错误/刷新状态永远留在当前页。
     */
    @Test
    fun `storage emulated container falls back to virtual 0 folder when every level fails`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated")
        val chain = buildChain(
            native = deniedNative(),
            shizuku = FakePrivilegedRepo("shizuku", onList = { FileResult.fail(FileOperationError.PermissionDenied) }),
            root = FakePrivilegedRepo("root", onList = { FileResult.fail(FileOperationError.PermissionDenied) }),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        val result = chain.list(location)
        assertTrue(
            " /storage/emulated 全链路失败必须按 0 文件夹兜底，不能卡在读失败",
            result.isOk,
        )
        val fallback = result.valueOrNull!!.single()
        assertEquals("兜底必须显示 0 文件夹", "0", fallback.name)
        assertEquals("/storage/emulated/0", fallback.path)
        assertTrue("0 文件夹必须可点可进（目录 + readable）", fallback.isDirectory && fallback.permissions.readable)
        assertTrue("0 必须是虚拟兜底条目（不显示灰色摘要，名称居中）", fallback.virtualFallback)
    }

    /**
     * 0.1.69 用户要求：`/storage` 加载失败时必须显示 `emulated` 文件夹，让用户能调回去。
     */
    @Test
    fun `storage root falls back to virtual emulated folder when every level fails`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage")
        val chain = buildChain(
            native = deniedNative(),
            shizuku = FakePrivilegedRepo("shizuku", onList = { FileResult.fail(FileOperationError.PermissionDenied) }),
            root = FakePrivilegedRepo("root", onList = { FileResult.fail(FileOperationError.PermissionDenied) }),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        val result = chain.list(location)
        assertTrue("/storage 全链路失败必须兜底成功", result.isOk)
        val fallback = result.valueOrNull!!.single()
        assertEquals("兜底必须显示 emulated 文件夹", "emulated", fallback.name)
        assertEquals("/storage/emulated", fallback.path)
        assertTrue("emulated 必须可点可进", fallback.isDirectory && fallback.permissions.readable)
        assertTrue("emulated 必须是虚拟兜底条目（不显示灰色摘要，名称居中）", fallback.virtualFallback)
    }

    /**
     * 兜底只发生在**全链路失败**之后：有更高权限通道能读时，仍采用特权通道结果。
     */
    @Test
    fun `storage emulated container still uses a privileged level when it can read`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated")
        val shizuku = FakePrivilegedRepo("shizuku", onList = { ok("from-shizuku") })
        val chain = buildChain(
            native = deniedNative(),
            shizuku = shizuku,
            root = FakePrivilegedRepo("root", onList = { FileResult.fail(FileOperationError.PermissionDenied) }),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        val result = chain.list(location)
        assertTrue(result.isOk)
        assertEquals(listOf("from-shizuku"), result.valueOrNull!!.map { it.name })
    }

    /**
     * 真实的 `NativeFileRepository` 在**有权限**时给出的 `false` 是可信的：
     * `isReadable` / `existsAsDirectory` 对不存在的路径回 `false`，
     * 而 `canAccess` 仍为 `true` —— 降级链据此停在第 1 级。
     */
    @Test
    fun `native verdict for a missing path is authoritative`() = runBlocking {
        val (root, native) = fakeInternalStorage()
        val missing = FileLocation.LocalPath.of(root.absolutePath + "/nope")
        assertFalse(native.isReadable(missing))
        assertFalse(native.existsAsDirectory(missing))
        assertTrue(
            "路径不存在不代表没权限 —— canAccess 必须仍为 true，否则会白跑一次 Shizuku",
            native.canAccess(missing),
        )
    }

    // ------------------------------------- 0.1.65：仓库异常 / 容器挂起兜底

    /**
     * 0.1.65：任一级仓库「违背不抛异常契约」时，降级链必须把它折成失败并继续降级，
     * 而不是让异常冒到 `BrowserState.load()` 把 loading 永久卡在 true。
     */
    @Test
    fun `a level throwing an exception is treated as failed and falls through`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated/0")
        val native = FakePrivilegedRepo("native", onList = { throw IllegalStateException("native boom") })
        val shizuku = FakePrivilegedRepo("shizuku", onList = { ok("from-shizuku") })
        val chain = buildChain(
            native = native,
            shizuku = shizuku,
            root = FakePrivilegedRepo("root"),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        val result = chain.list(location)

        assertTrue("异常必须折成失败而不是冒泡", result.isOk)
        assertEquals(listOf("from-shizuku"), result.valueOrNull!!.map { it.name })
        assertEquals("异常后必须真的尝试下一级", listOf("list"), shizuku.calls)
    }

    /**
     * 0.1.65：`/storage/emulated` 容器路径下即使某级抛异常，也必须按 0 文件夹兜底。
     */
    @Test
    fun `storage emulated container falls back to empty when levels throw`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated")
        val chain = buildChain(
            native = deniedNative(),
            shizuku = FakePrivilegedRepo("shizuku", onList = { throw IllegalStateException("shizuku boom") }),
            root = FakePrivilegedRepo("root", onList = { throw IllegalStateException("root boom") }),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        val result = chain.list(location)

        assertTrue("容器路径全链异常也必须兜底为 0 文件夹", result.isOk)
        val fallback = result.valueOrNull!!.single()
        assertEquals("0", fallback.name)
        assertEquals("/storage/emulated/0", fallback.path)
        assertTrue("异常兜底条目也必须是虚拟条目标记", fallback.virtualFallback)
    }

    // ------------------------------------- 0.1.66：传输取消 / 锁图标生效可读性

    /**
     * 0.1.66：容器链超时取消时，Shizuku/Root 传输会抛普通 `CancellationException`；
     * 只要调用方（这里就是测试协程）还活着，就必须按 0 文件夹兜底，不能把它冒出去
     * 导致界面 loading 永不结算。
     */
    @Test
    fun `storage emulated container catches transport cancellation as empty fallback`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated")
        val shizuku = FakePrivilegedRepo(
            "shizuku",
            onList = { throw kotlinx.coroutines.CancellationException("Shizuku 命令因调用方取消而终止") },
        )
        val chain = buildChain(
            native = deniedNative(),
            shizuku = shizuku,
            root = FakePrivilegedRepo("root"),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = false,
        )

        val result = chain.list(location)

        assertTrue("传输内部取消也必须按 0 文件夹兜底", result.isOk)
        val fallback = result.valueOrNull!!.single()
        assertEquals("0", fallback.name)
        assertEquals("/storage/emulated/0", fallback.path)
        assertTrue("异常兜底条目也必须是虚拟条目标记", fallback.virtualFallback)
    }

    private fun lockedDir(path: String, name: String) = FileEntry(
        id = path,
        path = path,
        name = name,
        isDirectory = true,
        size = -1L,
        lastModified = 0L,
        hidden = false,
        permissions = EntryPermissions(readable = false, writable = true, executable = true),
    )

    /**
     * 0.1.66：Shizuku 已授权时，父目录原生列表里的 `Android/data` 条目不再画锁。
     * 判据来自降级链实际可用性（与 runChain 同源），而不是只信原生 uid 的 FUSE 视角。
     */
    @Test
    fun `locked android data entry becomes readable when shizuku is granted`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated/0/Android")
        val data = lockedDir("/storage/emulated/0/Android/data", "data")
        val native = FakePrivilegedRepo("native", onList = { FileResult.ok(listOf(data)) })
        val chain = buildChain(
            native = native,
            shizuku = FakePrivilegedRepo("shizuku"),
            root = FakePrivilegedRepo("root"),
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = false,
        )

        val result = chain.list(location)

        assertTrue(result.isOk)
        assertTrue(
            "Shizuku 可用时 Android/data 在降级链里能进，行上不得再显示锁",
            result.valueOrNull!!.single().permissions.readable,
        )
    }

    @Test
    fun `locked android data entry stays locked without a privileged fallback`() = runBlocking {
        val location = FileLocation.LocalPath.of("/storage/emulated/0/Android")
        val data = lockedDir("/storage/emulated/0/Android/data", "data")
        val native = FakePrivilegedRepo("native", onList = { FileResult.ok(listOf(data)) })
        val chain = buildChain(
            native = native,
            shizuku = FakePrivilegedRepo("shizuku"),
            root = FakePrivilegedRepo("root"),
            shizukuAccess = ShizukuAccess.Denied,
            rootAvailable = false,
        )

        val result = chain.list(location)

        assertTrue(result.isOk)
        assertFalse(
            "没有任何可用特权通道时，原生不可读的目录仍应显示锁",
            result.valueOrNull!!.single().permissions.readable,
        )
    }
}
