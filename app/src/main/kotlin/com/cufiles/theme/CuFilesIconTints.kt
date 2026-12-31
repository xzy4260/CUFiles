package com.cufiles.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 列表条目图标的**类型色**（全应用唯一出现图标字面色值的地方）。
 *
 * ## 为什么要给图标上色，而不是统一用正文色
 *
 * MIUI / HyperOS 的文件管理列表里，图标是**有识别度的实体图形**：文件夹是暖金色，
 * 图片偏绿、音频偏橙、视频偏紫。一眼扫过去，类型靠颜色就能读出来 —— 这是"系统文件
 * 管理器"该有的样子。全部涂成同一种灰，会像配置文件或日志列表。
 *
 * ## 为什么不干脆全用品牌蓝
 *
 * 上一版就是"每行文件夹图标都是 #3482FF 的蓝"，配合蓝底激活槽与蓝色＋号，整屏蓝色，
 * 用户说的"廉价"很大程度来自这里。品牌蓝应当**稀缺**：只有选中态、主按钮、激活标记
 * 配得上它。类型图标走另一套低饱和的"内容色"，既有识别度又不跟品牌蓝抢注意力。
 *
 * ## 取值口径：WCAG 对比度是**实测**出来的，不是估的
 *
 * 上一版这里写着「保证对比度 > 3:1」，但从来没算过 —— 实际量出来暖金只有 2.17:1，
 * 七个类型里四个不达标。这是"注释与实现不符"的典型，已按实测重算。
 *
 * 约束不是"在白卡片上 ≥3:1"这么简单。图标真正会落到的底有 **四种**，
 * 而且非激活栏的内容还带 0.9 的 alpha（[com.cufiles.ui.browser.BrowserPane] 的
 * `contentAlpha`），会把图标整体"洗淡"到白底上：
 *
 * | 场景 | 底色 | 图标实际渲染 |
 * |---|---|---|
 * | 激活栏 | `#FFFFFF` | 原色（alpha 1.0） |
 * | 非激活栏 | `#F8F9FB` | 与原色 90% 混合 → 变浅 |
 * | 选中行（激活栏） | `#F1F6FF`（蓝胶囊 55%） | 原色 |
 * | 选中行（非激活栏） | `#EEF4FD` | 与原色 90% 混合 |
 *
 * 所以校验口径取**这四个场景里最差的那个**。若只按白底算，非激活栏里必然掉到 3 以下。
 * 深色模式反过来轻松达标（4.4–8.5:1），因为深底上的图标是抬亮的亮色版本。
 *
 * ## 压深如何不变成"脏色"
 * 压深只做**线性 RGB 空间的等比缩放**（等价于降 HSV 的明度、保色相与饱和度），
 * 不往颜色里掺白或掺黑。所以暖金压深后仍是 36° 的暖金（H 36→36），草绿仍是 147°，
 * 紫仍是 252° —— 色相一位都没动，只是暗了一档。
 *
 * 全部取值见 `docs/visual-pass/T4-CONTRAST-AND-BREADCRUMB.md` 的实测对比度表。
 */
object CuFilesIconTints {

    // ---------------- 浅色 ----------------

    /** 文件夹：暖金（MIUI 文件管理最经典的那抹金）。H=36°，实测最差 3.02:1。 */
    private val FolderLight = Color(0xFFAC7729)

    /** 图片：草绿（H=147°，实测最差 3.03:1）。 */
    private val ImageLight = Color(0xFF369260)

    /** 视频：紫（H=252°，实测最差 3.02:1）。 */
    private val VideoLight = Color(0xFF8674D1)

    /** 音频：珊瑚橙（H=12°，实测最差 3.02:1）。 */
    private val AudioLight = Color(0xFFC8674E)

    /** 文档：钢蓝（比品牌蓝更灰、更沉，不抢 accent。原值即达标，最差 3.05:1）。 */
    private val DocumentLight = Color(0xFF5183C4)

    /** 压缩包：冷灰（实测最差 3.02:1）。 */
    private val ArchiveLight = Color(0xFF788293)

    /** 其它未知类型：中性灰（实测最差 3.03:1）。 */
    private val GenericLight = Color(0xFF7B828C)

    // ---------------- 深色 ----------------

    // 深色下全部**原值即达标**（实测最差 4.42:1，见文档表格），无需调整。
    // 底是卡片 #232428、选中行 #202B3E（蓝胶囊 55%），两个都测过。
    private val FolderDark = Color(0xFFF2B45C)
    private val ImageDark = Color(0xFF57C08A)
    private val VideoDark = Color(0xFFA392EA)
    private val AudioDark = Color(0xFFF08F76)
    private val DocumentDark = Color(0xFF6E9EDB)
    private val ArchiveDark = Color(0xFF97A1B1)
    private val GenericDark = Color(0xFF8A9099)

    /**
     * 当前主题是否深色。
     *
     * 用背景亮度判定而不是跟随 `isSystemInDarkTheme()`：配色引擎可以独立于系统主题
     * 选择深浅（见 [CuFilesTheme] 的 `darkTheme` 参数），图标色必须跟着**实际渲染的**
     * 背景走，否则会出现"深色配色 + 浅色图标"。
     */
    @Composable
    private fun isDark(): Boolean = MiuixTheme.colorScheme.background.luminance() < 0.5f

    /** 文件夹图标色。 */
    @Composable
    fun folder(): Color = if (isDark()) FolderDark else FolderLight

    /** 图片图标色。 */
    @Composable
    fun image(): Color = if (isDark()) ImageDark else ImageLight

    /** 视频图标色。 */
    @Composable
    fun video(): Color = if (isDark()) VideoDark else VideoLight

    /** 音频图标色。 */
    @Composable
    fun audio(): Color = if (isDark()) AudioDark else AudioLight

    /** 文档图标色。 */
    @Composable
    fun document(): Color = if (isDark()) DocumentDark else DocumentLight

    /** 压缩包图标色。 */
    @Composable
    fun archive(): Color = if (isDark()) ArchiveDark else ArchiveLight

    /** 未知类型图标色。 */
    @Composable
    fun generic(): Color = if (isDark()) GenericDark else GenericLight
}
