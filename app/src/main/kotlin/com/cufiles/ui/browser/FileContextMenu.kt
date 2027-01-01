package com.cufiles.ui.browser

import com.cufiles.core.Capability
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.data.FileEntry
import com.cufiles.data.PaneSideRef
import com.cufiles.ui.components.CuContextMenuItem
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.AddFolder
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.MoveFile
import top.yukonga.miuix.kmp.icon.symbol.Rename
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.symbol.VariableSymbol

/**
 * 文件操作菜单用到的图标（0.1.24 t5）。
 *
 * ## 为什么在**本文件**里声明，而不是加进 `ui/components/CuIcons.kt` 的 `CuSymbols`
 *
 * `CuSymbols` 是视觉成员的图标注册表（`ui/components/` 下的样式部分归 t4）。
 * 我只需要十个语义别名，加进去会造成两人同写一个文件；声明在消费方文件里
 * 既不动别人，也让"这些图标是为文件菜单选的"这件事留在原地。
 *
 * Miuix 里没有 `Pen` / `Trash` 这类名字，映射口径与 `CuSymbols` 一致：
 * 笔 → `Edit`、删除 → `Delete`、移动 → `MoveFile`。
 */
private object FileMenuSymbols {
    val file: VariableSymbol = MiuixIcons.Symbol.File
    val copy: VariableSymbol = MiuixIcons.Symbol.Copy
    val moveFile: VariableSymbol = MiuixIcons.Symbol.MoveFile
    val rename: VariableSymbol = MiuixIcons.Symbol.Rename
    val share: VariableSymbol = MiuixIcons.Symbol.Share
    val info: VariableSymbol = MiuixIcons.Symbol.Info
    val delete: VariableSymbol = MiuixIcons.Symbol.Delete
    val newFolder: VariableSymbol = MiuixIcons.Symbol.AddFolder
    val newFile: VariableSymbol = MiuixIcons.Symbol.Add
}

/**
 * 长按悬窗的**动作清单**（0.1.24 t5）—— 纯数据，不含 Compose、不含 I/O。
 *
 * ## 为什么动作清单要抽成纯函数（而不是直接在 Composable 里写一串 if）
 *
 * 用户对这份菜单有六条**可判定**的要求：
 *
 * | 用户要求 | 这条要求在这里变成 |
 * |---|---|
 * | 文件可打开、文件夹可进入 | `entry.isDirectory` 决定第一条是「进入」还是「打开」 |
 * | 两者都提供复制/移动/重命名/删除/复制路径/属性 | 与 `isDirectory` **无关**的那一组 |
 * | 菜单直接写「复制到右栏 / 移动到左栏」 | `targetPane.label` 直接进 `title` |
 * | 不能执行的动作**说明原因** | 不可用的项 `enabled = false` + `disabledReason` |
 * | 删除要确认 | `destructive = true` + 一组单独的危险分组 |
 * | 网络配置项不是远端文件夹 | 判据在 `data/FileOperationsLauncher.isRemoteFolderEntry`，不在菜单里猜 |
 *
 * 抽成 `object` 之后，六条要求全部变成 **JVM 单测可断言的字符串与布尔**
 * （`FileContextMenuTest`），不需要真机、不需要 Compose 测试框架。
 * 而"菜单里少了一项"这种缺陷，靠肉眼看截图是发现不了的。
 *
 * ## 线程
 *
 * 无 I/O：菜单展开时**不能**为了算能力去 stat / 联网。所有判据来自调用方
 * 已经拿到的 [FileEntry] 与已算好的 `capabilities`。
 */
object FileContextMenu {

    /**
     * 菜单动作的稳定 id（单测按它断言，**不是**按中文标题 —— 标题会改，id 不会）。
     */
    enum class Action(val id: String) {
        OPEN("open"),
        OPEN_WITH("open_with"),
        SHARE("share"),
        COPY_TO_OTHER_PANE("copy_to_other_pane"),
        MOVE_TO_OTHER_PANE("move_to_other_pane"),
        COMPRESS("compress"),
        RENAME("rename"),
        DELETE("delete"),
        COPY_PATH("copy_path"),
        PROPERTIES("properties"),
        NEW_FOLDER("new_folder"),
        NEW_FILE("new_file"),
        ;
    }

