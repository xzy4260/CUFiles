package com.cufiles.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.cufiles.core.SizeText
import com.cufiles.ui.browser.FileContextMenuState
import com.cufiles.ui.browser.PropertyRow
import com.cufiles.ui.browser.PackingBody
import com.cufiles.ui.browser.PackingDraft
import com.cufiles.ui.glass.CuGlassBottomSheet
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import com.cufiles.ui.glass.isGlassFeatureEnabled
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 文件操作和任务管理器共用同一份实时详情。关闭只隐藏窗口。 */
@Composable
fun FileTransferDetailHost(
    state: FileContextMenuState,
    modifier: Modifier = Modifier,
) {
    val id = state.detailFor
    if (id != null && id == state.inlineDeleteId) return
    // 正在跑的那一份（`runningOperations` 是数据层真值）。
    val running = id?.let { state.runningOperations[it] }
    // 终态快照：任务已从 `runningOperations` 摘掉，但详情还要显示 ~1.2s（判据③）。
    val finished = id?.let { key -> state.finishedTransfer?.takeIf { it.operation.id == key } }

    val current: TransferDetailSnapshot? = when {
        running != null -> TransferDetailSnapshot(
            operation = running,
            terminating = running.id in state.terminatingIds,
            finished = null,
        )
        // 结束态也要能画：`finished` 里带着**最后一次见到的** op（进度是 100% 那一帧）。
        finished != null -> TransferDetailSnapshot(
            operation = finished.operation,
            terminating = false,
            finished = finished,
        )
        else -> null
    }

    // 退场期间保留最后的内容，等底部面板完成退场再卸载。
    var lastHeld by remember { mutableStateOf<TransferDetailSnapshot?>(null) }
    SideEffect { if (current != null) lastHeld = current }
    val finishedId = finished?.operation?.id
    LaunchedEffect(finishedId) {
        if (finishedId == null) return@LaunchedEffect
        delay(TransferDetailHoldMillis)
        if (state.detailFor == finishedId) state.closeDetail()
    }
    val draft = state.packing
    var heldDraft by remember { mutableStateOf<PackingDraft?>(null) }
    SideEffect { if (draft != null || current != null) heldDraft = draft }
    val shown = current ?: lastHeld
    val packing = draft ?: heldDraft.takeIf { current == null }
    if (shown == null && packing == null) return
    CuTransferDetailSurface(
        show = current != null || draft != null,
        snapshot = shown,
        packing = packing,
        state = state,
        onDismiss = state::closeDetail,
        onDismissFinished = {
            if (state.detailFor == null && state.packing == null) {
                lastHeld = null
                heldDraft = null
            }
        },
        modifier = modifier,
    )
}

internal data class TransferDetailSnapshot(
    val operation: FileContextMenuState.RunningOperation,
    val terminating: Boolean,
    val finished: FileContextMenuState.FinishedTransfer?,
)

/** 库默认会降低手柄的不透明度。补足白色和浅色背景之间的对比，命中区域仍交给库。 */
internal fun Modifier.operationHandle() = drawWithContent {
    drawContent()
    val w = 46.dp.toPx()
    val h = 4.dp.toPx()
    val edge = 0.75.dp.toPx()
    val x = (size.width - w) / 2f
    val y = 10.dp.toPx()
    drawRoundRect(Color.Black.copy(alpha = 0.12f), Offset(x - edge, y - edge),
        Size(w + 2 * edge, h + 2 * edge), CornerRadius(h / 2f + edge))
    drawRoundRect(Color.White, Offset(x, y), Size(w, h), CornerRadius(h / 2f))
}

