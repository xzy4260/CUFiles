package com.cufiles.data

import com.cufiles.core.Capability
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.TransferEndpoint
import com.cufiles.core.TransferNode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream

/**
 * **位置身份不得降级成字符串**（0.1.24 P0）。
 *
 * ## 守的是什么
 *
 * `TransferIntent` 曾经只有 `sourcePath: String` / `targetDir: String`，
 * 而 `FileOperationsLauncher.execute` 用：
 * ```kotlin
 * private fun locationOf(path: String): FileLocation = FileLocation.LocalPath.of(path)
 * ```
 * **把路径**无条件**当成本地** ⇒ 远端复制走的是本地端点、问的是本地仓库。
 *
 * ## 为什么这条测试必须"观测端点"而不是"读字段"
 *
 * 断言 `intent.sourceLocation is RemotePath` 只能证明**数据存进去了**，
 * 不能证明 **execute 真的用了它** —— 那正是本轮反复出现的
 * "存进去 ≠ 被读取"（`enabled` 死链、`disabledReason` 被丢、`propertiesTarget` 只写不读）。
 *
 * **⇒ 所以这里用一个记录 `isRemote` 的假端点：如果 execute 用了 `LocalPath`，
 * 它会拿到本地端点（`isRemote = false`）；用了 `RemotePath`，才拿到远端端点。**
 */
class IntentLocationIdentityTest {

    /** 记录自己被当成什么端点的假实现。 */
    private class RecordingEndpoint(
        override val label: String,
        override val isRemote: Boolean,
    ) : TransferEndpoint {
        val files = LinkedHashMap<String, ByteArray>()
        val dirs = LinkedHashSet<String>()
        var writeCalls = 0

        // ⚠️ **读侧计数**：`writeFile` 只在**目标**端发生，所以"源走了哪个端点"
        // 必须看 `openRead` / `stat`，不能看 `writeCalls`（那验的是目标端）。
        var readCalls = 0
        val readPaths = mutableListOf<String>()
        var statCalls = 0

        fun addFile(path: String, content: String) {
            files[path] = content.toByteArray()
            var p = com.cufiles.core.RemotePaths.parentOf(path)
            while (p != null) {
                dirs += p
                p = com.cufiles.core.RemotePaths.parentOf(p)
            }
        }

        override suspend fun stat(path: String): TransferNode? {
            statCalls++
            val n = com.cufiles.core.RemotePaths.normalize(path)
            if (n in dirs) return TransferNode(n, com.cufiles.core.RemotePaths.nameOf(n), true)
            val c = files[n] ?: return null
            return TransferNode(n, com.cufiles.core.RemotePaths.nameOf(n), false, c.size.toLong())
        }

        override suspend fun list(path: String): Result<List<TransferNode>> {
            val n = com.cufiles.core.RemotePaths.normalize(path)
            return Result.success(
                (dirs + files.keys)
                    .filter { it != n && com.cufiles.core.RemotePaths.parentOf(it) == n }
                    .mapNotNull { stat(it) },
            )
        }

        override suspend fun openRead(path: String): Result<InputStream> {
            readCalls++
            readPaths += path
            val n = com.cufiles.core.RemotePaths.normalize(path)
            val c = files[n] ?: return Result.failure(java.io.FileNotFoundException(n))
            return Result.success(c.inputStream())
        }

        override suspend fun createDirectory(path: String): Result<Unit> {
            dirs += com.cufiles.core.RemotePaths.normalize(path)
            return Result.success(Unit)
        }

        override suspend fun writeFile(path: String, size: Long, body: InputStream): Result<Unit> {
            writeCalls++
            files[com.cufiles.core.RemotePaths.normalize(path)] = body.readBytes()
            return Result.success(Unit)
        }

        override suspend fun renameInPlace(from: String, to: String): Result<Unit> =
            Result.failure(UnsupportedOperationException())

        override suspend fun delete(path: String): Result<Unit> {
            files.remove(com.cufiles.core.RemotePaths.normalize(path))
            return Result.success(Unit)
        }
    }

    /** 只允许一切能力的仓库（让能力预检不成为干扰项）。 */
    private class AllowAllRepo : FileRepository {
        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ) = FileResult.ok(emptyList<FileEntry>())

