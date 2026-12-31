package com.cufiles.ui.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.cufiles.ui.settings.SettingsCardHorizontalOutset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSwitchTrack
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.IconButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.SwitchColors
import top.yukonga.miuix.kmp.basic.SwitchDefaults
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import com.cufiles.ui.glass.CuGlassDropdownBackdrop
import com.cufiles.ui.glass.CuGlassDropdownPreference
import com.cufiles.ui.glass.cuGlassDropdownBackdrop
import com.cufiles.ui.glass.rememberCuGlassDropdownBackdrop
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.preference.SwitchPreference
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 网络存储配置界面的**行壳**（0.1.22 全量重做）。
 *
 * ## 这一版与前两版的根本区别（不是风格调整，是骨架换掉）
 *
 * | | 1.7.x（上一版，被用户否掉） | **0.1.22（本文件）** |
 * |---|---|---|
 * | 骨架 | 自绘 `Row { TextField(...) }`，塞进一张大卡片 | **`SmallTitle` → `Card` → `BasicComponent` 行** |
 * | 一页几张卡 | 1 张（所有字段挤在一起） | **3~4 张**，每张一个语义分组 |
 * | 行与行之间 | 靠 `padding` 分隔 | **`HorizontalDivider`** 分隔（miuix 分组行的标志） |
 * | 字段名在哪 | 输入框的浮动 label 里 | **行的 `title`**（左列），输入框在 `endActions` |
 * | 统计 | `BasicComponent` × 1（整个文件） | **每个字段行 = 1 个 `BasicComponent`** |
 *
 * 用户原话：*「那个界面必须全量按照那个txt重做，神经病谁要你基于上次的改了」*。
 * 上一版的病根就是"把字段塞进自绘骨架" —— 骨架本身错了，怎么改字段都救不回来。
 *
 * ## 为什么输入框放在 `endActions`，而不是 `bottomAction`
 *
 * `BasicComponent` 的布局里，`endActions` 拿的是"剩余宽度的 60%"上限
 * （`Component.kt`：`endHardCap = (widthAfterStart - spacerPx) * 6 / 10`）。
 * 我们只需要宽度的 **46%**（[RemoteFormValueColumnFraction]），所以：
 * - 标题列能完整显示「在侧拉栏隐藏地址」「信任所有 HTTPS 证书」这类长中文（不会被截断 ——
 *   上一版被裁切的正是这一列）；
 * - 输入框仍然有 46% 宽 ≈ 150dp（420dp 面板下），填 IP / 用户名 / 路径够用。
 *
 * 这也是为什么**不能**用 `bottomAction`：那会把输入框换到第二行，
 * 每个字段占两行高，八个字段一屏只放得下三个 —— 正是上一版"内容被裁切"的另一个成因。
 *
 * ## 灰字（规格逐条要求的那批）
 *
 * 规格里「输入框灰色显示必填 / 灰色显示 anonymous / 灰色显示可空」全部落到
 * [RemoteFormRow] 的 `hint`。做法：**空值时** `hint` 作为 label 显示在输入框里；
 * 有值后 label 上浮成小字（miuix `TextField` 自带的浮动行为，`label` 与 `useLabelAsPlaceholder`
 * 两个参数配合）。这样"这里填不填"这条线索永远在，且不会遮挡用户自己输入的内容。
 */

// ═══════════════════════════════ 分组骨架 ═══════════════════════════════

/**
 * 一张分组卡片（`SmallTitle` 之下）。
 *
 * 外边距 12dp、圆角 / 底色走 `CardDefaults` —— 与设置页 `SettingsCard` 同一档
 * （见 `ui/settings/SettingsCard.kt` 的推导：卡片自己带 12dp，列表就不再给水平 padding）。
 *
 * 「不画卡片之间的线」这条照设置页：卡片本身就是分组边界，再画线是两层边界。
 */
