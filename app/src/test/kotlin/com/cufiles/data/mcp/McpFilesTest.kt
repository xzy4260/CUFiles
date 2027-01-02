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

    @Test fun `automatic permission never overrides deletion protection`() = runBlocking {
        val root = temporary.newFolder()
        val files = McpFiles(root)
        val folder = File(root, "folder").apply { mkdir() }
        val sub = File(folder, ".hidden").apply { mkdir() }
        val file = File(sub, "photo.JpG").apply { writeText("sample") }
        val config = McpConfig(consent = Consent.ALLOW, depth = 2, protectedTypes = McpConfig.extensions(".jpg, TAR.Gz，.JPG"))
        val plan = files.removal(folder, true, config)
        assertEquals(2, plan.depth)
        assertEquals(setOf("jpg"), plan.types)
        assertTrue(config.needsConsent("delete", false, plan.protected))
        assertTrue(files.removal(file, false, config).protected)
        assertFalse(files.removal(folder, true, config.copy(protectedTypes = emptySet())).protected)
        assertTrue(files.removal(folder, true, config.copy(depth = 1, protectedTypes = emptySet())).protected)
        assertTrue(runCatching { files.removal(folder, false, config) }.isFailure)
        assertTrue(file.isFile)
    }

    @Test fun `a new item invalidates the old confirmation and the entire tree survives`() = runBlocking {
        val root = temporary.newFolder()
        val files = McpFiles(root)
        val dir = File(root, "folder").apply { mkdir() }
        val old = File(dir, "before").apply { writeText("before") }
        val plan = files.removal(dir, true, McpConfig())
        val added = File(dir, "new.pdf").apply { writeText("new") }
        assertTrue(runCatching { files.remove(plan) }.isFailure)
        assertTrue(old.exists() && added.exists())
        files.remove(files.removal(dir, true, McpConfig()))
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

    @Test fun `tool overrides are independent and remote binding requires authentication`() {
        val settings = McpConfig(consent = Consent.SAFE, overrides = mapOf("list_files" to Consent.ASK, "copy" to Consent.ALLOW))
        assertTrue(settings.needsConsent("list_files", true, false))
        assertFalse(settings.needsConsent("copy", false, false))
        assertTrue(settings.needsConsent("move", false, false))
        assertFalse(settings.needsConsent("image_info", true, false))
        assertThrows(IllegalArgumentException::class.java) { settings.copy(address = "0.0.0.0", authenticate = false) }
        assertThrows(IllegalArgumentException::class.java) { settings.copy(address = "192.168.0.1") }
        assertThrows(IllegalArgumentException::class.java) { settings.copy(timeout = 0) }
    }
}
