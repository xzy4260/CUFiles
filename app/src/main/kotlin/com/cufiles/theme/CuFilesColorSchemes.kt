package com.cufiles.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.basic.BreadcrumbBarColors
import top.yukonga.miuix.kmp.basic.BreadcrumbBarDefaults
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/**
 * CUFiles 的品牌配色表 —— **全应用唯一允许出现字面色值的地方**。
 *
 * ## 为什么不能直接用 Miuix 的 `lightColorScheme()` / `darkColorScheme()`
 *
 * 那两个函数给的是「Miuix 组件的默认值」，不是「MIUI 应用的观感」。照抄会得到：
 * - `surfaceContainerHigh = #E8E8E8` —— 一块比内容还抢眼的灰底，正是上一版
 *   「激活栏是一大块灰」的廉价来源；
 * - `primaryContainer = #5D9BFF` —— 高饱和蓝块，铺在激活槽徽标 / 顶栏上就是"满屏蓝"；
 * - `onBackgroundVariant = #8C93B0` —— 带蓝紫倾向的次级文字（残余的"灰紫"）。
 *
 * 本文件保留 Miuix 的**语义槽位**（因此所有组件不用改），只把取值换成 MIUI/HyperOS
 * 真实在用的那套号。
 *
 * ## 设计口径：灰底 → 灰纸 → 白卡片，三层
 *
 * ```
 * background          页面底 / 非激活栏（灰）
 * surfaceVariant      激活栏（比非激活栏亮一丝的"新纸"）
 * surfaceContainer    列表卡片（白纸，浮在上面两层之上）
 * surfaceContainerHigh 输入框 / 搜索框（白面上的二级填充）
 * dividerLine         分隔线（极淡，MIUI 从不用重色分栏）
 * primary             品牌蓝：只出现在选中态 / 主按钮 / 激活标记
 * ```
 *
 * 两栏的色差只有极窄的一档 —— 这正是要求「克制」的那一档：切换激活槽时读得到，
 * 静态看过去两栏仍是同一种纸。上一版用 `surfaceContainerHigh` 整栏铺灰，
 * 差出 30+ 个灰阶，看起来像"一半屏幕被涂了灰"。
 *
 * ⚠️ **本表与全文所有注释一律不复述具体色号**（0.1.21 教训：注释里的数值会漂移，
 * 而注释不能被执行、不会被测试抓住）。现值请看各令牌的**定义行**；
 * 层级/对比度约束请看 `theme/DarkPaletteTest`。
 *
 * ## 深色 = **纯黑**（0.1.21 用户第 ③ 条；这是本轮最大的口径变化）
 *
 * 用户原话：
 *
 * > 「**取消使用纯黑背景配置，深色直接用纯黑就行**」
 *
 * ### 一句话口径
 *
 * **只有一套深色配色，它的页面底就是 `#000000`。** 不再有"深色"与"纯黑深色"
 * 两套表，也不再有 `cuFilesDarkColorScheme(pureBlack = …)` 这个参数。
 *
 * ### 历史（为什么这里曾经有两套）
 *
 * | 版本 | 深色页面底 | 说明 |
 * |---|---|---|
 * | 1.4.0 及以前 | `#141519` | Material 3 的 `surfaceContainerLowest` 观感，用户说"像 MD3E" |
 * | 1.5.0 | `#0F0F10` | 用户第 ① 条「miuix 应该还要黑一些」⇒ 整段下压 5/255 |
 * | 1.3.0~1.7.2 | 另有 `#000000` 一套 | 「使用纯黑背景」**开关**打开时才用（[PureBlack*] 令牌） |
 * | **0.1.21** | **`#000000`** | 用户第 ③ 条：**取消那个开关，深色直接用纯黑** |
 *
 * 1.5.0 之所以只把非纯黑深色压到 `#0F0F10` 而没有直接压成纯黑，是因为当时
 * **「使用纯黑背景」那个开关还在**：它必须"看得出变化"（1.3.0 需求的前提），
 * 所以非纯黑深色必须与纯黑差出至少 10/255 的绿色分量。开关取消之后这条前提
 * **不再存在** —— 也就没有任何理由让深色停留在 `#0F0F10`。
 *
 * ### 层级怎么保（这是本次最容易做坏的地方）
 *
 * 页面底变纯黑之后，**卡片不能也是纯黑**：卡片与页面之间只靠亮度差 + 16dp 圆角
 * 区分，全黑会让卡片"消失"，列表内容看起来直接铺在页面上，滚动到卡片外沿时
 * 会突然"露出"边界。所以 1.7.0 那套纯黑令牌里"页面真黑、卡片抬起一档"的分层
 * 被**原样保留下来、并成为唯一的深色表**。
 *
 * ### ⚠️ 本注释**刻意不复述具体色号与"抬 N/255"**
 *
 * 这是 0.1.21 的一次真实教训：本文件曾经在注释里复述每档的十六进制与
 * "抬高了多少 /255"，随后有人（t7，按 `NEXIO-UI-SPEC.md` §1.5 重排层级）
 * 把值整体抬了一档 —— **值改了，注释没改**。于是注释开始撒谎，而
 * **注释不能被执行、不会被任何测试抓住**，下一个人照着它算就会得出错结论。
 *
 * 所以从这一版起，本文件的口径是：
 *
 * | 想问什么 | 去哪看（**唯一真值源**） |
 * |---|---|
 * | 某一档现在是**多少**（十六进制） | 该令牌的**定义行**（`internal val PureBlack* = Color(0xFF…)`）—— 就在下方，一眼可见 |
 * | 层级**够不够**（页面 < 栏 < 卡片 < 输入框，严格递增） | `theme/DarkPaletteTest` 的 `the dark elevation ladder still ascends` |
 * | 页面底**是不是**真黑 | `theme/DarkPaletteTest` 的 `the dark page background is true black`（断言 `luminance() == 0f`） |
 * | 卡片**会不会消失**（与页面差够不够） | `theme/DarkPaletteTest` 的 `the card still separates from the pure black page` |
 * | 两栏**分不分得清**（非激活栏夹在页面与卡片之间） | `theme/DarkPaletteTest` 的 `the inactive pane sits between the page and the card` |
 *
 * 一句话：**数值只有一处（令牌定义），约束只有一处（DarkPaletteTest）。**
 * 注释只解释**为什么**这么排，不再复述**是多少**。
 *
 * ### 允许留在注释里的两种数字（它们不会漂移）
 *
 * | 类别 | 例子 | 为什么不算"复述现值" |
 * |---|---|---|
 * | **语义常量** | "页面底是纯黑 `#000000`" | "纯黑"**就是** `#000000`，它是用户需求本身，不是被调过的档位 |
 * | **外部标准** | "WCAG AA 4.5:1" | 这是 W3C 的规范值，与本工程配色无关 |
 * | **历史值** | "1.4.0 是 `#141519`" | 已经发生的过去**永远不会再变** |
 *
 * 会漂移的只有第三种以外的东西：**当前正在被调的档位值、以及由它们算出来的对比度**。
 *
 * ### 「禁止纯黑」那条红线的处置
 *
 * 本工程从 0.8.0 起有一条约定：**不出现 `Color.White` / `Color.Black` 这类绝对色**
 * （理由是绝对色在 AMOLED 上对比度过剩、在 LCD 上"脏边"）。0.1.21 起深色页面底
 * **就是**纯黑 —— 这是用户点名要的，所以红线在**这一处**、**这一个用途**上解除，
 * 并且仍然以**具名令牌**的形式表达（[PureBlackBackground] 等），
 * 不允许 `ui/` 层出现 `Color.Black` 字面量。正文色依旧**是近白而不是纯白**
 * （具体值见 [DarkOnSurface] 定义），因此"绝对色"的另一半（纯白正文）仍然被禁止。
 *
 * ## 为什么不用 Monet
 * 见 [MiuixThemeEngine]：动态取色跟着壁纸走，模拟器默认壁纸灰紫，整个 App 被渲成灰紫。
 * MIUI/HyperOS 的系统应用从不壁纸取色，品牌色必须固定。
 */

