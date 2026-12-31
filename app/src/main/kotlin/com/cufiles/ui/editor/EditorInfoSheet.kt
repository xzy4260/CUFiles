package com.cufiles.ui.editor

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import top.yukonga.miuix.kmp.utils.PagerGestureNestedScrollConnection
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.pagerGestureOverride
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cufiles.core.LineEndingStyle
import com.cufiles.core.TextEncoding
import com.cufiles.core.editor.*
import com.cufiles.data.FileEntry
import com.cufiles.ui.Dimens
import com.cufiles.ui.browser.FileEntryIcon
import com.cufiles.ui.components.*
import com.cufiles.ui.glass.*
import java.nio.charset.Charset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val newlines = linkedMapOf(LineEndingStyle.Crlf to "Windows (CRLF)", LineEndingStyle.Cr to "macOS (CR)",
    LineEndingStyle.Lf to "Unix-like (LF)")

private val encodings by lazy {
    val first = listOf("UTF-8", "UTF-16LE", "UTF-16BE", "UTF-32LE", "UTF-32BE", "GB18030", "GBK", "GB2312", "Big5",
        "Shift_JIS", "EUC-JP", "EUC-KR", "ISO-8859-1", "windows-1252")
    (first.mapNotNull(TextEncoding::charsetOrNull) + Charset.availableCharsets().values).distinctBy { it.name() }
}

@Suppress("DEPRECATION")
@Composable
private fun DocumentHeading(entry: FileEntry, compact: Boolean) {
    val colors = MiuixTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = if (compact) 4.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        FileEntryIcon(entry, if (compact) 32.dp else 43.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(entry.name, style = MiuixTheme.textStyles.title4, fontWeight = FontWeight.SemiBold,
                maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { contentDescription = "文件名" })
            Text(entry.path, style = MiuixTheme.textStyles.footnote1, color = colors.onSurface.copy(alpha = .64f),
                modifier = Modifier.semantics { contentDescription = "文件路径" }, maxLines = if (compact) 1 else 3,
                overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = { clipboard.setText(AnnotatedString(entry.path)) }) {
            CuIcon(CuSymbols.copy, "复制文件路径", tint = colors.onSurfaceVariantSummary, size = 19.dp)
        }
    }
}

