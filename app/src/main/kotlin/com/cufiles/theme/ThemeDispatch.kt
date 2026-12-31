package com.cufiles.theme

import android.os.Build

/** Miuix 核心组件从 API 24 起可用。 */
object ThemeDispatch {
    const val MIUIX_MIN_SDK: Int = 24
    /** 当前设备应使用的视觉语言族。 */
    val currentKind: ThemeKind
        get() = kindForSdk(Build.VERSION.SDK_INT)

    /** 当前设备应使用的引擎。 */
    val currentEngine: ThemeEngine
        get() = engineFor(currentKind)

    /** 当前设备是否受支持（能进入真实业务界面）。 */
    val isSupported: Boolean
        get() = kindForSdk(Build.VERSION.SDK_INT) == ThemeKind.MIUIX

    /** 纯函数：SDK → 视觉语言族。 */
    fun kindForSdk(sdkInt: Int): ThemeKind = if (sdkInt >= MIUIX_MIN_SDK) ThemeKind.MIUIX else ThemeKind.MD2

    /** 纯函数：[ThemeKind] → 引擎实现。 */
    fun engineFor(kind: ThemeKind): ThemeEngine = when (kind) {
        ThemeKind.MD2 -> Md2ThemeEngine
        ThemeKind.MD3E -> Md3ExpressiveThemeEngine
        ThemeKind.MIUIX -> MiuixThemeEngine
    }

    /** 纯函数：SDK → 引擎。 */
    fun engineForSdk(sdkInt: Int): ThemeEngine = engineFor(kindForSdk(sdkInt))
}
