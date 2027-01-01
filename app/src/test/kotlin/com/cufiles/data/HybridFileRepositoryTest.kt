package com.cufiles.data

import com.cufiles.core.FileLocation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **混合读取架构**的测试（1.5.0 用户第 7 条）。
 *
 * ## 这一组测试在守什么
 *
 * 用户对这条需求的措辞里有两个"必须"，都是**行为约束**而不是 UI 细节：
 *
 * > *「默认系统原生读取，读不到或未授权用 Shizuku 读，读不到或未授权用 Root 读，
 * > 都读取失败显示读取失败，请检查授权器设置，**注意不要重复授权（尤其是 Shizuku）**」*
 *
 * 因此下面的断言分三类：
 * 1. **降级顺序**：原生 → Shizuku → Root，任一级成功就停；
 * 2. **绝不重复授权**：每一级在降级前都先问权限；`explicit == false`（问不出来）
 *    绝不当作"未授权"去弹窗；
 * 3. **全失败文案**：恰好是 `ALL_FAILED_MESSAGE`，不是三个错误拼起来的。
 *
 * 三级仓库全部是 fake，**不碰 shell、不碰网络**。
 */
class HybridFileRepositoryTest {

    // ---------------- 三级 fake 仓库 ----------------

    /**
     * 一个可编程的 [FileRepository]。
     *
     * 只实现测试真正用到的三个方法；其余给"不支持"的默认实现 ——
     * 这样任何"意外走到了不支持的方法"都会立刻暴露成断言失败，而不是静默通过。
     */
    private class ScriptedRepository(
        val label: String,
        var onList: (FileLocation) -> FileResult<List<FileEntry>> = { FileResult.ok(emptyList()) },
        var onExists: (FileLocation) -> Boolean = { false },
        var onCreate: (FileLocation, String, Boolean) -> FileResult<FileEntry> =
            { _, _, _ -> FileResult.fail(FileOperationError.PermissionDenied) },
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
            return onCreate(parent, name, directory)
        }

        override fun localPathOf(location: FileLocation): String? = "/local/${label}"

