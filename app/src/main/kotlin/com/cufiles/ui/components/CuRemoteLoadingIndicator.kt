package com.cufiles.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cufiles.theme.CuSidebarLoadingMetrics
import com.cufiles.theme.CuSidebarLoadingText
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 侧栏网络行的**加载阶段**（0.1.24 t9）。
 *
 * ## 为什么是枚举而不是两个 Boolean
 *
 * 用户要求两段文案：「正在连接…」/「正在读取目录…」。
 * 用两个 Boolean（`isConnecting` / `isListing`）能表达出
 * `true && true` 这种**自相矛盾**的状态，而画的时候必须写 `if/else if`
 * —— 漏一处就是"同时显示两段文案"或"两段都不显示"。
 *
 * 三态枚举在**类型层面**消除了它（与 `SymlinkState` 同一条理由）。
 */
enum class CuRemoteOpenPhase {
    /** 空闲（没在打开）。 */
    Idle,

    /** 第一段：正在建连 / 认证。 */
    Connecting,

    /** 第二段：已连上、正在等目录列表。 */
    Listing,
    ;

    /** 是否处于加载中（决定指示器画不画）。 */
    val loading: Boolean get() = this != Idle

    /** 该阶段的状态文案。 */
    val label: String
        get() = when (this) {
            Idle -> ""
            Connecting -> CuSidebarLoadingText.Connecting
            Listing -> CuSidebarLoadingText.Listing
        }
}

/**
 * t7 的 `RemoteStoreController.OpenPhase` → 本文件的 [CuRemoteOpenPhase]（**唯一真值源**）。
 *
 * ## 为什么必须是"一个纯函数"而不是两处各写一遍 `when`
 *
 * 本轮最高修复形态是「**把两份判据合并成一份，让漂移不可能**」。
 * 如果在调用点各写一遍 `when (phase) { CONNECTING -> …; LISTING -> … }`，
 * 将来 t7 给 `OpenPhase` 加第三个态时，**每一处都要跟着改，漏一处就是静默错**。
 *
 * ⚠️ **这个函数是 `RemoteStoreHost.OpenPhase?` → 视觉三态的唯一映射点**，
 * 调用点**必须**调它，不要自己再写 `when`。
 *
 * ## `null` 的含义
 *
 * `phaseOf(id)` 返回 `null` = **这个 id 当前不在打开过程中** ⇒ 空闲。
 * 注意它与 [CuRemoteOpenPhase.Idle] 是同一个语义。
 *
 * @param phase t7 的阶段；`null` = 空闲。
 */
fun com.cufiles.ui.remote.RemoteStoreController.OpenPhase?.toCuRemoteOpenPhase(): CuRemoteOpenPhase = when (this) {
    null -> CuRemoteOpenPhase.Idle
    com.cufiles.ui.remote.RemoteStoreController.OpenPhase.CONNECTING -> CuRemoteOpenPhase.Connecting
    com.cufiles.ui.remote.RemoteStoreController.OpenPhase.LISTING -> CuRemoteOpenPhase.Listing
}

/**
 * 侧栏网络行的**加载指示**（0.1.24 t9）。
 *
 * ## ⚠️ 为什么**没有** `AnimatedVisibility`（本组件最重要的决定）
 *
 * 用户原话：
 *
 * > 「点击后，**下一帧**就在被点击的存储项上显示加载指示和"正在连接…"
 * > ……**不能只靠按压波纹或一闪而过的 Toast**。」
 *
 * `AnimatedVisibility` 带进入动画 ⇒ **第一帧是空的**（内容还没开始画）。
 * 那样"下一帧可见"就达不到 —— 而这正是本轮唯一要求"下一帧"的视觉项。
 *
 * 所以这里用**条件组合**：状态一变，下一帧就把它组合进树里，
 * **没有任何过渡**。
 *
 * ## 代价与取舍（如实写）
 *
 * 没有淡入 ⇒ 指示器是"啪"地出现。
 * **我认为这是对的**：用户要的是"立刻知道点到了"，**淡入反而违反它**。
 * 若将来要过渡，只能加在**文字颜色**上，**指示器本体必须首帧就在**。
 *
 * ## 复用什么（不自造）
 *
 * 指示器用 Miuix 的 [InfiniteProgressIndicator]，尺寸取
 * `Motion.SkeletonSpinnerSize`（20dp）、颜色取 `colors.primary` ——
 * 与工程里唯一的真实调用点（`PickerPane.kt:379`）**逐字一致**。
 * **三个加载指示器（骨架 / 下拉刷新 / 侧栏行）同尺寸**，才不会让其中一个
 * 看起来"更重要"。
 *
 * @param phase 当前阶段；[CuRemoteOpenPhase.Idle] 时**什么都不画**。
 * @param modifier 外部修饰符（调用点负责把这一行放进内容槽）。
 */
