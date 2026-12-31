package com.cufiles.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.theme.CuFilesIconTints
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.BackdropEffectScope
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.blendColors
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme

/* ────────────────────────────────────────────────────────────────────────────
 * CUFiles Toast 设计稿 v2（**仅 debug 设计稿，未接入任何正式调用点**）
 *
 * 两个方向：
 *  - A「霜纸 Frosted Paper」：CUFiles 自己的纸被抬到最高一层（主推）
 *  - B「轻墨 Ink Capsule」：HyperOS 系统提示胶囊的原形（备选）
 *
 * 与 v1（深色墨玉胶囊 + 彩色图标徽标）的根本差别：
 *  1. 材质反相：浅色下是**白纸**而不是黑条；提示条不再是"外来的一块墨"。
 *  2. 取消徽标：语义不再靠彩色圆角方块，只靠一枚 20dp 行内符号（甚至完全不画）。
 *  3. 信息分层：主信息 + 副信息两行（与三点菜单的「标题 + 说明」同一套排版）。
 *  4. 圆角成族：24dp `GlassShape`（与三点菜单 `GlassPopupDefaults` 同族），不是胶囊。
 * ──────────────────────────────────────────────────────────────────────────── */

/** 提示语义。**没有 Info** —— 绝大多数调用点（22 处里的绝大多数）是纯确认，不需要符号。 */
enum class CuToastTone { Plain, Success, Error }

/* ══════════════════════════════════════════════════════════════════════════
 * 方向 A · 霜纸 Frosted Paper
 * ══════════════════════════════════════════════════════════════════════════ */

/** 霜纸提示条的全部视觉度量（实现时应提升为 tokens）。 */
internal object CuFrostedPaperMetrics {
    /** 圆角：与三点菜单 `GlassPopupDefaults` 同族（24dp），**不是胶囊**。 */
    val Corner: Dp = 24.dp

    /** 单行最小高。 */
    val MinHeight: Dp = 52.dp

    /** 最大宽：411dp 屏上左右各留 ~35dp，不横跨两栏的接缝。 */
    val MaxWidth: Dp = 340.dp

    val PaddingH: Dp = 16.dp
    val PaddingV: Dp = 12.dp

    /** 行内符号：20dp，与标题行高（20dp）等高。 */
    val IconSize: Dp = 20.dp
    val IconGap: Dp = 12.dp

    /** 动作胶囊：28dp 高 ⇒ 带动作的单行提示条仍是 52dp。 */
    val ActionHeight: Dp = 28.dp
    val ActionCorner: Dp = 14.dp
    val ActionPaddingH: Dp = 12.dp
    val ActionGap: Dp = 12.dp

    /** 标题 15sp：大于列表副信息（13sp），小于菜单标题（17sp）——瞬时元素不该比常驻标题重。 */
    val TitleSize = 15.sp
    val TitleLine = 20.sp

    /** 标题行高的 dp 版本（符号 / 动作胶囊要与标题行对齐）。 */
    val TitleLineDp: Dp = 20.dp

    /** 副信息 13sp = `footnote1`。 */
    val DetailSize = 13.sp
    val DetailLine = 18.sp

    /** 真模糊半径。 */
    val BlurRadius: Dp = 30.dp

    /** 玻璃叠色浓度：浅色 0.86 / 深色 0.80（越高越"纸"、越低越"玻璃"）。 */
    const val TintLight = 0.86f
    const val TintDark = 0.80f
}

/**
 * 成功绿 —— **不新增色号**：直接借用图标类型色里那抹草绿
 * （浅 #369260 / 深 #57C08A，两套主题都已按 ≥3:1 实测校过）。
 */
@Composable
private fun successTint(): Color = CuFilesIconTints.image()

