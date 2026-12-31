package com.cufiles.ui.browser

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cufiles.data.SortDirection
import com.cufiles.data.SortField
import com.cufiles.ui.Dimens
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import com.cufiles.ui.glass.CuGlassDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 「新建」弹窗：可切换新建文件夹 / 新建文件，输入名称后提交。
 *
 * 名称校验交给仓库层（[com.cufiles.data.FileRepository.create]），这里只负责
 * 收集输入与把错误通过 Snackbar 回传，不重复实现校验规则。
 */
@Composable
fun NewEntryDialog(
    show: Boolean,
    slotLabel: String,
    initialDirectory: Boolean = true,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onConfirm: (name: String, directory: Boolean) -> Unit,
) {
    var directory by remember { mutableStateOf(initialDirectory) }
    val nameState = rememberTextFieldState("")
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val interactionSource = remember { MutableInteractionSource() }
    val fieldFocused by interactionSource.collectIsFocusedAsState()

    // 输入框「本次打开后是否已经完成过一次布局」。
    //
    // 为什么需要它（这是 H-02 的根因）：`OverlayDialog` 的内容要等它内部的
    // `internalVisible` 置 true 之后才会被组合出来，而那一步发生在 **下一帧**。
    // 早先直接在 `LaunchedEffect(show)` 里 `requestFocus()`，此刻 `TextField` 的节点
    // 还没进树，`FocusRequester` 未初始化 → 请求被丢弃 → 输入法不弹、键入全丢。
    // 现在改为「节点真正上屏（onGloballyPositioned）之后」再请求，并且每次打开都先
    // 把标志复位，避免复用上一次的残留状态。
    var fieldLaidOut by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    fun submit() {
        val name = nameState.text.toString().trim()
        if (!show || submitted || name.isBlank()) return
        submitted = true
        keyboardController?.hide()
        onConfirm(name, directory)
    }

    CuGlassDialog(
        show = show,
        title = "新建",
        summary = "在" + slotLabel + "当前目录下创建",
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
        // 与 `OverlayDialog` 的默认 insideMargin 一致，显式写出以便 glass / 退化两条分支
        // 用同一个内边距 —— 否则换材质会顺手改了布局。
        insideMargin = DpSize(24.dp, 20.dp),
        content = {
            Column(modifier = Modifier.fillMaxWidth()) {
                val colors = MiuixTheme.colorScheme
                TabRowWithContour(
                    tabs = listOf("文件夹", "文件"), selectedTabIndex = if (directory) 0 else 1,
                    onTabSelected = { directory = it == 0 }, modifier = Modifier.fillMaxWidth(),
                    maxWidth = 360.dp, height = 40.dp,
                    colors = TabRowDefaults.tabRowColors(
                        backgroundColor = colors.surfaceContainer,
                        selectedBackgroundColor = colors.primary,
                        selectedContentColor = colors.onPrimary,
                    ),
                )
                Spacer(Modifier.height(16.dp))
                // 输入框参数。
                //
                // H-02 修过的"节点上屏后才请求焦点"依赖 `onGloballyPositioned` +
                // 同一个 `focusRequester`：`fieldModifier` 里这两样**一个都不能漏**，
                // 漏了输入法就不弹。改这里时先读 H-02 的说明。
                val fieldModifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    // 布局完成 = 节点已 attach，此后再请求焦点才不会被吞。
                    .onGloballyPositioned { if (show) fieldLaidOut = true }
                val fieldColors = TextFieldDefaults.textFieldColors(
                    backgroundColor = colors.surfaceContainer,
                    labelColor = colors.onSurfaceVariantSummary,
                    borderColor = colors.primary,
                )
                val fieldLabel = if (directory) "文件夹名称" else "文件名称"
                // **0.7.0 已回退全站 glass**：这里原本是一个条件分支，glass 生效时用玻璃版
                // 输入框、否则用普通 `TextField`。因为全工程没有任何地方 provides 非默认的
                // glass 环境，那个条件恒为 `false` —— 属于**死分支**，已删掉，只保留实际生效的这一支。
                //
                // 为什么不"留着等下一轮清"：这不只是死代码，它是「全站 glass 已撤销」这个
                // 结论的唯一反例。更实际的风险是——哪天有人给别的页面补一个
                // glass 环境的 Provider，**这个新建弹窗会突然变成玻璃输入框**，
                // 而没人会想到来这里改。「靠没人 provide 兜底」是隐性契约，
                // 比死代码本身更该消除。
                TextField(
                    state = nameState,
                    modifier = fieldModifier,
                    insideMargin = DpSize(16.dp, 16.dp),
                    leadingIcon = {
                        AnimatedContent(directory, transitionSpec = {
                            (scaleIn(tween(230), 0.72f) + fadeIn(tween(210))) togetherWith
                                (scaleOut(tween(150), 0.72f) + fadeOut(tween(120)))
                        }, label = "newEntryIcon") { folder ->
                            CuIcon(if (folder) CuSymbols.newFolder else CuSymbols.newFile, null,
                                tint = colors.primary, size = 22.dp, modifier = Modifier.padding(start = 16.dp, end = 12.dp))
                        }
                    },
                    colors = fieldColors,
                    textStyle = MiuixTheme.textStyles.body1.copy(color = colors.onSurface),
                    label = fieldLabel,
                    useLabelAsPlaceholder = false,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    onKeyboardAction = { submit() },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    interactionSource = interactionSource,
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(),
                    ) {
                        Text(
                            text = "取消",
                            style = MiuixTheme.textStyles.button,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                    Button(
                        onClick = ::submit,
                        enabled = nameState.text.isNotBlank() && !submitted,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        AnimatedContent(directory, transitionSpec = {
                            (slideInVertically(tween(240)) { it / 2 } + fadeIn()) togetherWith
                                (slideOutVertically(tween(180)) { -it / 2 } + fadeOut())
                        }, label = "newEntryAction") { folder ->
                            Text(if (folder) "创建文件夹" else "创建文件", style = MiuixTheme.textStyles.button,
                                modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                }
            }
        },
    )

    // 每次打开：重置类型与输入，并清掉上一次的"已布局"标志。
    LaunchedEffect(show) {
        if (show) {
            directory = initialDirectory
            submitted = false
            nameState.clearText()
            fieldLaidOut = false
        }
    }

    // 节点上屏后再请求焦点：多等一帧，确保输入法窗口能接受 show 请求。
    LaunchedEffect(show, fieldLaidOut) {
        if (!show || !fieldLaidOut) return@LaunchedEffect
        withFrameNanos { }
        runCatching { focusRequester.requestFocus() }
    }

    // 焦点**真正拿到**之后才唤起输入法（顺序反了会被系统忽略）。
    LaunchedEffect(fieldFocused, show) {
        if (show && fieldFocused) keyboardController?.show()
    }
}

/**
 * 「排序」弹窗：名称 / 大小 / 时间 / 类型 + 升降序。
 *
 * **点即生效、弹窗不关闭**：每次点字段或方向都立刻重排两栏，用户可以在同一屏里
 * 连续试「大小 + 降序」这类组合，而不是点一次就被弹出去、看不到结果。
 * 关闭走「完成」按钮或点击弹窗外。
 */
@Composable
fun SortDialog(
    show: Boolean,
    sortOrder: com.cufiles.data.SortOrder,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onPickField: (SortField) -> Unit,
    onPickDirection: (SortDirection) -> Unit,
) {
    CuGlassDialog(
        show = show,
        title = "排序",
        summary = "当前：" + sortOrder.field.label + " · " + sortOrder.direction.label,
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
        insideMargin = DpSize(24.dp, 20.dp),
        content = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Card(insideMargin = PaddingValues(0.dp)) {
                    SortField.entries.forEachIndexed { index, field ->
                        SortOptionRow(
                            label = field.label,
                            selected = sortOrder.field == field,
                            onClick = { onPickField(field) },
                        )
                        if (index != SortField.entries.lastIndex) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .height(1.dp)
                                    .background(MiuixTheme.colorScheme.dividerLine),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DirectionChip(
                        label = SortDirection.ASC.label,
                        selected = sortOrder.direction == SortDirection.ASC,
                        onClick = { onPickDirection(SortDirection.ASC) },
                        modifier = Modifier.weight(1f),
                    )
                    DirectionChip(
                        label = SortDirection.DESC.label,
                        selected = sortOrder.direction == SortDirection.DESC,
                        onClick = { onPickDirection(SortDirection.DESC) },
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(
                        text = "完成",
                        style = MiuixTheme.textStyles.button,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
    )
}

@Composable
private fun SortOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val titleColor by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.onSurface,
        animationSpec = Motion.stateChange(),
        label = "sortRowTitle",
    )
    val containerColor by animateColorAsState(
        targetValue = if (selected) colors.primaryContainer.copy(alpha = 0.28f) else Color.Transparent,
        animationSpec = Motion.stateChange(),
        label = "sortRowContainer",
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(
            color = containerColor,
            contentColor = titleColor,
        ),
        pressFeedbackType = PressFeedbackType.Sink,
        onClick = onClick,
    ) {
        BasicComponent(
            title = label,
            titleColor = BasicComponentDefaults.titleColor(color = titleColor),
            summary = if (selected) "已选中" else null,
            summaryColor = BasicComponentDefaults.summaryColor(color = colors.primary),
            endActions = {
                // 勾不硬切：从无到有时缩放淡入，从有到无时缩回去。
                AnimatedVisibility(
                    visible = selected,
                    enter = fadeIn(Motion.standard(Motion.StateChange)) +
                        scaleIn(Motion.slotActivate(), initialScale = 0.5f),
                    exit = fadeOut(Motion.standard(Motion.StateChange / 2)) +
                        scaleOut(Motion.slotActivate(), targetScale = 0.5f),
                ) {
                    CuIcon(
                        symbol = CuSymbols.check,
                        contentDescription = null,
                        size = 18.dp,
                        tint = colors.primary,
                    )
                }
            },
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun DirectionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val containerColor by animateColorAsState(
        targetValue = if (selected) colors.primaryContainer.copy(alpha = 0.5f) else colors.surfaceContainerHigh,
        animationSpec = Motion.stateChange(),
        label = "directionChipContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.onSurfaceVariantSummary,
        animationSpec = Motion.stateChange(),
        label = "directionChipContent",
    )
    Card(
        modifier = modifier,
        cornerRadius = 14.dp,
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(
            color = containerColor,
            contentColor = contentColor,
        ),
        pressFeedbackType = PressFeedbackType.Sink,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            // 升 / 降序图标交叉淡入淡出，而不是同一枚图标突然换形。
            AnimatedContent(
                targetState = selected,
                transitionSpec = {
                    (fadeIn(Motion.standard(Motion.StateChange)) +
                        scaleIn(Motion.slotActivate(), initialScale = 0.7f)).togetherWith(
                        fadeOut(Motion.standard(Motion.StateChange / 2)) +
                            scaleOut(Motion.slotActivate(), targetScale = 0.7f),
                    )
                },
                label = "directionChipIcon",
            ) { isSelected ->
                CuIcon(
                    symbol = if (label == SortDirection.ASC.label) CuSymbols.sortAsc else CuSymbols.sortDesc,
                    contentDescription = null,
                    size = 18.dp,
                    tint = if (isSelected) colors.primary else colors.onSurfaceVariantActions,
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MiuixTheme.textStyles.body2,
                color = contentColor,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            )
        }
    }
}

/**
 * 顶栏搜索条：Miuix [SearchBar] + [InputField]，只过滤**当前激活槽**所在目录。
 *
 * 展开时自动聚焦（[InputField] 在 expanded 时自行请求焦点并弹出输入法），
 * 收起时清空关键词，过滤条件随之复位。
 */
@Composable
fun BrowserSearchBar(
    visible: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 展开是"从顶栏底下推下来"：位移 + 淡入 + 轻微缩放，收起时反向加速退出，
    // 让"搜索条出现 / 消失"这件事有明确的物理因果，而不是凭空闪现。
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(Motion.standard(Motion.ContentFade)) +
            slideInVertically(Motion.panelToggle()) { full -> -full } +
            scaleIn(Motion.panelToggle(), initialScale = 0.96f, transformOrigin = TransformOrigin(0.5f, 0f)),
        exit = fadeOut(Motion.standard(Motion.StateChange)) +
            slideOutVertically(Motion.folme(damping = Motion.Damping.Crisp, response = Motion.Response.Fast)) { full ->
                -full / 2
            },
        modifier = modifier,
    ) {
        SearchBar(
            inputField = {
                InputField(
                    query = query,
                    onQueryChange = onQueryChange,
                    onSearch = { onClose() },
                    expanded = visible,
                    onExpandedChange = { expanded -> if (!expanded) onClose() },
                    label = "搜索当前目录",
                )
            },
            onExpandedChange = { expanded -> if (!expanded) onClose() },
            expanded = visible,
        ) {
            // 当前实现不需要搜索结果面板：过滤直接作用于列表本身。
            Spacer(Modifier.height(0.dp))
        }
    }
}

