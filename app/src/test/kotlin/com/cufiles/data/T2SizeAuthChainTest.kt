package com.cufiles.data

import com.cufiles.core.DirectorySizeCache
import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/**
 * **文件夹大小必须走授权链**（1.7.1 用户第 ⑦ 条）。
 *
 * ## 用户原话
 *
 * > *「文件夹大小读取失败或不读时什么都不显示，不要显示 -，还有你没有对这个读取
 * > 也做授权里的读取顺序（注意开启仅 root 则全部用 root 读取，反正就是行为完全
 * > 跟随授权分组里的逻辑）」*
 *
 * ## 这条需求为什么是"架构问题"而不是"改个调用"
 *
 * 1.7.0 的 `core/DirectorySize.kt` 自己 `File.listFiles()` 递归，于是：
 *
 * | 用户的授权设置 | 列表怎么读 | 1.7.0 的大小怎么算 |
 * |---|---|---|
 * | 原生 | 原生 | 原生 ✅ |
 * | Shizuku | 原生 → Shizuku | **原生** ❌ |
 * | 仅使用 Root | **只用 Root** | **原生** ❌ |
 *
 * 修法：把「算一棵树多大」变成 [FileRepository.statTree]，由
 * `HybridFileRepository` 用**与 `list()` 相同的** `runChain` 实现 —— 于是"行为完全
 * 跟随授权分组"是**结构性**成立的，而不是两处各写一遍碰巧一致。
 *
 * 这个测试文件钉的就是那条结构性质：**用哪条通道**、**什么时候降级**、
 * **失败时界面拿到的到底是什么**（`null` ⇒ 副标题只剩日期）。
 */
class T2SizeAuthChainTest {

    private val root = FileLocation.LocalPath.of("/storage/emulated/0")
    private val limits = DirectorySizeLimits()

    /** 记录"我的 statTree 被调了几次"的假通道。 */
    private class RecordingRepository(
        private val result: (FileLocation) -> FileResult<DirectorySizeResult>,
    ) : FileRepository {
        var statCalls = 0
        var listCalls = 0

        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<FileEntry>> {
            listCalls++
            return FileResult.fail(FileOperationError.Unsupported)
        }

        override suspend fun existsAsDirectory(location: FileLocation): Boolean = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ): FileResult<FileEntry> = FileResult.fail(FileOperationError.Unsupported)

        override fun localPathOf(location: FileLocation): String? =
            (location as? FileLocation.LocalPath)?.path