    /**
     * **能力 → (可点, 原因)** 的唯一判定形式（0.1.41 t1）。
     *
     * ## 为什么要有这个函数（用户第 1 条：删除"根本删不了"）
     *
     * 用户原话：
     *
     * > 「删除文件**一直显示判定是否可删除**，**根本删不了**，**不要判定，直接删**」
     *
     * 根因**不是**文案，而是这条判据把"**还不知道**"和"**已经知道不行**"
     * 折成了同一个 `enabled = false`：
     *
     * ```kotlin
     * enabled = deleteCapability?.allowed == true   // null ⇒ false   ← 缺陷
     * ```
     *
     * `caps` 由 `FileContextMenuHost.openForEntry` 用 `scope.launch` **异步**回填
     * （`capabilityOf` 是 `suspend`，长按那一刻要串行问 7 个动作 + 目标栏）。
     * 于是菜单弹出后的那一段窗口里 `caps` 是 `emptyMap()` ⇒ 每一项都 `null`
     * ⇒ 每一项都禁用，且挂着"正在判定是否可…"。
     *
     * ## 实测（0.1.41 t1，emulator-5556 / 0.1.40，隔离目录 `/sdcard/cufiles-t41/`）
     *
     * 不是"永不回填"，而是**慢到用户认为没回填**：
     *
     * | 场景 | 观测 |
     * |---|---|
     * | 冷启后长按 → 等 **10s** → 点「删除」 | dump 仍是 `正在判定是否可删除` |
     * | 冷启 + 长按 + 等 5s，重复 5 次 | **5/5** 出现判定文案 |
     * | 热态长按 | 1~2s 内回填成功（删除变红、点它**真**弹确认框、真删得掉） |
     *
     * 且**排除**了异常/死锁：同一条 `capabilityOf` 在「新建」路径上完全正常
     * （实测建出 `probe041` 目录）⇒ 能力模型没坏，只是那一刻的串行查询太慢。
     *
     * ## 判定口径：**`null` 与"已知道拒绝"必须分开**
     *
     * | 输入 | `enabled` | `disabledReason` | 为什么 |
     * |---|---|---|---|
     * | `null`（还没回填） | **`true`** | `""` | 用户要的是"直接删"。**不知道 ≠ 不许** |
     * | `allowed = true` | `true` | `""` | 正常可点 |
     * | `allowed = false` | `false` | `cap.userReason()` | **已经知道**不行 ⇒ 更早告知原因 |
     *
     * ⚠️ 第三行**不是**"先禁用"，而是"**更早告知**"：判据④（"不可删场景 ⇒
     * 点击后明确提示"）与"知道答案时禁用 + 写清原因"是同一件事的两种表达，
     * 后者让用户**不必**先点一次无效操作。真正要消灭的是**第一行**那个
     * "不知道却装作不许"的形态。
     *
     * ## 乐观 UI 为什么在这条链上安全（不是"先允许、失败再说"）
     *
     * `null` 放开后用户点了会走到：
     * ```
     * deleteConfirmed → FileOperationsLauncher.delete
     *   FileOperationsLauncher.kt:254-257
     *   val capability = repository.capabilityOf(location, FileAction.DELETE)
     *   if (!capability.allowed) return FileResult.fail(capability.toOperationError())
     * ```
     * 那条**二次判定带原因**（`Capability.toOperationError()` →
     * `IoFailure(CapabilityRefusal(userReason()))`），`deleteConfirmed` 再把它交给
     * `onMessage(...userMessage())` 显示成 Snackbar ⇒ **真的删不掉时会明说为什么**，
     * 不会假沉默、也不会假成功。
     *
     * ## 为什么必须是**一个函数**（而不是 5 处各写一遍）
     *
     * 本文件有 **5 处**同族判定（复制 / 移动 / 重命名 / 删除 / 新建）。
     * 它们曾经各自写着 `cap?.allowed == true` + `if (cap == null) "正在判定是否可…"`。
     * 各写一遍的后果是：改一处、留四处 ⇒ 用户下次碰到重命名再骂一轮。
     * 收敛成一个函数后，"口径"只有一处可改，而 5 个调用点**结构上不可能分叉**。
     *
     * @param cap 该动作的能力；`null` = **还没算出来**（不是"不行"）。
     * @return `first` = 是否可点；`second` = 不可点时的原因（可点时为 `""`）。
     */
    fun capabilityGate(cap: Capability?): Pair<Boolean, String> = when {
        // 还没回填 ⇒ **放开**（用户要"直接删"；真不行由执行层带原因拒绝）。
        cap == null -> true to ""
        cap.allowed -> true to ""
        // 已经知道不行 ⇒ 禁用 + 说清为什么（比"点了才失败"更早告知）。
        else -> false to cap.userReason()
    }

