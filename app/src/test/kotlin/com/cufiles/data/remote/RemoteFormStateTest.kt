package com.cufiles.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [RemoteFormState] 的测试 —— 用户规格表里那些「改一个字段会连带改什么」的规则。
 *
 * 这些规则如果只写在 `@Composable` 里，就只能靠人点着试；而它们恰恰是
 * 最容易在后续重构中被"顺手简化"掉的东西（例如"切加密方式顺手把端口统一成 21"）。
 * 把它们抽成纯逻辑类并钉死，是这一轮能"按规格表交付"的前提。
 */
class RemoteFormStateTest {

    private fun newFtpForm() = RemoteFormState.forNew(RemoteProtocol.FTP, id = "new-1")

    // ─────────────────────── 地址单框 ───────────────────────

    @Test
    fun `typing does not parse until commit`() {
        // 每按一个键就解析会让 `ftp://u` 变成 host=u，字段乱跳、光标被打回。
        val form = newFtpForm()
        form.onAddressChanged("ftp://nas.local:2121/sdcard/")
        assertEquals("输入阶段不改配置", "", form.config.host)
        form.commitAddress()
        assertEquals("nas.local", form.config.host)
        assertEquals(2121, form.config.port)
        assertEquals("/sdcard", form.config.common.startDir)
        // 0.1.23 用户第 8 条：地址栏**不带协议前缀**（只留 地址:端口 + 路径）。
        // 完整 URL 仍由 `config.urlFor()` 提供（请求侧用它），见 RemoteConfig.addressDisplay()。
        assertEquals("提交后地址框应重写成规范形态（不带 scheme）", "nas.local:2121/sdcard", form.addressText)
        assertEquals("请求侧仍然要完整 URL", "ftp://nas.local:2121/sdcard/", form.config.urlFor())
    }

    @Test
    fun `inline password moves from url into credentials`() {
        val form = newFtpForm()
        form.onAddressChanged("ftp://alice:s3cret@nas.local/data")
        form.commitAddress()
        assertEquals("alice", form.config.user)
        assertEquals("s3cret", form.credentials.password)
        assertFalse("密码不能进配置编码", form.config.encode().contains("s3cret"))
    }

    @Test
    fun `apply url sets host and clears stale verify result`() {
        val form = newFtpForm()
        form.onAddressChanged("ftp://a.local/")
        form.commitAddress()
        form.onVerifyOutcome(VerifyOutcome.Success("/"))
        assertNotNull(form.verifyResult)
        form.applyUrl("ftp://b.local/")
        assertEquals("b.local", form.config.host)
        assertNull("换了地址，上一次的验证结论必须过期", form.verifyResult)
    }

    // ─────────────────────── FTP ───────────────────────

    @Test
    fun `changing ftp encryption also changes the port and the displayed url`() {
        val form = newFtpForm()
        form.onAddressChanged("ftp://nas.local/sdcard")
        form.commitAddress()
        assertEquals(21, form.config.port)

        form.changeFtpEncryption(FtpEncryption.IMPLICIT_TLS)
        assertEquals(RemoteProtocol.FTPS, form.config.protocol)
        assertEquals("隐式 FTPS 必须落到 990", 990, form.config.port)
        // 同上：显示不带 scheme，请求 URL 仍带。
        assertEquals("地址框要跟着更新（不带 scheme）", "nas.local:990/sdcard", form.addressText)

        form.changeFtpEncryption(FtpEncryption.EXPLICIT_TLS)
        assertEquals("回到显式 TLS 应是 21", 21, form.config.port)
    }

    @Test
    fun `changing ftp encryption keeps a custom port`() {
        val form = newFtpForm()
        form.setPort(2121)
        form.changeFtpEncryption(FtpEncryption.IMPLICIT_TLS)
        assertEquals("用户自定义端口不能被抹掉", 2121, form.config.port)
    }

    @Test
    fun `anonymous mode fills the anonymous user and clears the password`() {
        val form = newFtpForm()
        form.setUser("alice")
        form.setPassword("secret")
        form.setFtpAnonymous(true)
        assertEquals("anonymous", form.config.user)
        assertEquals("匿名登录不该还带着密码", "", form.credentials.password)
        assertTrue("匿名时不需要用户名密码字段", form.config.ftp!!.anonymous)

        form.setFtpAnonymous(false)
        assertEquals("关掉匿名要清空 anonymous 占位", "", form.config.user)
    }