        override suspend fun statTree(
            location: FileLocation,
            limits: DirectorySizeLimits,
        ): FileResult<DirectorySizeResult> {
            statCalls++
            return result(location)
        }
    }

    private fun okTree(bytes: Long, unreadable: Int = 0) =
        FileResult.ok(
            DirectorySizeResult(
                bytes = bytes,
                files = 1,
                directories = 1,
                unreadable = unreadable,
            ),
        )

    private fun hybrid(
        native: FileRepository,
        shizuku: FileRepository,
        root: FileRepository,
        rootOnly: Boolean = false,
        shizukuAccess: ShizukuAccess = ShizukuAccess.Denied,
        rootAvailable: Boolean = false,
    ): HybridFileRepository = HybridFileRepository(
        native = { native },
        shizuku = { shizuku },
        root = { root },
        rootOnly = { rootOnly },
        shizukuPermission = { shizukuAccess },
        rootAvailable = { rootAvailable },
        nativeAvailable = { true },
    )

    // ------------------------------------------------------------ 仅使用 Root

    /**
     * **「开启仅 Root 则全部用 Root 读取」** —— 用户原话里点得最明确的一句。
     *
     * 判据不止"最终结果来自 Root"，还要钉住**原生一次都没被调用**：早期实现是
     * "先问原生、失败再问 Root"，那种形状在 Root 能读的目录上会先白付一次原生遍历
     * （几万个 stat），而且与 `list()` 的"仅 Root 不降级"语义不一致。
     */
    @Test
    fun `root only mode goes straight to root and never touches native`() = runBlocking {
        val native = RecordingRepository { okTree(1_000) }
        val shizuku = RecordingRepository { okTree(2_000) }
        val rootRepo = RecordingRepository { okTree(3_000) }
        val repository = hybrid(
            native = native,
            shizuku = shizuku,
            root = rootRepo,
            rootOnly = true,
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        val result = repository.statTree(root, limits)

        assertTrue(result.isOk)
        assertEquals("★ 大小必须来自 Root", 3_000L, result.valueOrNull?.bytes)
        assertEquals("★ 原生一次都不许被调用（仅 Root 不降级）", 0, native.statCalls)
        assertEquals("Shizuku 也不许被调用", 0, shizuku.statCalls)
        assertEquals(1, rootRepo.statCalls)
    }

    /** 仅 Root + Root 不可用 ⇒ 统一失败文案，**不许**退回原生。 */
    @Test
    fun `root only mode fails loudly instead of falling back to native`() = runBlocking {
        val native = RecordingRepository { okTree(1_000) }
        val repository = hybrid(
            native = native,
            shizuku = RecordingRepository { okTree(2_000) },
            root = RecordingRepository { okTree(3_000) },
            rootOnly = true,
            rootAvailable = false,
        )

        val result = repository.statTree(root, limits)

        assertTrue(result.isFailure)
        assertEquals("★ 不许退回原生", 0, native.statCalls)
        // 与 list() 同一条失败文案（用户能看懂的那一句）。
        assertEquals(ALL_FAILED_MESSAGE, result.errorOrNull?.userMessage()?.substringAfterLast("："))
    }

    // ------------------------------------------------------------ 混合模式的三级降级

    /** 原生读不到 ⇒ 降级到 Shizuku；大小应当来自 Shizuku 的那一份。 */
    @Test
    fun `native failure falls back to shizuku`() = runBlocking {
        val native = RecordingRepository { FileResult.fail(FileOperationError.PermissionDenied) }
        val shizuku = RecordingRepository { okTree(5_000) }
        val repository = hybrid(
            native = native,
            shizuku = shizuku,
            root = RecordingRepository { okTree(9_000) },
            shizukuAccess = ShizukuAccess.Granted,
        )

        val result = repository.statTree(root, limits)

        assertEquals(1, native.statCalls)
        assertEquals(1, shizuku.statCalls)
        assertEquals(5_000L, result.valueOrNull?.bytes)
    }

    /** Shizuku 未授权 ⇒ **跳过**该级（不弹窗、不重复授权），直接问 Root。 */
    @Test
    fun `denied shizuku is skipped without being asked`() = runBlocking {
        val shizuku = RecordingRepository { okTree(5_000) }
        val rootRepo = RecordingRepository { okTree(7_000) }
        val repository = hybrid(
            native = RecordingRepository { FileResult.fail(FileOperationError.PermissionDenied) },
            shizuku = shizuku,
            root = rootRepo,
            shizukuAccess = ShizukuAccess.Denied,
            rootAvailable = true,
        )

        val result = repository.statTree(root, limits)

        assertEquals("★ 未授权的通道一次都不许调用（用户第 ① 条：不要重复授权）", 0, shizuku.statCalls)
        assertEquals(7_000L, result.valueOrNull?.bytes)
    }

    /**
     * **「读不全就降级」**：原生能 stat 根目录、但进不去某些子目录。
     *
     * 这是本任务特有的一条：`list()` 用 `FileResult` 表达成败，而树统计可能
     * "成功但读不全"（`unreadable > 0`）。若把它当成"原生成功"，降级链会停在第 1 级，
     * 用户永远看不到 Shizuku/Root 能算出的真值 —— 而 `Android/data` 正是这种目录。
     */
    @Test
    fun `a partial native result keeps falling back to a privileged channel`() = runBlocking {
        val native = RecordingRepository { okTree(24, unreadable = 3) }
        val shizuku = RecordingRepository { okTree(70_000_000) }
        val repository = hybrid(
            native = native,
            shizuku = shizuku,
            root = RecordingRepository { okTree(1) },
            shizukuAccess = ShizukuAccess.Granted,
        )

        val result = repository.statTree(root, limits)

        assertEquals(1, native.statCalls)
        assertEquals("★ 原生读不全 ⇒ 必须继续降级", 1, shizuku.statCalls)
        assertEquals(70_000_000L, result.valueOrNull?.bytes)
    }

    /**
     * 但**没有**更高级通道可用时，部分结果必须被采纳 —— 不许把它变成"什么都读不到"。
     *
     * 否则在没有 Shizuku / Root 的设备上，一个"能读 90%、有 2 个子目录没权限"的目录
     * 会从「>1.2GB」退化成**什么都不显示**。那是**过度降级**，比显示下界更糟。
     */
    @Test
    fun `a partial native result is kept when no better channel exists`() = runBlocking {
        val repository = hybrid(
            native = RecordingRepository { okTree(4_096, unreadable = 2) },
            shizuku = RecordingRepository { okTree(1) },
            root = RecordingRepository { okTree(1) },
            shizukuAccess = ShizukuAccess.Denied,
            rootAvailable = false,
        )

        val result = repository.statTree(root, limits)

        assertTrue("部分结果必须被采纳，不能变成失败", result.isOk)
        assertEquals(4_096L, result.valueOrNull?.bytes)
        assertTrue("它是下界（unreadable > 0 ⇒ 显示 >）", result.valueOrNull?.partial == true)
    }

    /** 三级全失败 ⇒ 统一失败文案（与 list() 同口径）。 */
    @Test
    fun `all channels failing yields the shared failure message`() = runBlocking {
        val repository = hybrid(
            native = RecordingRepository { FileResult.fail(FileOperationError.PermissionDenied) },
            shizuku = RecordingRepository { FileResult.fail(FileOperationError.PermissionDenied) },
            root = RecordingRepository { FileResult.fail(FileOperationError.PermissionDenied) },
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )

        val result = repository.statTree(root, limits)

        assertTrue(result.isFailure)
        assertTrue(
            "全失败时必须是那句用户看得懂的话：${result.errorOrNull?.userMessage()}",
            result.errorOrNull?.userMessage()?.contains(ALL_FAILED_MESSAGE) == true,
        )
    }

    // ------------------------------------------------------------ 界面拿到的到底是什么

    /**
     * **失败时界面什么都不显示**（用户第 ⑦ 条的后半句）。
     *
     * 这条走的是"缓存 → 副标题"那条真实链路：`DirectorySizeCache.sizeText` 返回
     * `null`，`rememberEntrySubtitle` 便只画日期（见 `BrowserPane`）。
     *
     * ⚠️ 这里断言的是 `null`，**不是** `SizeText.UNKNOWN`（`—`）—— 后者是 1.7.0 的
     * 行为，用户明确要求去掉。
     */
    @Test
    fun `the ui receives null instead of a dash when the chain fails`() = runBlocking {
        val repository = hybrid(
            native = RecordingRepository { FileResult.fail(FileOperationError.PermissionDenied) },
            shizuku = RecordingRepository { FileResult.fail(FileOperationError.PermissionDenied) },
            root = RecordingRepository { FileResult.fail(FileOperationError.PermissionDenied) },
            shizukuAccess = ShizukuAccess.Granted,
            rootAvailable = true,
        )
        val cache = DirectorySizeCache()
        cache.bind(repository)

        assertNull("★ 读不到 ⇒ 副标题只能有日期", cache.sizeText("/storage/emulated/0/Android"))
        assertEquals("失败的路径不进缓存", 0, cache.cachedCount())
    }

    /** 成功时缓存给出的是格式化文本（与 1.7.0 同口径）。 */
    @Test
    fun `a successful chain yields the formatted text`() = runBlocking {
        val repository = hybrid(
            native = RecordingRepository { okTree(2048) },
            shizuku = RecordingRepository { okTree(1) },
            root = RecordingRepository { okTree(1) },
        )
        val cache = DirectorySizeCache()
        cache.bind(repository)

        assertEquals("2KB", cache.sizeText("/storage/emulated/0/DCIM"))
        assertEquals("2KB", cache.peek("/storage/emulated/0/DCIM"))
    }
}

