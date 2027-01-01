package com.cufiles.ui.remote

import androidx.compose.foundation.layout.navigationBarsPadding

import com.cufiles.ui.settings.CuSmallTitle as RemoteFormSection

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cufiles.data.PrivilegeLog
import com.cufiles.data.remote.RemoteFormState
import com.cufiles.data.remote.RemoteProbe
import com.cufiles.data.remote.RemoteProbeRunner
import com.cufiles.data.remote.RemoteProtocol
import com.cufiles.data.remote.SmbDialect
import com.cufiles.data.remote.SftpAuth
import com.cufiles.data.remote.HostKeyPolicy
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

/**
 * **网络存储配置界面** —— 0.1.22 全量重做（不是修改）。
 *
 * ## 这一版为什么把上一版整个扔掉
 *
 * 用户原话：
 *
 * > **那个界面必须全量按照那个txt重做，神经病谁要你基于上次的改了**
 *
 * 上一版（`1.7.x` 那份 968 行的 `RemoteCredentialForm.kt`）的病根被量化核实过：
 * **整个文件只有 1 处 `BasicComponent`**，其余全是自绘的 `Row { TextField(...) }`，
 * 所有字段塞进**同一张卡片**。实机截图的两个症状都由此而来：
 * 「在侧拉栏隐藏地址」被截断（标题列与值列挤在一张自绘行里抢宽度）、
 * 底部溢出、动作条上还压着「还需要填写：主机」。
 *
 * 也就是说：**它从来不是 miuix 的分组行界面**。所以这一版不复用它的任何一行代码，
 * 按 `ui/settings/SettingsScreen.kt` 的骨架重建：
 *
 * ```
 * SmallTitle(分组名) → Card { BasicComponent 行 · HorizontalDivider · BasicComponent 行 … }
 * ```
 *
 * ## 六个协议各自一份字段定义（任务硬要求）
 *
 * | 协议 | 文件 | 分组 |
 * |---|---|---|
 * | FTP / FTPS | `RemoteFtpForm.kt` | 地址 · 认证 · 路径与备注 · 选项 |
 * | SFTP | `RemoteSftpForm.kt` | 地址 · 认证 ·（密钥）· 路径与备注 · 选项 |
 * | SMB | `RemoteSmbForm.kt` | 地址 · 认证 · 共享 · 路径与备注 · 选项 |
 * | WebDAV | `RemoteWebDavForm.kt` | 地址 · 认证 · 路径与备注 · 选项 |
 * | S3 | `RemoteS3Form.kt` | 地址 · 认证 · 存储 · 选项 |
 *
 * 六个文件**共享**的只有"行壳"（`RemoteFormRow.kt`：卡片 / 行 / 分割线 / 输入框 / 选择器 /
 * 开关 / 动作行）。字段集合、默认值、灰字、分组**各写各的** —— 因为规格里它们确实不同。
 *
 * ## 为什么分组是"地址 / 认证 / 路径与备注 / 选项"
 *
 * 这套划分不是拍脑袋，是把规格的字段按**用户填表时的心理顺序**分堆：
 *
 * 1. **地址**：必填、只有一个框、粘一条 URL 就能自动拆 ⇒ 单独一张卡，永远第一屏可见；
 * 2. **认证**：用户名 / 密码 / 域 / 登录方式 ⇒ "我是谁"；
 * 3. **路径与备注**：都是可空、都不影响握手 ⇒ "连上之后去哪"；
 * 4. **选项**：编码 / 传输模式 / 加密模式 / 两个开关 ⇒ "行为偏好"，
 *    全是选择器与胶囊开关（**没有文本输入**），观感上自成一类。
 *
 * 一个协议 3~4 张卡，每张 2~3 行 ⇒ 一屏能看到 6~8 行，滚一屏就能到底。
 * 上一版把所有字段塞一张卡（8~9 行 + 高级折叠），所以永远"看不全"。
 *
 * ## 底部动作条：测试 / 取消 / 保存（规格第 1 行逐字要求）
 *
 * 三个按钮在 **`weight(1f)` 之外**（见 [RemoteFormActionBar] 的注释）：
 * 滚动区变小只是让中间那块能滚，动作条拿自己的固有高度、**永远可见**。
 * 这修掉了上一版"滚到底才看得到保存"的问题。
 *
 * @param handle 表单持有者（`rememberRemoteFormHandle` / `rememberTemporaryFormHandle`）。
 * @param contentPadding 外壳给的顶部 / 底部安全区（浮窗顶栏 + 底部留白）。
 * @param onDismiss 取消 / 关闭。**保存成功后也会调它**（外壳只有一个"关掉"出口）。
 */
