package com.cufiles.data.mcp

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class McpFilesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `device paths stay protected inside a narrower MCP root across brands`() = runBlocking {
        val volume = temporary.newFolder()
        for (path in listOf("Android/data/com.android.soundrecorder/files", "Android/obb/pkg", "Android/media/test",
            "miui/BACKUP/AllBackup", "MIUI/sound_recorder/call_rec", "Sounds/CallRecord", "opbackup/MobileBackup",
            "Backup/Data", "Music/Recordings/Standard Recordings", "Music/Recorder/Records", "Recordings/Record/Call",
            "Recordings/Voice Recorder", "Huawei/Backup", "DCIM/Camera")) {
            val folder = File(volume, path).apply { mkdirs() }
            val files = McpFiles(folder, volume)
            val file = File(folder, "no-extension").apply { writeText("recording") }
            val plan = files.removal(file, false)
            assertTrue(path, plan.protected)
            assertTrue(McpConfig(consent = Consent.ALLOW).needsConsent("delete", false, plan.protected))
        }
        for (path in listOf("Android2/file", "Documents/MIUI/backup/a", "Backup-copy/a", "Download/file.apk", "Documents/test.pdf")) {
            assertNull(path, McpProtection.protectedPath(path, false))
        }
        assertNotNull(McpProtection.protectedPath("Documents", true))
    }

    @Test fun `depth and count trigger independent of extension including hidden children`() = runBlocking {
        val root = temporary.newFolder()
        val files = McpFiles(root)
        val folder = File(root, "folder").apply { mkdir() }
        val sub = File(folder, ".hidden").apply { mkdir() }
        val file = File(sub, "photo.JpG").apply { writeText("sample") }
        val plan = files.removal(folder, true)
        assertEquals(2, plan.depth)
        assertFalse(plan.protected)
        assertFalse(files.removal(file, false).protected)
        assertTrue(runCatching { files.removal(folder, false) }.isFailure)
        File(sub, "inner").apply { mkdir(); File(this, "data").createNewFile() }
        assertTrue(files.removal(folder, true).protected)
        val flat = File(root, "flat").apply { mkdir() }
        repeat(32) { File(flat, ".$it").createNewFile() }
        assertFalse(files.removal(flat, true).protected)
        File(flat, "one-more").createNewFile()
        assertTrue(files.removal(flat, true).protected)
        assertTrue(file.isFile)
    }

    @Test fun `a new item invalidates the old confirmation and the entire tree survives`() = runBlocking {
        val root = temporary.newFolder()
        val files = McpFiles(root)
        val dir = File(root, "folder").apply { mkdir() }
        val old = File(dir, "before").apply { writeText("before") }
        val plan = files.removal(dir, true)
        val added = File(dir, "new.pdf").apply { writeText("new") }
        assertTrue(runCatching { files.remove(plan) }.isFailure)
        assertTrue(old.exists() && added.exists())
        files.remove(files.removal(dir, true))
        assertFalse(dir.exists())
        assertTrue(root.exists())
    }

    @Test fun `copy keeps hidden members and never overwrites another file`() = runBlocking {
        val root = temporary.newFolder()
        val files = McpFiles(root)
        val from = File(root, "from").apply { mkdir() }
        File(from, ".hidden").writeText("payload")
        val to = files.destination(root, "to", from)
        files.copy(from, to)
        assertEquals("payload", File(to, ".hidden").readText())
        assertTrue(runCatching { files.destination(root, "to", from) }.isFailure)
        assertTrue(runCatching { files.destination(root, "from/nested", from) }.isFailure)
        assertTrue(runCatching { files.publish(to, false) { it.writeText("test") } }.isFailure)
        assertEquals(setOf("from", "to"), root.list()!!.toSet())
    }

    @Test fun `absolute paths sibling prefixes symlinks and escaping archive members cannot leave the root`() = runBlocking {
        val root = temporary.newFolder("root")
        val other = temporary.newFolder("root-other")
        val files = McpFiles(root)
        val link = Files.createSymbolicLink(File(root, "link").toPath(), other.toPath())
        for (input in listOf("../root-other", other.path, "link", "link/test", "x\ny", "a\u202eexe")) {
            assertTrue(input, runCatching { files.resolve(root, input) }.isFailure)
        }
        assertTrue(runCatching { files.source(root, ".") }.isFailure)
        Files.delete(link)
        val zip = File(root, "test.zip")
        ZipOutputStream(zip.outputStream()).use { it.putNextEntry(ZipEntry("../../root-other/bad")); it.write(9) }
        runCatching { files.extract(zip, File(root, "contents")) }
        assertTrue(other.list()!!.isEmpty())
    }

    @Test fun `tool overrides are independent of optional credentials and timeout migration`() {
        val settings = McpConfig(consent = Consent.SAFE, overrides = mapOf("list_files" to Consent.ASK, "copy" to Consent.ALLOW))
        assertTrue(settings.needsConsent("list_files", true, false))
        assertFalse(settings.needsConsent("copy", false, false))
        assertTrue(settings.needsConsent("move", false, false))
        assertFalse(settings.needsConsent("image_info", true, false))
        assertNull(settings.copy(address = "0.0.0.0").credential)
        assertThrows(IllegalArgumentException::class.java) { settings.copy(address = "192.168.0.1") }
        assertThrows(IllegalArgumentException::class.java) { settings.copy(timeout = 0) }
        assertEquals(60, McpConfig.migrateTimeout(45))
        assertEquals(30, McpConfig.migrateTimeout(5))
        for (value in listOf(30, 60, 120, 300, 600, 1800)) assertEquals(value, settings.copy(timeout = value).timeout)
    }

    @Test fun `safe mode balances utility and writes`() {
        val root = temporary.newFolder()
        val files = McpFiles(root)
        val source = File(root, "report.pdf").apply { writeText("file") }
        val dest = File(root, "copy.pdf")
        assertTrue(files.ordinaryCopy(source, dest))
        assertFalse(files.ordinaryCopy(source, File(root, "MIUI/backup/x")))
        assertFalse(files.ordinaryCopy(source, File(root, ".hidden")))
        assertFalse(files.ordinaryCopy(root, dest))
        java.io.RandomAccessFile(source, "rw").use { it.setLength(64L * 1024 * 1024 + 1) }
        assertFalse(files.ordinaryCopy(source, dest))
        for (name in listOf("enter_directory", "current_directory", "list_files", "list_folders", "image_info", "open_source")) {
            assertTrue(name, McpProtection.safeOperation(name, "", false, false))
        }
        for (name in listOf("move", "rename_file", "rename_folder", "compress", "extract", "delete", "unknown")) {
            assertFalse(name, McpProtection.safeOperation(name, "", false, true))
        }
        assertTrue(McpProtection.safeOperation("ffmpeg", "stop", false, false))
        assertFalse(McpProtection.safeOperation("ffmpeg", "play", false, false))
        assertFalse(McpProtection.safeOperation("app_settings", "", true, false))
        assertTrue(McpProtection.safeOperation("app_settings", "", false, false))
    }
}
