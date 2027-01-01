package com.cufiles.data

import com.cufiles.core.*
import com.cufiles.ui.browser.FileContextMenu
import org.junit.Assert.*
import org.junit.Test

class TreeStorageTest {
    private val record = TreeRecord(18, "content://sample/tree/root", "root", "Termux Home")

    @Test fun `opaque document IDs never become filesystem paths and up exits through storage`() {
        val root = record.location
        val child = root.child("opaque:46", "Notes").child("foo/bar:172", "2027")
        assertEquals("/storage/18/Notes/2027", child.displayPath)
        assertEquals(listOf("Termux Home", "Notes", "2027"), PathBreadcrumb.split(child).takeLast(3).map { it.name })
        val nav = DualPaneNavigator(leftInitial = child, rightInitial = root)
        repeat(2) { assertTrue(nav.goUp(Slot.LEFT)) }
        assertEquals(root, nav.current(Slot.LEFT))
        assertTrue(nav.goUp(Slot.LEFT))
        assertEquals(FileLocation.LocalPath.of("/storage"), nav.current(Slot.LEFT))
    }

    @Test fun `sidebar rename preserves marker number and provider name`() {
        val renamed = record.copy(alias = "工作区")
        assertEquals("工作区", renamed.title)
        assertEquals("18", renamed.marker().name)
        assertEquals("Termux Home", renamed.marker().recordSummary)
        assertEquals(record.uri, renamed.marker().document?.treeUri)
        assertTrue(renamed.marker().isTreeRecord)
        assertFalse(renamed.location.child("other", "file").isRecord)
    }

    @Test fun `marker has no destructive filesystem commands even in a mixed selection`() {
        val marker = record.marker()
        assertTrue(FileContextMenu.forEntry(marker, PaneSideRef.LEFT).isEmpty())
        assertEquals("仅删除记录", FileContextMenu.dangerousGroup(marker).single().title)
        val mixed = listOf(marker, marker.copy(document = null, name = "emulated"))
        assertTrue(FileContextMenu.forSelection(mixed, PaneSideRef.RIGHT).isEmpty())
        assertEquals("仅删除记录", FileContextMenu.dangerousGroupForSelection(mixed).single().title)
        assertFalse(TreeStorage.validName("../test"))
        assertFalse(TreeStorage.validName(".."))
        assertTrue(TreeStorage.validName("笔记 2027"))
    }
}