@Composable
fun RemoteCredentialForm(
    handle: RemoteFormHandle,
    listState: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(bottom = 8.dp),
    onDismiss: () -> Unit = {},
    /**
     * 结果提示（0.1.23 用户第 7 条：**三种结果都要 toast**）。
     *
     * 由外壳接到宿主页面的 Snackbar（`BrowserScreen` 的 `messageSink`）；
     * 默认空实现，保证 `@Preview` / 单测不需要真 Snackbar。
     */
    onToast: (String) -> Unit = {},
) {
    val state = handle.state
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    // 内置私钥选择器（规格第 25 行：**不用系统原生文件选择器**）。
    var keyPickerVisible by remember { mutableStateOf(false) }
    val onKeyPicked = rememberKeyImportAction(handle) { keyPickerVisible = false }

    Column(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .overScrollVertical(),
            contentPadding = contentPadding,
            overscrollEffect = null,
        ) {
            when (handle.config.protocol) {
                RemoteProtocol.FTP,
                RemoteProtocol.FTPS,
                -> ftpFormRows(handle, handle.config.protocol)

                RemoteProtocol.SFTP -> sftpFormRows(handle) { keyPickerVisible = true }

                RemoteProtocol.SMB -> smbFormRows(handle) {
                    browseSmbShares(handle, scope, context)
                }

                RemoteProtocol.WEBDAV -> webDavFormRows(handle)

                RemoteProtocol.S3 -> s3FormRows(handle)
            }

            // ── 高级（规格没列、但连接必需的那几项）──────────────────────
            advancedCard(handle, handle.config.protocol)

            // ── 删除入口：**0.1.23 起从编辑弹窗里移除** ─────────────────────
            //
            // 用户原话：「**弹出的编辑网络存储去除底下的删除选项**」。
            //
            // 删除这条记录的能力**没有**消失，它挪到了侧栏：右滑一条网络存储会露出
            // 「删除 / 编辑」两个图标（`SidebarNetwork.kt` 的那条链已经是实机验证过的）。
            // 之所以要做这个"入口搬家"，是因为底部那条整宽红色按钮在编辑表单里
            // 离「保存」只有一步之遥 —— 一次误触就是不可撤销的删除，而且它长得
            // 比保存还显眼。危险动作放回它该在的地方（列表上的手势），
            // 表单里只留「测试 / 取消 / 保存」三个按钮。
            //
            // ⚠️ 因此这里**没有** `if (!handle.isNew) { item(key = "delete") … }` 了。
            // 编辑态与新建态的表单结构现在完全一致（除标题与预填值）。

            // 收尾留白：最后一张卡不要贴住动作条。
            item(key = "tail") { Spacer(Modifier.height(10.dp)) }
        }

        // ── 底部三按钮（**不在滚动内容里**，永远可见）────────────────────
        RemoteFormActionBar(
            handle = handle,
            scope = scope,
            context = context,
            onDismiss = onDismiss,
            onToast = onToast,
        )
    }

    // ── 测试悬窗（规格：完成后**不自动关闭**）─────────────────────────
    RemoteProbeDialog(
        report = state.probeReport,
        onDismiss = { handle.edit { dismissProbeReport() } },
    )

    // ── 内置密钥选择器（导入前先置空再填充，见 rememberKeyImportAction）──
    KeyFilePickerDialog(
        visible = keyPickerVisible,
        onPicked = onKeyPicked,
        onDismiss = { keyPickerVisible = false },
    )
}

// ═══════════════════════════════ 高级（可选） ═══════════════════════════════