// ---------------- 浅色 ----------------

/** 浅色：页面底 / 非激活栏（灰）。 */
private val LightBackground = Color(0xFFF2F3F5)

/**
 * 浅色：条状容器（顶栏 / 底栏）**兼侧栏等以 `surface` 为底的页面背景**。
 *
 * ⚠️ 0.1.22 更正：原来是 `#FFFFFF` —— 与 [LightSurfaceContainer]（卡片，也是纯白）
 * **完全同色**，于是"卡片浮在页面上"这件事在**浅色下根本不存在**：
 * 侧栏、授权页这类 `surface` 底 + 卡片内容的页面会变成**一张纯白纸**，
 * 分组边界消失（`docs/T3-SKELETON-AUDIT.md` §7 实测：浅色下卡片与底同为纯白）。
 *
 * 改用 [LightBackground] 同档的灰 `#F2F3F5`：卡片 `#FFFFFF` 浮在灰底上，
 * 边界重新可见；而顶栏 / 底栏是"条状容器"，靠 `dividerLine` 与内容分隔，
 * 不依赖与页面同色。（深色侧同理：`PureBlackSurface` = 页面纯黑，卡片 `#1F1F22` 浮起。）
 */
private val LightSurface = Color(0xFFF2F3F5)

/** 浅色：激活栏（比非激活栏亮一丝的"新纸"）。 */
private val LightSurfaceVariant = Color(0xFFF8F9FB)

