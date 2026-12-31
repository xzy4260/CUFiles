package com.cufiles.theme

import android.os.Build

/**
 * 需要运行时判定的 Miuix（或底层库）能力。
 *
 * 新增能力一律加在这里，不要在界面里散落 `Build.VERSION` 判断。
 * 每个消费方在不支持时都必须有降级路径（例如不支持模糊时用半透明底色）。
 */
enum class MiuixCapability {
    /** 实时背景模糊（HyperOS 风格毛玻璃）。 */
    BACKGROUND_BLUR,

    /** 可变字重 [top.yukonga.miuix.kmp.symbol.VariableSymbol] 渲染。 */
    VARIABLE_SYMBOLS,

    /** HyperOS 风格的过度滚动拉伸与弹簧物理。 */
    OVERSCROLL_STRETCH,

    /** 系统 Monet 动态取色（`ThemeController` 的 Monet 模式）。 */
    MONET_DYNAMIC_COLORS,
}

/**
 * Miuix 能力的运行时探测。
 *
 * 规则：
 * - 不支持时**绝不崩溃**：先 [supports] 再使用，否则走简化渲染；
 * - 所有版本闸门集中在本对象，[supportsOn] 接受 SDK 参数，因此可被 JVM 单测覆盖。
 */
object MiuixCapabilities {

    /** 背景模糊（`RenderEffect`）在 Android 12 / S 起可用。 */
    const val BACKGROUND_BLUR_MIN_SDK: Int = Build.VERSION_CODES.S

    /** Monet 动态取色（壁纸取色 API）在 Android 12 / S 起可用。 */
    const val MONET_MIN_SDK: Int = Build.VERSION_CODES.S

    /** 可变字重符号的最低 SDK：纯 Compose 路径绘制，全版本可用。 */
    const val VARIABLE_SYMBOLS_MIN_SDK: Int = 0

    /** 过度滚动拉伸：纯 Compose 物理，全版本可用。 */
    const val OVERSCROLL_STRETCH_MIN_SDK: Int = 0

    /** 当前设备是否支持 [capability]。 */
    fun supports(capability: MiuixCapability): Boolean =
        supportsOn(capability, Build.VERSION.SDK_INT)

    /** [supports] 的纯函数版本，便于单测。 */
    fun supportsOn(capability: MiuixCapability, sdkInt: Int): Boolean = when (capability) {
        MiuixCapability.BACKGROUND_BLUR -> sdkInt >= BACKGROUND_BLUR_MIN_SDK
        MiuixCapability.VARIABLE_SYMBOLS -> sdkInt >= VARIABLE_SYMBOLS_MIN_SDK
        MiuixCapability.OVERSCROLL_STRETCH -> sdkInt >= OVERSCROLL_STRETCH_MIN_SDK
        MiuixCapability.MONET_DYNAMIC_COLORS -> sdkInt >= MONET_MIN_SDK
    }

    /** 与能力一一对应的最小 SDK，供审计 / 文档引用。 */
    fun minSdkOf(capability: MiuixCapability): Int = when (capability) {
        MiuixCapability.BACKGROUND_BLUR -> BACKGROUND_BLUR_MIN_SDK
        MiuixCapability.VARIABLE_SYMBOLS -> VARIABLE_SYMBOLS_MIN_SDK
        MiuixCapability.OVERSCROLL_STRETCH -> OVERSCROLL_STRETCH_MIN_SDK
        MiuixCapability.MONET_DYNAMIC_COLORS -> MONET_MIN_SDK
    }
}
