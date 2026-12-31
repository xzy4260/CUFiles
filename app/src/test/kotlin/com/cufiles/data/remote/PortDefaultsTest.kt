package com.cufiles.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PortDefaults] + 端口相关规则的测试（用户规格表：「端口按协议自动填默认值」、
 * 「切换加密方式**自动改端口**」、FTPS 显式 21 / 隐式 990、SMB 139 回退）。
 *
 * ## 为什么端口值得一组测试
 *
 * 端口是三处来源的交汇点：协议默认（FTP 21）、协议**变体**默认（隐式 FTPS 990、
 * WebDAV 的 https 443）、以及用户自定义。任何一处被"顺手统一"都会让某类服务器
 * 连不上，而错误表现是"超时"—— 用户会先去怀疑密码与网络，最后才想到端口。
 */
class PortDefaultsTest {

    @Test
    fun `protocol defaults are the documented ones`() {
        assertEquals(21, PortDefaults.of(RemoteProtocol.FTP, ProtocolSpec.Ftp()))
        assertEquals(21, PortDefaults.of(RemoteProtocol.FTPS, ProtocolSpec.Ftp(FtpEncryption.EXPLICIT_TLS)))
        assertEquals(990, PortDefaults.of(RemoteProtocol.FTPS, ProtocolSpec.Ftp(FtpEncryption.IMPLICIT_TLS)))
        assertEquals(22, PortDefaults.of(RemoteProtocol.SFTP, ProtocolSpec.Sftp()))
        assertEquals(445, PortDefaults.of(RemoteProtocol.SMB, ProtocolSpec.Smb()))
        assertEquals(80, PortDefaults.of(RemoteProtocol.WEBDAV, ProtocolSpec.WebDav(secure = false)))
        assertEquals(443, PortDefaults.of(RemoteProtocol.WEBDAV, ProtocolSpec.WebDav(secure = true)))
        assertEquals(443, PortDefaults.of(RemoteProtocol.S3, ProtocolSpec.S3(secureEndpoint = true)))
        assertEquals(80, PortDefaults.of(RemoteProtocol.S3, ProtocolSpec.S3(secureEndpoint = false)))
    }

    @Test
    fun `smb netbios fallback constant exists`() {
        // 139 是 SMB1 时代的 NetBIOS 回退端口；它**不**是默认值（现代 NAS 都是 445），
        // 但用户填 139 时要能解释它为什么可能不通。
        assertEquals(139, PortDefaults.SMB_NETBIOS)
        assertTrue(PortDefaults.isValid(PortDefaults.SMB_NETBIOS))
    }

    @Test
    fun `port validity bounds`() {
        assertFalse(PortDefaults.isValid(0))
        assertTrue(PortDefaults.isValid(1))
        assertTrue(PortDefaults.isValid(65535))
        assertFalse(PortDefaults.isValid(65536))
        assertFalse(PortDefaults.isValid(-1))
    }

    @Test
    fun `changing encryption moves the port only when it was the default`() {
        // 端口还是旧默认值（21）→ 跟着换成 990。
        assertEquals(990, PortDefaults.portAfterEncryptionChange(21, 21, FtpEncryption.IMPLICIT_TLS))
        // 端口是 0（没填）→ 用新默认值。
        assertEquals(990, PortDefaults.portAfterEncryptionChange(0, 21, FtpEncryption.IMPLICIT_TLS))
        // 用户自定义端口（2121）→ **保住**，那是用户自己的决定。
        assertEquals(2121, PortDefaults.portAfterEncryptionChange(2121, 21, FtpEncryption.IMPLICIT_TLS))
        // 回到明文：990 → 21。
        assertEquals(21, PortDefaults.portAfterEncryptionChange(990, 990, FtpEncryption.NONE))
    }

