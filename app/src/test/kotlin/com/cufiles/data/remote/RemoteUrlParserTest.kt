package com.cufiles.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [RemoteUrlParser] 的测试 —— 用户规格表第 0 条「**一个输入框吃掉整条 URL，自动拆解**」。
 *
 * ## 为什么每一条都要测
 *
 * 这个解析器是表单里**唯一**的地址入口，而它踩的每一个坑都是真实用户会粘进来的东西：
 * 从浏览器复制的 URL 带 query、从 Windows 资源管理器复制的 UNC 路径、
 * 从 ssh 命令里复制的 `user@host:/path`、MinIO 的 `http://ip:9000`……
 * 拆错一个字段，用户就得自己去找出"为什么连不上"。
 *
 * 而且它们是**纯函数**：没有网络、没有 Android，所以能逐条钉死。
 */
class RemoteUrlParserTest {

    // ─────────────────────── 标准 scheme 形态 ───────────────────────

    @Test
    fun `ftp url splits protocol host port user and path`() {
        // 用户规格表原文举的例子就是这一条。
        val parsed = RemoteUrlParser.parse("ftp://user@host:2121/sdcard/", RemoteProtocol.FTP)
        assertEquals(RemoteProtocol.FTP, parsed.protocol)
        assertEquals("host", parsed.host)
        assertEquals(2121, parsed.port)
        assertEquals("user", parsed.user)
        assertEquals("/sdcard", parsed.path)
        assertEquals(FtpEncryption.NONE, parsed.ftpEncryption)
        assertTrue("没有可疑之处", parsed.warnings.isEmpty())
    }

    @Test
    fun `ftp scheme without port leaves port zero so default applies`() {
        val parsed = RemoteUrlParser.parse("ftp://nas.local", RemoteProtocol.FTP)
        assertEquals("nas.local", parsed.host)
        assertEquals("端口应留 0，由协议默认值兜底", 0, parsed.port)
    }

    @Test
    fun `ftps without port is explicit tls on 21`() {
        val parsed = RemoteUrlParser.parse("ftps://nas.local/", RemoteProtocol.FTPS)
        assertEquals(RemoteProtocol.FTPS, parsed.protocol)
        assertEquals(FtpEncryption.EXPLICIT_TLS, parsed.ftpEncryption)
        assertEquals("显式 TLS 仍走 21", 0, parsed.port)
    }

    @Test
    fun `ftps on 990 is implicit tls`() {
        // 这是协议事实：990 端口上的 FTPS 必然是隐式 TLS（连接即加密）。
        // 用户粘一个 990 的 URL 进来，表单必须把「加密方式」自动切成隐式 ——
        // 否则连接会在明文握手阶段失败。
        val parsed = RemoteUrlParser.parse("ftps://nas.local:990/", RemoteProtocol.FTPS)
        assertEquals(FtpEncryption.IMPLICIT_TLS, parsed.ftpEncryption)
        assertEquals(990, parsed.port)
    }

    @Test
    fun `inline password goes to credentials not config`() {
        val parsed = RemoteUrlParser.parse("ftp://alice:s3cret@nas.local/data", RemoteProtocol.FTP)
        assertEquals("alice", parsed.user)
        assertEquals("s3cret", parsed.password)
        assertEquals("/data", parsed.path)

        val applied = RemoteUrlParser.apply("ftp://alice:s3cret@nas.local/data", RemoteConfig.draft(RemoteProtocol.FTP))
        assertEquals("s3cret", applied.credentials.password)
        assertEquals("密码绝不能留在配置里", "", applied.config.encode().substringAfter("credentialRef=").substringBefore("&"))
        assertFalse(
            "编码后的配置里不能出现密码明文",
            applied.config.encode().contains("s3cret"),
        )
    }

    @Test
    fun `percent encoded credentials are decoded`() {
        val parsed = RemoteUrlParser.parse("ftp://user%40corp:p%40ss@host/x", RemoteProtocol.FTP)
        assertEquals("user@corp", parsed.user)
        assertEquals("p@ss", parsed.password)
    }

    @Test
    fun `sftp url with user and path`() {
        val parsed = RemoteUrlParser.parse("sftp://alice@nas.local:2222/home/alice/docs", RemoteProtocol.SFTP)
        assertEquals(RemoteProtocol.SFTP, parsed.protocol)
        assertEquals("alice", parsed.user)
        assertEquals(2222, parsed.port)
        assertEquals("/home/alice/docs", parsed.path)
    }