@Composable
internal fun RemoteFormCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = SettingsCardHorizontalOutset)
            .padding(bottom = SettingsCardHorizontalOutset),
        cornerRadius = CardDefaults.CornerRadius,
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) { content() }
    }
}

/** 卡片内两行之间的分隔线（**左缩进 16dp**，与 miuix 分组行一致，不顶到卡片圆角边）。 */
@Composable
internal fun RemoteFormDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = RemoteFormRowInsidePadding),
    )
}

// ═══════════════════════════════ 行原件 ═══════════════════════════════

/** 行内边距（与 `BasicComponentDefaults.InsideMargin` 同值，但**显式写出来**便于推导标题列宽）。 */
internal val RemoteFormRowInsidePadding = 16.dp

/** `endActions` 里的值列占行宽的比例 —— ≤ `BasicComponent` 的 60% 硬上限，见文件头推导。 */
internal const val RemoteFormValueColumnFraction = 0.46f

/**
 * 文本字段行（规格里的「（输入框）」）。
 *
 * @param title 行的标题 = 规格里的字段名（「地址」「用户名」「初始路径」…）。
 * @param value 当前值。
 * @param hint 灰色占位（规格的「必填 / anonymous / root / 可空」）。空值时显示。
 * @param onValueChange 值变化。
 * @param summary 行下方的补充说明（只在需要"为什么"时给，多数行不需要 —— 规格没写就不加）。
 * @param keyboardType 键盘类型。
 * @param enabled 是否可编辑（如 S3 的 Region 在默认值下仍可编辑；保留给未来只读项）。
 * @param trailing 值列**右侧**的附加控件（导入密钥、解析地址这类）。
 */
@Composable
internal fun RemoteFormRow(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "",
    summary: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    onImeAction: (() -> Unit)? = null,
    /** 失焦时回调（地址框靠它在"点别处"时提交，见 [RemoteFormBareField]）。 */
    onFocusLost: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    RemoteFormInlineFieldRow(
        title = title,
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        hint = hint,
        summary = summary,
        keyboardType = keyboardType,
        imeAction = imeAction,
        enabled = enabled,
        singleLine = singleLine,
        onImeAction = onImeAction,
        onFocusLost = onFocusLost,
        trailing = trailing,
    )
}

/**
 * 行内输入框的**唯一实现**（普通行 / 密码行共用）。
 *
 * ## 0.1.23 用户第 4 条：输入栏从"右侧动态框"改成"标题后直接显示"
 *
 * 用户原话：
 *
 * > **里面的输入栏直接在每个标题后面显示，不要显示在后面动态的形式**
 *
 * 上一版把输入框放在 `BasicComponent.endActions`（右列、自带圆角底板与浮动 label）。
 * 用户否掉的就是那个"右列突然出现一块带底色的框"的观感 —— MAUI/MIUI 设置页里
 * 的输入项是**标题后面直接跟着值**的连续排版，没有第二块底板。
 *
 * 改法是：把输入框移到 `BasicComponent` 的 **`summary` 槽**（`basicComponent` 的
 * 内容区），也就是**标题下面那一行**——但**不要**再给一层背景色与圆角，
 * 而是用一个裸 `BasicTextField`，只保留"光标 / 选中 / 输入"三件事。
 * 于是视觉上就是「标题」+「（下一行）值」，与设置页 `BasicComponent.summary`
 * 完全同一种排版语言（用户在任务里明确点名了"像 `BasicComponent` 的 summary 槽那样"）。
 *
 * ## 为什么不用 miuix `TextField`（上一版用它是对的，这一版不对）
 *
 * miuix `TextField` 自带 `backgroundColor` + `cornerRadius` + 浮动 `label` ——
 * 那三样正是用户要去的"动态形式"。这里改用 Compose 原生 `BasicTextField`，
 * 但颜色 / 字号 / 光标仍然全部取主题令牌（`onSurface` / `primary` / `body2`），
 * 不引入任何字面色值。
 *
 * ## 占位灰字（规格逐条要求的那批）
 *
 * `hint`（占位）在**空值时**画成灰色（`onSurfaceVariantSummary`，与 summary 同档），
 * 有值时不显示占位、只显示值。这就是规格里「灰色显示必填 / anonymous / root / 可空」
 * 那条要求的落点，且它不会像浮动 label 那样在获得焦点时上跳。
 */
