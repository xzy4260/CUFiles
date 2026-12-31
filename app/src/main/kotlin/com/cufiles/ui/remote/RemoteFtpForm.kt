package com.cufiles.ui.remote

import com.cufiles.ui.settings.CuSmallTitle as RemoteFormSection

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cufiles.data.remote.FtpEncryption
import com.cufiles.data.remote.FileNameEncoding
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteFormState
import com.cufiles.data.remote.RemoteProtocol
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * **FTP / FTPS** 的字段集合 —— 逐条照 `网络存储配置.txt` 第 2~10 行（FTP）与第 11~20 行（FTPS）。
 *
 * ## 规格逐条对照（每一条都能指回 txt 的行号）
 *
 * | txt | 字段 | 本文件的落点 |
 * |---|---|---|
 * | 3 | 地址（可带/不带端口、可无 scheme，**不带端口保存时自动追加 21**，灰字「必填」） | [ftpAddressCard] → `RemoteFormRow(hint = "必填")` + [ftpAddressNote] |
 * | 4 | 用户名（可空，**不填用 anonymous**，灰字 anonymous） | 认证卡第一行，`hint = "anonymous"` |
 * | 5 | 密码（可空，灰字「可空」） | 认证卡第二行，**带眼睛** |
 * | 6 | 初始路径（可空） | 路径卡第一行 |
 * | 7 | 备注（可空） | 路径卡第二行 |
 * | 8 | 编码（**选择器**，默认 UTF-8） | 选项卡第一行 |
 * | 9 | 在侧拉栏隐藏地址（**胶囊开关**） | 选项卡最后一行 |
 * | 10 | 传输模式（**选择器**，被动/主动，默认被动） | 选项卡第二行 |
 * | 20 | 加密模式（**选择器**，显示/隐式，默认显示） | **仅 FTPS**：选项卡第三行 |
 *
 * ## 为什么 FTP 与 FTPS 共用一份实现，而其余四个协议各自一份
 *
 * 规格里 FTP 与 FTPS 的字段清单**逐字相同**（第 3~10 行 = 第 12~19 行），
 * FTPS 只多一行「加密模式」（第 20 行）。把它拆成两份就等于把同一张清单抄两遍，
 * 将来改一处漏一处。其余四个协议（SFTP / SMB / WebDAV / S3）字段**集合本身不同**，
 * 所以各自一份（任务要求「不要用通用字段+差异的一张大表」）。
 *
 * ## "不带端口自动追加 21"是怎么保证的
 *
 * 不是在这一层手写字符串拼接，而是走已有的纯逻辑链路：
 * 地址框失焦 / 回车 → [RemoteFormState.commitAddress] → `RemoteUrlParser.apply`
 * 拆出 host / port / path；端口留空时 `RemoteConfig.effectivePort` 用
 * `PortDefaults.of(protocol, spec)` 兜底 = **21**（显式 FTPS 也是 21，隐式才 990）。
 * 保存时写进存档的就是这个有效值，所以"保存时自动追加 21"成立。
 * [ftpAddressNote] 把"最终会连到哪"实时显示出来，用户保存前就能核对。
 */
