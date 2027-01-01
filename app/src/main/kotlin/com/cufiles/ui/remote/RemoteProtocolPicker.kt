package com.cufiles.ui.remote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteProtocol
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.glass.CuGlassBottomSheet
import com.cufiles.ui.glass.CuGlassMenuBackdropHost
import com.cufiles.ui.glass.CuGlassMenuRegistrar
import com.cufiles.ui.glass.CuGlassMenuTriggerState
import com.cufiles.ui.glass.CuGlassMorphPanel
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import com.cufiles.ui.glass.LocalCuGlassMenus
import com.cufiles.ui.glass.isGlassFeatureEnabled
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassPopup
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.CloudCloudDrive
import top.yukonga.miuix.kmp.icon.symbol.CloudService
import top.yukonga.miuix.kmp.icon.symbol.Computer
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.icon.symbol.NetworkCollaboration
import top.yukonga.miuix.kmp.icon.symbol.Router
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.SinkFeedback
import top.yukonga.miuix.kmp.utils.pressable

/**
 * 协议选择浮层（用户第 ⑩ 条：点侧栏加号后选 FTP / FTPS / SFTP / SMB / WebDAV / S3）。
 *
 * ## 0.1.21（用户第 ①② 条）：这一层现在**与三点按钮完全同一套实现**
 *
 * 用户原话（第三次反馈）：
 *
 * > 「侧栏右上角的加号点击动画有问题，**是从设置按钮开始的动画**，并且动画行为仍与
 * > 主界面右上角三个点不太一致，**请能照搬就全部照搬**，反正效果必须完全一致」
 *
 * 所以本文件不再自己实现"从锚点长出来的浮层"：
 *
 * | 环节 | 由谁提供 | 与三点按钮是否同一份代码 |
 * |---|---|---|
 * | 触发按钮（按压 alpha 0.6 / SinkFeedback / ContextClick / 无圆底） | [CuGlassMenuTrigger] | **是** —— 同一个函数 |
 * | 形变面板（尺寸+中心两条弹簧 / 圆角插值 / 图标被复制搬进面板） | [CuGlassMorphPanel] → 库 `GlassTransformPopup` | **是** —— 同一个组件 |
 * | 绘制层级（整屏 root 层，按 window 坐标只解释一次） | [CuGlassMenuRegistrar] + `CuGlassMenuLayer` | **是** —— 同一个登记表 |
 *
 * 1.6.0 用的是库 `GlassPopup`（`GlassPopupSurfaceKt`）—— 它**只插值位置**，没有尺寸形变、
 * 没有图标搬运。这就是"加号没有形变、三点有"的根本原因（javap 核对：
 * `GlassIconDropdownMenuKt` 用的是 `GlassTransformPopupKt`，**没有**引用 `GlassPopupKt`）。
 *
 * ## 0.1.21（用户第 ② 条）：图标里嵌协议英文缩写、去掉灰色小字
 *
 * 用户原话：
 *
 * > 「弹出的悬窗里**图标里要带对应协议的英文**（是图标里加，过长请缩写），**去掉灰色小字
 * > 显示**，只要对应协议名即可，记得处理好因不显示灰色小字造成的**悬窗大小变小及动画**等」
 *
 * - 0.2.9 加号菜单统一使用 Miuix 符号，已保存连接继续用 [RemoteProtocolBadge] 标识协议；
 * - 每行只剩**一行**协议名 ⇒ 悬窗高度从 6×~52dp 降到 6×~44dp；
 *   `GlassTransformPopup` 的终点尺寸是**测量出来的内容尺寸**，所以形变终点自动收紧；
 *   这里只把 `GlassPopupSizing` 的 `maxHeight` 显式钉在"六行刚好放得下"的量级上，
 *   避免小屏上这个浮层反而撑到默认的 416dp 上限。
 *
 * @param show 是否展开。
 * @param onDismiss 请求关闭（点遮罩 / 返回键）。
 * @param optionBounds 被点的那一行在 window 里的矩形（形变起点，见 §③）。
 */

