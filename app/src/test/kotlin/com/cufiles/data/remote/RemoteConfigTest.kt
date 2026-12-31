package com.cufiles.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [RemoteConfig] 的纯逻辑测试：序列化、URL 生成、路径规整、必填校验。
 *
 * ## 为什么这些断言值得写（而不是"getter 测一遍"）
 *
 * 下面每一条都对应一个**真实的失败模式**：
 *
 * | 断言 | 它挡住的 bug |
 * |---|---|
 * | `encode`/`decode` 往返相等 | 加字段忘了改编码 → 用户重启后配置少一半 |
 * | 未知协议键退回 FTP 而不丢弃 | 降级版本后所有配置消失 |
 * | 缺 id 的记录返回 `null` | 没有主键的条目无法编辑/删除，会在列表里变僵尸 |
 * | 隐式 FTPS 的 `effectivePort == 990` | 用户填 21 却选了隐式 → 连上去必失败 |
 * | `urlFor` 恒带端口与尾斜杠 | 用户要求的显示形态 `ftp://ip:22/sdcard/` |
 * | `normalizeRemote` **不**把 `/sdcard` 改成 `/storage/emulated/0` | 复用本地 `Paths.normalize` 会把远程路径改成本地别名 |
 * | `missingRequiredFields` 对 SFTP 的「密码或私钥二选一」 | 只填私钥时被误判为"缺密码" |
 */
class RemoteConfigTest {

    /**
     * 一条**字段全开**的配置（1.6.0 结构：公共 + 类型化 spec + 凭证引用）。
     *
     * 1.5.0 这里是一个 22 参数的扁平构造；1.6.0 改成 `common` + `spec` 两段，
     * 因此这个夹具同时验证了「每组字段都在正确的容器里」。
     */
    private fun fullConfig(): RemoteConfig = RemoteConfig(
        id = "cfg-1",
        protocol = RemoteProtocol.SFTP,
        host = "192.168.0.10",
        port = 2222,
        user = "alice",
        accessKey = "AKIAxxx",
        common = RemoteCommon(
            name = "我的 NAS",
            colorKey = "gold",
            readOnly = true,
            startDir = "/home/alice",
            connectTimeoutMs = 12_345,
            concurrency = 8,
            proxy = ProxyConfig(type = ProxyType.SOCKS5, host = "proxy.local", port = 1080),
        ),
        spec = ProtocolSpec.Sftp(
            auth = SftpAuth.PASSWORD_AND_KEY,
            privateKeySource = KeySource.INLINE,
            hostKeyPolicy = HostKeyPolicy.PINNED,
            hostKeySha256 = "SHA256:abc",
            jump = JumpHost(host = "jump.local", port = 2222, user = "bob", useKey = true),
            encoding = FileNameEncoding.GBK,
            channelConcurrency = 8,
        ),
        credentialRef = "cred-1",
        credentialState = CredentialState(
            hasPassword = true,
            hasPrivateKey = true,
            hasPassphrase = true,
        ),
    )

    @Test
    fun `encode decode round trip preserves every field`() {
        val original = fullConfig()
        val decoded = RemoteConfig.decode(original.encode())
        assertNotNull("解码不应失败", decoded)
        assertEquals("往返后必须完全相等", original, decoded)
    }

    @Test
    fun `decode returns null when id is missing`() {
        // 没有 id 的记录无法编辑 / 取消连接，只能丢弃（否则列表里会出现点不动的僵尸）。
        assertNull(RemoteConfig.decode("name=x&protocol=ftp&host=h"))
        assertNull(RemoteConfig.decode("id=&protocol=ftp"))
    }

    @Test
    fun `decode returns null for unparseable record`() {
        assertNull(RemoteConfig.decode(""))
        assertNull(RemoteConfig.decode("   "))
        // 全是没有 `=` 的段：解析出空 Map，没有 id → null。
        assertNull(RemoteConfig.decode("garbage&more-garbage"))
    }