internal fun LazyListScope.ftpFormRows(
    handle: RemoteFormHandle,
    protocol: RemoteProtocol,
) {
    val isFtps = protocol == RemoteProtocol.FTPS

    // ── 分组 ①：地址 ───────────────────────────────────────────────────
    item(key = "ftp-address-title") { RemoteFormSection("地址") }
    item(key = "ftp-address") { ftpAddressCard(handle, protocol) }

    // ── 分组 ②：认证 ───────────────────────────────────────────────────
    item(key = "ftp-auth-title") { RemoteFormSection("认证") }
    item(key = "ftp-auth") {
        RemoteFormCard {
            RemoteFormRow(
                title = "用户名",
                value = handle.config.user,
                hint = "anonymous",
                onValueChange = { value -> handle.edit { setUser(value) } },
            )
            RemoteFormDivider()
            RemoteFormSecretRow(
                title = "密码",
                value = handle.credentials.password,
                isVisible = handle.state.isSecretVisible(RemoteFormState.SECRET_PASSWORD),
                onToggleVisible = {
                    handle.edit { toggleSecretVisible(RemoteFormState.SECRET_PASSWORD) }
                },
                onValueChange = { value -> handle.edit { setPassword(value) } },
                hint = "可空",
                saved = handle.config.credentialState.hasPassword,
                onClear = { handle.edit { clearCredential(RemoteFormState.CredentialKind.PASSWORD) } },
            )
        }
    }

    // ── 分组 ③：路径与备注 ─────────────────────────────────────────────
    item(key = "ftp-path-title") { RemoteFormSection("路径与备注") }
    item(key = "ftp-path") {
        RemoteFormCard {
            RemoteFormRow(
                title = "初始路径",
                value = handle.state.startDirText(),
                hint = "可空",
                keyboardType = KeyboardType.Uri,
                onValueChange = { value -> handle.edit { setStartDir(value) } },
            )
            RemoteFormDivider()
            RemoteFormRow(
                title = "备注",
                value = handle.config.common.name,
                hint = "可空",
                imeAction = ImeAction.Done,
                onValueChange = { value -> handle.edit { setRemark(value) } },
            )
        }
    }

    // ── 分组 ④：选项 ───────────────────────────────────────────────────
    item(key = "ftp-options-title") { RemoteFormSection("选项") }
    item(key = "ftp-options") {
        RemoteFormCard {
            val encodings = FileNameEncoding.entries
            RemoteFormPickerRow(
                title = "编码",
                items = encodings.map { it.displayName },
                selectedIndex = encodings.indexOf(handle.ftpEncoding()),
                onSelectedIndexChange = { index ->
                    val picked = encodings.getOrNull(index) ?: return@RemoteFormPickerRow
                    handle.edit { setFtpEncoding(picked) }
                },
            )
            RemoteFormDivider()
            RemoteFormPickerRow(
                title = "传输模式",
                items = FTP_TRANSFER_MODES.map { it.label },
                selectedIndex = if (handle.ftpPassive()) 0 else 1,
                onSelectedIndexChange = { index -> handle.edit { setFtpPassive(index == 0) } },
                summary = null,
            )
            if (isFtps) {
                RemoteFormDivider()
                RemoteFormPickerRow(
                    title = "加密模式",
                    items = FTPS_ENCRYPTION_MODES.map { it.label },
                    selectedIndex = if (handle.ftpEncryption() == FtpEncryption.IMPLICIT_TLS) 1 else 0,
                    onSelectedIndexChange = { index ->
                        handle.edit {
                            changeFtpEncryption(
                                if (index == 1) FtpEncryption.IMPLICIT_TLS else FtpEncryption.EXPLICIT_TLS,
                            )
                        }
                    },
                )
            }
            RemoteFormDivider()
            RemoteFormSwitchRow(
                title = "在侧拉栏隐藏地址",
                checked = handle.config.hidesAddressInSidebar,
                onCheckedChange = { checked -> handle.edit { setHideAddressInSidebar(checked) } },
                summary = "打开后侧栏那一行只显示名称，不显示 `协议://地址` 的灰字",
            )
        }
    }
}

/** 传输模式（规格第 10 行：**被动 / 主动，默认被动**）。顺序即下标：0 = 被动。 */
internal enum class FtpTransferMode(val label: String) {
    PASSIVE("被动"),
    ACTIVE("主动"),
}

/** FTPS 加密模式（规格第 20 行：**显示 / 隐式，默认显示**）。顺序即下标：0 = 显示。 */
internal enum class FtpsEncryptionMode(val label: String) {
    EXPLICIT("显示"),
    IMPLICIT("隐式"),
}

internal val FTP_TRANSFER_MODES: List<FtpTransferMode> = FtpTransferMode.entries
internal val FTPS_ENCRYPTION_MODES: List<FtpsEncryptionMode> = FtpsEncryptionMode.entries

/**
 * 地址分组：一个输入框 + 一条「最终地址」只读行。
 *
 * ## 为什么地址是**单独一张卡**
 *
 * 它是所有协议的必填项、也是唯一一个"粘一条完整 URL 进来就能自动拆"的框
 * （`RemoteUrlParser`）。单独一张卡让它在最上面、点开界面第一眼就看到；
 * 塞进"认证"卡会让用户以为地址是可选的。
 *
 * ## 为什么带一个"解析"动作
 *
 * 用户粘 `ftp://alice:pass@nas:2121/sdcard` 时，内联密码要**进 Keystore**、
 * 地址要**规范成中文可读的形态**。这两步在 `commitAddress` 里一次做完，
 * 但用户可能只是手敲了 `nas.local` 而没有触发失焦 —— 那个小动作给一条明确入口。
 */
