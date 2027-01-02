package com.cufiles.ui.components

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cufiles.ui.Dimens
import com.cufiles.ui.Motion
import com.cufiles.ui.browser.FileContextMenuState
import com.cufiles.ui.glass.CuDialog
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cufiles.theme.CuContextMenuMetrics
import com.cufiles.ui.glass.BackdropReleaseDelayMillis
import com.cufiles.ui.glass.CuGlassMenuTriggerState
import com.cufiles.ui.glass.CuGlassMorphPanel
import com.cufiles.ui.glass.GlassPreferences
import com.cufiles.ui.glass.GlassSupport
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import com.cufiles.ui.glass.LocalCuGlassMenus
import com.cufiles.ui.glass.cuGlassPopupAnchorFixed
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import top.yukonga.miuix.kmp.glass.GlassPopupSizing

/**
 * 信息栏**右半**：任务状态 + 点击弹任务面板（0.1.35 t66 立，0.1.41 t3 改文案+贴右）。
 *
 * ## 用户原话（0.1.35 第 3 条右半 —— **文案部分已被 0.1.41 推翻**，见下）
 *
 * > 「最右侧为任务，显示：（加载那个转圈图标，**注意缩小处理**）**当前运行 x 个任务**，
 * >  （对勾图标，**注意缩小处理**）**当前没有任务在运行**，
 * >  点击这里弹出**悬浮面板**（**注意动画**）显示任务及对应任务的**终止按钮**，
 * >  点击具体的任务可以**打开详细信息**」
 *
 * ⚠️ 上面那句文案在 0.1.41 第 4 条被用户改短成 `运行 N` / `空闲`
 * （原话「**任务那个你修改下文案，简写点**」）—— 记在 [taskStatusLabel] 的 KDoc 里。
 * **这一段引用的其余要求（图标缩小、点击弹面板、终止、打开详情）一条都没变。**
 *
 * ## 三态
 *
 * | 条件 | 图标 | 文案（0.1.41 起） |
 * |---|---|---|
 * | [FileContextMenuState.hasRunning] = false | `check`（对勾，缩小） | `空闲` |
 * | `true` | `refresh`（转圈，缩小） | `运行 N` |
 *
 * ⚠️ 文案在 0.1.41 被用户**改短**了（原文见 [taskStatusLabel] 的 KDoc：
 * 「任务那个你修改下文案，简写点」）—— 0.1.35 的「当前运行 N 个任务 /
 * 当前没有任务在运行」是**同一用户更早的指令**，已被覆盖。
 *
 * ## ⚠️ 视觉参数是**临时值**
 *
 * 按队长裁决：本组件先写死**结构与状态**，颜色 / 间距 / 圆角**全部引用既有令牌**
 * （`MiuixTheme.colorScheme` + 本文件常量），等 visual-029 的**整行规格**到了再替换。
 *
 * **⇒ 现在用 [CuContextMenuMetrics] 一族的度量只是"临时借用"** ——
 * 那是**菜单**的度量，未必适合**信息栏**。**这不是设计决定**，替换时整块换掉即可。
 *
 * ## 图标"缩小处理"（用户特别强调两次）
 *
 * `CuIcon` 默认 `size = 24.dp`，信息栏里 24dp 会显得比文字还抢眼。
 * ⇒ 统一用 [TaskStatusMetrics.IconSize]（= `Dimens.infoBarTaskIconSize`，**14.dp**），
 *    与文案同一视觉档位。
 *
 * ⚠️ 这个值以 visual-029 的 `Dimens.infoBarTaskIconSize` 为唯一来源；
 *    此处**不再写死数值**（曾写 16dp，与视觉定的 14dp 冲突，已按队长裁决改为引用令牌）。
 *
 * ## 为什么弹出用 [CuDialog]（miuix）而不是自绘
 *
 * 用户第 5 条特别强调「**自己用组件库**」。
 * `CuDialog` 就是 miuix `OverlayDialog` 的薄封装（本工程既有，`BrowserScreen` 已用 3 处），
 * 进场/退场动画、遮罩、点空白关闭**全部由库负责** ⇒ 判据③⑦ 天然满足。
 *
 * @param state 文件操作状态（任务真值源）。**只读**。
 * @param panelAnchorState 面板锚点（由 `BrowserScreen` 持有；锚点在栏内，面板在 root 层）。
 * @param onOpenChange 请求展开/收起。
 * @param modifier 外部修饰符。
 */
