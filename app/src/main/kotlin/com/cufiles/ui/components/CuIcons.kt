package com.cufiles.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cufiles.data.FileEntry
import com.cufiles.theme.CuFilesIconTints
import com.cufiles.theme.MiuixCapabilities
import com.cufiles.theme.MiuixCapability
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AccountsSync
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Pause
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.AddFolder
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Error1
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.MoveFile
import top.yukonga.miuix.kmp.icon.symbol.Undo
import top.yukonga.miuix.kmp.icon.symbol.Redo
import top.yukonga.miuix.kmp.icon.symbol.Replace
import top.yukonga.miuix.kmp.icon.symbol.JumpNext
import top.yukonga.miuix.kmp.icon.symbol.Save
import top.yukonga.miuix.kmp.icon.symbol.Cycle
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.FileDownloads
import top.yukonga.miuix.kmp.icon.symbol.Filter
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.Show
import top.yukonga.miuix.kmp.icon.symbol.CloudFill
import top.yukonga.miuix.kmp.icon.symbol.AddCircle
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.FolderFill
import top.yukonga.miuix.kmp.icon.symbol.Forward
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.Image
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.icon.symbol.Menu
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.MoreCircle
import top.yukonga.miuix.kmp.icon.symbol.Music1
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.PageUp
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.SelectAll
import top.yukonga.miuix.kmp.icon.symbol.Sidebar
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.icon.symbol.Sort2
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.icon.symbol.Video
import top.yukonga.miuix.kmp.icon.symbol.Contacts
import top.yukonga.miuix.kmp.icon.symbol.Translate
import top.yukonga.miuix.kmp.icon.symbol.Playlist
import top.yukonga.miuix.kmp.icon.symbol.ShortVideo
import top.yukonga.miuix.kmp.icon.symbol.Recording
import top.yukonga.miuix.kmp.icon.symbol.GeneratePdf
import top.yukonga.miuix.kmp.icon.symbol.Compress
import top.yukonga.miuix.kmp.icon.symbol.Album1
import top.yukonga.miuix.kmp.icon.symbol.Movie
import top.yukonga.miuix.kmp.icon.symbol.Link
import top.yukonga.miuix.kmp.icon.symbol.Email
import top.yukonga.miuix.kmp.icon.symbol.Install
import top.yukonga.miuix.kmp.icon.symbol.Key
import top.yukonga.miuix.kmp.icon.symbol.Book
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.icon.symbol.Slideshow
import top.yukonga.miuix.kmp.icon.symbol.ViewInDocumentViewer
import top.yukonga.miuix.kmp.icon.symbol.HtmlViewer
import top.yukonga.miuix.kmp.icon.symbol.Ppt
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.LocalContentColor

/**
 * 全应用统一的图标渲染入口。
 *
 * Miuix 的图标是 [VariableSymbol]（**不是** `ImageVector`）。两条渲染路径的 tint
 * 语义不同，很容易踩坑：
 * - `symbol.Symbol(...)` 的 `tint` 默认是 `Color.Unspecified`，此时会退到
 *   `symbol.defaultColor`，再退到 `Color.Black` —— 漏传会画成纯黑；
 * - `basic.Icon(painter = rememberSymbolPainter(...))` 的 `tint` 默认是
 *   `LocalContentColor.current`，天然跟随主题。
 *
 * 本组件统一走后者，并把 `tint` 的默认值显式写成 [LocalContentColor.current]，
 * 因此界面代码永远不需要（也不应该）自己传 tint。
 *
 * @param symbol 要绘制的 Miuix 符号。
 * @param contentDescription 无障碍描述；纯装饰性图标传 `null`。
 * @param modifier 施加在图标上的修饰符。
 * @param tint 着色，默认跟随当前内容的颜色。
 * @param weight 可变字重坐标（150–700），默认取符号自带字重。
 * @param size 图标边长，默认 24dp。
 * @param rotation 绕 Z 轴旋转角度，默认 0（用于「上一级」这类借用箭头图标的场景）。
 */