    @Test
    fun `scp style user at host colon path`() {
        // 从 ssh 命令行里复制：`alice@nas.local:/home/alice`
        val parsed = RemoteUrlParser.parse("alice@nas.local:/home/alice", RemoteProtocol.SFTP)
        assertEquals(RemoteProtocol.SFTP, parsed.protocol)
        assertEquals("alice", parsed.user)
        assertEquals("nas.local", parsed.host)
        assertEquals("/home/alice", parsed.path)
    }

    @Test
    fun `host port form without scheme keeps current protocol`() {
        val parsed = RemoteUrlParser.parse("192.168.0.1:2121", RemoteProtocol.FTP)
        assertEquals("192.168.0.1", parsed.host)
        assertEquals(2121, parsed.port)
        // 没点名 scheme 就不该改协议。
        assertNull(parsed.protocol)
    }

    @Test
    fun `raw host only keeps everything else as is`() {
        val parsed = RemoteUrlParser.parse("nas.local", RemoteProtocol.SFTP)
        assertEquals("nas.local", parsed.host)
        assertEquals(0, parsed.port)
        assertEquals("", parsed.user)
    }

    // ─────────────────────── SMB 的两种形态 ───────────────────────

    @Test
    fun `smb url puts first path segment into share`() {
        val parsed = RemoteUrlParser.parse("smb://nas.local/public/photos", RemoteProtocol.SMB)
        assertEquals(RemoteProtocol.SMB, parsed.protocol)
        assertEquals("nas.local", parsed.host)
        assertEquals("public", parsed.smbShare)
        assertEquals("/photos", parsed.path)
    }

    @Test
    fun `unc path is tolerated`() {
        // 用户从 Windows 资源管理器地址栏复制出来的就是这种。
        val parsed = RemoteUrlParser.parse("""\\nas.local\public\photos""", RemoteProtocol.SMB)
        assertEquals(RemoteProtocol.SMB, parsed.protocol)
        assertEquals("nas.local", parsed.host)
        assertEquals("public", parsed.smbShare)
        assertEquals("/photos", parsed.path)

        val forward = RemoteUrlParser.parse("//nas.local/public/photos", RemoteProtocol.SMB)
        assertEquals("正斜杠形态也要认", "nas.local", forward.host)
        assertEquals("public", forward.smbShare)
        assertEquals("/photos", forward.path)
    }

    @Test
    fun `unc without share warns`() {
        val parsed = RemoteUrlParser.parse("""\\nas.local""", RemoteProtocol.SMB)
        assertEquals("nas.local", parsed.host)
        assertTrue("没有共享名必须提示", parsed.warnings.isNotEmpty())
    }

    // ─────────────────────── WebDAV ───────────────────────

    @Test
    fun `https url for webdav carries scheme and path`() {
        val parsed = RemoteUrlParser.parse(
            "https://nas.local/remote.php/dav/files/alice/Photos/",
            RemoteProtocol.WEBDAV,
        )
        assertEquals(RemoteProtocol.WEBDAV, parsed.protocol)
        assertTrue("https 必须标记为 secure", parsed.secure)
        assertEquals("nas.local", parsed.host)
        assertEquals("/remote.php/dav/files/alice/Photos", parsed.path)

        val applied = RemoteUrlParser.apply(
            "https://nas.local/remote.php/dav/files/alice/Photos/",
            RemoteConfig.draft(RemoteProtocol.WEBDAV),
        )
        assertTrue(applied.config.dav!!.secure)
        assertEquals("/remote.php/dav/files/alice/Photos", applied.config.dav!!.basePath)
        // 端口由 URL 决定（https = 443），界面不再给独立端口框。
        assertEquals(443, applied.config.effectivePort)
    }

    @Test
    fun `http url for webdav is not secure`() {
        val parsed = RemoteUrlParser.parse("http://nas.local:8080/dav", RemoteProtocol.WEBDAV)
        assertFalse(parsed.secure)
        assertEquals(8080, parsed.port)
        assertEquals("/dav", parsed.path)
    }

    @Test
    fun `query string is dropped with a warning`() {
        val parsed = RemoteUrlParser.parse("https://nas.local/dav/?token=abc", RemoteProtocol.WEBDAV)
        assertEquals("/dav", parsed.path)
        assertTrue("丢掉 query 必须告诉用户", parsed.warnings.any { it.contains("查询串") })
    }

    // ─────────────────────── S3 ───────────────────────