/**
 * 「高级」分组 —— 规格**没有**列、但连接真实世界必需的少数几项。
 *
 * ## 为什么要留这一块（而不是干脆删掉）
 *
 * 六份规格是"字段清单"，但有几项会**直接决定能不能连上**，而且没有"永远正确的默认值"：
 *
 * | 项 | 协议 | 不给用户的后果 |
 * |---|---|---|
 * | SMB 方言 | SMB | 老 NAS 只开 SMB1 ⇒ 必须让用户看到并知道"本客户端不支持 SMB1"；本项默认 [SmbDialect.AUTO]，选到 SMB1 会明确报错而不是静默超时 |
 * | 主机密钥策略 | SFTP | 首次连接的 TOFU 确认、以及"指纹变了要拒绝"这条安全行为 |
 * | 连接超时 | 全部 | 跨公网的 NAS 默认超时偏短，用户会以为是密码错 |
 *
 * ## 为什么默认**收起**
 *
 * 规格里没有这些项 ⇒ 一打开界面就该只看到规格那几行。收起状态下它们占**一行**
 * （「高级设置」可点行），点开才展开子行。这样"按规格重做"与"真实可连接"
 * 两件事同时成立，且用户一眼能看出"哪些是规格要的、哪些是我加的"。
 */
private fun LazyListScope.advancedCard(handle: RemoteFormHandle, protocol: RemoteProtocol) {
    item(key = "advanced-title") { RemoteFormSection("高级（可选）") }
    item(key = "advanced") {
        RemoteFormCard {
            RemoteFormActionRow(
                title = if (handle.state.advancedExpanded) "收起高级设置" else "展开高级设置",
                summary = advancedSummary(protocol),
                // 0.1.65：同一枚右箭头随展开态旋转 0 → -90°（动画在 RemoteFormActionRow 里），
                // 不再直接切换两个符号。
                symbol = CuSymbols.chevronForward,
                symbolRotation = if (handle.state.advancedExpanded) -90f else 0f,
                onClick = { handle.edit { toggleAdvanced() } },
            )
            // ── 0.1.23 用户第 5 条：展开高级设置要有动画 ─────────────────────
            //
            // 用户原话：「**展开高级设置要有动画**」。
            //
            // 上一版是裸 `if (handle.state.advancedExpanded) { … }` —— 子行在同一帧
            // 出现/消失，卡片高度**瞬变**，下面的内容（以及动作条）整体跳一下。
            //
            // 改用 `AnimatedVisibility` + `expandVertically/shrinkVertically`：
            // 高度从 0 长到内容高度，`fadeIn/fadeOut` 让文字不是"啪"地出现。
            // 两条 spec 都取 `Motion.stateChange()` —— 与「还需要填写」提示行、
            // 眼睛切换、协议浮层用的是**同一个**动画令牌，不另调一个时长。
            //
            // ⚠️ 为什么放在 `RemoteFormCard` 内部而不是包住整张卡：卡片本身
            // （圆角 + 底色）必须一直在，动画只作用于"卡片的子行"。包住整张卡会让
            // 圆角在高度为 0 时塌成一条线，看起来像卡片闪了一下。
            AnimatedVisibility(
                visible = handle.state.advancedExpanded,
                enter = expandVertically(Motion.stateChange()) + fadeIn(Motion.stateChange()),
                exit = shrinkVertically(Motion.stateChange()) + fadeOut(Motion.stateChange()),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    RemoteFormDivider()
                    when (protocol) {
                        RemoteProtocol.SMB -> advancedSmbRows(handle)
                        else -> Unit
                    }
                    RemoteFormRow(
                        title = "连接超时",
                        value = (handle.config.connectTimeoutMs / 1000).toString(),
                        hint = "秒",
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                        onValueChange = { value ->
                            val seconds = value.toIntOrNull() ?: return@RemoteFormRow
                            handle.edit { setConnectTimeoutSeconds(seconds) }
                        },
                    )
                }
            }
        }
    }
}

/** 「高级设置」那一行的副标题：只说**这个协议**有什么可改的，不列别的协议。 */
private fun advancedSummary(protocol: RemoteProtocol): String = when (protocol) {
    RemoteProtocol.SMB -> "SMB 方言 / 连接超时"
    // 0.1.23 用户第 6 条：SFTP 高级里**只剩**「连接超时」了 ——
    // 「主机密钥策略」与「认证细节」两项已按用户要求整体移除（"每次都接受"），
    // 副标题跟着改，否则它会指着一个不存在的选项。
    else -> "连接超时"
}

@Composable
private fun advancedSmbRows(handle: RemoteFormHandle) {
    val dialects = SmbDialect.entries
    RemoteFormPickerRow(
        title = "SMB 方言",
        items = dialects.map { it.displayName },
        selectedIndex = dialects.indexOf(handle.config.smb?.dialect ?: SmbDialect.AUTO),
        onSelectedIndexChange = { index ->
            val picked = dialects.getOrNull(index) ?: return@RemoteFormPickerRow
            handle.edit { setSmbDialect(picked) }
        },
        summary = "本客户端只有 SMB2/3 实现；显式选 SMB1 会得到明确报错，而不是超时",
    )
}