@Composable
fun CuIcon(
    symbol: VariableSymbol,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    weight: Float = symbol.defaultWeight,
    size: Dp = 24.dp,
    rotation: Float = 0f,
) {
    // 当前实现里 VARIABLE_SYMBOLS 恒为 true；保留能力闸门，未来裁剪版库无需改调用点。
    val resolvedWeight = if (MiuixCapabilities.supports(MiuixCapability.VARIABLE_SYMBOLS)) {
        weight
    } else {
        symbol.defaultWeight
    }
    val rotationModifier = if (rotation == 0f) {
        Modifier
    } else {
        Modifier.graphicsLayer { rotationZ = rotation }
    }
    Icon(
        painter = rememberSymbolPainter(symbol = symbol, weight = resolvedWeight, defaultSize = size),
        contentDescription = contentDescription,
        modifier = modifier
            .size(size)
            .then(rotationModifier),
        tint = tint,
    )
}

/**
 * 可变符号的**字重令牌**（1.6.1：用户「授权成功的对勾加粗」）。
 *
 * Miuix 的 [VariableSymbol] 不是位图，而是"可沿字重轴插值"的轮廓：
 * 每个符号自己带 `minWeight` / `defaultWeight` / `maxWeight`，[CuIcon] 的
 * `weight` 参数就是这条轴上的坐标。实测（`miuix-icons-symbol` 0.9.5-rc03 字节码）：
 *
 * ```
 * SymbolWeights.Min      = 150   Min      = 150   Light    = 250
 * SymbolWeights.Normal   = 305   Regular  = 330   Medium   = 430
 * SymbolWeights.Demibold = 500   Max      = 700
 * ```
 *
 * 且 `VariableSymbol` 的构造默认值是 `minWeight = Min`、`defaultWeight = Regular`、
 * `maxWeight = Max` —— 也就是说**默认画的是一条 330 的细线**，把 `weight` 抬到
 * 500 是同一符号的加粗插值（不是换图标、不是描边叠加），笔画端点与拐角仍然
 * 由原始轮廓决定，不会出现"描边式伪造加粗"那种糊边。
 *
 * 为什么收成令牌而不是在界面里写 `500f`：字重轴是**库的契约**，0.9.5-rc03 → 下一版
 * 可能重排刻度；散落的魔法数会让"加粗"在某次升级后悄悄变成"没变化"。
 */
object CuSymbolWeights {
    /** 库自带默认（Regular = 330）：正文级图标。 */
    val Regular: Float = SymbolWeights.Regular

    /**
     * 强调（Demibold = 500）：1.6.1 的"已授权对勾加粗"。
     *
     * 18dp 的对勾在 330 下只有 ~1.6px 笔画，实机（1080×2400 / 420dpi）上与旁边的
     * 锁图标、灰字几乎同重量，用户读不到"这一项成了"。500 在同一尺寸下笔画约
     * 2.4px —— 肉眼可辨的加粗，又不至于把勾画成实心块（700 在 18dp 下会糊）。
     *
     * ⚠️ 1.7.0 起**授权分组的勾不再用它**，改用 [CheckStrong]。这个令牌保留是因为
     * 它仍然是"通用强调"这一档语义（将来别处要一个比默认粗一档的图标时用它）。
     */
    val Emphasis: Float = SymbolWeights.Demibold

    /**
     * **已授权对勾专用**：1.7.0（用户第 ② 条「**勾勾进一步加粗**」）。
     *
     * ## 为什么不是 `SymbolWeights.Max`（700）
     *
     * 用户说的是"**进一步**加粗"，相对于上一轮的 500。字重轴刻度只有
     * `Light 250 / Normal 305 / Regular 330 / Medium 430 / Demibold 500 / Max 700`
     * 这几档，500 之上的下一档就是 700 —— **中间没有 600**。
     *
     * 18dp 的勾在 700 下笔画约 3.4px，而 18dp 的两条腿之间只有约 4px 空隙；
     * 实机对比（`docs/T1-BACK-ANIM-GRANT.md` §2.4 的 4× 放大图）里 700 的
     * 内角开始**糊在一起**，勾的形态退化成一个粗"∨"块。所以取 500 与 700 之间
     * 的**插值点 600** —— 变量符号的字重轴是连续插值，不要求落在命名刻度上
     * （`CuIcon` 的 `weight` 是 `Float`，`rememberSymbolPainter` 直接吃）。
     *
     * ## 为什么用 `Demibold + 100` 而不是写字面量 600f
     *
     * 与 [Emphasis] 同一个理由：字重轴是**库的契约**，0.9.5-rc03 → 下一版可能重排
     * 刻度。写成"比 Demibold 高一档"是相对语义，刻度搬家时仍然正确；写 600f 会在
     * 某次升级后悄悄变成"比 Demibold 还细"。
     */
    val CheckStrong: Float = (SymbolWeights.Demibold + 100f)
        .coerceAtMost(SymbolWeights.Max)
}