@Composable
internal fun RemoteFormInlineFieldRow(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "",
    summary: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    singleLine: Boolean = true,
    enabled: Boolean = true,
    masked: Boolean = false,
    onImeAction: (() -> Unit)? = null,
    /**
     * 失焦时回调（0.1.23 关键修复：地址框必须**离开时提交**）。
     *
     * 见 [RemoteFormBareField] 里 `onFocusChanged` 的推导：删掉地址行右侧的
     * "解析"图标之后，`地址:端口` 只有"回车"一个入口会落到 `commitAddress()`；
     * 而用户点「测试」时是**点按钮**、不是按回车 ⇒ 配置里 host 仍是空的。
     */
    onFocusLost: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = MiuixTheme.colorScheme
    BasicComponent(
        modifier = modifier,
        title = title,
        // 规格里的补充说明（"来自 /path" 这类）与占位互斥：占位是"这里还没填"，
        // 说明是"这里填的是什么"。两者同时出现会让标题下挤两行。
        summary = summary?.takeIf { it.isNotBlank() },
        enabled = enabled,
        insideMargin = PaddingValues(horizontal = RemoteFormRowInsidePadding, vertical = 8.dp),
        bottomAction = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                RemoteFormBareField(
                    value = value,
                    onValueChange = onValueChange,
                    hint = hint,
                    keyboardType = keyboardType,
                    imeAction = imeAction,
                    singleLine = singleLine,
                    enabled = enabled,
                    masked = masked,
                    onImeAction = onImeAction,
                    onFocusLost = onFocusLost,
                    modifier = Modifier.weight(1f),
                )
                trailing?.invoke()
            }
        },
    )
}

/**
 * 裸输入框（无底板、无浮动 label）—— 「标题后直接显示」的落地件。
 *
 * `masked = true` 时把值画成圆点（长度一一对应，光标位置不会错位）。
 * 与旧实现（`OutputTransformation`）的区别：这里在**绘制**阶段替换，
 * 因此不会改到 `TextFieldValue` 本身，输入法与撤销栈都看到真实文本。
 *
 * 空值时画 `hint` 灰字（占位）；有值时画真实文本。
 * 光标色用 `primary` 令牌，文字色用 `onSurface`。
 */
