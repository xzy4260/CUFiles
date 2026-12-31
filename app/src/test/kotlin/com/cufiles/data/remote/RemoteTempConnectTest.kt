package com.cufiles.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 面包屑**临时连接**的解析与配置构造（用户 1.7.x 第 ⑪ 条）。
 *
 * ## 为什么这几条必须被钉住
 *
 * 这条链上有四个**用户逐字说过**的规则，而每一个都有"看起来也对"的错误实现：
 *
 * | 用户原话 | 错误实现（看起来也合理） | 后果 |
 * |---|---|---|
 * | `协议名://连接地址` 就**不填充**用户名 | 填 `anonymous` / 填 `root` | 用户没给的用户名凭空出现 |
 * | `协议名://user@连接地址` 预填 `user` | 只在"非空"时才预填（`user`===`user` 时看不出） | 空用户名 + 密码的 URL 被误判成"有用户名" |
 * | 只有**协议 URL** 才算临时连接 | 把 `https://…` / `/sdcard` 也算 | 用户输个普通路径就弹窗 |
 * | 连接后进「后台连接」并标**临时连接** | 存进 `RemoteStoreStore` | 下次启动侧栏多出一条幽灵存储 |
 *
 * 因此这些都在这里逐条钉死 —— 它们全是纯函数，不需要起 Activity / 真网络。
 */
class RemoteTempConnectTest {

    // ─────────────────────── 认领判据（不误伤普通路径）───────────────────────

    @Test
    fun `only the six protocol schemes are claimed`() {
        // 六种协议 URL 必须认领。
        listOf(
            "ftp://nas.local",
            "ftps://nas.local:990",
            "sftp://nas.local",
            "smb://nas.local/public",
            "webdav://nas.local/dav",
            "webdavs://nas.local/dav",
            "s3://bucket",
        ).forEach { raw ->
            assertNotNull("$raw 应当被认领为临时连接", RemoteTempConnect.parse(raw))
        }
    }

    @Test
    fun `plain paths and ambiguous schemes are not claimed`() {
        // 这些**都不能**认领：认领了就会"输个路径弹出网络表单"。
        listOf(
            "/sdcard/Download",
            "/storage/emulated/0",
            "C:\\Users\\alice",
            "https://example.com/some/page",
            "http://example.com",
            "ssh://host",      // 不是协议选择器里显示的名字
            "cifs://host",     // 同上
            "dav://host",      // 同上
            "",
            "   ",
            "ftp:/nas",        // 少一个斜杠，不是合法 URL
            "ftp://",          // 没有主机
        ).forEach { raw ->
            assertNull("「$raw」不该被认领", RemoteTempConnect.parse(raw))
        }
    }

    // ─────────────────────── 用户名预填（用户逐字要求）───────────────────────

    @Test
    fun `explicit user is carried into the config`() {
        val request = RemoteTempConnect.parse("ftp://alice@nas.local:2121/sdcard")
        assertNotNull(request)
        assertEquals("alice", request!!.user)
        assertTrue(request.hasExplicitUser)

        val config = RemoteTempConnect.buildConfig(request, id = "t1")
        assertEquals("用户名必须预填 user", "alice", config.user)
    }

    @Test
    fun `missing user stays empty and is never invented`() {
        val request = RemoteTempConnect.parse("ftp://nas.local:2121/sdcard")
        assertNotNull(request)
        assertEquals("没有 user@ 就不能预填任何用户名", "", request!!.user)
        assertFalse(request.hasExplicitUser)

        val config = RemoteTempConnect.buildConfig(request, id = "t2")
        assertEquals("config 里也必须是空 —— 用户没给就是没给", "", config.user)
        // 但"不填就用 anonymous"是**连接时**的行为（loginUser），不是数据。
        assertEquals("anonymous", config.loginUser)
    }

    @Test
    fun `empty user with password still counts as no explicit user`() {
        // `ftp://:pass@host` —— 有 `@` 但用户名部分是空的。
        val request = RemoteTempConnect.parse("ftp://:s3cret@nas.local")
        assertNotNull(request)
        assertEquals("", request!!.user)
        assertFalse("空用户名 + 密码不该被当成「有用户名」", request.hasExplicitUser)
    }

    // ─────────────────────── 端口 / 协议特化 ───────────────────────

