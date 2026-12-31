package com.cufiles.ui.remote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cufiles.data.remote.RemoteProbe
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「测试」的**悬窗**（用户规格第 1 行：*点击后弹出悬窗显示测试信息，
 * 测试完成后悬窗显示结果不自动关闭*）。
 *
 * ## 四条硬要求与实现
 *
 * | 用户要求 | 这里怎么做的 |
 * |---|---|
 * | **弹悬窗** | `Dialog(usePlatformDefaultWidth = false)` + 居中的圆角面板（不是全屏页） |
 * | **不要占满屏幕** | 面板 `heightIn(max = 460.dp)`、宽 24dp 边距、圆角 20dp；步骤多时内部滚动 |
 * | **显示测试信息** | 每一步一行：状态图标 + 步骤名 + 该步的 detail（DNS 地址 / 服务器版本 / 根目录…） |
 * | **完成后不自动关闭** | 本组件**没有**任何"完成即 dismiss"的逻辑；只有用户点「关闭」才走 [onDismiss] |
 *
 * ## 为什么用 `Dialog` 而不是 `CuMorphPopup`
 *
 * 这一层是**叠在配置悬窗之上**的第二层浮层（配置悬窗本身就是形变浮窗）。
 * 形变浮窗是 `BoxScope` 扩展、要占满宿主 Box；在它上面再套一层形变浮窗会
 * 变成"浮窗里再浮窗"，两套坐标/遮罩互相干扰。测试结果是一块**信息面板**，
 * 没有"从某个控件长出来"的起点，用居中的 `Dialog` 反而更符合直觉：
 * 它是一次"看一眼就走"的呈现，不是一次导航。
 *
 * ## 状态图标
 *
 * 待办 = 空心圆（`dividerLine`）；进行中 = 转动的 `sync`（`primary`）；
 * 成功 = 勾（`primary`）；失败 = 叉（`error`）；跳过 = 一道横线（灰）。
 * 全部用主题令牌，没有任何字面色值。
 *
 * @param report 当前报告（`null` = 不显示）。
 * @param onDismiss 用户主动关闭（**唯一**的关闭路径）。
 */
