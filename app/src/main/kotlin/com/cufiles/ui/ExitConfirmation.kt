package com.cufiles.ui

/**
 * 「再按一次退出」的**时间窗 + 一次性提示**状态机（与 Compose 无关，可纯 JVM 测）。
 *
 * ## 用户原话（1.4.0 第 ④ 条）
 *
 * > 主界面时返回作用于双栏中激活栏的上一级操作而不是回退，返回至顶层时提示
 * > **再按一次退出程序**（而不是回到初始页）
 *
 * 也就是顶层（`/`）再按返回：**第一次只提示**、**第二次才真的退出**。
 * 这里把「第一次 / 第二次」的判定抽出来，是为了让行为可测 ——
 * 直接写在 `BackHandler` 里就只能靠手点验证，而"两次按得太快"与
 * "隔了很久再按"这两档恰恰是手点最难稳定复现的。
 *
 * ## 为什么用**单调时钟的毫秒读数**而不是时间戳对象
 *
 * 调用方传 `SystemClock.uptimeMillis()`（[now]）。选它而不是
 * `System.currentTimeMillis()`：后者是**墙钟**，会被用户改时间 / 网络对时拨动，
 * 一次向前拨 2 秒就能让「再按一次」永远失效（或永远生效）。`uptimeMillis`
 * 是开机以来的单调读数，且在**深度睡眠期间停止计时** —— 手机放兜里十分钟，
 * 回来按一下返回不该被当成"紧接着的第二次"。这正是各系统文件管理器的口径。
 *
 * ## 用法
 *
 * ```kotlin
 * val exit = ExitConfirmation()
 * BackHandler {
 *     if (!state.canGoUp(active)) {
 *         val outcome = exit.press(SystemClock.uptimeMillis())
 *         if (outcome == ExitOutcome.EXIT) activity.finish()
 *         else onMessage("再按一次退出")
 *         return@BackHandler
 *     }
 *     state.goUp()
 * }
 * ```
 */
class ExitConfirmation(
    /**
     * 两次按下之间的最长间隔（毫秒）。
     *
     * 2000ms：与 MIUI / HyperOS 系统文件管理器的「再按一次退出」一致，
     * 也是 Android 上最常见的一档。短于它按第二下算"确认退出"，
     * 长于它则重新开始（再提示一次）。
     */
    private val windowMs: Long = DEFAULT_WINDOW_MS,
) {

    /** 上一次"仅提示"的时刻；`null` 表示当前没有待确认的退出。 */
    private var lastPromptAt: Long? = null

    /**
     * 按下一次返回。
     *
     * @param now 单调时钟读数（毫秒，通常是 `SystemClock.uptimeMillis()`）。
     * @return [ExitOutcome.EXIT] 表示应当真的退出；[ExitOutcome.PROMPT] 表示
     *   应提示「再按一次退出」。
     */
    fun press(now: Long): ExitOutcome {
        val last = lastPromptAt
        // 时间窗内第二次按下（含恰好等于窗口）：确认退出，并清掉水位 ——
        // 不清的话，若退出被系统拦下（例如有前台服务），下一次按返回会
        // 立刻又"确认退出"，用户没有机会再看到提示。
        if (last != null && now - last in 0..windowMs) {
            lastPromptAt = null
            return ExitOutcome.EXIT
        }
        lastPromptAt = now
        return ExitOutcome.PROMPT
    }

    /** 复位（离开主界面、或主界面里又退进了某个目录时调用）。 */
    fun reset() {
        lastPromptAt = null
    }

    /** 是否存在一个"刚刚提示过、还等着第二次确认"的退出。 */
    val isPending: Boolean get() = lastPromptAt != null

    companion object {
        /** 默认时间窗（毫秒）。 */
        const val DEFAULT_WINDOW_MS: Long = 2_000L
    }
}

/** [ExitConfirmation.press] 的两种结果。 */
enum class ExitOutcome {
    /** 应当提示「再按一次退出」。 */
    PROMPT,

    /** 应当真的退出（`finish()`）。 */
    EXIT,
}
