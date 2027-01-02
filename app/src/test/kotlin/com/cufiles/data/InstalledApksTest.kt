package com.cufiles.data

import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InstalledApksTest {
    @get:Rule val temp = TemporaryFolder()
    private fun request(files: List<File>) = ApkExport(InstalledApk("org.test.app", "Example", "1.2",
        false, files.first(), files.drop(1), 35, null), files)

    @Test fun `native visibility limited to our own package requests the installed apps permission`() {
        val own = "com.cufiles"
        assertTrue(InstalledApks.needsListPermission(setOf(own), own, native = true))
        assertTrue(InstalledApks.needsListPermission(emptySet(), own, native = true))
        assertFalse(InstalledApks.needsListPermission(setOf(own, "com.android.settings"), own, native = true))
        assertFalse(InstalledApks.needsListPermission(setOf(own), own, native = false))
    }

    @Test fun `package listing parses paths with equals and discards shell diagnostics`() {
        val path = "/data/app/~~token==/org.test.app-012==/base.apk"
        assertEquals(mapOf("org.test.app" to File(path)), InstalledApks.parsePackages(
            "warning\npackage:$path=org.test.app\npackage:/app/foo.apk=bad name\npackage:invalid"))
    }

    @Test fun `single APK is exact and conflicts do not overwrite an older file`() = runBlocking {
        val file = temp.newFile("base.apk").apply { writeBytes(ByteArray(170001) { it.toByte() }) }
        val dir = temp.newFolder()
        val prior = File(dir, "org.test.app.apk").apply { writeText("previous") }
        val saved = InstalledApks.export(request(listOf(file)), dir) { _, _ -> }
        assertEquals("previous", prior.readText())
        assertEquals("org.test.app (1).apk", saved.name)
        assertArrayEquals(file.readBytes(), saved.readBytes())
    }

    @Test fun `split extraction includes the base and every installed split`() = runBlocking {
        val files = listOf("application.apk", "split_config.en.apk", "split_config.arm64_v8a.apk").map {
            temp.newFile(it).apply { writeText(it) }
        }
        var done = 0L
        val out = InstalledApks.export(request(files), temp.newFolder()) { n, _ -> done = n }
        assertEquals(files.sumOf { it.length() }, done)
        assertEquals("apks", out.extension)
        ZipFile(out).use { zip ->
            assertEquals(3, zip.size())
            files.forEachIndexed { i, f ->
                val item = zip.getEntry(if (i == 0) "base.apk" else f.name)
                assertArrayEquals(f.readBytes(), zip.getInputStream(item).use { it.readBytes() })
            }
        }
    }

    @Test fun `cancelling extraction removes the incomplete output`() = runBlocking {
        val file = temp.newFile("base.apk").apply { writeText("test") }
        val dir = temp.newFolder()
        try {
            InstalledApks.export(request(listOf(file)), dir) { _, _ -> throw CancellationException() }
            fail("extraction should be cancelled")
        } catch (_: CancellationException) { }
        assertTrue(dir.listFiles()!!.isEmpty())
    }
}