@Composable
internal fun RemoteFormBareField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    singleLine: Boolean = true,
    enabled: Boolean = true,
    masked: Boolean = false,
    onImeAction: (() -> Unit)? = null,
    onFocusLost: (() -> Unit)? = null,
) {
    val colors = MiuixTheme.colorScheme
    val textStyle = MiuixTheme.textStyles.body2.copy(color = colors.onSurface)
    val placeholderStyle = textStyle.copy(color = colors.onSurfaceVariantSummary)

    // ── 0.1.23 修复：裸框必须是「**局部即时** + 向外回调」 ────────────────────
    //
    // 第一版直接用 `BasicTextField(value = 外部 value, onValueChange = 回调)`，
    // 实机一测就露了：**打进去的字立刻消失**。
    //
    // 为什么：`BasicTextField` 的 `value` 是全受控的，它每次输入都要求**调用方
    // 在同一个快照里**把新值回灌进来。而这里的调用方是 `handle.edit { … }` →
    // `revision++`，这个快照写发生在**下一帧**。在这两者之间 Compose 会用**旧的**
    // `value` 重绘一帧 ⇒ 字符被吞掉。
    //
    // `TextField`/`mutableStateOf` 的原生用法没有这个坑（`TextFieldState` 自己就是
    // 真值源）。所以这里改用**局部 state 优先、外部变化再同步**的经典写法：
    // 输入立刻更新本地 state（当帧可见），同时把值上报给调用方做持久化。
    //
    // ⚠️ 为什么不用 `remember(value)` 重建：那会在每次外部变化时丢光标位置。
    // 下面用 `LaunchedEffect(value)` 只在"外部值与本地不同"时覆盖一次 ——
    // 这正好覆盖"导入密钥 / 解析地址后回灌规范形态"那两条路径。
    var local by remember { mutableStateOf(value) }
    LaunchedEffect(value) {
        if (value != local) local = value
    }
    BasicTextField(
        value = local,
        onValueChange = { next ->
            local = next
            if (next != value) onValueChange(next)
        },
        // 整行宽：空值时点这一行的任意位置都能聚焦（否则只有文字那一小块可点）。
        modifier = modifier
            .fillMaxWidth()
            // ── 0.1.23：失焦即提交（地址框的**唯一可靠入口**）────────────────
            //
            // 用户第 5 条要求去掉地址行右侧那枚"解析"图标（FTP 的"花"/SFTP 的"勾"）。
            // 删掉之后地址框就只剩两个入口能落到 `commitAddress()`：
            // `onValueChange`（粘贴整条 URL 时）与 `onImeAction`（按回车）。
            //
            // 实机后果（我实测踩到）：用户敲 `103.236.87.133:55025` 后**直接用手指
            // 去点「测试」** —— 那是点按钮，不是按回车 ⇒ 配置里 `host` 还是空的，
            // 「测试」按 `config.urlFor()` 去连一个空主机。界面上"还需要填写：主机"
            // 一直亮着，看似"按钮没反应"。
            //
            // 加 `onFocusChanged` 在**失焦**时提交，就把"点任何别的地方"都变成提交时机，
            // 与"回车"并列。这是删掉图标后必须补上的一条，不是新增交互。
            .onFocusChanged { state ->
                if (!state.isFocused) onFocusLost?.invoke()
            },
        enabled = enabled,
        singleLine = singleLine,
        textStyle = textStyle,
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        keyboardActions = KeyboardActions(
            onDone = { onImeAction?.invoke() },
            onNext = { onImeAction?.invoke() },
            onGo = { onImeAction?.invoke() },
        ),
        visualTransformation = if (masked) MaskedTransformation else VisualTransformation.None,
        decorationBox = { innerTextField ->
            if (local.isEmpty() && hint.isNotEmpty()) {
                Text(text = hint, style = placeholderStyle)
            }
            innerTextField()
        },
    )
}

/**
 * 把明文替换成等长圆点的 `VisualTransformation`。
 *
 * 用 `OffsetMapping.Identity`：长度不变 ⇒ 光标位置与选区在视觉与逻辑之间一一对应，
 * 不会出现"打一个字光标跳回开头"（那是 `OutputTransformation` 里改长度会踩的坑）。
 */
private object MaskedTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText =
        TransformedText(AnnotatedString("\u2022".repeat(text.text.length)), OffsetMapping.Identity)
}

/** 行内图标按钮的边长（比 miuix 默认 40dp 小，避免吃掉值列宽度）。 */
internal val RemoteFormIconButtonSize = 30.dp

/**
 * 带眼睛图标的密码行（规格第 1 行：**密码框都要带眼睛图标表示是否显示密码**）。
 *
 * 0.1.23 起它与普通字段行**共用同一个壳**（[RemoteFormInlineFieldRow]）：
 * 用户第 4 条要求"输入栏直接在每个标题后面显示"，密码框没有理由长得不一样。
 * 密文用 `masked = !isVisible` 画等长圆点，眼睛与清除按钮留在行尾。
 *
 * @param saved 该行是否"已保存过凭证且本次留空"—— 是则占位改成"已保存，留空不改"，
 *   并在眼睛左边补一枚小勾（否则用户会以为密码丢了）。
 * @param onClear 非 `null` 时在眼睛右边多一枚「清除」。
 */