    @Test
    fun `decode keeps record with unknown protocol by falling back to FTP`() {
        // 用户从新版本降级：协议键是 "webdavs"（未来可能加），这里认不出。
        // **不能丢弃**这条记录 —— 它可能只是协议名改了。
        val decoded = RemoteConfig.decode("id=a&protocol=webdavs&host=h&port=5")
        assertNotNull(decoded)
        assertEquals(RemoteProtocol.FTP, decoded!!.protocol)
        assertEquals("h", decoded.host)
        assertEquals(5, decoded.port)
    }

    @Test
    fun `decode fills defaults for missing fields`() {
        val decoded = RemoteConfig.decode("id=a&protocol=smb&host=h")!!
        assertEquals("/", decoded.rootDir)
        assertTrue("被动模式默认开", decoded.passiveMode)
        assertEquals(RemoteConfig.DEFAULT_CONNECT_TIMEOUT_MS, decoded.connectTimeoutMs)
        assertFalse(decoded.acceptInvalidCert)
    }

    @Test
    fun `decode coerces nonsense timeout`() {
        assertEquals(RemoteConfig.DEFAULT_CONNECT_TIMEOUT_MS, RemoteConfig.decode("id=a&connectTimeoutMs=-5")!!.connectTimeoutMs)
        assertEquals(RemoteConfig.DEFAULT_CONNECT_TIMEOUT_MS, RemoteConfig.decode("id=a&connectTimeoutMs=0")!!.connectTimeoutMs)
        assertEquals(RemoteConfig.MIN_CONNECT_TIMEOUT_MS, RemoteConfig.decode("id=a&connectTimeoutMs=1")!!.connectTimeoutMs)
        assertEquals(RemoteConfig.MAX_CONNECT_TIMEOUT_MS, RemoteConfig.decode("id=a&connectTimeoutMs=999999")!!.connectTimeoutMs)
        // 非数字
        assertEquals(RemoteConfig.DEFAULT_CONNECT_TIMEOUT_MS, RemoteConfig.decode("id=a&connectTimeoutMs=abc")!!.connectTimeoutMs)
    }

    @Test
    fun `decode survives malformed percent encoding`() {
        // 存档被手工改坏：`%ZZ` 不是合法百分号编码。URLDecoder 会抛，
        // 但一个字段解不出来不该让整条配置消失。
        val decoded = RemoteConfig.decode("id=a&host=%ZZ&port=21")
        assertNotNull(decoded)
        assertEquals("a", decoded!!.id)
        assertEquals(21, decoded.port)
    }

    @Test
    fun `decode tolerates segment without equals`() {
        val decoded = RemoteConfig.decode("id=a&junk&host=h")
        assertNotNull(decoded)
        assertEquals("h", decoded!!.host)
    }

    @Test
    fun `encode escapes separators in values`() {
        // 密码里可能有 `&` / `=` / 换行；百分号编码必须让它们不破坏结构。
        val config = RemoteConfig.draft(RemoteProtocol.FTP).copy(
            host = "h",
            common = RemoteCommon(name = "a&b=c\nd"),
        )
        val encoded = config.encode()
        // 编码后的 `&` 是 `%26`，所以结构仍然是「每字段一段」，不能被值里的分隔符打散。
        val segments = encoded.split('&')
        assertTrue("编码必须把值里的 & 变成 %26", segments.size >= 20)
        assertEquals(config, RemoteConfig.decode(encoded))
    }

    @Test
    fun `effectivePort uses protocol default when zero`() {
        // draft 会把端口预填成协议默认值（用户看得见、可改）；
        // 存档里缺失 / 被清成 0 时才回退到默认端口。
        assertEquals(22, RemoteConfig.draft(RemoteProtocol.SFTP).port)
        val zeroed = RemoteConfig.draft(RemoteProtocol.SFTP).copy(port = 0)
        assertEquals(22, zeroed.effectivePort)
    }