    /** 一个菜单项 + 它的可判定状态。 */
    data class Item(
        val action: Action,
        val title: String,
        val symbol: VariableSymbol,
        val destructive: Boolean = false,
        val enabled: Boolean = true,
        /** 不可用时**必须**给出原因（用户硬要求：不能默默拒绝）。 */
        val disabledReason: String = "",
    ) {
        /** 转成 t4 的容器模型。 */
        fun toContextMenuItem(onClick: () -> Unit): CuContextMenuItem = CuContextMenuItem(
            title = title,
            symbol = symbol,
            destructive = destructive,
            enabled = enabled,
            // ⚠️ 这一行曾经漏了，而它是**用户硬要求**的落点。
            //
            // 用户原话：「**不能执行的动作说明原因，不要给出假成功**」。
            // 本文件的 [forEntry] / [dangerousGroup] / [forDirectory] 一共算出
            // **7 处** `disabledReason`（"链接已失效（指向的目标不存在）"、
            // "这条网络存储处于只读模式…"、"这是存储的根目录…" 等），
            // 但转换到 `CuContextMenuItem` 时**全被丢掉** ⇒ 那些精心写的文案
            // **用户一个字都看不到**。
            //
            // 与 t4 那侧的缺陷（`CuContextMenuRow` 不读 `enabled`）正好构成一条
            // 完整的"假沉默"链：
            //   能力判定不支持 → 本文件算出原因 → **丢在这里** → 行不灰也能点
            //   → 点了 → launcher 再拒一次 → **原因从未显示** → 用户看到"点了没反应"
            // 两侧都补上之后，用户才会看到"复制到右栏（不可用：目标是只读位置）"。
            disabledReason = disabledReason,
            onClick = onClick,
        )
    }