@Composable
fun CuRemoteLoadingStatus(
    phase: CuRemoteOpenPhase,
    modifier: Modifier = Modifier,
) {
    // ⚠️ **不是** `AnimatedVisibility`：见 KDoc「为什么没有 AnimatedVisibility」。
    if (!phase.loading) return
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CuSidebarLoadingMetrics.StatusGap),
    ) {
        InfiniteProgressIndicator(
            modifier = Modifier.size(CuSidebarLoadingMetrics.SpinnerSize),
            color = colors.primary,
        )
        Text(
            text = phase.label,
            // 与 `addressLine` **同一档**（body2 + onSurfaceVariantSummary）——
            // 加载态是**替换**地址那一行，字号不同会让行高跳。
            fontSize = MiuixTheme.textStyles.body2.fontSize,
            color = colors.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 失败态第二行的**文案拼装**（纯函数，0.1.24 t9）。
 *
 * ## 格式（队长拍板）
 *
 * ```
 * 「连接失败：认证被拒 · ftp://nas:21」
 *   ↑ 原因在前            ↑ 地址在后，同一行内
 * ```
 *
 * ## ⚠️ 为什么原因必须在地址之前
 *
 * 这一行是 `maxLines = 1` + `TextOverflow.Ellipsis`，
 * **截断吃掉的是尾部**。若地址在前，超长时**原因会先被截掉** ——
 * 那等于"没说明原因"，而用户硬要求「**不能执行的动作说明原因**」。
 *
 * 所以这不是风格选择，是**信息保真**：`Ellipsis` 只能牺牲补充信息（地址），
 * 不能牺牲必须信息（原因）。
 *
 * @param reason `failureOf(id)` 给的原因；空串 ⇒ 退回只显示地址。
 * @param addressLine 原本的地址行；`null` / 空串 ⇒ 不加分隔符。
 * @return 拼好的单行文本；两者都空时返回空串（调用点据此不画这一行）。
 */
fun cuRemoteFailureText(reason: String, addressLine: String?): String = when {
    reason.isNotBlank() -> buildString {
        append(CuSidebarLoadingText.FailurePrefix)
        append(reason)
        if (!addressLine.isNullOrBlank()) {
            append(CuSidebarLoadingText.FailureSeparator)
            append(addressLine)
        }
    }
    // 没有原因 ⇒ **不出现「连接失败：」这个空前缀**，否则会读成"连接失败：（空）"。
    else -> addressLine.orEmpty()
}

/**
 * 失败态的**第二行文字**（0.1.24 t9）。
 *
 * 用户要求：「失败态：行内显示原因（截断）+ 重试入口；**不要用一闪而过的 Toast**」。
 *
 * ## 格式（队长拍板）
 *
 * ```
 * 「连接失败：认证被拒 · ftp://nas:21」
 *   ↑ 原因在前            ↑ 地址在后，同一行内
 * ```
 *
 * **为什么原因在前**：超长时 `Ellipsis` 截掉的是**尾部**，
 * 而地址是"补充信息"、原因是"必须看到的信息"。
 * **若地址在前，截断会先把原因吃掉** —— 那等于没说明原因。
 *
 * ## ⚠️ 为什么它**替换** `addressLine` 而不是追加第三行
 *
 * 追加会让行高从两行变三行 ⇒ **整行跳动**，
 * 而用户要求"与既有行高、字号、色板一致"。
 * 替换则行高不变，且地址仍在同一行里（不丢信息）。
 *
 * @param reason `failureOf(id)` 给的原因（空串则只显示地址）。
 * @param addressLine 原本的地址行（保持可见）。
 * @param modifier 外部修饰符。
 */
@Composable
fun CuRemoteFailureLine(
    reason: String,
    addressLine: String?,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    // ⚠️ 拼装规则抽成纯函数 [cuRemoteFailureText]，**这里必须调它** ——
    // 否则 `CuRemoteFailureTextTest` 守的是一个空壳（测试绿、实机仍可能把原因截掉）。
    val text = cuRemoteFailureText(reason = reason, addressLine = addressLine)
    if (text.isBlank()) return
    Text(
        text = text,
        // 与 `addressLine` 逐字同档 ⇒ 行高不变。
        fontSize = MiuixTheme.textStyles.body2.fontSize,
        color = colors.onSurfaceVariantSummary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** 失败态的**重试入口**边长（`endActions` 里那一枚可点图标）。 */
internal val CuRemoteRetryHitSize = CuSidebarLoadingMetrics.RetryHitSize

/** 重试图标的边长。 */
internal val CuRemoteRetryIconSize = CuSidebarLoadingMetrics.RetryIconSize

/** 间距常量（供调用点排版，避免散落字面量）。 */
internal val CuRemoteStatusGap = CuSidebarLoadingMetrics.StatusGap

/** 保留一个 0dp 常量以便调用点写 `Modifier.size(0.dp)` 之外的语义化留白。 */
internal val CuRemoteNoSpace = 0.dp
