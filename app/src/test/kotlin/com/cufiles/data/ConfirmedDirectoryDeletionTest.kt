package com.cufiles.data

import com.cufiles.core.ArchivePaths
import com.cufiles.core.FileLocation
import com.cufiles.data.remote.RemoteRouterRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ConfirmedDirectoryDeletionTest {
    @get:Rule val temp = TemporaryFolder()

    private fun repo(native: FileRepository = NativeFileRepository()): FileRepository {
        val local = HybridFileRepository(
            native = { native },
            shizuku = { error("本地删除无需 Shizuku") },
            root = { error("本地删除无需 Root") },
            rootAvailable = { false },
        )
        return ArchiveAwareFileRepository(RemoteRouterRepository(local, activeConfigProvider = { null }))
    }

    private fun launcher(repository: FileRepository = repo()) = FileOperationsLauncher(
        repository = repository,
        remoteEndpointOf = { null },
    )

    private fun File.location() = FileLocation.LocalPath.of(absolutePath)

    @Test
    fun `only confirmed deletion visits nested and hidden contents through all local routers`() = runBlocking {
        val dir = temp.newFolder("ordinary folder")
        val child = File(dir, "nested/inner/.nomedia").apply { parentFile!!.mkdirs(); writeText("hidden") }
        File(dir, "empty").mkdir()
        File(dir, "文件.txt").writeText("inside")
        val sibling = temp.newFile("keep").apply { writeText("safe") }
        val launcher = launcher()
        assertTrue(launcher.delete(dir.location()).errorOrNull?.cause is DirectoryNotEmptyFailure)
        assertEquals("hidden", child.readText())
        assertTrue(launcher.delete(dir.location(), includeContents = true).isOk)
        assertFalse(dir.exists())
        assertEquals("safe", sibling.readText())
    }

    @Test
    fun `links to sibling directories cycles and dangling links are leaves`() = runBlocking {
        val outside = temp.newFolder("outside")
        val keep = File(outside, "keep.txt").apply { writeText("sentinel") }
        val dir = temp.newFolder("remove")
        Files.createSymbolicLink(File(dir, "outside").toPath(), outside.toPath())
        Files.createSymbolicLink(File(dir, "cycle").toPath(), dir.toPath())
        Files.createSymbolicLink(File(dir, "broken").toPath(), File(outside, "gone").toPath())
        assertTrue(launcher().delete(dir.location(), includeContents = true).isOk)
        assertFalse(dir.exists())
        assertEquals("sentinel", keep.readText())
    }

    @Test
    fun `a folder replaced by a link after confirmation cannot erase its target`() = runBlocking {
        val target = temp.newFolder("target")
        val keep = File(target, "keep").apply { writeText("ok") }
        val link = File(temp.root, "link")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        assertTrue(launcher().delete(link.location(), includeContents = true).isOk)
        assertFalse(Files.isSymbolicLink(link.toPath()))
        assertEquals("ok", keep.readText())
    }

    @Test
    fun `archive entry and storage roots remain protected`() = runBlocking {
        val archive = temp.newFile("sample.zip").apply { writeText("intact") }
        val repo = repo(NativeFileRepository(permissionOverride = { false }, mountTypes = { emptyMap() }))
        val virtual = ArchivePaths.location(archive.path, "folder")
        assertEquals(FileOperationError.Unsupported, repo.deleteConfirmedDirectory(virtual).errorOrNull)
        assertEquals("intact", archive.readText())
        for (path in listOf("/", "/storage", "/storage/emulated", "/sdcard", "/storage/emulated/0")) {
            assertTrue(repo.deleteConfirmedDirectory(FileLocation.LocalPath.of(path)).errorOrNull?.cause is VirtualRootFailure)
        }
    }

    @Test
    fun `a mounted subtree is not traversed and the original failure reaches the caller`() = runBlocking {
        val parent = temp.newFolder("parent")
        val mount = File(parent, "mount").apply { mkdir() }
        val keep = File(mount, "keep").apply { writeText("safe") }
        val native = NativeFileRepository(mountTypes = { mapOf(mount.absolutePath to "ext4") })
        val result = launcher(repo(native)).delete(parent.location(), includeContents = true)
        assertTrue(result.errorOrNull?.cause is DirectoryDeletionFailure)
        assertTrue(result.errorOrNull?.cause?.message.orEmpty().contains("mount"))
        assertEquals("safe", keep.readText())
    }

    @Test
    fun `denied directory access leaves files untouched without returning the generic read error`() = runBlocking {
        val dir = temp.newFolder("restricted")
        val child = File(dir, "keep").apply { writeText("intact") }
        val denied = NativeFileRepository(permissionOverride = { false })
        val result = launcher(repo(denied)).delete(dir.location(), includeContents = true)
        assertEquals(FileOperationError.PermissionDenied, result.errorOrNull)
        assertEquals("intact", child.readText())
    }
}
