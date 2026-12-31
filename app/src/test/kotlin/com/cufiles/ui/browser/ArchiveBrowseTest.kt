package com.cufiles.ui.browser

import com.cufiles.core.ArchivePaths
import com.cufiles.core.Capability
import com.cufiles.core.DualPaneNavigator
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.ArchiveAwareFileRepository
import com.cufiles.data.FileEntry
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.PaneSideRef
import com.cufiles.data.SortOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 0.1.81：压缩包浏览导航、面包屑、只读菜单与拖放直复制的行为/接线守门。 */
class ArchiveBrowseTest {

    private lateinit var dir: File
    private lateinit var zip: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("cufiles-archive-ui").toFile()
        zip = File(dir, "books.zip")
        ZipOutputStream(FileOutputStream(zip)).use { z ->
            fun put(name: String, text: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
            put("folder/a.txt", "alpha")
            put("folder/sub/b.txt", "bravo")
            put("top.txt", "top")
        }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private class FakeLocalRepo : FileRepository {
        override suspend fun list(location: FileLocation, sort: SortOrder, filter: ListFilter): FileResult<List<FileEntry>> =
            FileResult.ok(emptyList())

        override suspend fun existsAsDirectory(location: FileLocation): Boolean = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(parent: FileLocation, name: String, directory: Boolean) =
            FileResult.fail(com.cufiles.data.FileOperationError.Unsupported)

        override fun localPathOf(location: FileLocation): String? =
            (location as? FileLocation.LocalPath)?.path

        override suspend fun capabilityOf(location: FileLocation, action: com.cufiles.core.FileAction, entry: FileEntry?) =
            Capability.allow()
    }

    private fun state(messages: MutableList<String>): BrowserState = BrowserState(
        navigator = DualPaneNavigator(
            leftInitial = FileLocation.LocalPath.of(dir.absolutePath),
            rightInitial = FileLocation.LocalPath.of(dir.absolutePath),
            activePane = Slot.LEFT,
        ),
        repository = ArchiveAwareFileRepository(FakeLocalRepo()),
        scope = CoroutineScope(Dispatchers.Unconfined),
        onMessage = { messages += it },
        onOpenExternal = { messages += "external:${it.name}" },
        onOpenUnknown = { messages += "choose:${it.name}" },
    )

    /** `ArchiveAwareFileRepository` 在 Dispatchers.IO 读取：测试里等该栏 loading 收敛再断言。 */
    private fun loadAndWait(state: BrowserState, slot: Slot = Slot.LEFT) {
        state.load(slot)
        runBlocking {
            withTimeout(5_000) {
                while (state.pane(slot).loading) delay(5)
            }
        }
    }

    private fun archiveFileEntry(): FileEntry = FileEntry(
        id = zip.absolutePath,
        name = zip.name,
        path = zip.absolutePath,
        isDirectory = false,
        size = zip.length(),
        lastModified = zip.lastModified(),
        hidden = false,
    )

    @Test
    fun `clicking archive enters it and breadcrumbs show archive name plus inner folders`() {
        val messages = mutableListOf<String>()
        val state = state(messages)
        loadAndWait(state)

        state.openEntry(Slot.LEFT, archiveFileEntry())
        assertEquals(ArchivePaths.rootLocation(zip.absolutePath), state.current(Slot.LEFT))
        loadAndWait(state)
        assertEquals(listOf("folder", "top.txt"), state.pane(Slot.LEFT).entries.map { it.name })

        val viewRoot = state.breadcrumb(Slot.LEFT)
        assertEquals(listOf("books.zip"), viewRoot.segments.map { it.name })
        assertEquals(0, viewRoot.highlightIndex)

        state.openEntry(Slot.LEFT, state.pane(Slot.LEFT).entries.first { it.isDirectory })
        assertEquals(ArchivePaths.location(zip.absolutePath, "folder"), state.current(Slot.LEFT))
        loadAndWait(state)
        assertEquals(listOf("sub", "a.txt"), state.pane(Slot.LEFT).entries.map { it.name })

        val viewFolder = state.breadcrumb(Slot.LEFT)
        assertEquals(listOf("books.zip", "folder"), viewFolder.segments.map { it.name })
        assertEquals(1, viewFolder.highlightIndex)

        // 包内文件：目前只读浏览，不假装打开（提示可长按复制）。
        state.openEntry(Slot.LEFT, state.pane(Slot.LEFT).entries.first { !it.isDirectory })
        assertEquals("choose:a.txt", messages.last())
        assertEquals(ArchivePaths.location(zip.absolutePath, "folder"), state.current(Slot.LEFT))
    }

    @Test
    fun `go up closes archive at root back to containing directory`() {
        val messages = mutableListOf<String>()
        val state = state(messages)
        loadAndWait(state)
        state.openEntry(Slot.LEFT, archiveFileEntry())
        loadAndWait(state)
        state.openEntry(Slot.LEFT, state.pane(Slot.LEFT).entries.first { it.isDirectory })
        loadAndWait(state)
        assertEquals(ArchivePaths.location(zip.absolutePath, "folder"), state.current(Slot.LEFT))

        state.goUp()
        loadAndWait(state)
        assertEquals("包内先退到包内根", ArchivePaths.rootLocation(zip.absolutePath), state.current(Slot.LEFT))
        assertEquals(listOf("books.zip"), state.breadcrumb(Slot.LEFT).segments.map { it.name })

        state.goUp()
        loadAndWait(state)
        assertEquals(
            "压缩包根再上一级关闭压缩包，回到压缩包所在目录",
            FileLocation.LocalPath.of(dir.absolutePath),
            state.current(Slot.LEFT),
        )
        assertEquals("回到目录后面包屑恢复真实路径", false, ArchivePaths.isArchiveLocation(state.current(Slot.LEFT)))
    }

    @Test
    fun `clicking unsupported archive requests an app without navigating`() {
        val messages = mutableListOf<String>()
        val state = state(messages)
        loadAndWait(state)
        val iso = File(dir, "disk.img").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val entry = FileEntry(
            id = iso.absolutePath,
            name = iso.name,
            path = iso.absolutePath,
            isDirectory = false,
            size = iso.length(),
            lastModified = iso.lastModified(),
            hidden = false,
        )
        state.openEntry(Slot.LEFT, entry)
        assertEquals("external:disk.img", messages.last())
        assertEquals(FileLocation.LocalPath.of(dir.absolutePath), state.current(Slot.LEFT))
    }

    @Test
    fun `archive entry menu supports copy and read only properties`() {
        val folder = FileEntry(
            id = "folder",
            name = "folder",
            path = ArchivePaths.location(zip.absolutePath, "folder").path,
            isDirectory = true,
            size = -1,
            lastModified = 0,
            hidden = false,
        )
        val allow = Capability.allow()
        val items = FileContextMenu.forEntry(
            entry = folder,
            targetPane = PaneSideRef.RIGHT,
            caps = mapOf(
                com.cufiles.core.FileAction.COPY to allow,
                com.cufiles.core.FileAction.MOVE to allow,
                com.cufiles.core.FileAction.RENAME to allow,
                com.cufiles.core.FileAction.DELETE to allow,
            ),
            targetCaps = allow,
            archiveEntryOnly = true,
        )
        assertEquals(listOf(FileContextMenu.Action.COPY_TO_OTHER_PANE, FileContextMenu.Action.PROPERTIES,
            FileContextMenu.Action.SHARE, FileContextMenu.Action.OPEN_WITH), items.map { it.action })
        assertEquals("复制到右栏", items.first().title)
        assertTrue(items.all { it.enabled })
        assertFalse(items.any { it.action == FileContextMenu.Action.MOVE_TO_OTHER_PANE })
        assertFalse(items.any { it.action == FileContextMenu.Action.DELETE })

        // 普通目录仍保留完整菜单（不能把只读过滤误伤到压缩包外的条目）。
        val normal = FileContextMenu.forEntry(
            entry = folder.copy(path = "${dir.absolutePath}/folder", id = "${dir.absolutePath}/folder"),
            targetPane = PaneSideRef.RIGHT,
            caps = mapOf(
                com.cufiles.core.FileAction.COPY to allow,
                com.cufiles.core.FileAction.MOVE to allow,
                com.cufiles.core.FileAction.RENAME to allow,
                com.cufiles.core.FileAction.DELETE to allow,
            ),
            targetCaps = allow,
        )
        assertTrue(normal.size > 1)
        assertTrue(normal.any { it.action == FileContextMenu.Action.RENAME })
        assertTrue(normal.any { it.action == FileContextMenu.Action.PROPERTIES })
    }

    @Test
    fun `wiring guards for archive menu drag copy folder popup and read-only new button`() {
        val host = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        assertTrue("压缩包条目菜单需传 archiveEntryOnly", host.contains("archiveEntryOnly = archiveEntryMenu"))
        assertTrue("危险分组在压缩包菜单里为空", Regex("""if \(archiveEntryMenu\)\s*\{\s*emptyList\(\)""").containsMatchIn(host))

        val screen = stripComments(readSource("ui/browser/BrowserScreen.kt"))
        assertTrue(
            "压缩包内拖动到另一栏空白区/文件行仍直接调用 startDropTransfer 且 move=false",
            screen.contains("ArchivePaths.isVirtualPath(result.source.entry.path)") &&
                Regex("""fileMenu\.startDropTransfer\([\s\S]*?move = false""").containsMatchIn(screen),
        )
        assertTrue(
            "0.1.82：压缩包内条目拖到文件夹上要弹两级复制面板（folderUnderFinger != null ⇒ openDropChoice copyOnly = true）",
            Regex(
                """if \(archiveEntry\)[\s\S]*?if \(result\.folderUnderFinger != null\)[\s\S]*?""" +
                    """dragOverlay\.openDropChoice\([\s\S]*?folderUnderFinger = result\.folderUnderFinger,[\s\S]*?copyOnly = true,""",
            ).containsMatchIn(screen),
        )
        assertTrue(
            "渲染层必须把 Overlay.DropChoice.copyOnly 传给 CuDropActionMenu",
            Regex("""copyOnly = shown\.copyOnly""").containsMatchIn(screen),
        )

        val bottom = stripComments(readSource("ui/browser/BrowserBottomBar.kt"))
        assertTrue("压缩包内只读，底栏新建按钮应禁用", bottom.contains("!state.isInsideArchive(active)"))
    }

    @Test
    fun `copy only drop menu offers copy into folder or copy to target pane directory`() {
        var copy = 0
        var move = 0
        var copyIn = 0
        var moveIn = 0
        val groups = com.cufiles.ui.components.buildDropActionGroups(
            targetLabel = "「右栏」当前目录",
            folderLabel = "folder1",
            copyOnly = true,
            onCopy = { copy++ },
            onMove = { move++ },
            onCopyIntoFolder = { copyIn++ },
            onMoveIntoFolder = { moveIn++ },
        )
        assertEquals("压缩包内拖动到文件夹上：文件夹组 + 当前目录组", 2, groups.size)
        assertEquals(listOf("复制到「folder1」"), groups[0].items.map { it.title })
        assertEquals(listOf("复制到「右栏」当前目录"), groups[1].items.map { it.title })
        assertFalse("只读压缩包不能出现任何移动项", groups.any { g -> g.items.any { it.title.contains("移动") } })
        groups[0].items.single().onClick()
        groups[1].items.single().onClick()
        assertEquals(1, copyIn)
        assertEquals(1, copy)
        assertEquals(0, move)
        assertEquals(0, moveIn)

        // 普通条目仍保留完整四项（文件夹组在前、当前目录组在后）。
        val normal = com.cufiles.ui.components.buildDropActionGroups(
            targetLabel = "「右栏」当前目录",
            folderLabel = "folder1",
            copyOnly = false,
            onCopy = {},
            onMove = {},
            onCopyIntoFolder = {},
            onMoveIntoFolder = {},
        )
        assertEquals(
            listOf("复制到「folder1」", "移动到「folder1」", "复制到「右栏」当前目录", "移动到「右栏」当前目录"),
            normal.flatMap { g -> g.items.map { it.title } },
        )
    }

    @Test
    fun `drag overlay keeps copyOnly flag on drop choice`() {
        val entry = FileEntry(
            id = "folder",
            name = "folder",
            path = ArchivePaths.location(zip.absolutePath, "folder").path,
            isDirectory = true,
            size = -1,
            lastModified = 0,
            hidden = false,
        )
        val row = CrossPaneDragHost.RowRegistration(
            paneId = Slot.LEFT,
            entryId = entry.id,
            entry = entry,
            boundsInHost = androidx.compose.ui.geometry.Rect(0f, 100f, 500f, 200f),
        )
        val target = CrossPaneDragHost.DropTarget(
            paneId = Slot.RIGHT,
            directory = FileLocation.LocalPath.of(dir.absolutePath),
            directoryLabel = "右栏",
            fileAreaInHost = androidx.compose.ui.geometry.Rect(540f, 100f, 1080f, 1900f),
        )
        val folder = FileEntry(
            id = "dest",
            name = "dest",
            path = "${dir.absolutePath}/dest",
            isDirectory = true,
            size = -1,
            lastModified = 0,
            hidden = false,
        )
        val hit = CrossPaneDragHost.FolderHit(
            entry = folder,
            targetLocation = FileLocation.LocalPath.of(folder.path),
            label = folder.name,
        )
        val state = DragOverlayState()
        state.openDropChoice(
            source = row,
            target = target,
            releasePx = androidx.compose.ui.geometry.Offset(600f, 300f),
            folderUnderFinger = hit,
            copyOnly = true,
        )
        val choice = state.overlay as Overlay.DropChoice
        assertTrue("压缩包条目拖到文件夹上的面板必须标记 copyOnly", choice.copyOnly)
        assertEquals("dest", choice.folderUnderFinger?.label)

        state.openDropChoice(row, target, androidx.compose.ui.geometry.Offset(600f, 320f))
        val normal = state.overlay as Overlay.DropChoice
        assertFalse("普通条目默认仍显示复制/移动四项", normal.copyOnly)
    }

    private fun readSource(relative: String): String {
        val cwd = File(System.getProperty("user.dir"))
        val root = listOf(cwd, File(cwd, ".."), File(cwd, "../.."))
            .firstOrNull { File(it, "app/src/main/kotlin").isDirectory }
            ?: error("找不到仓库根目录：$cwd")
        return File(root, "app/src/main/kotlin/com/cufiles/$relative").readText()
    }

    private fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var inBlock = false
        while (i < source.length) {
            if (inBlock) {
                if (source.startsWith("*/", i)) {
                    inBlock = false
                    i += 2
                } else i++
            } else if (source.startsWith("/*", i)) {
                inBlock = true
                i += 2
            } else if (source.startsWith("//", i)) {
                val nl = source.indexOf('\n', i)
                if (nl < 0) break
                out.append('\n')
                i = nl + 1
            } else {
                out.append(source[i])
                i++
            }
        }
        return out.toString()
    }
}
