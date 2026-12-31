package com.cufiles.ui.browser

import com.cufiles.data.EntryPermissions
import com.cufiles.core.Slot
import com.cufiles.core.FileLocation
import com.cufiles.data.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.1.71：原地重命名的纯判定 + 扩展名变化确认口径 + 复制/移动目标高亮判定。
 */
class InlineRenameTest {

    private fun entry(name: String, directory: Boolean = false) = FileEntry(
        id = "/storage/emulated/0/Download/$name",
        name = name,
        path = "/storage/emulated/0/Download/$name",
        isDirectory = directory,
        size = if (directory) -1L else 12L,
        lastModified = 0L,
        hidden = name.startsWith("."),
        permissions = EntryPermissions(true, true, directory),
    )

    @Test
    fun `empty name is rejected and unchanged name is a no-op`() {
        val e = entry("a.txt")
        assertEquals(RenameDecision.EmptyName, decideInlineRename(e, ""))
        assertEquals(RenameDecision.EmptyName, decideInlineRename(e, "   "))
        assertEquals(RenameDecision.Unchanged, decideInlineRename(e, "a.txt"))
        assertEquals("首尾空格不算改名内容", RenameDecision.Unchanged, decideInlineRename(e, "  a.txt  "))
    }

    @Test
    fun `file name change without extension change applies directly`() {
        val e = entry("a.txt")
        assertEquals(RenameDecision.Apply("b.txt"), decideInlineRename(e, "b.txt"))
        assertEquals("扩展名大小写不算扩展名变更", RenameDecision.Apply("b.TXT"), decideInlineRename(e, "b.TXT"))
        assertEquals(
            "中间加点但不改最后扩展名 ⇒ 直接应用",
            RenameDecision.Apply("b.2026.txt"),
            decideInlineRename(e, "b.2026.txt"),
        )
    }

    @Test
    fun `file extension changes require confirmation including add remove and replace`() {
        val e = entry("photo.jpeg")
        assertEquals(
            RenameDecision.ConfirmExtension("photo.png", "jpeg", "png"),
            decideInlineRename(e, "photo.png"),
        )
        assertEquals(
            "去掉扩展名也要确认",
            RenameDecision.ConfirmExtension("photo", "jpeg", ""),
            decideInlineRename(e, "photo"),
        )
        assertEquals(
            "无扩展名文件加上扩展名也要确认",
            RenameDecision.ConfirmExtension("Makefile.txt", "", "txt"),
            decideInlineRename(entry("Makefile"), "Makefile.txt"),
        )
        assertEquals(
            "多段扩展名只比较最后一段",
            RenameDecision.Apply("archive.renamed.gz"),
            decideInlineRename(entry("archive.tar.gz"), "archive.renamed.gz"),
        )
    }

    @Test
    fun `directory rename never asks extension confirmation even when name contains a dot`() {
        val dir = entry("my.folder", directory = true)
        assertEquals(RenameDecision.Apply("my.archive"), decideInlineRename(dir, "my.archive"))
        assertEquals(RenameDecision.Apply("plain"), decideInlineRename(dir, "plain"))
    }

    @Test
    fun `extension label is explicit for missing extension`() {
        assertEquals(".png", extensionLabel("png"))
        assertEquals("无扩展名", extensionLabel(""))
    }

    @Test
    fun `transfer destination highlight only for real changes and never delete`() {
        // 复制成功的普通报告（copied 非空）⇒ 标目标。
        assertTrue(
            transferChangedDestination(
                com.cufiles.core.TransferReport(copied = listOf("/dst/a.txt")),
            ),
        )
        // 空目录干净复制（copied 为空但 isClean）⇒ 目录确实建出来了，也算变更。
        assertTrue(transferChangedDestination(com.cufiles.core.TransferReport()))
        // 同名跳过 / 取消 ⇒ 不标。
        assertFalse(
            transferChangedDestination(
                com.cufiles.core.TransferReport(
                    skipped = listOf(
                        com.cufiles.core.SkipNote(
                            path = "/src/a.txt",
                            reason = com.cufiles.core.SkipReason.TARGET_EXISTS,
                            detail = "/dst/a.txt",
                        ),
                    ),
                ),
            ),
        )
        assertFalse(
            transferChangedDestination(
                com.cufiles.core.TransferReport(cancelled = true, copied = listOf("/dst/partial")),
            ),
        )
    }

    @Test
    fun `inline rename target keeps slot directory and entry identity`() {
        val e = entry("a.txt")
        val dir = FileLocation.LocalPath.of("/storage/emulated/0/Download")
        val target = InlineRenameTarget(Slot.RIGHT, dir, e)
        assertEquals(Slot.RIGHT, target.slot)
        assertEquals(dir, target.directory)
        assertEquals(e.id, target.entry.id)
    }
}
