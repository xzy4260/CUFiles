package com.cufiles.ui.editor

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import com.cufiles.core.editor.EditorBuffer
import com.cufiles.ui.Dimens
import com.cufiles.ui.components.CuSymbols
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.hasFocusReassignBug

internal data class SearchFlags(val regex: Boolean = false, val whole: Boolean = false, val case: Boolean = false)

/** 仅保留起止偏移，避免高频单字符命中时为每一项分配对象。 */
internal class EditorMatches(private val positions: IntArray, val count: Int) {
    operator fun get(index: Int) = TextRange(positions[2 * index], positions[2 * index + 1])
    fun atOrAfter(offset: Int): Int {
        if (count == 0) return -1
        var lo = 0
        var hi = count
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (positions[mid * 2] < offset) lo = mid + 1 else hi = mid
        }
        return if (lo == count) 0 else lo
    }

    companion object {
        val Empty = EditorMatches(IntArray(0), 0)
        fun scan(text: String, query: String, flags: SearchFlags, checkActive: () -> Unit = {}): EditorMatches {
            if (query.isEmpty()) return Empty
            val pattern = if (flags.regex) query else Pattern.quote(query)
            val options = if (flags.case) 0 else Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
            val matcher = Pattern.compile(pattern, options).matcher(text)
            var offsets = IntArray(64)
            var count = 0
            fun word(c: Int) = Character.isLetterOrDigit(c) || c == '_'.code ||
                Character.getType(c) == Character.NON_SPACING_MARK.toInt() ||
                Character.getType(c) == Character.COMBINING_SPACING_MARK.toInt()
            fun splitsPair(offset: Int) = offset in 1 until text.length &&
                text[offset].isLowSurrogate() && text[offset - 1].isHighSurrogate()
            var iterations = 0
            while (matcher.find()) {
                if (iterations++ % 512 == 0) checkActive()
                val start = matcher.start()
                val end = matcher.end()
                if (splitsPair(start) || splitsPair(end)) continue
                if (flags.whole && ((start > 0 && word(text.codePointBefore(start))) ||
                    (end < text.length && word(text.codePointAt(end))))) continue
                if (count * 2 == offsets.size) offsets = offsets.copyOf(offsets.size * 2)
                offsets[count * 2] = start
                offsets[count * 2 + 1] = end
                count++
            }
            return EditorMatches(offsets, count)
        }
    }
}

@Stable
internal class EditorFindPanelState(query: String = "", private val prefs: SharedPreferences? = null) {
    var query by mutableStateOf(query)
        private set
    var flags by mutableStateOf(SearchFlags(prefs?.getBoolean("regex", false) == true,
        prefs?.getBoolean("whole", false) == true, prefs?.getBoolean("case", false) == true))
        private set
    var expanded by mutableStateOf(false)
    var replacement by mutableStateOf("")
    var replacing by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var noMatchFeedback by mutableStateOf(false)
        private set
    var index by mutableIntStateOf(-1)
        private set
    var matches by mutableStateOf(EditorMatches.Empty)
        private set
    private var scannedText: String? = null
    fun matchesText(text: String) = scannedText == text
    val current: TextRange? get() = if (expanded && index in 0 until matches.count) matches[index] else null

    fun editQuery(value: String) { if (query != value) { query = value; clear() } }
    fun configure(value: SearchFlags) {
        if (flags == value) return
        flags = value
        prefs?.edit()?.putBoolean("regex", value.regex)?.putBoolean("whole", value.whole)?.putBoolean("case", value.case)?.apply()
        clear()
    }
    fun clear() { index = -1; matches = EditorMatches.Empty; scannedText = null; busy = false; error = null; noMatchFeedback = false }
    fun acknowledgeNoMatch() { noMatchFeedback = false }
    fun counterText() = when {
        noMatchFeedback -> "无匹配"
        matches.count == 0 -> ""
        else -> "${index + 1} / ${matches.count}"
    }
    fun update(text: String, selection: TextRange) = publish(text, EditorMatches.scan(text, query, flags), selection)
    fun publish(text: String, results: EditorMatches, selection: TextRange) {
        scannedText = text
        matches = results
        noMatchFeedback = query.isNotEmpty() && results.count == 0
        index = results.atOrAfter(selection.min)
        busy = false
    }
    fun navigate(buffer: EditorBuffer, amount: Int) {
        if (matches.count == 0 || busy || !matchesText(buffer.text)) return
        index = (index + amount + matches.count) % matches.count
        buffer.setSelection(matches[index])
    }
}