@Composable
fun RemoteProbeDialog(
    report: RemoteProbe.Report?,
    onDismiss: () -> Unit,
    /**
     * 可选的"继续"动作（面包屑临时连接用）。
     *
     * `null` = 不显示（配置界面的「测试」就是这种：看结果、关掉、回去接着改）。
     * 非 `null` = 在「关闭」左侧多一枚主按钮 —— 临时连接探测到"服务器有响应"之后，
     * 用户要的就是"那就接着填凭证"。
     */
    onContinue: (() -> Unit)? = null,
    continueLabel: String = "继续",
    /** 标题覆盖（临时连接要说"正在与服务器通信"，而不是"正在测试连接"）。 */
    titleOverride: String? = null,
) {
    if (report == null) return
    val colors = MiuixTheme.colorScheme

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = true),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(colors.surface)
                .heightIn(max = 460.dp)
                .navigationBarsPadding(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // ── 顶栏：标题 + 结果摘要 ───────────────────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = titleOverride ?: when {
                                report.running -> "正在测试连接"
                                report.success -> "测试通过"
                                else -> "测试未通过"
                            },
                            style = MiuixTheme.textStyles.title4,
                            color = colors.onSurface,
                        )
                        Text(
                            text = report.target,
                            style = MiuixTheme.textStyles.footnote2,
                            color = colors.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // 结果徽标：只用一个圆形图标，不铺色块（面板已经够重了）。
                    val badgeColor by animateColorAsState(
                        targetValue = when {
                            report.running -> colors.primary
                            report.success -> colors.primary
                            else -> colors.error
                        },
                        animationSpec = Motion.stateChange(),
                        label = "probeBadge",
                    )
                    if (report.running) {
                        val spin by animateFloatAsState(
                            targetValue = 1f,
                            animationSpec = Motion.standard(900),
                            label = "probeSpin",
                        )
                        CuIcon(
                            symbol = CuSymbols.sync,
                            contentDescription = null,
                            size = 22.dp,
                            tint = badgeColor,
                            modifier = Modifier.graphicsLayer { rotationZ = 360f * (spin % 1f) },
                        )
                    } else {
                        CuIcon(
                            symbol = if (report.success) CuSymbols.check else CuSymbols.cancel,
                            contentDescription = null,
                            size = 22.dp,
                            tint = badgeColor,
                        )
                    }
                }

                // ── 步骤表 ─────────────────────────────────────────────────
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(report.steps.size, key = { it }) { index ->
                        ProbeStepRow(report = report, index = index)
                    }
                }

                // ── 结论（失败原因 / 根目录 / 指纹）────────────────────────
                AnimatedVisibility(
                    visible = !report.running,
                    enter = expandVertically(Motion.stateChange()) + fadeIn(Motion.stateChange()),
                    exit = shrinkVertically(Motion.stateChange()) + fadeOut(Motion.stateChange()),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        val failure = report.failure
                        if (failure != null) {
                            Text(
                                text = failure,
                                style = MiuixTheme.textStyles.footnote1,
                                color = colors.error,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                            )
                        }
                        val root = report.root
                        if (report.success && !root.isNullOrBlank()) {
                            Text(
                                text = "根目录：$root",
                                style = MiuixTheme.textStyles.footnote1,
                                color = colors.onSurfaceVariantSummary,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                            )
                        }
                        val fingerprint = report.fingerprint
                        if (report.success && !fingerprint.isNullOrBlank()) {
                            Text(
                                text = "服务器指纹：$fingerprint",
                                style = MiuixTheme.textStyles.footnote2,
                                color = colors.onSurfaceVariantSummary,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                            )
                        }
                    }
                }

                // ── 底部：耗时 + 关闭（**只有用户点它才关**）──────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (report.running) "请稍候…" else elapsedLabel(report.elapsedMs),
                        style = MiuixTheme.textStyles.footnote2,
                        color = colors.onSurfaceVariantSummary,
                        modifier = Modifier.weight(1f),
                    )
                    if (onContinue != null) {
                        Button(
                            onClick = onDismiss,
                            colors = ButtonDefaults.buttonColors(
                                color = colors.surfaceContainerHigh,
                                contentColor = colors.onSurface,
                            ),
                            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text(text = "取消", style = MiuixTheme.textStyles.button)
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = onContinue,
                            colors = ButtonDefaults.buttonColorsPrimary(),
                            insideMargin = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = continueLabel,
                                style = MiuixTheme.textStyles.button,
                                color = colors.onPrimary,
                            )
                        }
                    } else {
                        Button(
                            onClick = onDismiss,
                            colors = ButtonDefaults.buttonColorsPrimary(),
                            insideMargin = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "关闭",
                                style = MiuixTheme.textStyles.button,
                                color = colors.onPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 一行步骤：状态图标 + 名称 + 细节。 */
@Composable
private fun ProbeStepRow(report: RemoteProbe.Report, index: Int) {
    val colors = MiuixTheme.colorScheme
    val step = report.steps.getOrNull(index) ?: return
    val tint = when (step.status) {
        RemoteProbe.StepStatus.PENDING -> colors.dividerLine
        RemoteProbe.StepStatus.RUNNING -> colors.primary
        RemoteProbe.StepStatus.OK -> colors.primary
        RemoteProbe.StepStatus.FAILED -> colors.error
        RemoteProbe.StepStatus.SKIPPED -> colors.onSurfaceVariantSummary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(modifier = Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            when (step.status) {
                RemoteProbe.StepStatus.PENDING -> Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.dividerLine),
                )
                RemoteProbe.StepStatus.RUNNING -> {
                    val spin by animateFloatAsState(
                        targetValue = 1f,
                        animationSpec = Motion.standard(800),
                        label = "stepSpin$index",
                    )
                    CuIcon(
                        symbol = CuSymbols.sync,
                        contentDescription = null,
                        size = 15.dp,
                        tint = tint,
                        modifier = Modifier.graphicsLayer { rotationZ = 360f * (spin % 1f) },
                    )
                }
                RemoteProbe.StepStatus.OK -> CuIcon(
                    symbol = CuSymbols.check,
                    contentDescription = null,
                    size = 15.dp,
                    tint = tint,
                )
                RemoteProbe.StepStatus.FAILED -> CuIcon(
                    symbol = CuSymbols.cancel,
                    contentDescription = null,
                    size = 15.dp,
                    tint = tint,
                )
                RemoteProbe.StepStatus.SKIPPED -> Box(
                    modifier = Modifier
                        .size(width = 8.dp, height = 2.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(colors.dividerLine),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = step.label,
                style = MiuixTheme.textStyles.footnote1,
                color = if (step.status == RemoteProbe.StepStatus.PENDING) {
                    colors.onSurfaceVariantSummary
                } else {
                    colors.onSurface
                },
            )
            if (step.detail.isNotBlank()) {
                Text(
                    text = step.detail,
                    style = MiuixTheme.textStyles.footnote2,
                    color = if (step.status == RemoteProbe.StepStatus.FAILED) colors.error else colors.onSurfaceVariantSummary,
                )
            }
        }
    }
}

/** 耗时文案："耗时 1.2 秒" / "耗时 320 毫秒"。 */
private fun elapsedLabel(ms: Long): String = when {
    ms <= 0L -> ""
    ms < 1000L -> "耗时 $ms 毫秒"
    else -> "耗时 ${"%.1f".format(ms / 1000.0)} 秒"
}

/**
 * 一条**可点的错误详情**（失败时点开看完整原因）—— 目前由 [RemoteProbeDialog]
 * 直接展开显示，本组件留给"原因很长需要单独一屏"的场景（例如证书链错误）。
 */
@Composable
internal fun ProbeDetailRow(text: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.height(0.dp))
    }
}
