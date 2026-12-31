package com.cufiles.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * `st_mode` 位运算、「受限 Android 路径」判定与错误映射的测试。
 *
 * 这些是 t1 性能优化的**正确性地基**：一旦 `ModeBits` 把目录/权限算错，
 * 列表里所有图标和权限标记都会跟着错，而这种错在真机上很难一眼看出来。
 *
 * 注意 Kotlin **没有八进制字面量**，所以 mode 一律写成十进制并注明原始八进制值。
 * 文中的数值都是 `stat` 的实机输出（API 36 / emulator-5554）：
 * - 共享存储目录：`0o42771`（`drwxrws--x`）→ 17913
 * - 普通文件：`0o100644`（`-rw-r--r--`）→ 33188
 * - 符号链接：`0o120777` → 41471
 */
class ModeBitsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // ---------------------------------------------------------------- 类型位

    @Test
    fun `directory type bit is recognised`() {
        assertTrue("0o42771 drwxrws--x", ModeBits.isDirectory(0x45F9)) // 0o42771 = 0x45F9
        assertTrue("0o40000 纯目录位", ModeBits.isDirectory(0x4000))
        assertTrue("0o40777 目录 + 全权限", ModeBits.isDirectory(0x41FF))
    }

    @Test
    fun `regular file and other types are not directories`() {
        assertFalse("0o100644", ModeBits.isDirectory(0x81A4))
        assertFalse("0o100666", ModeBits.isDirectory(0x81B6))
        assertFalse("0o120777 符号链接", ModeBits.isDirectory(0xA1FF))
        assertFalse("全零", ModeBits.isDirectory(0))
    }

    @Test
    fun `type mask ignores permission bits`() {
        // 同一份权限位配上不同类型位，只应改变 isDirectory 的结论。
        val perms = 0b111_111_111
        assertTrue(ModeBits.isDirectory(ModeBits.TYPE_DIR or perms))
        assertFalse(ModeBits.isDirectory(ModeBits.TYPE_REGULAR or perms))
    }

    @Test
    fun `mode constants match the platform values`() {
        // 与 android.system.OsConstants 的实机取值逐一核对（单测里不能直接读，只能钉住）。
        assertEquals(0xF000, ModeBits.TYPE_MASK)
        assertEquals(0x4000, ModeBits.TYPE_DIR)
        assertEquals(0x8000, ModeBits.TYPE_REGULAR)
        assertEquals(0b100_100_100, ModeBits.READ_BITS)
        assertEquals(0b010_010_010, ModeBits.WRITE_BITS)
        assertEquals(0b001_001_001, ModeBits.EXEC_BITS)
    }

    // ---------------------------------------------------------------- 权限位

    @Test
    fun `permissions mirror ls mode bits`() {
        // 0o755 = 493: rwxr-xr-x
        assertEquals(
            EntryPermissions(readable = true, writable = true, executable = true),
            ModeBits.permissions(493),
        )
        // 0o644 = 420: rw-r--r--
        assertEquals(
            EntryPermissions(readable = true, writable = true, executable = false),
            ModeBits.permissions(420),
        )
        // 0o111 = 73: --x--x--x
        assertEquals(
            EntryPermissions(readable = false, writable = false, executable = true),
            ModeBits.permissions(73),
        )
        // 0o000
        assertEquals(EntryPermissions.NONE, ModeBits.permissions(0))
    }

    @Test
    fun `permission bits match the shell channel convention`() {
        // 关键不变量：两条通道对同一个文件必须给出同样的权限结论，
        // 否则同一个目录在「原生」与「Shizuku」下会显示不同的权限图标。
        // 0o755/0o644/0o600/0o2775/0o111/0o444/0o000/0o777 的十进制
        for (mode in listOf(493, 420, 384, 1533, 73, 292, 0, 511)) {
            assertEquals(
                "mode=0${Integer.toOctalString(mode)}",
                ShellListingParser.modeToPermissions(mode),
                ModeBits.permissions(mode),
            )
        }
    }

    @Test
    fun `setgid and sticky bits do not affect permissions`() {
        // 0o42771 = 目录 + setgid + 0o771 → 三类权限全为 true
        assertEquals(
            EntryPermissions(readable = true, writable = true, executable = true),
            ModeBits.permissions(0x45F9),
        )
    }

    // ---------------------------------------------------------------- 组装

    @Test
    fun `entry stat keeps regular file size and mtime`() {
        val stat = ModeBits.toEntryStat(mode = 0x81A4, size = 2048L, mtimeMillis = 1_796_000_000_000L)
        assertFalse(stat.isDirectory)
        assertEquals(2048L, stat.size)
        assertEquals(1_796_000_000_000L, stat.lastModified)
    }

    @Test
    fun `entry stat forces directory size to minus one`() {
        // 目录的 size 在 stat 里是文件系统相关的（ext4 常给 4096），FileEntry 的约定是 -1。
        val stat = ModeBits.toEntryStat(mode = 0x45F9, size = 4096L, mtimeMillis = 0L)
        assertTrue(stat.isDirectory)
        assertEquals(-1L, stat.size)
    }

    // ---------------------------------------------------------------- 受限路径

    @Test
    fun `android data and obb children are restricted`() {
        assertTrue(StoragePaths.isRestrictedAndroidPath("/storage/emulated/0/Android/data/com.android.chrome"))
        assertTrue(StoragePaths.isRestrictedAndroidPath("/storage/emulated/0/Android/data/com.cufiles/files"))
        assertTrue(StoragePaths.isRestrictedAndroidPath("/storage/emulated/0/Android/obb/com.example"))
        // `/sdcard` 别名同样要认出来
        assertTrue(StoragePaths.isRestrictedAndroidPath("/sdcard/Android/data/com.android.chrome"))
    }

    @Test
    fun `android data and obb roots are restricted too`() {
        // 实测：这两个目录**本身**就 opendir 失败（access(R_OK) → EACCES，
        // File.listFiles() → null），所以它们自己也算受限，不能只看子路径。
        assertTrue(StoragePaths.isRestrictedAndroidPath("/storage/emulated/0/Android/data"))
        assertTrue(StoragePaths.isRestrictedAndroidPath("/storage/emulated/0/Android/obb"))
        assertTrue(StoragePaths.isRestrictedAndroidPath("/sdcard/Android/data"))

        // Android/media 自 Android 11 起对第三方应用可读，不在受限集合里。
        assertFalse(StoragePaths.isRestrictedAndroidPath("/storage/emulated/0/Android"))
        assertFalse(StoragePaths.isRestrictedAndroidPath("/storage/emulated/0/Android/media"))
        // 前缀必须按路径段匹配，不能把 datax 这类同前缀目录误判进来。
        assertFalse(StoragePaths.isRestrictedAndroidPath("/storage/emulated/0/Android/datax"))
        assertFalse(StoragePaths.isRestrictedAndroidPath("/storage/emulated/0/Download/Android/data"))
    }

    @Test
    fun `restricted subtree maps to system restriction with a distinct message`() {
        // 这条判据决定 UI 给不给「去授权」按钮：给了就是骗用户点一个没用的开关。
        assertEquals(
            FileOperationError.SystemRestricted,
            FileOperationError.forUnreadableListing("/storage/emulated/0/Android/data/com.android.chrome"),
        )
        assertEquals(
            FileOperationError.SystemRestricted,
            FileOperationError.forUnreadableListing("/storage/emulated/0/Android/obb/com.example"),
        )
        // 普通路径仍是「权限不足」，有解、要引导用户去授权。
        assertEquals(
            FileOperationError.PermissionDenied,
            FileOperationError.forUnreadableListing("/storage/emulated/0/DCIM"),
        )
        assertEquals(
            FileOperationError.PermissionDenied,
            FileOperationError.forUnreadableListing("/data/local/tmp"),
        )
        // 两个受限目录本身也读不出来 —— 实测 opendir 直接 EACCES，所以同样报系统限制。
        assertEquals(
            FileOperationError.SystemRestricted,
            FileOperationError.forUnreadableListing("/storage/emulated/0/Android/data"),
        )
        // Android/media 可读，出问题就是普通权限问题。
        assertEquals(
            FileOperationError.PermissionDenied,
            FileOperationError.forUnreadableListing("/storage/emulated/0/Android/media"),
        )
    }

    @Test
    fun `system restriction message explains it is not fixable by granting`() {
        val message = FileOperationError.SystemRestricted.userMessage()
        assertTrue("文案必须点明是系统限制：$message", message.contains("系统限制"))
        assertTrue("文案必须点明其他应用的数据目录：$message", message.contains("其他应用"))
        // 不能复用「没有访问该目录的权限」——那句话会引导用户去授权。
        assertFalse(message.contains("没有访问该目录的权限"))
    }

    @Test
    fun `restricted subtree is only a system restriction on the native channel`() {
        // 0.6.0 的关键更正：FUSE 挡的是**普通应用 uid**，不是所有访问方式。
        // Shizuku / Root 以 shell(2000) / root(0) 身份 readdir，实测能列出 Android/data。
        // 因此特权通道下列不出来时，必须报「有解的」PermissionDenied，
        // 让用户去查通道状态，而不是断言「系统限制、无解」。
        listOf(
            "/storage/emulated/0/Android/data/com.android.chrome",
            "/storage/emulated/0/Android/obb/com.example",
            "/storage/emulated/0/Android/data",
        ).forEach { path ->
            assertEquals(
                "原生通道下 $path 应为系统限制",
                FileOperationError.SystemRestricted,
                FileOperationError.forUnreadableListing(path),
            )
            assertEquals(
                "特权通道下 $path 必须是有解的权限问题",
                FileOperationError.PermissionDenied,
                FileOperationError.forUnreadableListing(path, viaShell = true),
            )
        }
        // 普通路径在两条通道上都是 PermissionDenied，viaShell 不改变它的语义。
        assertEquals(
            FileOperationError.PermissionDenied,
            FileOperationError.forUnreadableListing("/storage/emulated/0/DCIM", viaShell = true),
        )
    }

    @Test
    fun `system restriction message points at the working alternative`() {
        // 文案不能再说「无解」：那会让用户放弃 Shizuku 这条真的可行的路。
        val message = FileOperationError.SystemRestricted.userMessage()
        assertTrue("必须点明是系统限制：$message", message.contains("系统限制"))
        assertTrue("必须点明是原生通道的限制：$message", message.contains("原生"))
        assertTrue("必须点明受限对象是其他应用的数据目录：$message", message.contains("其他应用"))
        assertFalse("不能断言给权限也没用：$message", message.contains("无法访问其他应用"))
    }

    @Test
    fun `fast restricted check agrees with the normalising one`() {
        // 性能关键路径用的是纯前缀版（isRestrictedRaw），正确性判据用的是规整版。
        // 两者结论必须一致，否则"列表里 data 显示可读、点进去又报受限"。
        val samples = listOf(
            "/storage/emulated/0/Android",
            "/storage/emulated/0/Android/data",
            "/storage/emulated/0/Android/obb",
            "/storage/emulated/0/Android/media",
            "/storage/emulated/0/Android/data/com.cufiles",
            "/storage/emulated/0/Android/obb/com.example",
            "/storage/emulated/0/Android/datax",
            "/storage/emulated/0/DCIM",
            "/storage/emulated/0",
            "/",
            "/vendor",
            "/data/local/tmp",
            "/storage/emulated/0/Download/Android/data",
        )
        for (path in samples) {
            assertEquals(
                "path=$path",
                StoragePaths.isRestrictedAndroidPath(path),
                EntryStatReader.isRestrictedRaw(path),
            )
        }
    }

    @Test
    fun `only shared storage trusts mode bits`() {
        assertTrue(EntryStatReader.trustsModeBits("/storage/emulated/0"))
        assertTrue(EntryStatReader.trustsModeBits("/storage/emulated/0/DCIM"))
        assertTrue(EntryStatReader.trustsModeBits("/storage/emulated/0/Android/media"))
        assertTrue(EntryStatReader.trustsModeBits("/sdcard/Download"))

        // 受限子树：mode 位会高报（属主是各应用 uid），必须实时 access。
        assertFalse(EntryStatReader.trustsModeBits("/storage/emulated/0/Android/data"))
        assertFalse(EntryStatReader.trustsModeBits("/storage/emulated/0/Android/obb"))
        assertFalse(EntryStatReader.trustsModeBits("/storage/emulated/0/Android/data/com.cufiles"))

        // 共享存储之外：root 拥有的路径 mode 位会明显高报可写（实测 /vendor 12 条全错）。
        assertFalse(EntryStatReader.trustsModeBits("/"))
        assertFalse(EntryStatReader.trustsModeBits("/vendor"))
        assertFalse(EntryStatReader.trustsModeBits("/system"))
        assertFalse(EntryStatReader.trustsModeBits("/data/local/tmp"))
    }

    // ---------------------------------------------------------------- 兜底路径

    @Test
    fun `reader falls back to File calls when stat is unavailable`() {
        // JVM 单测里 android.system.Os 是桩，取不到 struct stat —— 正好当"极端环境"演练。
        // 兜底路径必须给出与 File 完全一致的结果，否则整个仓库在无 stat 环境会崩。
        assertNull("单测环境应当拿不到 stat", EntryStatReader.statOrNull("/tmp"))
        val root = tempFolder.newFolder("fallback")
        val dir = File(root, "sub").apply { mkdirs() }
        val file = File(root, "a.txt").apply { writeText("hello") }

        val dirStat = EntryStatReader.read(dir, root.absolutePath, trustModeBits = true)
        assertTrue(dirStat.isDirectory)
        assertEquals(-1L, dirStat.size)

        val fileStat = EntryStatReader.read(file, root.absolutePath, trustModeBits = true)
        assertFalse(fileStat.isDirectory)
        assertEquals(5L, fileStat.size)
        assertEquals(EntryPermissions(readable = true, writable = true, executable = false), fileStat.permissions)
    }

    @Test
    fun `listing still returns every entry when stat is unavailable`() = runBlocking {
        val root = tempFolder.newFolder("listing")
        File(root, "DCIM").mkdirs()
        File(root, "Download").mkdirs()
        File(root, "notes.txt").writeText("hello")
        File(root, "photo.PNG").writeBytes(ByteArray(2048))
        File(root, ".hidden").writeText("secret")
        val repo = NativeFileRepository(sdkInt = 36, hasManageStorage = true, permissionOverride = { true })

        val entries = repo.list(
            com.cufiles.core.FileLocation.LocalPath(root.absolutePath),
            filter = ListFilter(showHidden = true),
        ).valueOrNull!!

        assertEquals(
            "目录置顶 + 名称升序，隐藏条目随 showHidden 出现",
            listOf("DCIM", "Download", ".hidden", "notes.txt", "photo.PNG"),
            entries.map { it.name },
        )
        val photo = entries.first { it.name == "photo.PNG" }
        assertEquals(2048L, photo.size)
        assertEquals("image/png", photo.mimeType)
        assertEquals("png", photo.extension)
        // id / path 必须是规整后的绝对路径，与 0.4.0 一致。
        assertEquals(StoragePaths.canonical(File(root, "photo.PNG").absolutePath), photo.path)
        assertEquals(photo.path, photo.id)
    }
}
