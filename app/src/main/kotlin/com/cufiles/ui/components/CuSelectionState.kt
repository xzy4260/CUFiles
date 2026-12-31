package com.cufiles.ui.components

/**
 * 应用内文字选区浮层的**状态机**（0.1.24 t4）。
 *
 * ## 为什么是纯数据而不是直接画
 *
 * 用户要求的是「根据选区、可编辑性和剪贴板状态提供 剪切/复制/粘贴/全选，
 * **只读文字不出现剪切/粘贴**」。这是一条**可判定**的规则，而它最容易出错的
 * 地方恰恰是"界面看起来对、但某个状态下多了或少了一项"。
 *
 * 把它抽成纯函数后，四个状态（只读有选区 / 可编辑有选区 / 可编辑无选区 /
 * 只读无选区）× 剪贴板两态全部可以被 JVM 单测穷举钉住 —— 不需要设备、不需要
 * 组合、不需要截图对比。
 *
 * ## 每一项的判据（逐条写清"为什么"）
 *
 * | 动作 | 出现的充要条件 | 依据 |
 * |---|---|---|
 * | 复制 | 有非空选区 | 没有选区就没有可复制的内容 |
 * | 剪切 | **可编辑** ∧ 有非空选区 | 只读文字里"剪切"没有意义；用户明确要求"只读文字不出现剪切/粘贴" |
 * | 粘贴 | **可编辑** ∧ 剪贴板里有文本 | 只读文字里"粘贴"无处可落；剪贴板空时点了没反应 |
 * | 全选 | 文本非空 ∧ 未全选 | 已全选时再给"全选"是一个死动作 |
 *
 * ## 与系统工具条的关系（0.1.24 的关键事实）
 *
 * 本浮层**替代**系统工具条，不是叠加。要让它真正生效，必须在应用入口把
 * `ComposeFoundationFlags.isNewContextMenuEnabled` 置 `false`
 * （依据与字节码证据见 `docs/VISUAL-SPEC-024.md` §2 与
 * [CuSelectionToolbarHost] 的文档）。顺序不能反：
 * **先关开关，`LocalTextToolbar` 才会被 `BasicTextField` / `SelectionContainer`
 * 读到。**
 *
 * @property actions 最终要画出来的动作，**顺序即视觉顺序**（左→右）。
 */
data class CuSelectionActions(
    val actions: List<CuSelectionAction>,
) {
    /** 是否一个动作都没有（此时浮层根本不该出现）。 */
    val isEmpty: Boolean get() = actions.isEmpty()

    /** 是否包含某个动作（测试用；也让调用点能问"剪切在不在"）。 */
    operator fun contains(action: CuSelectionAction): Boolean = action in actions
}

/** 选区浮层里的一个动作。 */
enum class CuSelectionAction {
    Cut,
    Copy,
    Paste,
    SelectAll,
    ;

    /** 浮层上的文字。 */
    val label: String
        get() = when (this) {
            Cut -> "剪切"
            Copy -> "复制"
            Paste -> "粘贴"
            SelectAll -> "全选"
        }
}

/**
 * 计算"此刻该出现哪些动作"。
 *
 * @param hasSelection 是否有**非空**选区（起止不同）。空选区（只有光标）不算。
 * @param editable 这段文字是否可编辑。**只读文字传 `false`** —— 用户明确要求
 *   只读文字不出现剪切 / 粘贴。
 * @param hasText 整段文字是否非空。全选在空文本上是一个死动作。
 * @param allSelected 是否已经全选。已全选时"全选"没有意义。
 * @param clipboardHasText 系统剪贴板里是否有文本。**粘贴是唯一读剪贴板的动作**，
 *   剪贴板空时它必须消失 —— 否则用户点一个必然失败的动作。
 *
 * @return 动作列表；**空列表表示浮层不该出现**（调用方据此 `hide()`）。
 */
fun cuSelectionActions(
    hasSelection: Boolean,
    editable: Boolean,
    hasText: Boolean,
    allSelected: Boolean,
    clipboardHasText: Boolean,
): CuSelectionActions {
    val actions = buildList {
        // 顺序即视觉顺序。剪切在最左（可编辑时的第一个动作），全选恒在最右。
        //
        // ⚠️ 这个顺序**不是** `TextToolbar.showMenu` 的参数顺序（那个是
        // copy / paste / cut / selectAll —— 从 `BasicTextField` 字节码确认，
        // 见 docs/VISUAL-SPEC-024.md §2.3）。参数顺序是**库**的契约，
        // 视觉顺序是**我们**的契约，两件事不要混。
        if (editable && hasSelection) add(CuSelectionAction.Cut)
        if (hasSelection) add(CuSelectionAction.Copy)
        if (editable && clipboardHasText) add(CuSelectionAction.Paste)
        if (hasText && !allSelected) add(CuSelectionAction.SelectAll)
    }
    return CuSelectionActions(actions)
}
