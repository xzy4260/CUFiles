package com.cufiles

import android.os.Build
import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.cufiles.core.RefreshRatePolicy
import com.cufiles.data.AppSettings
import com.cufiles.theme.CuFilesTheme
import com.cufiles.ui.AppRoot

/** 桌面入口，系统栏图标由导航宿主根据主题调整。 */
class MainActivity : ComponentActivity() {

    override fun onDestroy() {
        if (!isChangingConfigurations) com.cufiles.data.ArchivePasswords.clear()
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.cufiles.data.FileNotices.bind(this)

        enableEdgeToEdge()
        // 0.1.61：请求与当前分辨率一致的最高刷新率模式（120/144Hz 屏不再被锁在 60Hz）。
        applyHighestRefreshRateMode()

        // 手势条 / 三键导航区域的强制对比度遮罩：关掉才能真正透明。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        setContent {
            // 设置里的「主题」是覆盖系统深浅的唯一合法来源；`isSystemInDarkTheme()`
            // 只在 ThemeMode.SYSTEM 档被采用，其余两档由 resolveDarkTheme 忽略。
            val themeMode by AppSettings.themeMode.collectAsState()

            // ⚠️ 0.1.21 用户第 ③ 条「取消使用纯黑背景配置，深色直接用纯黑就行」：
            //
            // 这里原来还有两段，**都已删除**：
            //   `val pureBlackEnabled by AppSettings.pureBlackBackground.collectAsState()`
            //   `val pureBlack = resolvePureBlackBackground(enabled = …, …)`
            // 以及 `CuFilesTheme(darkTheme = …, pureBlack = pureBlack)` 的第二个实参。
            //
            // 现在只剩"深还是浅"一个判定（`ThemeMode.resolveDarkTheme`），
            // **深色配色本身就是纯黑**（`theme/CuFilesColorSchemes.kt` 里唯一的深色表，
            // 页面底 `#000000`）。因此"浅色 + 纯黑"那种自相矛盾态在类型层面就无法表达。
            val systemInDarkTheme = isSystemInDarkTheme()
            val darkTheme = themeMode.resolveDarkTheme(systemInDarkTheme)
            CuFilesTheme(darkTheme = darkTheme) {
                AppRoot()
            }
        }
    }
}

/**
 * 让当前 Activity 窗口使用「与当前分辨率一致的最高刷新率」。
 *
 * 为什么必须在 `setContent` 之前调用：
 * - `preferredDisplayModeId` / `preferredRefreshRate` 是 `WindowManager.LayoutParams`
 *   字段，窗口首次 attach 时被 WindowManager 读取；在 `onCreate` 里设置可避免
 *   首帧按 60Hz 模式渲染后再切模式造成一次可见的帧率跳变。
 *
 * 为什么同时写 `preferredDisplayModeId` 与 `preferredRefreshRate`：
 * - 现代设备（API 23+）认 `preferredDisplayModeId`（精确到 Display.Mode）；
 * - 少数 ROM / 老设备只看 `preferredRefreshRate`（API 21+）。
 *   两者写入同一个选出来的模式，互为兜底。
 *
 * API 35+ 额外打开 `frameRateBoostOnTouchEnabled`：在支持触控瞬时提频的 LTPO 屏上，
 * 手势期间会更快爬到高刷档，这与「软件整体跟手」的目标一致。所有新 API 都带版本闸。
 */
internal fun ComponentActivity.applyHighestRefreshRateMode() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
    val display: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        display
    } else {
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay
    }
    if (display != null) {
        val current = display.mode?.toRefreshMode()
        val supported = display.supportedModes?.mapNotNull { it.toRefreshMode() }.orEmpty()
        RefreshRatePolicy.choose(current, supported)?.let { choice ->
            val attrs = window.attributes
            attrs.preferredDisplayModeId = choice.modeId
            attrs.preferredRefreshRate = choice.refreshRate
            window.attributes = attrs
        }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        window.setFrameRateBoostOnTouchEnabled(true)
    }
}

private fun Display.Mode.toRefreshMode(): RefreshRatePolicy.Mode = RefreshRatePolicy.Mode(
    modeId = modeId,
    width = physicalWidth,
    height = physicalHeight,
    refreshRate = refreshRate,
    alternativeRefreshRates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        alternativeRefreshRates.toList()
    } else {
        emptyList()
    },
)