@Composable
internal fun RemoteFormSecretRow(
    title: String,
    value: String,
    isVisible: Boolean,
    onToggleVisible: () -> Unit,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "可空",
    summary: String? = null,
    saved: Boolean = false,
    onClear: (() -> Unit)? = null,
) {
    val colors = MiuixTheme.colorScheme
    RemoteFormInlineFieldRow(
        title = title,
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        // 已保存且留空时，"可空"要改成"已保存，留空不改" —— 否则用户会以为密码丢了。
        hint = if (saved && value.isEmpty()) "$hint（已保存，留空不改）" else hint,
        summary = summary,
        keyboardType = KeyboardType.Password,
        imeAction = ImeAction.Done,
        masked = !isVisible,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (saved && value.isEmpty()) {
                    // 已保存的凭证用一个小勾标出来：太长的文字会挤掉输入框。
                    CuIcon(
                        symbol = CuSymbols.check,
                        contentDescription = "已保存",
                        size = 14.dp,
                        tint = colors.primary,
                    )
                }
                EyeToggle(isVisible = isVisible, onToggle = onToggleVisible, label = title)
                if (onClear != null) {
                    IconButton(
                        onClick = onClear,
                        minWidth = RemoteFormIconButtonSize,
                        minHeight = RemoteFormIconButtonSize,
                        cornerRadius = RemoteFormIconButtonSize,
                    ) {
                        CuIcon(symbol = CuSymbols.cancel, contentDescription = "清除$title", size = 15.dp)
                    }
                }
            }
        },
    )
}

/**
 * 眼睛图标（明暗两态）。
 *
 * ## 0.1.23 用户第 6 条：眼睛状态
 *
 * 用户原话：「**密码输入框那个小眼睛状态反了**」。
 *
 * 先实测（0.1.22 装机包，读 `content-desc` + 两次截图做像素对比），结论是：
 *
 * | 密码状态 | 图标 | content-desc |
 * |---|---|---|
 * | 隐藏（圆点） | `Show`（普通眼睛） | 显示密码 |
 * | 可见（明文） | `Hide`（带斜线眼睛） | 隐藏密码 |
 *
 * 也就是说**映射本身是对的**（隐藏时给"点开看"的眼睛、可见时给"点一下藏"的斜线眼 ——
 * 正是用户要求的那一条）。真正让人读成"反了"的是**过渡动画**：
 *
 * 旧实现给这枚图标挂了 `rotationZ = if (isVisible) 180f else 0f`。
 * `Hide` 的图形是**一条左上→右下的斜线**，整体转 180° 之后斜线方向反了、
 * 眼睛轮廓也倒了 —— 切换那一瞬间看到的不是"系统里那个眼睛"，用户自然判定"状态反了"。
 * 一个**指示状态**的图标不该带会改变自身朝向的动画。
 *
 * 所以去掉旋转，改为 `alpha` 淡入（`Motion.stateChange()` 令牌）：
 * 连续感保住，图标在任何一帧都是正着的。
 */
@Composable
internal fun EyeToggle(
    isVisible: Boolean,
    onToggle: () -> Unit,
    label: String,
) {
    // 只做 alpha 过渡（见上面的推导：为什么不旋转）。
    val alpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = 1f,
        animationSpec = com.cufiles.ui.Motion.stateChange(),
        label = "eyeToggle",
    )
    IconButton(
        onClick = onToggle,
        minWidth = RemoteFormIconButtonSize,
        minHeight = RemoteFormIconButtonSize,
        cornerRadius = RemoteFormIconButtonSize,
    ) {
        CuIcon(
            symbol = if (isVisible) CuSymbols.eyeOff else CuSymbols.eye,
            contentDescription = if (isVisible) "隐藏$label" else "显示$label",
            size = 17.dp,
            modifier = Modifier.graphicsLayer { this.alpha = alpha },
        )
    }
}

