package com.cufiles.ui.sidebar

import com.cufiles.data.remote.RemoteCommon
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteProtocol
import com.cufiles.ui.remote.RemoteProtocolBadgeSize
import com.cufiles.ui.remote.ProtocolMenuMaxHeight
import com.cufiles.ui.remote.ProtocolRowHeight
import com.cufiles.ui.remote.hasAddressLine
import com.cufiles.ui.remote.networkRowAddressLine
import com.cufiles.ui.remote.networkRowTitle
import com.cufiles.ui.remote.remoteProtocolAbbreviation
import com.cufiles.ui.remote.storageProtocols
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **0.1.21 用户第 ②④⑤ 条**的纯函数约束（协议徽标缩写 / 列表行标题与灰字 / 浮层高度）。
 *
 * 与 `SidebarNetworkTest` 同一套思路：不测像素，只把"改动的边界"钉住，
 * 防止后来的人一次随手调整就把用户这一轮的反馈改回去。
 *
 * FTP 的两种存档键共用一个入口和名称。加密选项仍决定握手方式与默认端口。
 */
class SidebarProtocolBadgeTest {

    // ------------------------------------------------- ② 协议英文缩写

    /**
     * 六种协议的缩写**逐个钉死**（这是用户第 ② 条"图标里要带对应协议的英文"的落点）。
     *
     * `WebDAV → DAV` 是唯一的缩写：规则是"≤4 字符原样，>4 字符去掉通用前缀 `Web`"。
     * 它是**有辨识度的尾段**，不是任意截断 —— 若有人改成 `WEBD` / `WEB`，用户看到的
     * 就是"一个不认识的协议名"，测试必须拦住。
     */
    @Test
    fun `protocol badges use the agreed abbreviations`() {
        val expected = mapOf(
            RemoteProtocol.FTP to "FTP",
            RemoteProtocol.FTPS to "FTP",
            RemoteProtocol.SFTP to "SFTP",
            RemoteProtocol.SMB to "SMB",
            RemoteProtocol.WEBDAV to "DAV",
            RemoteProtocol.S3 to "S3",
            RemoteProtocol.ONEDRIVE to "OD",
        )
        // 枚举里每一条都必须有缩写（漏一个 ⇒ 界面上会出现空白徽标）。
        assertEquals(
            "有些协议还没有缩写规则",
            RemoteProtocol.entries.toSet(),
            expected.keys,
        )
        expected.forEach { (protocol, abbreviation) ->
            assertEquals(
                "${protocol.displayName} 的缩写是「${remoteProtocolAbbreviation(protocol)}」",
                abbreviation,
                remoteProtocolAbbreviation(protocol),
            )
        }
    }

    /**
     * 缩写**不得超过 4 个字符，且必须唯一**。
     *
     * 4 是量测出来的上限：26dp 徽标内框里 8sp 的 `SemiBold` 下 4 个字符 ≈ 17dp，
     * 左右各留 3dp；5 个字符会顶到边（实机看是"字糊在边框上"）。
     *
     * 唯一性更重要：`FTP` 与 `FTPS` 是**两个不同的选项**（一个明文、一个 TLS），
     * 缩写撞车会让用户在列表里分不出哪条是加密的。
     */
    @Test
    fun `abbreviations fit the badge and stay unique`() {
        assertEquals(listOf("FTP", "SFTP", "SMB", "WebDAV", "S3", "OneDrive"), storageProtocols.map { it.displayName })
        val all = storageProtocols.map { remoteProtocolAbbreviation(it) }
        all.forEach { abbreviation ->
            assertTrue(
                "缩写「$abbreviation」有 ${abbreviation.length} 个字符，26dp 徽标放不下（上限 4）",
                abbreviation.length <= 4,
            )
            assertTrue("缩写「$abbreviation」是空的", abbreviation.isNotEmpty())
            assertTrue(
                "缩写「$abbreviation」含小写字母：小徽标里小写笔画太细，读不清",
                abbreviation.all { it.isUpperCase() || it.isDigit() },
            )
        }
        assertEquals("有协议缩写成了一样：$all", all.size, all.toSet().size)
    }

    // ------------------------------------------------- ④ 标题 / 灰色小字

    /** 有备注 ⇒ 标题显示**备注**（用户原话"若备注了显示备注内容"）。 */
    @Test
    fun `title prefers the remark`() {
        val config = ftpConfig(name = "家里的 NAS")
        assertEquals("家里的 NAS", networkRowTitle(config))
        // 备注在时，灰字仍要显示（那是"备注 + 地址"两行）。
        assertEquals("ftp://nas.local:21/", config.urlFor())
        assertTrue(hasAddressLine(config))
    }

    /** 没备注 ⇒ 标题显示**连接地址**（不是 `FTP · 主机` 那种短名）。 */
    @Test
    fun `title falls back to the full connection address`() {
        val config = ftpConfig(name = "")
        assertEquals("ftp://nas.local:21/", networkRowTitle(config))
        // 关键：**不是** `displayName`（那个是 `FTP · nas.local`）。
        assertEquals("FTP · nas.local", config.displayName)
        assertTrue(
            "标题必须是完整地址而不是 `协议 · 主机`",
            networkRowTitle(config) != config.displayName,
        )
    }

