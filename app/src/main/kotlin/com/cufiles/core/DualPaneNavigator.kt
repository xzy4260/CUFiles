package com.cufiles.core

/**
 * 双栏浏览器中的槽位。
 */
enum class Slot {
    LEFT,
    RIGHT,
    ;

    /** 对侧槽位。 */
    val opposite: Slot
        get() = when (this) {
            LEFT -> RIGHT
            RIGHT -> LEFT
        }

    /** 用于界面展示的短标签（L / R）。 */
    val badge: String
        get() = when (this) {
            LEFT -> "L"
            RIGHT -> "R"
        }
}

/**
 * 单个槽位的导航历史：各自独立的 back 栈与 forward 栈。
 *
 * 语义与浏览器一致：
 * - [navigateTo]：当前位置压入 back 栈，前进栈被清空（新分支覆盖了未来）。
 * - [back]：当前位置压入 forward 栈，back 栈顶成为当前位置。
 * - [forward]：当前位置压入 back 栈，forward 栈顶成为当前位置。
 *
 * 两个栈的「栈顶」都是离当前最近的元素；[backEntries] / [forwardEntries] 以「从远到近」
 * 的顺序暴露快照，所以 `last()` 才是栈顶。
 */
class NavigationStack(initial: FileLocation) {

    private val backStack = ArrayDeque<FileLocation>()
    private val forwardStack = ArrayDeque<FileLocation>()

    /**
     * 与 [backStack] **逐项对齐**的逻辑路径（0.1.24 t3）。
     *
     * 见 [logical] 的说明 —— 这里必须与位置栈**同长同序**：回退 / 前进时两者一起搬，
     * 否则"回到上一页"会带着下一页的显示路径。
     */
    private val backLogicals = ArrayDeque<String?>()
    private val forwardLogicals = ArrayDeque<String?>()

    /** 当前位置。 */
    var current: FileLocation = initial
        private set

    /**
     * 当前位置**在界面上该显示的那条路径**；`null` = 与 [current] 的规范路径一致。
     *
     * ## 为什么需要第二份（0.1.24 t3 用户第 ③ 条）
     *
     * 用户原话：「从 `/sdcard` 进入，就显示 /sdcard 这条逻辑路径，不因它与内部存储
     * 指向同一位置而改名」。
     *
     * [current] **不能**承担这件事：它是 `FileLocation.LocalPath`，而
     * `LocalPath.of` 会用 `Paths.normalize` 把 `/sdcard` 展开成 `/storage/emulated/0`，
     * 并且**必须**继续这么做 —— 它的 `equals` 承担着「同一目录 ⇒ 一个相等实例」的契约
     * （同目录不重复入栈、按位置取列表内容、按位置找面包屑高亮段全靠它）。
     *
     * 所以逻辑路径是**只读的第二通道**：只给展示 / 面包屑 / 「上一级」用，不参与
     * 任何身份判断。身份（权限 / 防循环 / 同一文件 / I/O）一律走 [current] 的规范路径。
     *
     * @see com.cufiles.core.LogicalPath
     */
    var logical: String? = null
        private set

    /** 是否可以回退（back 栈非空）。 */
    val canBack: Boolean get() = backStack.isNotEmpty()

    /** 是否可以前进（forward 栈非空）。 */
    val canForward: Boolean get() = forwardStack.isNotEmpty()

    /** back 栈快照，顺序为**从远到近**（`last()` 是最近一次导航的来源）；用于调试与测试断言。 */
    val backEntries: List<FileLocation> get() = backStack.toList()

    /** forward 栈快照，顺序为**从远到近**（`last()` 是回退前的当前位置）；用于调试与测试断言。 */
    val forwardEntries: List<FileLocation> get() = forwardStack.toList()

    /** back 栈里各站的逻辑路径，与 [backEntries] 逐项对齐。 */
    val backLogicalEntries: List<String?> get() = backLogicals.toList()

    /** forward 栈里各站的逻辑路径，与 [forwardEntries] 逐项对齐。 */
    val forwardLogicalEntries: List<String?> get() = forwardLogicals.toList()