        override suspend fun existsAsDirectory(location: FileLocation) = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ) = FileResult.fail(com.cufiles.data.FileOperationError.Unsupported)

        override fun localPathOf(location: FileLocation): String? = null
        override suspend fun capabilityOf(
            location: FileLocation,
            action: FileAction,
            entry: FileEntry?,
        ): Capability = Capability.allow()
    }

    private fun entryAt(remote: Boolean, name: String = "visible.txt") = FileEntry(
        id = if (remote) "cfg|/share/$name" else "/storage/emulated/0/share/$name",
        name = name,
        path = if (remote) "/share/$name" else "/storage/emulated/0/share/$name",
        isDirectory = false,
        size = 3L,
        lastModified = 0L,
        hidden = false,
        remote = remote,
    )

    /**
     * **核心**：远端源必须拿到**远端端点**。
     *
     * 若 `execute` 把 `RemotePath` 降级成 `LocalPath`，它会去问 `localEndpoint()`
     * ⇒ 拿到的是 [localEndpoint]（`isRemote = false`）⇒ 本测试红。
     */
    @Test
    fun `a remote source is dispatched to the remote endpoint not the local one`() = runBlocking {
        val remoteEndpoint = RecordingEndpoint("remote", isRemote = true)
        remoteEndpoint.addFile("/share/visible.txt", "abc")
        val localEndpoint = RecordingEndpoint("local", isRemote = false)

        val launcher = FileOperationsLauncher(
            repository = AllowAllRepo(),
            localEndpoint = { localEndpoint },
            remoteEndpointOf = { remoteEndpoint },   // ← 任何 RemotePath 都给远端端点
            mountTypes = { mapOf("/" to "rootfs") },
        )

        val remoteEntry = entryAt(remote = true)
        val intent = launcher.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/share",
            entryName = "visible.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/storage/emulated/0/dst",
            move = false,
            sourceLocation = remoteEntry.toLocation(),
            targetLocation = FileLocation.LocalPath.of("/storage/emulated/0/dst"),
        )

        // ① 意图里必须留着身份
        assertTrue(
            "⚠️ 意图必须保留 `RemotePath` 身份 —— 丢了它，execute 只能按字符串猜成本地",
            intent.sourceLocation is FileLocation.RemotePath,
        )

        // ② 真正决定成败的：execute 用了哪个端点
        launcher.execute(intent) { _ -> }

        // ⚠️ **四端齐验** —— 只看一端会看错角色：
        //
        // 这次传输是「远端源 → **本地目标**」，所以：
        //   `openRead` 发生在**源**端（远端）；`writeFile` 发生在**目标**端（本地）。
        // ⇒ 用 `writeCalls` 去验"源走了哪个端点"是**看错了端** ——
        //    它在两种正确实现下都会是 1，也在两种错误实现下都可能为 1。
        assertEquals(
            "远端源必须从**远端**端点读；若这里是 0 而 localEndpoint.readCalls 是 1，" +
                "说明 `execute` 把 RemotePath 降级成了 LocalPath",
            1,
            remoteEndpoint.readCalls,
        )
        assertEquals(
            "⚠️ 绝不能从本地端点读远端文件（那会 FileNotFound 或读到同名本地文件）",
            0,
            localEndpoint.readCalls,
        )
        assertTrue(
            "本地端点上不该有任何 read 路径记录（比计数更强：能看出读了**哪些**路径）",
            localEndpoint.readPaths.isEmpty(),
        )
        assertEquals(
            "目标是本地 ⇒ 必须写**本地**端点（这一条防「全都走远端」的过头修法）",
            1,
            localEndpoint.writeCalls,
        )
    }

    /**
     * **反例**：本地源必须走本地端点（防"所有东西都走远端"的过头修法）。
     */
    @Test
    fun `a local source still goes to the local endpoint`() = runBlocking {
        val remoteEndpoint = RecordingEndpoint("remote", isRemote = true)
        val localEndpoint = RecordingEndpoint("local", isRemote = false)
        localEndpoint.addFile("/storage/emulated/0/src/a.txt", "xyz")

        val launcher = FileOperationsLauncher(
            repository = AllowAllRepo(),
            localEndpoint = { localEndpoint },
            remoteEndpointOf = { remoteEndpoint },
            mountTypes = { mapOf("/" to "rootfs") },
        )

        val localEntry = entryAt(remote = false, name = "a.txt")
        val intent = launcher.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/storage/emulated/0/src",
            entryName = "a.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/storage/emulated/0/dst",
            move = false,
            sourceLocation = localEntry.toLocation(),
            targetLocation = FileLocation.LocalPath.of("/storage/emulated/0/dst"),
        )
        assertFalse("本地条目必须是 LocalPath", intent.sourceLocation is FileLocation.RemotePath)
        launcher.execute(intent) { _ -> }
        assertTrue(
            "反例：本地源必须走本地端点（防「全都走远端」的过头修法）",
            localEndpoint.writeCalls > 0,
        )
    }

    /**
     * **老调用方兼容**：不传 `sourceLocation` 时回退到 `LocalPath.of(path)`。
     *
     * 保留这条是为了让既有测试构造点不必一起改 —— 但**生产点必须显式传**。
     */
    @Test
    fun `missing location falls back to local so old call sites keep working`() {
        val launcher = FileOperationsLauncher(
            repository = AllowAllRepo(),
            localEndpoint = { RecordingEndpoint("local", isRemote = false) },
            remoteEndpointOf = { null },
            mountTypes = { emptyMap() },
        )
        val intent = launcher.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/storage/emulated/0/src",
            entryName = "a.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/storage/emulated/0/dst",
            move = false,
            // ← 故意不传 location
        )
        org.junit.Assert.assertNull(
            "未传 location ⇒ 意图里是 null（execute 会回退成 LocalPath）",
            intent.sourceLocation,
        )
        assertEquals(
            "回退后仍是本地语义（老行为不变）",
            FileLocation.LocalPath.of("/storage/emulated/0/src/a.txt"),
            FileLocation.LocalPath.of(intent.sourcePath),
        )
    }

    /**
     * **`configId` 必须一路活到意图里**（它是"这条远端位置属于哪条存储"的唯一依据）。
     */
    @Test
    fun `configId survives into the intent`() {
        val launcher = FileOperationsLauncher(
            repository = AllowAllRepo(),
            localEndpoint = { RecordingEndpoint("local", isRemote = false) },
            remoteEndpointOf = { null },
            mountTypes = { emptyMap() },
        )
        val remote = FileLocation.RemotePath(
            channel = GrantMethod.NATIVE,
            path = "/share/visible.txt",
            configId = "cfg-42",
        )
        val intent = launcher.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/share",
            entryName = "visible.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/dst",
            move = false,
            sourceLocation = remote,
            targetLocation = null,
        )
        val kept = intent.sourceLocation as? FileLocation.RemotePath
        assertEquals(
            "⚠️ configId 是「这条远端位置属于哪条存储」的唯一依据，不得在意图里丢",
            "cfg-42",
            kept?.configId,
        )
    }
}