/** 浅色：列表卡片（白纸）。 */
private val LightSurfaceContainer = Color(0xFFFFFFFF)

/** 浅色：输入框 / 搜索框 / 白面上的二级填充。 */
private val LightSurfaceHigh = Color(0xFFEBEDF0)

/** 浅色：中性容器（圆形按钮底、进度条轨道、开关轨道）。 */
private val LightNeutralContainer = Color(0xFFF0F1F3)

/** 浅色：分隔线（极淡）。 */
private val LightDivider = Color(0xFFE8EAED)

/** 浅色：描边（比分隔线略深，用于输入框边框）。 */
private val LightOutline = Color(0xFFDCDEE2)

/** 浅色：品牌蓝（MIUI 品牌蓝；具体色号见本行定义）。 */
private val LightPrimary = Color(0xFF3482FF)

/** 浅色：品牌蓝容器（选中行 / 激活槽徽标底），淡到像一层水洗。 */
private val LightPrimaryContainer = Color(0xFFE6EFFF)

/** 浅色：容器上的强调文字 / 图标。 */
private val LightOnPrimaryContainer = Color(0xFF2A72F0)

/** 浅色：正文（MIUI 用近黑而不是纯黑，避免刺眼）。 */
private val LightOnSurface = Color(0xFF0F0F0F)

/** 浅色：次级文字（MIUI 的中性灰系，**不带蓝紫**）。 */
private val LightOnVariant = Color(0xFF808080)

// ---------------- 深色（0.1.21：**深色 = 纯黑**，见文件头「深色 = 纯黑」）----------------
//
// 这一节就是**唯一的深色配色表**。0.1.21 用户第 ③ 条「取消使用纯黑背景配置，
// 深色直接用纯黑就行」之后，原来并存的"非纯黑深色（#0F0F10 一系）"与
// "纯黑开关打开时的深色（#000000 一系）"**合并成了这一套** ——
// 取的是后者（页面真黑、卡片按 20/255 台阶抬起）。
//
// 具名令牌保留 `PureBlack*` 前缀的原因：这些值**是从 1.7.0 那套纯黑令牌搬来的**。
// 名字里的 "PureBlack" 现在读作"深色配色"，不再是"用户打开的那个开关"
// （那个开关已被 0.1.21 用户第 ③ 条取消）。
//
// ## 0.1.21 第二轮：层级整体抬了一档（按 `NEXIO-UI-SPEC.md` §1.5）
//
// "开关转正"时这些值逐字节未改；随后按参考项目重排了层级台阶。
//
// ⚠️ **这一节原先把"每一档现在是几、抬了多少"写成一张表 —— 已删除。**
// 那张表就是本次实测抓到的**注释漂移**：表里的数值在 t7 重排之后立刻过期，
// 而注释不会被任何测试抓住。现值请看各令牌的**定义行**；约束请看
// `theme/DarkPaletteTest`（`the dark elevation ladder still ascends` 等）。
//
// **为什么要抬**（spec §1.5 的实测结论）：参考项目的卡片与页面差得比 CUFiles
// 原来更多，后者在纯黑屏上读起来发闷（`DarkPaletteTest` 的下限只要求 ≥8，
// 所以旧值**合规但偏紧**）。抬一档之后与参考项目同档，且层级关系
// （页面 < 栏 < 卡片 < 输入框）一档都不少 —— 这条由上表的单测继续守。
// 具体抬到多少**不在注释里写**（会漂移），以令牌定义行为准。

