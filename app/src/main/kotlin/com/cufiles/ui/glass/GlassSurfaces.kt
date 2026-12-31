package com.cufiles.ui.glass

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.blur.Backdrop

/**
 * **0.7.0 回退**：全站 glass 面已撤销，这三个修饰符现在都是**空操作**。
 *
 * ## 为什么留着符号而不是直接删文件
 *
 * 用户第 2 条说得很清楚：「还是不用全局 glass 组件了，恢复原效果」。0.6.0 把顶栏、
 * 底栏、圆形按钮都铺了玻璃，本轮全部撤回 —— 观感回到 0.5.0 的白条 + 无玻璃按钮。
 *
 * 但 `ui/browser/BrowserBottomBar.kt` 与 `ui/browser/CuIconAction.kt` 里还有调用点，
 * 而这两个文件**本轮由 browser-engineer 并行修改**。如果我在这里把符号删掉，他那边的
 * 分支会编不过（而且他改的是"去圆形边框"，与 glass 无关，不该被牵连）。
 *
 * 所以本轮的做法是：**符号保留、行为清空**，并且三个函数都带
 * `@Deprecated(level = WARNING)` —— 编译期会提醒"这东西已经什么都不做了"，
 * 但不会打断并行分支。**不用 ERROR 档**是刻意的：`BrowserBottomBar.kt` 的
 * 调用点由另一位同事在同一时间修改，ERROR 档会让他的分支直接编不过，
 * 而那处改动（去圆形边框）与 glass 无关，不该被牵连。等两条分支合并后，
 * 把这三处调用点删干净，本文件即可整个删除。
 *
 * ## 为什么"空操作"是正确语义，而不是"假装工作"
 *
 * 这三个函数原本的契约就是：**glass 不可用时原样返回 `this`**（0.6.0 的文档写的是
 * "每个配方在 `backdrop == null` 或运行时不支持 RuntimeShader 时原样返回，
 * 调用点不需要写 `if`"）。现在只是把这个"不可用"状态固化成**始终**：
 * 返回值与 `backdrop = null` 时逐字节相同，所以界面**必然**回到 0.5.0 观感，
 * 不存在"反射偏了半帧"这种中间态。
 *
 * 参数保留是为了签名兼容（调用点还在传），它们被显式忽略 —— 这一点在函数体里
 * 用 `@Suppress("UNUSED_PARAMETER")` 标出，而不是悄悄丢弃。
 */

/** 整条 bar 的玻璃面 —— 0.7.0 起恒为空操作（恢复普通 `surface` 白条）。 */
@Deprecated(
    message = "0.7.0 已撤销全站 glass：此修饰符现为空操作，调用点应直接删除。",
    level = DeprecationLevel.WARNING,
)
@Composable
@Suppress("UNUSED_PARAMETER")
fun Modifier.glassBarSurface(
    backdrop: Backdrop?,
    cornerRadius: Dp = 0.dp,
    alpha: Float = 1f,
): Modifier = this

/** 圆形图标按钮的玻璃面 —— 0.7.0 起恒为空操作（按钮回到无玻璃底）。 */
@Deprecated(
    message = "0.7.0 已撤销全站 glass：此修饰符现为空操作，调用点应直接删除。",
    level = DeprecationLevel.WARNING,
)
@Composable
@Suppress("UNUSED_PARAMETER")
fun Modifier.glassRoundSurface(
    backdrop: Backdrop?,
    size: Dp,
    alpha: Float = 1f,
): Modifier = this

/** 面板卡片的玻璃面 —— 0.7.0 起恒为空操作（无调用点，保留签名以便下一轮一并删除）。 */
@Deprecated(
    message = "0.7.0 已撤销全站 glass：此修饰符现为空操作，调用点应直接删除。",
    level = DeprecationLevel.WARNING,
)
@Composable
@Suppress("UNUSED_PARAMETER")
fun Modifier.glassCardSurface(
    backdrop: Backdrop?,
    cornerRadius: Dp,
    alpha: Float = 1f,
): Modifier = this
