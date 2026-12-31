package com.cufiles.ui.remote

import com.cufiles.ui.settings.CuSmallTitle as RemoteFormSection

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.cufiles.data.remote.RemoteFormState
import com.cufiles.data.remote.S3Addressing
import com.cufiles.data.remote.S3Signature
import com.cufiles.ui.components.CuSymbols

/**
 * **S3** 的字段集合 —— 规格第 46~47 行只写了一句：
 *
 * > **S3**
 * > **我没有此方面的经验，请根据上面已给出的请求示例仿照一下**
 *
 * 所以这一份是**按上面五个协议的"格式规律"仿写**的，每一条都能指回它仿的是哪一行：
 *
 * | 仿照对象 | 本文件的字段 | 为什么等价 |
 * |---|---|---|
 * | FTP 第 3 行「地址：不带端口则追加 21」 | **服务地址（Endpoint）**，灰字「必填」；不带端口时按 scheme 补 80/443 | S3 的"地址"是一个 endpoint URL（AWS `https://s3.amazonaws.com`、MinIO `http://ip:9000`），语义与 FTP 的地址同一件事 |
 * | FTP 第 4 行「用户名：不填用 anonymous」 | **Access Key ID**，灰字「必填」 | 身份标识。S3 **没有**匿名口径（`loginUser` 在 S3 下返回空串），所以它不像 FTP 那样可空 —— 这也是"照抄 vs 仿照"的区别：字段形态照抄，必填性按 S3 事实 |
 * | FTP 第 5 行「密码：可空」 | **Secret Access Key**，灰字「必填」，**带眼睛** | 它才是密码的角色。S3 签名必须两件套，少一件所有请求都是 403，所以必填 |
 * | FTP 第 6 行「初始路径」 | **前缀（Prefix）**，灰字「可空」 | S3 的"目录"只是 key 前缀，等价于 FTP 的起始目录 |
 * | FTP 第 7 行「备注」 | **备注**，灰字「可空」 | 逐字相同 |
 * | FTP 第 8 行「编码（选择器）」 | **访问方式（选择器）**，自动 | path-style / virtual-hosted-style。**这是 S3 版本里"用选择器"的那一条**：它是唯一一个"有 2~3 个互斥选项、选错就连不上"的字段（MinIO 选错是 404） |
 * | FTP 第 9 行「在侧拉栏隐藏地址（胶囊开关）」 | **在侧拉栏隐藏地址（胶囊开关）** | 逐字相同 |
 * | WebDAV 第 44 行「信任所有 HTTPS 证书（胶囊开关）」 | **信任所有 HTTPS 证书（胶囊开关）** | 同一个语义：自签证书的对象存储需要它 |
 * | （五协议都没有，但 S3 必须有） | **区域 Region**，灰字 `us-east-1` | SigV4 的签名 scope 里必须有 region，没有它签名恒错。AWS 控制台、rclone、s3cmd 都有这一项 |
 * | （同上） | **Bucket**，灰字「必填」 | 规格里 FTP/SMB 的"共享名"角色：没有 bucket 就没有可列的对象空间 |
 *
 * ## 刻意**没有**放进主表单的 S3 项（都收在「高级」）
 *
 * 签名版本（SigV4 / SigV2）、分片大小、并发、预签名有效期、Session Token。
 * 理由与其它协议一致：规格是一张"必填/常用字段清单"，一次添加网络存储时
 * 用户不该被 6 个技术参数拦住。它们的默认值都能连上（SigV4 / 8MB / 4 / 1h）。
 */