/**
 * 深色：页面底 —— 用户要的那个 `#000000`。
 *
 * MIUI「纯黑模式」也是这个口径：整个窗口底与状态栏 / 导航栏同色，
 * 边界靠内容而不是底色。
 */
internal val PureBlackBackground = Color(0xFF000000)

/**
 * 深色：条状容器（顶栏 / 底栏）—— 与页面底同为纯黑。
 *
 * 同色是**刻意的**：滚动时不会出现"两条黑夹一条灰"的横向色带。
 * 顶栏与页面之间的分界靠内容（大标题、分隔线），而不是靠底色差。
 */
internal val PureBlackSurface = Color(0xFF000000)

/**
 * 深色：非激活栏 —— 比页面底抬一档，但**又必须比卡片暗**。
 *
 * 两栏场景下这一档是"哪一栏是激活的"的**唯一线索**：激活栏用
 * [PureBlackSurfaceContainer]，非激活栏用这一条，两者的差与浅色配色里
 * 那两栏差同一量级（见文件头）。
 * 若两栏都取纯黑，双栏的两张卡会连成一片，用户分不清焦点在哪。
 *
 * ⚠️ 这里**不写具体色号**（理由见文件头「刻意不复述具体色号」）。
 * 「夹在页面与卡片之间」这条约束由 `DarkPaletteTest` 的
 * `the inactive pane sits between the page and the card` 执行。
 */
internal val PureBlackSurfaceVariant = Color(0xFF141417)

/**
 * 深色：列表卡片 —— 比页面底抬起一档，**绝不能等于页面底**。
 *
 * ⚠️ **卡片不能也是 `#000000`**：卡片与页面之间只靠这层亮度差与 16dp 圆角区分，
 * 全黑会让卡片"消失"，列表内容看起来直接铺在页面上，滚动到卡片外沿时
 * 会突然"露出"边界。
 *
 * ⚠️ 这里**不写具体色号、也不写"抬 N/255"**（理由见文件头「刻意不复述具体色号」）。
 * "卡片与页面差 ≥ 8/255"这条下限由 `DarkPaletteTest` 的
 * `the card still separates from the pure black page` 执行 —— 那里才是真值源。
 */
internal val PureBlackSurfaceContainer = Color(0xFF1F1F22)

/** 深色：输入框 / 搜索框 —— 在卡片之上再抬一档（具体值见本行下方定义）。 */
internal val PureBlackSurfaceHigh = Color(0xFF262629)

/** 深色：中性容器（开关轨道、圆形按钮底）。 */
internal val PureBlackNeutralContainer = Color(0xFF222226)

/**
 * 深色：分隔线 —— 比卡片再亮一档。
 *
 * 纯黑模式下分隔线是"卡片结构"的**主要可见证据**（页面与卡片都是黑的，
 * 只有分隔线还能切分行与行）。压得太淡会读不出分组，太亮又会发灰。
 *
 * ⚠️ 具体色号见本行下方定义，**不在注释里复述**（理由见文件头）。
 */
internal val PureBlackDivider = Color(0xFF393939)

/** 深色：描边（比分隔线再亮一点，用于输入框边框）。 */
internal val PureBlackOutline = Color(0xFF404040)