    @Test
    fun `ftp extras are wired through the state`() {
        val form = newFtpForm()
        form.setFtpEpsv(false)
        form.setFtpPassive(false)
        form.setFtpEncoding(FileNameEncoding.GBK)
        form.setFtpListing(FtpListingStrategy.LIST_ONLY)
        form.setFtpDataChannel(FtpDataChannel.PROT_C)
        form.setFtpKeepAliveSeconds(45)
        form.setFtpAcceptInvalidCert(true)
        form.setFtpCertFingerprint("ab:cd:ef")

        val spec = form.config.ftp!!
        assertFalse(spec.epsv)
        assertFalse(spec.passive)
        assertEquals(FileNameEncoding.GBK, spec.encoding)
        assertEquals(FtpListingStrategy.LIST_ONLY, spec.listing)
        assertEquals(FtpDataChannel.PROT_C, spec.dataChannel)
        assertEquals(45, spec.keepAliveSeconds)
        assertTrue(spec.acceptInvalidCert)
        assertEquals("指纹统一大写", "AB:CD:EF", spec.certFingerprint)
    }

    @Test
    fun `keep alive is clamped`() {
        val form = newFtpForm()
        form.setFtpKeepAliveSeconds(-5)
        assertEquals(0, form.config.ftp!!.keepAliveSeconds)
        form.setFtpKeepAliveSeconds(9999)
        assertEquals(600, form.config.ftp!!.keepAliveSeconds)
    }

    // ─────────────────────── SFTP ───────────────────────

    @Test
    fun `sftp auth mode decides which credentials are required`() {
        val form = RemoteFormState.forNew(RemoteProtocol.SFTP, id = "s1")
        form.setHost("nas.local")
        form.setUser("alice")

        form.setSftpAuth(SftpAuth.PASSWORD)
        assertFalse("没填密码时不能保存", form.canSave)
        form.setPassword("p")
        assertTrue(form.canSave)

        form.changeProtocol(RemoteProtocol.SFTP) // 同协议：no-op
        form.setSftpAuth(SftpAuth.PUBLIC_KEY)
        assertFalse("切成私钥后密码不再算数", form.canSave)
        form.setPrivateKey("-----BEGIN-----")
        assertTrue(form.canSave)
        assertEquals(KeySource.INLINE, form.config.sftp!!.privateKeySource)
    }

    @Test
    fun `pinned host key policy requires a fingerprint`() {
        val form = RemoteFormState.forNew(RemoteProtocol.SFTP, id = "s2")
        form.setHost("h")
        form.setUser("u")
        form.setPassword("p")
        assertTrue(form.canSave)
        form.setHostKeyPolicy(HostKeyPolicy.PINNED)
        assertFalse("策略要求已固定指纹时必须拦住", form.canSave)
        assertTrue(form.missingFields.contains("主机指纹"))
        form.setHostKeySha256("SHA256:abc")
        assertTrue(form.canSave)
    }

    @Test
    fun `start dir defaults to tilde and both forms are preserved`() {
        val form = RemoteFormState.forNew(RemoteProtocol.SFTP, id = "s3")
        assertEquals("SFTP 的起始路径默认是 ~", "~", form.config.common.startDir)
        assertEquals("地址显示不该出现 /~", "/", form.config.normalizedRoot)
        form.setStartDir("/home/alice")
        assertEquals("/home/alice", form.config.common.startDir)
        assertEquals("/home/alice", form.config.normalizedRoot)
    }

    @Test
    fun `jump host is parsed and can reuse the private key`() {
        val form = RemoteFormState.forNew(RemoteProtocol.SFTP, id = "s4")
        form.setJumpHost("bob@jump.example.com:2222")
        val jump = form.config.sftp!!.jump
        assertNotNull(jump)
        assertEquals("jump.example.com", jump!!.host)
        assertEquals("bob", jump.user)
        assertEquals(2222, jump.port)

        form.setJumpUseKey(true)
        assertTrue(form.config.sftp!!.jump!!.useKey)

        form.setJumpHost("   ")
        assertNull("清空输入应当去掉跳板机", form.config.sftp!!.jump)
    }

