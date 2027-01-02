package com.cufiles.ui.open

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cufiles.data.humanSize
import com.cufiles.ui.browser.FileEntryIcon
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.components.FileKind
import com.cufiles.ui.media.MediaLoadingIndicator
import com.cufiles.ui.settings.SettingsCard
import com.cufiles.ui.settings.SettingsCardHorizontalOutset
import java.util.Date
import java.util.Locale
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.OpenWithOtherApp
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.cufiles.ui.settings.ReadingScaffold
import com.cufiles.ui.settings.settingsPageScroll

@Composable
internal fun DetailsPage(info: IncomingInfo?, facts: FileFacts?, error: String?, list: LazyListState,
                         busy: Boolean, saving: Boolean, onBack: () -> Unit, retry: () -> Unit, locate: () -> Unit,
                         open: (BuiltIn) -> Unit, saveAs: () -> Unit,
                         cancel: () -> Unit, choose: (TargetSection) -> Unit, preview: () -> Unit,
                         digests: Map<String, String>?, expanded: Boolean, toggle: () -> Unit, calculate: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val modified = remember(info) { info?.entry?.lastModified?.takeIf { it > 0 }?.let {
        DateFormat.format("yyyy-MM-dd HH:mm:ss", Date(it)).toString()
    } }
    ReadingScaffold("文件详情", onBack) { padding, behavior ->
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            contentAlignment = Alignment.TopCenter) {
            if (info == null) {
                Column(Modifier.align(Alignment.Center).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (error == null) MediaLoadingIndicator(size = 30.dp)
                    else {
                        CuIcon(CuSymbols.statusError, null, tint = colors.error, size = 44.dp)
                        Text("无法打开文件", style = styles.title3)
                        Text(error, color = colors.onSurfaceVariantSummary, textAlign = TextAlign.Center)
                        Button(onClick = retry, colors = ButtonDefaults.buttonColorsPrimary()) { Text("重试") }
                    }
                }
            } else {
                val entry = info.entry
                val format = info.format
                val title = format.label + if (format.kind == FileKind.UNKNOWN) "" else "信息"
                val general = remember(info, modified) { linkedMapOf(
                    "文件大小" to if (entry.size >= 0) "%,d 字节".format(Locale.getDefault(), entry.size) else "来源未提供",
                    "修改时间" to (modified ?: "来源未提供"),
                    "文件来源" to info.source,
                    "MIME 类型" to format.mime,
                    "访问权限" to if (entry.permissions.writable) "可读写" else "只读",
                ).apply {
                    info.file?.let { put("原始路径", it.absolutePath) }
                    if (entry.extension.isNotBlank() && entry.extension != format.extension) put("原扩展名", entry.extension)
                } }
                LazyColumn(state = list, modifier = Modifier.widthIn(max = 720.dp).fillMaxSize().settingsPageScroll(behavior),
                    overscrollEffect = null, contentPadding = PaddingValues(top = padding.calculateTopPadding() + 6.dp,
                        bottom = padding.calculateBottomPadding() + 24.dp)) {
                    item("summary") {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 26.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            val bitmap = facts?.preview
                            if (bitmap == null) {
                                Box(Modifier.size(86.dp).squircleSurface(colors.surfaceContainer, 24.dp),
                                    contentAlignment = Alignment.Center) { FileEntryIcon(entry, 52.dp) }
                            } else {
                                val image = format.kind == FileKind.IMAGE
                                val area = if (image || format.kind == FileKind.VIDEO) Modifier.size(160.dp, 100.dp) else Modifier.size(86.dp)
                                val video = format.kind == FileKind.VIDEO
                                Image(bitmap.asImageBitmap(), if (image) "查看图片" else if (video) "播放视频" else null,
                                    modifier = area.squircleClip(18.dp).then(if (image || video) Modifier.clickable(enabled = !busy, role = Role.Button, onClick = preview) else Modifier),
                                    contentScale = ContentScale.Crop)
                            }
                            Spacer(Modifier.height(14.dp))
                            SelectionContainer {
                                Text(entry.name, style = styles.title3, color = colors.onSurface, textAlign = TextAlign.Center,
                                    fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                            }
                            Spacer(Modifier.height(6.dp))
                            val ext = format.extension.uppercase(Locale.ROOT).take(18)
                            val caption = listOf(format.label, ext, entry.displaySize()).filter(String::isNotBlank).joinToString("  ·  ")
                            Text(caption, style = styles.footnote1, color = colors.onSurfaceVariantSummary,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(16.dp))
                            QuickActions(facts?.direct, !busy, saveAs, open)
                            if (facts?.direct == BuiltIn.ARCHIVE && info.file == null) {
                                Text("浏览时会保存副本到下载目录", style = styles.footnote1,
                                    color = colors.onSurfaceVariantSummary, modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                    }
                    item("metadata") {
                        SettingsCard {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CuIcon(CuSymbols.info, null, tint = colors.primary, size = 20.dp)
                                Text(title, style = styles.body1, fontWeight = FontWeight.Medium, color = colors.onSurface)
                                if (facts == null) MediaLoadingIndicator(size = 16.dp)
                            }
                            val fields = facts?.fields.orEmpty().entries.toList()
                            val compact = (fields.take(3).map { it.key to it.value } +
                                listOf("修改时间" to general.getValue("修改时间"), "文件来源" to info.source))
                            for ((key, value) in compact) FactRow(key, value)
                            AnimatedVisibility(expanded) {
                                Column {
                                    for ((key, value) in fields.drop(3)) FactRow(key, value)
                                    for ((key, value) in general) if (key != "文件来源" && key != "修改时间") FactRow(key, value)
                                    if (digests == null) {
                                        TextButton(text = "计算 MD5 和 SHA-256", enabled = !busy, onClick = calculate,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth())
                                    } else for ((key, value) in digests) FactRow(key, value)
                                }
                            }
                            facts?.note?.let {
                                Text(it, style = styles.footnote1, color = colors.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                            }
                            HorizontalDivider(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp), color = colors.dividerLine)
                            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = toggle).padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                                Text(if (expanded) "收起详情" else "查看全部信息", color = colors.primary, style = styles.body2)
                                Spacer(Modifier.width(5.dp))
                                CuIcon(CuSymbols.chevronForward, null, tint = colors.primary, size = 14.dp,
                                    rotation = if (expanded) -90f else 90f)
                            }
                        }
                    }
                    item("actions") {
                        Text("打开方式", modifier = Modifier.padding(start = SettingsCardHorizontalOutset + 16.dp, top = 6.dp, bottom = 8.dp),
                            style = styles.subtitle, color = colors.onBackgroundVariant)
                        SettingsCard {
                            val direct = info.file != null
                            ActionRow("打开文件目录", CuSymbols.folder, !busy, if (direct) null else "仅获单文件访问权，保存副本并打开下载目录", locate)
                            ActionDivider()
                            ActionRow("使用内置应用打开", CuSymbols.gridView, !busy) { choose(TargetSection.INTERNAL) }
                            ActionDivider()
                            ActionRow("使用其他应用打开", MiuixIcons.Symbol.OpenWithOtherApp, !busy) { choose(TargetSection.EXTERNAL) }
                        }
                    }
                }
            }
            if (busy) {
                Row(Modifier.align(Alignment.BottomCenter).padding(bottom = padding.calculateBottomPadding())
                    .padding(12.dp).squircleSurface(colors.surfaceContainerHigh, 18.dp)
                    .padding(horizontal = 18.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MediaLoadingIndicator(size = 18.dp)
                    Text(if (saving) "正在保存文件…" else "正在准备文件…", color = colors.onSurface)
                    TextButton(text = "取消", onClick = cancel)
                }
            }
        }
    }
}

