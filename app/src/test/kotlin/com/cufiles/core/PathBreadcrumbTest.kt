package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 路径工具 + 面包屑解析 + 路径栏状态机测试。
 */
class PathBreadcrumbTest {

    private val primary = FileLocation.LocalPath.of(Paths.PRIMARY_STORAGE)

    @Test
    fun `paths normalize collapses separators and dot segments`() {
        assertEquals("/storage/emulated/0/DCIM", Paths.normalize("/storage/emulated/0//Download/../DCIM/"))
        assertEquals("/", Paths.normalize("/"))
        assertEquals("/", Paths.normalize(""))
        assertEquals("/storage/emulated/0/Download", Paths.normalize("/sdcard/Download"))
        assertEquals("/storage/emulated/0", Paths.normalize("/storage/self/primary"))
        assertEquals("a/b", Paths.normalize("a//b/"))
    }

    @Test
    fun `lexical parent walks past the storage volume root`() {
        // 1.4.0：界面导航用 parentOrNull（上界是 `/`），volumeParentOrNull 保留旧口径
        // 供仓库层使用。别名先规范化再算父目录。
        assertEquals("/storage/emulated", Paths.parentOrNull("/storage/emulated/0"))
        assertEquals("/storage", Paths.parentOrNull("/storage/emulated"))
        assertEquals("/", Paths.parentOrNull("/storage"))
        assertNull(Paths.parentOrNull("/"))
        assertEquals("/storage/emulated", Paths.parentOrNull("/sdcard"))
    }

    @Test
    fun `paths parent and volume parent stop at the storage root`() {
        assertEquals("/storage/emulated/0", Paths.parentOrNull("/storage/emulated/0/DCIM"))
        assertNull(Paths.parentOrNull("/"))
        assertEquals("/", Paths.parentOrNull("/data"))
        assertEquals("/storage/emulated/0", Paths.volumeParentOrNull("/storage/emulated/0/DCIM"))
        assertNull("共享存储卷根视为最顶层", Paths.volumeParentOrNull("/sdcard"))
        assertNull(Paths.volumeParentOrNull("/storage/emulated/0"))
    }

    @Test
    fun `paths name segments extension and hidden flag`() {
        assertEquals("Camera", Paths.name("/storage/emulated/0/DCIM/Camera"))
        assertEquals("/", Paths.name("/"))
        assertEquals(listOf("storage", "emulated", "0"), Paths.segments("/storage/emulated/0"))
        assertTrue(Paths.segments("/").isEmpty())
        assertEquals("png", Paths.extension("photo.PNG"))
        assertEquals("", Paths.extension(".nomedia"))
        assertEquals("", Paths.extension("README"))
        assertTrue(Paths.isHidden(".nomedia"))
        assertFalse(Paths.isHidden("nomedia"))
        assertFalse(Paths.isHidden("."))
    }

    @Test
    fun `breadcrumb splits primary storage paths with a friendly root`() {
        val segments = PathBreadcrumb.split("/storage/emulated/0/DCIM/Camera")
        assertEquals(3, segments.size)
        assertEquals(PathBreadcrumb.ROOT_NAME, segments[0].name)
        assertEquals(FileLocation.LocalPath("/storage/emulated/0"), segments[0].location)
        assertEquals("DCIM", segments[1].name)
        assertEquals(FileLocation.LocalPath("/storage/emulated/0/DCIM"), segments[1].location)
        assertEquals("Camera", segments[2].name)
        assertEquals(FileLocation.LocalPath("/storage/emulated/0/DCIM/Camera"), segments[2].location)
    }

    @Test
    fun `breadcrumb of the volume root is a single friendly segment`() {
        val segments = PathBreadcrumb.split("/sdcard")
        assertEquals(1, segments.size)
        assertEquals(PathBreadcrumb.ROOT_NAME, segments[0].name)
        assertEquals(primary, segments[0].location)
    }

    @Test
    fun `breadcrumb of the filesystem root is still non-empty`() {
        val segments = PathBreadcrumb.split("/")
        assertEquals(1, segments.size)
        assertEquals(PathBreadcrumb.FILESYSTEM_ROOT_NAME, segments[0].name)
        assertEquals(FileLocation.LocalPath("/"), segments[0].location)
    }