/**
 * 把 [com.cufiles.theme.MiuixCapabilities] 的读取收在一处的极薄间接层已被移除：
 * 能力判断与版本闸门只有 `theme/MiuixCapabilities` 一处真值源。
 */

/**
 * 0.1.78：按扩展名 / MIME 识别文件类型，覆盖 300+ 常见扩展名（见 [FileTypeCatalog]）。
 *
 * 图标与颜色都由同一个 [fileKind] 决定，不会出现「图标是文档、颜色是压缩包」的错位。
 * 目录固定用实心文件夹；文件按大类细分到不同 Miuix 符号，未知类型回退通用文件图标。
 */
fun fileTypeSymbol(entry: FileEntry): VariableSymbol = when (fileKind(entry)) {
    FileKind.DIRECTORY -> MiuixIcons.Symbol.FolderFill
    FileKind.IMAGE -> MiuixIcons.Symbol.Image
    FileKind.VIDEO -> MiuixIcons.Symbol.Video
    FileKind.AUDIO -> MiuixIcons.Symbol.Music1
    FileKind.DOCUMENT -> MiuixIcons.Symbol.Document
    FileKind.PRESENTATION -> MiuixIcons.Symbol.Ppt
    FileKind.WEB -> MiuixIcons.Symbol.HtmlViewer
    FileKind.CODE -> MiuixIcons.Symbol.HtmlViewer
    FileKind.ARCHIVE -> MiuixIcons.Symbol.Compress
    FileKind.PACKAGE -> MiuixIcons.Symbol.FileDownloads
    FileKind.EBOOK -> MiuixIcons.Symbol.Book
    FileKind.KEY -> MiuixIcons.Symbol.Key
    FileKind.SUBTITLE -> MiuixIcons.Symbol.Translate
    FileKind.PLAYLIST -> MiuixIcons.Symbol.Playlist
    FileKind.EMAIL -> MiuixIcons.Symbol.Email
    FileKind.CONTACTS -> MiuixIcons.Symbol.Contacts
    FileKind.LINK -> MiuixIcons.Symbol.Link
    FileKind.FONT -> MiuixIcons.Symbol.Document
    FileKind.DATABASE -> MiuixIcons.Symbol.Notes
    FileKind.UNKNOWN -> MiuixIcons.Symbol.File
}

/**
 * 条目图标应有的**颜色**，与 [fileTypeSymbol] 一一对应。
 *
 * 早期这里是 `if (entry.isDirectory) colors.primary else colors.onSurfaceVariantActions`
 * —— 每行文件夹都涂品牌蓝，整屏蓝压过了正文，用户说的"廉价"有它一份。现在改成
 * **按类型的实体色**（见 [com.cufiles.theme.CuFilesIconTints]）：文件夹暖金、图片绿、
 * 视频紫……颜色用来表达类型而不是表达品牌，品牌蓝只留给选中态与主按钮。
 *
 * 全部取值集中在 `theme/CuFilesIconTints.kt`，本函数只做「类型 → 语义色」的映射；
 * UI 层因此不需要（也不允许）写任何字面色值。
 */