/** 操作详情使用库的下拉手势和遮罩，保留属性行。关闭不影响后台任务。 */
@Composable
internal fun CuTransferDetailSurface(
    show: Boolean,
    snapshot: TransferDetailSnapshot?,
    packing: PackingDraft?,
    state: FileContextMenuState,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    modifier: Modifier = Modifier,
    deleteContent: (@Composable () -> Unit)? = null,
) {
    val latestSnapshot by rememberUpdatedState(snapshot)
    val latestShow by rememberUpdatedState(show)
    val title = latestSnapshot?.let { transferDetailTitle(it.operation, it.finished) } ?: if (deleteContent != null) "删除" else "压缩"
    val latestDeleteContent by rememberUpdatedState(deleteContent)
    val latestDraft by rememberUpdatedState(packing)
    val body: @Composable () -> Unit = {
        val draft = latestDraft
        if (latestDeleteContent != null) latestDeleteContent?.invoke()
        else if (draft != null) PackingBody(draft, state, latestSnapshot)
        else latestSnapshot?.let { CuTransferDetailContent(snapshot = it) }
    }
    val host = LocalCuGlassMenuBackdropHost.current
    if (isGlassFeatureEnabled() && host != null) {
        Box {
            CuGlassBottomSheet(
                show = latestShow,
                title = title,
                backdrop = host.backdrop,
                onDismissRequest = onDismiss,
                onDismissed = onDismissFinished,
                modifier = modifier.operationHandle(),
                handleColor = Color.White,
                contentPadding = PaddingValues(bottom = 16.dp),
            ) { padding ->
                Box(Modifier.fillMaxWidth().padding(padding).padding(horizontal = 24.dp)) {
                    body()
                }
            }
        }
    } else {
        OverlayBottomSheet(
            show = latestShow,
            title = title,
            modifier = modifier.operationHandle(),
            dragHandleColor = Color.White,
            backgroundColor = MiuixTheme.colorScheme.surfaceVariant,
            allowDismiss = true,
            enableNestedScroll = true,
            onDismissRequest = onDismiss,
            onDismissFinished = onDismissFinished,
        ) {
            body()
        }
    }
}