@Composable
internal fun SearchDocument(find: EditorFindPanelState, buffer: EditorBuffer) {
    if (!find.expanded) return
    val query = find.query
    val flags = find.flags
    val text = buffer.text
    LaunchedEffect(query, flags, text) {
        find.clear()
        find.busy = query.isNotEmpty()
        if (query.isEmpty()) return@LaunchedEffect
        delay(110)
        try {
            val result = withContext(Dispatchers.Default) { EditorMatches.scan(text, query, flags) { ensureActive() } }
            ensureActive()
            if (query != find.query || flags != find.flags || text != buffer.text || !find.expanded) return@LaunchedEffect
            find.publish(buffer.text, result, buffer.selection)
            find.current?.let(buffer::setSelection)
        } catch (_: PatternSyntaxException) {
            find.error = "正则表达式有误"
        } catch (_: StackOverflowError) {
            find.error = "表达式过于复杂"
        } finally { if (isActive) find.busy = false }
    }
}

@Composable
internal fun FindReplacePanel(page: EditorPageState, onClose: () -> Unit) {
    val find = page.find
    val colors = MiuixTheme.colorScheme
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val flags = find.flags
    fun go(amount: Int) { focus.clearFocus(); find.navigate(page.buffer, amount) }
    LaunchedEffect(Unit) { withFrameNanos { }; requester.requestFocus() }
    Column(Modifier.fillMaxWidth().padding(horizontal = Dimens.paneCardInset)) {
        Row(Modifier.fillMaxWidth().height(Dimens.topBarHeight), verticalAlignment = Alignment.CenterVertically) {
            // On API 24–27 Miuix disables a collapsed input, even when it is in a visible toolbar.
            InputField(query = find.query, onQueryChange = find::editQuery,
                expanded = hasFocusReassignBug && find.expanded, onExpandedChange = {},
                label = "搜索文本", onSearch = { go(0) }, color = colors.surfaceContainer,
                leadingIcon = { Spacer(Modifier.width(Dimens.cardInsidePadding)) },
                modifier = Modifier.weight(1f).padding(start = 6.dp).height(41.dp).focusRequester(requester).semantics { contentDescription = "搜索文本" })
            EditorAction(CuSymbols.search, "搜索", accented = true, onClick = { go(0) })
            EditorAction(CuSymbols.cancel, "关闭搜索", onClick = onClose)
        }
        Row(Modifier.fillMaxWidth().height(34.dp).padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            EditorAction(CuSymbols.back, "上个", find.matches.count > 0, 90f, compact = true) { go(-1) }
            EditorAction(CuSymbols.forward, "下个", find.matches.count > 0, 90f, compact = true) { go(1) }
            Spacer(Modifier.padding(horizontal = 4.dp).size(1.dp, 12.dp).background(colors.onSurface.copy(alpha = .17f)))
            EditorMore(listOf(
                DropdownItem(text = "正则表达式", selected = flags.regex, onClick = { find.configure(flags.copy(regex = !flags.regex)) }),
                DropdownItem(text = "全词匹配", selected = flags.whole, onClick = { find.configure(flags.copy(whole = !flags.whole)) }),
                DropdownItem(text = "区分大小写", selected = flags.case, onClick = { find.configure(flags.copy(case = !flags.case)) }),
            ), compact = true)
            Spacer(Modifier.weight(1f))
            if (find.current != null) Text("${find.index + 1} / ${find.matches.count}", color = colors.onPrimaryContainer,
                style = MiuixTheme.textStyles.footnote2, fontWeight = FontWeight.Medium,
                modifier = Modifier.background(colors.primaryContainer, RoundedCornerShape(7.dp)).padding(horizontal = 7.dp, vertical = 2.dp))
            Text(find.error ?: if (find.busy) "搜索中…" else "匹配 ${find.matches.count} 项",
                color = if (find.error != null) colors.error else colors.onSurface.copy(alpha = .65f),
                style = MiuixTheme.textStyles.footnote1, modifier = Modifier.padding(start = 9.dp, end = 6.dp))
        }
        if (find.replacing) Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            InputField(find.replacement, { find.replacement = it; if (find.current != null) find.error = null },
                onSearch = { page.replace(false) }, expanded = hasFocusReassignBug && find.replacing,
                onExpandedChange = {}, label = "替换为", leadingIcon = { Spacer(Modifier.width(16.dp)) }, modifier = Modifier.weight(1f).height(38.dp))
            Button(onClick = { page.replace(false) }, enabled = find.current != null, minHeight = 36.dp, insideMargin = PaddingValues(8.dp)) { Text("替换") }
            Button(onClick = { page.replace(true) }, enabled = find.current != null, minHeight = 36.dp, insideMargin = PaddingValues(8.dp)) { Text("全部") }
        }
    }
}