// ═══════════════════════════════ 底部动作条 ═══════════════════════════════

/**
 * 底部固定动作条：**测试 / 取消 / 保存**（规格第 1 行逐字要求）。
 *
 * ## 为什么它必须在这两个东西之间（`Column` 的第二个孩子）
 *
 * 结构是 `Column { LazyColumn(weight(1f)); 本动作条 }`：动作条**拿固有高度**，
 * 滚动区拿剩下的。所以：
 * - 动作条**永远在最下面可见**（用户不用滚到底找保存 —— 上一版就是要滚到底）；
 * - 内容再多也只是"中间那块变小"，滚动照样能到最后一行；
 * - 键盘弹起时外壳（`CuMorphPopup`）把面板高度压到 `ime` 之上，
 *   动作条跟着上移，**不会**被键盘压住（外壳那条链路见 `ui/glass/CuMorphPopup.kt`）。
 *
 * ## 测试按钮为什么**不**跟着 `canSave` 变灰
 *
 * 规格：「用当前填充数据测试访问」—— 填一半也能测，而且**正是**用来定位还差什么。
 * 灰掉的测试按钮会让用户以为"必须先填对才能测"，那恰好是最需要测的时候。
 *
 * ## 保存为什么不弹错误
 *
 * 缺必填时它**灰着**，上方一行小字直接说「还需要填写：X、Y」。
 * 这比"点了报错"少一次无效操作，也解释了为什么灰 —— 上一版把这行字
 * 画在动作条**里面**，把动作条顶高了、在小屏上挤掉按钮；这一版它是动作条上方
 * 的一条窄提示，缺项时才有高度（`AnimatedVisibility`）。
 */
