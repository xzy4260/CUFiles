package com.cufiles.data

import com.cufiles.core.FileLocation
import kotlinx.coroutines.runBlocking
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
 * [NativeFileRepository] 的行为测试。
 *
 * 用 JUnit 的 [TemporaryFolder] 造一个真实目录树，因此不需要模拟器也不会污染
 * 用户存储；权限判定通过 `permissionOverride` 注入，避免依赖真实 Android 运行时。
 */
class NativeFileRepositoryTest {
    @Test fun `renaming onto a dangling link must preserve both entries`() = runBlocking {
        val source = tempFolder.newFile("data.txt").apply { writeText("my data") }
        val link = source.resolveSibling("link.txt").toPath()
        java.nio.file.Files.createSymbolicLink(link, link.resolveSibling("missing"))
        val result = repository().rename(FileLocation.LocalPath.of(source.path), "link.txt")
        assertTrue(result is FileResult.Failed && result.error == FileOperationError.AlreadyExists)
        assertTrue(java.nio.file.Files.isSymbolicLink(link))
        assertEquals("my data", source.readText())
    }


    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun repository(allowed: Boolean = true) = NativeFileRepository(
        sdkInt = 33,
        hasManageStorage = allowed,
        permissionOverride = { allowed },
        // 空挂载表 = 不启用伪文件系统过滤（临时目录在宿主 /tmp 上，见 mountTypes 的说明）。
        mountTypes = { emptyMap() },
    )

    private fun setupTree(): File {
        val root = tempFolder.newFolder("home")
        File(root, "DCIM").mkdirs()
        File(root, "Download").mkdirs()
        File(root, "notes.txt").writeText("hello")
        File(root, "photo.PNG").writeBytes(ByteArray(2048))
        File(root, ".hidden").writeText("secret")
        return root
    }

    @Test
    fun `list returns sorted and filtered children`() = runBlocking {
        val root = setupTree()
        val repo = repository()

        val result = repo.list(FileLocation.LocalPath.of(root.absolutePath))
        assertTrue(result.isOk)
        val names = result.valueOrNull!!.map { it.name }
        assertEquals("目录置顶且按名称升序，隐藏文件默认不显示", listOf("DCIM", "Download", "notes.txt", "photo.PNG"), names)
    }

    @Test
    fun `list honours the filter argument`() = runBlocking {
        val root = setupTree()
        val repo = repository()

        val result = repo.list(
            FileLocation.LocalPath.of(root.absolutePath),
            filter = ListFilter(keyword = "photo"),
        )
        assertEquals(listOf("photo.PNG"), result.valueOrNull!!.map { it.name })

        val withHidden = repo.list(
            FileLocation.LocalPath.of(root.absolutePath),
            filter = ListFilter(showHidden = true),
        )
        assertTrue(withHidden.valueOrNull!!.any { it.name == ".hidden" })
    }

    @Test
    fun `list maps missing and non-directory paths to typed errors`() = runBlocking {
        val root = setupTree()
        val repo = repository()

        val missing = repo.list(FileLocation.LocalPath.of(root.absolutePath + "/nope"))
        assertEquals(FileOperationError.NotFound, missing.errorOrNull)

        val notDir = repo.list(FileLocation.LocalPath.of(File(root, "notes.txt").absolutePath))
        assertEquals(FileOperationError.NotDirectory, notDir.errorOrNull)
    }

    @Test
    fun `list without permission fails instead of throwing`() = runBlocking {
        val root = setupTree()
        val repo = repository(allowed = false)
        val result = repo.list(FileLocation.LocalPath.of(root.absolutePath))
        assertTrue(result.isFailure)
        assertEquals(FileOperationError.PermissionDenied, result.errorOrNull)
    }

    @Test
    fun `create makes directories and files`() = runBlocking {
        val root = setupTree()
        val repo = repository()

        val dir = repo.create(FileLocation.LocalPath.of(root.absolutePath), "NewFolder", directory = true)
        assertTrue(dir.isOk)
        assertTrue(dir.valueOrNull!!.isDirectory)
        assertTrue(File(root, "NewFolder").isDirectory)

        val file = repo.create(FileLocation.LocalPath.of(root.absolutePath), "new.txt", directory = false)
        assertTrue(file.isOk)
        assertFalse(file.valueOrNull!!.isDirectory)
        assertTrue(File(root, "new.txt").isFile)
    }

    @Test
    fun `create rejects invalid names and duplicates`() = runBlocking {
        val root = setupTree()
        val repo = repository()
        val location = FileLocation.LocalPath.of(root.absolutePath)

        assertEquals(FileOperationError.InvalidName, repo.create(location, "  ", true).errorOrNull)
        assertEquals(FileOperationError.InvalidName, repo.create(location, "a/b", true).errorOrNull)
        assertEquals(FileOperationError.AlreadyExists, repo.create(location, "notes.txt", false).errorOrNull)
    }

    @Test
    fun `parentOf walks up to the location and handles roots`() {
        val repo = NativeFileRepository(sdkInt = 33, permissionOverride = { true }, mountTypes = { emptyMap() })
        assertEquals(
            FileLocation.LocalPath("/storage/emulated/0/DCIM"),
            repo.parentOf(FileLocation.LocalPath("/storage/emulated/0/DCIM/Camera")),
        )
        assertNull(repo.parentOf(FileLocation.LocalPath("/storage/emulated/0")))
        assertNull("SAF 不支持本地父目录", repo.parentOf(FileLocation.SafUri("content://tree/1", "doc")))
    }

    @Test
    fun `localPathOf accepts native remote paths only`() {
        val repo = NativeFileRepository(sdkInt = 33, permissionOverride = { true }, mountTypes = { emptyMap() })
        assertEquals("/storage/emulated/0/DCIM", repo.localPathOf(FileLocation.LocalPath("/sdcard/DCIM")))
        assertEquals(
            "/data/local/tmp",
            repo.localPathOf(FileLocation.RemotePath(com.cufiles.core.GrantMethod.NATIVE, "/data/local/tmp")),
        )
        assertNull(repo.localPathOf(FileLocation.RemotePath(com.cufiles.core.GrantMethod.ROOT, "/data/local/tmp")))
        assertNull(repo.localPathOf(FileLocation.SafUri("content://tree/1", "doc")))
    }

    @Test
    fun `entry metadata is filled in`() = runBlocking {
        val root = setupTree()
        val repo = repository()
        val result = repo.list(FileLocation.LocalPath.of(root.absolutePath))
        val photo = result.valueOrNull!!.first { it.name == "photo.PNG" }
        assertEquals(2048L, photo.size)
        assertEquals("png", photo.extension)
        assertEquals("image/png", photo.mimeType)
        assertFalse(photo.hidden)
        assertEquals(File(root, "photo.PNG").absolutePath.let { com.cufiles.data.StoragePaths.canonical(it) }, photo.path)

        val dcim = result.valueOrNull!!.first { it.name == "DCIM" }
        assertTrue(dcim.isDirectory)
        assertEquals(-1L, dcim.size)
        assertNull(dcim.mimeType)
    }

    @Test
    fun `isReadable reflects permission and directory state`() = runBlocking {
        val root = setupTree()
        val allowed = repository(allowed = true)
        val denied = repository(allowed = false)
        assertTrue(allowed.isReadable(FileLocation.LocalPath.of(root.absolutePath)))
        assertFalse(denied.isReadable(FileLocation.LocalPath.of(root.absolutePath)))
        assertFalse(allowed.isReadable(FileLocation.LocalPath.of(root.absolutePath + "/nope")))
        assertNotNull(allowed.toString())
    }
}