@Composable
fun fileTypeTint(entry: FileEntry): Color {
    val tints = CuFilesIconTints
    return when (fileKind(entry)) {
        FileKind.DIRECTORY -> tints.folder()
        FileKind.IMAGE -> tints.image()
        FileKind.VIDEO -> tints.video()
        FileKind.AUDIO -> tints.audio()
        FileKind.DOCUMENT, FileKind.PRESENTATION, FileKind.WEB, FileKind.CODE,
        FileKind.EBOOK, FileKind.DATABASE, FileKind.SUBTITLE -> tints.document()
        FileKind.ARCHIVE -> tints.archive()
        // 0.1.79：Android 机器人用 Android 绿（image 档）；其它包装盒用 archive 档。
        FileKind.PACKAGE -> if (entry.extension in AndroidPackageExtensions) tints.image() else tints.archive()
        FileKind.KEY, FileKind.FONT, FileKind.EMAIL, FileKind.CONTACTS, FileKind.LINK,
        FileKind.PLAYLIST, FileKind.UNKNOWN -> tints.generic()
    }
}

/**
 * 图标名称的集中声明，避免各界面散落 import 与拼写错误。
 *
 * Miuix 0.9.5-rc03 里**没有** `Pen` / `Checkmark` / `ArrowUp` / `Sync` 这些名字，
 * 对应的语义映射为：笔 → [Edit]，勾 → [Ok]，上一级 → [PageUp]（或旋转后的
 * [upRotation] + [chevronBackward]），同步 → [Cycle] / [syncAlt]。
 */
object CuSymbols {
    // ---------------- 顶栏 / 侧栏 ----------------
    val sidebar: VariableSymbol = MiuixIcons.Symbol.Sidebar
    val menu: VariableSymbol = MiuixIcons.Symbol.Menu
    /**
     * 「更多操作」：Miuix 的 `More` 是组件**原生纵向三点**（⋮），直接原样使用。
     *
     * 不要用 [moreCircle]（圆圈包三点）：底栏/顶栏已经在圆形按钮里，再套一个圆圈
     * 会变成"圈中圈"；也不要退回 [tune]，它在 MIUI 语义里是"调节/设置"。
     *
     * 也**不要**再给它加 90° 旋转掰成横向三点（…）：纵向三点才是 MIUI 系统应用里
     * 「还有更多」的形态，转出来的横向点距离会被拉长、笔画发虚。历史封装的
     * `moreRotation` 常量已随这次修正删除。
     */
    val more: VariableSymbol = MiuixIcons.Symbol.More

    /** 「更多（圆形）」：仅用于没有容器底色的裸图标场景。 */
    val moreCircle: VariableSymbol = MiuixIcons.Symbol.MoreCircle

    /**
     * 「调节/设置」类图标。
     *
     * 顶栏右上角**已不用**它（用户要求三点，见 [more]）；保留成员是因为它仍是
     * Miuix 里"调节"语义的唯一映射，后续设置页还会用到。
     */
    val tune: VariableSymbol = MiuixIcons.Symbol.Tune
    val info: VariableSymbol = MiuixIcons.Symbol.Info

    // ---------------- 通用动作 ----------------
    /** 「笔」：Miuix 没有 Pen，用 Edit。 */
    val pencil: VariableSymbol = MiuixIcons.Symbol.Edit

    /** 「勾」：Miuix 没有 Checkmark，用 Ok。 */
    val check: VariableSymbol = MiuixIcons.Symbol.Ok

    /**
     * 「叉」：用于取消 / 清除。
     *
     * ## ⚠️ 它表达的是「**被主动停止**」，不是「出错了」
     *
     * 0.1.42 t1 起本仓有了一枚专门的失败图标 [statusError]（`Error1`）。
     * 两者**不可互换**：用户自己取消 ⇒ 他知道发生了什么、无需处理；
     * 传输失败 ⇒ 他不知道原因、需要重试。共用一张脸会让这两件事混淆。
     *
     * 所以：**用户主动取消 / 关闭 / 断开 ⇒ 用本枚**；**失败了 ⇒ 用 [statusError]**。
     */
    val cancel: VariableSymbol = MiuixIcons.Symbol.Close1