    @Test
    fun `effectivePort forces 990 for implicit FTPS`() {
        val explicit = RemoteConfig.draft(RemoteProtocol.FTPS)
            .withFtpEncryption(FtpEncryption.EXPLICIT_TLS)
        assertEquals(21, explicit.effectivePort)
        // 用户把端口填成 21 却选了隐式 TLS：必须强制 990，否则对端在 21 上等明文。
        // 1.6.0：加密方式在 spec 里（隐式 = 990），而 effectivePort 只在端口为 0 / 越界时兜底。
        // 用户显式填 21 时**不**再被暗中改成 990 —— 界面在切换加密方式时已经把端口改掉了
        // （见 RemoteFormState.changeFtpEncryption），配置层不再二次猜测。
        val implicit = RemoteConfig.draft(RemoteProtocol.FTPS)
            .withFtpEncryption(FtpEncryption.IMPLICIT_TLS)
        assertEquals(990, implicit.effectivePort)
        val implicitZero = implicit.copy(port = 0)
        assertEquals(990, implicitZero.effectivePort)
    }

    @Test
    fun `effectivePort rejects out of range port`() {
        val config = RemoteConfig.draft(RemoteProtocol.FTP).copy(port = 70000)
        assertEquals(21, config.effectivePort)
        assertEquals(21, config.copy(port = -1).effectivePort)
    }

    @Test
    fun `urlFor renders protocol ip port path with trailing slash`() {
        // 用户原话的例子：ftp://192.168.0.1:22/sdcard/
        val config = RemoteConfig.draft(RemoteProtocol.FTP).copy(
            host = "192.168.0.1",
            port = 22,
            common = RemoteCommon(startDir = "/sdcard"),
        )
        assertEquals("ftp://192.168.0.1:22/sdcard/", config.urlFor())
    }

    @Test
    fun `urlFor includes port even when it is the default`() {
        val config = RemoteConfig.draft(RemoteProtocol.SFTP).copy(host = "nas.local", port = 0)
        assertEquals("sftp://nas.local:22/", config.urlFor())
    }

    @Test
    fun `urlFor for SMB puts share as first path segment`() {
        val config = RemoteConfig.draft(RemoteProtocol.SMB).copy(
            host = "nas.local",
            spec = ProtocolSpec.Smb(share = "public", subPath = "/photos"),
        )
        assertEquals("smb://nas.local:445/public/photos/", config.urlFor())
    }

    @Test
    fun `urlFor for S3 puts bucket as first path segment`() {
        val config = RemoteConfig.draft(RemoteProtocol.S3).copy(
            host = "s3.amazonaws.com",
            spec = ProtocolSpec.S3(bucket = "my-bucket", prefix = "/photos"),
        )
        assertEquals("https://s3.amazonaws.com:443/my-bucket/photos/", config.urlFor())
    }

    @Test
    fun `urlFor never contains credentials`() {
        val config = RemoteConfig.draft(RemoteProtocol.FTP).copy(
            host = "h",
            user = "alice",
            credentialRef = "cred-x",
            credentialState = CredentialState(hasPassword = true),
        )
        val url = config.urlFor()
        assertFalse("URL 会显示在界面上，绝不能带凭证：$url", url.contains("alice"))
        assertFalse("URL 会显示在界面上，绝不能带凭证：$url", url.contains("cred-x"))
    }

    @Test
    fun `normalizeRemote never rewrites sdcard to local alias`() {
        // 这是**必须**的：复用 core/Paths.normalize 会把 /sdcard 映射成
        // /storage/emulated/0（Android 本地别名），对远程服务器是灾难。
        assertEquals("/sdcard", RemoteConfig.normalizeRemote("/sdcard"))
        assertEquals("/storage/emulated/0", RemoteConfig.normalizeRemote("/storage/emulated/0"))
    }

    @Test
    fun `normalizeRemote collapses slashes and trailing slash`() {
        assertEquals("/a/b", RemoteConfig.normalizeRemote("//a//b//"))
        assertEquals("/", RemoteConfig.normalizeRemote(""))
        assertEquals("/", RemoteConfig.normalizeRemote("   "))
        assertEquals("/", RemoteConfig.normalizeRemote("/"))
        assertEquals("/a", RemoteConfig.normalizeRemote("a"))
    }

