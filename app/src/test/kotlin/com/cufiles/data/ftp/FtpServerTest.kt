package com.cufiles.data.ftp

import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files

class FtpServerTest {
    @get:Rule val temp = TemporaryFolder()
    private val host = InetAddress.getByName("127.0.0.1") as Inet4Address

    private fun withServer(config: FtpConfig, action: (FTPClient, FtpServer) -> Unit) {
        val port = ServerSocket(0, 1, host).use { it.localPort }
        FtpServer(config.copy(port = port), host).use { server ->
            server.start()
            val client = FTPClient().apply {
                controlEncoding = config.encoding
                defaultTimeout = 4000
                connectTimeout = 4000
                connect(host, port)
                if (config.passive) enterLocalPassiveMode() else enterLocalActiveMode()
            }
            try { action(client, server) } finally { if (client.isConnected) client.disconnect() }
        }
    }

    @Test fun `both data modes transfer real files and report the byte counts`() {
        for (passive in listOf(true, false)) {
            val dir = temp.newFolder()
            val payload = ByteArray(177777) { it.toByte() }
            withServer(FtpConfig(dir.path, "reader", "secret", passive = passive, write = true)) { ftp, server ->
                assertFalse(ftp.login("reader", "incorrect"))
                assertTrue(ftp.login("reader", "secret"))
                assertEquals(1, server.connections)
                assertTrue(ftp.setFileType(FTP.BINARY_FILE_TYPE))
                assertTrue(ftp.makeDirectory("测试目录"))
                assertTrue(ftp.changeWorkingDirectory("测试目录"))
                assertTrue(ftp.storeFile("一.txt", payload.inputStream()))
                assertTrue(ftp.listNames().contains("一.txt"))
                assertTrue(ftp.listFiles().any { it.name == "一.txt" })
                assertTrue(ftp.rename("一.txt", "二.txt"))
                val bytes = ByteArrayOutputStream()
                assertTrue(ftp.retrieveFile("二.txt", bytes))
                assertArrayEquals(payload, bytes.toByteArray())
                assertEquals(payload.size.toLong(), server.sent.get())
                assertEquals(payload.size.toLong(), server.received.get())
                assertTrue(ftp.deleteFile("二.txt"))
                assertTrue(ftp.changeToParentDirectory())
                assertTrue(ftp.removeDirectory("测试目录"))
            }
        }
    }

    @Test fun `anonymous read only clients cannot mutate files or escape the selected directory`() {
        val dir = temp.newFolder()
        val outside = temp.newFolder()
        File(outside, "secret").writeText("private")
        File(dir, "ok").writeText("public")
        Files.createSymbolicLink(File(dir, "shortcut").toPath(), outside.toPath())
        withServer(FtpConfig(dir.path)) { ftp, _ ->
            assertTrue(ftp.login("anonymous", ""))
            assertEquals(listOf("ok"), ftp.listNames().toList())
            assertFalse(ftp.changeWorkingDirectory("shortcut"))
            assertFalse(ftp.retrieveFile("../${outside.name}/secret", ByteArrayOutputStream()))
            assertFalse(ftp.retrieveFile("shortcut/secret", ByteArrayOutputStream()))
            assertFalse(ftp.storeFile("ok", "overwrite".byteInputStream()))
            assertFalse(ftp.deleteFile("ok"))
            assertFalse(ftp.makeDirectory("no"))
            assertEquals("public", File(dir, "ok").readText())
        }
    }

    @Test fun `write only mode protects downloads and validates the active peer`() {
        val dir = temp.newFolder()
        withServer(FtpConfig(dir.path, passive = false, read = false, write = true, encoding = "GBK")) { ftp, _ ->
            assertTrue(ftp.login("anonymous", ""))
            assertTrue(ftp.setFileType(FTP.BINARY_FILE_TYPE))
            assertTrue(ftp.sendCommand("PORT", "192,168,1,33,8,88") >= 500)
            assertTrue(ftp.sendCommand("PORT", "127,0,0,1,0,22") >= 500)
            assertTrue(ftp.sendCommand("PASV") >= 500)
            assertTrue(ftp.storeFile("中文.txt", "file".byteInputStream()))
            assertEquals("file", File(dir, "中文.txt").readText())
            assertFalse(ftp.retrieveFile("中文.txt", ByteArrayOutputStream()))
            assertTrue(ftp.sendCommand("LIST") >= 500)
        }
    }
}