        override suspend fun isReadable(location: FileLocation): Boolean {
            calls += "isReadable"
            return onExists(location)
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

    private fun denied(): FileResult<List<FileEntry>> =
        FileResult.fail(FileOperationError.PermissionDenied)

    private val location = FileLocation.LocalPath.of("/storage/emulated/0")

    private fun hybrid(
        native: ScriptedRepository,
        shizuku: ScriptedRepository,
        root: ScriptedRepository,
        rootOnly: Boolean = false,
        shizukuAccess: ShizukuAccess = ShizukuAccess.Granted,
        rootAvailable: Boolean = true,
        nativeAvailable: Boolean = true,
        onFallback: (HybridStep, FileOperationError) -> Unit = { _, _ -> },
    ) = HybridFileRepository(
        native = { native },
        shizuku = { shizuku },
        root = { root },
        rootOnly = { rootOnly },
        shizukuPermission = { shizukuAccess },
        rootAvailable = { rootAvailable },
        nativeAvailable = { nativeAvailable },
        onFallback = onFallback,
    )

    // ---------------- 降级顺序 ----------------

    @Test
    fun `native success stops the chain`() = runBlocking {
        val native = ScriptedRepository("native", onList = { ok("a", "b") })
        val shizuku = ScriptedRepository("shizuku", onList = { ok("s") })
        val root = ScriptedRepository("root", onList = { ok("r") })
        val repo = hybrid(native, shizuku, root)

        val result = repo.list(location)
        assertTrue(result.isOk)
        assertEquals(listOf("a", "b"), result.valueOrNull!!.map { it.name })
        assertEquals("原生成功就不该继续降级", listOf("list"), native.calls)
        assertTrue("Shizuku 不该被调用", shizuku.calls.isEmpty())
        assertTrue("Root 不该被调用", root.calls.isEmpty())
    }

    @Test
    fun `native failure falls back to shizuku`() = runBlocking {
        val native = ScriptedRepository("native", onList = { denied() })
        val shizuku = ScriptedRepository("shizuku", onList = { ok("from-shizuku") })
        val root = ScriptedRepository("root", onList = { ok("from-root") })
        val repo = hybrid(native, shizuku, root)

        val result = repo.list(location)
        assertTrue(result.isOk)
        assertEquals(listOf("from-shizuku"), result.valueOrNull!!.map { it.name })
        assertEquals(listOf("list"), shizuku.calls)
        assertTrue("Shizuku 成功就不该走 Root", root.calls.isEmpty())
    }

    @Test
    fun `shizuku failure falls back to root`() = runBlocking {
        val native = ScriptedRepository("native", onList = { denied() })
        val shizuku = ScriptedRepository("shizuku", onList = { denied() })
        val root = ScriptedRepository("root", onList = { ok("from-root") })
        val repo = hybrid(native, shizuku, root)

        val result = repo.list(location)
        assertTrue(result.isOk)
        assertEquals(listOf("from-root"), result.valueOrNull!!.map { it.name })
    }

    @Test
    fun `all three failing returns the exact user message`() = runBlocking {
        val native = ScriptedRepository("native", onList = { denied() })
        val shizuku = ScriptedRepository("shizuku", onList = { denied() })
        val root = ScriptedRepository("root", onList = { denied() })
        val repo = hybrid(native, shizuku, root)

        val result = repo.list(location)
        assertTrue(result.isFailure)
        // 用户原话那一句，且**不是** PermissionDenied（那个会挂「去授权」按钮）。
        assertTrue(result.errorOrNull is FileOperationError.IoFailure)
        assertEquals(
            "读取目录失败：$ALL_FAILED_MESSAGE",
            result.errorOrNull!!.userMessage(),
        )
    }

    @Test
    fun `all failed message constant is exactly what the user asked for`() {
        // 钉死文案本身：这是用户原话，改了就是改需求。
        assertEquals("读取失败，请检查授权器设置", ALL_FAILED_MESSAGE)
    }

    @Test
    fun `fallback callback reports each failing step`() = runBlocking {
        val native = ScriptedRepository("native", onList = { denied() })
        val shizuku = ScriptedRepository("shizuku", onList = { denied() })
        val root = ScriptedRepository("root", onList = { denied() })
        val steps = mutableListOf<HybridStep>()
        val repo = hybrid(native, shizuku, root, onFallback = { step, _ -> steps += step })

        repo.list(location)
        assertEquals(listOf(HybridStep.NATIVE, HybridStep.SHIZUKU, HybridStep.ROOT), steps)
    }

    // ---------------- 仅用 Root ----------------

    @Test
    fun `root only mode goes straight to root`() = runBlocking {
        val native = ScriptedRepository("native", onList = { ok("n") })
        val shizuku = ScriptedRepository("shizuku", onList = { ok("s") })
        val root = ScriptedRepository("root", onList = { ok("r") })
        val repo = hybrid(native, shizuku, root, rootOnly = true)

        val result = repo.list(location)
        assertEquals(listOf("r"), result.valueOrNull!!.map { it.name })
        assertTrue("仅 Root 模式绝不能碰原生", native.calls.isEmpty())
        assertTrue("仅 Root 模式绝不能碰 Shizuku", shizuku.calls.isEmpty())
    }

    @Test
    fun `root only mode does not fall back when root fails`() = runBlocking {
        val native = ScriptedRepository("native", onList = { ok("n") })
        val shizuku = ScriptedRepository("shizuku", onList = { ok("s") })
        val root = ScriptedRepository("root", onList = { denied() })
        val repo = hybrid(native, shizuku, root, rootOnly = true)

        val result = repo.list(location)
        assertTrue(result.isFailure)
        assertEquals("读取目录失败：$ALL_FAILED_MESSAGE", result.errorOrNull!!.userMessage())
        assertTrue("用户要求只用 Root，绝不能悄悄退回原生", native.calls.isEmpty())
        assertTrue("用户要求只用 Root，绝不能悄悄退回 Shizuku", shizuku.calls.isEmpty())
    }

    @Test
    fun `root only mode fails fast when root unavailable`() = runBlocking {
        val native = ScriptedRepository("native", onList = { ok("n") })
        val shizuku = ScriptedRepository("shizuku", onList = { ok("s") })
        val root = ScriptedRepository("root", onList = { ok("r") })
        val repo = hybrid(native, shizuku, root, rootOnly = true, rootAvailable = false)

        val result = repo.list(location)
        assertTrue(result.isFailure)
        assertTrue("Root 不可用时连尝试都不该做", root.calls.isEmpty())
        assertTrue(native.calls.isEmpty())
    }

    // ---------------- 绝不重复授权（核心） ----------------

    @Test
    fun `shizuku denied is skipped without being used`() = runBlocking {
        // 未授权 → 跳过该级（要用它就得弹窗，而用户没要求在浏览时弹窗）。
        val native = ScriptedRepository("native", onList = { denied() })
        val shizuku = ScriptedRepository("shizuku", onList = { ok("s") })
        val root = ScriptedRepository("root", onList = { ok("r") })
        val repo = hybrid(native, shizuku, root, shizukuAccess = ShizukuAccess.Denied)

        val result = repo.list(location)
        assertEquals(listOf("r"), result.valueOrNull!!.map { it.name })
        assertTrue(
            "Shizuku 未授权时绝不能调用它（否则就要弹授权窗）",
            shizuku.calls.isEmpty(),
        )
    }

    @Test
    fun `shizuku pending is tried instead of skipped and never requests a grant`() = runBlocking {
        // 0.1.66：Pending（binder 已到、attach 未完成）不是「未授权」。降级链按
        // 原生 → Shizuku → Root 顺序真的试一次，由通道层自己等 attach；绝不弹授权窗。
        val native = ScriptedRepository("native", onList = { denied() })
        val shizuku = ScriptedRepository("shizuku", onList = { ok("s") })
        val root = ScriptedRepository("root", onList = { ok("r") })
        val repo = hybrid(native, shizuku, root, shizukuAccess = ShizukuAccess.Pending)

        val result = repo.list(location)
        assertEquals(listOf("s"), result.valueOrNull!!.map { it.name })
        assertEquals("必须真的尝试 Shizuku 级别", listOf("list"), shizuku.calls)
        assertTrue("Shizuku 成功就不该走 Root", root.calls.isEmpty())
    }

    @Test
    fun `shizuku unknown is skipped without being used`() = runBlocking {
        // 问不出来（binder 刚断开 / attach 未完成）**绝不能**当成"未授权"。
        val native = ScriptedRepository("native", onList = { denied() })
        val shizuku = ScriptedRepository("shizuku", onList = { ok("s") })
        val root = ScriptedRepository("root", onList = { ok("r") })
        val repo = hybrid(native, shizuku, root, shizukuAccess = ShizukuAccess.Unknown)

        val result = repo.list(location)
        assertEquals(listOf("r"), result.valueOrNull!!.map { it.name })
        assertTrue(
            "结论未知时必须跳过而不是当作未授权去弹窗",
            shizuku.calls.isEmpty(),
        )
    }

    @Test
    fun `shizuku granted is used directly without any grant request`() = runBlocking {
        val native = ScriptedRepository("native", onList = { denied() })
        val shizuku = ScriptedRepository("shizuku", onList = { ok("s") })
        val root = ScriptedRepository("root", onList = { ok("r") })
        val repo = hybrid(native, shizuku, root, shizukuAccess = ShizukuAccess.Granted)

        val result = repo.list(location)
        assertEquals(listOf("s"), result.valueOrNull!!.map { it.name })
        // 唯一被允许的交互就是 list —— 没有任何"申请授权"的入口被调用
        // （HybridFileRepository 根本没有 requestGrant 的引用，这条断言是
        // 结构性的保证：编译期就不存在这条路径）。
        assertEquals(listOf("list"), shizuku.calls)
    }

    @Test
    fun `root unavailable is skipped without being used`() = runBlocking {
        val native = ScriptedRepository("native", onList = { denied() })
        val shizuku = ScriptedRepository("shizuku", onList = { denied() })
        val root = ScriptedRepository("root", onList = { ok("r") })
        val repo = hybrid(native, shizuku, root, rootAvailable = false)

        val result = repo.list(location)
        assertTrue(result.isFailure)
        assertTrue("Root 不可用时绝不能去试（那会触发提权）", root.calls.isEmpty())
    }

    @Test
    fun `native unavailable skips native entirely`() = runBlocking {
        val native = ScriptedRepository("native", onList = { ok("n") })
        val shizuku = ScriptedRepository("shizuku", onList = { ok("s") })
        val root = ScriptedRepository("root", onList = { ok("r") })
        val repo = hybrid(native, shizuku, root, nativeAvailable = false)

        val result = repo.list(location)
        assertEquals(listOf("s"), result.valueOrNull!!.map { it.name })
        assertTrue("原生未授权时不该白试一次", native.calls.isEmpty())
    }

    // ---------------- 其它方法也走降级链 ----------------

    @Test
    fun `a name collision cannot trigger another create on a privileged channel`() = runBlocking {
        val native = ScriptedRepository("native", onCreate = { _, _, _ -> FileResult.fail(FileOperationError.AlreadyExists) })
        val shizuku = ScriptedRepository("shizuku")
        val root = ScriptedRepository("root")
        val result = hybrid(native, shizuku, root).create(location, "taken", directory = false)
        assertEquals(FileOperationError.AlreadyExists, result.errorOrNull)
        assertTrue(shizuku.calls.isEmpty() && root.calls.isEmpty())
    }

    @Test
    fun `create uses the chain too`() = runBlocking {
        val native = ScriptedRepository(
            "native",
            onCreate = { _, _, _ -> FileResult.fail(FileOperationError.PermissionDenied) },
        )
        val shizuku = ScriptedRepository(
            "shizuku",
            onCreate = { _, name, _ -> FileResult.ok(entry(name)) },
        )
        val root = ScriptedRepository("root")
        val repo = hybrid(native, shizuku, root)

        val result = repo.create(location, "new", directory = true)
        assertTrue(result.isOk)
        assertEquals("new", result.valueOrNull!!.name)
        assertEquals(listOf("create"), shizuku.calls)
    }

    @Test
    fun `existsAsDirectory uses the chain`() = runBlocking {
        val native = ScriptedRepository("native", onExists = { false })
        val shizuku = ScriptedRepository("shizuku", onExists = { true })
        val root = ScriptedRepository("root")
        val repo = hybrid(native, shizuku, root)

        // 原生说 false 不算"失败"（它是成功返回的 false）—— 但 existsAsDirectory
        // 的语义是布尔，因此这里直接采用原生的结论，不降级。
        // 见 HybridFileRepository.existsAsDirectory 的注释：布尔语义下
        // 「读不到」与「不存在」无法区分，因此只有真正的**失败**才降级。
        assertFalse(repo.existsAsDirectory(location))
    }

    @Test
    fun `parentOf is delegated to native without chain`() {
        val native = object : FileRepository {
            override suspend fun list(location: FileLocation, sort: SortOrder, filter: ListFilter) =
                FileResult.ok(emptyList<FileEntry>())

            override suspend fun existsAsDirectory(location: FileLocation) = true
            override fun parentOf(location: FileLocation): FileLocation? =
                FileLocation.LocalPath.of("/parent")

            override suspend fun create(parent: FileLocation, name: String, directory: Boolean) =
                FileResult.fail(FileOperationError.PermissionDenied)

            override fun localPathOf(location: FileLocation): String? = "/local"
        }
        val repo = HybridFileRepository(
            native = { native },
            shizuku = { ScriptedRepository("s") },
            root = { ScriptedRepository("r") },
        )
        // 父目录是纯路径运算，与通道无关 —— 不该触发任何降级。
        assertEquals(FileLocation.LocalPath.of("/parent"), repo.parentOf(location))
    }

    // ---------------- 纯函数：ShizukuAccess 映射 ----------------

    @Test
    fun `shizukuAccessOf maps explicit states`() {
        assertEquals(ShizukuAccess.Granted, shizukuAccessOf("Granted", explicit = true))
        assertEquals(ShizukuAccess.Denied, shizukuAccessOf("Denied", explicit = true))
        assertEquals(ShizukuAccess.Pending, shizukuAccessOf("Pending", explicit = true))
        assertEquals(ShizukuAccess.Unknown, shizukuAccessOf("Whatever", explicit = true))
        assertEquals(ShizukuAccess.Unknown, shizukuAccessOf(null, explicit = true))
    }

    @Test
    fun `shizukuAccessOf treats non explicit as unknown regardless of state`() {
        // 这一条是「不要重复授权」的核心：`explicit == false` 意味着这次查询
        // 根本没问出结果，**不能**把 state 当成事实。
        assertEquals(ShizukuAccess.Unknown, shizukuAccessOf("Granted", explicit = false))
        assertEquals(ShizukuAccess.Unknown, shizukuAccessOf("Denied", explicit = false))
        assertEquals(ShizukuAccess.Unknown, shizukuAccessOf("Pending", explicit = false))
        assertEquals(ShizukuAccess.Unknown, shizukuAccessOf(null, explicit = false))
    }

    // ---------------- Root 可用性缓存 ----------------

    @Test
    fun `root availability cache stores and exposes the verdict`() {
        RootAvailabilityCache.resetForTest()
        assertFalse(RootAvailabilityCache.isAvailable)
        assertTrue("从未探测过就是过期", RootAvailabilityCache.isStale)

        RootAvailabilityCache.update(true)
        assertTrue(RootAvailabilityCache.isAvailable)
        assertFalse(RootAvailabilityCache.isStale)

        RootAvailabilityCache.setForTest(false, atMillis = 0L)
        assertFalse(RootAvailabilityCache.isAvailable)
        assertTrue("时间戳为 0 视为过期", RootAvailabilityCache.isStale)
        RootAvailabilityCache.resetForTest()
    }

    @Test
    fun `hybrid step labels are user facing`() {
        assertEquals("原生", HybridStep.NATIVE.label)
        assertEquals("Shizuku", HybridStep.SHIZUKU.label)
        assertEquals("Root", HybridStep.ROOT.label)
        assertEquals("仅Root", HybridStep.ROOT_ONLY.label)
    }
}