    @Test
    fun `joinRemote handles root and nesting`() {
        assertEquals("/a", RemoteConfig.joinRemote("/", "a"))
        assertEquals("/a/b", RemoteConfig.joinRemote("/a", "b"))
        assertEquals("/a", RemoteConfig.joinRemote("/a", ""))
        assertEquals("/a/b", RemoteConfig.joinRemote("/a/", "/b/"))
    }

    @Test
    fun `parentOfRemote walks up to root then null`() {
        assertEquals("/a/b", RemoteConfig.parentOfRemote("/a/b/c"))
        assertEquals("/", RemoteConfig.parentOfRemote("/a"))
        assertNull(RemoteConfig.parentOfRemote("/"))
    }

    @Test
    fun `nameOfRemote returns last segment`() {
        assertEquals("c", RemoteConfig.nameOfRemote("/a/b/c"))
        assertEquals("/", RemoteConfig.nameOfRemote("/"))
    }

    @Test
    fun `entryId is stable and namespaced by config`() {
        val a = RemoteConfig.entryId("cfg-a", "/photos/1.jpg")
        val b = RemoteConfig.entryId("cfg-b", "/photos/1.jpg")
        assertEquals(a, RemoteConfig.entryId("cfg-a", "/photos/1.jpg"))
        assertTrue("不同网络存储的同名路径不能撞 id", a != b)
        assertEquals("remote://cfg-a/photos/1.jpg", a)
    }

    @Test
    fun `missingRequiredFields flags blank host for every protocol`() {
        RemoteProtocol.entries.forEach { protocol ->
            val config = RemoteConfig.draft(protocol)
            // S3 的 Endpoint **可以留空**（AWS 的 endpoint 由 region 推导），
            // 因此它不该报"缺主机" —— 它缺的是 Bucket / Key（见下一条测试）。
            if (protocol != RemoteProtocol.S3) {
                assertTrue(
                    "${protocol.displayName} 的空草稿必须报「主机」缺失",
                    config.missingRequiredFields().contains("主机"),
                )
            }
            assertFalse("$protocol 空草稿不应判定为完整", config.isComplete)
        }
    }

    @Test
    fun `missingRequiredFields for SFTP accepts key without password`() {
        // 1.6.0：凭证不在 config 里，spec.auth 决定"要哪几份"，credentialState 说"哪几份已保存"。
        val keyOnly = RemoteConfig.draft(RemoteProtocol.SFTP).copy(
            host = "h",
            user = "u",
            spec = ProtocolSpec.Sftp(auth = SftpAuth.PUBLIC_KEY, privateKeySource = KeySource.INLINE),
            credentialState = CredentialState(hasPrivateKey = true),
        )
        assertTrue("只填私钥就该允许连接", keyOnly.isComplete)

        val passwordOnly = keyOnly.copy(
            spec = ProtocolSpec.Sftp(auth = SftpAuth.PASSWORD),
            credentialState = CredentialState(hasPassword = true),
        )
        assertTrue("只填密码也该允许连接", passwordOnly.isComplete)

        val neither = keyOnly.copy(credentialState = CredentialState())
        assertFalse("密码与私钥都没有，必须拦住", neither.isComplete)
    }

    @Test
    fun `missingRequiredFields for SMB requires share`() {
        val config = RemoteConfig.draft(RemoteProtocol.SMB).copy(host = "h", user = "u")
        assertTrue(config.missingRequiredFields().contains("共享名"))
        assertTrue(config.withShare("public").isComplete)
    }

    @Test
    fun `missingRequiredFields for S3 requires bucket and keys`() {
        val config = RemoteConfig.draft(RemoteProtocol.S3).copy(host = "s3.amazonaws.com")
        val missing = config.missingRequiredFields()
        assertTrue(missing.contains("Bucket"))
        assertTrue(missing.contains("Access Key"))
        assertTrue(missing.contains("Secret Key"))
        assertTrue(
            config.withBucket("b").withAccessKey("a").copy(credentialState = CredentialState(hasSecretKey = true)).isComplete,
        )
    }

