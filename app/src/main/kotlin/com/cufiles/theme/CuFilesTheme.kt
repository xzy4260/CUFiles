package com.cufiles.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalTextToolbar
import com.cufiles.ui.components.CuSelectionRequests
import com.cufiles.ui.components.CuSelectionToolbarHost
import com.cufiles.ui.components.CuTextToolbar
import com.cufiles.ui.glass.LocalPopupTapGuard
import com.cufiles.ui.glass.PopupTapGuard
import com.cufiles.ui.glass.guardPopupTaps

/** 所有可安装的系统均使用 Miuix。模糊能力由具体组件判断。 */
@Composable
fun CuFilesTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MiuixThemeEngine.Content(darkTheme = darkTheme) {
        CuSelectionToolbarScope { content() }
    }
}
/**
 * 应用内选区浮层的作用域（0.1.24 t4）。
 *
 * 做两件事：
 *
 * 1. `CompositionLocalProvider(LocalTextToolbar provides CuTextToolbar(requests))`
 *    —— 屏蔽系统工具条（[CuTextToolbar] 不创建 `ActionMode`），
 *    并把请求记进 [CuSelectionRequests]；
 * 2. 在**最外层**画 [CuSelectionToolbarHost] —— 浮层本身是 `Popup`（独立窗口），
 *    层级问题与宿主 `clip` 都由它解决。
 *
 * ## 为什么浮层要画在**内容之外**
 *
 * 如果画在 `content()` 内部，浮层会被内容的容器裁剪、也会画在内容之下。
 * 画在同一层的外面 + `Popup` ⇒ 它在主窗口最上面，且不受任何页面容器影响。
 *
 * ## ⚠️ 已知限制（如实记录）
 *
 * `androidx.compose.ui.window.Dialog` 是**独立窗口**，画在主窗口之上，
 * 因此**那些对话框里的输入框不会显示本浮层**（系统工具条同样不会显示 ——
 * `LocalTextToolbar` 继承进 Dialog，屏蔽照样生效）。
 * 需要的话在那个 Dialog 的内容里再放一行 [CuSelectionToolbarHost]。
 * 详见 `docs/VISUAL-SPEC-024.md` §2.6。
 */
@Composable
private fun CuSelectionToolbarScope(content: @Composable () -> Unit) {
    val requests = remember { CuSelectionRequests() }
    val toolbar = remember(requests) { CuTextToolbar(requests) }
    // 窗口矩形自测：库的 `GlassPopupAnchor.containerBounds` 是 internal，读不到。
    var windowBounds by remember {
        androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Rect.Zero)
    }
    val popupGuard = remember { PopupTapGuard() }
    CompositionLocalProvider(LocalTextToolbar provides toolbar, LocalPopupTapGuard provides popupGuard) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .guardPopupTaps(popupGuard)
                .onGloballyPositioned { windowBounds = it.boundsInWindow() },
        ) {
            content()
            CuSelectionToolbarHost(requests = requests, windowBounds = windowBounds)
            if (androidx.activity.compose.LocalActivity.current !is com.cufiles.MainActivity) {
                com.cufiles.ui.settings.McpApprovalHost(null)
            }
        }
    }
}

