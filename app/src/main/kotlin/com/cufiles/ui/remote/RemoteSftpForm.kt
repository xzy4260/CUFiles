package com.cufiles.ui.remote

import com.cufiles.ui.settings.CuSmallTitle as RemoteFormSection

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.cufiles.data.remote.FileNameEncoding
import com.cufiles.data.remote.RemoteFormState
import com.cufiles.data.remote.SftpAuth
import com.cufiles.ui.components.CuSymbols

/**
 * **SFTP** 的字段集合 —— 逐条照 `网络存储配置.txt` 第 21~29 行。
 *
 * ## 规格逐条对照
 *
 * | txt | 字段 | 本文件的落点 |
 * |---|---|---|
 * | 22 | 地址（**不带端口则追加 22**，灰字「必填」） | 地址卡（与 FTP 同一个 [sftpAddressCard]，端口由 `effectivePort` 兜底为 22） |
 * | 23 | 用户名（**不填用 root**，灰字 root） | 认证卡第一行，`hint = "root"` |
 * | 24 | 登录方式（**选择器**：密码 / 密钥，**默认密码**） | 认证卡第二行 |
 * | 25 | 密码/密钥（**字段名随选择器变化**；为密钥时**额外显示导入密钥按钮**，用**内置**选择器；**点导入后先置空再填充**） | 认证卡第三行 + 密钥卡 |
 * | 26 | 初始路径（可空） | 路径卡 |
 * | 27 | 备注（可空） | 路径卡 |
 * | 28 | 编码（**选择器**，默认 UTF-8） | 选项卡 |
 * | 29 | 在侧拉栏隐藏地址（**胶囊开关**） | 选项卡 |
 *
 * ## 三个"随选择器变化"的细节，都是规格点名要求的
 *
 * 1. **字段名变化**：选「密码」时叫「密码」，选「密钥」时叫「密钥」。
 *    实现是同一个 `RemoteFormSecretRow`，只换 `title` 与 `value` 的来处 ——
 *    这样两个形态的行高、眼睛位置完全一致，用户切来切去不会看到版面跳动。
 * 2. **密钥时多出「导入密钥」按钮**：它是一整行 `BasicComponent`（[RemoteFormActionRow]），
 *    出现在密钥输入行**下面**，而不是挤在输入框右边 —— 挤在右边会把输入框压到
 *    只剩 60dp（私钥是 1000+ 字符的多行文本，那宽度没法核对）。
 * 3. **先置空再填充**：见 [rememberKeyImportAction]（既有实现，`handle.edit` 里
 *    先 `setPrivateKey("")` 再写内容，两步在同一次快照里 ⇒ 不会闪一帧空框）。
 *
 * ## 规格没列、但连接必需的一项：私钥口令
 *
 * `-----BEGIN ENCRYPTED PRIVATE KEY-----` 形态的私钥没有口令就解不开，
 * 连接会失败在 SSH 握手阶段。它只在"选了密钥 **且** 已经填了密钥"时出现，
 * 所以按规格填空的用户**永远看不到**这一行 —— 不构成"擅自加字段"。
 * 另外 SFTP 还有主机密钥策略 / 跳板机等，那些收在「高级」里（见 [advancedCard]）。
 */
