package com.cufiles.core

/**
 * 双栏文件操作的**语义与决策树**（0.1.24 / T2）。
 *
 * ## 1. 源与目标的定义（用户要求写进文档、UI 成员依赖它）
 *
 * | 术语 | 定义 |
 * |---|---|
 * | **源** | 被长按（或被选中发起动作）的**条目所在栏** |
 * | **目标** | **点击动作的那一刻**另一栏正在浏览的目录 |
 *
 * ### 「发起时刻快照」是硬约束
 *
 * 用户原话：*「执行中切换焦点或目录不能改变既定目标」*。
 *
 * 这不是"最好这样做"，而是**唯一的正确做法**：一次 30 GB 的复制跑十分钟，
 * 期间用户完全可能去右栏点进另一个目录查看进度。如果目标是从"当前右栏路径"
 * 实时读的，那这次复制会在中途改道 —— 而**已经写下去的文件无法撤回**，
 * 用户最后得到一个横跨三个目录、两边都不完整的副本。
 *
 * 因此 [TransferIntent] **在构造时就固化两端路径与端点**，执行器只读它，
 * 不再向 UI 询问"现在在哪"。UI 侧的正确做法是：
 *
 * ```kotlin
 * // 点击「复制到右栏」的那一刻
 * val intent = TransferIntent(
 *     sourcePane = left.paneId,
 *     source = left.currentPath,
 *     targetPane = right.paneId,
 *     target = right.currentPath,   // ← 此刻快照
 *     ...
 * )
 * launch { operations.execute(intent) }   // 之后右栏随便点，都不影响它
 * ```
 *
 * ## 2. 移动的决策树
 *
 * ```
 * 是否同一个端点（同一卷 / 同一条连接）？
 * ├── 否 ──────────────────────────────────→ COPY_THEN_DELETE
 * └── 是
 *     ├── 路径安全判定（自身 / 自身子目录 / 别名 / 符号链接等价）
 *     │   └── 不安全 ───────────────────────→ REFUSE（带原因）
 *     ├── 目标已存在？ ─────────────────────→ REFUSE / SKIP（不覆盖、不删源）
 *     └── 尝试原地 rename
 *         ├── 成功 ─────────────────────────→ IN_PLACE_RENAME（原子、零拷贝）
 *         └── 失败（EXDEV / 协议不支持）────→ COPY_THEN_DELETE（**自动降级**）
 * ```
 *
 * **`COPY_THEN_DELETE` 的最后一步有铁律**：
 * > 只要有**任何一个**子项被跳过、失败或未复制 ⇒ **绝不删源**。
 *
 * 判据落在 [TransferReport.safeToDeleteSource]，而它是 `isClean` 的同义词 ——
 * 也就是说"跳过"（同名已存在）**也**阻止删源。理由：跳过的那个子项没有到达
 * 目标，删源就是不可恢复的数据丢失。
 */
data class TransferIntent(
    /** 发起动作的栏。 */
    val sourcePane: PaneSide,
    /**
     * 源条目所在目录（**字符串形态**）。
     *
     * ⚠️ **它是显示与日志用的**。做决策请用 [sourceLocation]。
     *
     * | 字段 | 用途 | 含身份（channel / configId） |
     * |---|---|---|
     * | [sourcePath] / [targetDir] | 显示、日志、拼目标路径 | ❌ 只是字符串 |
     * | [sourceLocation] / [targetLocation] | **一切决策**（能力判定、端点选择、防自身） | ✅ |
     *
     * **两者不一致时以 `sourceLocation` 为准** —— 因为字符串是**从**位置算出来的，
     * 反过来推不回去（`/share/x` 既可能是远端也可能是本地）。
     */
    val sourcePath: String,
    /** 目标栏。 */
    val targetPane: PaneSide,
    /**
     * **点击动作那一刻**目标栏正在浏览的目录（快照，不再更新）。
     *
     * ⚠️ 与 [sourcePath] 一样：**字符串只用于显示与拼路径**，决策用 [targetLocation]。
     */
    val targetDir: String,
    /** 是否移动（`false` = 复制）。 */
    val move: Boolean,
    /** 目标文件名；`null` = 沿用源名。 */
    val targetName: String? = null,
    /** 源是否符号链接（来自 `FileEntry.isSymlink`）。 */
    val sourceIsSymlink: Boolean = false,
    /** 源链接是否失效（来自 `FileEntry.linkBroken`）。 */
    val sourceLinkBroken: Boolean = false,
    /** 两端是否**同一个端点**（同一卷 / 同一条网络连接）。 */
    val sameEndpoint: Boolean,
    /** 两端是否**同一条网络存储配置**（决定能否用协议内 rename）。 */
    val sameStore: Boolean = true,
    /**
     * 源位置的**完整身份**（0.1.24 P0）。
     *
     * ## 为什么必须有这个字段
     *
     * 意图里原本只有 `sourcePath: String` —— 而那**丢掉了一件致命的事**：
     * `/share/visible.txt` 是**远端**路径还是**本地**路径？
     *
     * `FileOperationsLauncher.execute` 曾经用 `FileLocation.LocalPath.of(intent.sourcePath)`
     * 把路径一律当本地 ⇒ **远端复制被当成本地复制**：
     * - 能力判定问的是本地仓库（本地不认这个路径）；
     * - 端点拿到的是本地端点（`LocalTransferEndpoint`）；
     * - 于是"复制远端文件到右栏"要么被拒、要么复制了个不存在的东西。
     *
     * **⇒ 位置身份（`LocalPath` / `SafUri` / `RemotePath` + `configId`）必须一路活到 execute。**
     *
     * ## 为什么给默认值 `null`
     *
     * 既有构造点（测试为主）只有路径字符串。`null` = **沿用旧行为**
     * （`LocalPath.of(path)`），这样它们不必一起改；而**生产调用点必须显式传**。
     *
     * ⚠️ 这与"默认值陷阱"不冲突：这里的 `null` 有**明确且安全的语义**（老调用方仍是本地语义），
     * 而真正的坑是"生产点漏传"—— 所以 [FileOperationsLauncher.snapshotIntent] 的
     * 这两个参数**没有默认值**（调用方必须表态）。
     */
    val sourceLocation: FileLocation? = null,
    /**
     * 目标目录的**完整身份**（0.1.24 P0）。语义与 [sourceLocation] 相同。
     *
     * ⚠️ 它是**目录**（目标栏当前浏览的目录），不是"目标完整路径"。
     * 完整路径见 [targetPath]。
     */
    val targetLocation: FileLocation? = null,
) {
    /** 目标完整路径（父目录 + 名字）。 */
    val targetPath: String get() = RemotePaths.join(targetDir, targetName ?: RemotePaths.nameOf(sourcePath))
}