/** 协议浮层的圆角（与 `GlassPopupDefaults.CornerRadius` = 24dp 同档，形变时插值到它）。 */
internal val ProtocolMenuCornerRadius: Dp = 24.dp

/**
 * 协议行高（单行版本）。
 *
 * 44dp = `GlassPopupDefaults.ItemMinHeight`：删掉灰色小字后如果沿用 52dp，
 * 六行之间会显得松松垮垮（两个相邻行的文字基线间距过大，读起来像"断开的列表"）。
 */
internal val ProtocolRowHeight: Dp = 44.dp

/**
 * 协议徽标：**英文缩写装在图标里**（用户第 ② 条）。
 *
 * ## 缩写规则（写死在这里，避免每个调用点各自缩写）
 *
 * | 协议 | 缩写 | 规则 |
 * |---|---|---|
 * | FTP | `FTP` | ≤4 字符，原样 |
 * | FTPS | `FTPS` | ≤4 字符，原样 |
 * | SFTP | `SFTP` | ≤4 字符，原样 |
 * | SMB | `SMB` | ≤4 字符，原样 |
 * | WebDAV | `DAV` | **>4 字符 ⇒ 去掉"Web"前缀**，保留协议里**有区分度**的那一段 |
 * | S3 | `S3` | 原样 |
 *
 * 规则只有一条：**≤4 字符原样；>4 字符取最有辨识度的尾段**（`WebDAV` 的辨识度在
 * `DAV` —— `Web` 是通用前缀，去掉它反而更清楚，也不会和"网页"混淆）。
 * 4 这个上限来自量测：26dp 的徽标内框（= 24dp 图标 + 1dp 边）里，8sp 的
 * `Medium` 字重下 4 个字符 ≈ 17dp，左右各留 3dp；5 个字符会顶到边。
 *
 * ## 为什么是"方形圆角徽标 + 文字"而不是"Miuix 云图标"
 *
 * 用户明确要求在**图标里**加英文。云图标上叠字会互相打架（云是白色填充，
 * 8sp 的字压上去糊成一团）。方形徽标是 MIUI 里"应用图标"的标准形态，
 * 与列表的 44dp 行高、`BasicComponent` 的图标列都能对上。
 *
 * ## 颜色只走令牌
 *
 * 底色与文字均由 [StorageIconTile] 根据主题配色，深色模式提高前景与背景的对比度。
 *
 * @param size 徽标边长（默认 26dp：比 24dp 图标大 1dp 边，够 8sp 的字不贴边）。
 */
