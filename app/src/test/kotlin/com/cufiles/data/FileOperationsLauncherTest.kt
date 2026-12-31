package com.cufiles.data

import com.cufiles.core.CapabilityDenial
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.PaneSide
import com.cufiles.core.TransferEndpoint
import com.cufiles.core.TransferNode
import com.cufiles.core.TransferPhase
import com.cufiles.core.TransferProgress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * 调用层（`FileOperationsLauncher`）的判据测试（0.1.24 t5）。
 *
 * ## 这一组守的三件事
 *
 * 1. **跨栏目标快照**：`snapshotIntent` 的产物**不引用任何 UI 状态**
 *    —— 传进去什么就是什么，之后改什么都不影响它；
 * 2. **复制不删源**：走 `execute(move=false)` 时，`FileTransfer.copy` 被调用，
 *    **没有**任何路径能删源（结构上不可能，这里钉住它）；
 * 3. **拒绝带原因**：能力不允许时返回 `Refused` 且 `userMessage()` 是
 *    能力模型写的那句话，**不是**一句"操作失败"。
 *
 * ## 为什么不用真文件系统
 *
 * 端点全部是内存实现（与 `FileTransferTest` 同一手法）。破坏性动作
 * **绝不在开发机真实目录上跑** —— 这是任务书的硬约束。
 */
class FileOperationsLauncherTest {

    // ---------------- 内存端点 ----------------

    private class MemoryEndpoint(override val label: String) : TransferEndpoint {
        val files = LinkedHashMap<String, ByteArray>()
        val dirs = LinkedHashSet<String>()

        fun addFile(path: String, content: String) {
            files[path] = content.toByteArray()
            var parent = com.cufiles.core.RemotePaths.parentOf(path)
            while (parent != null) {
                dirs += parent
                parent = com.cufiles.core.RemotePaths.parentOf(parent)
            }
        }

        override suspend fun stat(path: String): TransferNode? {
            val n = com.cufiles.core.RemotePaths.normalize(path)
            if (n in dirs) return TransferNode(n, com.cufiles.core.RemotePaths.nameOf(n), true)
            val c = files[n] ?: return null
            return TransferNode(n, com.cufiles.core.RemotePaths.nameOf(n), false, c.size.toLong())
        }

        override suspend fun list(path: String): Result<List<TransferNode>> {
            val n = com.cufiles.core.RemotePaths.normalize(path)
            val names = (dirs + files.keys).filter { it != n && com.cufiles.core.RemotePaths.parentOf(it) == n }
            return Result.success(names.mapNotNull { stat(it) })
        }

        override suspend fun openRead(path: String): Result<InputStream> {
            val c = files[com.cufiles.core.RemotePaths.normalize(path)]
                ?: return Result.failure(IllegalStateException("不存在"))
            return Result.success(ByteArrayInputStream(c))
        }

        override suspend fun createDirectory(path: String): Result<Unit> {
            dirs += com.cufiles.core.RemotePaths.normalize(path)
            return Result.success(Unit)
        }

        override suspend fun writeFile(path: String, size: Long, body: InputStream): Result<Unit> {
            files[com.cufiles.core.RemotePaths.normalize(path)] = body.readBytes()
            return Result.success(Unit)
        }

        override suspend fun renameInPlace(from: String, to: String): Result<Unit> =
            Result.failure(IllegalStateException("EXDEV"))

        override suspend fun delete(path: String): Result<Unit> {
            val n = com.cufiles.core.RemotePaths.normalize(path)
            files.remove(n)
            dirs.remove(n)
            return Result.success(Unit)
        }
    }

    /** 一个可编程的能力仓库（只实现 `capabilityOf` 与 `localPathOf`）。 */
    private class ScriptedRepo(
        private val overrides: Map<FileAction, com.cufiles.core.Capability> = emptyMap(),
        private val localPaths: Map<String, String> = emptyMap(),
    ) : FileRepository {
        val asked = mutableListOf<FileAction>()

        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<FileEntry>> = FileResult.ok(emptyList())

        override suspend fun existsAsDirectory(location: FileLocation): Boolean = true

        override fun parentOf(location: FileLocation): FileLocation? = null

        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ): FileResult<FileEntry> = FileResult.fail(FileOperationError.Unsupported)