/** 一次操作从哪一栏发起 / 落到哪一栏。 */
enum class PaneSide {
    /** 左栏。 */
    LEFT,

    /** 右栏。 */
    RIGHT,
    ;

    /** 另一栏。 */
    val opposite: PaneSide get() = if (this == LEFT) RIGHT else LEFT
}

/** 移动该怎么执行（决策树的输出）。 */
sealed interface MoveStrategy {
    /** 原地 `rename`：原子、零拷贝，失败即失败（不静默降级）。 */
    data object InPlaceRename : MoveStrategy

    /** 复制 → 校验 → **仅在干净成功时**删源。 */
    data object CopyThenDelete : MoveStrategy

    /** 原地失败后**降级**为复制 + 删除（例如跨卷的 `EXDEV`）。 */
    data object CopyThenDeleteAfterFailedRename : MoveStrategy

    /** 拒绝，并带上原因。 */
    data class Refuse(val denial: CapabilityDenial, val detail: String) : MoveStrategy
}

/**
 * 移动决策树（**纯函数**，因此可以被 JVM 单测逐条钉死）。
 *
 * 参见类注释 §2 的图。
 */
object MovePlanner {

    /**
     * 决定这次移动怎么走。
     *
     * @param sameEndpoint 同卷 / 同连接。
     * @param sameStore 同一条网络存储配置。
     * @param targetExists 目标路径是否已存在。
     * @param protocol 远端协议（`null` = 本地）。S3 的 rename 是 copy+delete 且**非原子**，
     *   因此它**不**走 `InPlaceRename`。
     */
    fun plan(
        move: Boolean,
        sameEndpoint: Boolean,
        sameStore: Boolean,
        targetExists: Boolean,
        protocol: RemoteProtocolRef? = null,
        protocolSupportsAtomicRename: Boolean = true,
    ): MoveStrategy {
        if (!move) {
            // 复制永远走复制路径；同名已存在由执行器逐项跳过（不覆盖、不删源）。
            return MoveStrategy.CopyThenDelete
        }
        if (targetExists) {
            return MoveStrategy.Refuse(
                CapabilityDenial.SELF_OR_DESCENDANT,
                "目标已存在，已跳过（不覆盖）",
            )
        }
        // 跨端点（跨卷 / 跨连接）⇒ 不可能原地 rename。
        if (!sameEndpoint) return MoveStrategy.CopyThenDelete
        // 跨配置的远端：路由模型里一个 RemotePath 只属于一条激活存储。
        if (!sameStore) {
            return MoveStrategy.Refuse(
                CapabilityDenial.CROSS_STORE_UNROUTED,
                "两个位置属于不同的网络存储，当前无法直接移动",
            )
        }
        if (protocol != null && (!protocolSupportsAtomicRename || protocol == RemoteProtocolRef.S3)) {
            // S3 没有原子 rename：move 只能是 copy + delete，且中途失败会留下副本。
            // 仍然**允许**（否则用户改不了名），但如实走 CopyThenDelete 并带告警。
            return MoveStrategy.CopyThenDelete
        }
        return MoveStrategy.InPlaceRename
    }
}
