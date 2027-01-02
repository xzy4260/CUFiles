package com.cufiles.ui.glass

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlinx.coroutines.delay

/**
 * 弹窗 / 侧栏的**薄包装**。
 *
 * ## 0.7.0 回退说明
 *
 * 0.6.0 这里做过"glass 生效 → `GlassDialog` / `GlassBottomSheet`，
 * 否则 → `OverlayDialog` / `OverlayBottomSheet`"的二选一分派。本轮按用户要求
 * 「还是不用全局 glass 组件了，恢复原效果」，`GlassDialog` / `GlassBottomSheet`
 * 两条分支**整条删除** —— 现在只剩原来那条路径，也就是 0.5.0 的弹窗/侧栏。
 *
 * ## 那为什么还留着这层包装
 *
 * 因为 `ui/browser/BrowserOverlays.kt` 里有 3 处调用（新建弹窗 / 排序弹窗 / 侧栏），
 * 而这个文件**本轮不由我修改**（它归 browser-engineer）。把包装留着、行为改回原样，
 * 并行两条分支就都能编过；下一轮把调用点直接换成 `OverlayDialog` /
 * `OverlayBottomSheet` 后，本文件即可整个删除。
 *
 * 包装里的参数映射与 0.5.0 逐字一致（`insideMargin` / `backgroundColor`），
 * 所以观感与 0.5.0 **完全等同**，不是"接近"。
 */

/**
 * 弹窗（原 Miuix `OverlayDialog`，恒定）。
 *
 * @param insideMargin 内容内边距，与 `DialogDefaults.insideMargin` 同语义。
 *
 * ## 0.1.41 t4：**必须显式传 `backgroundColor`**（用户第 5 条「纯黑太丑」的同一根因）
 *
 * 改前这里**没有**传 `backgroundColor`，于是落库默认
 * `DialogDefaults.backgroundColor()` —— 它在 miuix 里是
 * `MiuixTheme.colorScheme.background`（0.9.5-rc03 源码 `layout/DialogContentLayout.kt` 的定义处）。
 * 而本工程的 `background` 深色是**页面纯黑**（`PureBlackBackground`），
 * 于是「新建」「排序」两个弹窗在深色下**与页面同色**，边界只剩内容自己的卡片。
 * 实测（emulator-5556 / 0.1.40 / 深色）：弹窗内空白 `#000000`，与弹窗外页面 `#000000` **逐像素相同**。
 *
 * 传 `surfaceVariant` 而不是本地写死一个深灰，理由与 `CuSheetPopup` 的 `panelColor`
 * 完全同源（那里有完整推导）：它是本工程层级台阶里**夹在页面与卡片之间**的那一档，
 * 两套主题下都成立，且让"弹窗/面板体用 `surfaceVariant`"成为**可复制的做法**。
 *
 * ⇒ 一个包装点同时修好「新建」`NewEntryDialog` 与「排序」`SortDialog`，
 * 两个调用点（`ui/browser/BrowserOverlays.kt`）一行都不用动。
 *
 * ## ⚠️ 同病**未修**的一处（本轮明确不做，见下）
 *
 * `RemoteStoreActionsSheet`（`ui/remote/RemoteProtocolPicker.kt`）也是底部吸附面板，
 * 主体同样用 `colors.surface`（深色 ⇒ 纯黑），**但它不能"顺手"跟着改**：
 * 那里除了令牌错，还有 **① 进场是硬切**（面板可见性完全由调用方的
 * `if (!visible) return` 挂/摘组合，面板本身没有任何位移/淡入，只有内部动作行有动画）、
 * **② 圆角 20dp 不成族**（既有面板是 24dp `GlassPopupDefaults` / 28dp `SheetPopupCornerRadius`）。
 * 三个问题叠在一起，而它的入口是"长按已保存的网络存储"——开发机上没有已保存项，
 * **无法实机验证**。按本轮纪律（"改了但无法验证"不落），**本轮不做、记入下一轮**。
 */
@Composable
fun CuDialog(
    show: Boolean,
    title: String?,
    summary: String?,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    insideMargin: DpSize = DpSize(24.dp, 20.dp),
    content: @Composable () -> Unit,
) {
    OverlayDialog(
        show = show,
        title = title,
        summary = summary,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        insideMargin = insideMargin,
        // 弹窗体色：见上方 KDoc（改前不传 ⇒ 落到 `colorScheme.background` ⇒ 深色与页面同色）。
        backgroundColor = MiuixTheme.colorScheme.surfaceVariant,
        content = content,
    )
}


/**
 * 0.1.73：**玻璃底部面板**（库 `GlassBottomSheet`）——所有从底部升起的面板统一走它。
 *
 * 由 [CuSheetPopup] 在 glass 可用且存在 root 录制宿主时转接：玻璃材质 / 渐进模糊 /
 * 底部升起的弹簧 / 遮罩 / 返回键 / IME 安全区全部由库的 Glass 组件负责，不再使用
 * 原先的纯色 `OverlayBottomSheet` 风格自绘面板。
 */
