package com.cufiles.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cufiles.theme.CuToastTokens
import com.cufiles.ui.Motion
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 提示语义。绝大多数调用是纯确认，不需要任何符号。 */
enum class CuToastTone { Plain, Success, Error }

/** `showToast` 的结束原因。 */
enum class CuToastResult { Dismissed, ActionPerformed }

/** 队列中的一条提示（内部数据；调用方只通过 [CuToastHostState] 交互）。 */
internal data class CuToastEntry(
    val id: Long,
    val message: String,
    val tone: CuToastTone,
    val actionLabel: String?,
    val durationMillis: Long,
    val result: CompletableDeferred<CuToastResult>,
)

/**
 * CUFiles 专属「轻墨 Ink Capsule」Toast 的宿主状态（0.1.67）。
 *
 * 与库 `SnackbarHostState` 的调用形态相近：
 * - [showToast] 挂起直到本条被超时/动作/主动关闭；
 * - 多条并发调用按顺序排队（同一时刻只显示一条）；
 * - [dismissCurrent] 立刻结束当前条（用于「再按一次退出」这类先清旧再发新的场景）。
 *
 * 退场期间（[CuToastTokens.ExitMillis]）当前条已置空但 `exiting=true`，此时新请求
 * 进入等待队列；宿主播完退场后调 [onExitFinished] 推进到下一条。
 */
@Stable
class CuToastHostState {
    private val lock = Any()
    private val pending = ArrayDeque<CuToastEntry>()
    private var nextId = 0L
    private var exiting = false

    internal var currentEntry by mutableStateOf<CuToastEntry?>(null)
        private set

    suspend fun showToast(
        message: String,
        actionLabel: String? = null,
        tone: CuToastTone = CuToastTone.Plain,
        durationMillis: Long = if (actionLabel != null) {
            CuToastTokens.ActionDurationMillis
        } else {
            CuToastTokens.ShortDurationMillis
        },
    ): CuToastResult {
        val entry = synchronized(lock) {
            val created = CuToastEntry(
                id = ++nextId,
                message = message,
                tone = tone,
                actionLabel = actionLabel,
                durationMillis = durationMillis,
                result = CompletableDeferred(),
            )
            if (currentEntry == null && !exiting) {
                currentEntry = created
            } else {
                pending.addLast(created)
            }
            created
        }
        return entry.result.await()
    }

    /** 关闭当前正在显示的提示（若有）。 */
    fun dismissCurrent() {
        synchronized(lock) {
            val current = currentEntry ?: return
            finishLocked(current, CuToastResult.Dismissed)
        }
    }

    internal fun timeout(id: Long) {
        synchronized(lock) {
            val current = currentEntry ?: return
            if (current.id != id) return
            finishLocked(current, CuToastResult.Dismissed)
        }
    }

    internal fun performAction(id: Long) {
        synchronized(lock) {
            val current = currentEntry ?: return
            if (current.id != id) return
            finishLocked(current, CuToastResult.ActionPerformed)
        }
    }

    internal fun onExitFinished() {
        synchronized(lock) {
            exiting = false
            if (currentEntry == null) {
                currentEntry = pending.removeFirstOrNull()
            }
        }
    }

    private fun finishLocked(entry: CuToastEntry, result: CuToastResult) {
        currentEntry = null
        exiting = true
        entry.result.complete(result)
    }
}

/**
 * 全应用统一的 Toast 宿主（0.1.67）。
 *
 * 放在 `Scaffold(snackbarHost = { CuToastHost(state) })` 里时由 Scaffold 自动摆在
 * 底栏 / 导航条上方；自己额外给 [Modifier.align] 时（如导航层根 Box）需自行处理
 * 底部安全区。宿主内部再留 [CuToastTokens.HostBottomPadding]（12dp）。
 */
