package com.cufiles.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「测试」悬窗背后的步骤表与报告（用户规格第 1 行）。
 *
 * 用户原话：*「所有添加界面统一都带测试（用当前填充数据测试访问，**点击后弹出悬窗显示
 * 测试信息**，**测试完成后悬窗显示结果不自动关闭**），取消，保存按钮…」*
 *
 * 三条要求里，"显示测试信息"与"不自动关闭"看着像 UI 细节，其实都有**数据层判据**：
 *
 * - 「不自动关闭」= [RemoteProbe.Report] 是**终态对象**，没有任何"完成即消失"的语义
 *   （`finished()` 只打时间戳，不清内容）—— 这条在 [RemoteFormState] 侧钉住；
 * - 「显示测试信息」= 步骤表按协议不同（S3 没有"登录"、SMB 没有"列根目录"），
 *   而悬窗是**照着这张表画的**。表错了，界面就会画出不存在的一步。
 */
class RemoteProbeTest {

    @Test
    fun `plan is protocol specific and keeps the three common steps first`() {
        RemoteProtocol.entries.forEach { protocol ->
            val plan = RemoteProbe.plan(protocol)
            assertEquals("每个协议前三步固定：${plan.take(3)}", listOf("检查网络", "解析主机", "建立连接"), plan.take(3))
            assertTrue("$protocol 至少要有 5 步（否则看不出卡在哪一层）", plan.size >= 5)
            assertEquals("步骤名不能重复（悬窗用下标当 key）", plan.size, plan.distinct().size)
        }
    }

    @Test
    fun `plan differences reflect what each protocol really does`() {
        assertTrue("SMB 要协商版本", RemoteProbe.plan(RemoteProtocol.SMB).contains("协商 SMB 版本"))
        assertTrue("WebDAV 要探测能力", RemoteProbe.plan(RemoteProtocol.WEBDAV).contains("探测 WebDAV 能力"))
        assertTrue("S3 要校验签名", RemoteProbe.plan(RemoteProtocol.S3).contains("校验签名"))
        assertTrue("SFTP 要核对主机密钥", RemoteProbe.plan(RemoteProtocol.SFTP).contains("主机密钥核对"))
        assertTrue("FTPS 要 TLS 握手", RemoteProbe.plan(RemoteProtocol.FTPS).contains("TLS 握手"))
        assertFalse("明文 FTP 没有 TLS 握手", RemoteProbe.plan(RemoteProtocol.FTP).contains("TLS 握手"))
    }

    @Test
    fun `pending report starts with every step unfinished`() {
        val report = RemoteProbe.pending("ftp://h:21/", RemoteProtocol.FTP, startedAt = 1000L)
        assertEquals("ftp://h:21/", report.target)
        assertTrue(report.running)
        assertTrue("刚打开时必须全都是待办", report.steps.all { it.status == RemoteProbe.StepStatus.PENDING })
        assertFalse("还没有任何 OK，不能算成功", report.success)
        assertNull(report.failure)
        assertEquals(0L, report.elapsedMs)
    }

    @Test
    fun `stepping keeps the report immutable and index safe`() {
        var report = RemoteProbe.pending("sftp://h", RemoteProtocol.SFTP, startedAt = 1L)
        report = RemoteProbe.withStep(report, 0, RemoteProbe.StepStatus.OK, "已连接网络")
        assertEquals(RemoteProbe.StepStatus.OK, report.steps[0].status)
        assertEquals("已连接网络", report.steps[0].detail)
        assertEquals(
            "其余步骤不能被顺手改掉",
            RemoteProbe.StepStatus.PENDING,
            report.steps[1].status,
        )
        // 越界不是崩溃点：悬窗每帧都可能收到迟到的回调。
        assertEquals(report, RemoteProbe.withStep(report, 999, RemoteProbe.StepStatus.OK))
        assertEquals(report, RemoteProbe.withStep(report, -1, RemoteProbe.StepStatus.OK))
    }

    @Test
    fun `failure marks the rest skipped and reports the reason`() {
        var report = RemoteProbe.pending("ftp://h", RemoteProtocol.FTP, startedAt = 1L)
        report = RemoteProbe.withStep(report, 0, RemoteProbe.StepStatus.OK, "")
        report = RemoteProbe.withStep(report, 1, RemoteProbe.StepStatus.FAILED, "域名解析失败：h")
        report = RemoteProbe.skipAfter(report, 1)
        assertEquals("域名解析失败：h", report.failure)
        assertFalse(report.success)
        assertTrue(
            "失败之后的步骤必须标跳过（否则悬窗里停在「待办」，看起来像还在跑）",
            report.steps.drop(2).all { it.status == RemoteProbe.StepStatus.SKIPPED },
        )
    }