@Composable
internal fun CuTransferDetailContent(snapshot: TransferDetailSnapshot, hasPackingHeader: Boolean = false) {
    val colors = MiuixTheme.colorScheme
    val op = snapshot.operation
    val finished = snapshot.finished
    val phase = transferDetailPhaseText(op.phase, snapshot.terminating)
    val status = transferDetailStatus(transferDetailTitle(op, finished), phase, finished?.summary)
    val fraction = transferDetailProgressFraction(op.bytesDone, op.bytesTotal, op.progressIndivisible)
    val liveProgress by animateFloatAsState(
        targetValue = (fraction ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(
            durationMillis = TransferDetailMetrics.ProgressAnimationMillis,
            easing = LinearEasing,
        ),
        label = "transferDetailProgress",
    )
    // 小文件可能比入场动画更早结束。终态直接采用最后一次实测进度，失败和取消不补满。
    val animatedProgress = if (finished == null) liveProgress else fraction ?: 0f
    // 长路径可滚动，回到内容顶部后继续下拉由面板接管。
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val maxBodyHeight = (windowHeight - 160.dp).coerceIn(80.dp, 560.dp)
    Column(if (hasPackingHeader) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().navigationBarsPadding()) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = maxBodyHeight)
                .verticalScroll(rememberScrollState()),
        ) {
            if (op.currentName.isNotBlank() && !hasPackingHeader) {
                Text(
                    text = op.currentName,
                    style = MiuixTheme.textStyles.body1,
                    color = colors.onSurface,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!op.delete && (finished == null || op.bytesTotal > 0 || op.bytesDone > 0)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (finished == null && status.isNotBlank()) status else "已传输",
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (op.bytesTotal > 0 || op.bytesDone > 0) {
                        Text(
                            text = if (op.bytesTotal > 0) transferDetailBytesText(op.bytesDone, op.bytesTotal)
                                else SizeText.formatSize(op.bytesDone),
                            style = MiuixTheme.textStyles.body2,
                            color = colors.onSurface,
                        )
                    }
                }
                LinearProgressIndicator(
                    progress = animatedProgress,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ProgressIndicatorDefaults.progressIndicatorColors(
                        foregroundColor = when {
                            finished?.failed == true -> colors.error
                            finished?.cancelled == true -> colors.onSurfaceVariantSummary
                            else -> colors.primary
                        },
                        backgroundColor = colors.secondaryContainer,
                    ),
                    height = 6.dp,
                )
                Spacer(Modifier.height(8.dp))
            }
            if (finished != null && status.isNotBlank()) {
                PropertyRow("结果", status, if (finished.failed) colors.error else colors.onSurface)
            }
            if (op.delete) {
                if (op.entrySummary.isNotBlank() && op.entrySummary != op.currentName) {
                    PropertyRow("类型", op.entrySummary)
                }
                PropertyRow("位置", op.fromPath)
            } else {
                PropertyRow("来源", op.fromPath)
                if (!hasPackingHeader) PropertyRow("目标", op.toPath)
                else if (finished == null && op.currentName != op.targetName) PropertyRow("当前文件", op.currentName)
            }
            if (finished == null) {
                Text(
                    text = "关闭后继续在后台运行，可在任务管理器查看",
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

internal const val TransferDetailHoldMillis: Long = 1200L

internal object TransferDetailMetrics {
    const val ProgressAnimationMillis: Int = 140
}

internal fun transferDetailPercentText(percent: Int): String? =
    if (percent < 0) null else "$percent%"

/**
 * 删除详情的**类型行**文案（**纯函数**，可单测）—— 0.1.42 t3。
 *
 * ## 为什么删除要有这一行（而不是把字节行删掉留空）
 *
 * 复制/移动那一行是「已传 X / Y」，它回答"传到哪了"。
 * 删除**没有**这个问题的答案（一次 unlink，没有分块），但它有**另一个**事实要说：
 * **删的是什么、多大**——那正是用户在破坏性操作前最该确认的东西。
 * ```
 * 文件   ⇒ "文件 · 41.6KB"
 * 目录   ⇒ "文件夹"（目录没有可信的字节数：`FileEntry.size` 对目录是 -1，
 *           见 `FileEntry.size` 的 KDoc；编一个"0B"或"计算中"都是在说没根据的话）
 * 大小未知 ⇒ 只写 "文件"（**不写** "文件 · 0B"：0 是一个具体值，会读成"空文件"）
 * ```
 * @param isDirectory 该条目是不是目录。
 * @param sizeBytes 文件字节数；目录或未知时传 `-1` / 任意（本函数对目录不看它）。
 */
internal fun transferDetailEntrySummary(isDirectory: Boolean, sizeBytes: Long): String = when {
    isDirectory -> EntrySummaryDirectoryLabel
    sizeBytes < 0L -> EntrySummaryFileLabel
    else -> "$EntrySummaryFileLabel · ${SizeText.formatSize(sizeBytes)}"
}

/** 类型行的两个名词（集中声明，便于与菜单 / 属性页对账）。 */
internal const val EntrySummaryFileLabel: String = "文件"

internal const val EntrySummaryDirectoryLabel: String = "文件夹"

/**
 * 已传 / 总量文案（**纯函数**，可单测）。
 *
 * `bytesTotal <= 0`（未知）时**不写分母** —— 写 `1.2MB / 0B` 或 `1.2MB / —`
 * 都会读成"总量是 0"，而那是错的。
 */
internal fun transferDetailBytesText(bytesDone: Long, bytesTotal: Long): String =
    if (bytesTotal <= 0L) {
        "已传输 ${SizeText.formatSize(bytesDone)}"
    } else {
        "${SizeText.formatSize(bytesDone)} / ${SizeText.formatSize(bytesTotal)}"
    }

/**
 * 进度条的**目标值**（**纯函数**，可单测）。
 *
 * @param progressIndivisible 本次传输的字节进度**不可分**（0.1.38 t7 / FAIL-2）：
 *   单文件传输时为 `true`（数据层 `LocalTransferEndpoint.writeFile` 写死
 *   `onChunk = { _ -> }` ⇒ 端点不报块级进度，`FileTransfer` 只在每个条目开始/完成时报一次
 *   ⇒ 传输期间 `bytesDone` 恒 0）。来源见 `RunningOperation.progressIndivisible`。
 * @return `null` ⇒ 库画**不确定态**（`LinearProgressIndicator(progress = null)`）。
 *
 * ## 为什么这里是"总量未知 **或** 进度不可分"两支（文档曾承诺两支，实现只做了前者）
 *
 * 0.1.38 实机 FAIL-2 实测：900MB 单文件传输期间**恒显示 `0%` ＋ `0B / 900MB`**，
 * 而文件确实在写。原因就是本函数**只判了 `bytesTotal <= 0`**：单文件的总量是**已知的**
 * （= 文件大小）⇒ 返回 `0f` ⇒ 确定态 0% ⇒ **假进度**（它在动，却显示 0%）。
 *
 * 本文件的 KDoc 早就写明"总量未知**或**进度不可分 ⇒ null"，实现漏了后半句
 * ⇒ 这类"文档承诺 > 实现"是最难发现的：**文档读起来是对的**。
 *
 * ## 为什么必须区分这两支（不能一律返回 `null`）
 *
 * | 情形 | `bytesTotal` | 可分？ | 正确表现 |
 * |---|---|---|---|
 * | 目录传输（含只含一个文件的目录） | 已知 | 可分 | **确定态**（0 → 0.5 → 1） |
 * | 单文件 | 已知（= 文件大小） | **不可分** | **不确定态**（不能画 0%） |
 * | 远端扫描期 | `-1` | —— | 不确定态 |
 *
 * ⚠️ 所以**不能**用 `bytesTotal > 0` 作为"可分"的依据 —— 单文件的总量就是大于 0 的。
 */
internal fun transferDetailProgressFraction(
    bytesDone: Long,
    bytesTotal: Long,
    progressIndivisible: Boolean = false,
): Float? = when {
    // 总量未知（远端扫描阶段的常态）⇒ 不知道 ⇒ 不确定态。
    bytesTotal <= 0L -> null
    // 总量已知但**进度不可推进**（单文件）⇒ 同样"不知道"⇒ 不确定态。
    //
    // ⚠️ 这一支若去掉 ⇒ 单文件回到"确定态 0%"（实机 FAIL-2 的原始症状）。
    progressIndivisible -> null
    else -> (bytesDone.toFloat() / bytesTotal.toFloat()).coerceIn(0f, 1f)
}

/**
 * 标题（**纯函数**，可单测）。
 *
 * - 运行中：直接用 `RunningOperation.label`（`"正在复制"` / `"正在移动"`，
 *   **不在这里另写一份动词** —— 两份文案必然漂移）；
 * - 已取消：`"已取消"`（**不能**写「已完成」：协作式取消会有"点了但还在收尾"的窗口，
 *   而那时说完成是**说谎**）；
 * - 已完成：`"已完成"`。
 */
internal fun transferDetailTitle(
    operation: FileContextMenuState.RunningOperation,
    finished: FileContextMenuState.FinishedTransfer?,
): String = when {
    finished == null -> operation.label
    finished.cancelled -> TransferDetailText.CancelledTitle
    // ⚠️ 失败 / 拒绝（`OperationOutcome.Refused`）**也不得**显示「已完成」：
    // 那时一项都没传成功，说完成是**说谎**（本轮反复修的就是这一类）。
    finished.failed -> TransferDetailText.FailedTitle
    // ── 0.1.38 t10：**有跳过**时标题不得是纯「已完成」 ──────────────────────
    //
    // ## 它修的缺陷（accept-037 实机，隔离目录）
    // ```
    // src/mid.bin = 60MB；dst/ 预置同名 mid.bin = 1000B（大小不同）
    // FileTransfer.kt:346-350  `if (target.stat(targetPath) != null) return Skip`   ⇒ 同名即跳过
    // 0.1.39 实测终态：「已完成」+「已传输 0B」+「**已复制 0 项，跳过 1 项**」
    // ```
    // ⇒ **同一屏里两个断言互相否定**：标题说"完成"，摘要说"一项都没复制"。
    //   比"某个数字不对"更严重 —— 用户会困惑"到底完成没有"。
    //   而错的是**标题**（声称完成），摘要（`report.summary()`）是**诚实的**。
    //
    // ## 🔴 为什么用 `skippedCount`，而不是让人去拼「已完成（1 项跳过）」
    // ```
    // "已完成（1 项跳过）" 把**"完成"放在最前** ——
    //   而"复制 0 项"时用户第一眼看到的正是"已完成" ⇒ 那恰恰是本缺陷的形态。
    // ```
    // ⇒ 所以"全跳过"时首词必须是**事实**（未复制），"跳过 N 项"作为原因跟在后面。
    //
    // ## ⚠️ 为什么 `copiedCount == 0` **只在这里**用（不能单独判"没做事"）
    //
    // `copied` 只统计**文件**、**不含目录**（`FileTransfer.kt:429-434` 目录走
    // `createDirectory` 后 `continue`，从不 `copied +=`）。所以：
    // ```
    // · 空目录            ⇒ copied=0, skipped=0 ⇒ 走 else ⇒「已完成」✅
    // · **只含子目录的目录** ⇒ copied=0, skipped=0 ⇒ 走 else ⇒「已完成」✅（建了真实目录）
    // · 全跳过            ⇒ copied=0, skipped=N ⇒「未复制（跳过 N 项）」
    // ```
    // ⇒ 若把 `copiedCount == 0` 提出来单独判"未复制"，空目录会显示
    //   「未复制（跳过 0 项）」—— 荒谬且是假报。**有守门 ③b 钉这一条。**
    finished.skippedCount > 0 && finished.copiedCount > 0 ->
        TransferDetailText.partialSkippedTitle(finished.skippedCount)
    finished.skippedCount > 0 ->
        TransferDetailText.allSkippedTitle(finished.skippedCount)
    else -> TransferDetailText.DoneTitle
}

/**
 * 阶段文案（**纯函数**，可单测）。
 *
 * 「正在终止…」**覆盖**数据层的 `phase`：用户点了终止之后必须**看得见**，
 * 而数据层的 `phase` 在协作式取消的窗口期内仍是「正在复制」。
 * 这与任务面板的口径**逐字一致**（`TaskStatusMetrics.TerminatingLabel`）——
 * 两处若漂移，用户会看到"面板说正在终止、详情说正在复制"。
 */
internal fun transferDetailPhaseText(phase: String, terminating: Boolean): String = when {
    terminating -> TransferDetailText.TerminatingLabel
    phase.isBlank() -> ""
    else -> phase
}

/** 完成后用结果替换阶段，避免同一个状态在标题和进度下方重复出现。 */
internal fun transferDetailStatus(title: String, phase: String, result: String?): String =
    (result ?: phase).takeUnless { it == title }.orEmpty()

internal object TransferDetailText {

    /** 完成标题。 */
    const val DoneTitle: String = "已完成"

    /** 取消标题（**谎报禁止**：只能说"已取消"，不能说"已完成"）。 */
    const val CancelledTitle: String = "已取消"

    /**
     * **删除**的运行中标题（0.1.42 t3，用户第 3 项）。
     *
     * ⚠️ 与复制/移动的 `RunningOperation.label`（「正在复制」/「正在移动」）同一档口吻：
     * 都是「正在 + 动词」。不要写成「删除中」——本工程其它运行中文案没有这个形态。
     */
    const val DeletingTitle: String = "正在删除"

    /**
     * **删除**的阶段文案（0.1.42 t3）。
     *
     * ## 为什么只有一个阶段（而复制有「正在统计/正在复制/正在校验」）
     *
     * 删除在数据层是**一次 `unlink` / 一次 `rm`**（`LocalTransferEndpoint.delete` :190、
     * `ShellFileRepository.delete` :557），**没有分阶段**。
     * ⇒ 编一个「正在扫描」或「正在校验」是**假的阶段**，只会让用户以为它在做别的事。
     * ⇒ 说「正在删除」就是这一动作的全部真相。
     */
    const val DeletingPhase: String = "正在删除"

    /**
     * 失败 / 被拒标题。
     *
     * `OperationOutcome.Refused`（能力拒绝 / 传输端点没接上）也走"结束"这条路径：
     * 任务从 `runningOperations` 里摘掉了，但**什么也没传**。
     * ⇒ 标题必须是「未完成」，不能落进「已完成」（那是**UI 说谎**）。
     */
    const val FailedTitle: String = "未完成"

    /**
     * **全跳过**的标题（0.1.38 t10）：一项文件都没复制，全部因"目标已存在"被跳过。
     *
     * ## 为什么首词是「未复制」而不是「已完成」/「已跳过」
     * ```
     * · 「已完成（N 项跳过）」⇒ 首词是"完成"，而"复制 0 项"时用户第一眼看到的
     *   正是"已完成" ⇒ **那恰恰是本缺陷的形态**（标题与摘要互相否定）
     * · 「已跳过」       ⇒ 读起来像"用户主动跳过"，而实际是**目标已存在**（系统行为）
     * ⇒ 「未复制（跳过 N 项）」：首词是**事实**（未复制），括号里是**原因**（跳过）
     * ```
     *
     * ⚠️ **不表扬做了多少**：若目录里还建了子目录，标题仍是「未复制」——
     * 因为"未复制"指**文件**没复制，是事实。**宁可少说，不可说错。**
     */
    fun allSkippedTitle(skipped: Int): String = "未复制（跳过 $skipped 项）"

    /**
     * **部分完成**的标题（0.1.38 t10）：复制了一些文件，同时也有被跳过的。
     *
     * ⚠️ 用「部分完成」而不是「已完成」：后者会掩盖"有一项没复制"这个事实。
     * 摘要（`report.summary()`）会给出精确的「已复制 N 项，跳过 M 项」，标题只做定性。
     */
    fun partialSkippedTitle(skipped: Int): String = "部分完成（跳过 $skipped 项）"

    /**
     * 终止中的过渡文案。
     *
     * ⚠️ **必须与任务面板的 `TaskStatusMetrics.TerminatingLabel` 逐字相同**：
     * 同一个任务在"面板"与"详情"两处显示不同文案，用户会以为其中一个卡住了。
     * 这里不直接引用那个常量 —— 它是 t4 要重做的组件的内部对象，
     * 万一重做时被改名，本文件会编译不过（耦合方向错误）。
     * ⇒ 各写一份 + 单测钉住"两处字面量相同、且都不是完成时"。
     */
    const val TerminatingLabel: String = "正在终止…"
}