@androidx.compose.runtime.Composable
private fun ftpAddressCard(handle: RemoteFormHandle, protocol: RemoteProtocol) {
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
                // 粘整条 URL（带 `://` 或 UNC）时立即拆解 —— 用户不会再去点别处让它失焦。
                if (text.contains("://") || text.startsWith("\\\\") || text.startsWith("//")) {
                    handle.edit { commitAddress() }
                }
            },
            onImeAction = { handle.edit { commitAddress() } },
            // 失焦即提交（见 RemoteFormBareField 的 onFocusLost 推导）。
            onFocusLost = { handle.edit { commitAddress() } },
            // ── 0.1.23 用户第 5 条：去掉地址输入框后面那个"花" ──────────────────
            //
            // 用户原话：「**去掉那些莫名其妙的选项如 FTP 地址输入框后面的花**」。
            // 那个"花"是 `RemoteFormInlineAction(CuSymbols.sync)` —— `Cycle` 图标
            // （一圈带缺口的转环，看起来像一朵花/花边轮）。它原本的语义是"解析地址"，
            // 但地址框的解析**已经在** `onValueChange`（粘整条 URL 时）与
            // `onImeAction`（回车）两条路径上自动完成，这一枚图标既不多做任何事，
            // 又让用户以为"这里还有一个我不知道的选项"。
            //
            // 所以整枚删掉。解析能力一点没少（见上面两个回调），
            // 只是不再在输入框后面挂一个语义不明的图标。
        )
        state.addressWarnings.firstOrNull()?.let { warning ->
            RemoteFormDivider()
            RemoteFormNote(text = warning, isWarning = true)
        }
        if (config.host.isNotBlank()) {
            RemoteFormDivider()
            RemoteFormInfoRow(
                title = "最终地址",
                value = config.urlFor(),
            )
        }
        RemoteFormDivider()
        RemoteFormNote(
            text = "不带端口时按协议默认端口连接（" + protocol.displayName + " · " + handle.state.config.effectivePort + "）",
        )
    }
}

// ═══════════════════════════ 状态读取小工具 ═══════════════════════════

/**
 * 这些 `handle.xxx()` 扩展把"读一个 spec 字段"的兜底写在一处。
 *
 * 为什么不直接在调用点写 `handle.config.ftp?.encoding ?: FileNameEncoding.UTF8`：
 * 六个协议的卡片加起来有二十多处这类读取，每处一个 `?:` 就有二十多处
 * "默认值写错"的机会；而默认值恰恰是规格里点名的那几个（UTF-8 / 被动 / 显示）。
 */
internal fun RemoteFormHandle.ftpEncoding(): FileNameEncoding =
    config.ftp?.encoding ?: FileNameEncoding.UTF8

internal fun RemoteFormHandle.ftpPassive(): Boolean = config.ftp?.passive ?: true

internal fun RemoteFormHandle.ftpEncryption(): FtpEncryption =
    config.ftp?.encryption ?: FtpEncryption.NONE

/**
 * 「初始路径」的当前显示值。
 *
 * 三条口径，都是为了让**规格那句「可空，输入框灰色显示可空」**真的成立：
 *
 * 1. 用 [RemoteConfig.rootDir] 而**不是** `normalizedRoot`：后者把 SFTP 的 `~` 折成 `/`
 *    （那是给路径运算用的）；界面上要显示用户自己填的 `~`（"家目录"），
 *    否则用户一打开编辑就看到 `/`，会以为自己的设置被改掉了；
 * 2. **草稿默认值按"空"显示**：新建时 `RemoteConfig.draft` 会把 startDir 预填成
 *    `/`（非 SFTP）或 `~`（SFTP）。预填的值会让输入框显示 `/` 而不是灰色的「可空」，
 *    与规格不符 —— 而"根目录"与"留空"在行为上完全等价（`normalizedRoot` 把空串规整成 `/`），
 *    所以这里把它们映射成空串，让灰字露出来。用户自己敲 `/` 也是同一个值，不会丢信息；
 * 3. 其余情况原样显示。
 */
internal fun RemoteFormState.startDirText(): String {
    val raw = config.rootDir
    val draftDefault = com.cufiles.data.remote.RemoteConfig.draftStartDir(config.protocol)
    return if (raw == draftDefault || raw == "/" || raw == "~") "" else raw
}