    /**
     * 「出错了」：**专用于「失败态」**（0.1.42 t1 新增；转发 Miuix 的 `Error1`，**不新建图形**）。
     *
     * ## 🔴 它和 [cancel] **不可互换** —— 这条是语义，不是风格
     *
     * ```text
     * cancel     = Miuix Close1  ⇒ "**被主动停止**"（用户点了取消、断开了连接）
     * statusError = Miuix Error1 ⇒ "**出错了**"（传输失败、能力被拒）
     * ```
     *
     * 两者都读作"没成"，但**后续动作完全相反**：
     * ```text
     * 用户自己取消 ⇒ 他知道发生了什么 ⇒ **无需处理**
     * 传输失败     ⇒ 他不知道为什么 ⇒ **需要重试 / 查看原因**
     * ```
     * ⇒ 若共用一张脸，用户无法分辨"我停的"还是"它坏了"，
     *   而这两件事该做的事不同 ⇒ **这是语义混淆，不只是不好看**。
     *
     * ## 唯一消费者
     *
     * `CuTaskStatusBar` 的**三档结果态**（`TaskResultPhase.Failed`）。见那里
     * `taskResultPhaseOf` 的 KDoc：映射自数据层 `FinishedKind.FAILED`。
     *
     * ## ⚠️ 为什么叫 `statusError` 而不是 `error`
     *
     * 库里 `Error1` / `Error2` 两枚都在，直接叫 `error` 会让人以为"还有 error2 没进来"。
     * 选 `Error1`（描边圆 + 感叹号）的理由：它在 **14dp** 下仍能认出"!"；
     * `Error2`（纯感叹号）在 14dp 下容易被读成一条竖线。
     *
     * 名字里的 `status` 是**用途限定**：它服务的是"状态指示"（信息栏那 14dp），
     * 而不是通用错误提示。若将来别处要"操作失败了"的大图标，应重新按那处的尺寸选型，
     * **不要**顺手复用这枚。
     *
     * ## 出处（已核实，非自绘）
     *
     * ```text
     * 库：top.yukonga.miuix.kmp:miuix-icons-symbol:0.9.5-rc03
     * 类：top/yukonga/miuix/kmp/icon/symbol/Error1Kt.class（扩展属性 getError1(MiuixIcons.Symbol)）
     * ```
     * 本文件对它的作用只是**转发**（与 [copy] / [moveFile] / [undo] 等同一口径）。
     */
    val statusError: VariableSymbol = MiuixIcons.Symbol.Error1

    // ---------------- 拖放 / 长按悬窗动作（0.1.26 t15）----------------
    //
    // ⚠️ 这两个 val **只做转发**：指向 Miuix 既有符号，**不新建图形**。
    // 加进 `CuSymbols` 的理由与本文件其它成员一致 —— 集中声明，避免各界面
    // 散落 import 与拼写错误。
    //
    // ⚠️ 不要在这里"自己画一枚"：`VariableSymbol` 是库的轮廓，
    // 自造会得到第二个真值源（本轮已有一处同类教训）。

    /** 「复制」：Miuix 的 `Copy`（**转发，不新建图形**）。 */
    val copy: VariableSymbol = MiuixIcons.Symbol.Copy

    /** 「移动」：Miuix 的 `MoveFile`（**转发，不新建图形**）。 */
    val moveFile: VariableSymbol = MiuixIcons.Symbol.MoveFile

    // ── 编辑器动作（0.1.26 t15）：同样**只做转发** ──

    /** 「撤销」：Miuix 的 `Undo`。 */
    val undo: VariableSymbol = MiuixIcons.Symbol.Undo

    /** 「重做」：Miuix 的 `Redo`。 */
    val redo: VariableSymbol = MiuixIcons.Symbol.Redo

    /** 「替换」：Miuix 的 `Replace`。 */
    val replace: VariableSymbol = MiuixIcons.Symbol.Replace

    /** 「跳转」：Miuix 的 `JumpNext`。 */
    val jump: VariableSymbol = MiuixIcons.Symbol.JumpNext

    /** 「保存」：Miuix 的 `Save`。 */
    val save: VariableSymbol = MiuixIcons.Symbol.Save