@Composable
fun RemoteProtocolBadge(
    protocol: RemoteProtocol,
    modifier: Modifier = Modifier,
    size: Dp = RemoteProtocolBadgeSize,
) {
    StorageIconTile(size, modifier) { accent ->
        Text(
            text = remoteProtocolAbbreviation(protocol),
            color = accent,
            fontSize = if (size > RemoteProtocolBadgeSize) 9.sp else RemoteProtocolBadgeFontSize,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 12.sp,
            letterSpacing = RemoteProtocolBadgeLetterSpacing,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

@Composable
private fun StorageIconTile(size: Dp, modifier: Modifier = Modifier, icon: @Composable (Color) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val accent = lerp(colors.primary, colors.onSurface, if (dark) .40f else .22f)
    val fill = lerp(colors.surfaceContainer, colors.primary, if (dark) .22f else RemoteProtocolBadgeFillAlpha)
    Box(modifier.size(size).squircleClip(size * RemoteProtocolBadgeCornerRatio).background(fill),
        contentAlignment = Alignment.Center) { icon(accent) }
}

@Composable
internal fun StorageIcon(symbol: VariableSymbol, size: Dp = RemoteProtocolBadgeSize) {
    StorageIconTile(size) { color -> CuIcon(symbol, null, size = size * .65f, tint = color) }
}

/**
 * 协议的英文缩写（**纯函数**，被单测钉住 —— 缩写漂移会让用户认不出协议）。
 *
 * 规则见 [RemoteProtocolBadge] 的表格：≤4 字符原样，>4 字符取有辨识度的尾段。
 */
fun remoteProtocolAbbreviation(protocol: RemoteProtocol): String = when (protocol) {
    RemoteProtocol.FTP -> "FTP"
    RemoteProtocol.FTPS -> "FTPS"
    RemoteProtocol.SFTP -> "SFTP"
    RemoteProtocol.SMB -> "SMB"
    // >4 字符：去掉通用前缀 "Web"，保留 DAV。
    RemoteProtocol.WEBDAV -> "DAV"
    RemoteProtocol.S3 -> "S3"
}

/** 徽标边长。 */
internal val RemoteProtocolBadgeSize: Dp = 26.dp

/** 徽标圆角比例（0.32 ⇒ 26dp 上约 8.3dp，与 MIUI 应用图标的"squircle 感"一致）。 */
internal const val RemoteProtocolBadgeCornerRatio: Float = 0.32f

/** 徽标底色 = 主色的这个 alpha（够看清是一个"色块"，又不抢标题）。 */
internal const val RemoteProtocolBadgeFillAlpha: Float = 0.14f

/**
 * 徽标字号。8sp 是"26dp 里 4 个字符仍可读"的上限：
 * 实测 9sp 时 `FTPS` 已经有 19dp 宽，两侧各只剩 3.5dp，屏幕上会显得贴边。
 */
internal val RemoteProtocolBadgeFontSize: androidx.compose.ui.unit.TextUnit = 8.sp

/** 负字距：8sp 小字在粗字重下会显得挤，-0.2sp 刚好把 4 个字符收进 17dp。 */
internal val RemoteProtocolBadgeLetterSpacing: androidx.compose.ui.unit.TextUnit = (-0.2).sp

/**
 * 协议浮层：**登记到 root 层的形变面板**（与三点按钮同一套，见文件头的表）。
 *
 * 与 [RemoteProtocolPickerPopup] 的分工：这个走 glass（有形变、有 backdrop），
 * 那个是**没有宿主时的退化路径**（库 `GlassPopup`，功能一样、没有形变）。
 *
 * @param state 触发按钮的状态（**必须是加号那个**：`anchor` 就是加号的矩形）。
 * @param show 是否展开。
 * @param anchorBounds 加号在 window 里的矩形。只在"某一行还没上报过"时当兜底起点用
 *   （`GlassPopupAnchor.containerBounds` 是库的 internal API，我们读不到）。
 * @param onDismiss 请求关闭（点遮罩 / 返回键）。
 * @param onPick 选中一个协议；第二个参数是**那一行**的矩形。
 */
@Composable
fun BoxScope.CuProtocolMorphMenu(
    state: CuGlassMenuTriggerState,
    show: Boolean,
    anchorBounds: Rect,
    onDismiss: () -> Unit,
    onPick: (RemoteProtocol, Rect) -> Unit,
    onPickTree: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val host = LocalCuGlassMenuBackdropHost.current
    val colors = MiuixTheme.colorScheme

    // 每行自己上报矩形（按协议键存）。用 `boundsInWindow` 而不是局部坐标：
    // 形变面板按 window 坐标定位，局部坐标会让"起点"整体偏一个侧栏位移。
    val optionBounds = remember { androidx.compose.runtime.mutableStateMapOf<RemoteProtocol, Rect>() }

    // ## 0.1.21（用户第 ① 条）：这里**就地画**，不再登记到 root 层
    //
    // 登记到 root 层（`LocalCuGlassMenus` → `CuGlassMenuLayer` → `Scaffold.popupHost`）
    // 是三点按钮那一套的正确做法，但它在这个位置**不成立**，原因是绘制顺序：
    //
    // ```
    // Box(BrowserScreen 根)
    // ├── Scaffold              ← popupHost 在它内部
    // └── CuSidebar             ← 声明在 Scaffold **之后** ⇒ 整个抽屉画在 popupHost 之上
    // ```
    //
    // 抽屉是**不透明**的（`background(colorScheme.surface)`、320dp 宽、占满高度），
    // 而面板正好长在抽屉里的加号旁边 ⇒ 登记到 popupHost 会让面板**被抽屉盖住**。
    // 实机表现非常有迷惑性：加号图标消失了（`GlassTransformPopup` 在形变期间会把
    // 锚点内容 `contentHidden`），但面板一个像素都看不见 —— 看起来像"点了没反应"。
    //
    // 所以这里改成**就地画**：调用点（`CuSidebar` 的根 `Box`）本身满足
    // "整屏 + 无裁剪 + 无位移 + 在抽屉之上"这四个条件，window 坐标同样只解释一次。
    // **用的仍是同一个 `GlassTransformPopup`**（`CuGlassMorphPanel` 内部就是它）。
    //
    // 借用录制层的协议仍然保留（展开时 `request()`、退场后 `release()`），
    // 因此浮层的玻璃采样与三点面板同源。
    CuGlassMenuRegistrar(
        state = state,
        show = show,
        onDismissRequest = onDismiss,
        backdropHost = host,
    ) {
            CuGlassMorphPanel(
            modifier = modifier,
            state = state,
            show = show,
            onDismissRequest = onDismiss,
            backdrop = host?.backdrop,
            sizing = GlassPopupSizing(maxHeight = StorageMenuMaxHeight),
            contentPadding = PaddingValues(vertical = 6.dp),
            // ── 0.1.23 用户第 2 条：点加号瞬间闪现蓝色加号图标 ──────────────────
            //
            // 用户原话：「**点加号瞬间闪现蓝色加号图标，修复**」。
            //
            // 根因：`GlassTransformPopup` 展开的第一帧会把 `anchorContent` **画在锚点
            // （加号按钮）的位置上**，作为形变的"起始素材"。而这里原本写的是
            // `CuSymbols.addCircle`（**实心圆形**加号）+ `colors.primary`（品牌蓝）——
            // 触发按钮本身却是顶栏里一枚**白色/无底色的 `+`**（`MiuixIcons.Symbol.Add`
            // + `onSurface`）。于是那一瞬用户看到的是"加号突然变成蓝色的圆加号"，
            // 再被形变吃掉 → 观感就是"闪了一下蓝色图标"。
            //
            // 修法：让起始素材与触发按钮**逐项一致**（同一枚 symbol、同一个颜色令牌、
            // 同一个 24dp 尺寸）。形变的第一帧因此与原按钮像素级重合，用户看到的是
            // "这个加号自己长开来"，而不是"换了一个图标"。
            // 与三点菜单同法：让起始素材与触发按钮逐项一致（MiuixIcons.Symbol.Add / 24dp / onSurface），
            // 并配合 `anchorAlpha = 0f` + 44dp 锚点让图标副本按原比例缩小/放大，
            // 关闭时是「回到原加号」而不是从面板大小缩回。
            anchorContent = {
                CuIcon(
                    symbol = MiuixIcons.Symbol.Add,
                    contentDescription = null,
                    size = 24.dp,
                    tint = colors.onSurface,
                )
            },
            anchorAlpha = 0f,
        ) {
            LocalTreeOption { onDismiss(); onPickTree() }
            RemoteProtocol.entries.forEach { protocol ->
                ProtocolMenuItem(
                    protocol = protocol,
                    onBoundsChange = { optionBounds[protocol] = it },
                    onClick = {
                        val rect = optionBounds[protocol] ?: anchorBounds
                        onPick(protocol, rect)
                    },
                )
            }
        }
    }
}

/**
 * 借用三点面板那份"按需录制层"（展开时请求、退场播完再释放）。
 *
 * 与 `CuGlassMenuRegistrar` 里的那段是同一套协议；单独抽出来是因为本浮层
 * **不登记**到 root 层（理由见 [CuProtocolMorphMenu] 的注释），只需要借用录制层。
 *
 * 收起后等的 `600ms` 与 `GlassMenu.BackdropReleaseDelayMillis` 同源：
 * `GlassMotion.transformBounds(false)` 视觉上约 450ms 落定，留 150ms 余量让最后一帧
 * 模糊仍有素材。**只在用户真的点过加号之后发生一次**，不是常驻开销。
 */
@Composable
private fun RecallBackdrop(host: CuGlassMenuBackdropHost?, show: Boolean) {
    // 0.1.63：共享录制层按 token 计数，避免与三点菜单/任务面板互相摘掉。
    val token = remember { Any() }
    LaunchedEffect(show, host, token) {
        if (host == null) return@LaunchedEffect
        if (show) {
            host.request(token)
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(600)
        host.release(token)
    }
    DisposableEffect(host, token) {
        onDispose { host?.release(token) }
    }
}

/** 协议浮层的高度上限（六行 44dp + 上下 6dp 内边距 + 行间分隔余量）。 */
internal val ProtocolMenuMaxHeight: Dp = 288.dp
private val StorageMenuMaxHeight = ProtocolMenuMaxHeight + ProtocolRowHeight

@Composable
private fun LocalTreeOption(onClick: () -> Unit) {
    StorageMenuRow("本地存储", Modifier, onClick) { StorageIcon(CuSymbols.folder) }
}

/**
 * 协议浮层里的一行：**徽标（含英文缩写）+ 协议名**，单行、上报自身矩形。
 *
 * 用户第 ② 条：「去掉灰色小字显示，**只要对应协议名即可**」。
 * 所以这里**没有** `protocol.description` 那一行 —— 这也是浮层变矮的直接原因。
 */
@Composable
private fun ProtocolMenuItem(
    protocol: RemoteProtocol,
    onBoundsChange: (Rect) -> Unit,
    onClick: () -> Unit,
) {
    val symbol = when (protocol) {
        RemoteProtocol.FTP -> MiuixIcons.Symbol.NetworkCollaboration
        RemoteProtocol.FTPS -> MiuixIcons.Symbol.Lock
        RemoteProtocol.SFTP -> MiuixIcons.Symbol.Router
        RemoteProtocol.SMB -> MiuixIcons.Symbol.Computer
        RemoteProtocol.WEBDAV -> MiuixIcons.Symbol.CloudService
        RemoteProtocol.S3 -> MiuixIcons.Symbol.CloudCloudDrive
    }
    StorageMenuRow(protocol.displayName, Modifier.onGloballyPositioned { onBoundsChange(it.boundsInWindow()) },
        onClick) { StorageIcon(symbol) }
}

@Composable
private fun StorageMenuRow(title: String, modifier: Modifier, onClick: () -> Unit, icon: @Composable () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(ProtocolRowHeight)
            .squircleClip(14.dp)
            .pressable(
                interactionSource = interactionSource,
                indication = remember { SinkFeedback() },
                role = Role.Button,
                delay = 0L,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClickLabel = "选择 $title",
                onClick = onClick,
            )
            .padding(horizontal = ProtocolRowHorizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        icon()
        Spacer(Modifier.width(ProtocolRowIconGap))
        Text(
            text = title,
            style = MiuixTheme.textStyles.body2,
            color = colors.onSurface,
            maxLines = 1,
        )
    }
}

/** 行内水平内边距（与 `GlassPopupDefaults.ItemPaddingHorizontal` 同档）。 */
internal val ProtocolRowHorizontalPadding: Dp = 16.dp

/** 徽标与协议名之间的间距。 */
internal val ProtocolRowIconGap: Dp = 12.dp

/**
 * **退化路径**的协议选择浮层：没有 root 宿主 / 设备不支持 RuntimeShader / 用户关掉 glass
 * 时使用（库 `GlassPopup`，**没有形变**，但仍从加号位置长出来）。
 *
 * 保留它是为了"功能一项不少"：`CuSidebar` 之外的调用点（`RemoteStoreHost` 的兜底、
 * 单元测试里的静态组合）没有 root 登记表，只能走这一条。
 *
 * @param anchorBounds 加号在 window 里的矩形。
 */
@Composable
fun BoxScope.RemoteProtocolPickerPopup(
    show: Boolean,
    anchorBounds: Rect,
    onDismiss: () -> Unit,
    onPick: (RemoteProtocol, Rect) -> Unit,
    onPickTree: (() -> Unit)? = null,
) {
    val colors = MiuixTheme.colorScheme
    val optionBounds = remember { androidx.compose.runtime.mutableStateMapOf<RemoteProtocol, Rect>() }

    GlassPopup(
        show = show,
        onDismissRequest = onDismiss,
        anchorBounds = anchorBounds,
        backdrop = null,
        sizing = GlassPopupSizing(maxHeight = if (onPickTree != null) StorageMenuMaxHeight else ProtocolMenuMaxHeight),
        visuals = GlassPopupDefaults.visuals(containerColor = colors.surfaceContainer),
        cornerRadius = ProtocolMenuCornerRadius,
        contentPadding = PaddingValues(vertical = 6.dp),
    ) {
        if (onPickTree != null) LocalTreeOption { onDismiss(); onPickTree() }
        RemoteProtocol.entries.forEach { protocol ->
            ProtocolMenuItem(
                protocol = protocol,
                onBoundsChange = { optionBounds[protocol] = it },
                onClick = {
                    val rect = optionBounds[protocol] ?: anchorBounds
                    onDismiss()
                    onPick(protocol, rect)
                },
            )
        }
    }
}

/**
 * 这个调用点有没有 root 宿主（决定走形变面板还是退化路径）。
 *
 * 拆成 `@Composable` 纯读是为了让 `CuSidebar` 里那一处 `if` 一眼看出判据来自
 * 同一个 [glassMenuAvailable]（与三点按钮**同一个函数**，不是两套口径）。
 */
@Composable
fun protocolMorphMenuAvailable(): Boolean =
    LocalCuGlassMenus.current != null && isGlassFeatureEnabled()

/**
 * 已保存的网络存储的**长按操作**（用户原话：*「长按网络分组的选项支持编辑」*）。
 *
 * ## 为什么是"长按 → 底部动作面板"而不是"长按直接进编辑"
 *
 * 长按除了编辑，还需要一个**删除**入口（用户没明说，但一个只能加不能删的
 * 列表是残缺的）。两个动作放一个面板里，比"长按进编辑、编辑页里再找删除"
 * 少一次跳转，也符合 MIUI 里长按列表项的心智模型。
 *
 * ## 0.1.21：右滑已经能直接给出编辑 / 删除（§④）
 *
 * 侧栏的网络存储行现在**右滑**就露出「删除 / 编辑」两个动作（见
 * `ui/sidebar/SidebarNetwork.kt`），长按这条路径因此变成"备用入口"：
 * 手势不容易被发现时，长按仍然能到达同样的两个动作。两者指向**同一组回调**，
 * 不会出现"长按能删、右滑不能删"这种不一致。
 *
 * ## 动效
 *
 * 面板从底部升起，动作行逐个淡入（`AnimatedVisibility` + 逐项 `staggerDelayMillis`），
 * 与 Miuix 的 `OverlayBottomSheet` 手感一致。
 */
@Composable
fun BoxScope.RemoteStoreActionsSheet(
    visible: Boolean,
    config: RemoteConfig,
    onDismiss: () -> Unit,
    onDismissed: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onConnect: (() -> Unit)? = null,
) {
    val host = LocalCuGlassMenuBackdropHost.current
    val useGlass = isGlassFeatureEnabled() && host != null
    if (!useGlass) {
        if (!visible) {
            androidx.compose.runtime.LaunchedEffect(Unit) { onDismissed() }
            return
        }
        RemoteStoreActionsFallbackSheet(
            visible = true,
            config = config,
            onDismiss = onDismiss,
            onEdit = onEdit,
            onDelete = onDelete,
            onConnect = onConnect,
        )
        return
    }

    val colors = MiuixTheme.colorScheme
    var reveal by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            kotlinx.coroutines.delay(16)
            reveal = true
        }
    }

    CuGlassBottomSheet(
        show = visible,
        onDismissRequest = onDismiss,
        onDismissed = onDismissed,
        title = networkRowTitle(config),
        backdrop = host.backdrop,
        maxWidth = 560.dp,
        cornerRadius = 28.dp,
        showHandle = true,
        contentPadding = PaddingValues(bottom = 14.dp),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(padding)
                .padding(horizontal = 28.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RemoteProtocolBadge(protocol = config.protocol)
                Spacer(Modifier.width(12.dp))
                Text(
                    text = networkRowAddressLine(config) ?: config.urlFor(),
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(10.dp))
            AnimatedVisibility(
                visible = reveal,
                enter = fadeIn(Motion.stateChange()) + expandVertically(Motion.stateChange()),
                exit = fadeOut(Motion.stateChange()) + shrinkVertically(Motion.stateChange()),
            ) {
                Column {
                    if (onConnect != null) {
                        SheetAction(
                            symbol = CuSymbols.sync,
                            title = "连接并打开",
                            onClick = onConnect,
                        )
                    }
                    SheetAction(
                        symbol = CuSymbols.pencil,
                        title = "编辑",
                        onClick = onEdit,
                    )
                    SheetAction(
                        symbol = CuSymbols.cancel,
                        title = "删除这条网络存储",
                        destructive = true,
                        onClick = onDelete,
                    )
                }
            }
        }
    }
}

/**
 * 无 glass 能力 / 无 root 宿主时的退化动作面板（原自绘底部 Dialog）。
 * 有 glass 时不会走这里。
 */
@Composable
private fun RemoteStoreActionsFallbackSheet(
    visible: Boolean,
    config: RemoteConfig,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onConnect: (() -> Unit)?,
) {
    if (!visible) return
    val colors = MiuixTheme.colorScheme
    var reveal by remember(visible) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(visible) {
        kotlinx.coroutines.delay(16)
        reveal = true
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.windowDimming)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .background(colors.surface)
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 36.dp, height = 4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(colors.dividerLine),
                    )
                }
                Row(
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RemoteProtocolBadge(protocol = config.protocol)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = networkRowTitle(config),
                            style = MiuixTheme.textStyles.title4,
                            maxLines = 1,
                        )
                        Text(
                            text = networkRowAddressLine(config) ?: config.urlFor(),
                            style = MiuixTheme.textStyles.footnote1,
                            color = colors.onSurfaceVariantSummary,
                            maxLines = 1,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))

                AnimatedVisibility(
                    visible = reveal,
                    enter = fadeIn(Motion.stateChange()) + expandVertically(Motion.stateChange()),
                    exit = fadeOut(Motion.stateChange()) + shrinkVertically(Motion.stateChange()),
                ) {
                    Column {
                        if (onConnect != null) {
                            SheetAction(
                                symbol = CuSymbols.sync,
                                title = "连接并打开",
                                onClick = onConnect,
                            )
                        }
                        SheetAction(
                            symbol = CuSymbols.pencil,
                            title = "编辑",
                            onClick = onEdit,
                        )
                        SheetAction(
                            symbol = CuSymbols.cancel,
                            title = "删除这条网络存储",
                            destructive = true,
                            onClick = onDelete,
                        )
                    }
                }
            }
        }
    }
}
/** 面板里的一行动作（图标 + 文字，按压有下沉反馈）。 */
@Composable
private fun SheetAction(
    symbol: top.yukonga.miuix.kmp.symbol.VariableSymbol,
    title: String,
    onClick: () -> Unit,
    destructive: Boolean = false,
) {
    val colors = MiuixTheme.colorScheme
    val tint = if (destructive) colors.error else colors.onSurface
    BasicComponent(
        title = title,
        onClick = onClick,
        startAction = {
            CuIcon(
                symbol = symbol,
                contentDescription = null,
                tint = tint,
                size = 20.dp,
                modifier = Modifier.padding(end = 14.dp),
            )
        },
    )
}

