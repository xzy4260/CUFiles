package com.cufiles.ui.glass

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.cufiles.theme.MiuixCapabilities
import com.cufiles.theme.MiuixCapability
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported

/**
 * Glass 的**能力闸门**（0.7.0 起只剩这一件事）。
 *
 * ## 0.7.0 的回退：全组件 glass 撤掉了
 *
 * 用户对 0.6.0 的反馈很明确：「**还是不用全局 glass 组件了，恢复原效果**，但右上角那个
 * 按钮还是单独用跟 Melox 那个控件一样的效果」。因此本轮把 0.6.0 的全站玻璃化整条撤回：
 *
 * | 0.6.0 做过的事 | 0.7.0 的结果 |
 * |---|---|
 * | `GlassScene` 满屏录制层 | **删除**（背忘录制只在三点面板展开的那几帧存在，见 `GlassMenu.kt`） |
 * | 顶栏 / 底栏 `glassBarSurface` | 调用点回到普通 `surface` 白条 |
 * | 圆形按钮 `glassRoundSurface` | 不再铺玻璃 |
 * | `GlassDialog` / `GlassBottomSheet` / `GlassTextField` | 回到 `OverlayDialog` / `OverlayBottomSheet` / `TextField` |
 * | `Scaffold.containerColor` 透明 hack | 回到 `colors.surface` |
 *
 * **保留**：`miuix-glass` / `miuix-blur` 依赖、`isRuntimeShaderSupported()` 判据、
 * `GlassPreferences`（现在只对三点按钮生效）、`tools:overrideLibrary` 放行
 * —— 因为三点按钮走的就是 Miuix 的 `GlassIconDropdownMenu`。
 *
 * ## 为什么还留着 [GlassSupport.isEnabled] 与 [LocalGlassEnvironment]
 *
 * 它们是本文件里**唯一**的真值源，`ui/browser/BrowserBottomBar.kt`、`CuIconAction.kt`
 * 仍在读；那两个文件本轮由 browser-engineer 并行修改，所以**不在这里删调用点**，
 * 而是让整条链路在这里统一失效（`LocalGlassEnvironment` 默认就是 `NoGlassEnvironment`，
 * 没有任何地方提供非空环境 → 所有调用点自动走各自的退化分支 = 0.5.0 观感）。
 * 这样做的好处是回退**只有一个开关**、且不会和并行修改打架；代价是那两个文件里
 * 留了几处恒为无操作的调用（已在各自注释里标明「0.7.0 已回退」）。
 */
object GlassSupport {

    /**
     * `android.graphics.RuntimeShader`（glass/blur 的实现基础）自 **Android 13 / T** 起可用。
     *
     * 与 `miuix-material` 的 `isRuntimeShaderSupported()` 是**同一个判据**
     * （它内部就是 `SDK_INT >= TIRAMISU`）。这里的常量供纯 JVM 单测与文档引用；
     * 运行时仍然读能力对象 / 库函数，不制造第二个真值源。
     */
    const val RUNTIME_SHADER_MIN_SDK: Int = 33

    /**
     * 纯函数版本：给定 SDK 与用户偏好，glass 是否启用。
     *
     * 拆出来是为了能被 JVM 单测覆盖（`GlassSupportTest`）—— 界面层只看结果，
     * 不重复写 `Build.VERSION` 判断（与 `theme/MiuixCapabilities.kt` 同一条纪律）。
     */
    fun isEnabled(sdkInt: Int, userPrefersGlass: Boolean): Boolean =
        userPrefersGlass && sdkInt >= RUNTIME_SHADER_MIN_SDK

    /** 当前设备 + 当前偏好下 glass 是否启用。 */
    fun isEnabled(userPrefersGlass: Boolean): Boolean =
        isEnabled(Build.VERSION.SDK_INT, userPrefersGlass)

    /**
     * 运行时能力直接问 `miuix-material`，而不是自己再比一次 SDK。
     *
     * 将来 miuix 若把判据改成"检测 GPU 是否真的支持"，我们会自动跟上，
     * 不会出现"库认为支持、我们以为不支持"的分裂。
     */
    fun runtimeShaderSupported(): Boolean = isRuntimeShaderSupported()