/**
 * 与任务状态栏**同一枚**圆头微弧勾（`CuTaskStatusBar.TaskCheckGlyph` 的路径）。
 *
 * 用户曾明确反馈 `MiuixIcons.Symbol.Ok`「偏细且很直」；提示条若用库符号就会和
 * 任务栏那枚勾不是同一支笔。实现时应把这条路径提成共享符号。
 */
@Composable
private fun CuToastCheckGlyph(tint: Color, size: Dp, strokeWidth: Dp) {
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

/**
 * A「霜纸」提示条。
 *
 * @param title 主信息（15sp Medium）。
 * @param detail 副信息（13sp），与三点菜单的「标题 + 说明」同一套排版。
 * @param tone 语义；[CuToastTone.Plain] **不画任何符号**。
 * @param subjectSymbol 对象图标 —— CUFiles 专属：提示条说的是哪个文件，就画那个文件的
 *   类型图标（走 `CuFilesIconTints` 的类型色），而不是一枚通用状态徽标。
 * @param actionLabel 可选动作；中性灰胶囊（品牌蓝留给选中态 / 主按钮）。
 * @param backdrop 页面录制层；`null` 时退化成不透明纸（预览板用）。
 */
@Composable
fun CuFrostedPaperToast(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    tone: CuToastTone = CuToastTone.Plain,
    subjectSymbol: VariableSymbol? = null,
    subjectTint: Color? = null,
    actionLabel: String? = null,
    backdrop: Backdrop? = null,
) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val m = CuFrostedPaperMetrics

    val shape: Shape = remember(m.Corner) { GlassShape(m.Corner) }

    // 纸色 = **层级台阶里最高的那一档**（浅 #FFFFFF / 深 #262629）。
    //
    // 浅色下卡片已经是纯白（顶层），提示条靠阴影抬起来；深色下卡片是 #1F1F22，
    // 提示条必须**再高一档**（`surfaceContainerHigh`）才读得出"浮在卡片之上" ——
    // 这正是本工程配色表里「页面 < 栏 < 卡片 < 输入框，严格递增」那条口径。
    val paper = if (dark) colors.surfaceContainerHigh else colors.surfaceContainer
    val tintAlpha = if (dark) m.TintDark else m.TintLight

    val shadow = remember(dark) {
        Shadow(
            radius = 26.dp,
            color = Color.Black,
            spread = 0.dp,
            offset = DpOffset(0.dp, 8.dp),
            alpha = if (dark) 0.55f else 0.16f,
        )
    }
    // 描边：只在白纸压白卡时负责"读得出边界"，必须极淡。
    val hairline = if (dark) {
        colors.outline.copy(alpha = 0.90f)
    } else {
        colors.outline.copy(alpha = 0.80f)
    }
    // 动作胶囊：浅色用 `surfaceContainerHigh`（白面上的一档灰填充）；
    // 深色下提示条本身已经是最高档，胶囊改用「前景 10% 叠色」再抬一档。
    val actionFill = if (dark) {
        colors.onSurface.copy(alpha = 0.10f)
    } else {
        colors.surfaceContainerHigh
    }

    val blurPx = with(LocalDensity.current) { m.BlurRadius.toPx() }
    val shapeBlock: () -> Shape = remember(shape) { { shape } }
    val effects: BackdropEffectScope.() -> Unit =
        remember(blurPx, paper, tintAlpha) {
            {
                blur(radiusX = blurPx, radiusY = blurPx)
                blendColors(
                    BlurColors(
                        blendColors = listOf(BlendColorEntry(paper.copy(alpha = tintAlpha))),
                        brightness = 0f,
                        contrast = 1f,
                        saturation = 1f,
                    ),
                )
            }
        }
    // 纸面：**永远先铺一层不透明纸**，再叠真模糊。
    //
    // 为什么不是"有 backdrop 才画"：miuix 的 `drawBackdrop` 走 AGSL RuntimeShader，
    // 在不支持的 GPU 上（模拟器 swiftshader 会报 `skia: Shader compilation error`）
    // 整条管线**静默不画** —— 只靠它的话提示条会变成全透明，文字直接压在列表上。
    // 先铺纸 ⇒ 真机上是「模糊 + 86% 纸色」，不支持时退化成「不透明纸」，
    // 两者观感几乎一致（86% 的纸色本来就把底层压到几乎看不见）—— 材质不依赖 GPU 能力。
    val surfaceMod = Modifier
        .background(paper, shape)
        .then(
            if (backdrop != null) {
                Modifier.drawBackdrop(backdrop = backdrop, shape = shapeBlock, effects = effects)
            } else {
                Modifier
            },
        )

    val leading: (@Composable () -> Unit)? = when {
        subjectSymbol != null -> {
            {
                CuIcon(
                    symbol = subjectSymbol,
                    contentDescription = null,
                    tint = subjectTint ?: colors.onSurface,
                    size = m.IconSize,
                )
            }
        }
        tone == CuToastTone.Success -> {
            { CuToastCheckGlyph(tint = successTint(), size = m.IconSize, strokeWidth = 2.dp) }
        }
        tone == CuToastTone.Error -> {
            {
                CuIcon(
                    symbol = CuSymbols.statusError,
                    contentDescription = null,
                    tint = colors.error,
                    size = m.IconSize,
                )
            }
        }
        else -> null
    }

    Row(
        modifier = modifier
            .widthIn(max = m.MaxWidth)
            .dropShadow(shape = shape, shadow = shadow)
            .then(surfaceMod)
            .border(1.dp, hairline, shape)
            .defaultMinSize(minHeight = m.MinHeight)
            .padding(horizontal = m.PaddingH, vertical = m.PaddingV),
        // 双行时符号与**标题行**对齐（不是与整块居中）；单行时整体居中。
        verticalAlignment = if (detail == null) Alignment.CenterVertically else Alignment.Top,
    ) {
        if (leading != null) {
            // 高度锁成标题行高 ⇒ `Alignment.Top` 下正好落在标题行上。
            Box(
                modifier = Modifier.height(m.TitleLineDp),
                contentAlignment = Alignment.Center,
            ) { leading() }
            Spacer(Modifier.width(m.IconGap))
        }

        // `fill = false`：**必须** —— 否则 weight 会把这一列撑到最大约束，
        // 整条提示条就被拉成满宽（那正是 v1 那种"横跨两栏"的长条）。
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                text = title,
                color = colors.onSurface,
                style = MiuixTheme.textStyles.body2.copy(
                    fontSize = m.TitleSize,
                    lineHeight = m.TitleLine,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!detail.isNullOrEmpty()) {
                Text(
                    text = detail,
                    color = colors.onSurfaceContainerVariant,
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontSize = m.DetailSize,
                        lineHeight = m.DetailLine,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }

        if (!actionLabel.isNullOrEmpty()) {
            Spacer(Modifier.width(m.ActionGap))
            // 与标题行同一条中线；28dp 的胶囊上下各溢出 4dp，落在 12dp 的内边距里。
            Box(
                modifier = Modifier.height(m.TitleLineDp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .height(m.ActionHeight)
                        .background(actionFill, GlassShape(m.ActionCorner))
                        .padding(horizontal = m.ActionPaddingH),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = actionLabel,
                        color = colors.onSurface,
                        style = MiuixTheme.textStyles.body2.copy(
                            fontSize = m.TitleSize,
                            lineHeight = m.TitleLine,
                            fontWeight = FontWeight.Medium,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/* ══════════════════════════════════════════════════════════════════════════
 * 方向 B · 轻墨 Ink Capsule（HyperOS 系统提示胶囊的原形）
 * ══════════════════════════════════════════════════════════════════════════ */

// 墨底**恒为深色**（两套主题都是）⇒ 符号必须取**深色主题**那两档色值，
// 否则浅色主题的色值压在墨底上会发闷。两档都取自既有令牌，不新增色号。
private val InkSuccess = Color(0xFF57C08A) // = CuFilesIconTints.image() 的深色档
private val InkError = Color(0xFFF12522) // = Miuix darkColorScheme().error

internal object CuInkCapsuleMetrics {
    /** 40dp 高 + 20dp 圆角 = 胶囊。 */
    val Corner: Dp = 20.dp
    val Height: Dp = 40.dp
    val MaxWidth: Dp = 320.dp
    val PaddingH: Dp = 18.dp
    val PaddingV: Dp = 10.dp
    val IconSize: Dp = 16.dp
    val IconGap: Dp = 8.dp
    val TextSize = 14.sp
    val TextLine = 20.sp
    val BlurRadius: Dp = 24.dp
}

/**
 * B「轻墨」提示条 —— HyperOS 系统提示的原形：深色、极小、单行、居中。
 *
 * **没有动作**：带「撤销」这类出口时本方向不适用（那时自动降级到 A）。
 */
@Composable
fun CuInkCapsuleToast(
    message: String,
    modifier: Modifier = Modifier,
    tone: CuToastTone = CuToastTone.Plain,
    backdrop: Backdrop? = null,
) {    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val m = CuInkCapsuleMetrics

    val shape: Shape = remember(m.Corner) { GlassShape(m.Corner) }

    // 浅色主题下是近黑墨；深色主题下抬到石墨（否则压在纯黑上读不出轮廓）。
    val ink = if (dark) Color(0xFF2E2E33) else Color(0xFF1F1F22)
    val tintAlpha = if (dark) 0.92f else 0.90f
    val content = Color(0xFFF2F2F2)

    val shadow = remember(dark) {
        Shadow(
            radius = 18.dp,
            color = Color.Black,
            spread = 0.dp,
            offset = DpOffset(0.dp, 6.dp),
            alpha = if (dark) 0.60f else 0.24f,
        )
    }
    val hairline = Color.White.copy(alpha = if (dark) 0.14f else 0.10f)

    val blurPx = with(LocalDensity.current) { m.BlurRadius.toPx() }
    val shapeBlock: () -> Shape = remember(shape) { { shape } }
    val effects: BackdropEffectScope.() -> Unit =
        remember(blurPx, ink, tintAlpha) {
            {
                blur(radiusX = blurPx, radiusY = blurPx)
                blendColors(
                    BlurColors(
                        blendColors = listOf(BlendColorEntry(ink.copy(alpha = tintAlpha))),
                        brightness = 0f,
                        contrast = 1f,
                        saturation = 1f,
                    ),
                )
            }
        }
    // 同 A：**先铺不透明墨**再叠模糊（AGSL 不可用时 `drawBackdrop` 整条静默不画）。
    val surfaceMod = Modifier
        .background(ink, shape)
        .then(
            if (backdrop != null) {
                Modifier.drawBackdrop(backdrop = backdrop, shape = shapeBlock, effects = effects)
            } else {
                Modifier
            },
        )

    val leading: (@Composable () -> Unit)? = when (tone) {
        CuToastTone.Success -> {
            { CuToastCheckGlyph(tint = InkSuccess, size = m.IconSize, strokeWidth = 1.8.dp) }
        }
        CuToastTone.Error -> {
            {
                CuIcon(
                    symbol = CuSymbols.statusError,
                    contentDescription = null,
                    tint = InkError,
                    size = m.IconSize,
                )
            }
        }
        CuToastTone.Plain -> null
    }

    Row(
        modifier = modifier
            .widthIn(max = m.MaxWidth)
            .height(m.Height)
            .dropShadow(shape = shape, shadow = shadow)
            .then(surfaceMod)
            .border(1.dp, hairline, shape)
            .padding(horizontal = m.PaddingH, vertical = m.PaddingV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(m.IconGap))
        }
        Text(
            text = message,
            color = content,
            style = MiuixTheme.textStyles.body2.copy(
                fontSize = m.TextSize,
                lineHeight = m.TextLine,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