@Composable
internal fun BoxScope.EditorInfoSheet(entry: FileEntry, page: EditorPageState, doc: LoadedDocument, format: EditorFormat,
                                      phase: EditorPhase, saving: Boolean, apply: (EditorFormat, Boolean) -> Unit) {
    val close = { page.infoOpen = false }
    val host = LocalCuGlassMenuBackdropHost.current
    val backdrop = remember(host) { host?.let { CuGlassDropdownBackdrop(it.backdrop) } }
    CuBottomSheet(show = page.infoOpen, title = null, modifier = Modifier.operationHandle(), onDismissRequest = close) {
        val pager = rememberPagerState { 2 }
        val undecoded = phase == EditorPhase.NEEDS_CHARSET
        val enabled = !saving && (phase == EditorPhase.EDITABLE || undecoded)
        val available by produceState(listOf(format.charset)) { value = withContext(Dispatchers.IO) { encodings } }
        var charset by remember(format, undecoded) {
            mutableStateOf(if (undecoded) TextEncoding.charsetOrNull("GB18030") ?: format.charset else format.charset)
        }
        var ending by remember(format) { mutableStateOf(format.ending) }
        var reread by remember(charset) { mutableStateOf(false) }
        val hasBom = when (charset) {
            doc.charset -> doc.keepsBom
            format.charset -> format.withBom
            else -> TextEncoding.bomFor(charset) != null && (doc.keepsBom || charset.name().startsWith("UTF-16") || charset.name().startsWith("UTF-32"))
        }
        val next = EditorFormat(charset, ending, hasBom)
        val options = remember(available, charset) { if (charset in available) available else listOf(charset) + available }
        val endings = remember(format) { if (format.ending == LineEndingStyle.Mixed) newlines + (LineEndingStyle.Mixed to "保留混合换行") else newlines }
        val choices = remember(options) { options.map { it.name() } }
        BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding()) {
            val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
            val compact = maxHeight < 480.dp
            val height = (461.dp + 205.dp * (scale - 1)).coerceAtMost(maxHeight * .94f)
            Column(Modifier.fillMaxWidth().height(height).padding(horizontal = Dimens.screenHorizontalPadding).padding(bottom = 10.dp)) {
                DocumentHeading(entry, compact)
                CuInfoTabs(remember { listOf("信息", "统计") }, pager, height = if (compact) 38.dp else 44.dp)
                val fling = PagerDefaults.flingBehavior(state = pager, snapAnimationSpec = PagerNavigationSpringSpec)
                HorizontalPager(state = pager, flingBehavior = fling, userScrollEnabled = false,
                    pageNestedScrollConnection = PagerGestureNestedScrollConnection,
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(vertical = 12.dp).pagerGestureOverride(pager, fling)
                    .clip(RoundedCornerShape(Dimens.paneCardCornerRadius)), pageSpacing = Dimens.screenHorizontalPadding,
                    verticalAlignment = Alignment.Top, beyondViewportPageCount = 1) { tab ->
                    Column(Modifier.fillMaxSize().overScrollVertical().verticalScroll(rememberScrollState(), overscrollEffect = null), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (tab == 0) {
                            Card(Modifier.fillMaxWidth(), cornerRadius = Dimens.paneCardCornerRadius) {
                                CuGlassDropdownPreference(items = choices, title = "编码格式", selectedIndex = options.indexOf(charset),
                                    onSelectedIndexChange = { charset = options[it] }, enabled = enabled, backdropHost = backdrop,
                                    summary = if (undecoded) "请选择读取编码" else null)
                                HorizontalDivider(Modifier.padding(horizontal = Dimens.cardInsidePadding),
                                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = .08f))
                                CuGlassDropdownPreference(items = endings.values.toList(), title = "换行符", selectedIndex = endings.keys.indexOf(ending),
                                    onSelectedIndexChange = { ending = endings.keys.elementAt(it) }, enabled = enabled, backdropHost = backdrop)
                            }
                            if (undecoded) {
                                val sample by produceState("", charset) {
                                    value = withContext(Dispatchers.Default) {
                                        TextEncoding.strictDecode(TextEncoding.stripBom(doc.rawBytes), charset).getOrNull()?.take(180)
                                            ?: "当前编码无法读取此文件"
                                    }
                                }
                                Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(Dimens.cardInsidePadding)) {
                                    Text(sample, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MiuixTheme.textStyles.body2)
                                }
                            } else if (!page.buffer.textChanged && charset != format.charset) {
                                Card(Modifier.fillMaxWidth()) {
                                    SwitchPreference(title = "按此编码重新读取", checked = reread, onCheckedChange = { reread = it },
                                        summary = "关闭时保留正文，保存时转换编码")
                                }
                            } else {
                                Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = Dimens.cardInsidePadding, vertical = 6.dp)) {
                                    DetailValue("字节顺序标记", if (hasBom) "BOM" else "无")
                                    DetailValue("文件状态", when {
                                        !enabled -> "只读"
                                        next != format || page.buffer.dirty -> "未保存"
                                        else -> "已保存"
                                    })
                                }
                            }
                        } else {
                            Statistics(page.buffer.text, doc, next, reread || undecoded)
                        }
                    }
                }
                Button(onClick = { if (enabled) apply(next, reread); close() }, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColorsPrimary()) { Text("确定") }
            }
        }
    }
}

@Composable
private fun Statistics(text: String, doc: LoadedDocument, format: EditorFormat, reread: Boolean) {
    val stats by produceState<EditorStatistics?>(null, text, format, reread) {
        value = withContext(Dispatchers.Default) {
            val content = if (reread) TextEncoding.strictDecode(TextEncoding.stripBom(doc.rawBytes), format.charset).getOrNull() else text
            content?.let { editorStatistics(it, format, doc.text) }
        }
    }
    val values = stats
    if (values == null) {
        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            if (reread) Text("请选择能正确读取文件的编码") else CircularProgressIndicator(size = 22.dp)
        }
        return
    }
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(horizontal = Dimens.cardInsidePadding, vertical = 6.dp)) {
        DetailValue("字节数", values.bytes?.toString() ?: "当前编码无法表示正文")
        DetailValue("字符数", values.characters.toString())
        DetailValue("单词数", values.words.toString())
        DetailValue("中文数", values.han.toString())
        DetailValue("总行数", values.lines.toString())
    }
    if (!doc.rawBytesLoaded) Text("仅统计已加载的部分", style = MiuixTheme.textStyles.footnote1)
}

@Composable
private fun DetailValue(label: String, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 43.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = MiuixTheme.colorScheme.onSurface.copy(alpha = .71f), style = MiuixTheme.textStyles.body2)
        Spacer(Modifier.weight(1f))
        Text(value, style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.Medium)
    }
}
