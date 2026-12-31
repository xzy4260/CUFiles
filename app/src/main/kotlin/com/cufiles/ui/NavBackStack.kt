package com.cufiles.ui

/**
 * 轻量返回栈：**纯函数**，操作「从根到当前页」的一条不可变列表。
 *
 * ## 为什么是 `List<T>` 上的纯函数，而不是一个可变的栈对象
 *
 * 1.4.0 用户第 ④ 条（返回逻辑大改）要求「设置页返回回**上一次界面**」。
 * 实现这件事有两种写法：
 *
 * ```kotlin
 * // A. 可变对象 + 内部 ArrayDeque（像 core/DualPaneNavigator 那样）
 * class RouteStack { fun push(r: Route); fun pop(): Route? }
 * // B. 不可变列表 + 纯函数（本文件）
 * routes = NavBackStack.push(routes, Route.Settings)
 * ```
 *
 * 选 B，理由有三条，全部与**导航层是 Compose 状态**这件事有关：
 *
 * - **它必须能被 `rememberSaveable` 存下来**。Compose 的 `Saver` 只能存
 *   Bundle 友好类型；一个持有 `ArrayDeque` 的对象要先写 `Saver`（存键名列表）、
 *   还原时再重建对象，而**对象内部的变更不会驱动重组**（除非把每次变更都写成
 *   `state = state.copy()…`，那还不如直接用列表）。列表本身就是状态：
 *   `routes = push(routes, …)` 是一次赋值，Compose 当帧就读到新值。
 * - **可测**：`NavBackStackTest` 是纯 JVM 测试，覆盖 push/pop/reset 的边界
 *   （重复 push、pop 到空、restore 空快照），不需要 Compose 运行时。
 * - **只有一份真值源**：栈的「当前页」就是 `stack.last()`，不存在
 *   `currentRoute` 与 `history` 两个字段互相不同步的窗口 —— 上一版
 *   `AppNavHost` 只有单个 `route`，正是「没有栈」才让 `Settings` 的返回
 *   被硬编码成 `Route.Browser`。
 *
 * ## 契约
 *
 * - **[push]**：把 [target] 压栈。若它与栈顶相同则**不写入**（避免 `Welcome →
 *   Welcome` 这类无意义的一条记录，也让"连点两下同一入口"不会把返回键变成
 *   "要点两次才退"）。
 * - **[pop]**：弹掉栈顶、返回上一页。**栈只剩一页时不动** —— 根页（欢迎页 /
 *   浏览器）不是"可以再退一步"的东西，退到它之后的那一步由调用方决定
 *   （主界面是「再按一次退出」，不是"回到引导页"）。
 * - **[resetTo]**：清空整条栈、只留 [target]（引导流程走完 / 用户主动回引导页）。
 * - **[restore]**：从存档还原。空快照**不覆盖**（`rememberSaveable` 首次没有
 *   存档时不该把栈清空）。
 */
object NavBackStack {

    /** 把 [target] 压栈；与栈顶相同或栈为空时按"只有根页"处理。 */
    fun <T> push(stack: List<T>, target: T): List<T> = when {
        stack.isEmpty() -> listOf(target)
        stack.last() == target -> stack
        else -> stack + target
    }

    /**
     * 弹掉栈顶。
     *
     * @return 少一页的新栈；**已经只剩一页（或为空）时原样返回** ——
     *   调用方据此判断"这一下没退成"，进而走各页自己的兜底
     *   （主界面：再按一次退出；设置页：关掉应用？不 —— 设置页的返回永远
     *   有上一页，因为它只能从浏览器推进来）。
     */
    fun <T> pop(stack: List<T>): List<T> = if (stack.size <= 1) stack else stack.dropLast(1)

    /** 清空并只留 [target]。 */
    fun <T> resetTo(stack: List<T>, target: T): List<T> = listOf(target)

    /** 是否还能回退一格（栈深 > 1）。 */
    fun <T> canGoBack(stack: List<T>): Boolean = stack.size > 1

    /** 当前页（栈顶）；空栈返回 `null`。 */
    fun <T> current(stack: List<T>): T? = stack.lastOrNull()

    /**
     * 从存档还原：空快照视为"没有存档"，返回 [fallback]。
     *
     * 这一点必须显式写成函数而不是在调用点 `if (saved.isEmpty())`：
     * 存档损坏（例如版本升级后键名对不上，[Route.fromKey] 全部折成欢迎页）
     * 与"从未存过"必须走同一条路径，否则会出现"栈里 5 个 Welcome"。
     */
    fun <T> restore(saved: List<T>, fallback: T): List<T> =
        if (saved.isEmpty()) listOf(fallback) else saved
}
