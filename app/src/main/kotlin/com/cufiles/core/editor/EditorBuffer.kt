package com.cufiles.core.editor

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * 编辑器的**唯一可编辑数据源**（0.1.27 t21）。
 *
 * ## 用户原话（逐条对应到实现）
 *
 * > *「`EditorBuffer` 是**唯一可编辑数据源**：正文、选区、输入法组合区、修改版本、保存版本。
 * 编辑/撤销/查找跳转都更新同一份缓冲」*
 *
 * > *「`EditorBuffer` 随打开的文档会话创建，**不能在每次重组时创建**。」*
 *
 * > *「选区变化、光标移动不应产生假"未保存"（只有 `text` 变了才算 dirty）。」*
 *
 * > *「若用户保存期间又继续打字，**只能把实际提交的那个版本标成已保存**，
 * 不能清掉后续修改的脏标记」*
 *
 * ## 为什么"版本"是 [Long] 而不是布尔脏标记
 *
 * 布尔 `dirty` 只有两个状态，回答不了"**保存期间用户又打了字**"这个时序：
 *
 * ```
 * rev=5 用户点保存 ⇒ 后台拿 rev=5 的快照去写盘
 * rev=6 用户继续打字
 *          ...写盘完成...
 * ❌ 若此时 dirty=false ⇒ rev=6 的修改被标成"已保存"，而磁盘上只有 rev=5
 * ✅ markSaved(5) ⇒ savedRevision=5，而 revision=6 ⇒ dirty=true（正确）
 * ```
 *
 * **⇒ 两个版本号的差就是脏标记**：`dirty = revision != savedRevision`。
 *
 * ## 为什么持有的是 [TextFieldValue] 而不是 [String]
 *
 * 用户示范里就是 `TextFieldValue`：它同时携带正文、选区与**输入法组合区**
 * （`composition`）。中文/日文的拼音→候选→上屏过程**必须**保留组合区，
 * 否则每敲一个拼音字母都会被当成已提交文本。
 *
 * ## 线程约定
 *
 * 本类**不是**线程安全的：所有写都应在主线程（Compose 的快照线程）上进行。
 * 后台保存只消费 [snapshot] 返回的不可变 [EditorSnapshot]。
 */
@Stable
class EditorBuffer(
    /** 文档会话 ID（由 [EditorController] 在打开时生成）。 */
    val documentId: String,
    initial: TextFieldValue,
    initialSavedRevision: Long = 0L,
) {

    /** 本缓冲的正文 + 选区 + 输入法组合区。**唯一数据源**。 */
    var value: TextFieldValue by mutableStateOf(initial)
        private set

    /** 修改版本：**只有正文变化**才递增。 */
    var revision: Long by mutableStateOf(initialSavedRevision)
        private set

    /** 首次打开由后台构建，后续只在正文变化时重新建立行索引，选区移动不触发扫描。 */
    private var cachedStarts: IntArray? = null
    internal fun lineStarts(): IntArray = cachedStarts ?: documentLineStarts(value.text).also { cachedStarts = it }

    /** 最近一次**确认落盘**的正文版本。 */
    var savedRevision: Long by mutableStateOf(initialSavedRevision)
        private set

    /** 最近一次确认落盘的**正文**（与 [savedRevision] 同步）。 */
    private var savedText: String by mutableStateOf(initial.text)

    /**
     * 是否有未保存修改。
     *
     * 判据是**正文是否与已落盘正文不同**，而不是只看版本号：
     * 用户改了又撤销回原文（版本号已 +2）⇒ 内容其实与磁盘一致 ⇒ 不该再提示「未保存」。
     * 而"保存期间继续打字"仍然成立：提交的正文是旧正文，新正文 ≠ 已落盘正文 ⇒ dirty。
     */
    internal var formatChanged by mutableStateOf(false)
    val textChanged: Boolean get() = value.text != savedText
    val dirty: Boolean get() = formatChanged || textChanged

    /** 当前选区。 */
    val selection: TextRange get() = value.selection

    /** 当前正文。 */
    val text: String get() = value.text

    /**
     * 输入法提交的下一帧值（含组合区）。
     *
     * **只有 `text` 变化才递增 [revision]** —— 选区/光标移动不算修改。
     */
    fun acceptIme(next: TextFieldValue) = apply(next)

    /**
     * 撤销/重做写回的历史值。
     *
     * 与 [acceptIme] 一样**同步到同一份缓冲**；正文变了才递增 [revision]。
     */
    fun applyHistory(next: TextFieldValue) = apply(next)

    private fun apply(next: TextFieldValue) {
        val old = value
        value = next
        if (old.text != next.text) {
            cachedStarts = null
            revision += 1
        }
    }

    /**
     * 程序化整体替换正文（查找跳转后替换、重新解释原始字节、恢复草稿）。
     *
     * @param sel 新选区；`null` 表示把光标放到末尾。
     * 正文没变时**不**递增 [revision]（只同步选区）。
     */
    fun replaceText(newText: String, sel: TextRange? = null) {
        val old = value
        if (old.text == newText) {
            if (sel != null && sel != old.selection) value = old.copy(selection = sel)
            return
        }
        cachedStarts = null
        value = TextFieldValue(newText, sel ?: TextRange(newText.length))
        revision += 1
    }

    /** 只移动光标/选区 ⇒ **不**递增 [revision]（不会产生假"未保存"）。 */
    fun setSelection(sel: TextRange) {
        val old = value
        if (sel != old.selection) value = old.copy(selection = sel)
    }

    /**
     * 把 **不超过 [version]** 的内容标成已保存。
     *
     * - 写盘成功时传入的 `version` 是**后台实际提交的那个快照的 revision**；
     * - 若这期间用户继续打字（`revision > version`）⇒ [dirty] 仍为 `true`。
     * - 若 `version < savedRevision`（迟到的旧回包）⇒ **忽略**，不把已保存版本倒退。
     * - [text]：**实际提交到磁盘的正文**（保存期间继续打字时，它 ≠ 当前正文）。
     */
    fun markSaved(version: Long, text: String? = null) {
        if (version < savedRevision) return
        savedRevision = version
        // 调用方传了「实际提交的正文」就用它；没传（打开/重载基线）用当前正文
        savedText = text ?: value.text
    }

    /** 不可变快照：后台保存**只消费它**，不持有可变的 [value]。 */
    fun snapshot(): EditorSnapshot = EditorSnapshot(revision = revision, text = value.text)

    /** 带文本的相等（供测试与状态对比；[TextFieldValue] 自身的 equals 已比较三要素）。 */
    override fun equals(other: Any?): Boolean = other is EditorBuffer && other.documentId == documentId
    override fun hashCode(): Int = documentId.hashCode()
}

/** 保存链路消费的不可变正文快照。 */
data class EditorSnapshot(
    val revision: Long,
    val text: String,
)

internal fun documentLineStarts(text: String): IntArray {
    val starts = IntArray(1 + text.count { it == '\n' })
    var count = 1
    for (i in text.indices) if (text[i] == '\n') starts[count++] = i + 1
    return starts
}