    /**
     * 条目菜单（长按一个文件 / 文件夹）。
     *
     * @param entry 被长按的条目。
     * @param targetPane **另一栏**（菜单文案用它：`复制到右栏`）。
     * @param targetDirLabel 目标栏当前目录的显示名（用于副标题/提示，可为空）。
     * @param caps 该条目作为**源**已经算好的能力（由调用方用
     *   `FileRepository.capabilityOf` 求得；`null` = 还没算出来 ⇒ 保守按不可用处理）。
     * @param targetCaps 目标栏目录的写入能力（同上）。
     */
    fun forEntry(
        entry: FileEntry,
        targetPane: PaneSideRef,
        targetDirLabel: String = "",
        caps: Map<FileAction, Capability> = emptyMap(),
        targetCaps: Capability? = null,
        /** 压缩包内条目不提供修改操作。 */
        archiveEntryOnly: Boolean = false,
    ): List<Item> {
        // ── 0.1.71：长按文件夹菜单取消「进入」项 ───────────────────────────
        //
        // 用户原话：「长按文件夹菜单取消进入选项」。文件夹的「进入」本来就和
        // 单击文件夹重复；菜单从「复制到X栏」开始，文件仍保留「打开」。
        if (entry.isTreeRecord) return emptyList()
        val first = if (entry.isDirectory) {
            null
        } else {
            Item(
                action = Action.OPEN,
                title = "打开",
                symbol = FileMenuSymbols.file,
                // 失效链接不能"打开"（目标已不存在）。但**可以**删除/改名它 ——
                // 那两个动作作用于链接本身，是安全的（t2 §4.3）。
                enabled = !entry.linkBroken,
                disabledReason = if (entry.linkBroken) "链接已失效（指向的目标不存在）" else "",
            )
        }

        // ── 跨栏：文案直接写"复制到右栏 / 移动到左栏"（用户硬要求）──────────
        //
        // 用户原话：「菜单直接写"复制到右栏/移动到左栏"」「点击即执行，不弹目标
        // 选择器，不二次询问」。因此标题里**必须**带目标栏，否则用户不知道自己
        // 复制到哪去了 —— 而双栏的整个意义就是"另一栏就是我看到的那个目录"。
        // 源侧与目标侧各过一道 [capabilityGate]（**同一个判定形式**，见那个函数的 KDoc）。
        // 目标侧原本就已是"`null` 不拦"，这里只是把口径也收敛进来，让两侧原因的表达一致。
        val gates = transferGates(caps, targetCaps)
        val copyGate = gates.copy
        val moveGate = gates.move
        val targetGate = gates.target

        val copyItem = Item(
            action = Action.COPY_TO_OTHER_PANE,
            title = "复制到${targetPane.label}",
            symbol = FileMenuSymbols.copy,
            enabled = copyGate.first && targetGate.first,
            // 源侧的原因优先（"这个文件本身不能复制"比"目标只读"更靠近用户的操作起点）。
            disabledReason = if (!copyGate.first) copyGate.second else targetGate.second,
        )

        val properties = Item(Action.PROPERTIES, "属性", FileMenuSymbols.info)
        val openWith = Item(Action.OPEN_WITH, "使用其他应用打开", com.cufiles.ui.components.CuSymbols.gridView,
            enabled = !entry.linkBroken, disabledReason = if (entry.linkBroken) "链接目标已不存在" else "")
        val handoff = listOf(shareItem(listOf(entry)), openWith)
        if (archiveEntryOnly) return listOf(copyItem, properties) + handoff

        val moveItem = Item(
            action = Action.MOVE_TO_OTHER_PANE,
            title = "移动到${targetPane.label}",
            symbol = FileMenuSymbols.moveFile,
            enabled = moveGate.first && targetGate.first,
            disabledReason = if (!moveGate.first) moveGate.second else targetGate.second,
        )

        val renameGate = capabilityGate(caps[FileAction.RENAME])
        val renameItem = Item(
            action = Action.RENAME,
            title = "重命名",
            symbol = FileMenuSymbols.rename,
            enabled = renameGate.first,
            disabledReason = renameGate.second,
        )

        val copyPath = Item(Action.COPY_PATH, "复制路径", com.cufiles.ui.components.CuSymbols.document)
        if (entry.document != null) return listOfNotNull(first, copyItem, moveItem, renameItem, copyPath, properties) +
            if (entry.isDirectory) emptyList() else handoff
        return listOfNotNull(first, copyItem, moveItem, compressionItem(listOf(entry)), renameItem, copyPath, properties) + handoff
    }

    private fun shareItem(entries: List<FileEntry>): Item {
        val reason = when {
            entries.isEmpty() -> "请先选择文件"
            entries.any { it.linkBroken } -> "所选链接的目标已不存在"
            else -> ""
        }
        return Item(Action.SHARE, "分享", FileMenuSymbols.share, enabled = reason.isEmpty(), disabledReason = reason)
    }

