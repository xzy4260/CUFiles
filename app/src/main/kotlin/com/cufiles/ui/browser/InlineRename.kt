package com.cufiles.ui.browser

import com.cufiles.core.FileLocation
import com.cufiles.core.Paths
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry

/**
 * 0.1.71：**原地重命名**的一次会话。
 *
 * 用户要求：「长按文件夹/文件菜单的重命名改为直接在文件夹/文件名处变更为输入框
 * 输入完后点空白处即保存」。会话只保存「哪一栏、哪个目录、哪一条」，输入框文本与
 * 焦点在 UI 层；改完名字后这条会话立即结束。
 */
data class InlineRenameTarget(
    val slot: Slot,
    val directory: FileLocation,
    val entry: FileEntry,
)

/**
 * 原地重命名在「用户结束输入（点空白 / 键盘完成）」时的纯判定。
 *
 * - 空名称：不提交，保持输入态让用户改（[EmptyName]）；
 * - 名称未变（去首尾空格后）：直接结束，不产生一次假成功（[Unchanged]）；
 * - 文件扩展名变了：先弹确认框，用户确认后才真正调用重命名（[ConfirmExtension]）；
 * - 其余：直接提交（[Apply]）。
 *
 * 抽成纯函数是为了让「扩展名变更必须确认」「文件夹带点不触发」「大小写不算扩展名变化」
 * 这些口径在 JVM 单测里直接钉住，而不依赖 UI 截图。
 */
internal sealed interface RenameDecision {
    data object EmptyName : RenameDecision
    data object Unchanged : RenameDecision
    data class Apply(val newName: String) : RenameDecision
    data class ConfirmExtension(
        val newName: String,
        val oldExtension: String,
        val newExtension: String,
    ) : RenameDecision
}

internal fun decideInlineRename(entry: FileEntry, rawInput: String): RenameDecision {
    val newName = rawInput.trim()
    if (newName.isEmpty()) return RenameDecision.EmptyName
    if (newName == entry.name) return RenameDecision.Unchanged
    if (!entry.isDirectory) {
        val oldExtension = Paths.extension(entry.name)
        val newExtension = Paths.extension(newName)
        if (oldExtension != newExtension) {
            return RenameDecision.ConfirmExtension(
                newName = newName,
                oldExtension = oldExtension,
                newExtension = newExtension,
            )
        }
    }
    return RenameDecision.Apply(newName)
}

/** 扩展名展示文案：无扩展名时明确写「无扩展名」而不是留一个空标签。 */
internal fun extensionLabel(extension: String): String =
    if (extension.isEmpty()) "无扩展名" else ".$extension"

/** 等待用户确认「扩展名变更」的那一次重命名。 */
internal data class PendingExtensionRename(
    val target: InlineRenameTarget,
    val newName: String,
    val oldExtension: String,
    val newExtension: String,
)

/**
 * 跨栏复制/移动后，**目标条目是否真的发生了变更**（决定要不要把目标名字标成品牌色）。
 *
 * 删除被明确排除在外（用户要求「所有除删除外的…变更」）。同名跳过/取消不算变更；
 * 空目录复制是干净成功（目标目录真的建出来了），因此 [TransferReport.isClean] 为真
 * 也要算；部分成功里有实际复制也把目标顶层目录标出来。
 */
internal fun transferChangedDestination(
    report: com.cufiles.core.TransferReport,
): Boolean = !report.cancelled && (report.isClean || report.copied.isNotEmpty())