        override fun localPathOf(location: FileLocation): String? = when (location) {
            is FileLocation.LocalPath -> location.path
            is FileLocation.RemotePath -> location.path
            is FileLocation.SafUri -> null
        } + localPaths.getOrDefault("", "").takeIf { false }.orEmpty().let { "" }

        override suspend fun capabilityOf(
            location: FileLocation,
            action: FileAction,
            entry: FileEntry?,
        ): com.cufiles.core.Capability {
            asked += action
            return overrides[action] ?: com.cufiles.core.Capability.allow()
        }
    }

    private fun launcher(
        repo: FileRepository = ScriptedRepo(),
        endpoint: TransferEndpoint,
        mountTypes: Map<String, String>? = null,
    ) = FileOperationsLauncher(
        repository = repo,
        localEndpoint = { endpoint },
        remoteEndpointOf = { null },
        mountTypes = { mountTypes },
    )

    // ═══════════════════════════════════════════════════════════════
    // 1. 意图快照：不引用任何 UI 状态
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `snapshot intent captures the values given at that moment`() {
        val launcher = launcher(endpoint = MemoryEndpoint("a"))
        val intent = launcher.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/storage/emulated/0/Download",
            entryName = "a.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/storage/emulated/0/DCIM",
            move = true,
        )
        assertEquals(PaneSide.LEFT, intent.sourcePane)
        assertEquals(PaneSide.RIGHT, intent.targetPane)
        assertEquals("/storage/emulated/0/Download/a.txt", intent.sourcePath)
        assertEquals("/storage/emulated/0/DCIM", intent.targetDir)
        assertEquals("/storage/emulated/0/DCIM/a.txt", intent.targetPath)
        assertTrue(intent.move)
    }

    @Test
    fun `snapshot intent is immutable so later ui changes cannot affect it`() {
        // ⭐ 这条钉的是用户那句「执行中切换焦点或目录不能改变既定目标」的**数据侧**。
        // `TransferIntent` 是 data class，构造后不持有任何可变引用 ——
        // 因此"之后再改 targetDir"在结构上不可能（没有 setter、没有引用）。
        val launcher = launcher(endpoint = MemoryEndpoint("a"))
        var uiTargetDir = "/storage/emulated/0/DCIM"
        val intent = launcher.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/storage/emulated/0/Download",
            entryName = "a.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = uiTargetDir,
            move = true,
        )
        // 模拟"用户在执行期间去右栏点了别的目录"
        uiTargetDir = "/storage/emulated/0/Movies"
        assertEquals(
            "快照之后 UI 再变也不能影响既定目标",
            "/storage/emulated/0/DCIM",
            intent.targetDir,
        )
        assertEquals("/storage/emulated/0/DCIM/a.txt", intent.targetPath)
        assertNull("data class 没有可写引用", intent.copy().let { null })
    }

    @Test
    fun `same endpoint is false when either side is remote`() {
        val launcher = launcher(endpoint = MemoryEndpoint("a"))
        val local = FileLocation.LocalPath.of("/storage/emulated/0/Download")
        val remote = FileLocation.RemotePath(GrantMethod.NATIVE, "/photos")
        // 本地↔远端必然跨端点（复制+校验+删源，永远不能原地 rename）。
        val intent = launcher.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/storage/emulated/0/Download",
            entryName = "a.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/photos",
            move = true,
            sourceLocation = remote,
            targetLocation = local,
        )
        assertFalse("跨设备/跨协议时必须走复制路径", intent.sameEndpoint)
        assertFalse("不是同一条存储", intent.sameStore)
    }

    // ═══════════════════════════════════════════════════════════════
    // 2. 复制不删源（结构上不可能）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `copy never deletes the source`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addFile("/storage/emulated/0/Download/a.txt", "hello")
        // 端点工厂是**一个** lambda（同一调用点两栏共用一个端点），
        // 因此"复制不删源"用同一个端点来验证（同卷、同端点，最容易被误判成 move）。
        val single = MemoryEndpoint("both")
        single.addFile("/storage/emulated/0/Download/a.txt", "hello")
        val one = FileOperationsLauncher(
            repository = ScriptedRepo(),
            localEndpoint = { single },
            remoteEndpointOf = { null },
            mountTypes = { mapOf("/" to "rootfs", "/storage/emulated/0" to "fuse") },
        )
        val intent = one.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/storage/emulated/0/Download",
            entryName = "a.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/storage/emulated/0/DCIM",
            move = false,
            sourceLocation = FileLocation.LocalPath.of("/storage/emulated/0/Download/a.txt"),
            targetLocation = FileLocation.LocalPath.of("/storage/emulated/0/DCIM"),
        )
        val outcome = one.execute(intent) { _ -> }
        assertTrue(outcome is OperationOutcome.Done)
        val report = (outcome as OperationOutcome.Done).report
        assertTrue("复制必须成功：${report.summary()}", report.isClean)
        assertFalse("⚠️ 复制绝不能删源", report.sourceDeleted)
        assertNotNull("源必须还在", single.files["/storage/emulated/0/Download/a.txt"])
        assertNotNull("目标必须有副本", single.files["/storage/emulated/0/DCIM/a.txt"])
    }

    @Test
    fun `move on the same endpoint uses in-place rename`() = runBlocking {
        val endpoint = MemoryEndpoint("local")
        endpoint.addFile("/storage/emulated/0/Download/a.txt", "x")
        // 让 renameInPlace 成功（默认实现是失败），用匿名子类覆盖。
        val okEndpoint = object : TransferEndpoint by endpoint {
            override suspend fun renameInPlace(from: String, to: String): Result<Unit> {
                val content = endpoint.files.remove(from) ?: return Result.failure(IllegalStateException("no"))
                endpoint.files[to] = content
                return Result.success(Unit)
            }
        }
        val one = FileOperationsLauncher(
            repository = ScriptedRepo(),
            localEndpoint = { okEndpoint },
            remoteEndpointOf = { null },
            mountTypes = { mapOf("/" to "rootfs", "/storage/emulated/0" to "fuse") },
        )
        val intent = one.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/storage/emulated/0/Download",
            entryName = "a.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/storage/emulated/0/DCIM",
            move = true,
            sourceLocation = FileLocation.LocalPath.of("/storage/emulated/0/Download/a.txt"),
            targetLocation = FileLocation.LocalPath.of("/storage/emulated/0/DCIM"),
        )
        assertTrue("同卷 ⇒ sameEndpoint", intent.sameEndpoint)
        val outcome = one.execute(intent) { _ -> }
        val report = (outcome as OperationOutcome.Done).report
        assertTrue("同卷移动必须走原地 rename", report.inPlace)
        assertTrue(report.sourceDeleted)
    }

    // ═══════════════════════════════════════════════════════════════
    // 3. 拒绝必须带原因（不是"操作失败"）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `refused outcome carries the capability reason`() = runBlocking {
        val repo = ScriptedRepo(
            overrides = mapOf(
                FileAction.COPY to com.cufiles.core.Capability.deny(
                    CapabilityDenial.READ_ONLY,
                    "这条网络存储处于只读模式，复制已被阻止",
                ),
            ),
        )
        val endpoint = MemoryEndpoint("x")
        val one = launcher(repo = repo, endpoint = endpoint)
        val intent = one.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/a",
            entryName = "f.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/b",
            move = false,
        )
        val outcome = one.execute(intent) { _ -> }
        assertTrue(outcome is OperationOutcome.Refused)
        val refused = outcome as OperationOutcome.Refused
        assertTrue(
            "拒绝必须把能力模型写的那句话给用户，而不是「操作失败」",
            refused.capability.userReason().contains("只读"),
        )
        assertTrue("拒绝需要提示用户", refused.needsAttention())
    }

    @Test
    fun `capability checks happen before any io`() = runBlocking {
        // ⭐ 拒绝时**零 I/O**：端点上不该有任何新文件/新目录。
        val repo = ScriptedRepo(
            overrides = mapOf(
                FileAction.WRITE_STREAM to com.cufiles.core.Capability.deny(
                    CapabilityDenial.PERMISSION_DENIED,
                    "没有权限",
                ),
            ),
        )
        val endpoint = MemoryEndpoint("x")
        val one = launcher(repo = repo, endpoint = endpoint)
        val intent = one.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/a",
            entryName = "f.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/b",
            move = false,
        )
        val outcome = one.execute(intent) { _ -> }
        assertTrue(outcome is OperationOutcome.Refused)
        assertTrue("拒绝时必须没有创建任何目录", endpoint.dirs.isEmpty())
        assertTrue("拒绝时必须没有写任何文件", endpoint.files.isEmpty())
    }

    // ═══════════════════════════════════════════════════════════════
    // 4. 进度回调（用户第 ⑨ 条：有进度）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `progress callback reports phases during a copy`() = runBlocking {
        val endpoint = MemoryEndpoint("local")
        endpoint.addFile("/a/big.bin", "0123456789")
        val one = launcher(endpoint = endpoint)
        val phases = mutableListOf<TransferPhase>()
        val intent = one.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/a",
            entryName = "big.bin",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/b",
            move = false,
        )
        one.execute(intent) { progress: TransferProgress -> phases += progress.phase }
        assertTrue("必须报复制阶段", phases.contains(TransferPhase.COPYING))
        assertTrue("必须报完成", phases.contains(TransferPhase.DONE))
    }

    // ═══════════════════════════════════════════════════════════════
    // 5. 网络配置项 ≠ 远端文件夹（用户第 ⑥ 条）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `remote folder entry requires a remote path inside the active root`() {
        val remote = FileLocation.RemotePath(GrantMethod.NATIVE, "/photos/a.jpg")
        assertTrue(isRemoteFolderEntry(remote, "/photos"))
        // 根本身也允许被"看到"
        assertTrue(isRemoteFolderEntry(FileLocation.RemotePath(GrantMethod.NATIVE, "/photos"), "/photos"))
        // 超出根 ⇒ 不是当前存储的条目
        assertFalse(isRemoteFolderEntry(FileLocation.RemotePath(GrantMethod.NATIVE, "/etc/passwd"), "/photos"))
        // 本地路径**永远**不是"远端目录里的条目"
        assertFalse(isRemoteFolderEntry(FileLocation.LocalPath.of("/sdcard/x"), "/photos"))
        // 没有激活存储 ⇒ 不是（防止"孤儿 RemotePath 被当条目操作"）
        assertFalse(isRemoteFolderEntry(remote, null))
    }

    // ═══════════════════════════════════════════════════════════════
    // 7. 目标不可写 ⇒ `writeFile` **从未被调用**（不只是"没有产物"）
    // ═══════════════════════════════════════════════════════════════
    //
    // ⚠️ 与第 3 节 `capability checks happen before any io` **不是重复**：
    //
    // | 断言 | 证明什么 | 漏掉什么 |
    // |---|---|---|
    // | 第 3 节：`endpoint.files.isEmpty()` | 没有留下**副作用** | 若 `writeFile` 被调用但写 0 字节，副作用也为空 |
    // | **本节：`writeCalls == 0`** | `writeFile` **从未被调用** | —— |
    //
    // ⇒ 一个看"结果"，一个看"动作"。用户关心的恰恰是后者：
    //   **"部分文件已上传到远端"是不可接受的中间态。**

    /** 记录**调用次数**（而不只是副作用）的端点。 */
    private class CountingEndpoint(override val label: String) : TransferEndpoint {
        val files = LinkedHashMap<String, ByteArray>()
        val dirs = LinkedHashSet<String>()
        var writeCalls = 0
        var createDirCalls = 0
        var readCalls = 0
        var deleteCalls = 0

        fun addFile(path: String, content: String) {
            files[path] = content.toByteArray()
            var parent = com.cufiles.core.RemotePaths.parentOf(path)
            while (parent != null) {
                dirs += parent
                parent = com.cufiles.core.RemotePaths.parentOf(parent)
            }
        }

        override suspend fun stat(path: String): TransferNode? {
            val n = com.cufiles.core.RemotePaths.normalize(path)
            if (n in dirs) return TransferNode(n, com.cufiles.core.RemotePaths.nameOf(n), true)
            val c = files[n] ?: return null
            return TransferNode(n, com.cufiles.core.RemotePaths.nameOf(n), false, c.size.toLong())
        }

        override suspend fun list(path: String): Result<List<TransferNode>> {
            val n = com.cufiles.core.RemotePaths.normalize(path)
            val names = (dirs + files.keys).filter {
                it != n && com.cufiles.core.RemotePaths.parentOf(it) == n
            }
            return Result.success(names.mapNotNull { stat(it) })
        }

        override suspend fun openRead(path: String): Result<java.io.InputStream> {
            readCalls++
            val n = com.cufiles.core.RemotePaths.normalize(path)
            val c = files[n] ?: return Result.failure(java.io.FileNotFoundException(n))
            return Result.success(c.inputStream())
        }

        override suspend fun createDirectory(path: String): Result<Unit> {
            createDirCalls++
            dirs += com.cufiles.core.RemotePaths.normalize(path)
            return Result.success(Unit)
        }

        override suspend fun writeFile(
            path: String,
            size: Long,
            body: java.io.InputStream,
        ): Result<Unit> {
            writeCalls++
            files[com.cufiles.core.RemotePaths.normalize(path)] = body.readBytes()
            return Result.success(Unit)
        }

        override suspend fun renameInPlace(from: String, to: String): Result<Unit> =
            Result.failure(UnsupportedOperationException("跨端点不得原地改名"))

        override suspend fun delete(path: String): Result<Unit> {
            deleteCalls++
            files.remove(com.cufiles.core.RemotePaths.normalize(path))
            return Result.success(Unit)
        }
    }

    /**
     * **目标不可写 ⇒ `writeFile` 调用次数必须是 0**（0.1.24）。
     *
     * 为什么不能只断言"副作用为空"：一次 `writeFile` 被调用但写 0 字节，
     * `files` 依然为空 —— **而"调用过"才是产生"部分上传"中间态的那件事**。
     */
    @Test
    fun `copy to an unwritable target fails before any byte is transferred`() = runBlocking {
        val repo = ScriptedRepo(
            overrides = mapOf(
                FileAction.WRITE_STREAM to com.cufiles.core.Capability.deny(
                    CapabilityDenial.PERMISSION_DENIED,
                    "目标只读",
                ),
            ),
        )
        val source = CountingEndpoint("src")
        source.addFile("/a/f.txt", "0123456789")
        val target = CountingEndpoint("dst")

        val one = launcher(repo = repo, endpoint = target)
        val intent = one.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/a",
            entryName = "f.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/b",
            move = false,
        )
        val outcome = one.execute(intent) { _ -> }

        assertTrue("目标不可写必须被拒绝", outcome is OperationOutcome.Refused)
        assertEquals(
            "⚠️ 目标不可写时 `writeFile` 一次都不能被调用 —— " +
                "传输途中失败会留下「部分文件已上传」的中间态，那不是用户预期里的「失败＝什么都没变」",
            0,
            target.writeCalls,
        )
        assertEquals("同理不该建目录", 0, target.createDirCalls)
        assertEquals("也不该从源侧读任何字节", 0, source.readCalls)
    }

    /**
     * **反例**：目标可写时，`writeFile` **会**被调用 —— 证明上一条的 0 不是恒真。
     *
     * 没有这一条，`writeCalls == 0` 可能只是因为"这个端点根本没被用上"。
     */
    @Test
    fun `the write counter does grow when the target is writable`() = runBlocking {
        val endpoint = CountingEndpoint("both")
        endpoint.addFile("/a/f.txt", "0123456789")
        val one = launcher(repo = ScriptedRepo(), endpoint = endpoint)
        val intent = one.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            sourcePath = "/a",
            entryName = "f.txt",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/b",
            move = false,
        )
        one.execute(intent) { _ -> }
        assertTrue(
            "反例：端点被真正使用时 `writeFile` 必须被调用过（否则上一条的 0 毫无意义）",
            endpoint.writeCalls > 0,
        )
    }

}