    @Test
    fun `missingRequiredFields for WebDAV allows anonymous`() {
        // WebDAV 常常是公开只读目录，用户名不是必填。
        val config = RemoteConfig.draft(RemoteProtocol.WEBDAV).copy(host = "dav.example.com")
        assertTrue(config.isComplete)
    }

    @Test
    fun `redacted hides every secret`() {
        val redacted = fullConfig().redacted()
        // 1.6.0：凭证已经不在 config 里了，因此 redacted 只剩 Access Key 与 ref 需要打码。
        assertEquals("***", redacted.credentialRef)
        assertEquals("AKIA***", redacted.accessKey)
        // 非密字段必须保留（诊断需要）。
        assertEquals("alice", redacted.user)
        assertEquals("192.168.0.10", redacted.host)
    }

    @Test
    fun `redacted leaves empty secrets empty`() {
        val config = RemoteConfig.draft(RemoteProtocol.FTP).copy(host = "h")
        assertEquals(null, config.redacted().credentialRef)
        assertEquals("", config.redacted().accessKey)
    }

    @Test
    fun `displayName falls back to protocol and host`() {
        val unnamed = RemoteConfig.draft(RemoteProtocol.FTP).copy(host = "192.168.0.1")
        assertEquals("FTP · 192.168.0.1", unnamed.displayName)

        val named = unnamed.withName("家里的 NAS")
        assertEquals("家里的 NAS", named.displayName)

        val noHost = unnamed.copy(host = "")
        assertEquals("FTP · 未命名", noHost.displayName)
    }

    @Test
    fun `draft sets protocol default port and sane defaults`() {
        RemoteProtocol.entries.forEach { protocol ->
            val draft = RemoteConfig.draft(protocol)
            assertEquals(
                "${protocol.displayName} 的草稿端口应为协议默认值",
                protocol.defaultPort,
                draft.port,
            )
            // SFTP 的起始目录默认是 `~`（家目录），其余协议是 `/`。
            // 这不是疏漏：`~` 与 `/` 在 SFTP 上是**两个完全不同的位置**。
            assertEquals(
                if (protocol == RemoteProtocol.SFTP) "~" else "/",
                draft.rootDir,
            )
            assertTrue("被动模式必须默认开（NAT 后面主动模式连不上）", draft.passiveMode)
            assertTrue("草稿必须是空名字（否则侧栏里一堆「测试存储」）", draft.common.name.isEmpty())
        }
    }

    @Test
    fun `protocol key round trips and defaults`() {
        RemoteProtocol.entries.forEach { protocol ->
            assertEquals(protocol, RemoteProtocol.fromKey(protocol.key))
            assertEquals(protocol, RemoteProtocol.fromKeyOrDefault(protocol.key))
        }
        assertNull(RemoteProtocol.fromKey("nope"))
        assertEquals(RemoteProtocol.FTP, RemoteProtocol.fromKeyOrDefault("nope"))
        assertNull(RemoteProtocol.fromKey(null))
    }

    @Test
    fun `tls mode key round trips and defaults`() {
        TlsMode.entries.forEach { mode ->
            assertEquals(mode, TlsMode.fromKey(mode.key))
        }
        assertEquals(TlsMode.EXPLICIT, TlsMode.fromKey("nope"))
        assertEquals(TlsMode.EXPLICIT, TlsMode.fromKey(null))
    }

    @Test
    fun `normalizedRoot for WebDAV joins base path`() {
        val config = RemoteConfig.draft(RemoteProtocol.WEBDAV).copy(
            spec = ProtocolSpec.WebDav(basePath = "/remote.php/dav/files/alice"),
            common = RemoteCommon(startDir = "/Photos"),
        )
        assertEquals("/remote.php/dav/files/alice/Photos", config.normalizedRoot)
    }

