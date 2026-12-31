package com.cufiles.ui.browser

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import top.yukonga.miuix.kmp.glass.GlassMotion
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.glass.glassPress

/**
 * **CUFiles 的图标按钮按压反馈**：Melox 玻璃图标按钮那两维，逐条同源。
 *
 * ## 为什么单独立一个文件（而不是在 [CuIconAction] 里就地写）
 *
 * 全工程有**两类**图标按钮，但必须是**同一种手感**：
 *
 * | 调用点 | 组件 |
 * |---|---|
 * | 顶栏（侧栏 / 勾 / 笔⇄叉） | `CuIconAction` |
 * | 侧栏表头（＋ / ⚙） | `CuIconAction` |
 * | 底栏五键里的四键 | `CuIconAction` |
 * | 底栏**同步键**（双箭头） | `SyncButton`（自绘 Canvas，不是 `CuIconAction`） |
 *
 * 底栏那枚同步键是自绘的双箭头（造型与四重过渡都是手画的），不能换成
 * `CuIconAction` —— 但它的**按压缩放**必须和左右四枚一模一样，否则底栏五键
 * 按下去的轻重会不一致（用户对底栏间距/手感一向看得很细：
 * "五键间距 200/199/199/200" 就是他逐像素量出来的）。
 *
 * 所以把"按压 → 缩放 + alpha"抽成这个修饰符，两处**调同一个函数、同一组常数**。
 *
 * ## 参数出处（全部是库的公开符号，不手抄魔数）
 *
 * | 维度 | 取值 | 符号 |
 * |---|---|---|
 * | 缩放 | `glassPressScale(短边, density)`，48dp 下 = **0.90** | `miuix-glass` `GlassPress.kt` |
 * | 缩放弹簧 | 按下 `GlassMotion.pressDown()` = `folmeSpring(0.99, 0.15)` | 同上 |
 * | 松开弹簧 | `GlassMotion.pressUp()` = `folmeSpring(0.99, 0.30)` | 同上 |
 * | 内容 alpha | `GlassTopAppBarDefaults.PressedContentAlpha` = **0.6** | `miuix-glass` `GlassTopAppBar.kt` |
 *
 * ## 与改前（`SinkFeedback`）的差异
 *
 * | | 改前 | 改后（Melox 同款） |
 * |---|---|---|
 * | 缩放 | **0.94**（`SinkFeedback.sinkAmount`，48dp 时 strength=1） | **0.90** |
 * | 缩放弹簧 | `spring(dampingRatio=0.8, stiffness=600)` | `folmeSpring(0.99, 0.15/0.30)` |
 * | 内容 alpha | 无 | **0.6** |
 *
 * ## 为什么同时用 `pressable` 发交互 + 自己读 `collectIsPressedAsState`
 *
 * `glassPress` 只负责**缩放**（它是 `LayoutModifierNode`，把缩放叠在
 * `placeWithLayer` 上），它不碰 alpha；而 alpha 那半条 Melox 是在
 * `GlassButtonSurface` 里另用一个 `updateTransition` 驱动的。
 * 这里是同一件事的等价写法：`interactionSource` 由调用方持有并交给
 * `pressable`（发 `PressInteraction`），本修饰符**旁听**同一个 source
 * 来驱动 alpha。两维共用**同一组弹簧**，因此缩放与变淡严格同步，
 * 不会出现"先缩后淡"的错拍。
 *
 * ## 长按期间必须保持按下态
 *
 * `collectIsPressedAsState` 在 `combinedClickable` 的长按期间**始终为 true**
 * （长按不产生 `Release`，松手才产生），这正是顶栏笔图标长按复制路径时要的：
 * 按住不放的那 500ms 里按钮一直在"按下"形态，松手才回弹。改前用 `pressable`
 * 的 `SinkFeedback` 也是这个性质，没有退化。
 *
 * @param interactionSource 与点击/长按共用的交互源（**必须**是同一个，
 *   否则 alpha 与"是不是真的按在这个按钮上"会脱钩）。
 * @param enabled 禁用时不驱动（缩放与 alpha 都恒为静止值）。
 */
@Composable
fun Modifier.cuPressFeedback(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val active = enabled && pressed

    // 缩放：交给库里那个**同一份** `glassPress`。它自己会按短边算比例
    // （48dp - 10dp = 38dp / 48dp = 0.79 → 被下限夹到 0.90），并自带 pressDown/pressUp。
    // 我们不再另算一遍，避免出现"两套缩放叠乘"（0.9 × 0.9 = 0.81 那种事故）。
    val scaled = if (enabled) glassPress(interactionSource) else this

    // alpha：Melox 的第二维。弹簧与缩放同一组，保证两维同拍。
    val contentAlpha by animateFloatAsState(
        targetValue = if (active) GlassTopAppBarDefaults.PressedContentAlpha else 1f,
        animationSpec = if (active) GlassMotion.pressDown() else GlassMotion.pressUp(),
        label = "cuPressContentAlpha",
    )

    return scaled.graphicsLayer { alpha = contentAlpha.coerceIn(0f, 1f) }
}