    @Test
    fun `breadcrumb of an out-of-volume path starts at the absolute root segment`() {
        val segments = PathBreadcrumb.split("/data/local/tmp")
        assertEquals(3, segments.size)
        // 1.4.0：卷外路径的首段带前导斜杠 —— 让读者一眼看出"这是系统根下的真实路径"，
        // 而不是内部存储里的一个叫 data 的文件夹（段名会重名）。
        assertEquals("/data", segments[0].name)
        assertEquals(FileLocation.LocalPath("/data"), segments[0].location)
        assertEquals(FileLocation.LocalPath("/data/local/tmp"), segments[2].location)
    }

    // ── 1.4.0 用户第 ④ 条 d)：友好名的**边界**（四路径实测口径）──────────────

    /**
     * 「内部存储」这个友好名**只锚定** `/storage/emulated/0` 这一个规范路径。
     *
     * 用户原话：「位于内部存储时仍可返回上一级…此时返回上一级后面包屑显示完整路径
     * 而不是「内部存储」，如果又回到 /storage/emulated/0 目录则面包屑又显示
     * 「内部存储」（不包含 /sdcard 等别名）」。
     */
    @Test
    fun `volume root shows the friendly name only at the canonical primary path`() {
        // ① /storage/emulated/0（规范路径）→ 友好名
        val root = PathBreadcrumb.split("/storage/emulated/0")
        assertEquals(1, root.size)
        assertEquals(PathBreadcrumb.ROOT_NAME, root[0].name)

        // ② /sdcard（别名）→ 先规范化，**也**是友好名，绝不出现 "/sdcard"
        val viaAlias = PathBreadcrumb.split("/sdcard")
        assertEquals(1, viaAlias.size)
        assertEquals(PathBreadcrumb.ROOT_NAME, viaAlias[0].name)
        assertEquals(FileLocation.LocalPath("/storage/emulated/0"), viaAlias[0].location)

        // ③ /storage/self/primary（另一个别名）→ 同上
        assertEquals(
            PathBreadcrumb.ROOT_NAME,
            PathBreadcrumb.split("/storage/self/primary")[0].name,
        )

        // ④ 别名带子目录：仍是「内部存储」+ 真实子段，**没有** sdcard 段
        val aliasSub = PathBreadcrumb.split("/sdcard/Download")
        assertEquals(listOf(PathBreadcrumb.ROOT_NAME, "Download"), aliasSub.map { it.name })
        assertEquals(FileLocation.LocalPath("/storage/emulated/0/Download"), aliasSub[1].location)
    }

    @Test
    fun `going above the volume root shows the real path segments`() {
        // /storage/emulated —— 真实路径，**不能**显示「内部存储」
        val emulated = PathBreadcrumb.split("/storage/emulated")
        assertEquals(listOf("/storage", "emulated"), emulated.map { it.name })
        assertEquals(FileLocation.LocalPath("/storage"), emulated[0].location)
        assertEquals(FileLocation.LocalPath("/storage/emulated"), emulated[1].location)

        // /storage —— 真实路径
        val storage = PathBreadcrumb.split("/storage")
        assertEquals(listOf("/storage"), storage.map { it.name })
        assertEquals(FileLocation.LocalPath("/storage"), storage[0].location)

        // / —— 设备根目录（既有口径不变）
        assertEquals(listOf(PathBreadcrumb.FILESYSTEM_ROOT_NAME), PathBreadcrumb.split("/").map { it.name })
    }

    @Test
    fun `round trip root to above and back keeps the friendly name stable`() {
        // 用户描述的那条轨迹：内部存储 → 上一级 → 再回到内部存储。
        val path = "/storage/emulated/0"
        val up = Paths.parentOrNull(path)!!
        assertEquals("/storage/emulated", up)
        assertEquals(listOf("/storage", "emulated"), PathBreadcrumb.split(up).map { it.name })

        val back = Paths.join(up, "0")
        assertEquals(path, back)
        assertEquals(
            "回到 /storage/emulated/0 后必须重新显示「内部存储」",
            listOf(PathBreadcrumb.ROOT_NAME),
            PathBreadcrumb.split(back).map { it.name },
        )
    }

    @Test
    fun `volume inside paths keep the friendly root prefix`() {
        val segments = PathBreadcrumb.split("/storage/emulated/0/DCIM")
        assertEquals(listOf(PathBreadcrumb.ROOT_NAME, "DCIM"), segments.map { it.name })
    }

    @Test
    fun `breadcrumb segment click resolves to an existing prefix`() {
        val segments = PathBreadcrumb.split("/storage/emulated/0/Download/sub")
        val target = segments[1].location
        assertEquals(FileLocation.LocalPath("/storage/emulated/0/Download"), target)
    }