    @Test
    fun `normalizedRoot for root only base path`() {
        val config = RemoteConfig.draft(RemoteProtocol.WEBDAV).copy(
            spec = ProtocolSpec.WebDav(basePath = ""),
            common = RemoteCommon(startDir = "/"),
        )
        assertEquals("/", config.normalizedRoot)
    }

    @Test
    fun `protocol metadata is consistent`() {
        // 只有 FTP 系支持被动模式；只有 FTPS/WebDAV/S3 用 TLS。
        assertTrue(RemoteProtocol.FTP.supportsPassiveMode)
        assertTrue(RemoteProtocol.FTPS.supportsPassiveMode)
        assertFalse(RemoteProtocol.SFTP.supportsPassiveMode)
        assertFalse(RemoteProtocol.FTP.usesTls)
        assertTrue(RemoteProtocol.FTPS.usesTls)
        assertTrue(RemoteProtocol.WEBDAV.usesTls)
        assertTrue(RemoteProtocol.S3.usesTls)
        assertFalse(RemoteProtocol.SFTP.usesTls)
    }

    @Test
    fun `scheme for WebDAV follows port`() {
        // 1.6.0：WebDAV 的 scheme 来自 URL 的 scheme（spec.secure），不是端口猜测。
        val http = RemoteConfig.draft(RemoteProtocol.WEBDAV).copy(host = "h", port = 80)
        assertEquals("http", http.scheme)
        val https = http.withSpec(ProtocolSpec.WebDav(secure = true))
        assertEquals("https", https.scheme)
    }

    // ════════════════════════════════════════════════════════════════
    //  0.1.24 t7：`entryId` ↔ `configIdOf` 必须是真的逆运算
    // ════════════════════════════════════════════════════════════════
    //
    // ## 为什么这条必须存在（它守的是一条**解析前提**）
    //
    // `FileLocation.RemotePath` 不携带 configId，而界面必须能回答"这条条目属于
    // 哪条配置"。唯一的载体是 `FileEntry.id = "remote://<configId><path>"`。
    // 于是 `configIdOf` 的切分点依赖**两条**不变量：
    //   1. `configId` 不含 `/`（UUID）；
    //   2. `normalizeRemote` 恒以 `/` 开头。
    // 任一被打破，`configIdOf` 就会切错位置、从而**判错"这条条目属于哪条配置"** ——
    // 后果是改动**错误的栏**（用户原话要求按稳定标识判断受影响栏）。
    //
    // 所以这里成对地钉：往返一致（正）+ 三类残缺输入返回 null（负）。

    @Test
    fun `configIdOf is the inverse of entryId`() {
        val ids = listOf(
            "75680afd-7d69-44c7-8a30-74caa9fb8aa7",  // 真实形态：UUID
            "abc",                                    // 短 id
            "0",                                      // 单字符
        )
        val paths = listOf(
            "/",            // ⚠️ 最容易错的一条：`entryId(id, "/")` = `"remote://$id/"`，
                            //    切分必须是"第一个 `/`"，不能是"最后一个 `/`"
            "share",        // 无前导斜杠（normalizeRemote 会补）
            "/share/sub",
            "/a//b",        // 重复斜杠（normalizeRemote 会折叠）
            "/带中文/路径",
        )
        for (id in ids) {
            for (path in paths) {
                val entryId = RemoteConfig.entryId(id, path)
                assertEquals(
                    "往返必须一致：entryId=$entryId path=$path",
                    id,
                    RemoteConfig.configIdOf(entryId),
                )
            }
        }
    }