    @Test
    fun `finished keeps the result on screen instead of clearing it`() {
        // 这条是"不自动关闭"的数据层判据：收尾只是打时间戳，**不清**任何结论。
        var report = RemoteProbe.pending("ftp://h", RemoteProtocol.FTP, startedAt = 1000L)
        report = RemoteProbe.withStep(report, 0, RemoteProbe.StepStatus.OK, "")
        report = RemoteProbe.finished(report, root = "/sdcard", fingerprint = "AB:CD", at = 2500L)
        assertFalse("收尾后不再 running", report.running)
        assertTrue(report.success)
        assertEquals("/sdcard", report.root)
        assertEquals("AB:CD", report.fingerprint)
        assertEquals("耗时按时间戳算出来", 1500L, report.elapsedMs)
        assertTrue("步骤内容必须还在（悬窗要一直显示到用户点关闭）", report.steps.isNotEmpty())
    }

    @Test
    fun `reached server is true even when login fails later`() {
        // 临时连接靠这个判据决定"要不要进凭证界面"：
        // 认证失败 ≠ 连不上，恰恰说明"机器活着、只差凭证"。
        var report = RemoteProbe.pending("ftp://h", RemoteProtocol.FTP, startedAt = 1L)
        report = RemoteProbe.withStep(report, 0, RemoteProbe.StepStatus.OK, "")
        report = RemoteProbe.withStep(report, 1, RemoteProbe.StepStatus.OK, "10.0.0.9")
        report = RemoteProbe.withStep(report, RemoteProbe.CONNECT_STEP_INDEX, RemoteProbe.StepStatus.OK, "TCP 已连上")
        report = RemoteProbe.withStep(report, 3, RemoteProbe.StepStatus.FAILED, "登录失败")
        report = RemoteProbe.skipAfter(report, 3)
        report = RemoteProbe.finished(report)

        assertTrue("TCP 通了就算「有响应」", report.reachedServer)
        assertFalse("但整体仍是失败", report.success)
        assertEquals("登录失败", report.failure)
    }

    @Test
    fun `auth failure on empty credentials still means the server was reached`() {
        // 临时连接用**空凭证**探测时几乎必然在"登录"失败。若把这种情况也判成
        // "连不上"，用户就永远进不了凭据界面 —— 而"主机活着只差密码"正是
        // 用户要显示凭据界面的那一态。
        //
        // 判据在 `RemoteProbeRunner`：`RemoteError.Auth` / `Denied` 时把
        // 「建立连接」标成 OK。这里用报告结构复现那个终态并钉住语义。
        var report = RemoteProbe.pending("ftp://h", RemoteProtocol.FTP, startedAt = 1L)
        report = RemoteProbe.withStep(report, 0, RemoteProbe.StepStatus.OK, "")
        report = RemoteProbe.withStep(report, 1, RemoteProbe.StepStatus.OK, "10.0.0.9")
        report = RemoteProbe.withStep(
            report,
            RemoteProbe.CONNECT_STEP_INDEX,
            RemoteProbe.StepStatus.OK,
            "TCP 已连上（服务器有响应）",
        )
        report = RemoteProbe.withStep(report, 3, RemoteProbe.StepStatus.FAILED, "认证失败：用户名或密码不正确")
        report = RemoteProbe.skipAfter(report, 3)
        report = RemoteProbe.finished(report)

        assertTrue("认证失败但 TCP 通了 ⇒ 应进凭据界面", report.reachedServer)
        assertFalse("整体仍算失败（凭据确实不对）", report.success)
    }

    @Test
    fun `no tcp means server was never reached`() {
        var report = RemoteProbe.pending("ftp://h", RemoteProtocol.FTP, startedAt = 1L)
        report = RemoteProbe.withStep(report, 0, RemoteProbe.StepStatus.OK, "")
        report = RemoteProbe.withStep(report, 1, RemoteProbe.StepStatus.OK, "10.0.0.9")
        report = RemoteProbe.withStep(report, RemoteProbe.CONNECT_STEP_INDEX, RemoteProbe.StepStatus.FAILED, "连接超时")
        report = RemoteProbe.finished(report)
        assertFalse("连 TCP 都没建立 ⇒ 不能进凭证界面", report.reachedServer)
    }
}

/**
 * 「密码框都要带眼睛图标」的**数据层**判据：每个密码框一把钥匙。
 *
 * 用户原话：*「密码框都要带眼睛图标表示是否显示密码」*。
 * 如果所有框共用一个开关，为了核对 Secret Key 点眼睛会让密码框也变明文 ——
 * 所以状态层必须是"按字段键"的。这条与 UI 无关，可在这里钉死。
 */
class RemoteFormSecretVisibilityTest {

    private fun form(protocol: RemoteProtocol) = RemoteFormState.forNew(protocol, id = "sv-${protocol.key}")

    @Test
    fun `main password visibility keeps the legacy toggle`() {
        val f = form(RemoteProtocol.FTP)
        assertFalse(f.isSecretVisible(RemoteFormState.SECRET_PASSWORD))
        f.toggleSecretVisible(RemoteFormState.SECRET_PASSWORD)
        assertTrue("主密码框必须复用既有 passwordVisible（否则两处状态会漂移）", f.passwordVisible)
        assertTrue(f.isSecretVisible(RemoteFormState.SECRET_PASSWORD))
    }

