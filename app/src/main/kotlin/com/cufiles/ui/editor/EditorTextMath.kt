package com.cufiles.ui.editor

import androidx.compose.ui.text.TextRange
import com.cufiles.core.editor.EditorPhase

/**
 * 编辑器页面里**不碰 Compose 的纯判据**（0.1.27 t22）。
 *
 * ## 为什么放在 `ui/editor/` 而不是 `core/editor/`
 *
 * `core/editor/` 目录归 `editor-core`（t21）唯一写入，这里只放**页面自己的**
 * 几何 / 判定：行列换算、查找、行号位数。它们是 `EditorScreen` 的私有规则，
 * 不是文档模型的一部分。
 *
 * ## 为什么必须是纯函数
 *
 * 工程没有 `compose.ui.test` / robolectric，`@Composable` 跑不了单测。
 * 「无匹配要有反馈」「跳转行要落到正确行列」这些用户硬要求，
 * 只有把规则抽成 `(String, Int) -> …` 才能用 JUnit 钉住。
 */
object EditorTextMath {

    /**
     * 偏移 → （行，列），**均从 1 起**（编辑器惯例，不是 0 起）。
     *
     * 行 = 换行符个数 + 1；列 = 当前行内偏移 + 1。
     * 偏移越界时夹到 `[0, text.length]`，不抛。
     */
    fun lineColumnOf(text: String, offset: Int): Pair<Int, Int> {
        val o = offset.coerceIn(0, text.length)
        var line = 1
        var lineStart = 0
        var i = 0
        while (i < o) {
            val c = text[i]
            if (c == '\n') {
                line += 1
                lineStart = i + 1
            } else if (c == '\r') {
                // CRLF 算一个换行；单独 CR 也算一行（与 `LineEndingStyle.Cr` 对齐）。
                if (i + 1 < o && text[i + 1] == '\n') i += 1
                line += 1
                lineStart = i + 1
            }
            i += 1
        }
        return line to (text.codePointCount(lineStart, o) + 1)
    }

    /** 行号（1 起）→ 该行第一个字符的偏移；越界时夹到末尾。 */
    fun offsetOfLine(text: String, line: Int): Int {
        if (line <= 1) return 0
        var current = 1
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') {
                i += 2
            } else if (c == '\n' || c == '\r') {
                i += 1
            } else {
                i += 1
                continue
            }
            current += 1
            if (current == line) return i
        }
        return text.length
    }

    /** 总行数（空文本 = 1；`"a\n"` = 2）。 */
    fun lineCount(text: String): Int = lineColumnOf(text, text.length).first

    /** 行号槽的位数（最小 2，避免小文件行号只占 1 位显得局促）。 */
    fun gutterDigits(lineCount: Int): Int = lineCount.coerceAtLeast(1).toString().length.coerceAtLeast(2)

    /** 跳转行目标：夹到 `[1, lineCount]`。 */
    fun clampGotoLine(requested: Int, text: String): Int = requested.coerceIn(1, lineCount(text))
}

/**
 * 查找（0.1.27 t22）。**纯函数**：返回全部命中的区间，由页面决定跳到第几个。
 *
 * 用户硬要求：「无匹配要有反馈」⇒ 返回**空列表**就是"无匹配"的判据，
 * 页面据此显示「未找到」而不是静默不动。
 */
object EditorFind {

    /** 一次查找的全部命中（按出现顺序，区间左闭右开）。 */
    fun findAll(text: String, query: String, ignoreCase: Boolean, wholeWord: Boolean = false): List<TextRange> {
        if (query.isEmpty()) return emptyList()
        val out = ArrayList<TextRange>()
        var from = 0
        while (true) {
            val idx = text.indexOf(query, from, ignoreCase)
            if (idx < 0) break
            val end = idx + query.length
            if (!wholeWord || isWholeWord(text, idx, end)) out += TextRange(idx, end)
            from = end.coerceAtLeast(idx + 1)
        }
        return out
    }

    /** 相对当前选区的上/下一个命中；没有命中返回 `null`。 */
    fun neighbor(
        matches: List<TextRange>,
        selection: TextRange,
        forward: Boolean,
    ): TextRange? {
        if (matches.isEmpty()) return null
        val cursor = selection.min
        return if (forward) {
            matches.firstOrNull { it.min >= cursor && it != selection } ?: matches.first()
        } else {
            // 向前找严格在光标之前的；没有则绕到末尾（循环查找，与常见编辑器一致）。
            matches.lastOrNull { it.min < cursor } ?: matches.last()
        }
    }