// ── 前景色与强调色：**与 1.5.0 完全一致，本轮一个字节都没动** ──────────────
//
// 用户第 ③ 条只要求"正黑"，没有要求改字号 / 字色 / 品牌蓝。深色底从 `#0F0F10`
// 变到 `#000000` 之后对比度**只会变高**（纯黑比原来的近黑更黑，正文对比度随之上升），
// 因此字色不需要跟着抬亮 —— 抬手反而会让纯黑底
// 上的正文发灰、失去 MIUI 那种"黑底白字"的干脆感。

/**
 * 深色：品牌蓝（比浅色抬亮，保证在纯黑卡片上可读）。
 *
 * 页面底变纯黑之后这一档**更容易**达到 WCAG AA（正文线 4.5:1），所以色号不动。
 * ⚠️ 具体色号与实测对比度**不在注释里复述**（会随卡片档位漂移，见文件头）；
 * 需要核对时请以令牌定义行 + 实际渲染为准。
 */
private val DarkPrimary = Color(0xFF3D87FF)

/** 深色：蓝容器（选中行 / 激活槽徽标底）。 */
private val DarkPrimaryContainer = Color(0xFF1E3050)

/** 深色：容器上的强调文字 / 图标。 */
private val DarkOnPrimaryContainer = Color(0xFF8CBBFF)

/** 深色：正文（压在纯黑页面上远超 WCAG AA；不用纯白，见文件头）。 */
private val DarkOnSurface = Color(0xFFF2F2F2)

/** 深色：次级文字（仍超过 WCAG AA 的 4.5:1；具体对比度见 `DarkPaletteTest`）。 */
private val DarkOnVariant = Color(0xFF8A8F99)

/** 深色：中性填充（开关轨道 / 分段控件），与 [PureBlackNeutralContainer] 同档。 */
private val DarkNeutralContainer = PureBlackNeutralContainer


/**
 * CUFiles 浅色配色。
 *
 * 未列出的槽位（error / disabled / slider / windowDimming…）沿用 Miuix 官方默认值 ——
 * 它们本来就跟 MIUI 对齐，重写只会引入无谓偏差。
 */
internal fun cuFilesLightColorScheme(): Colors = lightColorScheme(
    primary = LightPrimary,
    onPrimary = Color.White,
    primaryVariant = LightPrimary,
    onPrimaryVariant = Color(0xFFAECDFF),
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightOnPrimaryContainer,
    secondary = Color(0xFFE8EAED),
    onSecondary = Color.White,
    secondaryVariant = LightNeutralContainer,
    onSecondaryVariant = Color(0xFF303030),
    secondaryContainer = LightNeutralContainer,
    onSecondaryContainer = Color(0xFFA9A9A9),
    secondaryContainerVariant = LightNeutralContainer,
    onSecondaryContainerVariant = Color(0xFFA8A8A8),
    tertiaryContainer = LightPrimaryContainer,
    onTertiaryContainer = LightPrimary,
    tertiaryContainerVariant = LightPrimaryContainer,
    background = LightBackground,
    onBackground = LightOnSurface,
    onBackgroundVariant = LightOnVariant,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    surfaceContainer = LightSurfaceContainer,
    onSurfaceContainer = LightOnSurface,
    onSurfaceContainerVariant = LightOnVariant,
    surfaceContainerHigh = LightSurfaceHigh,
    onSurfaceContainerHigh = LightOnVariant,
    surfaceContainerHighest = LightSurfaceHigh,
    onSurfaceContainerHighest = LightOnSurface,
    outline = LightOutline,
    dividerLine = LightDivider,
)