/** 值列宽度上限（`BasicComponent` 给 `endActions` 的上限之内再收一点，留出尾部图标位）。 */
internal val RemoteFormValueMaxWidth = 200.dp

/**
 * 只读信息行（如「最终地址预览」）—— 仍是 `BasicComponent`，`summary` 就是那一行字。
 *
 * 为什么不做成输入框：它是**结果**不是输入。上一版把它画成一块自绘的灰底 Box，
 * 在 miuix 分组行里那一块既不是行也不是卡片，是第三形态。
 */
@Composable
internal fun RemoteFormInfoRow(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    valueIsWarning: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val colors = MiuixTheme.colorScheme
    // **值放在 summary 槽，不放在 endActions**（红线第 5 条：摘要不许断半句）。
    //
    // `BasicComponent` 的 summary 是一个整宽 `Text`，没有 `maxLines`：
    // 一条长 URL（`ftps://user@nas.local:990/very/long/path/`）会**换行**，
    // 行高随之增长。放在 `endActions` 就只能给 46% 宽 + 必须 `maxLines`，
    // 否则行高被一条地址撑爆；加了 `maxLines = 2` 又会"断在半句"（正是 0.1.21 的
    // 「中文乱码时改这里；默认 UTF-8（RFC 2640）」被切掉的那种）。
    //
    // 只读信息行与"可编辑字段行"的职责本来就不同：字段行要一个能输入的框（所以 `endActions`），
    // 信息行只需要**完整可见**（所以 `summary`）。
    BasicComponent(
        modifier = modifier,
        title = title,
        summary = value,
        summaryColor = BasicComponentDefaults.summaryColor(
            color = if (valueIsWarning) colors.error else colors.onSurfaceVariantSummary,
        ),
        onClick = onClick,
        role = if (onClick != null) Role.Button else null,
        insideMargin = PaddingValues(horizontal = RemoteFormRowInsidePadding, vertical = 10.dp),
    )
}

private val LocalPickerBackdrop = staticCompositionLocalOf<CuGlassDropdownBackdrop?> { null }

/** 表单也可能位于独立 Dialog 内，需要在自己的窗口提供悬窗宿主。 */
@Composable
internal fun RemotePickerHost(content: @Composable BoxScope.() -> Unit) {
    val host = com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost.current
    val backdrop = if (host != null) remember(host) { CuGlassDropdownBackdrop(host.backdrop) }
        else rememberCuGlassDropdownBackdrop(Color.Transparent)
    CompositionLocalProvider(LocalPickerBackdrop provides backdrop) {
        Scaffold(containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0)) {
            Box(Modifier.fillMaxSize().cuGlassDropdownBackdrop(if (host == null) backdrop else null), content = content)
        }
    }
}

@Composable
internal fun RemoteFormPickerRow(
    title: String,
    items: List<String>,
    selectedIndex: Int,
    onSelectedIndexChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
) {
    // 下拉关闭后再次清理输入焦点，防止窗口切换时键盘重新弹出。
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val keyboardScope = rememberCoroutineScope()
    val dismissIme: () -> Unit = {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        keyboardScope.launch {
            withFrameNanos { }
            withFrameNanos { }
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }
    CuGlassDropdownPreference(
        backdropHost = LocalPickerBackdrop.current, inWindow = true,
        items = items,
        selectedIndex = selectedIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
        title = title,
        summary = summary,
        modifier = modifier,
        onExpandedChange = { dismissIme() },
        onSelectedIndexChange = { index ->
            dismissIme()
            onSelectedIndexChange(index)
        },
    )
}

/** 胶囊开关行（规格里的「（胶囊开关）」）—— miuix `SwitchPreference`，与设置页同一枚。 */
@Composable
internal fun RemoteFormSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
) {
    SwitchPreference(
        title = title,
        summary = summary,
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        insideMargin = PaddingValues(horizontal = RemoteFormRowInsidePadding, vertical = 4.dp),
        // 轨道颜色**必须覆盖**（见 `ui/components/CuSwitchTrack.kt`）——
        // 不传就走 miuix 默认的 `secondary`，深色下与卡片只有 1.037:1。
        switchColors = CuSwitchTrack.colors(),
    )
}