/**
 * **原生通道**的 `statTree`：真的走磁盘（JUnit `TemporaryFolder`），
 * 但不需要模拟器、也不污染用户存储。
 *
 * 钉住两件事：
 * 1. 递归求和正确（含子目录、零字节文件）；
 * 2. **无权限 ⇒ 失败**（不是 `0B`）—— 那正是"读不到就什么都不显示"的数据侧前提。
 */
class NativeStatTreeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun repository(allowed: Boolean = true) = NativeFileRepository(
        sdkInt = 33,
        hasManageStorage = allowed,
        permissionOverride = { allowed },
        // 显式给空挂载表 = 不启用伪文件系统过滤。理由见 `NativeFileRepository.mountTypes`：
        // 单测里的临时目录落在**宿主机** /tmp（常常是 tmpfs），真读宿主 mountinfo
        // 会把它们误判成伪文件系统。过滤逻辑由 `T2PseudoFilesystemTest` 单独钉。
        mountTypes = { emptyMap() },
    )

    @Test
    fun `native stat sums the whole tree`() = runBlocking {
        val root = tempFolder.newFolder("home")
        File(root, "a.bin").writeBytes(ByteArray(1_000))
        File(root, "empty.bin").writeBytes(ByteArray(0))
        val sub = File(root, "sub").apply { mkdirs() }
        File(sub, "b.bin").writeBytes(ByteArray(2_000))
        val deep = File(sub, "deep").apply { mkdirs() }
        File(deep, "c.bin").writeBytes(ByteArray(4_000))

        val result = repository().statTree(FileLocation.LocalPath.of(root.absolutePath))

        assertTrue(result.isOk)
        val value = result.valueOrNull!!
        assertEquals("1KB + 2KB + 4KB = 7KB", 7_000L, value.bytes)
        assertEquals(4, value.files)
        assertEquals(2, value.directories)
        assertEquals("6.84KB", value.sizeText())
    }

    @Test
    fun `native stat reports a failure instead of zero bytes when unreadable`() = runBlocking {
        val root = tempFolder.newFolder("locked")
        val result = repository(allowed = false).statTree(FileLocation.LocalPath.of(root.absolutePath))

        assertTrue("无权限必须是失败，而不是 Ok(0B)", result.isFailure)
        assertEquals(FileOperationError.PermissionDenied::class, result.errorOrNull!!::class)
    }
}