internal fun LazyListScope.s3FormRows(handle: RemoteFormHandle) {
    val config = handle.config
    val state = handle.state
    val spec = config.s3

    // ── 分组 ①：地址 ───────────────────────────────────────────────────
    item(key = "s3-address-title") { RemoteFormSection("地址") }
    item(key = "s3-address") { s3AddressCard(handle) }

    // ── 分组 ②：认证 ───────────────────────────────────────────────────
    item(key = "s3-auth-title") { RemoteFormSection("认证") }
    item(key = "s3-auth") {
        RemoteFormCard {
            RemoteFormRow(
                title = "Access Key",
                value = config.accessKey,
                hint = "必填",
                onValueChange = { value -> handle.edit { setAccessKey(value) } },
            )
            RemoteFormDivider()
            RemoteFormSecretRow(
                title = "Secret Key",
                value = handle.credentials.secretKey,
                isVisible = state.isSecretVisible(RemoteFormState.SECRET_ACCESS_KEY),
                onToggleVisible = { handle.edit { toggleSecretVisible(RemoteFormState.SECRET_ACCESS_KEY) } },
                onValueChange = { value -> handle.edit { setSecretKey(value) } },
                hint = "必填",
                saved = config.credentialState.hasSecretKey,
                onClear = { handle.edit { clearCredential(RemoteFormState.CredentialKind.SECRET_KEY) } },
            )
        }
    }

    // ── 分组 ③：存储 ───────────────────────────────────────────────────
    item(key = "s3-storage-title") { RemoteFormSection("存储") }
    item(key = "s3-storage") {
        RemoteFormCard {
            RemoteFormRow(
                title = "Bucket",
                value = spec?.bucket.orEmpty(),
                hint = "必填",
                onValueChange = { value -> handle.edit { setS3Bucket(value) } },
            )
            RemoteFormDivider()
            RemoteFormRow(
                title = "前缀",
                value = spec?.prefix.orEmpty(),
                hint = "可空",
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
                onValueChange = { value -> handle.edit { setS3Prefix(value) } },
            )
        }
    }

    // ── 分组 ④：选项 ───────────────────────────────────────────────────
    item(key = "s3-options-title") { RemoteFormSection("选项") }
    item(key = "s3-options") {
        RemoteFormCard {
            RemoteFormRow(
                title = "区域",
                value = spec?.region.orEmpty(),
                hint = "us-east-1",
                imeAction = ImeAction.Done,
                onValueChange = { value -> handle.edit { setS3Region(value) } },
                summary = "SigV4 签名里必须有区域；MinIO 随便填但必须与服务器一致",
            )
            RemoteFormDivider()
            val addressingEntries = S3Addressing.entries
            RemoteFormPickerRow(
                title = "访问方式",
                items = addressingEntries.map { it.displayName },
                selectedIndex = addressingEntries.indexOf(spec?.addressing ?: S3Addressing.AUTO),
                onSelectedIndexChange = { index ->
                    val picked = addressingEntries.getOrNull(index) ?: return@RemoteFormPickerRow
                    handle.edit { setS3Addressing(picked) }
                },
            )
            RemoteFormDivider()
            RemoteFormSwitchRow(
                title = "信任所有 HTTPS 证书",
                checked = spec?.tlsVerify == false,
                onCheckedChange = { checked -> handle.edit { setS3TlsVerify(!checked) } },
                summary = "打开后不校验证书链与域名 —— 自签证书的对象存储需要它，代价是放弃中间人防护",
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

/** S3 的默认签名版本（`ProtocolSpec.S3Signature` 的默认值，这里只是把它写出来便于阅读）。 */
internal val S3_DEFAULT_SIGNATURE: S3Signature = S3Signature.V4

/**
 * S3 地址卡（Endpoint）。
 *
 * ## 为什么 Endpoint 有一个独立的本地文本状态
 *
 * `setS3EndpointValue(raw)` 会**立刻解析**并把 `spec.endpoint` 改写成规范形态
 * （`http://host:9000`）。如果每敲一个字符都调它，输入框显示的值会在
 * "用户正在敲的字符串"与"被规范化的字符串"之间来回跳（光标被打回、字符被吃掉）。
 * 这与 FTP 地址框"输入时不解析"是同一条约束，只是 S3 这边要自己持有本地文本。
 *
 * 提交时机：回车（IME Done）/ 失焦（点右侧解析图标）/ 粘进整条 URL。
 */
@androidx.compose.runtime.Composable
private fun s3AddressCard(handle: RemoteFormHandle) {
    val spec = handle.config.s3
    val initialText = remember(handle.config.id) {
        spec?.endpoint?.takeIf { it.isNotBlank() } ?: handle.config.host
    }
    var text by remember(handle.config.id) { mutableStateOf(initialText) }

    RemoteFormCard {
        RemoteFormRow(
            title = "服务地址",
            value = text,
            hint = "必填",
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Done,
            onValueChange = { value ->
                text = value
                if (value.contains("://")) {
                    handle.edit { setS3EndpointValue(value) }
                    text = handle.config.s3?.endpoint ?: value
                }
            },
            onImeAction = {
                handle.edit { setS3EndpointValue(text) }
                text = handle.config.s3?.endpoint.orEmpty()
            },
            trailing = {
                RemoteFormInlineAction(
                    symbol = CuSymbols.check,
                    contentDescription = "解析服务地址",
                    onClick = {
                        handle.edit { setS3EndpointValue(text) }
                        text = handle.config.s3?.endpoint.orEmpty()
                    },
                )
            },
        )
        if (handle.config.host.isNotBlank()) {
            RemoteFormDivider()
            RemoteFormInfoRow(title = "最终地址", value = handle.config.urlFor())
        }
        RemoteFormDivider()
        RemoteFormNote(
            text = "AWS 填 `https://s3.amazonaws.com`；MinIO / 自建填 `http://IP:9000`。" +
                "不带端口时按 scheme 补 443 / 80",
        )
    }
}
