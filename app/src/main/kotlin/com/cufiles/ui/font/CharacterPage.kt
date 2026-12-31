package com.cufiles.ui.font

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cufiles.ui.glass.CuGlassDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

private fun codeLabel(cp: Int) = cp.toString(16).uppercase().padStart(4, '0')
private fun character(cp: Int) = String(Character.toChars(cp))
private fun controlName(cp: Int): String? = when (cp) {
    0 -> "NUL"
    9 -> "TAB"
    10 -> "LF"
    13 -> "CR"
    32 -> "SP"
    else -> if (Character.isISOControl(cp) || cp == 0xfffe || cp == 0xffff) "CTRL" else null
}

@Composable
private fun Glyph(face: FontFace, type: FontType?, cp: Int, size: Float) {
    val mark = controlName(cp)
    if (mark == null) FontSample(face, type, character(cp), size, Modifier.fillMaxWidth(), center = true, lines = 1)
    else Box(Modifier.height((size * 1.38f).dp), contentAlignment = Alignment.Center) {
        Text(mark, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote1)
    }
}
private val groups = linkedMapOf<String, (Int) -> Boolean>(
    "全部" to { true }, "汉字" to { it in 0x3400..0x9fff || it in 0xf900..0xfaff || it in 0x20000..0x323af },
    "拉丁" to { it in 65..90 || it in 97..122 || it in 0xc0..0x024f || it in 0x1e00..0x1eff },
    "数字" to { Character.isDigit(it) }, "符号" to { Character.getType(it) in 20..30 },
    "假名" to { it in 0x3040..0x30ff }, "韩文" to { it in 0xac00..0xd7af || it in 0x1100..0x11ff },
    "私用区" to { it in 0xe000..0xf8ff || it in 0xf0000..0xffffd || it in 0x100000..0x10fffd },
)

internal fun filterCharacters(points: IntArray, group: String, query: String): IntArray {
    if (query.isNotEmpty()) {
        val s = query.trim()
        val hex = s.startsWith("U+", true) || s.startsWith("0x", true)
        val wanted = if (hex) s.drop(2).toIntOrNull(16)?.let(::intArrayOf) ?: intArrayOf() else codePoints(query).distinct().toIntArray()
        return wanted.filter { points.binarySearch(it) >= 0 }.toIntArray()
    }
    if (group == "全部") return points
    val matches = groups.getValue(group)
    val result = IntArray(points.size)
    var used = 0
    for (cp in points) if (matches(cp)) result[used++] = cp
    return result.copyOf(used)
}

@Composable
internal fun CharacterPage(face: FontFace, type: FontType?) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val search = rememberTextFieldState()
    val query = search.text.toString()
    var group by rememberSaveable(face.index) { mutableStateOf("全部") }
    var selected by remember { mutableStateOf<Int?>(null) }
    val scroll = rememberLazyGridState()
    val data by produceState(face.points, group, query, face) {
        value = withContext(Dispatchers.Default) { filterCharacters(face.points, group, query) }
    }
    LaunchedEffect(Unit) { snapshotFlow { group to search.text.toString() }.drop(1).collect { scroll.scrollToItem(0) } }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        TextField(state = search, inputTransformation = InputTransformation.maxLengthReject(256), label = "查找字符或码位，如 U+4E00",
            colors = TextFieldDefaults.textFieldColors(backgroundColor = colors.surfaceContainer, labelColor = colors.onSurfaceVariantSummary),
            lineLimits = TextFieldLineLimits.SingleLine, useLabelAsPlaceholder = true, insideMargin = DpSize(14.dp, 10.dp),
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
        LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(groups.keys.toList()) { label -> Choice(label, group == label && query.isEmpty()) {
                focus.clearFocus(); search.edit { replace(0, length, "") }; group = label
            } }
        }
        Text("${data.size} / ${face.points.size} 个字符  ·  ${if (face.unicode) "Unicode" else "字体原始编码"}",
            style = styles.footnote1, color = colors.onSurfaceVariantSummary, modifier = Modifier.padding(10.dp))
        if (data.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(if (face.points.isEmpty()) "未找到可用的字符映射" else "没有匹配的字符", color = colors.onSurfaceVariantSummary)
            }
        } else {
            LazyVerticalGrid(columns = GridCells.Adaptive(64.dp), state = scroll, modifier = Modifier.weight(1f).overScrollVertical(),
                overscrollEffect = null, horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(data.size, key = { data[it] }) { i ->
                    val cp = data[i]
                    Card(modifier = Modifier.fillMaxWidth(), cornerRadius = 14.dp, insideMargin = PaddingValues(0.dp)) {
                        Column(Modifier.fillMaxWidth().clickable { focus.clearFocus(); selected = cp }.padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Glyph(face, type, cp, 28f)
                            Text(codeLabel(cp), style = styles.footnote1, color = colors.onSurfaceVariantSummary, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
    selected?.let { cp ->
        val label = (if (face.unicode) "U+" else "0x") + codeLabel(cp)
        var visible by remember(cp) { mutableStateOf(true) }
        CuGlassDialog(show = visible, title = label, summary = null, centered = true,
            onDismissRequest = { visible = false }, onDismissFinished = { selected = null }) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Glyph(face, type, cp, 72f)
                if (face.unicode) Character.getName(cp)?.let { Text(it, style = styles.footnote1, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariantSummary) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(modifier = Modifier.weight(1f), onClick = { visible = false }) { Text("关闭") }
                    Button(modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColorsPrimary(), onClick = {
                        val clip = context.getSystemService(ClipboardManager::class.java)
                        clip.setPrimaryClip(ClipData.newPlainText(label, if (face.unicode) character(cp) else label))
                        visible = false
                    }) { Text(if (face.unicode) "复制字符" else "复制编码") }
                }
            }
        }
    }
}