internal fun LazyListScope.sftpFormRows(
    handle: RemoteFormHandle,
    @Suppress("UNUSED_PARAMETER") onRequestKeyPicker: () -> Unit,
) {
    val config = handle.config
    val state = handle.state

    // ── 分组 ①：地址 ───────────────────────────────────────────────────
    item(key = "sftp-address-title") { RemoteFormSection("地址") }
    item(key = "sftp-address") { sftpAddressCard(handle) }

    // ── 分组 ②：认证（0.1.23：只剩用户名 + 密码）────────────────────────
    //
    // 用户第 6 条：「**SFTP 去除主机密钥策略和认证细节选项，每次都接受即可**」。
    //
    // 上一版这张卡有三行：用户名 / 登录方式（密码|密钥 选择器）/ 密码或密钥；
    // "密钥"形态还要多一张「密钥」卡（导入密钥 + 私钥口令）；
    // 高级里再放「认证细节」（密码 / 密钥 / 密码+私钥 / 键盘交互 四选一）。
    // 用户要的是**只留用户名 + 密码**，其余全部去掉。
    //
    // ⚠️ 数据层没有删：`SftpAuth` / `KeySource` / 私钥与口令字段都还在
    // （老存档里 auth=PUBLIC_KEY 的 SFTP 记录仍要能解码、能连接），
    // 只是**界面上不再给用户改的入口**。这是"去掉 UI"而不是"删掉能力"。
    item(key = "sftp-auth-title") { RemoteFormSection("认证") }
    item(key = "sftp-auth") {
        RemoteFormCard {
            RemoteFormRow(
                title = "用户名",
                value = config.user,
                hint = "root",
                onValueChange = { value -> handle.edit { setUser(value) } },
            )
            RemoteFormDivider()
            RemoteFormSecretRow(
                title = "密码",
                value = handle.credentials.password,
                isVisible = state.isSecretVisible(RemoteFormState.SECRET_PASSWORD),
                onToggleVisible = { handle.edit { toggleSecretVisible(RemoteFormState.SECRET_PASSWORD) } },
                onValueChange = { value -> handle.edit { setPassword(value) } },
                hint = "可空",
                saved = config.credentialState.hasPassword,
                onClear = { handle.edit { clearCredential(RemoteFormState.CredentialKind.PASSWORD) } },
            )
        }
    }

    // ── 分组 ③：路径与备注 ─────────────────────────────────────────────
    item(key = "sftp-path-title") { RemoteFormSection("路径与备注") }
    item(key = "sftp-path") {
        RemoteFormCard {
            RemoteFormRow(
                title = "初始路径",
                value = state.startDirText(),
                hint = "可空",
                keyboardType = KeyboardType.Uri,
                onValueChange = { value -> handle.edit { setStartDir(value) } },
            )
            RemoteFormDivider()
            RemoteFormRow(
                title = "备注",
                value = config.common.name,
                hint = "可空",
                imeAction = ImeAction.Done,
                onValueChange = { value -> handle.edit { setRemark(value) } },
            )
        }
    }

    // ── 分组 ④：选项 ───────────────────────────────────────────────────
    item(key = "sftp-options-title") { RemoteFormSection("选项") }
    item(key = "sftp-options") {
        RemoteFormCard {
            val encodings = FileNameEncoding.entries
            RemoteFormPickerRow(
                title = "编码",
                items = encodings.map { it.displayName },
                selectedIndex = encodings.indexOf(config.sftp?.encoding ?: FileNameEncoding.UTF8),
                onSelectedIndexChange = { index ->
                    val picked = encodings.getOrNull(index) ?: return@RemoteFormPickerRow
                    handle.edit { setSftpEncoding(picked) }
                },
            )
            RemoteFormDivider()
            RemoteFormSwitchRow(
                title = "在侧拉栏隐藏地址",
                checked = config.hidesAddressInSidebar,
                onCheckedChange = { checked -> handle.edit { setHideAddressInSidebar(checked) } },
                summary = "打开后侧栏那一行只显示名称，不显示 `协议://地址` 的灰字",
            )
        }
    }
}

/** 登录方式（规格第 24 行：**密码 / 密钥，默认密码**）。顺序即下标：0 = 密码。 */
internal enum class SftpLoginMethod(val label: String) {
    PASSWORD("密码"),
    KEY("密钥"),
}

internal val SFTP_LOGIN_METHODS: List<SftpLoginMethod> = SftpLoginMethod.entries

/**
 * SFTP 的地址卡 —— 与 FTP 的**同一个结构**，但默认端口不同（22）。
 *
 * 之所以不把"默认端口"写进这里：端口来自 `RemoteConfig.effectivePort`
 * （协议 + spec → `PortDefaults`），界面只负责**显示**它。写在这里就会出现
 * "手册是 22、代码是 22、存档是 22"三份真值，其中一份迟早漂。
 */
@androidx.compose.runtime.Composable
private fun sftpAddressCard(handle: RemoteFormHandle) {
    val state = handle.state
    val config = handle.config
    RemoteFormCard {
        RemoteFormRow(
            title = "地址",
            value = state.addressText,
            hint = "必填",
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Done,
            onValueChange = { text ->
                state.onAddressChanged(text)
                if (text.contains("://")) handle.edit { commitAddress() }
            },
            onImeAction = { handle.edit { commitAddress() } },
            // 失焦即提交（见 RemoteFormBareField 的 onFocusLost 推导）。
            onFocusLost = { handle.edit { commitAddress() } },
            // ── 0.1.23 用户第 5 条：去掉 SFTP 地址输入框后面那个"勾" ─────────────
            //
            // 用户原话：「**SFTP 地址输入框后面的勾**」。
            // 那个勾是 `RemoteFormInlineAction(CuSymbols.check)` —— `Ok` 图标，
            // 原本语义也是"解析地址"。它比 FTP 的那个"花"更容易被误读：
            // 一个**对勾**在表单里的通行含义是"这一项已验证通过"，而地址框
            // 此时可能还只是用户敲了一半的字符串（解析在回车/粘贴时才发生）。
            // 于是用户会以为"地址已经校验过了，可以存了"。
            //
            // 与 FTP 同一处理：整枚删掉，解析仍由 `onValueChange`（粘 URL）与
            // `onImeAction`（回车）两条路径自动完成。
        )
        state.addressWarnings.firstOrNull()?.let { warning ->
            RemoteFormDivider()
            RemoteFormNote(text = warning, isWarning = true)
        }
        if (config.host.isNotBlank()) {
            RemoteFormDivider()
            RemoteFormInfoRow(title = "最终地址", value = config.urlFor())
        }
        RemoteFormDivider()
        RemoteFormNote(text = "不带端口时按 22 端口连接（SFTP 默认端口）")
    }
}