    private fun compressionItem(entries: List<FileEntry>): Item {
        val local = entries.none { it.remote || it.isSymlink || it.virtualFallback }
        return Item(Action.COMPRESS, "压缩", com.cufiles.ui.components.CuSymbols.archive,
            enabled = local, disabledReason = if (local) "" else "请选择本地文件或文件夹")
    }

    /**
     * 0.1.83：多选模式长按多选栏弹出的面板（目前只有复制 / 移动 / 删除）。
     *
     * 三项能力由调用方按选中集合聚合后传入（任一选中项不可执行 ⇒ 该项禁用并给出原因）；
     * 标题与单条菜单完全一致（复制到右栏 / 移动到右栏）。
     */
    fun forSelection(
        selection: List<FileEntry>,
        targetPane: PaneSideRef,
        targetDirLabel: String = "",
        caps: Map<FileAction, Capability> = emptyMap(),
        targetCaps: Capability? = null,
    ): List<Item> {
        val gates = transferGates(caps, targetCaps)
        val copyGate = gates.copy
        val moveGate = gates.move
        val targetGate = gates.target
        if (selection.any { it.isTreeRecord }) return emptyList()
        val actions = listOf(
            Item(
                action = Action.COPY_TO_OTHER_PANE,
                title = "复制到${targetPane.label}",
                symbol = FileMenuSymbols.copy,
                enabled = copyGate.first && targetGate.first,
                disabledReason = if (!copyGate.first) copyGate.second else targetGate.second,
            ),
            Item(
                action = Action.MOVE_TO_OTHER_PANE,
                title = "移动到${targetPane.label}",
                symbol = FileMenuSymbols.moveFile,
                enabled = moveGate.first && targetGate.first,
                disabledReason = if (!moveGate.first) moveGate.second else targetGate.second,
            ),
        )
        if (selection.any { com.cufiles.core.ArchivePaths.isArchiveLocation(it.toLocation()) }) {
            return listOf(actions.first(), shareItem(selection), Item(Action.PROPERTIES, "属性", FileMenuSymbols.info))
        }
        if (selection.any { it.document != null }) return actions + listOfNotNull(shareItem(selection).takeUnless { selection.any(FileEntry::isDirectory) })
        return actions + listOf(shareItem(selection), compressionItem(selection))
    }

    /** 0.1.83：跨栏复制 / 移动的两侧能力闸门（单条与多选菜单共用同一口径）。 */
    private fun transferGates(
        caps: Map<FileAction, Capability>,
        targetCaps: Capability?,
    ): TransferGates = TransferGates(
        copy = capabilityGate(caps[FileAction.COPY]),
        move = capabilityGate(caps[FileAction.MOVE]),
        target = capabilityGate(targetCaps),
    )

    private class TransferGates(
        val copy: Pair<Boolean, String>,
        val move: Pair<Boolean, String>,
        val target: Pair<Boolean, String>,
    )

    /** 0.1.83：多选面板的危险分组（只有删除，能力由调用方聚合）。 */
    fun dangerousGroupForSelection(
        selection: List<FileEntry>,
        caps: Map<FileAction, Capability> = emptyMap(),
    ): List<Item> {
        if (selection.any { it.isTreeRecord }) return listOf(Item(Action.DELETE, "仅删除记录", FileMenuSymbols.delete, destructive = true))
        val deleteGate = deleteGate(caps)
        return listOf(
            Item(
                action = Action.DELETE,
                title = "删除",
                symbol = FileMenuSymbols.delete,
                destructive = true,
                enabled = deleteGate.first,
                disabledReason = deleteGate.second,
            ),
        )
    }

    /** 0.1.83：删除能力闸门（单条危险分组与多选面板共用同一口径）。 */
    private fun deleteGate(caps: Map<FileAction, Capability>): Pair<Boolean, String> =
        capabilityGate(caps[FileAction.DELETE])