    /** 某个 [MiuixCapability] 在当前设备上是否可用（转给 [MiuixCapabilities]）。 */
    fun supports(capability: MiuixCapability): Boolean = MiuixCapabilities.supports(capability)
}

/**
 * 用户对 glass 的偏好（**意图**，不是能力）。
 *
 * 能力由 [GlassSupport.runtimeShaderSupported] 独立判断，两者取与才真正生效。
 *
 * 轻量渲染打开时，菜单、下拉框和弹窗走库内的非玻璃实现，停止背景录制与模糊。
 *
 * ## 为什么是 `mutableStateOf` 而不是普通 `@Volatile var`
 *
 * 因为它必须**驱动重组**：三点按钮在 `if (enabled)` 里走两条完全不同的组件树，
 * 普通字段改变不会让任何 Composable 失效，A/B 切换"看起来什么都没发生"。
 */
object GlassPreferences {

    /** 用户是否希望启用 glass 效果。默认开。 */
    var enabled: Boolean
        get() = enabledState.value && !com.cufiles.data.AppSettings.lightRendering
        set(value) {
            enabledState.value = value
        }

    /**
     * 真正的存储：`mutableStateOf`，读取会登记为组合依赖。
     *
     * 单独暴露这个 State 是给需要"只在绘制阶段读、不要重组"的场景用的
     * （例如帧循环里判断）。默认路径一律走 [enabled]。
     */
    internal val enabledState = androidx.compose.runtime.mutableStateOf(true)
}

/**
 * 一次合成作用域内的 glass 环境。
 *
 * @param enabled glass 是否真的生效（能力 ∧ 偏好）。
 * @param backdrop 页面级 backdrop（整页内容录制的合成层）。
 *   `null` 表示不可用 —— 所有 glass 组件走各自的平铺色兜底。
 */
@Immutable
data class GlassEnvironment(
    val enabled: Boolean,
    val backdrop: LayerBackdrop?,
)

/**
 * 没有 glass 的环境（能力不足 / 用户关闭 / **0.7.0 的默认值** / 单测）。
 *
 * 0.7.0 全站 glass 回退后，**没有任何地方**再提供非空环境：`GlassScene` 已删除，
 * 因此所有 `LocalGlassEnvironment.current` 读到的都是这一份，各调用点自动走
 * 自己的退化分支（普通底色、普通按钮、原生弹窗）。这就是「恢复原效果」的落点。
 */
val NoGlassEnvironment: GlassEnvironment = GlassEnvironment(enabled = false, backdrop = null)

/**
 * 当前作用域的 glass 环境。
 *
 * 默认是 [NoGlassEnvironment] —— 任何**忘了**提供环境的调用点都会自动降级成
 * 普通底色，而不是拿到 null backdrop 后在组件内部崩掉。
 */
val LocalGlassEnvironment = compositionLocalOf { NoGlassEnvironment }

/**
 * `Scaffold` / bar 的容器底色。
 *
 * glass 生效时返回透明（让 bar 自己的玻璃面去采样底下），否则原样返回 [fallback]。
 * 0.7.0 里环境恒为 [NoGlassEnvironment]，所以它**恒等于 [fallback]**
 * （`colorScheme.surface` 白条）—— 这正是 0.5.0 的观感。
 * 保留函数而不是就地写 `colors.surface`，是为了 `BrowserBottomBar.kt` 里那处
 * 调用点不用动（该文件由 browser-engineer 并行修改）。
 *
 * @param fallback 未启用 glass 时使用的容器色（通常是 `colorScheme.surface`）。
 */
@Composable
fun glassBarContainerColor(fallback: Color): Color =
    if (LocalGlassEnvironment.current.enabled) Color.Transparent else fallback

/** 只读一次能力 + 偏好，避免调用点里写两遍判断。 */
@Composable
fun isGlassFeatureEnabled(): Boolean = remember(GlassPreferences.enabled) {
    GlassPreferences.enabled && GlassSupport.runtimeShaderSupported()
}