    @Test
    fun `minio endpoint is parsed as host port and insecure scheme`() {
        val parsed = RemoteUrlParser.parse("http://192.168.0.1:9000", RemoteProtocol.S3)
        assertEquals(RemoteProtocol.S3, parsed.protocol)
        assertEquals("192.168.0.1", parsed.host)
        assertEquals(9000, parsed.port)
        assertFalse("MinIO 常常是纯 http", parsed.secure)
    }

    @Test
    fun `aws endpoint keeps https`() {
        val parsed = RemoteUrlParser.parse("https://s3.us-west-2.amazonaws.com", RemoteProtocol.S3)
        assertEquals("s3.us-west-2.amazonaws.com", parsed.host)
        assertTrue(parsed.secure)
    }

    @Test
    fun `s3 scheme puts authority into bucket`() {
        val parsed = RemoteUrlParser.parse("s3://my-bucket/photos/2024", RemoteProtocol.S3)
        assertEquals(RemoteProtocol.S3, parsed.protocol)
        assertEquals("my-bucket", parsed.s3Bucket)
        assertEquals("", parsed.host)
        assertEquals("/photos/2024", parsed.path)
    }

    @Test
    fun `http url stays webdav when current protocol is webdav but becomes s3 when it is s3`() {
        // 同一个 `https://` 在两种表单里含义不同 —— 解析器按当前选中的协议决定。
        assertEquals(
            RemoteProtocol.WEBDAV,
            RemoteUrlParser.parse("https://nas.local/dav", RemoteProtocol.WEBDAV).protocol,
        )
        assertEquals(
            RemoteProtocol.S3,
            RemoteUrlParser.parse("https://minio.local:9000", RemoteProtocol.S3).protocol,
        )
    }

    // ─────────────────────── 容错 ───────────────────────

    @Test
    fun `ipv6 literal is parsed`() {
        val parsed = RemoteUrlParser.parse("ftp://[::1]:2121/data", RemoteProtocol.FTP)
        assertEquals("::1", parsed.host)
        assertEquals(2121, parsed.port)
        assertEquals("/data", parsed.path)
    }

    @Test
    fun `non numeric port is ignored with a warning`() {
        val parsed = RemoteUrlParser.parse("ftp://host:abc/x", RemoteProtocol.FTP)
        assertEquals("端口不是数字时要忽略并保留 host 原样", "host:abc", parsed.host)
        assertEquals(0, parsed.port)
        assertTrue(parsed.warnings.isNotEmpty())
    }

    @Test
    fun `out of range port is ignored`() {
        val parsed = RemoteUrlParser.parse("ftp://host:99999/x", RemoteProtocol.FTP)
        assertEquals(0, parsed.port)
        assertTrue(parsed.warnings.any { it.contains("越界") })
    }

    @Test
    fun `unknown scheme only extracts the host`() {
        val parsed = RemoteUrlParser.parse("weird://host/x", RemoteProtocol.FTP)
        assertEquals("host", parsed.host)
        assertNull("不认识的 scheme 不猜协议", parsed.protocol)
        assertTrue(parsed.warnings.any { it.contains("不认识的 scheme") })
    }

    @Test
    fun `blank input yields nothing and does not touch config`() {
        val parsed = RemoteUrlParser.parse("   ", RemoteProtocol.FTP)
        assertFalse(parsed.hasHost)
        val applied = RemoteUrlParser.apply("   ", RemoteConfig.draft(RemoteProtocol.FTP).copy(host = "keep.me"))
        assertEquals("解析失败不能把用户已填的主机抹掉", "keep.me", applied.config.host)
    }

    @Test
    fun `apply keeps existing port when input has none`() {
        // 用户先在高级里把端口改成 2121，再粘一个不带端口的 URL —— 端口要保住。
        val base = RemoteConfig.draft(RemoteProtocol.FTP).copy(host = "old", port = 2121)
        val applied = RemoteUrlParser.apply("ftp://newhost/data", base)
        assertEquals("newhost", applied.config.host)
        assertEquals(2121, applied.config.port)
    }

    @Test
    fun `apply switches protocol and rebuilds spec`() {
        val base = RemoteConfig.draft(RemoteProtocol.FTP)
        val applied = RemoteUrlParser.apply("""\\nas\public\x""", base)
        assertEquals(RemoteProtocol.SMB, applied.config.protocol)
        assertEquals("public", applied.config.smb!!.share)
        // 旧协议的 spec 不能残留。
        assertNull(applied.config.ftp)
    }
}