@Composable
fun BoxScope.CuGlassBottomSheet(
    show: Boolean,
    onDismissRequest: () -> Unit,
    onDismissed: () -> Unit,
    title: String?,
    backdrop: top.yukonga.miuix.kmp.blur.LayerBackdrop?,
    modifier: Modifier = Modifier,
    maxWidth: Dp = 560.dp,
    cornerRadius: Dp = 28.dp,
    showHandle: Boolean = true,
    handleColor: androidx.compose.ui.graphics.Color? = null,
    contentPadding: PaddingValues = PaddingValues(bottom = 8.dp),
    enableNestedScroll: Boolean = true,
    body: @Composable (PaddingValues) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val host = LocalCuGlassMenuBackdropHost.current
    val token = remember { Any() }
    LaunchedEffect(show, host, token) {
        if (show) {
            host?.request(token)
            return@LaunchedEffect
        }
        delay(BackdropReleaseDelayMillis)
        host?.release(token)
    }
    DisposableEffect(host, token) {
        onDispose { host?.release(token) }
    }
    val ld = LocalLayoutDirection.current
    GlassBottomSheet(
        onDismissRequest = onDismissRequest,
        show = show,
        backdrop = backdrop,
        modifier = modifier,
        title = title,
        cornerRadius = cornerRadius,
        sheetMaxWidth = maxWidth,
        enableNestedScroll = enableNestedScroll,
        dragHandleColor = if (showHandle) {
            handleColor ?: colors.onSurfaceVariantSummary.copy(alpha = 0.2f)
        } else {
            androidx.compose.ui.graphics.Color.Transparent
        },
        onDismissFinished = onDismissed,
        content = { padding ->
            body(
                PaddingValues(
                    start = padding.calculateLeftPadding(ld),
                    top = padding.calculateTopPadding(),
                    end = padding.calculateRightPadding(ld),
                    bottom = padding.calculateBottomPadding() + contentPadding.calculateBottomPadding(),
                ),
            )
        },
    )
}

/**
 * 0.1.73：玻璃版弹窗（用于「属性」等需要 Miuix glass 语言的场景）。
 *
 * 设备 / 用户禁用 glass 时**退回**原来的 [CuDialog]（功能、尺寸、按钮完全一致），
 * 这样 API 24~32 或用户关掉 glass 都不会出现空白/崩溃。
 */
@Composable
fun CuGlassDialog(
    show: Boolean,
    title: String?,
    summary: String?,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    centered: Boolean = false,
    insideMargin: DpSize = DpSize(24.dp, 20.dp),
    /** 退场动画播完、弹窗真正移除后回调（调用方据此清掉内容 / 卸载；必填，漏传会静默不卸载）。 */
    onDismissFinished: () -> Unit,
    content: @Composable () -> Unit,
) {
    val host = LocalCuGlassMenuBackdropHost.current
    if (!isGlassFeatureEnabled() || host == null) {
        if (centered) {
            OverlayDialog(show = show, title = title, summary = summary, largeScreen = true,
                onDismissRequest = onDismissRequest, onDismissFinished = onDismissFinished,
                insideMargin = insideMargin, modifier = modifier, content = content)
            return
        }
        CuDialog(
            show = show,
            title = title,
            summary = summary,
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            insideMargin = insideMargin,
            content = content,
        )
        // 非 glass 退化路径没有库的退场动画：给一点延时再通知收尾，避免调用方立刻卸载。
        LaunchedEffect(show) {
            if (!show) {
                delay(220)
                onDismissFinished()
            }
        }
        return
    }
    // 0.1.74：请求 root 层按需录制 backdrop，传真实 Backdrop 给 GlassDialog；
    // 之前 backdrop=null 时库退化为不透明面板，看起来不是 glass；同时显式用
    // surfaceContainerHigh 作为容器色（深色 #262629 / 浅色 #EBEDF0），避免默认
    // colorScheme.background 在纯黑深色主题下变成全黑。
    val colors = MiuixTheme.colorScheme
    val token = remember { Any() }
    LaunchedEffect(show, host, token) {
        if (show) {
            host.request(token)
            return@LaunchedEffect
        }
        delay(BackdropReleaseDelayMillis)
        host.release(token)
    }
    DisposableEffect(host, token) {
        onDispose { host.release(token) }
    }
    GlassDialog(
        onDismissRequest = onDismissRequest,
        largeScreen = if (centered) true else null,
        show = show,
        backdrop = host.backdrop,
        modifier = modifier,
        title = title,
        summary = summary,
        insideMargin = insideMargin,
        containerColor = colors.surfaceContainerHigh,
        onDismissFinished = onDismissFinished,
        content = content,
    )
}

/**
 * 侧栏 / 底部面板（0.1.73：统一走库的 [GlassBottomSheet] 玻璃组件）。
 *
 * 没有 glass 能力或没有 root 录制宿主时退回原 `OverlayBottomSheet`，功能不变。
 */
@Composable
fun BoxScope.CuBottomSheet(
    show: Boolean,
    title: String?,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val host = LocalCuGlassMenuBackdropHost.current
    if (isGlassFeatureEnabled() && host != null) {
        CuGlassBottomSheet(
            show = show,
            onDismissRequest = onDismissRequest,
            onDismissed = {},
            title = title,
            backdrop = host.backdrop,
            modifier = modifier,
            contentPadding = PaddingValues(0.dp),
            body = { content() },
        )
    } else {
        OverlayBottomSheet(
            show = show,
            title = title,
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            backgroundColor = MiuixTheme.colorScheme.surface,
            content = content,
        )
    }
}