    @Test
    fun `sftp concurrency is clamped`() {
        val form = RemoteFormState.forNew(RemoteProtocol.SFTP, id = "s5")
        form.setSftpConcurrency(0)
        assertEquals(ProtocolSpec.DEFAULT_SFTP_CONCURRENCY, form.config.sftp!!.channelConcurrency)
        form.setSftpConcurrency(99)
        assertEquals(16, form.config.sftp!!.channelConcurrency)
    }

    // ─────────────────────── SMB ───────────────────────

    @Test
    fun `smb user with domain prefix fills drill down domain`() {
        val form = RemoteFormState.forNew(RemoteProtocol.SMB, id = "m1")
        form.setSmbUser("""WORKGROUP\alice""")
        assertEquals("alice", form.config.user)
        assertEquals("WORKGROUP", form.config.smb!!.drillDownDomain)
        assertEquals("WORKGROUP", form.config.domain)
    }

    @Test
    fun `smb share names are cleaned on input`() {
        val form = RemoteFormState.forNew(RemoteProtocol.SMB, id = "m2")
        form.setSmbShare("bad:name")
        assertEquals("用户在输入框里就能看到清洗结果", "bad_name", form.config.smb!!.share)
    }

    @Test
    fun `guest mode clears credentials and user`() {
        val form = RemoteFormState.forNew(RemoteProtocol.SMB, id = "m3")
        form.setSmbUser("alice")
        form.setPassword("p")
        form.setSmbGuest(true)
        assertEquals("", form.config.user)
        assertEquals("", form.credentials.password)
    }

    @Test
    fun `smb1 blocks saving with a clear reason`() {
        val form = RemoteFormState.forNew(RemoteProtocol.SMB, id = "m4")
        form.setHost("nas.local")
        form.setSmbUser("alice")
        form.setSmbShare("public")
        form.setPassword("p")
        assertTrue(form.canSave)
        form.setSmbDialect(SmbDialect.SMB_1)
        assertFalse(form.canSave)
        assertNotNull(form.unsupportedReason)
        assertNull(form.prepareSave())
        assertTrue(form.saveError!!.contains("SMB1"))
    }

    // ─────────────────────── WebDAV ───────────────────────

    @Test
    fun `dav preset fills the whole url`() {
        val form = RemoteFormState.forNew(RemoteProtocol.WEBDAV, id = "d1")
        form.setHost("cloud.example.com")
        form.setUser("alice")
        form.applyDavPreset(DavPreset.NEXTCLOUD)
        assertEquals("cloud.example.com", form.config.host)
        assertEquals("/remote.php/dav/files/alice", form.config.dav!!.basePath)
        assertTrue(form.config.dav!!.secure)
        assertEquals(443, form.config.effectivePort)
        assertEquals(DavPreset.NEXTCLOUD, form.config.dav!!.preset)
        // 0.1.23 第 8 条：地址栏不带 `https://`。
        assertEquals(
            "cloud.example.com:443/remote.php/dav/files/alice",
            form.addressText,
        )
        assertEquals(
            "https://cloud.example.com:443/remote.php/dav/files/alice/",
            form.config.urlFor(),
        )
    }

    @Test
    fun `dav synology preset carries port 5006`() {
        val form = RemoteFormState.forNew(RemoteProtocol.WEBDAV, id = "d2")
        form.setHost("nas.local")
        form.applyDavPreset(DavPreset.SYNOLOGY)
        assertEquals(5006, form.config.port)
        assertEquals(5006, form.config.effectivePort)
    }

    @Test
    fun `dav chunk threshold converts mb to bytes and zero disables`() {
        val form = RemoteFormState.forNew(RemoteProtocol.WEBDAV, id = "d3")
        form.setDavChunkThresholdMb(100)
        assertEquals(100L * 1024 * 1024, form.config.dav!!.chunkThresholdBytes)
        form.setDavChunkThresholdMb(0)
        assertEquals(0L, form.config.dav!!.chunkThresholdBytes)
    }

    @Test
    fun `dav depth only accepts zero and one`() {
        val form = RemoteFormState.forNew(RemoteProtocol.WEBDAV, id = "d4")
        form.setDavDepth(5)
        assertEquals(1, form.config.dav!!.depth)
        form.setDavDepth(0)
        assertEquals(0, form.config.dav!!.depth)
    }