/**
 * **特权通道**的 `statTree`：一条命令 + 设备端累加。
 *
 * 用假传输层钉住"命令形状"与"输出解析"，真机验证另见 `docs/T2-SIZE-AUTHCHAIN.md`。
 */
class ShellStatTreeTest {

    private class FakeTransport(
        override val method: GrantMethod = GrantMethod.SHIZUKU,
        val handler: (String) -> ShellResult,
    ) : ShellTransport {
        val executed = ArrayList<String>()
        override val describe: String get() = "Fake($method)"
        override suspend fun exec(command: String, timeoutMs: Long): ShellResult {
            executed.add(command)
            return handler(command)
        }
    }

    private fun ok(stdout: String = "", exit: Int = 0) = ShellResult(exit, stdout)

    @Test
    fun `stat tree sends one command and parses the three numbers`() = runBlocking {
        val transport = FakeTransport { command ->
            if (command.contains("test -d")) ok("46950362|18536|427\n") else ok()
        }
        val repository = ShellFileRepository(transport)

        val result = repository.statTree(
            FileLocation.LocalPath.of("/storage/emulated/0/1"),
            DirectorySizeLimits(),
        )

        assertTrue(result.isOk)
        val value = result.valueOrNull!!
        assertEquals(46_950_362L, value.bytes)
        assertEquals(18536, value.files)
        assertEquals(427, value.directories)
        assertEquals("44.8MB", value.sizeText())
        // **一条命令**：特权通道上每次 exec 都是一次 fork/exec（Shizuku 还多一次 binder 往返）。
        assertEquals("★ 必须一条命令算完，而不是递归 list()", 1, transport.executed.size)
        assertTrue(
            "命令里必须带 find -printf（零 fork）",
            transport.executed.single().contains("-printf"),
        )
        // ⚠️ 1.7.2 用户第 ③ 条：**默认口径下没有 `head`**（条目数不设限）。
        // 这条断言从"必须有 head"倒过来了 —— 它是本需求的直接判据：
        // 只要 `head` 还在，6 万项以上的目录就永远只能给出下界。
        assertTrue(
            "★ 默认口径下命令里**不能**有 head（否则大目录永远是下界）",
            !transport.executed.single().contains("head -n"),
        )
    }

