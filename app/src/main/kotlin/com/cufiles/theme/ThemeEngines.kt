package com.cufiles.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import com.cufiles.ui.components.rememberCuIndication
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 唯一完整实现的引擎：用 Miuix 的 [MiuixTheme] 包裹内容。
 *
 * ## 为什么**不开** Monet 动态取色
 *
 * 早期版本在 SDK≥31 上走 [ColorSchemeMode.MonetLight] / [ColorSchemeMode.MonetDark]，
 * 结果是配色**跟着壁纸走**：模拟器默认壁纸是灰紫调，整个 App 就渲染成灰紫，
 * 完全不是 MIUI/HyperOS 的观感（用户反馈「配色不行，没有小米的那种感觉」）。
 *
 * MIUI/HyperOS 的系统应用从来不是"壁纸取色"的思路，而是**固定的品牌蓝**：
 * 浅色 #3482FF / 深色 #3D87FF，配白/黑底与中性灰层级。
 *
 * 但这**还不够**：Miuix 官方的 `lightColorScheme()` 只是"组件默认值"，不是"MIUI 观感"。
 * 它把 `surfaceContainerHigh` 定成 #E8E8E8 灰块、`primaryContainer` 定成 #5D9BFF 高饱和蓝块，
 * 大面积铺开就是上一版的廉价感。所以这里用 [cuFilesLightColorScheme] /
 * [cuFilesDarkColorScheme] —— 同一套语义槽位、按 MIUI 实际用色重排的层级，
 * 详见 `theme/CuFilesColorSchemes.kt` 的注释。
 *
 * 代价是放弃"跟随壁纸"的个性化。对文件管理器这类工具应用，品牌一致性
 * 比壁纸联动重要得多，这是有意的取舍。
 *
 * 注：`MiuixCapabilities.MONET_DYNAMIC_COLORS` 仍然保留 —— 它是"设备**能否**
 * 动态取色"的能力事实，与"本 App **是否启用**"是两个不同的问题。将来若要
 * 提供设置项让用户自行选择，直接在这里接 `ThemeController` 即可。
 */
object MiuixThemeEngine : ThemeEngine {
    override val kind: ThemeKind = ThemeKind.MIUIX
    override val isImplemented: Boolean = true

    @Composable
    override fun Content(
        darkTheme: Boolean,
        content: @Composable () -> Unit,
    ) {
        // 不传 controller：配色是 CuFiles 自己的 MIUI 取色表，不掺壁纸颜色也不掺库默认值。
        //
        // 0.1.21 用户第 ③ 条「取消使用纯黑背景配置，深色直接用纯黑就行」：
        // 这里原来还有一个 `pureBlack: Boolean` 参数，透传给
        // `cuFilesDarkColorScheme(pureBlack = …)`。那个参数**已删除** ——
        // 深色配色只有一套，它的页面底就是纯黑（见 `CuFilesColorSchemes.kt`）。
        // 于是"浅色 + pureBlack=true"这种自相矛盾的组合在**类型层面**不再可能构造出来。
        MiuixTheme(
            colors = remember(darkTheme) {
                if (darkTheme) {
                    cuFilesDarkColorScheme()
                } else {
                    cuFilesLightColorScheme()
                }
            },
            content = {
                // ── 0.1.21（NEXIO-UI-SPEC §4.3）：按压指示器 alpha 0.0784 → **0.10** ──
                //
                // `MiuixTheme` 会把 `LocalIndication` 换成 `MiuixIndication(0.0784)`。
                // 参考项目用的是 **0.10**，理由是"更接近 MIUI 的按压反馈"。
                //
                // ## 为什么 CUFiles 更该取 0.10（不是"抄个数"）
                //
                // 本工程的 `clickable` **大量挂在"整行 / 整卡"上**（文件行、设置行、
                // 授权卡），而 0.0784 在深色 `#1F1F22` 上合成出来的差只有约 5/255 ——
                // 逐点取色都几乎读不出"我按下去了"。浅色 `#FFFFFF` 上更小。
                // 0.10 把这个差抬到约 7~8/255，仍是"覆盖一层淡色"而不是水波纹。
                //
                // ⚠️ 它必须包在 `MiuixTheme` **内部**：放在外面会被
                // `MiuixTheme` 自己的 `CompositionLocalProvider` 覆盖掉（这是
                // 参考项目也踩过、并在 `NexioTheme.kt:44-56` 里写成注释的坑）。
                CompositionLocalProvider(
                    LocalIndication provides rememberCuIndication(),
                    top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled provides
                        !com.cufiles.data.AppSettings.lightRendering,
                    content = content,
                )
            },
        )
    }
}

/**
 * MD2 扩展点 —— **尚未实现**。
 *
 * TODO(md2): 用 `androidx.compose.material.MaterialTheme` 实现
 * （依赖 `androidx.compose.material:material:1.13.0` 已接好）。
 *
 * 这里的 [Content] 只是为了让接口在编译期闭合，运行时不会被调度到
 * （[ThemeDispatch.currentEngine] 只会返回 [MiuixThemeEngine]）。
 */
object Md2ThemeEngine : ThemeEngine {
    override val kind: ThemeKind = ThemeKind.MD2
    override val isImplemented: Boolean = false

    @Composable
    override fun Content(
        darkTheme: Boolean,
        content: @Composable () -> Unit,
    ) {
        // 不可达：见 ThemeDispatch 的版本闸门。
        content()
    }
}

/**
 * MD3 Expressive 扩展点 —— **尚未实现**。
 *
 * TODO(md3e): 用 `androidx.compose.material3.MaterialExpressiveTheme` 实现
 * （依赖 `androidx.compose.material3:material3:1.5.0` 已接好）。
 * `MaterialExpressiveTheme` 是 `@ExperimentalMaterial3ExpressiveApi`，opt-in 只允许
 * 写在本引擎内部，不要把实验性注解漏进应用代码。
 *
 * 与 [Md2ThemeEngine] 同理，保留独立风格扩展点。
 */
object Md3ExpressiveThemeEngine : ThemeEngine {
    override val kind: ThemeKind = ThemeKind.MD3E
    override val isImplemented: Boolean = false

    @Composable
    override fun Content(
        darkTheme: Boolean,
        content: @Composable () -> Unit,
    ) {
        // 不可达：见 ThemeDispatch 的版本闸门。
        content()
    }
}
