package com.cufiles.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.theme.CuSymlinkBadgeTokens
import com.cufiles.theme.cuSymlinkBadgeColors
import top.yukonga.miuix.kmp.basic.Text

/**
 * 条目的**符号链接状态**（0.1.24 t4）。
 *
 * ## 为什么是枚举而不是两个 Boolean
 *
 * 用户要求「能识别的失效链接也标出来」。而"失效"只在**已知目标**时才能判定 ——
 * 拿不到目标就**不能猜**。所以它与"是不是链接"是**两个不同的事实**：
 *
 * - `None`：不是链接 ⇒ 不画任何标识；
 * - `Link`：是链接，且**没有**证据说它失效（目标未知，或目标存在）；
 * - `Broken`：是链接，且**有元数据依据**表明目标不存在。
 *
 * 若用 `isSymlink: Boolean` + `linkBroken: Boolean` 两个字段，
 * 就会出现 `isSymlink = false && linkBroken = true` 这种**自相矛盾**的状态
 * 也能被表达出来 —— 画的时候就得写 `if (isSymlink && linkBroken)`，
 * 漏写一处就是"普通文件被标成失效链接"。
 *
 * ## 远端的标记依据（用户硬要求：不凭文件名猜）
 *
 * **本地**：数据层 `lstat` 得到 `isSymbolicLink`；`readlink` + `exists` 判定失效。
 * **远端**：只有协议**确实返回**链接元数据时才标记：
 *
 * | 协议 | 依据 | 拿不到时 |
 * |---|---|---|
 * | SFTP | `SftpATTRS.isLink`（SSH `S_IFLNK`） | 标 `None` |
 * | FTP / FTPS | `LIST -l` 首字符为 `l` | 标 `None`（不少服务器不返回） |
 * | SMB | `FileAttributes.REPARSE_POINT` + `SymbolicLink` 标志 | 标 `None` |
 * | WebDAV | `resourcetype` 无标准链接元素 | **恒 `None`** |
 * | S3 | 对象存储没有链接概念 | **恒 `None`** |
 *
 * **绝不**用文件名（`.lnk` / `->` / `快捷方式`）推断。
 * 完整依据表见 `docs/VISUAL-SPEC-024.md` §3.4。
 *
 * ## 为什么 UI 层不发起任何 I/O
 *
 * 用户明确要求「不要为画标识在 UI 线程逐条做昂贵 I/O」。
 * 这个枚举是**数据层已经算好**的纯数据，UI 只读它、画一个徽标，
 * 不 `stat`、不 `readlink`、不 `exists`。
 */
enum class SymlinkState {
    /** 不是符号链接 ⇒ 不画标识。 */
    None,

    /** 是符号链接，没有失效证据。 */
    Link,

    /** 是符号链接，且**有元数据依据**表明目标不存在。 */
    Broken,
    ;

    /** 是否需要画标识。 */
    val visible: Boolean get() = this != None
}

/**
 * 符号链接标识徽标（0.1.24 t4）。
 *
 * ## 视觉规格
 *
 * | 项 | 值 | 说明 |
 * |---|---|---|
 * | 高度 | [CuSymlinkBadgeTokens.Height] = 14dp | 比锁标记（12dp）高一档，因为它是**文字**不是图标 |
 * | 水平内边距 | 5dp | 让 `↗` 与边框之间有呼吸 |
 * | 圆角 | 5dp | 方形小标签，与行内 12dp 圆角的选中胶囊区分 |
 * | 字号 | 9sp Medium | 420dpi 上约 24px 字高，可读 |
 * | 边框 | 1dp，徽标色 @ 55% | 描边比实心块更"不抢眼"；34% 实测看不见容器形状 |
 * | 底色 | 徽标色 @ 16% | 一层水洗，不是实心块 |
 * | 文字 | `↗` | 方向箭头是"指向别处"最通用的记号 |
 * | 失效态 | 徽标换成 [cuSymlinkBadgeColors] 的 `broken`，字形 `↗` 上叠一道斜线 → `↗̸` | 另加 `contentDescription` |
 *
 * ## 为什么"清晰但不抢眼"用**描边 + 水洗底**而不是实心色块
 *
 * 实心色块在列表里会与文件夹暖金 / 图片绿等**类型色图标**抢注意力 ——
 * 而那些图标承载的是"这是什么类型"，徽标承载的是"它是个链接"，
 * 后者是次要信息。所以：色相选**青**（与全部七种类型色都不撞，
 * 也不撞品牌蓝），饱和度压低，用 alpha 16% 的底 + 55% 的描边。
 *
 * 对比度不是估的：`theme/CuSymlinkBadgeTokens` 里每一档都对着
 * 「激活栏 / 非激活栏（含 0.9 alpha 洗淡）/ 选中行」四种底色算过 WCAG，
 * 最差情况 ≥ 3:1（非文字图形对比度线），由
 * `ui/components/CuSymlinkBadgeTest` 钉住。
 *
 * @param state 链接状态；[SymlinkState.None] 时**什么都不画**（占位为零）。
 * @param modifier 外部修饰符。
 */
