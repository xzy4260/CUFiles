package com.cufiles.data

import com.cufiles.core.ArchivePaths
import com.cufiles.core.Capability
import com.cufiles.core.CapabilityDenial
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.FileTransfer
import com.cufiles.core.PaneSide
import com.cufiles.core.RemotePaths
import com.cufiles.core.TransferEndpoint
import com.cufiles.core.TransferNode
import com.cufiles.core.TransferPhase
import com.cufiles.core.TransferProgress
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream

/** 0.1.81：压缩包只读仓库 + 解压复制（ArchiveTransferEndpoint / FileTransfer / Launcher）。 */
class ArchiveRepositoryTransferTest {

    private lateinit var dir: File
    private lateinit var zip: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("cufiles-archive-repo").toFile()
        zip = File(dir, "data.zip")
        ZipOutputStream(FileOutputStream(zip)).use { z ->
            fun put(name: String, text: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
            put("folder/a.txt", "alpha")
            put("folder/sub/b.txt", "bravo")
            put("top.txt", "top")
            put(".hidden", "hidden")
        }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private class FakeDelegate : FileRepository {
        var listCalls = 0
        override suspend fun list(location: FileLocation, sort: SortOrder, filter: ListFilter): FileResult<List<FileEntry>> {
            listCalls++
            return FileResult.ok(emptyList())
        }

        override suspend fun existsAsDirectory(location: FileLocation): Boolean = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(parent: FileLocation, name: String, directory: Boolean) =
            FileResult.ok(
                FileEntry(
                    id = "${(parent as? FileLocation.LocalPath)?.path}/$name",
                    name = name,
                    path = "${(parent as? FileLocation.LocalPath)?.path}/$name",
                    isDirectory = directory,
                    size = -1,
                    lastModified = 0,
                    hidden = false,
                ),
            )

        override fun localPathOf(location: FileLocation): String? =
            (location as? FileLocation.LocalPath)?.path

        override suspend fun statTree(location: FileLocation, limits: DirectorySizeLimits) =
            FileResult.ok(DirectorySizeResult(1, 1, 0, 0))

        override suspend fun capabilityOf(location: FileLocation, action: FileAction, entry: FileEntry?) =
            Capability.allow()
    }

    private class MemoryEndpoint : TransferEndpoint {
        override val label: String = "memory-target"
        val files = LinkedHashMap<String, ByteArray>()
        val dirs = LinkedHashSet<String>()

        override suspend fun stat(path: String): TransferNode? {
            val p = RemotePaths.normalize(path)
            if (p in dirs) return TransferNode(p, RemotePaths.nameOf(p), true)
            val bytes = files[p] ?: return null
            return TransferNode(p, RemotePaths.nameOf(p), false, bytes.size.toLong())
        }

        override suspend fun list(path: String): Result<List<TransferNode>> {
            val p = RemotePaths.normalize(path)
            val childNames = (dirs + files.keys).filter { it != p && RemotePaths.parentOf(it) == p }
            return Result.success(childNames.mapNotNull { stat(it) })
        }

        override suspend fun openRead(path: String): Result<InputStream> =
            files[RemotePaths.normalize(path)]?.let { Result.success(ByteArrayInputStream(it)) }
                ?: Result.failure(IllegalStateException("missing"))

        override suspend fun createDirectory(path: String): Result<Unit> {
            var p = RemotePaths.normalize(path)
            while (p != "/" && dirs.add(p)) {
                p = RemotePaths.parentOf(p) ?: break
            }
            dirs += "/"
            return Result.success(Unit)
        }

        override suspend fun writeFile(path: String, size: Long, body: InputStream): Result<Unit> {
            val p = RemotePaths.normalize(path)
            files[p] = body.readBytes()
            RemotePaths.parentOf(p)?.let { parent ->
                var c = parent
                while (c != "/" && dirs.add(c)) c = RemotePaths.parentOf(c) ?: break
            }
            return Result.success(Unit)
        }

        override suspend fun renameInPlace(from: String, to: String): Result<Unit> =
            Result.failure(IllegalStateException("read-only target test"))

        override suspend fun delete(path: String): Result<Unit> {
            files.remove(RemotePaths.normalize(path))
            return Result.success(Unit)
        }
    }

    @Test
    fun `wrapper lists archive directory with sorting filtering and capability restrictions`() = runBlocking {
        val delegate = FakeDelegate()
        val repo = ArchiveAwareFileRepository(delegate)
        val root = ArchivePaths.rootLocation(zip.absolutePath)

        val default = repo.list(root, SortOrder.DEFAULT, ListFilter.DEFAULT).valueOrFail()
        assertEquals(listOf("folder", "top.txt"), default.map { it.name })
        assertTrue(default.first().isDirectory)
        assertEquals("top.txt", default[1].name)
        assertEquals(3L, default[1].size)
        assertFalse(default[1].permissions.writable)
        assertEquals(0, delegate.listCalls)

        val hidden = repo.list(root, SortOrder.DEFAULT, ListFilter.DEFAULT.copy(showHidden = true)).valueOrFail()
        assertEquals(listOf(".hidden", "folder", "top.txt"), hidden.map { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER))

        val folder = ArchivePaths.location(zip.absolutePath, "folder")
        val filtered = repo.list(folder, SortOrder.DEFAULT, ListFilter.DEFAULT.copy(keyword = "A")).valueOrFail()
        assertEquals(listOf("a.txt"), filtered.map { it.name })

        val virtualEntry = folder
        assertTrue(repo.existsAsDirectory(folder))
        assertEquals(archiveParent(), repo.parentOf(root))
        assertEquals(ArchivePaths.rootLocation(zip.absolutePath), repo.parentOf(folder))
        assertNull(repo.localPathOf(folder))
        assertNull(repo.localPathOf(root))
        assertTrue(repo.canAccess(folder))

        assertEquals(Capability.allow(), repo.capabilityOf(folder, FileAction.COPY))
        assertEquals(Capability.allow(), repo.capabilityOf(folder, FileAction.READ_STREAM))
        val deleteCap = repo.capabilityOf(folder, FileAction.DELETE)
        assertFalse(deleteCap.allowed)
        assertEquals(CapabilityDenial.READ_ONLY, deleteCap.denial)
        assertTrue(deleteCap.userReason().contains("只读"))
        assertFalse(repo.capabilityOf(folder, FileAction.MOVE).allowed)
        assertFalse(repo.capabilityOf(folder, FileAction.WRITE_STREAM).allowed)

        assertTrue(repo.create(folder, "new.txt", false).isFailure)
        assertTrue(repo.delete(virtualEntry).isFailure)
        assertTrue(repo.rename(virtualEntry, "x").isFailure)

        val stats = repo.statTree(root, DirectorySizeLimits()).valueOrFail()
        assertEquals(5L + 5L + 3L + 6L, stats.bytes) // alpha + bravo + top + hidden
        assertEquals(4, stats.files)
        assertEquals(2, stats.directories)

        // 非虚拟路径原样委托。
        val nonVirtual = archiveParent()
        repo.list(nonVirtual, SortOrder.DEFAULT, ListFilter.DEFAULT)
        assertEquals(1, delegate.listCalls)
        assertEquals(Capability.allow(), repo.capabilityOf(nonVirtual, FileAction.DELETE))
    }

    private fun archiveParent(): FileLocation.LocalPath = FileLocation.LocalPath.of(dir.absolutePath)

    private fun <T> FileResult<T>.valueOrFail(): T = when (this) {
        is FileResult.Ok -> value
        is FileResult.Failed -> throw AssertionError(error.userMessage())
    }

    @Test
    fun `archive transfer endpoint extracts a directory with hidden files and reports real progress`() = runBlocking {
        val target = MemoryEndpoint()
        val progress = ArrayList<TransferProgress>()
        val transfer = FileTransfer(onProgress = { progress += it })
        val sourceRoot = ArchivePaths.rootLocation(zip.absolutePath).path
        val sourceLocation = ArchivePaths.location(zip.absolutePath, "folder")
        val report = transfer.copy(
            source = ArchiveTransferEndpoint(),
            sourcePath = ArchivePaths.location(zip.absolutePath, "folder").path,
            target = target,
            targetDir = "/dst",
            targetName = "folder",
        )
        assertTrue("目录应完整解压：${report.failures} / ${report.skipped}", report.isClean)
        assertEquals("alpha", String(target.files["/dst/folder/a.txt"]!!))
        assertEquals("bravo", String(target.files["/dst/folder/sub/b.txt"]!!))
        assertTrue("/dst/folder/sub" in target.dirs)
        assertTrue("源压缩包仍在", zip.exists())
        assertTrue(progress.any { it.phase == TransferPhase.COPYING && it.bytesTotal > 0L && it.bytesDone > 0L })

        // 单文件解压 + 未知大小时按需统计。
        val single = transfer.copy(
            source = ArchiveTransferEndpoint(),
            sourcePath = ArchivePaths.location(zip.absolutePath, "top.txt").path,
            target = target,
            targetDir = "/single",
            targetName = "renamed.txt",
        )
        assertTrue(single.isClean)
        assertEquals("top", String(target.files["/single/renamed.txt"]!!))
        // 确认 sourceLocation 可解析（避免测试构造笔误）
        assertEquals(zip.absolutePath, ArchivePaths.parse(sourceLocation)!!.archivePath)
        assertEquals(zip.absolutePath, ArchivePaths.parse(sourceRoot)!!.archivePath)
    }

    @Test
    fun `launcher copies archive entry to another pane through archive endpoint`() = runBlocking {
        val wrapper = ArchiveAwareFileRepository(FakeDelegate())
        val target = MemoryEndpoint()
        val launcher = FileOperationsLauncher(
            repository = wrapper,
            localEndpoint = { target },
            remoteEndpointOf = { null },
        )
        val virtualFolder = ArchivePaths.location(zip.absolutePath, "folder")
        val intent = launcher.snapshotIntent(
            sourcePane = PaneSideRef.LEFT,
            // 与真实调用点同形：父目录（压缩包根）+ entryName。
            sourcePath = ArchivePaths.rootLocation(zip.absolutePath).path,
            entryName = "folder",
            targetPane = PaneSideRef.RIGHT,
            targetDir = "/Download",
            move = false,
            sourceLocation = virtualFolder,
            targetLocation = FileLocation.LocalPath.of("/Download"),
        )
        assertEquals(ArchivePaths.location(zip.absolutePath, "folder").path, intent.sourcePath)
        val outcome = launcher.execute(intent) { }
        assertTrue("期望复制完成，实际 ${outcome.userMessage()}", outcome is OperationOutcome.Done)
        assertEquals("alpha", String(target.files["/Download/folder/a.txt"]!!))
        assertEquals("bravo", String(target.files["/Download/folder/sub/b.txt"]!!))
    }

    @Test
    fun `archive transfer endpoint list resolves unknown compressed entry size for progress`() = runBlocking {
        val bz2 = File(dir, "note.txt.bz2")
        BZip2CompressorOutputStream(FileOutputStream(bz2)).use { it.write("hello bzip2".toByteArray()) }
        val endpoint = ArchiveTransferEndpoint()
        val root = ArchivePaths.rootLocation(bz2.absolutePath).path

        val child = endpoint.list(root).getOrThrow().single()
        assertEquals("note.txt", child.name)
        assertEquals(
            "0.1.82：list 必须解析未知大小（bz2 解压后 11B），否则目录复制总进度为 0 进度条不动",
            11L,
            child.size,
        )

        val target = MemoryEndpoint()
        val progress = ArrayList<TransferProgress>()
        val transfer = FileTransfer(onProgress = { progress += it })
        val report = transfer.copy(
            source = endpoint,
            sourcePath = child.path,
            target = target,
            targetDir = "/bz2",
            targetName = "note.txt",
        )
        assertTrue("复制应成功：${report.failures}", report.isClean)
        assertEquals("hello bzip2", String(target.files["/bz2/note.txt"]!!))
        assertTrue(
            "单文件解压复制必须带已知总量与已传字节的进度事件",
            progress.any {
                it.phase == TransferPhase.COPYING && it.bytesTotal == 11L && it.bytesDone == 11L
            },
        )
    }

    @Test
    fun `archive endpoint rejects writes and missing entries`() = runBlocking {
        val endpoint = ArchiveTransferEndpoint()
        val folder = ArchivePaths.location(zip.absolutePath, "folder").path
        assertTrue(endpoint.createDirectory("$folder/new").isFailure)
        assertTrue(endpoint.writeFile("$folder/new.txt", 1, ByteArrayInputStream(byteArrayOf(1))).isFailure)
        assertTrue(endpoint.renameInPlace(folder, "${folder}2").isFailure)
        assertTrue(endpoint.delete(folder).isFailure)
        assertTrue(endpoint.openRead(ArchivePaths.location(zip.absolutePath, "missing").path).isFailure)
        assertTrue(endpoint.list("/not-an-archive!:/x").isFailure)
        assertNull(endpoint.stat("/not-an-archive!:/x"))
    }
}