@Composable
fun CuTaskStatusBar(
    state: FileContextMenuState,
    panelAnchorState: CuGlassMenuTriggerState,
    onOpenChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val count = state.runningCount

    // ── 0.1.42 t1：结果窗口（「刚完成任务」这个**瞬时事件**，见 [taskStatusJustFinished]）──
    //
    // ⚠️ 它**不是**"有没有任务"（那是 [count] 表达的稳定状态）。两者分开存是这一项
    //    的关键：若把"勾勾"直接绑在 `count == 0` 上，那么"一直在空闲"与"刚完成"
    //    在渲染层**无法区分** ⇒ 要么每次重组都播一遍（烦人），要么永远不播（等于没做）。
    var resultPhase: TaskResultPhase by remember { mutableStateOf(TaskResultPhase.None) }

    // 上一次看到的任务数。**只在本组件内**，因为"上一帧"是渲染概念，不是数据概念。
    // 用 `mutableIntStateOf` 而不是 `mutableStateOf(Int)`：后者会装箱。
    val lastCount = remember { mutableIntStateOf(count) }

    // ── 图标的三条动画状态（都在**绘制期**读，见下面的 `graphicsLayer`）──
    //
    // ① `spin`：运行中旋转角（0..360，循环）
    // ② `appear`：结果图标的弹入进度（0→1；1 = 静止，也就是常态）
    // ③ `pulse`：任务数变化（1→2）时的轻微脉冲（1→1.1→1）
    val spin = remember { Animatable(0f) }
    val appear = remember { Animatable(1f) }
    val fade = remember { Animatable(1f) }
    val pulse = remember { Animatable(1f) }

    LaunchedEffect(count) {
        val previous = lastCount.intValue
        lastCount.intValue = count

        // ── 判据⑥：任务数**变化**时的过渡（1→2 这类"又多了一个"）───────────
        //
        // 用户这一轮要的是"细节多一些"。数字从 1 变 2 时整块毫无反应，读起来像
        // "这个数字是死的"；一次 250ms 的轻脉冲（6% 幅度的一次呼吸）既不抢眼，
        // 又能让用户确认"它确实更新了"。
        //
        // ⚠️ 只在 `count > previous > 0` 时脉冲：首次出现（0→1）由图标从静止
        //   开始转表达，再叠脉冲会变"整个信息栏跳一下"。
        if (previous > 0 && count > previous) {
            pulse.snapTo(1f)
            pulse.animateTo(TaskStatusMetrics.PulseScale, tween(TaskStatusMetrics.PulseInMillis))
            pulse.animateTo(1f, tween(TaskStatusMetrics.PulseOutMillis))
        }

        // ── 判据④⑤⑧⑨⑩：结果窗口（"刚完成"这个**边沿**）────────────────────
        if (!taskStatusJustFinished(previous, count)) {
            // 不是"有任务 → 0"这条边沿 ⇒ 结果窗口必须立刻让位。
            // 典型场景：1.2s 窗口内用户又起了一个任务 ⇒ 不能还挂着上一次的"已完成"。
            if (count > 0) resultPhase = TaskResultPhase.None
            return@LaunchedEffect
        }

        // ★★ 关键时序：此刻读 `finishedTransfer` 拿到的是**这一次**结束的快照。
        //
        // 为什么这里读到的必然是本任务、而不是上一个：
        // ```text
        // FileContextMenuHost.kt:967  captureFinished(… CANCELLED)   ← 先记快照
        // FileContextMenuHost.kt:974  runningOperations = runningOperations - id  ← 再摘
        // FileContextMenuHost.kt:1015 captureFinished(… FAILED/DONE) ← 先记快照
        // FileContextMenuHost.kt:1041 runningOperations = runningOperations - id  ← 再摘
        // ```
        // ⇒ `count` 变成 0 的那一次重组发生时，`finishedTransfer` **已经**是新值。
        // ⇒ 所以本 effect **不需要**"等 kind 就绪"的机制（这是队长点名要核实的时序，
        //   结论是：不需要，顺序由数据层保证，且上面两处 `captureFinished` 的注释
        //   解释了那个顺序**不可颠倒**的原因 —— 详情弹窗同样依赖它）。
        //
        // ⚠️ 这里是一次性读取（不是观察）：协程里读 Compose 快照状态拿的是当前值，
        //    而这正是我们要的"结束那一刻的快照"，不是"永远最新的值"。
        resultPhase = taskResultPhaseOf(state.finishedTransfer?.kind)

        // 判据⑩：1.2s 后回到常态「空闲」。
        //
        // 为什么必须**回到**常态而不是一直显示结果态：任务区的语义是"有没有在忙"。
        // 若失败后一直挂着一个警示图标，用户会读成"一直在失败" —— 那是新的谎。
        // 时长与详情弹窗**同源**（[TransferDetailHoldMillis] = 1200ms）：用户同一时刻
        // 看的两个界面用同一个节奏，不会出现"详情已经关了、信息栏还在庆祝"。
        delay(TaskStatusMetrics.ResultHoldMillis)
        resultPhase = TaskResultPhase.None
    }

    // 图标换"结果态 / 运行态"时的动画（判据④⑧⑨）。`key = resultPhase`：
    // 只在**换态**时重播，重组不重播（判据⑤）。
    //
    // ## 两个动画量：`appear`（缩放）与 `fade`（透明度）**分开**
    //
    // 分开是为了让"成功弹入"与"取消/失败淡入"能用**同一组**状态表达而不互相污染：
    // ```text
    // Done      ：appear 0.55→1（弹簧）  fade 1→1（不动）
    // Cancelled ：appear 1（锁死）        fade 0→1（淡入）
    // Failed    ：同上
    // None      ：两者都 snapTo(1)
    // ```
    // ⇒ 若合成一个量，那么"淡入"就必然带着 0.55 的放大 ⇒ 变成"缩小着淡入"，
    //   那在 14dp 上读起来像图标在"冒出来又瘪下去"，比不动更怪。
    LaunchedEffect(resultPhase) {
        when (resultPhase) {
            // 常态：两者都静止在 1（不播、不留残值）。
            // `snapTo` 而不是 `animateTo` —— 从"结果态"退回"空闲"是一次**换图标**，
            // 不是一次动画（再弹一次会像抽搐）。
            TaskResultPhase.None -> {
                appear.snapTo(1f)
                fade.snapTo(1f)
            }
            // ── 判据④：**成功**才「弹」出来（用户：「完成后勾勾是动画出来的」）──
            TaskResultPhase.Done -> {
                fade.snapTo(1f)
                appear.snapTo(TaskStatusMetrics.ResultPopFrom)
                appear.animateTo(1f, Motion.slotActivate())
            }
            // ── 判据⑧⑨：**取消 / 失败不弹庆祝，只淡入**────────────────────
            //
            // ## 为什么这里必须与成功分两路（这是"不说谎"的落点）
            //
            // 弹入（scale 0.55→1 + 弹簧）是一种**庆祝语汇**：它说"这一下做成了"。
            // 而取消是用户主动停的、失败是没传成 —— 对这两种结果弹一下，
            // 等于用动效给用户发了一个"好消息"，而事实不是。
            //
            // ⇒ 缩放**锁死在 1**（`snapTo(1f)` ⇒ 一帧都不动，判据⑦尺寸不跳），
            //   只让 alpha 从 0 淡到 1：用户看得见结果，但没有"成了"的语气。
            TaskResultPhase.Cancelled, TaskResultPhase.Failed -> {
                appear.snapTo(1f)
                fade.snapTo(0f)
                fade.animateTo(1f, Motion.standard())
            }
        }
    }

    // 运行中旋转（判据③）：`while` 循环 + `snapTo(0f)`，**不是** `rememberInfiniteTransition`。
    //
    // ## 为什么不用 `rememberInfiniteTransition`
    //
    // 那东西一组合就**永久**逐帧跑（Choreographer 每帧回调），哪怕没有任务。
    // 而信息栏是**常驻**组件（用户停在某个目录喝茶时它也在屏幕上）⇒ 持续空转 = 耗电。
    // 用 `LaunchedEffect(isRunning)` 驱动，则"空闲 ⇒ effect 结束 ⇒ 0 帧"。
    //
    // ## 为什么循环尾是 `snapTo(0f)` 而不是 `360f → 0f`
    //
    // `refresh` 是圆形箭头，360° 与 0° 是**同一帧** ⇒ 那次 snap **视觉上不存在**，
    // 也不会有"回弹一下"的观感。
    val isRunning = count > 0
    LaunchedEffect(isRunning) {
        if (!isRunning) {
            spin.snapTo(0f)
            return@LaunchedEffect
        }
        while (isActive) {
            spin.snapTo(0f)
            spin.animateTo(
                360f,
                tween(
                    durationMillis = TaskStatusMetrics.RotationPeriodMillis,
                    easing = LinearEasing,
                ),
            )
        }
    }

    // 换态时着色也跟着走（`colors.primary` ⇄ `colors.error` ⇄ 中性）。
    // 硬切会让"失败"那一下像闪光灯，淡过去才是"状态变了"。
    val targetTint = when {
        count > 0 -> colors.primary
        resultPhase == TaskResultPhase.Done -> colors.primary
        resultPhase == TaskResultPhase.Failed -> colors.error
        else -> colors.onSurfaceVariantSummary
    }
    val iconTint by animateColorAsState(
        targetValue = targetTint,
        animationSpec = Motion.stateChange(),
        label = "taskStatusIconTint",
    )

    val popupGuard = com.cufiles.ui.glass.LocalPopupTapGuard.current
    // 锚点由调用方持有（与 root 层面板共享同一个对象）。
    // ── 栏本身：图标 + 文案，**整块可点**（判据③）───────────────
    //
    // 0.1.68：锚点**直接挂在这一行可见内容上**（与右上角三点按钮同一条路径）。
    // 0.1.67 及以前是另挂一枚 `matchParentSize` 的不可见代理 —— 库展开时只把
    // 代理 `contentHidden` 掉，真正显示"✓ 空闲"的 Row 仍留在屏幕上，所以
    // 用户看到「点击后原按钮没有消失」。挂到 Row 本身后，库的 `GlassPopupAnchorNode`
    // 在展开期会把这一行整体 alpha=0，收回时恢复 —— 行为与三点按钮完全一致。
    Row(
        modifier = modifier
            // 判据⑥：任务数"又多了一个"时的轻脉冲。`graphicsLayer` 的 scale **不参与布局**
            // ⇒ 整块只是画得大一点点，行高与点击热区一格不动（防"数字一变行高就抖"）。
            //
            // ⚠️ lambda 里读 `pulse.value` 是**绘制期读**：只有重绘，不触发重组。
            //   若写成 `scaleX = pulse.value`（组合期读），每帧都会重组整个信息栏行。
            .graphicsLayer {
                val s = pulse.value
                scaleX = s
                scaleY = s
            }
            // 0.1.60：整块向右平移一个内边距，使**视觉右沿**与信息栏/顶栏的
            // 16dp 安全边距对齐（内边距仍然保留，点击热区不缩水）。
            .offset(x = TaskStatusMetrics.HorizontalPadding)
            // 0.1.68：可见内容本身就是锚点（不要再另造代理 Box）。
            // `floating=true` + 面板 `anchorAlpha=0f` 的配合沿用 0.1.66。
            .cuGlassPopupAnchorFixed(state = panelAnchorState, cornerRadius = TaskStatusMetrics.CornerRadius)
            .clip(RoundedCornerShape(TaskStatusMetrics.CornerRadius))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                // ⚠️ 无任务时**仍然可点**：面板里要能展示"没有任务"的空态，
                //    否则用户点了没反应（"假沉默"，本工程已踩过多次）。
                onClick = {
                    popupGuard?.opened()
                    onOpenChange(true)
                },
            )
            .padding(
                horizontal = TaskStatusMetrics.HorizontalPadding,
                vertical = TaskStatusMetrics.VerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // ── 图标（0.1.42 t1：三态 + 三条动画）──────────────────────────────
        //
        // ## 为什么要套一个**固定 14dp 的 Box**
        //
        // 判据⑦：「图标仍 14dp，且**布局不抖**」。下面会给图标施加 scale（弹入/脉冲），
        // 而 `graphicsLayer` 的 scale 不改布局 —— 但 `CuIcon` 内部还会按 `size` 摆放，
        // 这个 Box 额外保证"无论动画怎么播，占位恒等于 [TaskStatusMetrics.IconSize]"，
        // 于是文案的 x 坐标在整段动画里**一个像素都不动**。
        Box(
            modifier = Modifier.size(TaskStatusMetrics.IconSize),
            contentAlignment = Alignment.Center,
        ) {
            val iconModifier = Modifier.graphicsLayer {
                // ① 运行中：匀速旋转（判据③「图标在动」）。
                //
                // 绘制期读 `spin.value` ⇒ 每帧只重绘这一枚 14dp 图标，
                // **不重组**信息栏行（0.1.40/0.1.41 的 progress 教训同一条：
                // 在组合期读动画值会把整块变成逐帧重组）。
                rotationZ = spin.value
                // ② 结果态：成功从 0.55 弹到 1；取消/失败锁在 1（判据④⑦⑧⑨）。
                val a = appear.value
                scaleX = a
                scaleY = a
                // ③ 透明度：成功恒为 1；取消/失败 0→1 淡入（不带缩放）。
                alpha = fade.value
            }
            val showCheck = count == 0 &&
                resultPhase != TaskResultPhase.Cancelled &&
                resultPhase != TaskResultPhase.Failed
            if (showCheck) {
                // 0.1.59：用户说“勾勾偏细且很直”。`Ok` 字形本身是两条直杆，
                // 单纯加字重只是变粗、仍显得生硬。这里画一枚**圆头、微弧**的勾：
                // 两段二次贝塞尔 + Round cap/join，2.2dp 笔画，观感更接近 MIUI。
                TaskCheckGlyph(
                    modifier = iconModifier,
                    tint = iconTint,
                    size = TaskStatusMetrics.IconSize,
                    strokeWidth = TaskStatusMetrics.CheckStrokeWidth,
                )
            } else {
                CuIcon(
                    symbol = when {
                        count > 0 -> CuSymbols.refresh
                        resultPhase == TaskResultPhase.Cancelled -> CuSymbols.cancel
                        resultPhase == TaskResultPhase.Failed -> CuSymbols.statusError
                        // 空闲/完成态仍保留 `CuSymbols.check` 的来源语义（守门用）；
                        // 实际渲染走上面的圆头勾。
                        else -> CuSymbols.check
                    },
                    contentDescription = null,
                    size = TaskStatusMetrics.IconSize,
                    tint = iconTint,
                    modifier = iconModifier,
                )
            }
        }
        Spacer(Modifier.width(TaskStatusMetrics.IconGap))
        // 0.1.69（用户：「顶栏下面的那一小栏的所有数字变更时用向上滑动的动画」）：
        // 任务数 N 走 CuRollingText（向上滑出 / 下方滑入）；「运行」标签静止。
        // 0↔1 时「空闲」与数字也走同一个滚动槽，所以首次出现/消失同样有向上滑动。
        val taskLabel = taskStatusLabel(count)
        val taskLabelStyle = MiuixTheme.textStyles.footnote2
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (count > 0) {
                Text(
                    text = "运行 ",
                    style = taskLabelStyle,
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            CuRollingText(
                text = if (count > 0) count.toString() else taskLabel,
                style = taskLabelStyle,
                color = colors.onSurfaceVariantSummary,
            )
        }
    }
}

/**
 * 任务面板的 root 层宿主（0.1.59）。
 *
 * ## 为什么不再放在 `CuTaskStatusBar` 的 `InfoBarRow` 槽里
 *
 * `CuGlassMorphPanel` 是 `BoxScope` 扩展，且按 **window 坐标**绝对定位；
 * 必须在 `Scaffold.popupHost` 这类整屏宿主里组合。旧实现用
 * `CuGlassMenuRegistrar` 把面板登记到 root，但 root 层的 `render` lambda
 * 在 `show` 翻成 false 时**不会重组合**（Composable lambda 的参数没有 show，
 * 变更位不成立）⇒ 库收不到退场状态 ⇒ 点击空白时面板直接消失（无退场形变）。
 *
 * ⇒ 现在把宿主提升到 `BrowserScreen` 的 `popupHost`，直接组合
 * `CuGlassMorphPanel(show = tasksOpen)`；`show` 是普通组合参数，
 * 退场时同一棵 `GlassTransformPopup` 会收到 false 并播库弹簧。
 *
 * `keepAlive` 仍是 600ms：`show` 置 false 后继续组合，让库的退场弹簧播完。
 * 内容/动态行高与旧实现完全相同（没有换幽灵层 —— 任务行高不可推算）。
 */
@Composable
internal fun BoxScope.CuTaskPanelHost(
    state: FileContextMenuState,
    anchorState: CuGlassMenuTriggerState,
    tasksOpen: Boolean,
    onOpenChange: (Boolean) -> Unit,
    onOpenDetail: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val backdropHost = LocalCuGlassMenuBackdropHost.current
    var keepAlive by remember { mutableStateOf(tasksOpen) }
    // 0.1.63：共享录制层按 token 计数。本宿主在 tasksOpen=false 时也会启动
    // 600ms 收尾协程；改前它的 release() 会把同页三点菜单的录制层一起摘掉
    // （进入软件后 600ms 内点三点 → 面板突然变透明）。现在只释放自己的 token。
    val backdropToken = remember { Any() }
    LaunchedEffect(tasksOpen, backdropHost, backdropToken) {
        if (tasksOpen) {
            keepAlive = true
            backdropHost?.request(backdropToken)
            return@LaunchedEffect
        }
        delay(BackdropReleaseDelayMillis)
        keepAlive = false
        backdropHost?.release(backdropToken)
    }
    DisposableEffect(backdropHost, backdropToken) {
        onDispose { backdropHost?.release(backdropToken) }
    }

    CuTaskPanel(
        state = state,
        anchorState = anchorState,
        show = tasksOpen,
        keepAlive = keepAlive,
        onDismiss = { onOpenChange(false) },
        onOpenDetail = { id ->
            onOpenChange(false)
            onOpenDetail(id)
        },
        modifier = modifier,
    )
}

/**
 * 任务状态栏的**文案**（纯函数，可单测）。
 *
 * ## 🔴 0.1.41 用户裁决**变更**（这不是回归，先读这段）
 *
 * ### 两轮原话（后面那条更晚，覆盖前一条）
 *
 * | 轮次 | 用户原话 | 文案 |
 * |---|---|---|
 * | 0.1.35 t66 | 「**当前运行 x 个任务**」「**当前没有任务在运行**」 | 上一轮逐字指定 |
 * | **0.1.41 第 4 条** | 「**任务那个你修改下文案，简写点**」 | **覆盖为下面这一版** |
 *
 * ```text
 * 0.1.35：当前运行 2 个任务  /  当前没有任务在运行   （10 字符 / 9 字符）
 * 0.1.41：运行 2            /  空闲                （4 字符 / 2 字符）
 * ```
 *
 * **⇒ 0.1.35 那条判据已被用户显式推翻。** 若有人拿 0.1.35 的测试红来质疑，
 * 请让他读这一段：**同一个用户、更晚的指令**，而"简写点"是明确的变更动词。
 *
 * ### 为什么选「运行 N / 空闲」（队长批准的 A 案）
 *
 * | 候选 | 评价 |
 * |---|---|
 * | **A `运行 N` / `空闲`** | ✅ 采用 |
 * | B `N 个任务` / `无任务` | 有空格感、且"无任务"在读感上像"任务不存在" |
 * | C `运行中 N` / `空闲` | "运行中"比"运行"多一字，没更清楚 |
 * | D 只显示图标 + 数字 | ❌ 只留数字 `2` 会丢掉"这是任务数"，用户得靠图标猜 |
 *
 * **保留动词「运行」的理由**：只留数字（候选 D）会让这一格变成无意义字符，
 * 而图标（refresh / check）本身不足以说明"这几个是任务"。
 * **「空闲」比「无任务」好**：用户想知道的是"**有没有在忙**"——那是状态，不是计数。
 *
 * ### 为什么单独成函数
 *
 * 文案是用户**逐字给过又逐字改过**的东西。写成内联三元会让"文案是否与要求一致"
 * 变成无法自动检查的事；抽成纯函数后，单测可以直接比对字符串。
 *
 * @param count 正在运行的任务数。
 */
internal fun taskStatusLabel(count: Int): String =
    if (count > 0) "运行 $count" else "空闲"

/**
 * 任务区的**结果窗口状态**（0.1.42 t1，用户「完成后勾勾是动画出来的」）。
 *
 * ## 为什么需要这个类型（而不是一个 `Boolean`）
 *
 * 「刚完成」不是一种状态，而是**一次事件**产生的一小段窗口。而"结束"有三档
 * （数据层已有 [FileContextMenuHost.FinishedKind] 三档：DONE / CANCELLED / FAILED），
 * 用一个布尔会把"取消"和"失败"都压成"完成了" ⇒ **UI 说谎**。
 *
 * ```text
 * DONE      ⇒ Done      勾勾 + 弹入（这一次真的成了）
 * CANCELLED ⇒ Cancelled 中性叉号 + 淡入（用户自己停的，不该庆祝）
 * FAILED    ⇒ Failed    警示图标 + 淡入（没传成，更不能庆祝）
 * None      ⇒ None      常态：无任务时就是安静的「空闲」
 * ```
 *
 * ⚠️ [None] 与 [Done] 用的是**同一枚勾勾图标**，区别只在**动画**
 * （见 [taskStatusJustFinished] 的说明）。这是有意的：让"空闲"永远只有一种画法。
 */
internal enum class TaskResultPhase {
    /** 常态（没有结果窗口）。 */
    None,

    /** 刚有一次**成功**的任务结束。 */
    Done,

    /** 刚有一次**被取消**的任务结束。 */
    Cancelled,

    /** 刚有一次**失败 / 被拒**的任务结束。 */
    Failed,
}

/**
 * 把数据层的终态种类映射成结果窗口状态（**纯函数**，可单测）。
 *
 * ## `null` 归到 [TaskResultPhase.Done]（保守），理由要说清
 *
 * `finishedTransfer` 为 `null` 有两种可能：
 * ```text
 * ① 数据层那条路径没记快照（不该发生，但可能）
 * ② 快照被下一次 `openDetail` 清掉了（`FileContextMenuHost.openDetail` 会做）
 * ```
 * 两种情况下我们都**不知道**结果是哪一种。此时选"庆祝"还是"沉默"？
 *
 * ⇒ 选 [TaskResultPhase.Done]。理由：**用户此刻看到的是"任务数归零"** ——
 *   对绝大多数操作而言那就是成功。若因"偶尔拿不到快照"就把绝大多数成功
 *   降级成无动画，用户会觉得"这一轮白做了"。
 *   而**明确的**取消/失败（`kind` 拿得到）仍然如实区分 —— 那才是说谎风险所在。
 *
 * @param kind 数据层终态种类；`null` = 拿不到。
 */
internal fun taskResultPhaseOf(kind: FileContextMenuState.FinishedKind?): TaskResultPhase =
    when (kind) {
        FileContextMenuState.FinishedKind.CANCELLED -> TaskResultPhase.Cancelled
        FileContextMenuState.FinishedKind.FAILED -> TaskResultPhase.Failed
        FileContextMenuState.FinishedKind.DONE, null -> TaskResultPhase.Done
    }

/**
 * 「刚完成任务」这条**边沿**的判定（纯函数，可单测）。
 *
 * ## 🔴 这条函数是本轮"勾勾动画"能不能做对的分水岭
 *
 * 用户要「完成后勾勾是动画出来的」。而勾勾出现在**没有任务**时 ——
 * 那是一个**稳定状态**，不是"刚完成"这个**瞬时事件**。两者必须分开：
 *
 * ```text
 * 若把动画绑在 `count == 0`（稳定状态）上
 *   ⇒ 每次重组都会重播一遍（而信息栏每点一下、每滚一下都会重组）
 *   ⇒ 结果是"勾勾一直在抽搐" ⇒ 比不做动画更糟
 * ```
 *
 * ⇒ 所以绑在**边沿**上：`count` 从「> 0」变成「0」的那一次。
 *
 * ## 用结构防重播（不是用计时器防）
 *
 * ```text
 * prev = 0, count = 0   → false   ← 一直空闲：**恒假**，结构上不可能播
 * prev = 2, count = 0   → true    ← 真正完成的那一次
 * prev = 1, count = 1   → false   ← 只有重组、任务数没变
 * prev = 0, count = 3   → false   ← 新任务开始（不庆祝）
 * ```
 *
 * 与"加一个 `hasCelebrated` 计时器"相比，这个写法**没有状态可以漏清**：
 * 判断只依赖两个整数，而它们由数据层单调给出。
 *
 * @param previousCount 上一次看到的任务数。
 * @param count 现在的任务数。
 */
internal fun taskStatusJustFinished(previousCount: Int, count: Int): Boolean =
    count == 0 && previousCount > 0

/**
 * 任务面板：列出所有任务，每行带终止按钮 + 可点开详情。
 *
 * ## 🔴 0.1.37 t4：容器从 `CuDialog` 换成 `CuGlassMorphPanel`（用户「没有 Miuix 感」）
 *
 * ### 用户原话
 *
 * > 「任务面板重做，**没有 Miuix 感**」
 *
 * ### 为什么 `CuDialog` "没有 Miuix 感"——根因是**语义层级错了**，不是配色
 *
 * | 维度 | 旧：`CuDialog`（库 `OverlayDialog`） | 新：`CuGlassMorphPanel`（库 `GlassTransformPopup`） |
 * |---|---|---|
 * | 语汇 | 「弹出一个居中卡片」= **系统对话框** | 「从你点的那个东西长出来」= **锚点面板** |
 * | 遮罩 | `enableWindowDim = true` ⇒ **整屏压暗** | **无遮罩**，背景照常可见 |
 * | 圆角 | `DialogDefaults.CornerRadius = 32dp` | `GlassPopupDefaults.CornerRadius = 24dp` |
 * | 尺寸 | 固定 `MaxWidth = 420dp` 居中/底部 | 按内容定宽，夹在 132~288dp |
 * | 材质 | 纯色 `colorScheme.background` | AGSL 玻璃：50px 模糊 + bloom 描边 |
 * | 进场 | 居中 `scale` 0.75→1 + fade | **尺寸+中心+圆角三轴形变**（从锚点矩形长出来） |
 *
 * **⇒ 关键差别是「整屏压暗」**：
 * ```text
 * 任务面板是**从信息栏那一行**弹出来的**次级面板**（只是"看一眼任务"）
 * 而 CuDialog 把整屏压暗 ⇒ 读成"当前页面被阻塞了，要你做个决定"
 * ⇒ 把一个"看一眼"的动作做成了"阻塞确认" ⇒ 用户说不出哪里不对，只会说"不像"
 * ```
 * ⇒ 本工程已被用户认可的 miuix 观感（长按面板 / 松手面板 / 三点菜单）
 *   全部是「玻璃 + 从锚点长出来 + 无遮罩」同一套语汇 ⇒ 任务面板现在与它们同源。
 *
 * ### ⚠️ 为什么退场走**库弹簧**、不走 `CuGlassExitGhost` 幽灵层
 *
 * 0.1.37 t3 的实测教训：幽灵层的面板尺寸是**推算**的（`itemCount × 行高`），
 * 推算与实际不符 ⇒ **交班第 1 帧跳变** ⇒ 用户看到「闪一下」。
 *
 * 而任务面板**恰好是推算不了的形态**：
 * ```text
 * · 每行是「标题 + 进度文案」两行文字 + 进度条 ⇒ 行高与菜单行（40dp 单行）不等
 * · 状态文案长度**随进度变化**（"写入中 · b.txt" vs "扫描中 · a.txt"；0.1.80 起不显示数字百分比）
 * · 任务数量**动态**（1~N 条）
 * ⇒ 幽灵层要靠 itemCount 推算高度 ⇒ **必然估错** ⇒ 必然重蹈 t3 的"闪"
 * ```
 * ⇒ 所以这里用**库自己的退场弹簧**：`show` 置 false、但组件**继续组合**
 *   `BackdropReleaseDelayMillis`(600ms) 让库把退场播完（与 `FileTransferDetailHost`
 *   的 `lastHeld` 收尾、长按悬窗的 `lastMenu` 收尾**同法**）。
 *
 * **⇒ 没有"交班"那一刻 ⇒ 结构上不会闪。**
 *
 * ### ⚠️ 已知代价（**既有行为，不是 t4 引入**，必须写清免得下一个人误判）
 *
 * 退场约 450ms 内，库的 `GlassPopupSurface` 会保留两个**全屏** consumer
 * （`interactive = show && !stacked` 在退场期为 false ⇒ 走"全消费"分支）⇒
 * **退场窗口内会吃掉触摸**。这与**三点按钮今天的行为完全一致**，是库的既有语义。
 *
 * ⚠️ 注意：0.1.37 t3 修完**长按面板**后，那个窗口在长按面板上已经没有了
 * （它改用幽灵层，幽灵层零 pointer）。⇒ **任务面板是唯一还保留这个窗口的组件**。
 * 这是有意的取舍：用"退场 450ms 吃触摸"换"不会闪"。
 *
 * ## 判据对应
 *
 * | 判据 | 落点 |
 * |---|---|
 * | ④ 列出所有任务，每行有终止按钮 | [CuTaskRow]，`state.runningOperations.values` 逐条 |
 * | ⑤ 点终止 ⇒ 真终止（且显示「正在终止…」） | 调 `state.cancelOperation(id)`；文案读 `terminatingIds` |
 * | ⑥ 点任务行 ⇒ 打开详情 | [onOpenDetail]（与传输详情弹窗同一个组件） |
 * | ⑦ 点空白 ⇒ 关闭（有退场动画） | 库的 dismiss 层 + `onDismissRequest` |
 *
 * ## 空态
 *
 * 无任务时显示一行说明 —— **不弹空对话框**（那会让用户以为"点了没反应"）。
 *
 * @param show 面板是否展开（真值源在调用方）。
 * @param keepAlive 退场期是否继续组合（600ms 收尾）。见上方「已知代价」。
 */
@Composable
private fun BoxScope.CuTaskPanel(
    state: FileContextMenuState,
    anchorState: CuGlassMenuTriggerState,
    show: Boolean,
    keepAlive: Boolean,
    onDismiss: () -> Unit,
    onOpenDetail: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val menus = LocalCuGlassMenus.current
    val host = LocalCuGlassMenuBackdropHost.current
    val colors = MiuixTheme.colorScheme

    val env = cuContextMenuGlassEnv(
        hasHost = menus != null,
        userPrefersGlass = GlassPreferences.enabled,
        deviceSupportsShader = GlassSupport.runtimeShaderSupported(),
    )

    if (env == CuGlassEnv.Available) {
        // ── 0.1.46 t1：**玻璃分支必须与退化分支同一条守卫** ────────────────────
        //
        // ## 它修的缺陷（用户：「消失动画时你看看左上角呢，闪了一下」）
        //
        // 退场期屏幕左上角闪出一块**模糊**的面板，只存在 1 帧（16ms）。
        // 逐帧实测（8 次退场，7 次复现）：左上角物体 `grad ≈ 0.9~2.5`
        // （模糊 = 库的 AGSL 玻璃），而我们的幽灵层是 `grad ≈ 12.8`（锐利 Compose 文字）
        // ⇒ **闪的是库面板，不是我们的幽灵层**。
        //
        // ## 为什么缺这一行就会闪
        //
        // ```text
        // ① 本组件常驻组合（`BrowserScreen` 的 `InfoBarRow(right = { CuTaskStatusBar(…) })`）
        // ② 玻璃分支没有守卫 ⇒ `show = false` 时**仍然**组合 `CuGlassMenuRegistrar`
        // ③ Registrar 的 `DisposableEffect` 无条件登记 `menus[state]`
        // ④ `CuGlassMenuLayer` **无条件** render 表里每一项（它没消费 `isPresent`）
        // ⑤ ⇒ 库的 `GlassTransformPopup` 在 `show = false` 下播**收起形变**
        // ⑥ ⇒ 缩向 `anchorState.anchor`；而锚点此刻若尚未上报/尺寸为 0
        // ⑦ ⇒ 面板被摆到**窗口原点附近** = 左上角 ✅
        // ```
        //
        // ## 为什么退化分支是对的
        //
        // 它本来就有 `if (!show && !keepAlive) return`（下方 `else` 分支）。
        // **同一个组件的两条路径必须给同一条守卫** —— 否则"哪条路径有 bug"
        // 就取决于设备支不支持 RuntimeShader（API 33+ 走玻璃、32- 走退化），
        // 那种"只在部分设备复现"的缺陷最难查。
        //
        // ⚠️ `keepAlive` 是**退场窗口**（600ms，与 `GlassMenu.BackdropReleaseDelayMillis` 同源）：
        // 它让"关掉之后"仍继续组合，好让库的收起弹簧播完。所以守卫是
        // `!show && !keepAlive`（**两个都假**才 return），不是 `!show`。
        if (!show && !keepAlive) return
        CuGlassMorphPanel(
                modifier = modifier,
                state = anchorState,
                show = show,
                onDismissRequest = onDismiss,
                backdrop = host?.backdrop,
                // 任务卡片需要容纳进度与右侧独立操作，宽于单列菜单。
                sizing = GlassPopupSizing(
                    minWidth = TaskStatusMetrics.PanelMinWidth,
                    maxWidth = TaskStatusMetrics.PanelMaxWidth,
                    maxHeight = TaskStatusMetrics.PanelMaxHeight,
                    safeMargin = CuContextMenuMetrics.SafeMargin,
                ),
                // 内边距由内容层自己给（本面板的行结构与菜单行不同，套菜单的内边距会挤）。
                contentPadding = PaddingValues(0.dp),
                // 本面板没有可"搬运进面板"的图标（锚点是一行状态文案），
                // 传空 lambda ⇒ 只保留尺寸/中心/圆角三条形变（与 `CuFileContextMenu` 同一条）。
                anchorContent = {},
                // 0.1.66：任务状态条是固定控件锚点，传 0f 让面板 alpha 随 geometryProgress
                // 从 0 长到 1（与尺寸同一弹簧）；既不会像 floating=false 那样透明淡入，
                // 也不会像 anchorAlpha=1 那样首帧出现一块不透明条状底。
                anchorAlpha = 0f,
                // 与长按面板**同一档色差**：白底压白底只能靠描边区分，那会让"框重"。
                containerColorOverride = colors.surfaceContainerHigh,
        ) {
            CuTaskPanelContent(
                state = state,
                onOpenDetail = onOpenDetail,
            )
        }
    } else {
        // ── 退化路径：API 32 及以下没有 RuntimeShader ⇒ 玻璃不可用 ──────────────
        // 与长按悬窗的退化路径同一取舍：**功能一项不少**，只是没有玻璃材质与形变。
        if (!show && !keepAlive) return
        CuTaskPanelFallback(
            state = state,
            show = show,
            onDismiss = onDismiss,
            onOpenDetail = onOpenDetail,
            modifier = modifier,
        )
    }
}

/**
 * 面板的**内容**（玻璃与退化两条路径共用**这一份**）。
 *
 * 与 `CuContextMenuContent` 同一条口径：内容只写一遍，两条路径不许各自排一遍 ——
 * 否则行高/字号/危险色会在不同设备上**悄悄分叉**，而没有人会同时看两条路径。
 */
@Composable
private fun CuTaskPanelContent(
    state: FileContextMenuState,
    onOpenDetail: (Long) -> Unit,
) {
    val tasks = state.runningOperations.values.toList()
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .width(TaskStatusMetrics.PanelMaxWidth)
            .heightIn(max = TaskStatusMetrics.PanelMaxHeight)
            .padding(
                horizontal = TaskStatusMetrics.RowHorizontalPadding,
                vertical = TaskStatusMetrics.ContentPaddingVertical,
            ),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "任务管理器",
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (tasks.isNotEmpty()) {
                Text(
                    text = "${tasks.size} 项运行中",
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.primary,
                )
            }
        }
        Spacer(Modifier.height(TaskStatusMetrics.RowGap))
        Box(Modifier.fillMaxWidth().height(CuContextMenuMetrics.DividerThickness).background(colors.dividerLine))
        CuTaskList(tasks, state, onOpenDetail)
    }
}

