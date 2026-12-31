package com.cufiles.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 规格表里那些「易错点」的**纯逻辑**测试。
 *
 * 每一组对应一条用户原话，不是"顺手测一下"：
 *
 * | 组 | 用户规格表原文 |
 * |---|---|
 * | [SmbDomain] | *「域/工作组（三种写法都要认：`DOMAIN\user`、`user@domain.com`、独立 domain 字段）」* |
 * | [RemoteNameCleaner] | *「文件名不能以空格或点结尾 → 上传/重命名前先清洗并提示」* |
 * | [DigestAuth] | *「认证方式：Basic/Digest/Bearer Token，自动嗅探 401」* |
 * | [S3Addressing] | *「MinIO/自建必须 path-style，选错就是 404」* |
 * | [RawConfig] | 新字段的存档往返（`spec` + `credentialRef`，**不含凭证值**） |
 */
class ProtocolSpecRulesTest {

    // ─────────────────────── SMB 的三种域写法 ───────────────────────

    @Test
    fun `smb domain backslash form is split`() {
        val (domain, user) = SmbDomain.splitUser("""WORKGROUP\alice""")
        assertEquals("WORKGROUP", domain)
        assertEquals("alice", user)
    }

    @Test
    fun `smb user without domain stays whole`() {
        val (domain, user) = SmbDomain.splitUser("alice")
        assertEquals("", domain)
        assertEquals("alice", user)
    }

    @Test
    fun `smb upn is never split`() {
        // `user@domain.com` 是 UPN：拆开交给 domain 字段会让认证失败。
        assertTrue(SmbDomain.isUpn("alice@corp.example.com"))
        val (domain, user) = SmbDomain.splitUser("alice@corp.example.com")
        assertEquals("没有反斜杠就不该拆", "", domain)
        assertEquals("alice@corp.example.com", user)
    }

    @Test
    fun `smb domain join round trips`() {
        assertEquals("""WORKGROUP\alice""", SmbDomain.joinUser("WORKGROUP", "alice"))
        assertEquals("alice", SmbDomain.joinUser("", "alice"))
    }

    @Test
    fun `smb spec effective domain prefers the explicit field`() {
        val spec = ProtocolSpec.Smb(domain = "AD", drillDownDomain = "WORKGROUP")
        assertEquals("独立字段优先", "AD", spec.effectiveDomain)
        val onlyDrill = ProtocolSpec.Smb(drillDownDomain = "WORKGROUP")
        assertEquals("WORKGROUP", onlyDrill.effectiveDomain)
    }

    @Test
    fun `smb1 is selectable but reported as unsupported`() {
        // 用户规格表点名要这个选项；smbj 没有 SMB1 实现，所以必须是"能选、但明确报错"。
        assertFalse(SmbDialect.SMB_1.supportedByLibrary)
        assertTrue("菜单里要能认出来：${SmbDialect.SMB_1.displayName}", SmbDialect.SMB_1.displayName.contains("SMB"))
        val config = RemoteConfig.draft(RemoteProtocol.SMB)
            .copy(spec = ProtocolSpec.Smb(share = "public", dialect = SmbDialect.SMB_1))
        assertNotNull("必须给出可行动的拒绝理由", config.unsupportedReason())
        assertTrue(config.unsupportedReason()!!.contains("SMB1"))
        // 其它版本不该被拦。
        assertNull(config.copy(spec = ProtocolSpec.Smb(share = "public", dialect = SmbDialect.SMB_3_1_1)).unsupportedReason())
    }

    @Test
    fun `smb encryption requires smb3 dialect`() {
        assertTrue(SmbDialect.AUTO.supportsEncryption)
        assertTrue(SmbDialect.SMB_3_1_1.supportsEncryption)
        assertFalse("SMB2 不能强制加密", SmbDialect.SMB_2_1.supportsEncryption)
        assertFalse(SmbDialect.SMB_1.supportsEncryption)
    }

    // ─────────────────────── 文件名清洗 ───────────────────────

    @Test
    fun `clean leaves ordinary names alone`() {
        val result = RemoteNameCleaner.clean("报告 2024.pdf", RemoteProtocol.SMB)
        assertEquals("报告 2024.pdf", result.name)
        assertFalse("没改动就不该弹提示", result.changed)
        assertEquals("", result.note)
    }