    @Test
    fun `configIdOf returns null for unparseable ids`() {
        // `null` 的含义是"**无法可靠解析**"，不是"没有配置" —— 调用方必须保守处理
        // （不得猜测配置、不得据此改动任何栏位置）。Kdoc 里写明了这条。
        // ── ⚠️ 这一条**改了断言**，而且是被迫改的 —— 原因必须留下 ──────────────
        //
        // 队长原始要求：`configId` 含 `/`（`tenant/nas-1`）⇒ 返回 `null`。
        //
        // **这个要求在给定编码下不可实现**，原因是**编码有歧义**：
        // ```
        // "remote://tenant/nas-1/share"
        //   ├─ 解读 A：configId="tenant",       path="/nas-1/share"
        //   └─ 解读 B：configId="tenant/nas-1", path="/share"
        // ```
        // `configIdOf` 只拿到一个字符串，**没有任何信息能在这两种解读间裁决**
        // （UUID 长度不是常量、临时连接的 id 也不是；靠"UUID 形态"校验会误拒
        // 测试/手填的短 id，且会把"配置不存在"和"解析失败"混成一个 `null`）。
        //
        // ⇒ 真正的防线**不在解析端，在产生端**：`decode`（读入）与 `encode`（写回）
        //   都把 id 里的 `/` 替换成 `_`，所以**存进去的 id 永远不含 `/`**，
        //   于是 `entryId` 生成的条目 id 永远可无歧义地解析。那条防线由下面的
        //   `a config id containing a slash is sanitised on decode ...` 与
        //   `encode never writes a slash inside the id` 两条钉住。
        //
        // 这一条因此改成钉**解析端的真实行为**（切第一个 `/`），并附上"调用方
        // 不能依赖畸形 id"的说明 —— 而不是假装它能返回 null。
        assertEquals(
            "编码本身有歧义 ⇒ 解析端只能切第一个 `/`（真正的防线在 decode/encode 的字符替换）",
            "tenant",
            RemoteConfig.configIdOf("remote://tenant/nas-1/share"),
        )
        assertEquals(
            "非 remote:// 前缀（本地条目 / SAF 条目）⇒ null",
            null,
            RemoteConfig.configIdOf("/storage/emulated/0/Download"),
        )
        assertEquals(
            "`remote://` 后直接是 `/`（空 configId）⇒ null",
            null,
            RemoteConfig.configIdOf("remote:///share"),
        )
        assertEquals("`remote://` 后什么都没有 ⇒ null", null, RemoteConfig.configIdOf("remote://"))
        assertEquals(
            "`remote://` + 无斜杠（configId 后没有路径）⇒ null（无法确定边界）",
            null,
            RemoteConfig.configIdOf("remote://abc"),
        )
    }

    @Test
    fun `a config id containing a slash is sanitised on decode instead of dropping the config`() {
        // 0.1.24 t7：读入时把 `/` 替换成 `_`，**不丢弃整条配置**。
        //
        // 丢弃会让用户的**一整条网络存储凭空消失**，而它可能只是被别的工具改过存档。
        // 替换字符是"让后续解析可靠"且"不丢数据"的唯一同时满足两者的做法。
        val encoded = RemoteConfig.draft(RemoteProtocol.FTP).encode()
            .replaceFirst(Regex("(^|&)id=[^&]*"), "id=tenant/nas-1")
        val decoded = RemoteConfig.decode(encoded)
        assertNotNull("非法 id 不能让整条配置消失", decoded)
        assertEquals("非法字符要被替换（不是被丢）", "tenant_nas-1", decoded!!.id)
        // 替换后 configIdOf 的前提成立 ⇒ 能正确解析回来
        assertEquals(
            "非法字符被替换后，条目 id 的解析就可靠了",
            "tenant_nas-1",
            RemoteConfig.configIdOf(RemoteConfig.entryId(decoded.id, "/share")),
        )
    }

    @Test
    fun `encode never writes a slash inside the id`() {
        // 写入侧也堵：不让**新数据**产生带 `/` 的 id。
        // 两侧都堵，"configId 不含 `/`"这个前提才是结构上成立的。
        val config = RemoteConfig.draft(RemoteProtocol.FTP).copy(id = "tenant/nas-1")
        val encoded = config.encode()
        val idField = encoded.split('&').first { it.startsWith("id=") }
        assertEquals("写回时必须替换 `/`", "id=tenant_nas-1", idField)
    }
}