    /** 「另存为」：Miuix 没有专用符号，复用 `Save`（**同一枚，不自造**）。 */
    val saveAs: VariableSymbol = MiuixIcons.Symbol.Save

    // ---------------- 小悬窗动作 ----------------
    val refresh: VariableSymbol = MiuixIcons.Symbol.Refresh
    val search: VariableSymbol = MiuixIcons.Symbol.Search
    val selectAll: VariableSymbol = MiuixIcons.Symbol.SelectAll
    val filter: VariableSymbol = MiuixIcons.Symbol.Filter
    val sort: VariableSymbol = MiuixIcons.Symbol.Sort1
    val sortAsc: VariableSymbol = MiuixIcons.Symbol.Sort1
    val sortDesc: VariableSymbol = MiuixIcons.Symbol.Sort2
    val newFolder: VariableSymbol = MiuixIcons.Symbol.AddFolder
    val newFile: VariableSymbol = MiuixIcons.Symbol.Add

    /** 「同步」：Miuix 没有 Sync，用 Cycle（备选 syncAlt = AccountsSync）。 */
    val sync: VariableSymbol = MiuixIcons.Symbol.Cycle
    val syncAlt: VariableSymbol = MiuixIcons.Symbol.AccountsSync

    // ---------------- 网络存储（1.5.0 第 10 条）----------------
    /** 「显示密码」：Miuix 的 Show（眼睛）。 */
    val eye: VariableSymbol = MiuixIcons.Symbol.Show

    /** 「隐藏密码」：Miuix 的 Hide（带斜杠的眼睛）。 */
    val eyeOff: VariableSymbol = MiuixIcons.Symbol.Hide

    /** 「网络存储」分组图标。 */
    val cloud: VariableSymbol = MiuixIcons.Symbol.CloudFill

    /** 「新增网络存储」的加号（与顶栏 / 底栏的 Add 区分：这个是圆形加号）。 */
    val addCircle: VariableSymbol = MiuixIcons.Symbol.AddCircle

    // ---------------- 底栏导航 ----------------
    val back: VariableSymbol = MiuixIcons.Symbol.ChevronBackward
    val forward: VariableSymbol = MiuixIcons.Symbol.ChevronForward
    val backFilled: VariableSymbol = MiuixIcons.Symbol.Back
    val forwardFilled: VariableSymbol = MiuixIcons.Symbol.Forward

    /** 「上一级」：Miuix 没有 ArrowUp / Up，用 PageUp。 */
    val up: VariableSymbol = MiuixIcons.Symbol.PageUp
    val chevronBackward: VariableSymbol = MiuixIcons.Symbol.ChevronBackward
    val chevronForward: VariableSymbol = MiuixIcons.Symbol.ChevronForward

    /** 借用后退箭头旋转 90° 得到的「向上」人字形（视觉上比 PageUp 更轻）。 */
    val upChevron: VariableSymbol = MiuixIcons.Symbol.ChevronBackward

    /** [upChevron] 需要施加的旋转角度。 */
    const val upRotation: Float = 90f

    // ---------------- 条目类型 ----------------
    val folder: VariableSymbol = MiuixIcons.Symbol.Folder
    val folderFill: VariableSymbol = MiuixIcons.Symbol.FolderFill
    val file: VariableSymbol = MiuixIcons.Symbol.File
    val document: VariableSymbol = MiuixIcons.Symbol.Document
    val image: VariableSymbol = MiuixIcons.Symbol.Image
    val video: VariableSymbol = MiuixIcons.Symbol.Video
    val audio: VariableSymbol = MiuixIcons.Symbol.Music1
    val play: VariableSymbol = MiuixIcons.Symbol.Play
    val pause: VariableSymbol = MiuixIcons.Symbol.Pause
    val archive: VariableSymbol = MiuixIcons.Symbol.FileDownloads

    // ---------------- 列表 / 视图 ----------------
    val listView: VariableSymbol = MiuixIcons.Symbol.ListView
    val gridView: VariableSymbol = MiuixIcons.Symbol.GridView
    val lock: VariableSymbol = MiuixIcons.Symbol.Lock
}