    /**
     * 危险分组（与常用动作**物理分隔**，用户要求）。
     *
     * 单独一个函数而不是塞进 [forEntry] 的返回列表：分组是容器的结构，
     * 而"删除"的可判定性依赖能力表。两者分开后，`CuFileContextMenu(groups=…)`
     * 的调用点**不可能**漏掉分隔（它必须传两个 group 才画得出分隔线）。
     */
    fun dangerousGroup(
        entry: FileEntry,
        caps: Map<FileAction, Capability> = emptyMap(),
    ): List<Item> {
        if (entry.isTreeRecord) return listOf(Item(Action.DELETE, "仅删除记录", FileMenuSymbols.delete, destructive = true))
        // 用户第 1 条（原话）：「删除文件一直显示判定是否可删除，根本删不了，
        // **不要判定，直接删**」⇒ `caps` 还没回填时**必须可点**（见 [capabilityGate]）。
        val deleteGate = deleteGate(caps)
        return listOf(
            Item(
                action = Action.DELETE,
                title = "删除",
                symbol = FileMenuSymbols.delete,
                destructive = true,
                enabled = deleteGate.first,
                disabledReason = deleteGate.second,
            ),
        )
    }

    /**
     * 当前目录的菜单（长按空白处 / 底栏"新建"）。
     *
     * 用户要求「当前目录提供新建文件夹、新建空文件入口（**空目录里也能用**）」——
     * 因此这个函数**不看目录里有什么**，只看目录本身的写入能力。
     * 若写成"有内容才给新建"，空目录就永远建不了东西。
     *
     * @param dirCaps 当前目录的 `CREATE` 与 `WRITE_STREAM` 能力。
     */
    fun forDirectory(dirCaps: Map<FileAction, Capability> = emptyMap()): List<Item> {
        // 与 [dangerousGroup] / [forEntry] 同一口径（见 [capabilityGate]）：
        // `dirCaps` 未回填时"新建"**必须可点**，否则空目录里点新建像"没反应"。
        val createGate = capabilityGate(dirCaps[FileAction.CREATE])
        return listOf(
            Item(
                action = Action.NEW_FOLDER,
                title = "新建文件夹",
                symbol = FileMenuSymbols.newFolder,
                enabled = createGate.first,
                disabledReason = createGate.second,
            ),
            Item(
                action = Action.NEW_FILE,
                title = "新建空文件",
                symbol = FileMenuSymbols.newFile,
                enabled = createGate.first,
                disabledReason = createGate.second,
            ),
        )
    }

    /**
     * 删除确认框的文案（**破坏性操作必须确认**，用户第 ⑤ 条）。
     *
     * 单独一个纯函数是为了让"确认框说了什么"可被单测钉住 —— 一个只说
     * 「确定删除吗？」的确认框等于没有确认：用户不知道**删的是什么**、
     * 是不是**永久**、以及**为什么**这一步不可撤销。
     */
    fun deleteConfirmation(entry: FileEntry): DeleteConfirmation = DeleteConfirmation(
        title = "删除「${entry.name}」？",
        body = buildString {
            append(if (entry.isDirectory) "文件夹及其全部内容会被永久删除" else "该文件会被永久删除")
            append("，删除后无法恢复。")
            if (entry.isSymlink) {
                // t2 §4.3：删的是**链接本身**，不碰目标 —— 用户必须知道这一点，
                // 否则他可能以为"删链接 = 把那个大目录也删了"，从而不敢删。
                append("\n这是一个符号链接：只会删除链接本身，不会影响它指向的目标。")
            }
        },
        confirmLabel = "删除",
    )

    /** 删除确认框的三段文案。 */
    data class DeleteConfirmation(val title: String, val body: String, val confirmLabel: String)
}