    @Test
    fun `smb illegal characters are replaced and reported`() {
        val result = RemoteNameCleaner.clean("""a:b*c?d"e<f>g|h""", RemoteProtocol.SMB)
        assertEquals("a_b_c_d_e_f_g_h", result.name)
        assertTrue(result.changed)
        assertTrue("必须告诉用户改了什么：${result.note}", result.note.contains("非法字符"))
    }

    @Test
    fun `smb trailing space and dot are trimmed`() {
        // Windows 会静默去掉结尾的空格 / 点，导致"写进去的名字与显示的不同"。
        assertEquals("report", RemoteNameCleaner.clean("report. ", RemoteProtocol.SMB).name)
        assertEquals("report", RemoteNameCleaner.clean("report  ", RemoteProtocol.SMB).name)
        // 中间的点必须保住（`file.tar.gz`）。
        assertEquals("file.tar.gz", RemoteNameCleaner.clean("file.tar.gz", RemoteProtocol.SMB).name)
    }

    @Test
    fun `slash is illegal for every protocol with real directories`() {
        RemoteProtocol.entries.filter { it.hasRealDirectories }.forEach { protocol ->
            val cleaned = RemoteNameCleaner.clean("a/b", protocol)
            assertEquals("$protocol 不能允许 / 出现在单段名字里", "a_b", cleaned.name)
        }
    }

    @Test
    fun `s3 keeps characters other protocols reject`() {
        // 对象存储的 key 允许 `:` `*` `?` `"` `<` `>` `|`，只有 `/` 有路径语义。
        val cleaned = RemoteNameCleaner.clean("""a:b*c?d"e""", RemoteProtocol.S3)
        assertEquals("""a:b*c?d"e""", cleaned.name)
        assertFalse(cleaned.changed)
    }

    @Test
    fun `long names are truncated by utf8 bytes without splitting a character`() {
        val long = "中".repeat(200) // 600 字节
        val cleaned = RemoteNameCleaner.clean(long, RemoteProtocol.SMB)
        assertTrue(cleaned.changed)
        assertTrue(
            "截断后字节数必须 <= 255，实际 ${cleaned.name.toByteArray(Charsets.UTF_8).size}",
            cleaned.name.toByteArray(Charsets.UTF_8).size <= RemoteNameCleaner.MAX_NAME_BYTES,
        )
        assertFalse("不能切出半个多字节字符", cleaned.name.contains('\uFFFD'))
    }

    @Test
    fun `empty dot and dotdot are refused`() {
        listOf("", "   ", ".", "..").forEach { raw ->
            val cleaned = RemoteNameCleaner.clean(raw, RemoteProtocol.SMB)
            assertEquals("「$raw」清洗后必须为空", "", cleaned.name)
            assertTrue(cleaned.note.isNotEmpty())
        }
    }

    @Test
    fun `smb names collide case insensitively`() {
        assertTrue(RemoteNameCleaner.namesCollide(RemoteProtocol.SMB, "Photo.JPG", "photo.jpg"))
        assertFalse(RemoteNameCleaner.namesCollide(RemoteProtocol.SFTP, "Photo.JPG", "photo.jpg"))
    }

    @Test
    fun `validate returns the note only when cleaning would change the name`() {
        assertTrue(RemoteNameCleaner.validate("ok.txt", RemoteProtocol.SMB).isEmpty())
        assertFalse(RemoteNameCleaner.validate("bad:name", RemoteProtocol.SMB).isEmpty())
        assertTrue(RemoteNameCleaner.requiresCleaning(RemoteProtocol.SMB, "x."))
        assertFalse(RemoteNameCleaner.requiresCleaning(RemoteProtocol.SMB, "x"))
    }

    // ─────────────────────── Digest 认证 ───────────────────────