@Composable
private fun RemoteFormActionBar(
    handle: RemoteFormHandle,
    scope: kotlinx.coroutines.CoroutineScope,
    context: android.content.Context,
    onDismiss: () -> Unit,
    onToast: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val state = handle.state
    val probing = state.probeReport?.running == true
    val canSave = handle.canSave
    val missing = handle.missingFields

    Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
        AnimatedVisibility(
            visible = !canSave && missing.isNotEmpty(),
            enter = expandVertically(Motion.stateChange()) + fadeIn(Motion.stateChange()),
            exit = shrinkVertically(Motion.stateChange()) + fadeOut(Motion.stateChange()),
        ) {
            Text(
                text = "还需要填写：" + missing.joinToString("、"),
                style = MiuixTheme.textStyles.footnote2,
                color = colors.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            )
        }
        handle.unsupportedReason?.let { reason ->
            Text(
                text = reason,
                style = MiuixTheme.textStyles.footnote2,
                color = colors.error,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // ── 测试：用**当前填充数据**真连一次，结果进悬窗（不自动关闭）──
            Button(
                onClick = {
                    if (probing) return@Button
                    val startedAt = System.currentTimeMillis()
                    handle.edit { startProbe(handle.state.config.urlFor(), startedAt) }
                    val snapshot = handle.state.config
                    val credentials = handle.state.credentials
                    scope.launch {
                        RemoteProbeRunner.run(
                            context = context,
                            config = snapshot,
                            credentials = credentials,
                            onUpdate = { index, status, detail ->
                                handle.state.updateProbeStep(index, status, detail)
                                handle.bump()
                            },
                            // ── 0.1.23 用户第 7 条：终态一定要 (a) 停转圈 (b) 出 toast ──
                            //
                            // `onFinished` 由 `RemoteProbeRunner` 的**唯一收尾点**调用，
                            // 因此成功 / 失败 / 超时三种情况都会走到这里，各弹一条：
                            //   · 成功 → 「测试成功：根目录 /root」
                            //   · 失败 → 「<步骤名>失败：<原因>」（如「读取根目录失败：…」）
                            //   · 超时 → 协议层把 timeout 翻译成某一步的失败，同样带上步骤名
                            //
                            // 转圈本身读 `state.probeReport?.running`，而收尾点已经保证
                            // `finishedAt` 被盖上 ⇒ 这里的 `handle.bump()` 会立刻让它停。
                            onFinished = { finalReport ->
                                handle.state.applyProbeFinished(finalReport)
                                handle.bump()
                                onToast(RemoteProbe.summaryLine(finalReport))
                            },
                        )
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    color = colors.surfaceContainerHigh,
                    contentColor = colors.primary,
                ),
                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 空闲时是一朵云（"连过去看看"），测试中换成转动的心跳图标。
                    // **不要**空闲也用 `Cycle`：它长得像输入法/加载指示器，
                    // 用户会以为"这个按钮一直在转，是不是已经点过了"（实机截图确认过）。
                    val spin by androidx.compose.animation.core.animateFloatAsState(
                        targetValue = if (probing) 360f else 0f,
                        animationSpec = androidx.compose.animation.core.tween(
                            durationMillis = 700,
                            easing = androidx.compose.animation.core.LinearEasing,
                        ),
                        label = "probeSpin",
                    )
                    CuIcon(
                        symbol = if (probing) CuSymbols.sync else CuSymbols.cloud,
                        contentDescription = null,
                        size = 16.dp,
                        modifier = Modifier.graphicsLayer { rotationZ = spin },
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (probing) "测试中…" else "测试",
                        style = MiuixTheme.textStyles.button,
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            // ── 取消：与外壳的"叉 / 返回 / 点遮罩"完全同一条路径 ──────────
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    color = colors.surfaceContainerHigh,
                    contentColor = colors.onSurface,
                ),
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
            ) {
                Text(text = "取消", style = MiuixTheme.textStyles.button)
            }

            // ── 保存：凭证先写 Keystore 再写配置（见 RemoteFormHandle.save）──
            Button(
                onClick = {
                    handle.save { saved ->
                        onDismiss()
                        PrivilegeLog.debug("RemoteForm", "已保存网络存储：${saved.redacted().displayName}")
                    }
                },
                enabled = canSave,
                colors = ButtonDefaults.buttonColorsPrimary(),
                insideMargin = PaddingValues(horizontal = 20.dp, vertical = 9.dp),
            ) {
                Text(text = "保存", style = MiuixTheme.textStyles.button)
            }
        }
    }
}

// ═══════════════════════════════ SMB 共享探测 ═══════════════════════════════

/**
 * 「浏览共享」：用当前地址与凭证真连一次，把共享名枚举出来。
 *
 * 与「测试」的区别是目的：测试是**给用户看结论**（步骤悬窗），
 * 浏览共享是**帮用户填字段**（结果变成一排可点的行，写回 `spec.share`）。
 *
 * 放在 `ui/remote` 里（而不是 `data/remote`）是因为它只服务这一个界面：
 * 真实实现走 `RemoteProbeRunner` 之外的 `RemoteClient.listShares` 路径，
 * 临时凭证 ref 用完即删（不落存档），见下面的 `finally`。
 */
private fun browseSmbShares(
    handle: RemoteFormHandle,
    scope: kotlinx.coroutines.CoroutineScope,
    context: android.content.Context,
) {
    if (handle.state.discoveringShares) return
    handle.edit { markDiscoveringShares(true) }
    scope.launch {
        val outcome = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val config = handle.state.config
            if (config.host.isBlank()) {
                Result.failure(IllegalStateException("还没有填地址，无法枚举共享"))
            } else {
                // 共享探测要**真凭证**：走临时 ref（`SecureCredentialStore`），用完即删。
                // 直接把密码塞进 config 是做不到的 —— `RemoteConfig` 结构上没有密码字段
                // （凭证真值只在 Keystore 里，见 `data/remote/RemoteCredentials.kt`）。
                val tempRef = com.cufiles.data.remote.CredentialRef.newRef()
                val saved = com.cufiles.data.remote.SecureCredentialStore.save(tempRef, handle.state.credentials)
                val probeConfig = config.withCredential(tempRef, handle.state.credentials.state())
                try {
                    val client = com.cufiles.data.remote.SmbRemoteClient(probeConfig)
                    client.listShares()
                        .map { browse -> browse.items }
                        .also { runCatching { client.close() } }
                } finally {
                    runCatching { if (saved) com.cufiles.data.remote.SecureCredentialStore.remove(tempRef) }
                }
            }
        }
        handle.edit {
            outcome.fold(
                onSuccess = { shares -> onSharesDiscovered(shares) },
                onFailure = { error -> onDiscoverFailed(error.message ?: "枚举共享失败") },
            )
        }
    }
}

/** 供 `rememberKeyImportAction` 之外的调用点复用的空动作（避免 lambda 每帧新建）。 */
internal val RemoteFormNoOp: () -> Unit = {}