    /**
     * **1.7.2：7 万项、find 正常结束 ⇒ 精确值，不是下界**。
     *
     * 1.7.1 里同样的输出会被 `files + directories > maxEntries(60000)` 判成
     * 截断并渲染成 `>…` —— 用户要的正是把这个"假下界"消掉。
     */
    @Test
    fun `a complete walk beyond the old cap is not a lower bound`() = runBlocking {
        val transport = FakeTransport {
            ok("9000000000|70001|0|0\n")
        }
        val repository = ShellFileRepository(transport)

        val value = repository.statTree(FileLocation.LocalPath.of("/huge"), DirectorySizeLimits()).valueOrNull!!

        assertTrue("★ 算完了就不是下界（1.7.1 会误报 >）", !value.partial)
        assertTrue(!value.sizeText()!!.startsWith(">"))
    }

    /** `find` 真的没走完（退出码非 0）⇒ **仍然是下界** —— 诚实性没丢。 */
    @Test
    fun `a killed walk is still a lower bound`() = runBlocking {
        val transport = FakeTransport {
            ok("9000000000|70000|0|1\n")
        }
        val repository = ShellFileRepository(transport)

        val value = repository.statTree(FileLocation.LocalPath.of("/huge"), DirectorySizeLimits()).valueOrNull!!

        assertTrue("find 非 0 ⇒ 没算完 ⇒ 下界", value.partial)
        assertTrue(value.sizeText()!!.startsWith(">"))
    }

    /** 显式传入的有限上限仍然生效（单测 / 未来的设置项需要它）。 */
    @Test
    fun `an explicit entry cap is still detected as truncation`() = runBlocking {
        val transport = FakeTransport {
            ok("9000000000|1001|0|0\n")
        }
        val repository = ShellFileRepository(transport)

        val value = repository
            .statTree(FileLocation.LocalPath.of("/huge"), DirectorySizeLimits(maxEntries = 1_000))
            .valueOrNull!!

        assertTrue("显式上限 ⇒ 仍然截断", value.partial)
        assertTrue("截断 ⇒ 显示下界", value.sizeText()!!.startsWith(">"))
    }

    @Test
    fun `unparsable output is a failure not a zero`() = runBlocking {
        // 命令被 timeout 杀掉 / 通道提前退出 ⇒ 没有那一行结果。
        val transport = FakeTransport { ok("") }
        val repository = ShellFileRepository(transport)

        val result = repository.statTree(FileLocation.LocalPath.of("/x"), DirectorySizeLimits())

        assertTrue("解析不出 ⇒ 失败（界面什么都不显示），不许猜一个 0", result.isFailure)
    }

    @Test
    fun `not a directory maps to the dedicated error`() = runBlocking {
        val transport = FakeTransport { command ->
            when {
                command.contains("test -d") && command.contains("test -e") -> ok("")
                command.contains("test -d") -> ok("", exit = ShellFileRepository.EXIT_NOT_DIRECTORY)
                else -> ok("", exit = 1)
            }
        }
        val repository = ShellFileRepository(transport)

        val result = repository.statTree(FileLocation.LocalPath.of("/x"), DirectorySizeLimits())

        assertTrue(result.isFailure)
    }
}