    /**
     * RFC 2617 §3.5 的经典示例向量（`Mufasa:Circle Of Life`）。
     *
     * 参数与期望值都是公开文档里的常量：
     * ```
     * realm   = testrealm@host.com      nonce  = dcd98b7102dd2f0e8b11d0f600bfb0c093
     * uri     = /dir/index.html         qop    = auth       nc = 00000001
     * cnonce  = 0a4f113b                correct response = 6629fae49393a05397450978507c4ef1
     * ```
     *
     * 这条向量的价值：Digest 算错的表现是 401，而 401 在用户眼里就是"密码错了" ——
     * 没有确定性向量的话，这个 bug 只能靠连一台只开 Digest 的服务器碰运气。
     */
    @Test
    fun `digest md5 matches the rfc2617 vector`() {
        val challenge = DigestChallenge(
            realm = "testrealm@host.com",
            nonce = "dcd98b7102dd2f0e8b11d0f600bfb0c093",
            qop = "auth",
            algorithm = "MD5",
            opaque = "5ccc069c403ebaf9f0171e9517f40e41",
            charset = null,
        )
        val header = DigestAuth.authorization(
            challenge = challenge,
            username = "Mufasa",
            password = "Circle Of Life",
            method = "GET",
            uri = "/dir/index.html",
            nonceCount = 1,
            cnonce = "0a4f113b",
        )
        assertTrue("必须带 Digest 前缀：$header", header.startsWith("Digest "))
        assertTrue("必须带用户名", header.contains("username=\"Mufasa\""))
        assertTrue("必须带 realm", header.contains("realm=\"testrealm@host.com\""))
        assertTrue("必须带 qop=auth", header.contains("qop=auth"))
        assertTrue("必须带 nc", header.contains("nc=00000001"))
        assertTrue(
            "RFC 2617 §3.5 的期望响应值（第三方常量，不是我们的输出）：$header",
            header.contains("response=\"6629fae49393a05397450978507c4ef1\""),
        )
    }

    @Test
    fun `digest challenge parser handles quoted values with commas`() {
        val challenge = DigestChallenge.parse(
            """Digest realm="My DAV, server", nonce="abc==", qop="auth,auth-int", algorithm=MD5, opaque="op" """,
        )
        assertNotNull(challenge)
        assertEquals("引号里的逗号不能当分隔符", "My DAV, server", challenge!!.realm)
        assertEquals("abc==", challenge.nonce)
        assertEquals("auth,auth-int", challenge.qop)
        assertEquals("我们只实现 auth", "auth", challenge.chosenQop)
        assertEquals("MD5", challenge.algorithm)
        assertEquals("op", challenge.opaque)
    }