/**
 * 带副标题的可点行（「导入密钥」「浏览共享」这类**动作**）。
 *
 * 它仍是 `BasicComponent` —— 动作行与字段行在 miuix 里的区别只有"有没有 `endActions`"，
 * 所以两者天然同高、同缩进。
 */
@Composable
internal fun RemoteFormActionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    symbol: top.yukonga.miuix.kmp.symbol.VariableSymbol = CuSymbols.folder,
    /**
     * 右侧图标的旋转角度（度）。0.1.65：高级设置展开/收起时由 0 → -90° 平滑旋转，
     * 不再直接切换 `chevronForward` / `up` 两个符号。
     */
    symbolRotation: Float = 0f,
    tint: Color? = null,
    enabled: Boolean = true,
) {
    val colors = MiuixTheme.colorScheme
    val animatedRotation by animateFloatAsState(
        targetValue = symbolRotation,
        animationSpec = Motion.folme(
            damping = Motion.Damping.Crisp,
            response = Motion.Response.Fast,
        ),
        label = "remoteFormActionIconRotation",
    )
    BasicComponent(
        modifier = modifier,
        title = title,
        summary = summary,
        enabled = enabled,
        onClick = onClick,
        insideMargin = PaddingValues(horizontal = RemoteFormRowInsidePadding, vertical = 8.dp),
        endActions = {
            CuIcon(
                symbol = symbol,
                contentDescription = null,
                size = 18.dp,
                tint = tint ?: colors.primary,
                modifier = Modifier.graphicsLayer { rotationZ = animatedRotation },
            )
        },
    )
}

/**
 * 一行提示 / 警告（不属于任何字段，也不在卡片里）。
 *
 * 与 `BasicComponent.summary` 同档（`footnote1` + `onSurfaceVariantSummary`），
 * 读起来是"给这一组字段的补充说明"，不会与字段名抢层级。
 */
@Composable
internal fun RemoteFormNote(text: String, modifier: Modifier = Modifier, isWarning: Boolean = false) {
    Text(
        text = text,
        modifier = modifier.padding(horizontal = SettingsCardHorizontalOutset + 8.dp, vertical = 2.dp),
        style = MiuixTheme.textStyles.footnote1,
        color = if (isWarning) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
}

/**
 * 行内一个"裸"的次级动作按钮（解析地址 / 换一个文件这类**紧贴输入框**的动作）。
 *
 * 它比 [RemoteFormIconButtonSize] 小一档：值列宽度只有行的 46%，
 * 一枚 40dp 的按钮会白吃掉 1/4 的值列宽（上一版截断的成因之一）。
 */
@Composable
internal fun RemoteFormInlineAction(
    symbol: top.yukonga.miuix.kmp.symbol.VariableSymbol,
    contentDescription: String,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        minWidth = RemoteFormIconButtonSize,
        minHeight = RemoteFormIconButtonSize,
        cornerRadius = RemoteFormIconButtonSize,
    ) {
        CuIcon(symbol = symbol, contentDescription = contentDescription, size = 17.dp)
    }
}

/** `BasicComponentDefaults` 的显式引用（避免"行内边距是库默认还是我们给的"这种模糊）。 */
internal val RemoteFormRowDefaultInsideMargin = BasicComponentDefaults.InsideMargin

/** `IconButtonDefaults` 的显式引用（同上：40dp 是库默认，我们用的是 [RemoteFormIconButtonSize]）。 */
internal val RemoteFormIconDefaultMinSize = IconButtonDefaults.MinWidth