/**
 * **「显示隐藏文件」这一项该不该出现**（0.1.24 t10）。
 *
 * ## 用户原话（逐字）
 *
 * > *「如果当前目录菜单有「显示隐藏文件」，**远端上下文不显示该项**；
 * > 全局设置中的原开关保留给本地使用。」*
 *
 * ⚠️ 注意是「**不显示**」，不是「置灰」。两者的区别是用户能感知的：
 * 置灰 = "这里有这个功能但你不能用"（会让人去找怎么才能用）；
 * 不出现 = "这里没有这个功能"（符合"远端永久显示隐藏文件"这个事实）。
 *
 * ## 为什么是一个**独立纯函数**，而不是写进 `BrowserTopBar`
 *
 * 这三条判据（本地/远端、激活栏、切换栏）都是**纯逻辑**，可以 JVM 单测；
 * 而真正渲染菜单的 `BrowserTopBar.kt` 属于 `navigation-engineer` 的领域
 * （它同时读 `BrowserState.activeSlot` / `filterSummary`，与状态机强耦合）。
 *
 * **⇒ 判据放这里（可测、无 UI 依赖），调用点由导航层一行接上：**
 * ```kotlin
 * // BrowserTopBar 的 items 构造里，FILTER 那项改用下面这个条件包一层
 * if (showHiddenItemVisible(state.current(state.activeSlot))) { DropdownItem(... 过滤 ...) }
 * ```
 * 这样"该不该出现"有测试，"出现在哪"由最熟那个文件的人决定。
 *
 * ## 判据只有一条，但它必须看**位置**而不是**仓库**
 *
 * 双栏可能一本地一远端。若用"仓库是不是远端"来判，会出现
 * **左栏（本地）没有这个开关 / 右栏（远端）却有** 的错配 —— 而且切换激活栏时不会变。
 * **⇒ 必须用"该栏当前目录是 `RemotePath` 吗"。**
 *
 * @param currentLocation 这一栏**当前正在浏览**的位置。
 * @return `true` = 显示该菜单项；`false` = 不出现。
 */
fun showHiddenItemVisible(currentLocation: FileLocation): Boolean =
    currentLocation !is FileLocation.RemotePath

/**
 * 复制路径的**脱敏**规则（用户第 ⑦ 条）。
 *
 * ## 用户要求逐字
 *
 * > *「复制路径：本地保留 `/sdcard` 等逻辑路径；远端不得夹带密码、密钥或签名参数」*
 *
 * 拆成两条**独立**的判据：
 *
 * 1. **本地用逻辑路径**：用户在面包屑里看到的是 `/sdcard/Download`，
 *    复制到的就该是那条 —— 而不是 `/storage/emulated/0/Download`。
 *    理由：用户复制路径是要**拿出去用**（贴给别的应用 / 发给别人），
 *    而 `/sdcard/...` 是 Android 上最通用、最短、可读的写法。
 *    物理路径既长又只在特定设备上成立。
 *
 * 2. **远端丢掉凭证**：`RemoteConfig.urlFor()` 本来就不含密码（见那里的注释），
 *    但它**会**带上 `scheme://host:port`，而某些协议（S3）的可分享 URL 里
 *    还会带 `X-Amz-Signature` / `X-Amz-Credential` / `token` 这类**签名查询参数**。
 *    一旦用户复制粘贴出去，那就是把访问权一起给了别人。
 *
 *   因此这里做一次**白名单式**清洗：只保留 `scheme://host:port/path`
 *   与 `user@`（用户名不是秘密，且它说明"用哪个账号连的"），
 *   **丢掉** query 与 fragment 的全部内容。
 *
 * ## 为什么用"丢整个 query"而不是"挑几个敏感键删掉"
 *
 * 因为签名参数的**名字**是协议相关且会变的（`X-Amz-Signature`、
 * `Signature`、`sas_token`、`X-Goog-Signature`…）。黑名单漏一个就是一次泄密，
 * 而白名单漏掉的那个只会让 URL 少一个可选参数。**方向必须选安全的那个。**
 */
object PathCopyText {