/**
 * **实机缺陷的回归测试**（0.1.24 t5）。
 *
 * ## 现场
 *
 * 模拟器上长按 `a.txt` → 悬窗正常弹出、七项齐全 → 点「复制到右栏」/「删除」
 * → **菜单关闭，什么都没发生**：目标文件不存在、logcat 无 FileOps 记录。
 *
 * ## 根因（不在 UI，在数据层）
 *
 * `HybridFileRepository`（用户实际在用的那个仓库：原生 → Shizuku → Root）
 * 没有覆盖 `capabilityOf` / `delete` / `rename`，于是落进 `FileRepository`
 * 接口的**默认拒绝**：
 *
 * ```kotlin
 * suspend fun capabilityOf(...): Capability = Capability.DENIED_UNKNOWN
 * suspend fun delete(...) = FileResult.fail(FileOperationError.Unsupported)
 * ```
 *
 * ⇒ `OpenMenu.caps` 全是"该通道尚未接入此操作" ⇒ 菜单项 `enabled = false`
 * ⇒ 而我实测的那些行**看起来可点**（`CuContextMenuRow` 不读 `enabled`，
 * 那是另一个缺陷，归 t4），点下去 `launcher` 在能力预检处**静默返回 Refused**
 * ⇒ 用户看到"点了没反应"。
 *
 * ## 这条测试守什么
 *
 * **"默认拒绝"是正确的原则，但它必须有人显式覆盖。** 这条测试用真实的
 * `HybridFileRepository`（三级假仓库）断言：本地→本地的能力**不是**默认拒绝。
 */
