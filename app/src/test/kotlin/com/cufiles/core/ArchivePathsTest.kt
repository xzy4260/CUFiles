package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.1.81：压缩包虚拟路径编码 / 解析 / 上级 / 路径栏显示。 */
class ArchivePathsTest {

    private val archive = "/storage/emulated/0/Download/books.zip"

    @Test
    fun `encode and parse round trip root and nested paths`() {
        val root = ArchivePaths.rootLocation(archive)
        val refRoot = ArchivePaths.parse(root.path)!!
        assertEquals(archive, refRoot.archivePath)
        assertEquals("", refRoot.innerPath)
        assertTrue(refRoot.isRoot)
        assertEquals(archive, ArchivePaths.parse(root)!!.archivePath)

        val nested = ArchivePaths.location(archive, "/folder//sub/./a.txt")
        val refNested = ArchivePaths.parse(nested.path)!!
        assertEquals("folder/sub/a.txt", refNested.innerPath)
        assertEquals(listOf("folder", "sub", "a.txt"), refNested.innerSegments)
        assertFalse(refNested.isRoot)
        assertEquals(nested, ArchivePaths.location(archive, refNested.innerPath))
    }

    @Test
    fun `inner path normalization never escapes archive root`() {
        assertEquals("a/c", ArchivePaths.normalizeInner("a/b/../c"))
        assertEquals("x", ArchivePaths.normalizeInner("../../x"))
        assertEquals("", ArchivePaths.normalizeInner("/./"))
        assertEquals("dir/file", ArchivePaths.joinInner("dir", "file"))
    }

    @Test
    fun `normal filesystem paths are not parsed as archive paths`() {
        assertNull(ArchivePaths.parse("/storage/emulated/0/Download/books.zip"))
        assertNull(ArchivePaths.parse("/storage/emulated/0/Download/foo!:bar.zip"))
        assertNull(ArchivePaths.parse("relative.zip!:/x"))
        assertNull(ArchivePaths.parse(FileLocation.RemotePath(GrantMethod.NATIVE, "/a.zip")))
        assertFalse(ArchivePaths.isArchiveLocation(FileLocation.LocalPath.of(archive)))
    }

    @Test
    fun `parent inside archive stays inside while parent of root closes archive`() {
        val root = ArchivePaths.rootLocation(archive)
        val folder = ArchivePaths.location(archive, "folder")
        val sub = ArchivePaths.location(archive, "folder/sub")

        assertEquals(root, ArchivePaths.parentOf(folder))
        assertEquals(folder, ArchivePaths.parentOf(sub))
        assertEquals(
            "压缩包根的上一级是压缩包所在目录（关闭压缩包）",
            FileLocation.LocalPath.of("/storage/emulated/0/Download"),
            ArchivePaths.parentOf(root),
        )
        assertEquals(
            "路径外层根再上一级为系统根",
            FileLocation.LocalPath.of("/"),
            ArchivePaths.parentOf(ArchivePaths.rootLocation("/a.zip")),
        )
    }

    @Test
    fun `navigator go up walks inner folders then returns to containing directory`() {
        val nav = DualPaneNavigator(
            leftInitial = ArchivePaths.location(archive, "folder/sub"),
            rightInitial = FileLocation.LocalPath.of("/storage/emulated/0"),
            activePane = Slot.LEFT,
        )
        assertTrue(nav.canGoUp(Slot.LEFT))
        assertTrue(nav.goUp(Slot.LEFT))
        assertEquals(ArchivePaths.location(archive, "folder"), nav.current(Slot.LEFT))
        assertTrue(nav.goUp(Slot.LEFT))
        assertEquals(ArchivePaths.rootLocation(archive), nav.current(Slot.LEFT))
        assertTrue("压缩包根仍可上一级（关闭压缩包）", nav.canGoUp(Slot.LEFT))
        assertTrue(nav.goUp(Slot.LEFT))
        assertEquals(FileLocation.LocalPath.of("/storage/emulated/0/Download"), nav.current(Slot.LEFT))
    }

    @Test
    fun `editable path text only shows the real archive path inside archive`() {
        val sub = ArchivePaths.location(archive, "folder/sub")
        assertEquals(archive, PathBreadcrumb.editableText(sub))
        assertEquals(archive, PathBreadcrumb.editableText(ArchivePaths.rootLocation(archive)))
    }

    @Test
    fun `submitting the displayed archive path stays inside archive`() {
        val sub = ArchivePaths.location(archive, "folder/sub")
        assertEquals(sub, PathBreadcrumb.resolveInput(archive, sub))
        val other = PathBreadcrumb.resolveInput("/storage/emulated/0/DCIM", sub)
        assertEquals(FileLocation.LocalPath.of("/storage/emulated/0/DCIM"), other)
    }

    @Test
    fun `display path replaces internal marker`() {
        assertEquals(
            "$archive!/folder/a.txt",
            ArchivePaths.displayPath(ArchivePaths.location(archive, "folder/a.txt").path),
        )
        assertEquals(archive, ArchivePaths.displayPath(archive))
    }
}