    @Test
    fun `breadcrumb of a remote location keeps the channel`() {
        val remote = FileLocation.RemotePath(GrantMethod.SHIZUKU, "/data/local/tmp")
        val segments = PathBreadcrumb.split(remote)
        assertEquals(3, segments.size)
        assertEquals(
            FileLocation.RemotePath(GrantMethod.SHIZUKU, "/data/local/tmp"),
            segments.last().location,
        )
    }

    @Test
    fun `editable text is the full path`() {
        assertEquals("/storage/emulated/0/DCIM", PathBreadcrumb.editableText(FileLocation.LocalPath("/sdcard/DCIM")))
        assertEquals(
            "/data/local/tmp",
            PathBreadcrumb.editableText(FileLocation.RemotePath(GrantMethod.ROOT, "/data/local/tmp")),
        )
    }

    @Test
    fun `resolve input normalizes absolute paths and expands aliases`() {
        assertEquals(
            FileLocation.LocalPath("/storage/emulated/0/Download"),
            PathBreadcrumb.resolveInput("  /sdcard/Download  ", primary),
        )
        assertEquals(
            FileLocation.LocalPath("/storage/emulated/0"),
            PathBreadcrumb.resolveInput("~", primary),
        )
        assertEquals(
            FileLocation.LocalPath("/storage/emulated/0/DCIM/Camera"),
            PathBreadcrumb.resolveInput("~/DCIM/Camera", primary),
        )
    }

    @Test
    fun `resolve input treats relative input as a child of the current directory`() {
        val current = FileLocation.LocalPath("/storage/emulated/0/DCIM")
        assertEquals(
            FileLocation.LocalPath("/storage/emulated/0/DCIM/Camera"),
            PathBreadcrumb.resolveInput("Camera", current),
        )
        assertEquals(
            FileLocation.LocalPath("/storage/emulated/0/Download"),
            PathBreadcrumb.resolveInput("../Download", current),
        )
    }

    @Test
    fun `resolve input rejects blank input`() {
        assertNull(PathBreadcrumb.resolveInput("", primary))
        assertNull(PathBreadcrumb.resolveInput("   ", primary))
        assertNull(PathBreadcrumb.absoluteText(" ", primary))
    }

    @Test
    fun `resolve input keeps the remote channel`() {
        val remote = FileLocation.RemotePath(GrantMethod.DHIZUKU, "/data/local/tmp")
        assertEquals(
            FileLocation.RemotePath(GrantMethod.DHIZUKU, "/data/local/tmp/sub"),
            PathBreadcrumb.resolveInput("sub", remote),
        )
    }

    @Test
    fun `isSameLocation compares the resolved path`() {
        assertTrue(PathBreadcrumb.isSameLocation("/sdcard/DCIM/", FileLocation.LocalPath("/storage/emulated/0/DCIM")))
        assertFalse(PathBreadcrumb.isSameLocation("/sdcard/Download", primary))
        assertFalse(PathBreadcrumb.isSameLocation("", primary))
    }

    @Test
    fun `path bar state machine toggles between breadcrumb and editing`() {
        val machine = PathBarStateMachine()
        assertEquals(PathBarMode.BREADCRUMB, machine.mode)
        assertFalse(machine.isEditing)

        val prefill = machine.beginEditing(FileLocation.LocalPath("/sdcard/DCIM"))
        assertTrue(machine.isEditing)
        assertEquals("/storage/emulated/0/DCIM", prefill)

        machine.cancelEditing()
        assertFalse(machine.isEditing)
        assertNull(machine.lastError)
    }

    @Test
    fun `path bar submit navigates on valid input and reports errors on blank input`() {
        val machine = PathBarStateMachine()
        machine.beginEditing(primary)

        val ok = machine.submit("/sdcard/Download", primary)
        assertNotNull(ok)
        assertEquals(FileLocation.LocalPath("/storage/emulated/0/Download"), ok)
        assertFalse(machine.isEditing)
        assertNull(machine.lastError)

        machine.beginEditing(primary)
        val failed = machine.submit("  ", primary)
        assertNull(failed)
        assertTrue("非法输入必须保持编辑模式", machine.isEditing)
        assertNotNull(machine.lastError)
    }

    @Test
    fun `path bar toggle returns the prefill text only when entering edit mode`() {
        val machine = PathBarStateMachine()
        assertEquals("/storage/emulated/0", machine.toggle(primary))
        assertNull(machine.toggle(primary))
        assertFalse(machine.isEditing)
    }
}