    @Test
    fun `each secret field toggles independently`() {
        val f = form(RemoteProtocol.S3)
        f.toggleSecretVisible(RemoteFormState.SECRET_ACCESS_KEY)
        assertTrue("Secret Key 已明文", f.isSecretVisible(RemoteFormState.SECRET_ACCESS_KEY))
        assertFalse("密码框不能被带着变明文", f.isSecretVisible(RemoteFormState.SECRET_PASSWORD))

        f.toggleSecretVisible(RemoteFormState.SECRET_SESSION_TOKEN)
        assertTrue(f.isSecretVisible(RemoteFormState.SECRET_SESSION_TOKEN))
        assertFalse("再点一个也不能影响上一个", !f.isSecretVisible(RemoteFormState.SECRET_ACCESS_KEY))

        f.toggleSecretVisible(RemoteFormState.SECRET_ACCESS_KEY)
        assertFalse("再点一次回到密文", f.isSecretVisible(RemoteFormState.SECRET_ACCESS_KEY))
        assertTrue("其它框的状态不受影响", f.isSecretVisible(RemoteFormState.SECRET_SESSION_TOKEN))
    }

    @Test
    fun `unknown key defaults to hidden`() {
        val f = form(RemoteProtocol.SFTP)
        assertFalse("没登记过的键必须是密文（安全默认）", f.isSecretVisible("nope"))
    }
}

/**
 * 规格里那两条"通用字段"的数据层：
 * - 「在侧拉栏隐藏地址（胶囊开关）」六个协议都有；
 * - 「备注」与显示名称是同一个字段（不新增第二份真值）。
 */
class RemoteSpecCommonFieldsTest {

    @Test
    fun `hide address defaults to off and round trips`() {
        val draft = RemoteConfig.draft(RemoteProtocol.FTP, id = "h1")
        assertFalse("默认必须是显示地址", draft.hidesAddressInSidebar)

        val hidden = draft.withHideAddressInSidebar(true)
        assertTrue(hidden.hidesAddressInSidebar)

        val decoded = RemoteConfig.decode(hidden.encode())
        assertNotNull(decoded)
        assertTrue("开关要能存下来", decoded!!.hidesAddressInSidebar)
    }

    @Test
    fun `remark is the display name`() {
        val draft = RemoteConfig.draft(RemoteProtocol.SMB, id = "r1")
            .copy(host = "nas.local")
        val named = draft.withRemark("家里的 NAS")
        assertEquals("家里的 NAS", named.common.name)
        assertEquals("备注就是显示名称", named.common.name, named.remark)
        assertEquals("有备注时标题用它", "家里的 NAS", named.displayName)
        assertEquals("没备注时回退到协议 + 主机", "SMB · nas.local", draft.displayName)
    }

    @Test
    fun `login user falls back per protocol`() {
        // 规格逐条：「不填则用 anonymous」/「不填则用 root」。
        assertEquals(
            "anonymous",
            RemoteConfig.draft(RemoteProtocol.FTP).loginUser,
        )
        assertEquals(
            "anonymous",
            RemoteConfig.draft(RemoteProtocol.SMB).loginUser,
        )
        assertEquals(
            "root",
            RemoteConfig.draft(RemoteProtocol.SFTP).loginUser,
        )
        assertEquals(
            "WebDAV 的匿名是合法形态，不能替用户编一个名字",
            "",
            RemoteConfig.draft(RemoteProtocol.WEBDAV).loginUser,
        )
        // 填了就用填的。
        assertEquals(
            "alice",
            RemoteConfig.draft(RemoteProtocol.SFTP).withUser("alice").loginUser,
        )
    }

    @Test
    fun `username is not a required field for keywords protocols`() {
        // 规格写着"不填则用 anonymous / root" ⇒ 它就不该拦住保存。
        val ftp = RemoteConfig.draft(RemoteProtocol.FTP).copy(host = "h")
        assertFalse("FTP 空用户名不该报缺用户名", ftp.missingRequiredFields().contains("用户名"))

        val sftp = RemoteConfig.draft(RemoteProtocol.SFTP).copy(
            host = "h",
            credentialState = CredentialState(hasPassword = true),
        )
        assertFalse("SFTP 空用户名不该报缺用户名", sftp.missingRequiredFields().contains("用户名"))

        val smb = RemoteConfig.draft(RemoteProtocol.SMB).copy(host = "h").withShare("public")
        assertFalse("SMB 空用户名不该报缺用户名", smb.missingRequiredFields().contains("用户名"))
    }

    @Test
    fun `spec default encoding is utf8`() {
        // 规格：「编码（用选择器，默认 UTF-8）」。
        assertEquals(FileNameEncoding.UTF8, ProtocolSpec.Ftp().encoding)
        assertEquals(FileNameEncoding.UTF8, ProtocolSpec.Sftp().encoding)
    }
}
