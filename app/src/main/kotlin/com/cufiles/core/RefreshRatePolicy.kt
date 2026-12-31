package com.cufiles.core

/**
 * 高刷新率显示模式的**纯选择策略**（0.1.61）。
 *
 * Android 默认可以把应用窗口锁在 60Hz 档（尤其是省电策略 / 部分 OEM 的默认策略），
 * 此时 Compose 的 Choreographer 也只会收到 60 次/秒的帧回调，120Hz / 144Hz 屏幕
 * 完全发挥不出来。窗口属性里的 `preferredDisplayModeId` / `preferredRefreshRate`
 * 是 API 23+ 就存在的官方入口；这里只负责**选哪个模式**，不碰任何 Android 类型，
 * 这样选择逻辑可以在 JVM 单测里穷举验证。
 *
 * 选择规则（按优先级）：
 * 1. **保持当前分辨率**：只考虑与当前模式物理宽高相同的模式，避免为了刷新率
 *    把 2K 屏降到 1080p；
 * 2. 在同一分辨率的候选里取**最高刷新率**（含 `alternativeRefreshRates` —— 部分
 *    机型只把可变刷新率挂在当前 mode 的 alternatives 上）；
 * 3. 已经是最高档时返回 `null`，不写窗口属性，避免把 LTPO 屏钉死在最高频耗电；
 * 4. 没有可用信息时返回 `null`，保持系统默认，绝不因读不到模式而崩。
 */
object RefreshRatePolicy {

    /**
     * 一个显示模式的最小只读快照。
     *
     * @property modeId 系统 `Display.Mode.getModeId()`。
     * @property width 物理宽度（像素）。
     * @property height 物理高度（像素）。
     * @property refreshRate 该模式当前刷新率（Hz）。
     * @property alternativeRefreshRates 同分辨率下可切换的其它刷新率（Hz，API 31+）。
     */
    data class Mode(
        val modeId: Int,
        val width: Int,
        val height: Int,
        val refreshRate: Float,
        val alternativeRefreshRates: List<Float> = emptyList(),
    )

    /** 选中的目标：写入 `preferredDisplayModeId` 与 `preferredRefreshRate`。 */
    data class Choice(
        val modeId: Int,
        val refreshRate: Float,
    )

    /** 浮点刷新率的比较容差：避免 119.99 vs 120.00 之类噪声反复触发窗口属性写入。 */
    private const val RefreshEpsilon = 0.01f

    /**
     * 选出与当前分辨率一致的最高刷新率模式。
     *
     * @param current 当前模式（`Display.getMode()`）；为 `null` 时返回 `null`。
     * @param supported 所有支持的模式（`Display.getSupportedModes()`），可为空。
     * @return 需要切换或提升刷新率时的目标；已经处于最高档 / 无信息时为 `null`。
     */
    fun choose(current: Mode?, supported: List<Mode>): Choice? {
        if (current == null) return null
        // 当前模式自己也算候选：部分设备 supportedModes 里没有当前 mode，但它仍是合法目标。
        val sameResolution = supported.filter {
            it.width == current.width && it.height == current.height
        }
        val candidates = if (sameResolution.isEmpty()) listOf(current) else sameResolution
        val best = candidates.maxWithOrNull(
            compareBy<Mode> { highestRate(it) }
                .thenBy { it.refreshRate }
                // 同刷新率时，优先当前 mode，避免无意义切换。
                .thenBy { if (it.modeId == current.modeId) 1 else 0 }
                .thenBy { it.modeId },
        ) ?: return null
        val bestRate = highestRate(best)
        if (bestRate <= current.refreshRate + RefreshEpsilon) return null
        return Choice(modeId = best.modeId, refreshRate = bestRate)
    }

    /** 某个模式在同分辨率下能提供的最高刷新率（mode 自身 + alternatives）。 */
    private fun highestRate(mode: Mode): Float {
        val alternativeMax = mode.alternativeRefreshRates.maxOrNull() ?: 0f
        return maxOf(mode.refreshRate, alternativeMax)
    }
}