/**
 * CUFiles 深色配色 —— **页面底就是纯黑 `#000000`**（0.1.21 用户第 ③ 条）。
 *
 * ## 这个函数现在**没有参数**
 *
 * 1.3.0~1.7.2 它是 `cuFilesDarkColorScheme(pureBlack: Boolean = false)`：
 * `pureBlack = true` 时换进 [PureBlackBackground] 一系，`false` 时用 `#0F0F10` 一系。
 * 那个布尔值就是「使用纯黑背景」开关的落点。**0.1.21 用户第 ③ 条把这个开关取消了**
 * （「取消使用纯黑背景配置，深色直接用纯黑就行」），于是：
 *
 * - 参数删掉 —— 留着它只会让人以为"还有两种深色可选"；
 * - 原来那套非纯黑深色（`#0F0F10` / `#141415` / `#171718` / `#1E1E1F` / `#262628` /
 *   `#2C2C2E` / `#353538`）**整组删掉** —— 没有任何代码路径能再到达它们；
 * - 唯一留下的深色表 = 1.7.0 那套纯黑令牌（页面真黑、卡片抬起一档、
 *   逐档严格递增 —— 约束见 `theme/DarkPaletteTest`，见文件头「层级怎么保」）。
 *
 * 这样"深色到底是不是纯黑"在**类型层面**就不可能搞错：调用方没有开关可传。
 *
 * 与浅色配色同一套层级关系（页面 < 条状容器 < 卡片 < 输入框），只是基准从"灰"
 * 换成"黑"。不会出现 Miuix 默认 `surface = Black` 那种「三块黑夹一块灰」的割裂 ——
 * 这里的每一档都在同一段近黑区里、按严格递增的台阶排好
 * （台阶是否仍严格递增由 `theme/DarkPaletteTest` 执行；**具体台阶值不在注释里写**）。
 */
internal fun cuFilesDarkColorScheme(): Colors = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = Color.White,
    primaryVariant = DarkPrimary,
    onPrimaryVariant = Color(0xFF9CC4FF),
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnPrimaryContainer,
    // ── 中性填充（5 个槽位）───────────────────────────────────────────────
    //
    // `secondary` / `secondaryVariant` / `secondaryContainer` /
    // `secondaryContainerVariant` / `tertiaryContainerVariant` 在 1.5.0 是
    // 四档互相贴近的灰；深色底压到真黑之后它们**统一到同一条"中性填充"** ——
    // 它们语义上本来就是同一条，只是 Miuix 把它拆成几个槽位。
    //
    // ⚠️ 这里**不复述具体色号**（0.1.21 教训：注释里的十六进制会漂移，而注释不会被执行，
    // 下一个人会照着错的注释算）。真值源只有一个：`PureBlackNeutralContainer`
    // 的定义处，以及 `theme/DarkPaletteTest` 里那条 luminance 不变量。
    //
    // ⚠️ `secondary`（0.1.21 修正）：它**曾经是唯一漏网的一个**，留着旧的 `#2E2F33`
    // ——比卡片还亮 2.06 倍。`javap -c` 确认 miuix 的 `SwitchDefaults` / `CheckboxDefaults`
    // 真的会读 `Colors.getSecondary()`（开关未选中轨道、复选框未选中态），
    // 所以那个亮度在深色下会以"比卡片还亮的灰块"显形。
    // **为什么对齐到 `DarkNeutralContainer` 而不是保留 `DarkSecondary`**：
    // 因为本槽位是**中性填充**语义，不是品牌色 —— 品牌色在 `primary` 那一组
    // （`DarkPrimary` / `DarkPrimaryContainer`）。中性填充就该与另外四个槽位同值。
    // `DarkSecondary` 常量已随之删除（不可能再有第二个值）。
    secondary = DarkNeutralContainer,
    onSecondary = Color.White,
    secondaryVariant = DarkNeutralContainer,
    onSecondaryVariant = Color(0xFFD9D9D9),
    secondaryContainer = DarkNeutralContainer,
    onSecondaryContainer = Color(0xFF8A8A8A),
    secondaryContainerVariant = DarkNeutralContainer,
    onSecondaryContainerVariant = Color(0xFF959595),
    tertiaryContainer = DarkPrimaryContainer,
    onTertiaryContainer = Color(0xFF6FA5FF),
    tertiaryContainerVariant = DarkNeutralContainer,
    // ── 页面底 / 条状容器：真黑 ──────────────────────────────────────────
    background = PureBlackBackground,
    onBackground = Color(0xFFE9E9E9),
    onBackgroundVariant = DarkOnVariant,
    surface = PureBlackSurface,
    onSurface = DarkOnSurface,
    // 非激活栏：两栏场景下"哪一栏是激活的"的唯一线索（夹在页面与卡片之间，
    // 由 DarkPaletteTest 的 `the inactive pane sits between the page and the card` 守）。
    surfaceVariant = PureBlackSurfaceVariant,
    // 卡片：**不能也是纯黑**，否则卡片会"消失"（下限由 DarkPaletteTest 守）。见文件头。
    surfaceContainer = PureBlackSurfaceContainer,
    onSurfaceContainer = DarkOnSurface,
    onSurfaceContainerVariant = Color(0xFF9A9A9A),
    surfaceContainerHigh = PureBlackSurfaceHigh,
    onSurfaceContainerHigh = Color(0xFF9A9A9A),
    surfaceContainerHighest = PureBlackSurfaceHigh,
    onSurfaceContainerHighest = Color(0xFFE9E9E9),
    outline = PureBlackOutline,
    dividerLine = PureBlackDivider,
)