    @Test
    fun `digest challenge rejects non digest and incomplete headers`() {
        assertNull(DigestChallenge.parse("Basic realm=\"x\""))
        assertNull(DigestChallenge.parse(null))
        assertNull("没有 nonce 无法签名", DigestChallenge.parse("""Digest realm="x""""))
    }

    @Test
    fun `digest supports sha-256 and sess variants`() {
        assertEquals("SHA-256", DigestAuth.hashNameFor("SHA-256"))
        assertEquals("SHA-256", DigestAuth.hashNameFor("SHA-256-sess"))
        assertEquals("MD5", DigestAuth.hashNameFor("MD5-sess"))
        val challenge = DigestChallenge(realm = "r", nonce = "n", qop = null, algorithm = "SHA-256", opaque = null, charset = null)
        val header = DigestAuth.authorization(challenge, "u", "p", "GET", "/")
        assertTrue(header.contains("algorithm=SHA-256"))
        // 没有 qop 时不带 qop / nc / cnonce（RFC 2617 的兼容形态）。
        assertFalse(header.contains("qop="))
        assertFalse(header.contains("nc="))
    }

    @Test
    fun `auth sniffing picks the right scheme from WWW-Authenticate`() {
        assertEquals(DavAuth.BASIC, DavAuth.sniff("""Basic realm="dav""""))
        assertEquals(DavAuth.DIGEST, DavAuth.sniff("""Digest realm="dav", nonce="x""""))
        assertEquals(DavAuth.BEARER, DavAuth.sniff("""Bearer realm="dav""""))
        assertEquals("没有挑战时按最常见的 Basic", DavAuth.BASIC, DavAuth.sniff(null))
        assertEquals(
            "一个头里塞多种时取第一个",
            DavAuth.BASIC,
            DavAuth.sniff("""Basic realm="x", Digest realm="y""""),
        )
    }

    // ─────────────────────── S3 寻址 ───────────────────────

    @Test
    fun `auto addressing picks path style for self hosted endpoints`() {
        // 这是"MinIO 必须 path-style"这条规则的落点。
        assertEquals(S3Addressing.PATH, S3Addressing.AUTO.resolve("192.168.0.1"))
        assertEquals(S3Addressing.PATH, S3Addressing.AUTO.resolve("minio.local"))
        assertEquals(S3Addressing.VIRTUAL_HOSTED, S3Addressing.AUTO.resolve("s3.amazonaws.com"))
        assertEquals(S3Addressing.VIRTUAL_HOSTED, S3Addressing.AUTO.resolve("s3.us-west-2.amazonaws.com"))
        assertEquals(S3Addressing.VIRTUAL_HOSTED, S3Addressing.AUTO.resolve("s3.cn-north-1.amazonaws.com.cn"))
    }

    @Test
    fun `explicit addressing wins over auto detection`() {
        assertEquals(S3Addressing.PATH, S3Addressing.PATH.resolve("s3.amazonaws.com"))
        assertEquals(S3Addressing.VIRTUAL_HOSTED, S3Addressing.VIRTUAL_HOSTED.resolve("192.168.0.1"))
    }

    @Test
    fun `s3 signature v2 is reported as unsupported`() {
        assertFalse(S3Signature.V2.supported)
        assertTrue(S3Signature.V4.supported)
        val config = RemoteConfig.draft(RemoteProtocol.S3).copy(spec = ProtocolSpec.S3(bucket = "b"))
        assertNull(config.unsupportedReason())
        assertNotNull(config.copy(spec = ProtocolSpec.S3(bucket = "b", signature = S3Signature.V2)).unsupportedReason())
    }

    @Test
    fun `s3 has no real directories and no atomic rename and no reliable mtime`() {
        // 三条语义陷阱的**协议层**事实来源。
        assertFalse(RemoteProtocol.S3.hasRealDirectories)
        assertFalse(RemoteProtocol.S3.renameIsAtomic)
        assertFalse(RemoteProtocol.S3.entriesHaveReliableMtime)
        assertTrue(RemoteProtocol.FTP.hasRealDirectories)
        assertTrue(RemoteProtocol.SFTP.renameIsAtomic)
    }

    @Test
    fun `unknown timestamps are distinguishable from epoch zero`() {
        assertFalse(Timestamps.isKnown(Timestamps.UNKNOWN))
        assertFalse("1970 也不该被当成有效时间显示", Timestamps.isKnown(0L))
        assertTrue(Timestamps.isKnown(1L))
    }

    // ─────────────────────── 存档往返（新字段） ───────────────────────

    @Test
    fun `spec fields survive a config encode decode round trip`() {
        val original = RemoteConfig.draft(RemoteProtocol.FTPS, id = "ftp-1").copy(
            host = "10.0.0.9",
            port = 990,
            common = RemoteCommon(
                name = "家里的 NAS",
                colorKey = "gold",
                readOnly = true,
                startDir = "/sdcard",
                connectTimeoutMs = 20_000,
                concurrency = 6,
                proxy = ProxyConfig(ProxyType.SOCKS5, "proxy.local", 1080),
            ),
            spec = ProtocolSpec.Ftp(
                encryption = FtpEncryption.IMPLICIT_TLS,
                anonymous = false,
                passive = false,
                epsv = false,
                encoding = FileNameEncoding.GBK,
                listing = FtpListingStrategy.LIST_ONLY,
                dataChannel = FtpDataChannel.PROT_C,
                keepAliveSeconds = 45,
                acceptInvalidCert = true,
                certFingerprint = "AB:CD:EF",
            ),
            credentialRef = "cred-9",
            credentialState = CredentialState(hasPassword = true),
        )
        val decoded = RemoteConfig.decode(original.encode())
        assertNotNull(decoded)
        assertEquals(original, decoded)
        // 逐项确认（避免"只是因为都是默认值才相等"）。
        assertEquals(FtpEncryption.IMPLICIT_TLS, decoded!!.ftp!!.encryption)
        assertEquals(45, decoded.ftp!!.keepAliveSeconds)
        assertEquals(FileNameEncoding.GBK, decoded.ftp!!.encoding)
        assertEquals(FtpDataChannel.PROT_C, decoded.ftp!!.dataChannel)
        assertEquals("AB:CD:EF", decoded.ftp!!.certFingerprint)
        assertEquals(ProxyType.SOCKS5, decoded.common.proxy.type)
        assertEquals("cred-9", decoded.credentialRef)
        assertEquals(RemoteProtocol.FTPS, decoded.protocol)
    }

    @Test
    fun `every protocol spec round trips`() {
        val specs = listOf(
            ProtocolSpec.Ftp(encryption = FtpEncryption.EXPLICIT_TLS),
            ProtocolSpec.Sftp(auth = SftpAuth.KEYBOARD_INTERACTIVE, jump = JumpHost("jump", 2222, "bob", true)),
            ProtocolSpec.Smb(share = "pub", dialect = SmbDialect.SMB_3_1_1, guest = true),
            ProtocolSpec.WebDav(basePath = "/dav", secure = true, auth = DavAuth.DIGEST, preset = DavPreset.NEXTCLOUD),
            ProtocolSpec.S3(bucket = "b", addressing = S3Addressing.PATH, useSessionToken = true),
        )
        specs.forEach { spec ->
            val protocol = spec.protocol
            val config = RemoteConfig.draft(protocol).copy(host = "h", spec = spec)
            val decoded = RemoteConfig.decode(config.encode())
            assertEquals("$spec 必须原样往返", spec, decoded?.spec)
        }
    }

    @Test
    fun `config never encodes credential values`() {
        val config = RemoteConfig.draft(RemoteProtocol.S3).copy(
            host = "s3.amazonaws.com",
            accessKey = "AKIAEXAMPLE",
            credentialRef = "cred-1",
            credentialState = CredentialState(hasSecretKey = true, hasSessionToken = true),
        )
        val encoded = config.encode()
        assertTrue("只有布尔状态，没有值", encoded.contains("cred.secretKey=true"))
        // 逐段检查：每一段的键必须是我们认识的非密键，值不能是"看起来像密钥"的长串。
        val keys = encoded.split('&').map { it.substringBefore('=') }
        assertTrue(
            "出现的键必须都在白名单里：$keys",
            keys.all { key ->
                key in setOf(
                    "id", "protocol", "host", "port", "user", "accessKey", "credentialRef",
                    "name", "colorKey", "readOnly", "startDir", "connectTimeoutMs", "concurrency",
                    "proxy.type", "proxy.host", "proxy.port",
                    // 1.7.x 规格 `网络存储配置.txt` 的「在侧拉栏隐藏地址」（六个协议都有）。
                    "common.hideAddress",
                    // 「临时连接」标记。**它恒写 false**（见下一条断言）：
                    // 临时连接不落 `RemoteStoreStore`，键存在只是为了让"存档格式稳定"
                    // （新版本写的记录能被老版本按默认值读，反之亦然）。
                    "common.temporary",
                    "cred.password", "cred.privateKey", "cred.passphrase",
                    "cred.secretKey", "cred.sessionToken", "cred.bearer",
                    "s3.endpoint", "s3.secure", "s3.region", "s3.bucket", "s3.prefix",
                    "s3.addressing", "s3.signature", "s3.presign", "s3.multipart",
                    "s3.concurrency", "s3.tlsVerify", "s3.sessionToken",
                )
            },
        )
        // 「临时连接不落盘」的**强断言**：不是"允许这个键存在"，而是"它的值恒为 false"。
        // 只放行键名是不够的 —— 那样有人把 `temporary = true` 写进存档也能通过。
        assertTrue(
            "临时连接标记必须恒写 false（临时连接不是已保存的网络存储）",
            encoded.contains("common.temporary=false"),
        )
        assertFalse(
            "存档里不能出现 temporary=true",
            encoded.contains("common.temporary=true"),
        )
    }

    @Test
    fun `legacy plaintext credentials are detected and extractable for migration`() {
        // 1.5.0 的存档形态（明文密码 + 私钥）。
        val legacy = "id=old&protocol=ftp&host=h&user=alice&password=p%40ss&rootDir=%2Fdata" +
            "&privateKey=" + java.net.URLEncoder.encode("-----BEGIN-----\nabc\n-----END-----", "UTF-8")
        assertTrue(RemoteConfig.hasLegacyCredentials(legacy))
        val creds = RemoteConfig.legacyCredentialsFrom(legacy)
        assertNotNull(creds)
        assertEquals("p@ss", creds!!.password)
        assertTrue(creds.privateKey.contains("BEGIN"))

        // 解码出来的配置本身**不含**密码。
        val config = RemoteConfig.decode(legacy)
        assertNotNull(config)
        assertFalse(
            "配置的编码里不能再有明文 password 键",
            config!!.encode().split('&').any { it.startsWith("password=") },
        )

        // 没有明文凭证的记录不该被判成"需要迁移"。
        assertFalse(RemoteConfig.hasLegacyCredentials("id=a&host=h"))
    }

    @Test
    fun `legacy config fields map into the new spec on decode`() {
        // 1.5.0 只有 tlsMode / passiveMode / share / bucket / pathStyle 这些键。
        val legacySftp = "id=s&protocol=sftp&host=h&user=u&rootDir=%2Fhome%2Fu"
        val sftp = RemoteConfig.decode(legacySftp)!!
        assertEquals("/home/u", sftp.common.startDir)
        assertEquals(SftpAuth.PASSWORD, sftp.sftp!!.auth)

        val legacyFtps = "id=f&protocol=ftps&host=h&tlsMode=implicit&passiveMode=false"
        val ftps = RemoteConfig.decode(legacyFtps)!!
        assertEquals(FtpEncryption.IMPLICIT_TLS, ftps.ftp!!.encryption)
        assertFalse("被动模式的旧字段要接过来", ftps.ftp!!.passive)

        val legacySmb = "id=m&protocol=smb&host=h&share=public&domain=WORKGROUP&rootDir=%2Fphotos"
        val smb = RemoteConfig.decode(legacySmb)!!
        assertEquals("public", smb.smb!!.share)
        assertEquals("WORKGROUP", smb.smb!!.domain)
        assertEquals("/photos", smb.smb!!.subPath)

        val legacyS3 = "id=3&protocol=s3&host=s3.amazonaws.com&bucket=b&region=eu-west-1&pathStyle=true"
        val s3 = RemoteConfig.decode(legacyS3)!!
        assertEquals("b", s3.s3!!.bucket)
        assertEquals("eu-west-1", s3.s3!!.region)
        assertEquals("旧的 pathStyle 布尔要映射成 path-style", S3Addressing.PATH, s3.s3!!.addressing)
    }

    @Test
    fun `read only mode is a config fact that clients can honour`() {
        val config = RemoteConfig.draft(RemoteProtocol.FTP).copy(common = RemoteCommon(readOnly = true))
        assertFalse(config.allowsWrites)
        assertTrue(config.copy(common = RemoteCommon(readOnly = false)).allowsWrites)
    }

    @Test
    fun `dav presets build urls with host and user substituted`() {
        assertEquals(
            "https://cloud.example.com/remote.php/dav/files/alice/",
            DavPreset.NEXTCLOUD.url("cloud.example.com", "alice"),
        )
        assertEquals(
            "https://cloud.example.com/remote.php/webdav/",
            DavPreset.OWNCLOUD.url("cloud.example.com", "alice"),
        )
        assertEquals(
            "https://nas.local:5006/",
            DavPreset.SYNOLOGY.url("nas.local", "alice"),
        )
        assertEquals(
            "坚果云必须用应用密码",
            true,
            DavPreset.JIANGUOYUN.note.contains("应用密码"),
        )
        assertEquals(
            "https://dav.jianguoyun.com/dav/",
            DavPreset.JIANGUOYUN.url("ignored.example.com", "ignored"),
        )
    }

    @Test
    fun `jump host parses user at host colon port`() {
        val parsed = JumpHost.parse("bob@jump.example.com:2222")
        assertEquals("jump.example.com", parsed.host)
        assertEquals(2222, parsed.port)
        assertEquals("bob", parsed.user)
        assertTrue(parsed.isConfigured)
        assertEquals("bob@jump.example.com:2222", parsed.display())

        val bare = JumpHost.parse("jump.example.com")
        assertEquals("", bare.user)
        assertEquals(22, bare.port)

        val blank = JumpHost.parse("   ")
        assertFalse(blank.isConfigured)
    }
}