/**
 * 列表行的**标题**：备注优先，没有备注就显示连接地址（用户第 ④ 条原话）。
 *
 * 用户原话：
 *
 * > 「后面标题显示连接地址（**若备注了显示备注内容**）」
 *
 * 注意这里**不是** `config.displayName`：那个在没填备注时返回 `协议 · 主机`
 * （例如 `FTP · 192.168.1.2`），而用户要的是**完整连接地址**
 * （`ftp://192.168.1.2:21/`）。两者的区别在"同一台机器上跑了两个服务"时很明显：
 * `FTP · nas` 和 `SFTP · nas` 读不出是不是同一个目录，而地址能。
 */
fun networkRowTitle(config: RemoteConfig): String =
    config.remark.ifBlank { config.urlFor() }

/**
 * 列表行的**灰色小字**：`协议名://user@连接地址`（用户第 ④ 条原话）。
 *
 * 返回 `null` 表示**这一行不该有第二行**，调用方要让标题垂直居中。三种情况：
 *
 * 1. **用户在配置里打开了「在侧拉栏隐藏地址」** ⇒ 隐藏（用户原话："若打开了
 *    在侧拉栏隐藏地址则不显示，直接显示标题"）；
 * 2. **没有备注**（标题已经在显示地址）⇒ 小字会和标题重复，隐藏
 *    （用户原话："不影响标题因没填备注而也显示地址的情况" —— 那句是在说
 *    "隐藏地址开关**不该**把标题里的地址也一起灭掉"，而不是"小字要重复一遍地址"）；
 * 3. 地址是占位符（没填主机，`urlFor()` 里有 `<未填写主机>`）⇒ 隐藏。
 *
 * ## 为什么 user 段要用 `user@` 而不是 `user:pass@`
 *
 * 密码绝不出现在界面上（这是本工程从 1.5.0 起的硬规则，`urlFor()` 的文档里写着
 * "不含用户名密码"）。用户名是"这台机器上用哪个账号"的线索，不敏感。
 * 匿名登录（FTP 的 `anonymous`）**不显示** `anonymous@` —— 那是协议的默认值，
 * 写出来只会让每一行都多出 10 个字符却没有信息量。
 */
fun networkRowAddressLine(config: RemoteConfig): String? {
    if (config.hidesAddressInSidebar) return null
    if (config.remark.isBlank()) return null
    if (config.host.isBlank()) return null
    val address = config.urlFor()
    val user = config.user.trim()
    val showUser = user.isNotEmpty() &&
        !(config.protocol == RemoteProtocol.FTP && user.equals("anonymous", ignoreCase = true))
    // ⚠️ 不要在这里再拼 `${config.protocol.key}://`（0.1.22 修）。
    //
    // `config.urlFor()` 返回的**已经是**完整 URL —— 见 `RemoteConfig.kt:290-296`：
    //     buildString { append(scheme); append("://"); append(host); append(':'); append(port) }
    // 所以再拼一次会得到 `ftp://bob@ftp://nas.local:21/`（协议前缀重复、路径出现两个 `//`），
    // 侧栏那一行肉眼可见是错的。用户名前缀只加在 authority 之前，不能带 scheme。
    return if (showUser) "$user@$address" else address
}

/** 行内徽标后的文字列该不该显示第二行（语义化命名，调用点读起来像一句话）。 */
fun hasAddressLine(config: RemoteConfig): Boolean = networkRowAddressLine(config) != null