@Composable
fun CuToastHost(
    state: CuToastHostState,
    modifier: Modifier = Modifier,
) {
    val entry = state.currentEntry
    var displayed by remember { mutableStateOf<CuToastEntry?>(null) }

    // 当前条切换：入场前记住内容；退场时保留内容 120ms 播完淡出，再让状态推进。
    LaunchedEffect(entry) {
        if (entry != null) {
            displayed = entry
        } else {
            if (displayed != null) delay(CuToastTokens.ExitMillis.toLong())
            state.onExitFinished()
            displayed = null
        }
    }

    // 停留计时从当前条真正显示开始；新条替换会重启。
    LaunchedEffect(entry?.id) {
        val shown = entry ?: return@LaunchedEffect
        delay(shown.durationMillis)
        state.timeout(shown.id)
    }

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = entry != null,
            enter = fadeIn(tween(CuToastTokens.EnterFadeMillis)) + scaleIn(
                animationSpec = Motion.folme(damping = 0.9f, response = 0.28f),
                initialScale = CuToastTokens.EnterInitialScale,
                transformOrigin = TransformOrigin(0.5f, 0.5f),
            ),
            exit = fadeOut(tween(CuToastTokens.ExitMillis)) + scaleOut(
                animationSpec = tween(CuToastTokens.ExitMillis),
                targetScale = CuToastTokens.ExitTargetScale,
                transformOrigin = TransformOrigin(0.5f, 0.5f),
            ),
        ) {
            // 入场首帧直接读 `entry`：不能等 LaunchedEffect 写完 `displayed` 才有内容，
            // 否则进场动画会先空跑一帧、卡片下一帧才「啪」地出现。
            val shown = entry ?: displayed ?: return@AnimatedVisibility
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CuToastTokens.HostHorizontalPadding)
                    .padding(bottom = CuToastTokens.HostBottomPadding),
                contentAlignment = Alignment.Center,
            ) {
                CuToastCard(
                    message = shown.message,
                    tone = shown.tone,
                    actionLabel = shown.actionLabel,
                    onAction = { state.performAction(shown.id) },
                )
            }
        }
    }
}

/**
 * 「轻墨 Ink Capsule」单条提示（方向 B）。
 *
 * 视觉严格对齐 0.1.67 已确认的设计稿：40dp 高、20dp 连续超椭圆、最多 320dp 宽、
 * 单行 14sp Medium、无图标（Plain）/ 圆头勾（Success）/ Error1（Error）、
 * 可选中性灰动作胶囊。
 */
@Composable
internal fun CuToastCard(
    message: String,
    tone: CuToastTone,
    actionLabel: String?,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val t = CuToastTokens

    val shape: Shape = remember { GlassShape(t.Corner) }
    val ink = if (dark) t.InkDark else t.InkLight
    val hairline = if (dark) t.HairlineDark else t.HairlineLight

    Row(
        modifier = modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .widthIn(max = t.MaxWidth)
            .height(t.Height)
            // 0.1.79：用户要求去掉 Toast 背景阴影（只保留墨底 + 描边 + 圆角胶囊）。
            .background(ink, shape)
            .border(1.dp, hairline, shape)
            .padding(horizontal = t.PaddingH),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (tone) {
            CuToastTone.Plain -> Unit
            CuToastTone.Success -> {
                CuToastCheckGlyph(
                    tint = t.Success,
                    size = t.IconSize,
                    strokeWidth = 1.8.dp,
                )
                Spacer(Modifier.width(t.IconGap))
            }
            CuToastTone.Error -> {
                CuIcon(
                    symbol = CuSymbols.statusError,
                    contentDescription = null,
                    tint = t.Error,
                    size = t.IconSize,
                )
                Spacer(Modifier.width(t.IconGap))
            }
        }

        Text(
            text = message,
            color = t.Content,
            style = MiuixTheme.textStyles.body2.copy(
                fontSize = t.TextSize,
                lineHeight = t.TextLine,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )

        if (!actionLabel.isNullOrEmpty()) {
            Spacer(Modifier.width(t.ActionGap))
            val actionShape: Shape = remember { GlassShape(t.ActionCorner) }
            Box(
                modifier = Modifier
                    .height(t.ActionHeight)
                    .clip(actionShape)
                    .background(t.ActionFill)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = LocalIndication.current,
                        role = Role.Button,
                        onClick = onAction,
                    )
                    .padding(horizontal = t.ActionPaddingH),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = actionLabel,
                    color = t.Content,
                    style = MiuixTheme.textStyles.body2.copy(
                        fontSize = t.ActionTextSize,
                        lineHeight = t.ActionTextLine,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 与任务状态栏同一支笔的「圆头微弧勾」（复刻 `CuTaskStatusBar.TaskCheckGlyph` 的路径）。
 */
@Composable
private fun CuToastCheckGlyph(
    tint: androidx.compose.ui.graphics.Color,
    size: Dp,
    strokeWidth: Dp,
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = Path().apply {
            moveTo(w * 0.20f, h * 0.53f)
            quadraticTo(w * 0.30f, h * 0.62f, w * 0.42f, h * 0.73f)
            quadraticTo(w * 0.51f, h * 0.58f, w * 0.79f, h * 0.30f)
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(
                width = strokeWidth.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}