    /**
     * **没备注时不再显示灰色小字** —— 否则智能列里会出现两遍同样的地址。
     *
     * 用户那句话（"不影响标题因没填备注而也显示地址的情况"）说的是**隐藏地址开关
     * 不该把标题里的地址也灭掉**，而不是"灰字要再重复一遍地址"。
     */
    @Test
    fun `no address line when the title already is the address`() {
        assertNull(networkRowAddressLine(ftpConfig(name = "")))
        assertFalse(hasAddressLine(ftpConfig(name = "")))
    }

    /**
     * 有备注 + 未隐藏地址 ⇒ 灰字是 `user@协议://host:port/path`。
     *
     * ⚠️ 0.1.22 更正：这里原来断言的是 `ftp://alice@ftp://nas.local:21/` —— **协议前缀重复**，
     * 因为 `config.urlFor()` 已经含 `scheme://`，而当时又在外层拼了一次。
     * **那个断言把 bug 当成了预期值**，所以它一直是绿的。已按真实形态改正。
     */
    @Test
    fun `address line is protocol scheme user at address`() {
        val config = ftpConfig(name = "NAS")
        assertEquals("alice@ftp://nas.local:21/", networkRowAddressLine(config))
    }

    /** 匿名登录**不显示** `anonymous@`（那是协议默认值，写出来只是噪音）。 */
    @Test
    fun `anonymous user is omitted from the address line`() {
        val config = ftpConfig(name = "NAS").withUser("anonymous")
        assertEquals("ftp://nas.local:21/", networkRowAddressLine(config))
    }

    /**
     * **「在侧拉栏隐藏地址」打开 ⇒ 灰字不显示**（用户原话那条的主句）。
     *
     * 注意它**只**掐灰字：标题该是备注还是备注，该是地址还是地址。
     */
    @Test
    fun `hide address switch removes only the address line`() {
        val hidden = ftpConfig(name = "NAS")
            .copy(common = RemoteCommon(name = "NAS", hideAddressInSidebar = true))
        assertNull("开了隐藏地址仍然显示灰字", networkRowAddressLine(hidden))
        assertFalse(hasAddressLine(hidden))
        // 标题不受影响 —— 这是用户那句括号里的关键。
        assertEquals("NAS", networkRowTitle(hidden))

        // 同一条配置，没有备注时标题仍必须是地址（隐藏开关不该连标题里的地址一起灭）。
        val hiddenNoName = ftpConfig(name = "")
            .copy(common = RemoteCommon(name = "", hideAddressInSidebar = true))
        assertEquals("ftp://nas.local:21/", networkRowTitle(hiddenNoName))
        assertNull(networkRowAddressLine(hiddenNoName))
    }

    /** 没填主机 ⇒ 不显示灰字（地址里会是 `<未填写主机>` 占位，读起来像坏数据）。 */
    @Test
    fun `no address line while the host is blank`() {
        val draft = RemoteConfig.draft(RemoteProtocol.FTP, id = "t")
            .copy(common = RemoteCommon(name = "草稿"))
        assertNull(networkRowAddressLine(draft))
        assertTrue("标题仍要有内容（地址占位）", networkRowTitle(draft).isNotBlank())
    }

    // ------------------------------------------------- ② 浮层尺寸

    /**
     * 删掉灰色小字后**浮层必须变矮**（用户原话"处理好因不显示灰色小字造成的悬窗大小
     * 变小及动画等"）。
     *
     * 量测依据：六行 × 44dp + 上下 6dp 内边距 = 276dp，上限取 288dp 留 12dp 余量。
     * 旧版每行是两行文字（~52dp），六行 312dp 已经超过现在的上限 —— 所以这条断言
     * 同时钉住了"上限确实收紧过"，不只是"数字变了"。
     */
    @Test
    fun `protocol menu is shorter than the old two line version`() {
        val rows = ProtocolRowHeight.value * storageProtocols.size
        assertTrue(
            "协议行超出浮层上限",
            rows + 12 <= ProtocolMenuMaxHeight.value,
        )
        // 旧版：两行文字的行高按 miuix 的 52dp 量（body2 + footnote2 + 内边距）。
        val oldSixRows = 52f * storageProtocols.size
        assertTrue(
            "浮层上限 ${ProtocolMenuMaxHeight.value}dp 没有比旧版的 ${oldSixRows}dp 更紧",
            ProtocolMenuMaxHeight.value < oldSixRows,
        )
    }

    /** 徽标 26dp 必须**小于行高 44dp**，否则徽标会顶到行的上下边。 */
    @Test
    fun `badge fits inside the protocol row`() {
        assertEquals(26f, RemoteProtocolBadgeSize.value, 0.01f)
        assertEquals(44f, ProtocolRowHeight.value, 0.01f)
        assertTrue(RemoteProtocolBadgeSize.value < ProtocolRowHeight.value)
    }

    // ------------------------------------------------- 工具

    private fun ftpConfig(name: String): RemoteConfig = RemoteConfig(
        id = "t",
        protocol = RemoteProtocol.FTP,
        host = "nas.local",
        port = 21,
        user = "alice",
        common = RemoteCommon(name = name),
    )
}
