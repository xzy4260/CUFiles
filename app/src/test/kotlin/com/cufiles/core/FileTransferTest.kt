package com.cufiles.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * 复制 / 移动引擎的测试（0.1.24 / T2）。
 *
 * ## 这一组守的三条硬约束
 *
 * 1. **隐藏文件必须一起走**（用户点名的坑）；
 * 2. **同名默认跳过，不覆盖、不删源**；
 * 3. **任何一个子项跳过/失败 ⇒ 绝不删源目录**。
 *
 * 三条都能用一个内存端点精确构造，不需要文件系统、不需要网络 ——
 * 因此它们在这里被逐条钉死，而不是等真机上手点。
 */
class FileTransferTest {

    // ═══════════════════════════════════════════════════════════════
    // 内存端点（完整实现，语义与真实端点一致）
    // ═══════════════════════════════════════════════════════════════

    private class MemoryEndpoint(override val label: String) : TransferEndpoint {
        /** path → 内容；目录用 `null` 内容 + `isDirectory` 标记。 */
        val files = LinkedHashMap<String, ByteArray>()
        val dirs = LinkedHashSet<String>()
        /** 符号链接：path → 目标（仅标记用，内容不跟随）。 */
        val links = LinkedHashMap<String, String>()
        /** 强制让某些路径的 openRead 失败。 */
        val unreadable = mutableSetOf<String>()
        /** 记录 renameInPlace 被调用过几次。 */
        var renameCalls = 0
        /** 让 renameInPlace 失败（模拟跨卷 EXDEV）。 */
        var failRename = false

        fun addFile(path: String, content: String) {
            files[path] = content.toByteArray()
            ensureParents(path)
        }

        fun addDir(path: String) {
            dirs += path
            ensureParents(path)
        }

        fun addLink(path: String, target: String) {
            links[path] = target
            ensureParents(path)
        }

        private fun ensureParents(path: String) {
            var parent = RemotePaths.parentOf(path)
            while (parent != null && parent != "/") {
                dirs += parent
                parent = RemotePaths.parentOf(parent)
            }
            dirs += "/"
        }

        override suspend fun stat(path: String): TransferNode? {
            val normalized = RemotePaths.normalize(path)
            val link = links[normalized]
            if (link != null) {
                return TransferNode(
                    path = normalized,
                    name = RemotePaths.nameOf(normalized),
                    isDirectory = false,
                    size = 0L,
                    isSymlink = true,
                    linkTarget = link,
                    linkBroken = !exists(link),
                )
            }
            if (normalized in dirs) {
                return TransferNode(normalized, RemotePaths.nameOf(normalized), isDirectory = true)
            }
            val content = files[normalized] ?: return null
            return TransferNode(normalized, RemotePaths.nameOf(normalized), isDirectory = false, size = content.size.toLong())
        }

        private fun exists(path: String): Boolean =
            RemotePaths.normalize(path).let { it in dirs || it in files || it in links }

        override suspend fun list(path: String): Result<List<TransferNode>> {
            val normalized = RemotePaths.normalize(path)
            if (normalized !in dirs) return Result.failure(IllegalStateException("不是目录"))
            val names = (dirs + files.keys + links.keys)
                .filter { it != normalized && RemotePaths.parentOf(it) == normalized }
                .sorted()
            return Result.success(names.mapNotNull { stat(it) })
        }

        override suspend fun openRead(path: String): Result<InputStream> {
            val normalized = RemotePaths.normalize(path)
            if (normalized in unreadable) return Result.failure(IllegalStateException("读不到"))
            val content = files[normalized] ?: return Result.failure(IllegalStateException("不存在"))
            return Result.success(ByteArrayInputStream(content))
        }

        override suspend fun createDirectory(path: String): Result<Unit> {
            dirs += RemotePaths.normalize(path)
            return Result.success(Unit)
        }

        override suspend fun writeFile(path: String, size: Long, body: InputStream): Result<Unit> {
            val normalized = RemotePaths.normalize(path)
            files[normalized] = body.readBytes()
            return Result.success(Unit)
        }

        override suspend fun renameInPlace(from: String, to: String): Result<Unit> {
            renameCalls++
            if (failRename) return Result.failure(IllegalStateException("EXDEV: 跨卷"))
            val source = RemotePaths.normalize(from)
            val target = RemotePaths.normalize(to)
            val content = files.remove(source) ?: return Result.failure(IllegalStateException("不存在"))
            files[target] = content
            return Result.success(Unit)
        }

