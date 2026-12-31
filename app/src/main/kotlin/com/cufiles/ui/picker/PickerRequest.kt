package com.cufiles.ui.picker

import android.content.Intent
import com.cufiles.provider.DocumentMime
import com.cufiles.core.Paths

/**
 * **一次选择请求**：把 `Intent`（来自任何应用，**不可信**）翻译成界面需要的那几个事实。
 *
 * ============================================================================
 * ## 为什么这一层要独立且纯逻辑
 *
 * 选择器收到的是一个**别的应用**构造的 Intent。它有十几种合法形态
 * （`ACTION_OPEN_DOCUMENT` / `ACTION_GET_CONTENT` / `ACTION_OPEN_DOCUMENT_TREE` /
 * `ACTION_CREATE_DOCUMENT`，各自 `EXTRA_ALLOW_MULTIPLE` 与否，各自 `type` 不同），
 * 每一种组合对应的界面形态都不同（单栏列表 / 带复选框 / 只有目录 / 带"新建文件名"）。
 *
 * 把这套判定写成**纯函数** [of] 的好处：
 * - 单元测试能穷举所有组合（`PickerRequestTest`），不需要 Activity；
 * - Activity 那边只剩"按 [PickerRequest] 画界面、按结果 setResult"，
 *   不存在"哪条分支忘了处理多选"的可能。
 *
 * ============================================================================
 * ## 用户原话逐条对应到这里
 *
 * | 用户原话 | 落点 |
 * |---|---|
 * | 「顶栏显示**选择文件 / 选择文件夹**（根据实际选）」 | [title] / [mode] |
 * | 「**部分应用自己发出的选择用其他标题我会说明**」 | [customTitle] ← `EXTRA_TITLE` |
 * | 「注意大多数情况下是这样」 | [customTitle] 为 `null` 时用默认标题 |
 * | 「右上角显示对勾表示确认选择（**只在多选与文件夹选择时显示**）」 | [showsConfirm] |
 * | 「如果支持多选就在每个文件前面加复选框」 | [multiSelect] |
 * | 「**选择文件夹时不显示文件**」 | [mode] == [Mode.PICK_DIRECTORY] |
 *
 * ============================================================================
 * ## 「部分应用自己发出的选择用其他标题」怎么处理
 *
 * Android 的官方通道是 `Intent.EXTRA_TITLE`（API 19+，`ACTION_CREATE_DOCUMENT` /
 * `ACTION_OPEN_DOCUMENT` 都支持）。系统自己的 DocumentsUI 就是在标题栏显示它。
 * 所以：
 *
 * 1. **`EXTRA_TITLE` 非空 ⇒ 直接用它**，且**不做任何拼接**（不加"选择文件 ·"前缀、
 *    不加省略号）—— 用户明确说"部分应用用其他标题"，那个标题是**那个应用**的语言，
 *    我们只负责显示；
 * 2. `EXTRA_TITLE` 为空 ⇒ 用本工程的两条默认标题（见 [defaultTitle]）；
 * 3. 另有一条兜底：个别老应用不传 `EXTRA_TITLE` 而是传
 *    `DocumentsContract.EXTRA_PROMPT`（那是"提示语"，语义更接近副标题）。
 *    我们**不**把它当标题用（语义不同），但把它记进 [prompt] 以便将来做副标题。
 */