    /**
     * 替换**一处**（当前选区命中的那处）。只在选区恰好等于一个命中时替换，
     * 否则返回 `null`（页面应先 `neighbor` 再替换，不能替换错位置）。
     */
    fun replaceOne(text: String, target: TextRange, replacement: String): Pair<String, Int>? {
        if (target.min < 0 || target.max > text.length || target.min > target.max) return null
        val out = text.substring(0, target.min) + replacement + text.substring(target.max)
        return out to (target.min + replacement.length)
    }

    /** 全部替换：返回（新文本，替换次数）。零命中返回 `(text, 0)`。 */
    fun replaceAll(text: String, matches: List<TextRange>, replacement: String): Pair<String, Int> {
        if (matches.isEmpty()) return text to 0
        val sb = StringBuilder(text.length + matches.size * replacement.length)
        var last = 0
        matches.forEach { m ->
            sb.append(text, last, m.min).append(replacement)
            last = m.max
        }
        sb.append(text, last, text.length)
        return sb.toString() to matches.size
    }

    private fun isWholeWord(text: String, start: Int, end: Int): Boolean {
        fun isWord(c: Char) = c.isLetterOrDigit() || c == '_'
        val before = start > 0 && isWord(text[start - 1])
        val after = end < text.length && isWord(text[end])
        return !before && !after
    }
}

/**
 * 离开编辑页的决策（0.1.27 t22）—— **纯函数**。
 *
 * 顶栏返回 / 系统返回键 / 返回手势三个入口**都只调它**（用户硬要求）。
 * 阶段直接用 `editor-core` 的 [EditorPhase]（不另造镜像枚举，两套会漂）。
 * 把"返回会不会丢东西"的判断从 Composable 里抽出来，才能用单测钉住
 * 「无修改只弹一次 / 有修改必须问 / 冲突不许直接走」三条。
 */
object EditorLeave {

    /** 决策结果。 */
    sealed interface Verdict {
        /** 可以直接离开：只 `popOnce()` 一次。 */
        data object Pop : Verdict

        /**
         * 有未保存内容：显示对话框。
         *
         * @property allowSave `false` ⇒ 对话框**只给「放弃 / 继续编辑」**，不给「保存并返回」。
         *   两种情况必须 `false`（队长裁决）：
         *   - 打开失败（`FAILED`）却已有输入 ⇒ 保存必然失败，给保存按钮是骗用户；
         *   - 部分预览（`PARTIAL_PREVIEW`）⇒ 用户原话「严禁允许用截断文本覆盖原文件」；
         *   - 待手选编码（`NEEDS_CHARSET`）⇒ 正文暂空，没有可保存的东西。
         */
        data class Ask(val allowSave: Boolean) : Verdict

        /** 保存状态是冲突：必须先在冲突对话框里选，不能直接离开。 */
        data object Conflict : Verdict
    }

    /**
     * @param dirty 正文在最近一次确认落盘之后变过。
     * @param phase 编辑器阶段（见 [Verdict.Ask] 两种禁保存的情况）。
     * @param saveStateConflict 当前是否处于保存冲突。
     *
     * ## ⚠️ `FAILED` **不**等于"可以直接走"
     *
     * 只有 `!dirty` 才直接 Pop。打开失败后用户**可能已经敲了字**（草稿恢复、或先输入再打开失败），
     * 那些字是用户的劳动成果 ⇒ 仍要问，只是**不给保存**。
     */
    fun decide(dirty: Boolean, phase: EditorPhase, saveStateConflict: Boolean): Verdict = when {
        saveStateConflict -> Verdict.Conflict
        !dirty -> Verdict.Pop
        else -> Verdict.Ask(allowSave = saveAllowedIn(phase))
    }

    /**
     * 保存入口在该阶段是否可用。
     * `PARTIAL_PREVIEW`（严禁覆盖截断文本）/ `NEEDS_CHARSET`（正文暂空）/ `FAILED` 恒禁用，
     * 原因由调用方按阶段给文案。
     */
    fun saveAllowedIn(phase: EditorPhase): Boolean = when (phase) {
        EditorPhase.PARTIAL_PREVIEW, EditorPhase.NEEDS_CHARSET, EditorPhase.FAILED -> false
        EditorPhase.IDLE, EditorPhase.LOADING, EditorPhase.EDITABLE, EditorPhase.READ_ONLY -> true
    }

    /**
     * 「保存并返回」之后的去向：**保存后仍 dirty ⇒ 留在原页**（用户硬要求）。
     * 这一条把"保存失败留在原页"从一句口头承诺变成可断言的返回值。
     */
    fun afterSaveAndLeave(stillDirty: Boolean, conflict: Boolean): Verdict =
        if (conflict) Verdict.Conflict else if (stillDirty) Verdict.Ask(allowSave = true) else Verdict.Pop
}