        override suspend fun delete(path: String): Result<Unit> {
            val normalized = RemotePaths.normalize(path)
            files.remove(normalized)
            if (normalized in dirs) {
                val hasChildren = (dirs + files.keys).any {
                    it != normalized && RemotePaths.parentOf(it) == normalized
                }
                if (hasChildren) return Result.failure(IllegalStateException("目录非空"))
                dirs -= normalized
            }
            links.remove(normalized)
            return Result.success(Unit)
        }
    }

    private fun engine() = FileTransfer()

    @Test fun `a failed nested listing never authorizes deleting an unscanned subtree`() = runBlocking {
        val data = MemoryEndpoint("source").apply { addFile("/folder/private/keep", "original") }
        var first = true
        val source = object : TransferEndpoint by data {
            override suspend fun list(path: String): Result<List<TransferNode>> {
                if (path == "/folder/private" && first) {
                    first = false
                    return Result.failure(java.io.IOException("busy"))
                }
                return data.list(path)
            }
        }
        val report = engine().move(source, "/folder", MemoryEndpoint("dst"), "/target")
        assertFalse(report.isClean)
        assertNotNull(data.stat("/folder/private/keep"))
    }

    @Test fun `late arriving files never join a move deletion plan`() = runBlocking {
        val source = MemoryEndpoint("source").apply { addFile("/docs/first", "old") }
        val transfer = FileTransfer(onProgress = {
            if (it.phase == TransferPhase.DELETING_SOURCE) source.addFile("/docs/later", "new")
        })
        val report = transfer.move(source, "/docs", MemoryEndpoint("dst"), "/backup")
        assertFalse(report.sourceDeleted)
        assertFalse(report.isClean)
        assertNotNull(source.stat("/docs/later"))
        assertNotNull(source.stat("/docs/first"))
    }

    @Test fun `single file move requires a verifiable destination`() = runBlocking {
        val source = MemoryEndpoint("source").apply { addFile("/original", "data") }
        val target = object : TransferEndpoint by MemoryEndpoint("dst") {
            override suspend fun stat(path: String): TransferNode? = null
        }
        val report = engine().move(source, "/original", target, "/target")
        assertFalse(report.isClean)
        assertNotNull(source.stat("/original"))
    }

    @Test fun `exclusive write preserves a racing destination and cleans short and cancelled copies`() = runBlocking {
        val endpoint = com.cufiles.data.LocalTransferEndpoint()
        val dir = java.nio.file.Files.createTempDirectory("transfer-test").toFile()
        try {
            val file = dir.resolve("item").apply { writeText("existing") }
            assertTrue(endpoint.writeFile(file.path, 3, "new".byteInputStream()).isFailure)
            assertEquals("existing", file.readText())
            val short = dir.resolve("short")
            assertTrue(endpoint.writeFile(short.path, 5, "ab".byteInputStream()).isFailure)
            assertFalse(short.exists())
            val cancelled = object : InputStream() {
                override fun read(): Int = throw CancellationException()
            }
            assertTrue(runCatching { endpoint.writeFile(short.path, 1, cancelled) }.exceptionOrNull() is CancellationException)
            assertFalse(short.exists())
        } finally { dir.deleteRecursively() }
        Unit
    }

    // ═══════════════════════════════════════════════════════════════
    // 1. 隐藏文件必须一起走（用户点名的坑）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `hidden files are copied because transfer never filters by name`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addFile("/photos/a.jpg", "aaa")
        // 隐藏文件 + 隐藏目录：界面默认不显示，但**传输必须带上**。
        source.addFile("/photos/.nomedia", "")
        source.addFile("/photos/.thumbnails/thumb.bin", "tb")

        val report = engine().copy(source, "/photos", target, "/backup")