@Composable
fun SymlinkBadge(
    state: SymlinkState,
    modifier: Modifier = Modifier,
) {
    if (!state.visible) return
    val colors = cuSymlinkBadgeColors()
    val broken = state == SymlinkState.Broken
    val accent = if (broken) colors.broken else colors.link
    val label = if (broken) "失效的符号链接" else "符号链接"
    val glyph = if (broken) "↗̸" else "↗"

    Box(
        modifier = modifier
            .size(
                width = CuSymlinkBadgeTokens.Width,
                height = CuSymlinkBadgeTokens.Height,
            )
            .clip(RoundedCornerShape(CuSymlinkBadgeTokens.CornerRadius))
            .background(accent.copy(alpha = CuSymlinkBadgeTokens.FillAlpha))
            .border(
                width = CuSymlinkBadgeTokens.BorderWidth,
                color = accent.copy(alpha = CuSymlinkBadgeTokens.BorderAlpha),
                shape = RoundedCornerShape(CuSymlinkBadgeTokens.CornerRadius),
            )
            .semanticsLabel(label),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = glyph,
            color = accent,
            fontSize = CuSymlinkBadgeTokens.FontSize,
            fontWeight = FontWeight.Medium,
            lineHeight = CuSymlinkBadgeTokens.FontSize,
            maxLines = 1,
        )
    }
}

/**
 * 徽标与相邻元素之间的固定间距（0.1.24 t4）。
 *
 * 单独给一个常量而不是让调用点写 `Spacer(4.dp)`：两栏共 6 处要一致，
 * 而"改一处误伤另一处"正是本工程反复强调要避免的。
 */
@Composable
fun SymlinkBadgeSlot(
    state: SymlinkState,
    modifier: Modifier = Modifier,
) {
    if (!state.visible) return
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        SymlinkBadge(state = state)
        Spacer(Modifier.width(CuSymlinkBadgeTokens.SlotGap))
    }
}

/**
 * 把 [com.cufiles.data.FileEntry] 的符号链接字段映射成 [SymlinkState]（0.1.24 t4）。
 *
 * ## 为什么是纯函数（而不是在 `FileRow` 里写 `if`）
 *
 * 三个字段有**两种**组合能表达"失效"，而它们**都必须是链接**：
 *
 * | `isSymlink` | `linkBroken` | → |
 * |---|---|---|
 * | `false` | `false` | [SymlinkState.None] |
 * | `false` | **`true`** | **[SymlinkState.None]** ← 自相矛盾，退回"不是链接" |
 * | `true` | `false` | [SymlinkState.Link] |
 * | `true` | `true` | [SymlinkState.Broken] |
 *
 * 第二行是关键：`isSymlink = false && linkBroken = true` 是数据层**不该**产生的状态
 * （`linkBroken` 只在 `isSymlink` 为真时才有意义）。把它显式退回 `None`，
 * 而不是让它画出一个"失效链接"徽标 —— **一个普通文件被标成失效链接是错的**。
 * 这条由 `CuSymlinkStateTest` 钉住。
 *
 * ## 不发起任何 I/O
 *
 * 用户明确要求「不要为画标识在 UI 线程逐条做昂贵 I/O」。
 * 本函数只读三个**已经算好**的字段：不 `stat`、不 `readlink`、不 `exists`。
 *
 * @param isSymlink 数据层的链接判定（有元数据依据，见 [SymlinkState] 的协议表）。
 * @param linkBroken 数据层的失效判定（同样必须有元数据依据）。
 */
fun symlinkStateOf(isSymlink: Boolean, linkBroken: Boolean): SymlinkState = when {
    !isSymlink -> SymlinkState.None
    linkBroken -> SymlinkState.Broken
    else -> SymlinkState.Link
}

/**
 * [com.cufiles.data.FileEntry] 的便捷重载。
 *
 * ⚠️ **只消费** `data/FileEntry.kt` 的字段 —— 该文件由 `fileops-engineer` 唯一写入，
 * 本文件不修改它。
 */
fun com.cufiles.data.FileEntry.symlinkState(): SymlinkState =
    symlinkStateOf(isSymlink = isSymlink, linkBroken = linkBroken)

/**
 * 无障碍描述（单独抽出来，避免 `semantics` 的 import 只为一个标签）。
 *
 * `↗` 是一个**符号字符**，屏幕阅读器读出来是"右上箭头"，
 * 对用户毫无意义 —— 必须显式给 `contentDescription`。
 */
private fun Modifier.semanticsLabel(label: String): Modifier =
    this.semantics(mergeDescendants = true) {
        contentDescription = label
    }