@Composable
private fun CuTaskList(
    tasks: List<FileContextMenuState.RunningOperation>,
    state: FileContextMenuState,
    onOpenDetail: (Long) -> Unit,
) {
    // 0.1.73：任务集合变化（新增 / 完成 / 取消）时，列表用**整体内容切换 + 尺寸弹簧**，
    // 不再让面板高度和行位置硬跳。`contentKey` 只取任务 id：
    // 进度/文案变化不触发整组转场，只有增删任务才播。
    AnimatedContent(
        targetState = tasks,
        contentKey = { list -> list.map { it.id } },
        transitionSpec = {
            (fadeIn(tween(TaskStatusMetrics.RowEnterMillis)) +
                slideInVertically(tween(TaskStatusMetrics.RowEnterMillis)) { it / 6 })
                .togetherWith(
                    fadeOut(tween(TaskStatusMetrics.RowExitMillis)) +
                        slideOutVertically(tween(TaskStatusMetrics.RowExitMillis)) { -it / 8 },
                )
                .using(SizeTransform(clip = true))
        },
        modifier = Modifier.fillMaxWidth().animateContentSize(Motion.stateChange()),
        label = "cuTaskPanelList",
    ) { list ->
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        ) {
            if (list.isEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = TaskStatusMetrics.EmptyVerticalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(TaskStatusMetrics.RowGap),
                ) {
                    CuIcon(symbol = CuSymbols.check, contentDescription = null, size = 18.dp, tint = MiuixTheme.colorScheme.primary)
                    Text(
                        text = "暂无运行中的任务",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                Column(modifier = Modifier.padding(top = TaskStatusMetrics.RowGap)) {
                    list.forEachIndexed { index, op ->
                        if (index > 0) {
                            Box(Modifier.fillMaxWidth().height(CuContextMenuMetrics.DividerThickness).background(MiuixTheme.colorScheme.dividerLine))
                        }
                        CuTaskRow(
                            title = op.label,
                            amount = if (op.delete) op.entrySummary else if (op.bytesTotal > 0) {
                                transferDetailBytesText(op.bytesDone, op.bytesTotal)
                            } else "",
                            showProgress = !op.delete,
                            // 「正在终止…」覆盖：用户点了终止后必须**看得见**。
                            // 只在渲染层覆盖，不改数据层的 `phase`。
                            status = if (op.id in state.terminatingIds) {
                                TaskStatusMetrics.TerminatingLabel
                            } else if (op.phase == op.label && op.currentName.isNotBlank()) {
                                op.currentName
                            } else {
                                taskProgressLabel(op.phase, op.currentName)
                            },
                            progress = taskProgressFraction(
                                bytesDone = op.bytesDone,
                                bytesTotal = op.bytesTotal,
                                percent = op.percent,
                            ),
                            terminating = op.id in state.terminatingIds,
                            onOpenDetail = { onOpenDetail(op.id) },
                            // ⚠️ 字面量形态**故意保留**：`state.cancelOperation(op.id)` 是
                            // "终止真的走数据层"这条判据的可判定形式（`TaskStatusBarTest` 钉它）。
                            // 改成把回调从上层传进来会让判据失去着力点 —— 那是判据退化，不是重构。
                            onCancel = { state.cancelOperation(op.id) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 退化路径的面板（API 32 及以下）。
 *
 * ⚠️ 它**不是**"可选的优雅降级"：`minSdk = 24`，而玻璃形变要 API 33+ 的
 * `RuntimeShader` ⇒ 在 API 24~32 上**这就是唯一实现**。
 *
 * 用 `CuDialog` 只是因为它在本工程里是现成的容器；**玻璃可用时绝不会走到这里**
 * （用户看到的那个"没有 Miuix 感"的 CuDialog **不再是默认路径**）。
 */
@Composable
private fun CuTaskPanelFallback(
    state: FileContextMenuState,
    show: Boolean,
    onDismiss: () -> Unit,
    onOpenDetail: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    CuDialog(
        show = show,
        title = null,
        summary = null,
        onDismissRequest = onDismiss,
        insideMargin = DpSize(0.dp, 0.dp),
        modifier = modifier,
    ) {
        CuTaskPanelContent(
            state = state,
            onOpenDetail = onOpenDetail,
        )
    }
}

/**
 * 一行任务的进度文案（纯函数，可单测）。
 *
 * 0.1.80 用户要求**不显示数字百分比**：进度交给下方确定态进度条表达，
 * 文案只保留「阶段 · 当前文件名」（无文件名时只显示阶段）。
 * 这样总量未知的扫描阶段也不会出现假 "0%"。
 *
 * @param phase 数据层给的阶段文案（如「正在复制」）。
 * @param currentName 正在处理的条目名。
 */
internal fun taskProgressLabel(phase: String, currentName: String): String =
    if (currentName.isBlank()) phase else "$phase · $currentName"

/**
 * 0.1.79：任务面板行内进度条的**确定态**取值（0f..1f），不再用库的不确定态循环动画。
 *
 * - 总量已知（bytesTotal > 0）⇒ 真实字节比 bytesDone / bytesTotal（单文件现在也逐块上报）；
 * - 总量未知但已知整数百分比 ⇒ percent / 100；
 * - 删除等无字节进度的任务 ⇒ 0f 静止空条（不循环）。
 */
internal fun taskProgressFraction(bytesDone: Long, bytesTotal: Long, percent: Int): Float {
    if (bytesTotal > 0L) {
        return (bytesDone.toDouble() / bytesTotal.toDouble()).coerceIn(0.0, 1.0).toFloat()
    }
    if (percent >= 0) return percent.coerceIn(0, 100) / 100f
    return 0f
}

/**
 * 任务面板里的**一行**：左边点开详情，右边终止按钮。
 *
 * ## 为什么终止与详情分成两个可点区
 *
 * 用户明确要求"点击具体的任务可以打开详细信息"+"每行有终止按钮"
 * ⇒ 两个动作必须**各有各的热区**，否则点终止会顺手打开详情。
 */
@Composable
private fun CuTaskRow(
    title: String,
    status: String,
    amount: String,
    showProgress: Boolean,
    /** 0f..1f 的确定态进度（0.1.79：不再传 null 画循环动画）。 */
    progress: Float,
    terminating: Boolean,
    onOpenDetail: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    // 0.1.80：数据层 32ms 原始字节更新 + 这里 140ms 线性补间 ⇒ 进度条连续丝滑，不卡顿跳变。
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(
            durationMillis = TaskStatusMetrics.ProgressAnimationMillis,
            easing = LinearEasing,
        ),
        label = "taskProgress",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(TaskStatusMetrics.RowCornerRadius)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左：任务信息（可点开详情）
        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = onOpenDetail,
                )
                .padding(vertical = TaskStatusMetrics.RowVerticalPadding),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (amount.isNotBlank()) {
                    Text(
                        text = amount,
                        style = MiuixTheme.textStyles.footnote2,
                        color = colors.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 128.dp),
                    )
                }
            }
            Spacer(Modifier.height(TaskStatusMetrics.TitleGap))
            AnimatedContent(
                targetState = status,
                transitionSpec = {
                    (fadeIn(tween(TaskStatusMetrics.StatusEnterMillis)) +
                        slideInVertically(tween(TaskStatusMetrics.StatusEnterMillis)) { it / 4 })
                        .togetherWith(
                            fadeOut(tween(TaskStatusMetrics.StatusExitMillis)) +
                                slideOutVertically(tween(TaskStatusMetrics.StatusExitMillis)) { -it / 6 },
                        )
                        .using(SizeTransform(clip = true))
                },
                label = "cuTaskStatusText",
            ) { value ->
                Text(
                    text = value,
                    style = MiuixTheme.textStyles.footnote2,
                    color = if (terminating) colors.primary else colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // ── 行内进度条（0.1.79：真实进度条，不再用循环动画）──────────────
            //
            // 旧版在 percent < 0 时传 null ⇒ 库画不确定态左右往复循环动画；
            // 用户要求「不要用循环动画，改用真实进度条」。
            // 现在由 taskProgressFraction 按真实字节/百分比算出 0f..1f 的确定值：
            // 总量已知用 bytesDone / bytesTotal（单文件也逐块上报），未知总量或删除用 0f。
            if (showProgress) {
                Spacer(Modifier.height(TaskStatusMetrics.ProgressTopGap))
                LinearProgressIndicator(
                    progress = animatedProgress,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ProgressIndicatorDefaults.progressIndicatorColors(
                        foregroundColor = if (terminating) colors.onSurfaceVariantSummary else colors.primary,
                        backgroundColor = colors.secondaryContainer,
                    ),
                    height = TaskStatusMetrics.ProgressHeight,
                )
            }
        }
        Spacer(Modifier.width(TaskStatusMetrics.RowGap))
        // 右：终止按钮（**独立热区**）
        Box(
            modifier = Modifier
                .heightIn(min = 44.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    // ⚠️ 已在终止中 ⇒ 不再重复触发（否则连点会重复 cancel，
                    //    而 `cancelById` 可能已移除 ⇒ 无意义但会在日志里制造噪声）。
                    enabled = !terminating,
                    onClick = onCancel,
                )
                .widthIn(min = 48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = TaskStatusMetrics.CancelLabel,
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.Medium,
                color = if (terminating) colors.onSurfaceVariantSummary else colors.error,
                modifier = Modifier.clip(RoundedCornerShape(TaskStatusMetrics.CornerRadius))
                    .background(colors.error.copy(alpha = 0.08f))
                    .padding(horizontal = TaskStatusMetrics.CancelHorizontalPadding, vertical = 7.dp),
            )
        }
    }
}

/**
 * 空闲 / 完成态的**圆头微弧勾**（0.1.59）。
 *
 * 用户反馈 `MiuixIcons.Symbol.Ok` 的勾“偏细且很直”。变量字重只能加粗，
 * 不能改变两条直杆的关节观感；这里用两段二次贝塞尔 + `StrokeCap.Round` /
 * `StrokeJoin.Round` 画一个更柔和的勾，笔画 2.2dp（14dp 图标上约 16%）。
 */
@Composable
private fun TaskCheckGlyph(
    modifier: Modifier,
    tint: androidx.compose.ui.graphics.Color,
    size: Dp,
    strokeWidth: Dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        // 0.1.60：与左侧 11sp 文案、其它 13dp 状态图标统一光学校准。
        // 路径收在画布中央约 60% 宽度内、笔画 1.6dp（不再是 2.2dp 的粗勾），
        // 圆头 + 轻弧保留柔和感，但不再比文字和转圈/叉号图标重一档。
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

/**
 * 任务状态栏的视觉度量 —— **⚠️ 全临时值，待 visual-029 的整行规格**。
 *
 * ## 为什么集中在一个对象里
 *
 * 与 `CuContextMenuMetrics` 同一条口径：视觉参数必须**集中、可改、可 review**。
 * 散落在各处的 dp 无法被"整行规格替换"一次性覆盖。
 *
 * ## ⚠️ 这不是设计决定
 *
 * 这里的值只保证"不硬编码颜色 + 有合理默认"，**不代表信息栏的最终观感**。
 * visual-029 给出整行规格后，本对象整块替换即可（其余代码只引用名字）。
 */
internal object TaskStatusMetrics {

    /**
     * 图标边长（用户两次强调「注意缩小处理」⇒ 明显小于 `CuIcon` 默认的 24dp）。
     *
     * ## 0.1.34 t65：16dp → **14dp**，并改为引用视觉令牌
     *
     * 队长裁决：视觉档位以 visual-029 的 `Dimens.infoBarTaskIconSize` 为准，
     * 且**不许留两个值**（16 与 14 并存会让后人不知道哪个是准的）。
     *
     * 为什么 14dp 而不是 16dp：这一行是 **11sp 文字 + 图标**的次级信息栏。
     * 11sp 的 x-height 约 8dp、行高约 14dp ⇒ 图标取 14dp 与文字**同高**，
     * 读起来是"一枚符号 + 一句话"；16dp 会高出约 2dp，观感变成"大图标压小字"。
     */
    val IconSize: Dp = Dimens.infoBarTaskIconSize

    /** 图标与文案的间距。 */
    val IconGap: Dp = 4.dp

    /** 整块的水平内边距。 */
    val HorizontalPadding: Dp = 6.dp

    /** 整块的垂直内边距。 */
    val VerticalPadding: Dp = Dimens.infoBarTaskVerticalPadding

    /** 圆头勾的笔画宽度（0.1.59：14dp 图标上约 16%，比默认 Regular 更饱满）。 */
    val CheckStrokeWidth: Dp = 1.6.dp

    /** 可点区域的圆角。 */
    val CornerRadius: Dp = 8.dp

    /** 任务行的圆角。 */
    val RowCornerRadius: Dp = 10.dp

    /** 任务行之间的间距。 */
    val RowGap: Dp = 8.dp

    /** 任务行的垂直内边距。 */
    val RowVerticalPadding: Dp = 6.dp

    /** 标题与状态文案之间的间距。 */
    val TitleGap: Dp = 2.dp

    /** 状态文案与进度条之间的间距。 */
    val ProgressTopGap: Dp = 6.dp

    /** 0.1.80：任务行进度条的线性补间时长（ms），把 32ms 字节采样抹成连续移动。 */
    const val ProgressAnimationMillis: Int = 140

    /** 进度条高度（Miuix 的细条档）。 */
    val ProgressHeight: Dp = 3.dp


    /** 终止按钮的水平内边距。 */
    val CancelHorizontalPadding: Dp = 10.dp

    /** 空态文案的垂直内边距。 */
    val EmptyVerticalPadding: Dp = 12.dp

    /** 面板内容上下内边距。 */
    val ContentPaddingVertical: Dp = 16.dp

    /** 面板内每行左右内边距。 */
    val RowHorizontalPadding: Dp = 18.dp

    /** 面板宽度为状态文本和操作按钮预留空间，高度上限沿用菜单配置。 */
    val PanelMinWidth: Dp = 280.dp
    val PanelMaxWidth: Dp = 328.dp
    val PanelMaxHeight: Dp = CuContextMenuMetrics.PanelMaxHeight

    /** 终止按钮文案。 */
    const val CancelLabel: String = "终止"

    // ── 0.1.42 t1：任务区动效的度量（用户「任务进行中时加载图标是动态的，完成后勾勾是动画出来的」）──
    //
    // ⚠️ 全部集中在 [TaskStatusMetrics]，与其它视觉参数同一条口径：可改、可 review、
    //    界面代码只引用名字（不散落魔法数）。

    /**
     * 运行中「转圈」的**一圈时长**（ms）。
     *
     * ## 为什么 1100ms 而不是更快的 700ms
     *
     * 这枚图标只有 **14dp**，而且它是**只读指示**（不是"正在阻止你"的模态提示）。
     * 大图标转快了像加载动画，小图标转快了会变成**闪烁** —— 14dp 的箭头在
     * 700ms/圈 下，逐帧位移不到 1dp，用户读到的不是"在转"而是"在抖"。
     *
     * ⇒ 1100ms/圈 下每帧位移约 0.56dp，看起来是**平滑的一圈**，
     *   同时"它在动"依然一眼可辨（判据③）。
     */
    const val RotationPeriodMillis: Int = 1100

    /**
     * 结果窗口保持时长（ms）—— 之后回到常态「空闲」。
     *
     * ## 为什么必须**有**这个窗口
     *
     * 结果态（勾 / 叉 / 警示）只在"刚结束"的**瞬间**有意义。若一直挂着：
     * ```text
     * 失败后一直显示警示图标 ⇒ 用户读成"一直在失败" ⇒ 新的谎
     * 完成后一直显示勾勾   ⇒ 无法区分"刚完成"与"空闲" ⇒ 与不做一样
     * ```
     *
     * ## 为什么是 1200ms（与详情弹窗**同源**）
     *
     * 详情弹窗的完成态持有 [TransferDetailHoldMillis] = **1200ms**
     * （`CuTransferDetailPanel.kt:707`）。用户此刻**同时**在看两个界面：
     * ```text
     * 若信息栏 900ms 就回常态、详情 1200ms 才关 ⇒ 用户会看到
     * "任务明明还在走完的窗口里，信息栏已经说空闲了" ⇒ 自相矛盾
     * ```
     * ⇒ 直接引用那个常量（而不是再写一个 `1200L`），两者**结构上**不会漂移。
     */
    /** 0.1.73：任务面板列表增删转场（行进入 / 退出）。 */
    const val RowEnterMillis: Int = 180
    const val RowExitMillis: Int = 140

    /** 0.1.73：行内状态文案（进度 / 阶段）变更时的轻量滑动淡换。 */
    const val StatusEnterMillis: Int = 150
    const val StatusExitMillis: Int = 110

    const val ResultHoldMillis: Long = TransferDetailHoldMillis

    /**
     * 结果图标弹入的**起始缩放**（0.55f）。
     *
     * 与 [Motion.IconSwapScale]（0.72f）的区别说清楚：那个是"图标**互换**"的起始档，
     * 两个图标都在屏上做过交叠；这里是"**从无到有**"（`alpha` 同步从 0 起）
     * ⇒ 需要更小的起点才看得出"弹出来"，0.72 会读成"轻微一顿"。
     *
     * ⚠️ 再小（如 0.3）会让 14dp 的图标中途只有 7.7dp —— 那一瞬间像一颗"点"，
     * 与圆形箭头/勾勾的轮廓分辨不出 ⇒ 0.55 是"看得出弹、仍认得出形"的下限。
     */
    const val ResultPopFrom: Float = 0.55f

    /**
     * 任务数变化时的**脉冲峰值**（1.06f = 放大 6%）。
     *
     * ## 为什么是 6%（很小）
     *
     * 这一格在 20dp 高的信息栏里，右边紧邻屏幕边缘。放大 6% ⇒ 14dp 图标变 14.84dp、
     * 2 字符文案行高变化不到 1dp —— 用户感知到的是"**这一块好像呼吸了一下**"，
     * 而不是"图标跳了一下"。脉冲的目的是"确认数字更新了"，不是"吸引注意力"
     * （真正需要注意力的是任务本身，不是计数）。
     */
    const val PulseScale: Float = 1.06f

    /** 脉冲放大段时长（ms）。 */
    const val PulseInMillis: Int = 140

    /** 脉冲回落段时长（ms）。 */
    const val PulseOutMillis: Int = 180

    /**
     * 「正在终止…」过渡文案（队长裁决 B + 文案）。
     *
     * ## 为什么需要它（而不是点了就立刻从列表消失）
     *
     * `job.cancel()` 是**协作式**的（`FileTransfer` 每块前 `ensureActive`），
     * 从"点终止"到"协程真的走到 catch"有几个百 ms。
     *
     * ```
     * 乐观移除 ⇒ 取消失败时列表已消失 ⇒ UI 说了不实的话
     * B + 文案 ⇒ 用户看到「正在终止…」⇒ 慢可以解释，说谎不能
     * ```
     */
    const val TerminatingLabel: String = "正在终止…"
}