        // 语义：把**目录 photos** 复制**进** /backup ⇒ 结果是 /backup/photos/…（与 `cp -r` 一致）。
        assertTrue("复制必须干净成功：${report.summary()}", report.isClean)
        assertNotNull("隐藏文件必须被复制", target.files["/backup/photos/.nomedia"])
        assertNotNull("隐藏目录里的文件必须被复制", target.files["/backup/photos/.thumbnails/thumb.bin"])
    }

    @Test
    fun `moving a directory with hidden files brings them along and deletes source`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addFile("/work/report.docx", "doc")
        source.addFile("/work/.gitignore", "ignore")
        source.addFile("/work/.git/config", "cfg")

        val report = engine().move(source, "/work", target, "/archive")

        assertTrue(report.isClean)
        assertTrue("干净成功才允许删源", report.sourceDeleted)
        assertNotNull(target.files["/archive/work/.gitignore"])
        assertNotNull(target.files["/archive/work/.git/config"])
        assertNull("源必须已被删除", source.files["/work/report.docx"])
    }

    // ═══════════════════════════════════════════════════════════════
    // 2. 同名默认跳过：不覆盖、不删源
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `existing target is skipped not overwritten`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addFile("/a/x.txt", "new-content")
        target.addFile("/b/x.txt", "OLD")

        val report = engine().copy(source, "/a/x.txt", target, "/b")

        assertFalse("同名必须跳过", report.isClean)
        assertEquals(SkipReason.TARGET_EXISTS, report.skipped.single().reason)
        assertEquals("目标内容不能被覆盖", "OLD", String(target.files["/b/x.txt"]!!))
    }

    @Test
    fun `a skipped child blocks source deletion on move`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addFile("/dir/keep.txt", "keep")
        source.addFile("/dir/exists.txt", "src-version")
        // 目标端**已经存在**同名条目（同一相对位置）⇒ 该项必须被跳过。
        target.addFile("/dir2/dir/exists.txt", "dst-version")

        val report = engine().move(source, "/dir", target, "/dir2")

        assertFalse("有子项被跳过 ⇒ 不是干净成功", report.isClean)
        assertFalse("⚠️ 有跳过子项时绝不能删源", report.sourceDeleted)
        assertNotNull("源必须完整保留", source.files["/dir/keep.txt"])
        assertNotNull("被跳过的那个也必须还在源里", source.files["/dir/exists.txt"])
        assertEquals("目标那份不能被覆盖", "dst-version", String(target.files["/dir2/dir/exists.txt"]!!))
    }

    @Test
    fun `a failed child blocks source deletion on move`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addFile("/dir/ok.txt", "ok")
        source.addFile("/dir/broken.txt", "will-fail")
        source.unreadable += "/dir/broken.txt"

        val report = engine().move(source, "/dir", target, "/dir2")

        assertFalse("读不到的子项 ⇒ 不是干净成功", report.isClean)
        assertFalse("⚠️ 有失败子项时绝不能删源", report.sourceDeleted)
        assertNotNull(source.files["/dir/ok.txt"])
        assertNotNull(source.files["/dir/broken.txt"])
    }

    // ═══════════════════════════════════════════════════════════════
    // 3. 符号链接：跳过并提示，不跟随
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `symlink child is skipped with a reason instead of being followed`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addFile("/dir/real.txt", "real")
        source.addLink("/dir/link.txt", "/elsewhere/big.bin")

        val report = engine().copy(source, "/dir", target, "/dir2")

        assertEquals(SkipReason.SYMLINK_UNSAFE, report.skipped.single().reason)
        assertFalse("跳过 ⇒ 不允许删源", report.safeToDeleteSource)
        assertFalse("链接不能被当成普通文件复制过去", "/dir2/dir/link.txt" in target.files)
    }

    @Test
    fun `direct symlink source is refused rather than copied`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addLink("/link", "/some/huge/dir")

        val report = engine().copy(
            source = source,
            sourcePath = "/link",
            target = target,
            targetDir = "/x",
            sourceIsSymlink = true,
            sourceLinkBroken = false,
        )

        assertEquals(SkipReason.SYMLINK_UNSAFE, report.skipped.single().reason)
        assertTrue(report.failures.isEmpty())
    }

    @Test
    fun `broken symlink skip explains that the target is gone`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addLink("/link", "/gone")

        val report = engine().copy(
            source = source,
            sourcePath = "/link",
            target = target,
            targetDir = "/x",
            sourceIsSymlink = true,
            sourceLinkBroken = true,
        )

        assertTrue(report.skipped.single().userLine().contains("失效"))
    }

    // ═══════════════════════════════════════════════════════════════
    // 4. 防自身 / 自身子目录
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `copying a directory into itself is refused before any io`() = runBlocking {
        val source = MemoryEndpoint("src")
        source.addDir("/dir")
        source.addFile("/dir/a.txt", "a")
        val before = source.files.toMap()

        val report = engine().copy(
            source = source,
            sourcePath = "/dir",
            target = source,
            targetDir = "/dir/sub",
            sameEndpoint = true,
        )

        assertEquals(1, report.failures.size)
        assertTrue(report.failures.single().detail.contains("之内"))
        assertEquals("拒绝时必须零 I/O 副作用", before.keys, source.files.keys)
    }

    @Test
    fun `copying an entry onto itself is refused`() = runBlocking {
        val source = MemoryEndpoint("src")
        source.addFile("/dir/a.txt", "a")

        val report = engine().copy(
            source = source,
            sourcePath = "/dir/a.txt",
            target = source,
            targetDir = "/dir",
            targetName = "a.txt",
            sameEndpoint = true,
        )

        assertEquals(1, report.failures.size)
        assertEquals("a", String(source.files["/dir/a.txt"]!!))
    }

    // ═══════════════════════════════════════════════════════════════
    // 5. 原地移动 vs 复制 + 删源
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `in place move uses rename and never copies`() = runBlocking {
        val endpoint = MemoryEndpoint("local")
        endpoint.addFile("/a.txt", "payload")

        val report = engine().move(
            source = endpoint,
            sourcePath = "/a.txt",
            target = endpoint,
            targetDir = "/sub",
            inPlaceAllowed = true,
            sameEndpoint = true,
        )

        assertTrue(report.inPlace)
        assertTrue(report.sourceDeleted)
        assertEquals(1, endpoint.renameCalls)
        assertEquals("payload", String(endpoint.files["/sub/a.txt"]!!))
    }

    @Test
    fun `failed in place rename reports failure instead of silently degrading`() = runBlocking {
        val endpoint = MemoryEndpoint("local")
        endpoint.addFile("/a.txt", "payload")
        endpoint.failRename = true

        val report = engine().move(
            source = endpoint,
            sourcePath = "/a.txt",
            target = endpoint,
            targetDir = "/sub",
            inPlaceAllowed = true,
            sameEndpoint = true,
        )

        assertTrue("原地失败必须如实报失败", report.failures.isNotEmpty())
        assertFalse(report.sourceDeleted)
        assertNotNull("源必须还在", endpoint.files["/a.txt"])
    }

    /**
     * 跨端点移动：复制到目标，**干净成功才删源**。
     *
     * ## ⚠️ 这条测试改过一次，原因值得记
     *
     * 原版把 `targetDir` 也写成 `/dir`（与 `sourcePath` 同一条路径），
     * 并断言结果是 `/dir/dir/a.txt` —— 也就是**把"目录被嵌进同名子目录"
     * 这个错误结构当成了预期值**。
     *
     * 那正是 0.1.24 P0 修复要消灭的形状：「复制到自身子目录」必须被拒绝，
     * 而不是静默造出 `Q/T/Q/T` 这种嵌套树。原断言一旦被修好就会红，
     * **它红是对的** —— 说明判据终于生效了。
     *
     * 现在改成**目标是一个真正的兄弟目录**，于是这条测试测的是它本来要测的东西：
     * 跨端点 ⇒ 走复制 + 校验 + 删源这条路径。
     */
    @Test
    fun `cross endpoint move copies then deletes only on clean success`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addFile("/dir/a.txt", "a")
        source.addFile("/dir/b.txt", "b")

        val report = engine().move(
            source = source,
            sourcePath = "/dir",
            target = target,
            targetDir = "/backup",      // ← 兄弟目录，不是 /dir 自己
            inPlaceAllowed = false,
            sameEndpoint = false,
        )

        assertTrue("跨端点移动必须干净成功：${report.summary()}", report.isClean)
        assertTrue("干净成功才删源", report.sourceDeleted)
        assertNull(source.files["/dir/a.txt"])
        assertNotNull("目标得到副本（cp -r 语义：目录名跟在目标目录下）", target.files["/backup/dir/a.txt"])
        assertNotNull("另一个文件也要到", target.files["/backup/dir/b.txt"])
    }

    /**
     * **正向钉住 P0 判据**：跨端点（不同卷）也**不能**把目录搬进它自己的子目录。
     *
     * 为什么跨端点同样要拦：判据说的是"目标在源子树里"，与"怎么搬字节"无关。
     * 这条与 [P0SelfMoveRegressionTest] 的同名判据互为正反面。
     */
    @Test
    fun `cross endpoint move into its own subdirectory is still refused`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addFile("/dir/a.txt", "a")
        source.addFile("/dir/sub/b.txt", "b")

        val report = engine().move(
            source = source,
            sourcePath = "/dir",
            target = target,
            targetDir = "/dir/sub",
            inPlaceAllowed = false,
            sameEndpoint = false,
        )

        assertTrue("目标在源之内必须拒绝（跨端点也一样）", report.failures.isNotEmpty())
        assertFalse("拒绝时绝不删源", report.sourceDeleted)
        assertNotNull("a.txt 必须还在", source.files["/dir/a.txt"])
        assertNotNull("sub/b.txt 必须还在", source.files["/dir/sub/b.txt"])
    }

    // ═══════════════════════════════════════════════════════════════
    // 6. 流式 I/O：不整文件进内存
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `pumpStream moves bytes in chunks without buffering the whole file`() = runBlocking {
        val payload = ByteArray(300_000) { (it % 251).toByte() }
        val output = ByteArrayOutputStream()
        var chunks = 0

        val total = pumpStream(
            input = ByteArrayInputStream(payload),
            output = output,
            chunkSize = 16 * 1024,
            onChunk = { chunks++ },
        )

        assertEquals(payload.size.toLong(), total)
        assertArrayEquals(payload, output.toByteArray())
        // 300 KB / 16 KB ≈ 19 块 ⇒ 证明是分块搬运而不是一次性 readBytes。
        assertTrue("必须分块搬运，实际 $chunks 块", chunks >= 18)
    }

    @Test
    fun `pumpStream stops when the coroutine is cancelled`() = runBlocking(Dispatchers.Default) {
        // 用一个**慢速**输入流让取消点必然发生：每块 2 KB、每块睡 2 ms，
        // 1 MB 要 1 秒多 —— 而我们在第一批之后就取消。
        // （之前同一条测试用普通 ByteArrayInputStream 会"跑完才轮到取消"，
        //  那是测试不稳定，不是引擎的问题。）
        val payload = ByteArray(1024 * 1024)
        val output = ByteArrayOutputStream()
        val slow = object : InputStream() {
            var position = 0
            override fun read(): Int = if (position < payload.size) payload[position++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (position >= payload.size) return -1
                Thread.sleep(2)
                val n = minOf(len, 2048, payload.size - position)
                System.arraycopy(payload, position, b, off, n)
                position += n
                return n
            }
        }
        // ⚠️ 必须跑在**多线程**调度器上：`pumpStream` 内部除了每块前那一次
        // `ensureActive()` 之外没有挂起点（read/write 都是阻塞调用），
        // 所以在单线程的 `runBlocking` 里 `yield()` 会让它**一路跑完**，
        // 取消永远轮不到 —— 那是测试写法的问题，不是引擎不可取消。
        val job = async(Dispatchers.Default) {
            pumpStream(slow, output, chunkSize = 2048, onChunk = { _ -> })
        }
        // 等它真的开始搬（约 2~10 ms）再取消 —— 用 `delay` 让出线程，
        // 而不是 busy-poll（后者在多核调度下会让测试本身不稳定）。
        kotlinx.coroutines.delay(30)
        job.cancel()
        val cancelled = try {
            job.await()
            false
        } catch (_: CancellationException) {
            true
        }
        assertTrue("取消必须生效（大文件可取消是用户明确要求）", cancelled)
        assertTrue("取消后不应写完整个文件，实际 ${output.size()}", output.size() < payload.size)
    }

    @Test
    fun `copy of a file compares sizes for verification`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addFile("/f.bin", "0123456789")

        val report = engine().copy(source, "/f.bin", target, "/backup")

        assertTrue(report.isClean)
        assertEquals(10L, target.files["/backup/f.bin"]!!.size.toLong())
    }

    @Test
    fun `progress reports phases in order`() = runBlocking {
        val source = MemoryEndpoint("src")
        val target = MemoryEndpoint("dst")
        source.addFile("/dir/a.txt", "aaa")
        source.addFile("/dir/b.txt", "bbb")
        val phases = mutableListOf<TransferPhase>()

        FileTransfer(onProgress = { phases += it.phase }).copy(source, "/dir", target, "/dir2")

        assertTrue("必须报告扫描阶段", phases.contains(TransferPhase.SCANNING))
        assertTrue("必须报告复制阶段", phases.contains(TransferPhase.COPYING))
        assertTrue("必须报告完成", phases.contains(TransferPhase.DONE))
    }

    @Test
    fun `cancelled report never claims it is safe to delete`() {
        assertFalse(TransferReport.cancelled().safeToDeleteSource)
        assertFalse(TransferReport.cancelled().isClean)
    }

    private fun assertArrayEquals(expected: ByteArray, actual: ByteArray) {
        assertEquals(expected.size, actual.size)
        assertTrue("字节内容必须一致", expected.contentEquals(actual))
    }
}
