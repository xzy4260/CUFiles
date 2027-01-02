package com.cufiles.ui.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import com.cufiles.ui.glass.CuGlassDialog
import top.yukonga.miuix.kmp.basic.Scaffold
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.ui.Dimens
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 网络存储的凭证界面 —— **兜底的全屏外壳**（1.6.0）。
 *
 * ## 这个文件为什么只剩 80 行
 *
 * 1.5.0 里它是 999 行：外壳 + 全部表单字段 + 验证 + 高级折叠全挤在一起。
 * 1.6.0 按用户五份协议规格表重做之后，表单本身长到 2000+ 行，
 * 再和外壳混在一个文件里就没法分工了（`morph-engineer` 要把外壳改成
 * "从协议选项形变出来的浮窗"，而表单内容归我）。
 *
 * 因此现在拆成：
 *
 * | 文件 | 职责 |
 * |---|---|
 * | `data/remote/RemoteFormState.kt` | 纯逻辑状态机（"改一个字段连带改什么"） |
 * | `ui/remote/RemoteCredentialForm.kt` | 表单内容（字段 / 动效 / 折叠 / 验证） |
 * | **本文件** | 最小外壳：`Dialog` + 标题栏 + 内容槽 |
 *
 * 浮窗外壳（`ui/glass/CuMorphPopup.kt`）走的是**同一个内容槽**
 * （`rememberRemoteFormHandle` + `RemoteCredentialForm`），所以两边看到的表单
 * 完全一致 —— 这一层只是"没有浮窗时的兜底路径"，以及 `RemoteStoreHost` 的
 * 现有调用点保持不变（公共签名一个字没改）。
 *
 * ## 公共签名（与 1.5.0 完全一致，**不要改**）
 *
 * ```kotlin
 * RemoteCredentialDialog(visible, initial, onDismiss, onSaved, onDelete)
 * ```
 *
 * `RemoteStoreHost` 就是这么调的；`morph-engineer` 的浮窗外壳也可以直接
 * 忽略本文件、自己调 [rememberRemoteFormHandle] + [RemoteCredentialForm]。
 *
 * @param visible 是否显示。
 * @param initial 初始配置。新建传 `RemoteConfig.draft(protocol)`。
 * @param onDismiss 用户取消 / 返回。
 * @param onSaved 保存成功（**已写入 RemoteStoreStore 与 Keystore**）。
 * @param onDelete 删除这条配置（`null` = 新建态，不显示删除）。
 */
@Composable
fun RemoteCredentialDialog(
    visible: Boolean,
    initial: RemoteConfig,
    onDismiss: () -> Unit,
    onSaved: (RemoteConfig) -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    if (!visible) return

    val handle = rememberRemoteFormHandle(initial = initial, isNew = onDelete == null)
    val colors = MiuixTheme.colorScheme

    androidx.activity.compose.BackHandler(onBack = onDismiss)
    Scaffold(containerColor = colors.background) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            val list = androidx.compose.foundation.lazy.rememberLazyListState()
            val bar = com.cufiles.ui.glass.rememberScrollHeader(list.canScrollBackward)
            RemoteCredentialForm(handle = handle, listState = list,
                modifier = Modifier.fillMaxSize().then(bar.content()),
                contentPadding = PaddingValues(top = Dimens.topBarHeight, bottom = 32.dp), onDismiss = onDismiss)
            bar.Bar {
                SmallTopAppBar(color = Color.Transparent, defaultWindowInsetsPadding = false,
                    modifier = Modifier.height(Dimens.topBarHeight),
                    title = handle.title,
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            CuIcon(symbol = CuSymbols.back, contentDescription = "返回")
                        }
                    },
                    actions = {
                        Button(
                            onClick = { handle.save(onSaved) },
                            enabled = handle.canSave,
                            colors = ButtonDefaults.buttonColorsPrimary(),
                            insideMargin = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                        ) {
                            Text(text = "保存", style = MiuixTheme.textStyles.button)
                        }
                    },
                )
            }
        }
    }
}

/** The secondary dialog stays in the full-window host through its exit animation. */
@Composable
internal fun RemoteDialog(onDismiss: () -> Unit, content: @Composable (close: (() -> Unit) -> Unit) -> Unit) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    var afterExit by remember { mutableStateOf<(() -> Unit)?>(null) }
    val close: (() -> Unit) -> Unit = { next ->
        if (afterExit == null) {
            focus.clearFocus(force = true)
            afterExit = next
        }
    }
    val currentContent = androidx.compose.runtime.rememberUpdatedState(content)
    CuGlassDialog(show = afterExit == null, centered = true, title = null, summary = null,
        insideMargin = DpSize(0.dp, 6.dp), onDismissRequest = { close(onDismiss) },
        onDismissFinished = { afterExit?.invoke() }) { currentContent.value(close) }
}