    @Test
    fun `dav anonymous is allowed`() {
        val form = RemoteFormState.forNew(RemoteProtocol.WEBDAV, id = "d5")
        form.setHost("dav.example.com")
        assertTrue("公开只读目录不该被必填拦住", form.canSave)
    }

    // ─────────────────────── S3 ───────────────────────

    @Test
    fun `s3 endpoint is parsed from a full url`() {
        val form = RemoteFormState.forNew(RemoteProtocol.S3, id = "3a")
        form.setS3EndpointValue("http://192.168.0.1:9000")
        assertEquals("192.168.0.1", form.config.host)
        assertEquals(9000, form.config.port)
        assertFalse("MinIO 一般没有 TLS", form.config.s3!!.secureEndpoint)
        assertEquals("http", form.config.scheme)
        assertEquals(
            S3Addressing.PATH,
            form.config.s3!!.addressing.resolve(form.config.host),
        )
    }

    @Test
    fun `s3 requires bucket access key and secret`() {
        val form = RemoteFormState.forNew(RemoteProtocol.S3, id = "3b")
        form.setS3EndpointValue("https://s3.amazonaws.com")
        assertFalse(form.canSave)
        form.setAccessKey("AKIA")
        form.setS3Bucket("my-bucket")
        assertFalse("Secret 还没填", form.canSave)
        form.setSecretKey("s")
        assertTrue(form.canSave)
    }

    @Test
    fun `s3 session token enables an extra required field`() {
        val form = RemoteFormState.forNew(RemoteProtocol.S3, id = "3c")
        form.setS3EndpointValue("https://s3.amazonaws.com")
        form.setAccessKey("AKIA")
        form.setS3Bucket("b")
        form.setSecretKey("s")
        form.setS3SessionTokenEnabled(true)
        assertFalse("临时凭证缺少 Session Token 时应在保存前提示", form.canSave)
        assertTrue("Session Token" in form.missingFields)
        form.setSessionToken("sts-token")
        assertTrue(form.canSave)
        assertEquals("sts-token", form.credentials.sessionToken)
    }

    @Test
    fun `s3 sig v2 blocks saving`() {
        val form = RemoteFormState.forNew(RemoteProtocol.S3, id = "3d")
        form.setS3EndpointValue("https://s3.amazonaws.com")
        form.setAccessKey("AKIA")
        form.setS3Bucket("b")
        form.setSecretKey("s")
        form.setS3Signature(S3Signature.V2)
        assertFalse(form.canSave)
        assertNull(form.prepareSave())
    }

    // ─────────────────────── 跨协议 ───────────────────────

    @Test
    fun `changing protocol rebuilds the spec and clears credentials`() {
        val form = newFtpForm()
        form.setHost("nas.local")
        form.setPassword("ftp-pass")
        form.changeProtocol(RemoteProtocol.SFTP)
        assertEquals(RemoteProtocol.SFTP, form.config.protocol)
        assertEquals("公共字段要保住", "nas.local", form.config.host)
        assertNull("旧协议的 spec 不能残留", form.config.ftp)
        assertNotNull(form.config.sftp)
        assertEquals("换协议 = 换凭证语义", "", form.credentials.password)
        assertEquals(22, form.config.port)
    }

    @Test
    fun `color key falls back for unknown values`() {
        val form = newFtpForm()
        form.setColorKey("purple")
        assertEquals("purple", form.config.common.colorKey)
        form.setColorKey("neon-pink")
        assertEquals(RemoteCommon.DEFAULT_COLOR_KEY, form.config.common.colorKey)
    }

    @Test
    fun `last visited path can be adopted`() {
        val form = RemoteFormState(
            initial = RemoteConfig.draft(RemoteProtocol.FTP, id = "l1"),
            isNew = false,
            lastVisitedPath = "/Photos/2024",
        )
        form.adoptLastVisitedPath()
        assertEquals("/Photos/2024", form.config.common.startDir)
    }

    @Test
    fun `save error names the missing fields in chinese`() {
        val form = newFtpForm()
        assertNull(form.prepareSave())
        assertTrue("必须说清缺什么：${form.saveError}", form.saveError!!.contains("主机"))
    }