    /**
     * 本地逻辑路径（`/sdcard/...` 形态）。
     *
     * @param physicalPath 物理路径（`/storage/emulated/0/...`）。
     * @param preferLogical 是否换成逻辑写法（默认 `true` = 用户要求的行为）。
     */
    fun forLocal(physicalPath: String, preferLogical: Boolean = true): String {
        if (!preferLogical) return physicalPath
        // ⚠️ 只在**主共享存储**下做替换。`/storage/emulated/0` 之外的路径
        // （SD 卡 `/storage/ABCD-1234`、`/data/local/tmp`）**没有**逻辑别名，
        // 硬造一个 `/sdcard/...` 会得到一条指向别处的路径 —— 那是**错的信息**，
        // 比"路径长一点"糟得多。
        val primary = com.cufiles.core.Paths.PRIMARY_STORAGE
        val normalized = com.cufiles.core.Paths.normalize(physicalPath)
        val logicalRoot = "/sdcard"
        return when {
            normalized == primary -> logicalRoot
            normalized.startsWith("$primary/") -> logicalRoot + normalized.removePrefix(primary)
            else -> normalized
        }
    }

    /**
     * 远端可分享文本：`scheme://[user@]host:port/path`，**无 query、无 fragment**。
     *
     * @param url 已经由 `RemoteConfig.urlFor()` 拼好的展示 URL。
     * @return 清洗后的 URL；解析失败时**返回原文去掉 query/fragment 后的部分**
     *   （保守：宁可少个参数，也不泄露签名）。
     */
    fun forRemote(url: String): String {
        // 不用 `java.net.URI`：某些服务器的路径里有未编码的空格 / 中文，
        // `URI(String)` 会抛 `URISyntaxException` —— 那样"复制路径"就会变成一个
        // 崩掉的按钮。纯字符串处理更稳。
        val withoutFragment = url.substringBefore('#')
        val withoutQuery = withoutFragment.substringBefore('?')
        return withoutQuery.trimEnd('/')
    }

    /**
     * 这条文本是否**看起来**含凭证（单测 + 自检用）。
     *
     * 只认三类**强**信号，不做猜测：
     * - `://user:password@` 里的冒号（密码字段）；
     * - `?` 之后的签名类查询参数；
     * - `accessKey=` / `secretKey=` / `token=` 这类明文键。
     *
     * 它**不**用于生产路径的过滤（生产用 [forRemote] 的白名单），
     * 只用于单测断言"清洗后确实不含这些"，以及运行期的诊断日志。
     */
    fun looksLikeItLeaksCredentials(text: String): Boolean {
        val lowered = text.lowercase()
        val authority = text.substringAfter("://", "").substringBefore('/')
        if (authority.contains('@')) {
            val userInfo = authority.substringBefore('@')
            // `user:pass@` 形态 = 带密码。`user@` 不算泄露（用户名不是秘密）。
            if (userInfo.contains(':')) return true
        }
        if (text.contains('?')) return true
        return CREDENTIAL_KEYS.any { lowered.contains(it) }
    }

    private val CREDENTIAL_KEYS = listOf(
        "accesskey=",
        "secretkey=",
        "x-amz-signature",
        "x-amz-credential",
        "x-amz-security-token",
        "signature=",
        "sas_token",
        "bearer ",
    )
}

/** 位置 → 复制路径文本（本地走逻辑路径，远端走脱敏 URL）。 */
fun copyPathTextFor(
    location: FileLocation,
    remoteUrl: String?,
    preferLogicalForLocal: Boolean = true,
): String {
    val physical = when (location) {
        is FileLocation.LocalPath -> location.path
        is FileLocation.RemotePath -> null
        is FileLocation.SafUri -> null
    }
    if (physical != null) return PathCopyText.forLocal(physical, preferLogicalForLocal)
    if (remoteUrl != null) return PathCopyText.forRemote(remoteUrl)
    // SAF 位置：没有可分享的路径写法，退回 docId（它至少能定位）。
    return when (location) {
        is FileLocation.SafUri -> location.displayPath
        else -> ""
    }
}