@Composable
private fun QuickActions(tool: BuiltIn?, enabled: Boolean, saveAs: () -> Unit, open: (BuiltIn) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val margin = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
    val save: @Composable (Modifier) -> Unit = { modifier ->
        Button(onClick = saveAs, enabled = enabled, modifier = modifier, minWidth = 0.dp, insideMargin = margin,
            colors = ButtonDefaults.buttonColors(color = colors.surfaceContainer, contentColor = colors.primary)) {
            CuIcon(CuSymbols.saveAs, null, size = 19.dp)
            Spacer(Modifier.width(6.dp))
            Text("保存为", style = MiuixTheme.textStyles.button)
        }
    }
    if (tool == null) {
        save(Modifier.widthIn(min = 148.dp))
        return
    }
    val label = when (tool) {
        BuiltIn.APK -> "以 APK 信息打开"
        BuiltIn.ARCHIVE -> "以压缩包浏览器打开"
        else -> "以${tool.title}打开"
    }
    val launch: @Composable (Modifier) -> Unit = { modifier ->
        Button(onClick = { open(tool) }, enabled = enabled, modifier = modifier, minWidth = 0.dp,
            insideMargin = margin, colors = ButtonDefaults.buttonColorsPrimary()) {
            Text(label, style = MiuixTheme.textStyles.button, textAlign = TextAlign.Center)
        }
    }
    BoxWithConstraints(Modifier.widthIn(max = 440.dp).fillMaxWidth()) {
        val gap = Arrangement.spacedBy(12.dp)
        if (maxWidth < 280.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Column(verticalArrangement = gap) {
                launch(Modifier.fillMaxWidth())
                save(Modifier.fillMaxWidth())
            }
        } else {
            Row(horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
                save(Modifier.weight(1f))
                launch(Modifier.weight(1.65f))
            }
        }
    }
}

@Composable
private fun FactRow(label: String, value: String) {
    val colors = MiuixTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, color = colors.onSurfaceVariantSummary, style = MiuixTheme.textStyles.body2, modifier = Modifier.widthIn(max = 112.dp))
        SelectionContainer(Modifier.weight(1f)) {
            Text(value, color = colors.onSurface, style = MiuixTheme.textStyles.body2, textAlign = TextAlign.End,
                modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ActionDivider() {
    HorizontalDivider(Modifier.padding(start = 58.dp, end = 16.dp), color = MiuixTheme.colorScheme.dividerLine)
}

@Composable
private fun ActionRow(title: String, symbol: VariableSymbol, enabled: Boolean, summary: String? = null, action: () -> Unit) {
    ArrowPreference(title = title, summary = summary, enabled = enabled, onClick = action,
        startAction = { CuIcon(symbol, null, tint = MiuixTheme.colorScheme.primary, size = 26.dp, modifier = Modifier.padding(end = 6.dp)) })
}
