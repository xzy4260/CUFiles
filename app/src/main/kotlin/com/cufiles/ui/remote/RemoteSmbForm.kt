package com.cufiles.ui.remote

import com.cufiles.ui.settings.CuSmallTitle as RemoteFormSection

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.cufiles.data.remote.RemoteFormState
import com.cufiles.ui.components.CuSymbols

/**
 * **SMB** 的字段集合 —— 逐条照 `网络存储配置.txt` 第 30~37 行。
 *
 * ## 规格逐条对照
 *
 * | txt | 字段 | 落点 |
 * |---|---|---|
 * | 31 | 地址（**不带端口则追加 445**，灰字「必填」） | 地址卡 |
 * | 32 | 域（灰字「可空」） | 认证卡第一行 |
 * | 33 | 用户名（**不填用 anonymous**，灰字 anonymous） | 认证卡第二行 |
 * | 34 | 密码（可空，灰字「可空」） | 认证卡第三行，**带眼睛** |
 * | 35 | 初始路径（可空） | 路径卡 |
 * | 36 | 备注（可空） | 路径卡 |
 * | 37 | 在侧拉栏隐藏地址（**胶囊开关**） | 选项卡 |
 *
 * ## 与 FTP 的差别只在两处，但**不合并实现**
 *
 * 1. 多一行「域」（第 32 行）；2. **没有**编码 / 传输模式（SMB 无文件名编码协商，也没有数据通道）。
 * 任务明确要求「六个协议各自定义字段集合，不要用通用字段+差异的一张大表」——
 * 差别再小也各写一份，因为**将来规格再改一处（比如 SMB 加「共享名」行）时，
 * 合并表会逼着我去读六个协议的差异逻辑**，而分开写只需改这 30 行。
 *
 * ## SMB 的「共享名」不在规格里，但它决定"能不能连上"
 *
 * 规格第 31 行的地址可以写成 `smb://host/share/子目录`，共享名从地址里解析
 * （`RemoteUrlParser.parseUnc` / `withScheme("smb")`）。所以它**不是**一个新字段，
 * 而是地址的一部分 —— 界面上由 [smbShareCard] 显示"从当前地址解析出的共享名"，
 * 并给一个「浏览共享」入口（真连一次枚举共享名，结果变成可点的行）。
 * 共享名为空时 `missingRequiredFields()` 会说「缺共享名」，保存按钮灰着 —— 那条提示
 * 在动作条上方（见 `RemoteFormActionBar`），用户不用猜。
 */
internal fun LazyListScope.smbFormRows(
    handle: RemoteFormHandle,
    onBrowseShares: () -> Unit,
) {
    val config = handle.config
    val state = handle.state
    val spec = config.smb

    // ── 分组 ①：地址 ───────────────────────────────────────────────────
    item(key = "smb-address-title") { RemoteFormSection("地址") }
    item(key = "smb-address") { smbAddressCard(handle) }

    // ── 分组 ②：认证 ───────────────────────────────────────────────────
    item(key = "smb-auth-title") { RemoteFormSection("认证") }
    item(key = "smb-auth") {
        RemoteFormCard {
            RemoteFormRow(
                title = "域",
                value = spec?.domain.orEmpty(),
                hint = "可空",
                onValueChange = { value -> handle.edit { setSmbDomain(value) } },
            )
            RemoteFormDivider()
            RemoteFormRow(
                title = "用户名",
                value = config.user,
                hint = "anonymous",
                onValueChange = { value -> handle.edit { setSmbUser(value) } },
                summary = spec?.drillDownDomain?.takeIf { it.isNotBlank() }?.let { "从 `$it\\用户` 里拆出了域" },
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

    // ── 分组 ③：共享 ───────────────────────────────────────────────────
    item(key = "smb-share-title") { RemoteFormSection("共享") }
    item(key = "smb-share") {
        RemoteFormCard {
            RemoteFormRow(
                title = "共享名",
                value = spec?.share.orEmpty(),
                hint = "必填",
                onValueChange = { value -> handle.edit { setSmbShare(value) } },
            )
            RemoteFormDivider()
            RemoteFormActionRow(
                title = "浏览共享",
                summary = "用当前地址与凭证连一次，列出这台 NAS 的共享名",
                symbol = CuSymbols.search,
                enabled = !state.discoveringShares,
                onClick = onBrowseShares,
            )
            // 「浏览共享」的结果：每个共享名**一行**（点一下就填进上面的共享名）。
            //
            // 为什么不做成一排芯片（上一版的做法）：芯片是自绘的，在 miuix 分组卡里
            // 既不是行也不是卡片，属于"第三种形态"；而一行一个名字恰好就是
            // `BasicComponent` 最擅长的事，点按反馈 / 缩进 / 分割线全都免费。
            state.discoveredShares?.takeIf { it.isNotEmpty() }?.forEach { share ->
                RemoteFormDivider()
                RemoteFormActionRow(
                    title = share,
                    summary = "点一下填进上面的「共享名」",
                    symbol = CuSymbols.folder,
                    onClick = { handle.edit { setSmbShare(share) } },
                )
            }
            state.discoverError?.takeIf { it.isNotBlank() }?.let { error ->
                RemoteFormDivider()
                RemoteFormNote(text = error, isWarning = true)
            }
        }
    }

    // ── 分组 ④：路径与备注 ─────────────────────────────────────────────
    item(key = "smb-path-title") { RemoteFormSection("路径与备注") }
    item(key = "smb-path") {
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

    // ── 分组 ⑤：选项 ───────────────────────────────────────────────────
    item(key = "smb-options-title") { RemoteFormSection("选项") }
    item(key = "smb-options") {
        RemoteFormCard {
            RemoteFormSwitchRow(
                title = "在侧拉栏隐藏地址",
                checked = config.hidesAddressInSidebar,
                onCheckedChange = { checked -> handle.edit { setHideAddressInSidebar(checked) } },
                summary = "打开后侧栏那一行只显示名称，不显示 `协议://地址` 的灰字",
            )
        }
    }
}

/** SMB 地址卡（默认端口 445；UNC 形态 `\\host\share` 也接受）。 */
@androidx.compose.runtime.Composable
private fun smbAddressCard(handle: RemoteFormHandle) {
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
                if (text.contains("://") || text.startsWith("\\\\") || text.startsWith("//")) {
                    handle.edit { commitAddress() }
                }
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
        RemoteFormNote(text = "不带端口时按 445 端口连接；也接受 `\\\\主机\\共享` 这种 UNC 写法")
    }
}