/**
 * 顶栏面包屑配色。
 *
 * ## 1.1.0：当前段**不再是蓝色**（用户第 ④ 条「顶栏主色调改白」）
 *
 * 用户要的是"顶栏的主色调是白的（而不是蓝的）"。浅色主题下顶栏本来就是
 * 顶栏底本来就是浅色配色的 `surface`（近白），所以这句话不可能是"把顶栏刷白"——它说的是
 * **顶栏里的强调色不要再是品牌蓝**。
 *
 * 于是这条唯一带蓝的地方（当前段面包屑）改成**前景色**：
 * - 浅色：`onSurface`（近黑）压在顶栏底上
 * - 深色：`onSurface`（近白）压在顶栏底上
 *
 * 深色下这一档就是用户嘴上说的"白色"；浅色下必须是近黑，否则白字白底不可见
 * （这也是**不能写 `Color.White`** 的原因：那个常量在浅色主题下等于把面包屑抹掉）。
 * 强调不再靠色相，而是靠**字重 + 与次级文字的明度差**：
 * 当前段 `onSurface` 100%，其余段 `onSurface@72%`，静帧就能分出"我在这一层"。
 *
 * ## F-05：两条胶囊打架（历史结论仍然有效）
 *
 * 上一版给**每一段**都铺了胶囊底：当前段铺淡蓝底 + 蓝字、其余段铺浅灰底 + 灰字。
 * 两种底色都在说"我是个按钮"，而当前段像输入框高亮、非当前段像被禁用 —— 用户分不清
 * 「哪一段是当前位置」和「哪一段能点」。
 *
 * ## 最终方案：两段都不要胶囊底，只靠文字色 + 字重
 *
 * 依据 Miuix `BreadcrumbBar.kt` 的实际实现：
 * 1. `fontWeight = if (highlighted) Medium else Normal` —— 当前段**本来就有字重强调**，
 *    胶囊是多余的第三层；
 * 2. `.background()` 与 `.clickable()` 是互相独立的 modifier 链，
 *    把底色换成 `Color.Transparent` **不影响热区、不影响 `Role.Button` 无障碍语义**；
 * 3. 去胶囊后对比度**反而更高**，因为文字直接坐落在顶栏底上，不必和一层浅蓝/深蓝互相稀释。
 *
 * 这也更接近 MIUI 的做法：面包屑只有**当前位置**用文字色（+字重）强调，其余是普通
 * 文字链接。
 *
 * ## 对比度（实测，见 docs/visual-pass/T4-CONTRAST-AND-BREADCRUMB.md）
 *
 * | 段 | 浅色 | 深色 |
 * |---|---|---|
 * | 当前段文字 | `onSurface` on 顶栏底 | `onSurface` on 顶栏底 |
 * | 非当前段文字 | `onSurface@72%` | `onSurface@72%` |
 *
 * 四种都远超 WCAG 正常文本线（4.5:1）。
 *
 * ⚠️ **具体数值已从本表移除**。这张表原先写死了
 * 「`onSurface` on `#1A1B1F` = 14.9:1」——
 * 而深色页面底改成纯黑之后 `#1A1B1F` **已经不是任何一个槽位的值**，
 * 数字看起来精确，实际在拿一个**不存在的颜色**做比较。
 * 这正是"注释复述数值必然漂移"最坏的一种：**看起来最可信的那一栏恰恰是错的**。
 * 现以令牌定义行为准。
 *
 * （顺带说明：那个 `14.9:1` 本身也算错了 —— 按 WCAG，
 * `#F2F2F2` on `#1A1B1F` 实算是 **15.37:1**。所以它同时犯了两个错：
 * **引用了一个不存在的颜色**，**且算错了这个颜色上的比值**。）
 *
 * ## 1.5.0（用户第 ⑧ 条）：未激活段**再浅一档**
 *
 * 用户原话：*「顶栏面包屑的未激活项字体颜色进一步浅化一点，减小之间的间距（更紧凑些）」*。
 *
 * `onSurface@72%` → **`onSurface@58%`**（一档，不是"调到几乎看不见"）。
 *
 * ⚠️ 原先这里有一张"每一档算出来是多少 : 1"的表 —— **已删除**：它把 `#141415`
 * 当作深色底来算（那个值现在已不存在），且具体比值会随底色调整改动。
 * **可执行的真值源是 `theme/CuFilesColorSchemes.kt` 的 alpha 常量本身**；
 * 需要核对对比度时请对**当前真实渲染**取样，不要引用注释。
 *
 * 为什么停在 58% 而不是更低（比如 45%）：
 * 1. **WCAG AA 底线**是 4.5:1；45% 在浅色下已经读不清
 *    （按 alpha 合成实算约 **3.07:1**，低于底线）；
 * 2. 面包屑的**每一段都是可点的**（`Role.Button`）。把可点文字压到近乎装饰，
 *    用户就读不出"这些还是链接" —— 那与 F-05 那轮"非当前段像禁用态"是同一个错误，
 *    只是方向相反。
 * 3. 58% 与当前段（100%）之间仍隔着一整个 42% 的明度差，层级一眼可辨。
 */