    /**
     * 导航到 [target]：进入子目录、面包屑跳转、路径栏提交、同步都走这里。
     *
     * 若 [target] 与当前位置相同则不做任何事（避免产生无意义的历史记录），
     * 否则当前路径入 back 栈并**清空 forward 栈**。
     *
     * @param logical 目标位置的**展示路径**（`null` = 与规范路径一致）。只有用户确实
     *   从别名进来 / 仍在别名子树里时才非 `null`，见 [com.cufiles.core.LogicalPath]。
     * @return 是否真的发生了导航。
     */
    fun navigateTo(target: FileLocation, logical: String? = null): Boolean {
        if (target == current) {
            // ── 0.1.24 t3：**同一目录、不同展示路径**也是一种变化（用户第 ③ 条）──
            //
            // 用户就停在「内部存储」（`/storage/emulated/0`）时，从侧栏点「/sdcard」——
            // 两者是同一个目录，按"同目录不重复入栈"的既有口径这里原本直接返回 `false`，
            // 于是 `BrowserState` 弹一句「已在当前目录」，**用户要的"/sdcard"一个字都没显示**。
            //
            // 修法：位置没变就**只改展示路径**，**不入历史**（这不是一次导航，是一次
            // 重新表述）。返回 `true`，让调用方照常刷新快照 —— 历史栈一个字节不动，
            // 因此用户按返回不会被这条"纯展示"动作多挡一次。
            if (this.logical != logical) {
                this.logical = logical
                return true
            }
            return false
        }
        backStack.addLast(current)
        backLogicals.addLast(this.logical)
        current = target
        this.logical = logical
        forwardStack.clear()
        forwardLogicals.clear()
        return true
    }

    /**
     * 回退一步。当前位置压入 forward 栈。
     *
     * @return 是否成功；back 栈为空时返回 `false` 且状态不变。
     */
    fun back(): Boolean {
        val target = backStack.removeLastOrNull() ?: return false
        val targetLogical = backLogicals.removeLastOrNull()
        forwardStack.addLast(current)
        forwardLogicals.addLast(logical)
        current = target
        logical = targetLogical
        return true
    }

    /**
     * 前进一步。当前位置压回 back 栈。
     *
     * @return 是否成功；forward 栈为空时返回 `false` 且状态不变。
     */
    fun forward(): Boolean {
        val target = forwardStack.removeLastOrNull() ?: return false
        val targetLogical = forwardLogicals.removeLastOrNull()
        backStack.addLast(current)
        backLogicals.addLast(logical)
        current = target
        logical = targetLogical
        return true
    }

    /** 把历史重置为只包含 [location]，两个栈都清空。 */
    fun reset(location: FileLocation) {
        backStack.clear()
        backLogicals.clear()
        forwardStack.clear()
        forwardLogicals.clear()
        current = location
        logical = null
    }

    /** 用一份完整快照恢复历史（配置变更 / 进程重建）。快照列表顺序为「从远到近」。 */
    fun restore(snapshot: NavigationSnapshot) {
        backStack.clear()
        backStack.addAll(snapshot.backEntries)
        backLogicals.clear()
        // 旧存档没有逻辑路径（长度可能为 0）⇒ 逐项补 null，长度与位置栈对齐。
        for (index in snapshot.backEntries.indices) {
            backLogicals.addLast(snapshot.backLogicals.getOrNull(index))
        }
        forwardStack.clear()
        forwardStack.addAll(snapshot.forwardEntries)
        forwardLogicals.clear()
        for (index in snapshot.forwardEntries.indices) {
            forwardLogicals.addLast(snapshot.forwardLogicals.getOrNull(index))
        }
        current = snapshot.current
        logical = snapshot.logical
    }

    /** 当前历史的不可变快照。 */
    fun snapshot(): NavigationSnapshot = NavigationSnapshot(
        current = current,
        backEntries = backEntries,
        forwardEntries = forwardEntries,
        logical = logical,
        backLogicals = backLogicalEntries,
        forwardLogicals = forwardLogicalEntries,
    )
}

/** [NavigationStack] 的不可变快照，用于保存 / 恢复与 Compose 观察。 */
data class NavigationSnapshot(
    val current: FileLocation,
    val backEntries: List<FileLocation> = emptyList(),
    val forwardEntries: List<FileLocation> = emptyList(),
    /**
     * 当前位置的**展示路径**（0.1.24 t3）；`null` = 与 [current] 的规范路径一致。
     *
     * 默认值让所有既有构造点（单测、恢复旧存档）**不需要改** —— 缺省即"没有逻辑路径"，
     * 展示退回规范路径，与 0.1.23 的行为逐位相同。
     */
    val logical: String? = null,
    /** 与 [backEntries] 逐项对齐的逻辑路径（缺省为空 = 全部按规范路径展示）。 */
    val backLogicals: List<String?> = emptyList(),
    /** 与 [forwardEntries] 逐项对齐的逻辑路径。 */
    val forwardLogicals: List<String?> = emptyList(),
) {
    val canBack: Boolean get() = backEntries.isNotEmpty()
    val canForward: Boolean get() = forwardEntries.isNotEmpty()
}

