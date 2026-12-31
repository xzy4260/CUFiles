package com.cufiles.ui.remote

import com.cufiles.ui.settings.CuSmallTitle as RemoteFormSection

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.cufiles.data.remote.RemoteFormState
import com.cufiles.ui.components.CuSymbols

/**
 * **WebDAV** 的字段集合 —— 逐条照 `网络存储配置.txt` 第 38~45 行。
 *
 * ## 规格逐条对照
 *
 * | txt | 字段 | 落点 |
 * |---|---|---|
 * | 39 | 地址（灰字「必填」） | 地址卡 |
 * | 40 | 用户名（可空，灰字「可空」） | 认证卡第一行 |
 * | 41 | 密码（可空，灰字「可空」） | 认证卡第二行，**带眼睛** |
 * | 42 | 初始路径（可空） | 路径卡 |
 * | 43 | 备注（可空） | 路径卡 |
 * | 44 | **信任所有 HTTPS 证书**（胶囊开关） | 选项卡第一行 |
 * | 45 | 在侧拉栏隐藏地址（**胶囊开关**） | 选项卡第二行 |
 *
 * ## 关于「信任所有 HTTPS 证书」的两个如实说明（写进 UI，不是只写在注释里）
 *
 * 1. 规格原文没有「默认值」这个词，所以**默认关闭**（= 校验证书）。
 *    打开它等于放弃中间人防护；界面上的 `summary` 直接这么写，不粉饰；
 * 2. 关掉时如果服务器是自签证书，连接会失败在 TLS 校验 —— 那时**用户要回到这里**。
 *    因此它放在「选项」卡里、与"隐藏地址"并列，而不是埋在"高级"折叠里。
 *
 * ## 地址为什么接受 `https://` 前缀
 *
 * 规格第 39 行与 FTP 那几条不同：它**没有**写"可不带 http/https 前缀"，
 * 但 WebDAV 的 scheme 决定端口（http=80 / https=443）与是否 TLS。
 * `RemoteUrlParser` 会拆出 scheme 并写进 `spec.secure`，`RemoteConfig.scheme`
 * 再反推出正确的 scheme —— 所以用户填 `https://cloud.example.com/remote.php/dav/files/alice`
 * 就能一次性把 scheme / 端口 / 基路径全部填好。
 */
internal fun LazyListScope.webDavFormRows(handle: RemoteFormHandle) {
    val config = handle.config
    val state = handle.state
    val spec = config.dav

    // ── 分组 ①：地址 ───────────────────────────────────────────────────
    item(key = "dav-address-title") { RemoteFormSection("地址") }
    item(key = "dav-address") { webDavAddressCard(handle) }

    // ── 分组 ②：认证 ───────────────────────────────────────────────────
    item(key = "dav-auth-title") { RemoteFormSection("认证") }
    item(key = "dav-auth") {
        RemoteFormCard {
            RemoteFormRow(
                title = "用户名",
                value = config.user,
                hint = "可空",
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
    item(key = "dav-path-title") { RemoteFormSection("路径与备注") }
    item(key = "dav-path") {
        RemoteFormCard {
            RemoteFormRow(
                title = "初始路径",
                value = state.startDirText(),
                hint = "可空",
                keyboardType = KeyboardType.Uri,
                onValueChange = { value -> handle.edit { setStartDir(value) } },
                summary = spec?.basePath?.takeIf { it.isNotBlank() }?.let { "基路径 $it" },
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
    item(key = "dav-options-title") { RemoteFormSection("选项") }
    item(key = "dav-options") {
        RemoteFormCard {
            RemoteFormSwitchRow(
                title = "信任所有 HTTPS 证书",
                checked = spec?.acceptInvalidCert == true,
                onCheckedChange = { checked -> handle.edit { setDavAcceptInvalidCert(checked) } },
                summary = "打开后不校验证书链与域名 —— 自签证书的 NAS 需要它，代价是放弃中间人防护",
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

/** WebDAV 地址卡（scheme 决定 80 / 443，路径即基路径）。 */
@androidx.compose.runtime.Composable
private fun webDavAddressCard(handle: RemoteFormHandle) {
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
            trailing = {
                RemoteFormInlineAction(
                    symbol = CuSymbols.check,
                    contentDescription = "解析地址",
                    onClick = { handle.edit { commitAddress() } },
                )
            },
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
        RemoteFormNote(text = "`http://` 走 80、`https://` 走 443；协议与端口都由地址里的 scheme 决定")
    }
}