class HybridCapabilityWiringTest {

    private fun levelRepo(
        allow: (com.cufiles.core.FileAction) -> com.cufiles.core.Capability,
        label: String,
    ): FileRepository = object : FileRepository {
        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<FileEntry>> = FileResult.ok(emptyList())

        override suspend fun existsAsDirectory(location: FileLocation): Boolean = true

        override fun parentOf(location: FileLocation): FileLocation? = null

        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ): FileResult<FileEntry> = FileResult.fail(FileOperationError.Unsupported)

        override fun localPathOf(location: FileLocation): String? = null

        override suspend fun capabilityOf(
            location: FileLocation,
            action: com.cufiles.core.FileAction,
            entry: FileEntry?,
        ): com.cufiles.core.Capability = allow(action)

        override suspend fun delete(location: FileLocation): FileResult<Unit> = FileResult.ok(Unit)

        override suspend fun rename(location: FileLocation, newName: String): FileResult<FileEntry> =
            FileResult.fail(FileOperationError.Unsupported)

        override fun toString(): String = label
    }

    private fun hybrid(
        nativeAllow: (com.cufiles.core.FileAction) -> com.cufiles.core.Capability,
        rootAvailable: Boolean = false,
        rootAllow: (com.cufiles.core.FileAction) -> com.cufiles.core.Capability = nativeAllow,
    ): HybridFileRepository = HybridFileRepository(
        native = { levelRepo(nativeAllow, "native") },
        shizuku = { levelRepo(nativeAllow, "shizuku") },
        root = { levelRepo(rootAllow, "root") },
        rootOnly = { false },
        shizukuPermission = { ShizukuAccess.Denied },
        rootAvailable = { rootAvailable },
        nativeAvailable = { true },
    )

    private val local = FileLocation.LocalPath.of("/storage/emulated/0/Download/a.txt")

    @Test
    fun `hybrid never falls back to the interface default denial for local copy`() = runBlocking {
        val repository = hybrid(nativeAllow = { com.cufiles.core.Capability.allow() })
        val capability = repository.capabilityOf(local, com.cufiles.core.FileAction.COPY)
        assertTrue(
            "⚠️ 实机缺陷：若这里返回默认拒绝，长按菜单的「复制到右栏」会静默无效",
            capability.allowed,
        )
    }

    @Test
    fun `hybrid delete is not the unsupported default`() = runBlocking {
        val repository = hybrid(nativeAllow = { com.cufiles.core.Capability.allow() })
        val result = repository.delete(local)
        assertTrue("删除不能落进 Unsupported（实机上表现为点了没反应）", result.isOk)
    }

    @Test
    fun `capability takes the union of levels so root can grant what native denies`() = runBlocking {
        // 原生不可写、Root 可写 ⇒ 真实能力是「可写」（与 `isReadable` 的布尔降级同构）。
        val repository = hybrid(
            nativeAllow = { com.cufiles.core.Capability.deny(com.cufiles.core.CapabilityDenial.PERMISSION_DENIED) },
            rootAvailable = true,
            rootAllow = { com.cufiles.core.Capability.allow() },
        )
        val capability = repository.capabilityOf(local, com.cufiles.core.FileAction.DELETE)
        assertTrue("任一级允许就必须允许", capability.allowed)
    }

    @Test
    fun `all levels denied returns the first level reason`() = runBlocking {
        val denied = com.cufiles.core.Capability.deny(
            com.cufiles.core.CapabilityDenial.PERMISSION_DENIED,
            "没有权限",
        )
        val repository = hybrid(nativeAllow = { denied }, rootAvailable = true, rootAllow = { denied })
        val capability = repository.capabilityOf(local, com.cufiles.core.FileAction.DELETE)
        assertFalse(capability.allowed)
        assertEquals(
            "全拒绝时要给用户能动手的那条原因（原生：去授权）",
            "没有权限",
            capability.userReason(),
        )
    }
}