/**
 * 双栏导航状态机。
 *
 * 左右两个槽位各自拥有一个 [NavigationStack]，彼此完全隔离；所有写操作都以
 * 槽位为参数，永远不会触碰对侧槽位——唯一的跨槽写入口是 [syncFromActiveToOther]，
 * 而它也只写「非激活」的那一栏。
 *
 * 设计要点：
 * - [activePane] 只决定底栏操作目标与同步方向，不参与栈语义。
 * - 「返回上一级」与 back 不同：前者是一次**新导航**（入 back 栈、清 forward），
 *   后者是**遍历历史**（入 forward 栈）。
 */
class DualPaneNavigator(
    leftInitial: FileLocation,
    rightInitial: FileLocation,
    activePane: Slot = Slot.LEFT,
    /**
     * 网络存储的**浏览边界**（0.1.24 t8 用户第 ③ 条）。
     *
     * ## 默认值 = 不做任何边界判断 ⇒ **行为与改前逐位相同**
     *
     * `core/` 不依赖 `data/remote`（这是 `DualPaneNavigator` 可单测的前提），
     * 所以边界由调用方以一个**纯函数**注入。默认 [RemoteBoundary.UNBOUNDED] 让
     * **全部既有构造点（含所有既有单测）零改动、零行为变化** ——
     * 这是**结构保证**，不是靠测试保证。
     *
     * ## ⚠️ 但"默认值"也意味着：**忘了传 ⇒ 第四项静默失效**
     *
     * 所以 `BrowserState` 构造本类时**必须显式用命名参数传**（见那里的注释），
     * 并由 `RemoteBoundaryWiringGuardTest` 用源码级断言钉住"传了"。
     * 不传的后果不是崩溃，而是"远端根上仍能上一级、断开花落退化成按 path 比" ——
     * 那正是本次要修的缺陷，且**不会报错**。
     */
    private val remoteRootResolver: RemoteBoundary.RootResolver = RemoteBoundary.UNBOUNDED,
) {

    private val stacks: Map<Slot, NavigationStack> = mapOf(
        Slot.LEFT to NavigationStack(leftInitial),
        Slot.RIGHT to NavigationStack(rightInitial),
    )

    /** 当前被激活（接收底栏操作、作为同步源）的槽位。 */
    var activePane: Slot = activePane
        private set

    /** 指定槽位的导航栈。 */
    fun stack(slot: Slot): NavigationStack = stacks.getValue(slot)

    /** 指定槽位的当前位置。 */
    fun current(slot: Slot): FileLocation = stack(slot).current

    /** 指定槽位是否可回退。 */
    fun canBack(slot: Slot): Boolean = stack(slot).canBack

    /** 指定槽位是否可前进。 */
    fun canForward(slot: Slot): Boolean = stack(slot).canForward

    /** 切换激活槽位。 */
    fun setActivePane(slot: Slot) {
        activePane = slot
    }

    /** 切换激活槽位到对侧（界面上的「交换焦点」）。 */
    fun toggleActivePane() {
        activePane = activePane.opposite
    }

    /** 在指定槽位执行一次普通导航（进入目录 / 面包屑 / 路径提交）。 */
    fun navigateTo(slot: Slot, target: FileLocation): Boolean = stack(slot).navigateTo(target)

    /**
     * 带**逻辑路径**的导航（0.1.24 t3 用户第 ③ 条）。
     *
     * 与 [navigateTo] 的唯一差别是把"用户那条路径"一并记进栈。调用方（`BrowserState`）
     * 负责算出它 —— 判据见 [com.cufiles.core.LogicalPath.project]。
     *
     * @param logical 展示路径；`null` = 与 [target] 的规范路径一致。
     */
    fun navigateTo(slot: Slot, target: FileLocation, logical: String?): Boolean =
        stack(slot).navigateTo(target, logical)

    /** 便捷：导航到指定槽位当前目录下的子目录 [childName]。 */
    fun enterChild(slot: Slot, childName: String): Boolean {
        val target = childLocation(stack(slot).current, childName) ?: return false
        // 子目录沿用父目录的逻辑前缀（用户在 /sdcard 里点进 Download ⇒ /sdcard/Download）。
        val logical = stack(slot).logical?.let { prefix ->
            com.cufiles.core.LogicalPath.project(prefix, (target as? FileLocation.LocalPath)?.path ?: return@let null)
        }
        return stack(slot).navigateTo(target, logical)
    }

    /**
     * 返回上一级目录。与底栏「上箭头」完全同义：这是一次**新导航**，
     * 因此会入 back 栈并清空该槽 forward 栈。
     *
     * ## 0.1.24 t3：**「逻辑上一级」与「按浏览历史返回」是两件事**（用户第 ③ 条）
     *
     * 用户原话：「从 `/sdcard` 进入，就显示 /sdcard 这条逻辑路径」；验收例是
     * `/sdcard/Download → 上一级 → /sdcard → 上一级 → /`，**不得跳到 /storage/emulated**。
     *
     * 三者的分工（**不要混**）：
     *
     * | 动作 | 语义 | 走哪个 |
     * |---|---|---|
     * | 底栏 ↑ / 列表 `..` / 系统返回键 | **逻辑上一级**（用户那条路径的父目录） | [goUp]（本函数） |
     * | 底栏 ← | **按浏览历史返回** | [back] |
     * | 面包屑点某段 | 跳到该段（不截断显示） | `BrowserState.navigateFromBreadcrumb` |
     *
     * `back` **不能**拿来当"上一级"：用户从 `/sdcard/Download` 点面包屑进过 `/DCIM` 之后，
     * back 会回到 `/sdcard/Download`（历史），而用户按 ↑ 要的是 `/sdcard`（层级）。
     * 1.4.0 起返回键就是 [goUp] 的语义，本版只把它的**父目录口径**从规范路径换成逻辑路径。
     *
     * ## 为什么父目录按逻辑路径算
     *
     * 改前 `parentLocation` 用 `Paths.parentOrNull(location.path)`，而 `location.path`
     * 是**规范路径**（`/sdcard` 早已被 `LocalPath.of` 展开成 `/storage/emulated/0`），
     * 于是 `/sdcard` 的"上一级"算出 `/storage/emulated` —— 正是用户禁的那一下。
     *
     * 现在：有逻辑路径就按它的词法父目录（[LogicalPath.lexicalParentOrNull]），
     * 并把结果**再投影回逻辑前缀**（父目录自己就是 `/sdcard`，投影是幂等的）；
     * 没有逻辑路径（绝大多数路径）走分支与改前**逐字节相同**。
     *
     * 1.4.0 起只有**文件系统根 `/`** 才返回 `false`；非本地 / 非远程路径
     * （[FileLocation.SafUri]）仍然返回 `false`：SAF 文档树没有文件系统父级。
     */
    /**
     * **「上一级」的唯一判据**（0.1.24 t8 用户第 ③ 条）。
     *
     * ## 为什么必须只有这一个函数
     *
     * 用户要求：「`canGoUp` 与 `goUp` 用**同一条边界判断**（不许 UI 用一个、底层用另一个）」。
     *
     * 双真值源的后果是具体的：底栏 ↑ 亮着（`canGoUp` 说能），点下去却 `goUp` 拒绝
     * （或反过来：灰着却其实能退）—— 用户读成"点了没反应"或"按钮坏了"。
     *
     * 所以 [canGoUp] 与 [goUp] **都**只调本函数；两者都不自己算父级、不自己比边界。
     *
     * ## 返回什么
     *
     * | 值 | 含义 |
     * |---|---|
     * | `null` | **不能上一级**（已在远端根 / 已在 `/` / SAF 无父级） |
     * | 非 `null` | 上一级的目标位置（已按边界裁剪过） |
     *
     * ## 判定顺序（**先边界，再词法**）
     *
     * 1. **远端边界优先**：远程位置先问 [RemoteBoundary.parentOf] ——
     *    它在"到根"与"父级跨过根"两种情况下都返回 `null`。
     *    这一步**必须**在词法父级之前，否则远端根会先被算成服务端的 `/`。
     * 2. **逻辑路径**（t3 的 `/sdcard` 口径）：与真实位置一致时按逻辑路径的词法父级。
     * 3. **词法父级**（1.4.0 起的本地口径）：`/storage/emulated/0 → /storage/emulated → … → /`。
     *
     * ⚠️ 第 1 步对**本地路径恒不生效**（`RemoteBoundary` 的契约：非 `RemotePath ⇒ null`），
     * 所以 1.4.0「内部存储仍可上一级、不要置灰」这条**不可能**被本版打穿。
     */
    private fun upTarget(nav: NavigationStack): FileLocation? {
        val current = nav.current
        val logical = nav.logical

        // ── ⓪ 压缩包虚拟路径（0.1.81）──────────────────────────────────
        // 包内目录 ⇒ 包内上一级；压缩包根 ⇒ **关闭压缩包**回到压缩包所在目录。
        ArchivePaths.parse(current)?.let { ref ->
            return ArchivePaths.parentLocation(ref)
        }

        // ── ① 远端边界（用户第 ③ 条）────────────────────────────────────
        //
        // 只对远程位置生效；`RemoteBoundary.parentOf` 内部已处理"到根 ⇒ null"
        // 与"父级不得跨过根 ⇒ null"两条。返回的是**远程路径文本**，这里补回 channel
        // 与 configId（后者是 t8 新增的会话身份，丢了会让断开花落失去判据）。
        if (current is FileLocation.RemotePath) {
            val parentText = RemoteBoundary.parentOf(current, remoteRootResolver)
                ?: return null   // 到根 / 越界 ⇒ **到此为止**（不落到词法父级！）
            return FileLocation.RemotePath(current.channel, parentText, current.configId)
        }

        // ── ② 逻辑路径（t3 的 /sdcard 口径）──────────────────────────────
        if (logical != null && LogicalPath.sameTarget(logical, current)) {
            val logicalParent = LogicalPath.lexicalParentOrNull(logical)
            if (logicalParent != null) {
                val target = when (current) {
                    is FileLocation.LocalPath -> FileLocation.LocalPath.of(logicalParent)
                    // ⚠️ 0.1.24 t8：**带 configId**（会话身份）。
                    // 这处属于「逻辑父级」分支（判序里的 ②），远端通常走 ① 就返回了；
                    // 但若远端位置的 `logical` 非 null（见下方可达性分析），就会落到这里。
                    // 漏掉 ⇒ 按一次「上一级」后 configId 为 null ⇒ 断开花落不回落。
                    is FileLocation.RemotePath ->
                        FileLocation.RemotePath(current.channel, logicalParent, current.configId)
                    is FileLocation.SafUri -> null
                }
                if (target != null) return target
            }
        }

        // ── ③ 词法父级（本地口径，与改前逐位相同）────────────────────────
        return parentLocation(current)
    }

    fun goUp(slot: Slot): Boolean {
        val nav = stack(slot)
        // 唯一判据见 [upTarget]。`null` = 到顶 / 越界 ⇒ **返回 false 且不改变任何状态**
        // （用户第 ③ 条：即使其他入口触发 goUp，也不得越界、不切换存储类型、
        //  不回退到系统 `/`）。
        val target = upTarget(nav) ?: return false
        // ── 逻辑前缀的续期 / 作废（t3 用户第 ③ 条的口径，本版**不改**）──────────
        //
        // 规则只有一条：**父目录自己仍在别名子树里**（`/sdcard`、`/sdcard/x`）⇒ 保留；
        // 退到 `/` 之类 ⇒ 作废（显示回规范路径的「设备根目录」）。
        //
        // ⚠️ 这一行与 t3 的 `goUp` **逐字相同**，只是从内联挪到这里。
        // 我第一版把它写成了"只在 current 是 LocalPath 时才算" —— 那会让
        // `/sdcard` 上的逻辑前缀在退到 `/` 后**不失效**，且**多退了 3 级**
        // （`/storage/emulated`、`/storage` 全走词法分支）。
        // 实测抓出：`LogicalPathTest` 两条红，期望 `[/storage/emulated/0, /]`
        // 实得 `[/storage/emulated/0, /storage/emulated, /storage, /]`。
        // ⚠️ 判据必须用**逻辑路径文本**，不能用 `target.path`：
        // `target` 是 `LocalPath`，它的 `path` 已被 `Paths.normalize` 展开成
        // `/storage/emulated/0` —— 拿它去问 `isAliasRooted` **恒为 false**，
        // 于是用户从 `/sdcard/Download` 退到 `/sdcard` 时逻辑前缀**丢失**，
        // 面包屑退回「内部存储」。
        // 实测抓出：`LogicalPathTest` 报 `expected:/sdcard but was:null`。
        // 正确来源是 `nav.logical` 的**词法父目录**（`/sdcard` 在规范前的那条文本）。
        val parentLogical = nav.logical
            ?.let { LogicalPath.lexicalParentOrNull(it) }
            ?.takeIf { LogicalPath.isAliasRooted(it) }
        return nav.navigateTo(target, parentLogical)
    }

    /** 指定槽位回退一步（**按浏览历史**，与 [goUp] 的"逻辑上一级"不同）。 */
    fun back(slot: Slot): Boolean = stack(slot).back()

    /** 指定槽位前进一步。 */
    fun forward(slot: Slot): Boolean = stack(slot).forward()

    /** 指定槽位的**展示路径**（逻辑路径；`null` = 按规范路径展示）。 */
    fun logicalOf(slot: Slot): String? = stack(slot).logical

    /**
     * 同步：把**非激活槽位**导航到**激活槽位**的当前目录。
     *
     * 对目标槽位来说这是一次普通导航：它原来的路径入自己的 back 栈、自己的
     * forward 栈被清空，因此被覆盖的位置可以从它自己的 back 找回。
     * **源槽位的历史绝不会被修改。** 两栏已在同一目录时不做任何事。
     *
     * 0.1.24 t3：同步把**源栏的展示路径**也搬过去 —— 用户左栏在 `/sdcard`、
     * 右栏一同步，右栏也必须显示 `/sdcard`（否则两栏一个是「/sdcard」一个是
     * 「内部存储」，看着就不是同一个地方）。
     *
     * @return 目标槽位是否真的发生了导航。
     */
    fun syncFromActiveToOther(): Boolean {
        val source = stack(activePane)
        return stack(activePane.opposite).navigateTo(source.current, source.logical)
    }

    /** [syncFromActiveToOther] 的别名，语义更贴近界面上的「同步箭头」。 */
    fun sync(): Boolean = syncFromActiveToOther()

    /**
     * 系统返回键的分发：激活槽位可回退则回退。
     *
     * @return 激活槽位是否真的回退了；`false` 时由调用方决定后续
     * （清除多选 / 退出确认）。
     */
    fun backOnActive(): Boolean = stack(activePane).back()

    /**
     * 指定槽位是否可返回上一级。
     *
     * 1.4.0：`/storage/emulated/0`（「内部存储」）**可以**继续往上
     * （→ `/storage/emulated` → `/storage` → `/`），只有真正的文件系统根 `/`
     * 没有上级。理由与 [parentLocation] 的注释同源（用户第 ④ 条「不要置灰」）。
     *
     * 0.1.24 t3：有逻辑路径时按**逻辑路径**判（`/sdcard` 的上级是 `/`，不是
     * `/storage/emulated`）。判据与 [goUp] **同一处**，因此不会出现
     * 「按钮亮着但点了没动」/「按钮置灰但其实能退」这种双真值源问题。
     */
    fun canGoUp(slot: Slot): Boolean = upTarget(stack(slot)) != null

    /** 把两个槽位的起始位置重置为 [location]（用于「回到首页」）。 */
    fun resetBoth(location: FileLocation) {
        stacks.getValue(Slot.LEFT).reset(location)
        stacks.getValue(Slot.RIGHT).reset(location)
    }

    /** 把指定槽位的历史重置为只包含 [location]。 */
    fun reset(slot: Slot, location: FileLocation) {
        stack(slot).reset(location)
    }

    /** 双栏状态的整体快照，便于 UI 观察与保存 / 恢复。 */
    fun snapshot(): DualPaneSnapshot = DualPaneSnapshot(
        activePane = activePane,
        left = stack(Slot.LEFT).snapshot(),
        right = stack(Slot.RIGHT).snapshot(),
    )

    /** 从 [snapshot] 恢复双栏状态。 */
    fun restore(snapshot: DualPaneSnapshot) {
        stacks.getValue(Slot.LEFT).restore(snapshot.left)
        stacks.getValue(Slot.RIGHT).restore(snapshot.right)
        activePane = snapshot.activePane
    }

    /** 取指定槽位的快照。 */
    fun snapshotOf(slot: Slot): NavigationSnapshot = stack(slot).snapshot()

    private fun childLocation(parent: FileLocation, childName: String): FileLocation? = when (parent) {
        is FileLocation.LocalPath -> FileLocation.LocalPath.of(Paths.join(parent.path, childName))
        // ⚠️ 0.1.24 t8：**必须沿用 `parent.configId`**。
        //
        // 这是「点文件夹进子目录」的**唯一入口**，也是用户最常走的那一跳。
        // 漏掉 ⇒ 用户**一进子目录就丢会话身份** ⇒ `BrowserState.belongsTo` 恒 false
        // ⇒ 断开花落对"进过子目录的栏"**永久失效**（而界面看起来完全正常）。
        //
        // ## 为什么从 `parent` 取，而不是从别处（如 activeConfig）
        //
        // `remote-engineer` 的 `RemoteFileRepository.parentOf` 也是**沿用入参**的 configId
        // （入参没有才用本仓库的 `config.id` 兜底）。两条路都从 `parent` 取 ⇒
        // 「面包屑返回」与「点文件夹进子目录」产出**同一个 configId**。
        // 若这里改用别的来源，两条路会给出不同 id，而 `belongsTo` 只认一个 ——
        // 表现是"有时能切回本地、有时不能"，比全都不触发更难查。
        is FileLocation.RemotePath -> FileLocation.RemotePath(
            parent.channel,
            Paths.join(parent.path, childName),
            parent.configId,
        )
        is FileLocation.SafUri -> null
    }

    /**
     * 「上一级」的目标位置。
     *
     * ## ⚠️ 1.4.0：用 [Paths.parentOrNull]，**不再**用 [Paths.volumeParentOrNull]
     *
     * 用户原话（第 ④ 条）：
     *
     * > 位于内部存储时仍可返回上一级，**不要置灰**，此时返回上一级后面包屑显示
     * > 完整路径而不是「内部存储」，如果又回到 /storage/emulated/0 目录则面包屑
     * > 又显示「内部存储」（不包含 /sdcard 等别名）
     *
     * `volumeParentOrNull` 是 0.x 的设计：把共享存储卷根 `/storage/emulated/0`
     * 当成**逻辑最顶层**，避免用户退到 `/storage/emulated` 这类"对普通用户无意义"
     * 的系统目录。用户现在明确要求**能继续往上走** —— 于是卷根不再是上界，
     * 上界退回真正的文件系统根 [Paths.parentOrNull] 的 `null`（`/` 没有上级）。
     *
     * `Paths.parentOrNull` 内部先做 [Paths.normalize]，因此 `/sdcard`、
     * `/storage/self/primary` 这类别名会先展开成 `/storage/emulated/0`
     * 再算父目录 —— 从 `/sdcard` 按「上一级」不会退到 `/`，而是退到
     * `/storage/emulated`（规范路径的真实上级）。
     *
     * **仓库层的 `parentOf` 保持不动**：那两个实现（Native / Shell）用
     * `volumeParentOrNull` 表达的是"这个仓库负责的卷的最上层"，是数据层口径，
     * 与界面导航的上界不是同一件事（本文件只改导航）。
     */
    private fun parentLocation(location: FileLocation): FileLocation? = when (location) {
        is FileLocation.LocalPath -> ArchivePaths.parse(location)?.let { ArchivePaths.parentLocation(it) }
            ?: Paths.parentOrNull(location.path)?.let(FileLocation.LocalPath::of)
        // ⚠️ 0.1.24 t8：**必须带上 `configId`** —— 它是网络存储的会话身份。
        //
        // 这里是「上一级」的另一条传播路径（逻辑父级那条见 [upTarget]）。
        // 漏掉它 ⇒ 用户按一次「上一级」后 `RemotePath.configId` 变 null
        // ⇒ `BrowserState.belongsTo` 恒 false ⇒ **断开花落不回落**
        //（实测：左栏停在远端、点「取消连接」后栏位卡在已断开的会话上）。
        is FileLocation.RemotePath -> Paths.parentOrNull(location.path)?.let {
            FileLocation.RemotePath(location.channel, it, location.configId)
        }
        is FileLocation.SafUri -> location.parent()
    }
}

/** 双栏状态的整体不可变快照。 */
data class DualPaneSnapshot(
    val activePane: Slot,
    val left: NavigationSnapshot,
    val right: NavigationSnapshot,
) {
    /** 取指定槽位的快照。 */
    fun of(slot: Slot): NavigationSnapshot = when (slot) {
        Slot.LEFT -> left
        Slot.RIGHT -> right
    }
}