data class PickerRequest(
    /** 选择模式。 */
    val mode: Mode,
    /** 是否允许多选（`ACTION_OPEN_DOCUMENT` + `EXTRA_ALLOW_MULTIPLE`）。 */
    val multiSelect: Boolean,
    /**
     * 调用方指定的标题（`Intent.EXTRA_TITLE`）；`null` = 用默认标题。
     *
     * **优先于**一切默认值 —— 见类文档最后一段。
     */
    val customTitle: String?,
    /**
     * `type` 过滤：类型族（`image` 加通配）、具体类型、或通配
     * （[com.cufiles.provider.DocumentMime.MIME_WILDCARD]）；通配 / `null` = 不过滤。
     */
    val mimeFilter: String,
    /** 调用方给的提示语（`DocumentsContract.EXTRA_PROMPT`）；只做诊断，不显示。 */
    val prompt: String?,
    /** 起始目录的绝对路径；`null` = 用主存储根。 */
    val initialPath: String?,
) {

    /** 选择模式。 */
    enum class Mode {
        /** 选**文件**：列表显示文件与目录，点目录进去、点文件返回。 */
        PICK_FILE,

        /** 选**文件夹**：只显示目录（用户原话「选择文件夹时不显示文件」）。 */
        PICK_DIRECTORY,
    }

    /**
     * **右上对勾是否显示**。
     *
     * 用户原话：「右上角显示对勾表示确认选择（**只在多选与文件夹选择时显示**）」。
     *
     * | 模式 | 多选 | 显示对勾 | 为什么 |
     * |---|---|---|---|
     * | 选文件 | ❌ | **不显示** | 点文件就直接返回了，没有"待确认"的状态 |
     * | 选文件 | ✅ | 显示 | 用户勾了一堆，必须有地方"确认" |
     * | 选文件夹 | ❌ | 显示 | 对勾的含义是"选**当前所在目录**" |
     * | 选文件夹 | ✅ | 显示 | 同上（多选文件夹时它确认勾选的那些） |
     */
    val showsConfirm: Boolean
        get() = multiSelect || mode == Mode.PICK_DIRECTORY

    /** 点文件是否只切复选框（用户原话：「多选时点击文件也视作点击复选框」）。 */
    val rowClickTogglesCheckbox: Boolean
        get() = multiSelect

    /** 列表里是否显示文件（用户原话：「选择文件夹时不显示文件」）。 */
    val showsFiles: Boolean
        get() = mode == Mode.PICK_FILE

    /** 顶栏标题：`EXTRA_TITLE` 优先，否则默认。 */
    val title: String
        get() = customTitle ?: defaultTitle(mode, multiSelect)

    /** 副标题（标题下面的灰色小字）：**恒为当前路径**，见 [PickerPaths.displayPath]。 */
    val showsPathSubtitle: Boolean get() = true

    companion object {

        /** 「选择文件」 */
        const val DEFAULT_TITLE_FILE: String = "选择文件"

        /** 「选择文件（可多选）」 */
        const val DEFAULT_TITLE_FILES: String = "选择文件（可多选）"

        /** 「选择文件夹」 */
        const val DEFAULT_TITLE_DIRECTORY: String = "选择文件夹"

        /** 「选择文件夹（可多选）」 */
        const val DEFAULT_TITLE_DIRECTORIES: String = "选择文件夹（可多选）"

        /**
         * 默认标题。
         *
         * 多选时**加后缀**而不是换一个完全不同的句子：用户要的是"显示选择文件 / 选择文件夹"，
         * 而多选这件事必须让用户在点第一行之前就知道（否则他会以为点一下就走）。
         * 后缀是最短的那个能表达它的改动。
         *
         * ## 0.1.23（用户第 ⑩ 条）：为什么"选择文件夹（可多选）"不再可达
         *
         * 用户原话：
         *   「还有**文件夹不允许多选**，点击文件夹直接进入就行」
         *
         * [of] 现在在 `PICK_DIRECTORY` 下把 `multiSelect` 强制为 `false`
         * （见那里的整段说明），因此本函数的 `DIRECTORIES` 分支在**运行时不可达**。
         * 保留它（而不是删掉这条分支）有两个理由：
         * 1. 它是"组合矩阵"的完备表达 —— [defaultTitle] 对 `(PICK_DIRECTORY, true)`
         *    必须给出一个**有意义**的答案，否则将来放开这条限制时会得到一个空标题；
         * 2. 单测 `PickerRequestTest` 仍在直接调用它证明这条映射没坏。
         */
        fun defaultTitle(mode: Mode, multiSelect: Boolean): String = when {
            mode == Mode.PICK_DIRECTORY && multiSelect -> DEFAULT_TITLE_DIRECTORIES
            mode == Mode.PICK_DIRECTORY -> DEFAULT_TITLE_DIRECTORY
            multiSelect -> DEFAULT_TITLE_FILES
            else -> DEFAULT_TITLE_FILE
        }

        /**
         * 把一个 Intent 翻译成 [PickerRequest]。**永不抛异常、永不返回 null**。
         *
         * 判定顺序（每一条都有理由）：
         *
         * 1. **`ACTION_OPEN_DOCUMENT_TREE` ⇒ 选文件夹**。这是 SAF 里唯一
         *    "整棵目录树"的语义，`DocumentsUI` 也把它渲染成"使用此文件夹"。
         * 2. **`ACTION_CREATE_DOCUMENT` ⇒ 选文件**（保存目标）。它的多选无意义
         *    （一次只能存一个），因此 `multiSelect` 强制 `false`。
         * 3. **`ACTION_OPEN_DOCUMENT` / `ACTION_GET_CONTENT`** ⇒ 看 `type`：
         *    `type == MIME_TYPE_DIR`（`vnd.android.document/directory`）时是"选文件夹"
         *    （有些应用这么表达），否则选文件。
         * 4. 其余 action：按**选文件**处理（最保守 —— 至少不会返回一个目录 URI
         *    给一个想要文件的应用）。
         *
         * ## 0.1.23（用户第 ⑩ 条）：为什么选文件夹模式下**忽略** `EXTRA_ALLOW_MULTIPLE`
         *
         * 用户原话：
         *   「还有**文件夹不允许多选**，点击文件夹直接进入就行」
         *
         * 改前 `multi = allowMultiple && action != CREATE_DOCUMENT`：调用方在
         * `ACTION_OPEN_DOCUMENT_TREE` 上带 `EXTRA_ALLOW_MULTIPLE` 时，我们会进入
         * "多选文件夹"模式 —— 那是**语义上说不通**的一种组合：
         *
         * | 为什么说不通 | 具体后果 |
         * |---|---|
         * | SAF 的 tree URI **只表达一棵树**（`buildTreeDocumentUri` 一个 URI） | 多选出来的第二个路径无处可放：`PickerResult.encodeTree` 只接受第一个 |
         * | 用户点文件夹的意图是"进去看看" | 多选模式下点击变成"勾选"，**进不去** —— 正是用户说的"点击文件夹直接进入就行" |
         * | 顶栏对勾在文件夹模式下本来就是"选**当前**目录" | 若再叠一层"勾选的若干个"，同一个对勾有两种含义 |
         *
         * 所以这里把 `PICK_DIRECTORY` 从多选的允许集合里**剔除**。
         * 与 `PickerState.onRowClick` 的目录分支是**同一条裁定**的两半：这里不让它进
         * "多选模式"，那里保证"即使进了也仍然能进目录"。
         *
         * @param action `Intent.action`；`null` 时按选文件处理。
         * @param type `Intent.type`；`null` / 空串按通配（[DocumentMime.MIME_WILDCARD]）。
         * @param allowMultiple `EXTRA_ALLOW_MULTIPLE` 是否为 true。
         * @param extraTitle `EXTRA_TITLE`（可能为空串 ⇒ 当没有）。
         * @param prompt `EXTRA_PROMPT`（只做诊断）。
         * @param initialUriText 起始位置（`EXTRA_INITIAL_URI` 的字符串形式，可能为 null）。
         */
        fun of(
            action: String?,
            type: String?,
            allowMultiple: Boolean,
            extraTitle: String?,
            prompt: String? = null,
            initialUriText: String? = null,
        ): PickerRequest {
            val mode = modeOf(action, type)
            // 选文件夹 ⇒ 恒单选（见上面那段说明）。
            val multi = allowMultiple &&
                action != Intent.ACTION_CREATE_DOCUMENT &&
                mode != Mode.PICK_DIRECTORY
            return PickerRequest(
                mode = mode,
                multiSelect = multi,
                // ⚠️ 空串当"没有"：有些应用 `putExtra(EXTRA_TITLE, "")`，
                // 直接用它会让顶栏标题变成一个空行 —— 比用默认标题更糟。
                customTitle = extraTitle?.trim()?.takeIf { it.isNotEmpty() },
                mimeFilter = normalizeMime(type),
                prompt = prompt?.trim()?.takeIf { it.isNotEmpty() },
                initialPath = pathOf(initialUriText),
            )
        }

        /** Intent → 模式。见 [of] 的四条判定。 */
        fun modeOf(action: String?, type: String?): Mode = when (action) {
            Intent.ACTION_OPEN_DOCUMENT_TREE -> Mode.PICK_DIRECTORY
            Intent.ACTION_CREATE_DOCUMENT -> Mode.PICK_FILE
            else -> if (isDirectoryMime(type)) Mode.PICK_DIRECTORY else Mode.PICK_FILE
        }

        /** `type` 是否表达"文件夹"。 */
        fun isDirectoryMime(type: String?): Boolean =
            type?.trim() == "vnd.android.document/directory"

        /** `type` 规整：`null` / 空 / 空白 ⇒ 通配 [DocumentMime.MIME_WILDCARD]。 */
        fun normalizeMime(type: String?): String =
            type?.trim()?.takeIf { it.isNotEmpty() } ?: DocumentMime.MIME_WILDCARD

        /**
         * 起始位置的**路径**。
         *
         * `EXTRA_INITIAL_URI` 通常是 `content://` URI（来自 `DocumentsUI` 的"上次位置"）。
         * 我们没有能力把它解析成绝对路径（那需要 provider 的 documentId），
         * 而把一条 **无法理解的 URI** 当成路径用会让列表直接空掉。
         * 所以只在它**确实是绝对路径**（`file://` 或裸 `/…`）时才采用 —— 其余一律
         * 回落到 [DEFAULT_PATH]，那是"最可能正确"的答案。
         */
        fun pathOf(initialUriText: String?): String? {
            val raw = initialUriText?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val path = when {
                raw.startsWith("file://") -> raw.removePrefix("file://")
                raw.startsWith("/") -> raw
                else -> return null
            }
            val normalized = Paths.normalize(path)
            // 只接受共享存储内的路径：选择器的根是 storage，跳到 `/data` 也没意义。
            return normalized.takeIf { it.startsWith("/storage/") || it == Paths.PRIMARY_STORAGE }
        }

        /** 默认起始路径：主存储根。 */
        val DEFAULT_PATH: String = Paths.PRIMARY_STORAGE
    }
}