    @Test
    fun `port is parsed and defaulted per protocol`() {
        val noPort = RemoteTempConnect.parse("sftp://nas.local")
        assertNotNull(noPort)
        val config = RemoteTempConnect.buildConfig(noPort!!, id = "t3")
        assertEquals("SFTP 不带端口 ⇒ 22", 22, config.effectivePort)

        val withPort = RemoteTempConnect.parse("ftp://nas.local:2121")
        assertNotNull(withPort)
        assertEquals(2121, RemoteTempConnect.buildConfig(withPort!!, id = "t4").effectivePort)
    }

    @Test
    fun `ftps on 990 implies implicit tls`() {
        val request = RemoteTempConnect.parse("ftps://nas.local:990")
        assertNotNull(request)
        val config = RemoteTempConnect.buildConfig(request!!, id = "t5")
        assertEquals(RemoteProtocol.FTPS, config.protocol)
        assertEquals(FtpEncryption.IMPLICIT_TLS, config.ftp!!.encryption)
    }

    @Test
    fun `smb url puts the first path segment into share`() {
        val request = RemoteTempConnect.parse("smb://nas.local/public/photos")
        assertNotNull(request)
        val config = RemoteTempConnect.buildConfig(request!!, id = "t6")
        assertEquals(RemoteProtocol.SMB, config.protocol)
        assertEquals("第一段是共享名，不是子路径", "public", config.smb!!.share)
        assertEquals("/photos", config.smb!!.subPath)
    }

    @Test
    fun `webdavs is secure`() {
        val request = RemoteTempConnect.parse("webdavs://nas.local/dav")
        assertNotNull(request)
        val config = RemoteTempConnect.buildConfig(request!!, id = "t7")
        assertEquals(RemoteProtocol.WEBDAV, config.protocol)
        assertTrue("webdavs 必须是 https", config.dav!!.secure)
    }

    // ─────────────────────── 临时连接的标记 ───────────────────────

    @Test
    fun `temporary config is marked and named for the sidebar`() {
        val request = RemoteTempConnect.parse("ftp://alice@nas.local")!!
        val config = RemoteTempConnect.buildConfig(request, id = "t8")
        assertTrue("侧栏「后台连接」靠这个标记显示「临时连接」", config.isTemporary)
        assertEquals("临时连接", config.common.name)
    }

    @Test
    fun `temporary flag never survives a save`() {
        // 用户要的是"连一次"，不是"存成一条存储"：临时标记**不能**进存档。
        val request = RemoteTempConnect.parse("ftp://alice@nas.local")!!
        val temporary = RemoteTempConnect.buildConfig(request, id = "t9")
        val decoded = RemoteConfig.decode(temporary.encode())
        assertNotNull(decoded)
        assertFalse("存档往返后临时标记必须归零", decoded!!.isTemporary)
    }

    // ─────────────────────── 额外字段判据 ───────────────────────

    @Test
    fun `extra fields follow the protocol`() {
        assertEquals(
            "FTP 只要用户名 + 密码",
            emptyList<RemoteTempConnect.ExtraField>(),
            RemoteTempConnect.extraFields(RemoteProtocol.FTP),
        )
        assertEquals(
            "WebDAV 只要用户名 + 密码",
            emptyList<RemoteTempConnect.ExtraField>(),
            RemoteTempConnect.extraFields(RemoteProtocol.WEBDAV),
        )
        assertTrue(
            "SFTP 密钥登录没有密码 ⇒ 必须多给登录方式",
            RemoteTempConnect.extraFields(RemoteProtocol.SFTP).contains(RemoteTempConnect.ExtraField.LOGIN_METHOD),
        )
        assertTrue(
            "SMB 域账号离了域必然认证失败",
            RemoteTempConnect.extraFields(RemoteProtocol.SMB).contains(RemoteTempConnect.ExtraField.DOMAIN),
        )
        assertTrue(
            "FTPS 显式 / 隐式是两套握手",
            RemoteTempConnect.extraFields(RemoteProtocol.FTPS).contains(RemoteTempConnect.ExtraField.ENCRYPTION),
        )
        assertTrue(
            "S3 的 Access Key / Bucket 缺一不可",
            RemoteTempConnect.extraFields(RemoteProtocol.S3).contains(RemoteTempConnect.ExtraField.S3_IDENTITY),
        )
    }
}