    @Test
    fun `ftp encryption enum carries its own port and tls mode`() {
        assertEquals(21, FtpEncryption.NONE.port)
        assertNull("明文没有 TLS 模式", FtpEncryption.NONE.tlsMode)
        assertEquals(21, FtpEncryption.EXPLICIT_TLS.port)
        assertEquals(TlsMode.EXPLICIT, FtpEncryption.EXPLICIT_TLS.tlsMode)
        assertEquals(990, FtpEncryption.IMPLICIT_TLS.port)
        assertEquals(TlsMode.IMPLICIT, FtpEncryption.IMPLICIT_TLS.tlsMode)
    }

    @Test
    fun `ftp encryption maps back to the stored protocol key`() {
        // 存档里 `protocol=ftp|ftps` 与 `ftp.tls` 是两个字段，两个投影必须自洽。
        assertEquals(RemoteProtocol.FTP, RemoteProtocol.ofFtpEncryption(FtpEncryption.NONE))
        assertEquals(RemoteProtocol.FTPS, RemoteProtocol.ofFtpEncryption(FtpEncryption.EXPLICIT_TLS))
        assertEquals(RemoteProtocol.FTPS, RemoteProtocol.ofFtpEncryption(FtpEncryption.IMPLICIT_TLS))
        // 反推（1.5.0 存档里只有 tlsMode）。
        assertEquals(FtpEncryption.NONE, FtpEncryption.of(RemoteProtocol.FTP, TlsMode.EXPLICIT))
        assertEquals(FtpEncryption.EXPLICIT_TLS, FtpEncryption.of(RemoteProtocol.FTPS, TlsMode.EXPLICIT))
        assertEquals(FtpEncryption.IMPLICIT_TLS, FtpEncryption.of(RemoteProtocol.FTPS, TlsMode.IMPLICIT))
    }

    @Test
    fun `withFtpEncryption changes protocol port and keeps custom port`() {
        val base = RemoteConfig.draft(RemoteProtocol.FTP)
        val implicit = base.withFtpEncryption(FtpEncryption.IMPLICIT_TLS)
        assertEquals(RemoteProtocol.FTPS, implicit.protocol)
        assertEquals(990, implicit.port)
        assertEquals(990, implicit.effectivePort)

        val explicit = implicit.withFtpEncryption(FtpEncryption.EXPLICIT_TLS)
        assertEquals(RemoteProtocol.FTPS, explicit.protocol)
        assertEquals(21, explicit.port)

        // 自定义端口必须保住。
        val custom = base.copy(port = 2121).withFtpEncryption(FtpEncryption.IMPLICIT_TLS)
        assertEquals(2121, custom.port)
    }

    @Test
    fun `effective port falls back for zero and out of range`() {
        val sftp = RemoteConfig.draft(RemoteProtocol.SFTP)
        assertEquals(22, sftp.copy(port = 0).effectivePort)
        assertEquals(22, sftp.copy(port = 70000).effectivePort)
        assertEquals(2222, sftp.copy(port = 2222).effectivePort)
    }

    @Test
    fun `webdav port follows the url scheme`() {
        // WebDAV 没有独立端口框：端口来自 URL 的 scheme（https → 443）。
        val https = RemoteConfig.draft(RemoteProtocol.WEBDAV).withSpec(ProtocolSpec.WebDav(secure = true))
        assertEquals(443, https.effectivePort)
        assertEquals("https", https.scheme)
        val http = RemoteConfig.draft(RemoteProtocol.WEBDAV).withSpec(ProtocolSpec.WebDav(secure = false))
        assertEquals(80, http.effectivePort)
        assertEquals("http", http.scheme)
    }

    @Test
    fun `changing protocol keeps custom port but follows default otherwise`() {
        val fromDefault = RemoteConfig.draft(RemoteProtocol.FTP)
        val toSftp = fromDefault.withProtocol(RemoteProtocol.SFTP)
        assertEquals(22, toSftp.port)

        val custom = fromDefault.copy(port = 2121)
        val customToSftp = custom.withProtocol(RemoteProtocol.SFTP)
        assertEquals("用户填的端口不能被换协议抹掉", 2121, customToSftp.port)
    }
}