@Composable
fun cuFilesBreadcrumbBarColors(): BreadcrumbBarColors {
    // 判定深浅必须看**当前渲染的配色**，不能看 isSystemInDarkTheme()：
    // 配色引擎可以独立于系统主题选择深浅（CuFilesTheme 的 darkTheme 参数），
    // 系统栏图标那轮就踩过这个坑。
    val colors = MiuixTheme.colorScheme
    return BreadcrumbBarDefaults.breadcrumbBarColors(
        // 非当前段：中性正文色，读得出是"可点的路径文字"，而不是被禁用的灰。
        //
        // 1.5.0（用户第 ⑧ 条「未激活项字体颜色进一步浅化一点」）：72% → **58%**。
        // 目标档位 = 58%（推导见上；具体对比度请对真实渲染取样，不引用注释数字）。
        // `BreadcrumbBarColors` 只暴露 `Color`（不带 alpha 语义），所以这里必须
        // 用 `copy(alpha = …)` 而不是换一个更浅的令牌 —— 后者在纯黑模式下不存在。
        color = colors.onSurface.copy(alpha = 0.58f),
        // 当前段：**前景色本身**（深色下就是白）。1.1.0 起不再用品牌蓝，
        // 见上面的说明 —— 用户第 ④ 条「顶栏主色调改白」。
        highlightColor = colors.onSurface,
        // 分隔符：压到很淡，别和文字抢。
        //
        // 1.5.0（同一第 ⑧ 条）：未激活段浅了一档之后，分隔符若仍是原来的
        // `onSurfaceVariantActions` 就会**比文字还抢眼**（文字 58%、分隔符约 78%）。
        // 这里跟着降到 `onSurface@30%`，让"文字 > 分隔符"的层级重新成立；
        // 分隔符是纯装饰（没有语义、不可点），压到 30% 不影响可读性。
        separatorColor = colors.onSurface.copy(alpha = 0.30f),
        // 非当前段不要底色
        backgroundColor = Color.Transparent,
        // 当前段也不要底色 —— 强调交给文字色 + 组件自带的 Medium 字重
        highlightBackgroundColor = Color.Transparent,
    )
}