    @Test
    fun `prepare save merges freshly typed credentials into the state`() {
        val form = RemoteFormState.forNew(RemoteProtocol.SFTP, id = "p1")
        form.setHost("h")
        form.setUser("u")
        form.setPassword("typed")
        val prepared = form.prepareSave()
        assertNotNull(prepared)
        assertTrue(
            "本次新填的密码要算进必填校验（否则会误判「缺密码」）",
            prepared!!.credentialState.hasPassword,
        )
    }

    // ─────────────────────── 指纹核对（规格表：自签要显示指纹 / TOFU 要弹 SHA256） ───────────────────────

    @Test
    fun `observed fingerprint is not pinned until the user confirms`() {
        val form = RemoteFormState.forNew(RemoteProtocol.FTPS, id = "fp1")
        form.setHost("nas.local")
        form.changeFtpEncryption(FtpEncryption.EXPLICIT_TLS)
        form.setFtpAcceptInvalidCert(true)
        form.onVerifyOutcome(VerifyOutcome.Success("/", "AB:CD:EF"))

        assertEquals("验证成功后要留住观察到的指纹", "AB:CD:EF", form.observedFingerprint)
        assertFalse("不能自动固定（静默信任 = 关掉中间人检测）", form.pinnedFingerprint())
        assertEquals("", form.config.ftp!!.certFingerprint)

        form.pinObservedFingerprint()
        assertEquals("AB:CD:EF", form.config.ftp!!.certFingerprint)
        assertTrue(form.pinnedFingerprint())

        form.dismissObservedFingerprint()
        assertNull(form.observedFingerprint)
    }

    @Test
    fun `sftp fingerprint pins into host key field`() {
        val form = RemoteFormState.forNew(RemoteProtocol.SFTP, id = "fp2")
        form.setHost("h")
        form.setUser("u")
        form.setPassword("p")
        form.onVerifyOutcome(VerifyOutcome.Success("/home/u", "SHA256:xyz"))
        assertEquals("SHA256:xyz", form.observedFingerprint)
        form.pinObservedFingerprint()
        assertEquals("SHA256:xyz", form.config.sftp!!.hostKeySha256)
        assertTrue("固定后就不再提示", form.pinnedFingerprint())
    }

    @Test
    fun `failed verification does not record a fingerprint`() {
        val form = RemoteFormState.forNew(RemoteProtocol.SFTP, id = "fp3")
        form.onVerifyOutcome(VerifyOutcome.Failure("认证失败"))
        assertNull(form.observedFingerprint)
    }

    @Test
    fun `verify outcome clears the verifying flag`() {
        val form = RemoteFormState.forNew(RemoteProtocol.FTP, id = "v1")
        form.markVerifying(true)
        assertTrue(form.verifying)
        form.onVerifyOutcome(VerifyOutcome.Success("/"))
        assertFalse(form.verifying)
    }

    @Test
    fun `advanced panel and password visibility toggle`() {
        val form = newFtpForm()
        assertFalse(form.advancedExpanded)
        form.toggleAdvanced()
        assertTrue(form.advancedExpanded)
        assertFalse(form.passwordVisible)
        form.togglePasswordVisible()
        assertTrue(form.passwordVisible)
    }

    @Test
    fun `timeout and concurrency are clamped through the form`() {
        val form = newFtpForm()
        form.setConnectTimeoutSeconds(0)
        assertEquals(RemoteConfig.DEFAULT_CONNECT_TIMEOUT_MS, form.config.common.connectTimeoutMs)
        form.setConnectTimeoutSeconds(9999)
        assertEquals(RemoteConfig.MAX_CONNECT_TIMEOUT_MS, form.config.common.connectTimeoutMs)
        form.setConcurrency(99)
        assertEquals(32, form.config.common.concurrency)
    }

    @Test
    fun `proxy can be configured and cleared`() {
        val form = newFtpForm()
        form.setProxy(ProxyType.SOCKS5, "proxy.local", 1080)
        assertEquals(ProxyType.SOCKS5, form.config.common.proxy.type)
        assertTrue(form.config.common.proxy.isConfigured)
        form.setProxy(ProxyType.NONE)
        assertFalse(form.config.common.proxy.isConfigured)
    }
}
