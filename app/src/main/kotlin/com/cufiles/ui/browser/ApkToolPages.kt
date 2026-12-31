package com.cufiles.ui.browser

import android.media.MediaScannerConnection
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.core.FileLocation
import com.cufiles.core.SizeText
import com.cufiles.core.Slot
import com.cufiles.data.*
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.SinkFeedback

internal enum class ApkPage(val title: String, val status: String? = null) {
    INFO("安装包信息"), PERMISSIONS("声明权限"), MENU("功能"),
    SIGN("APK签名"), TRANSLATE("XML翻译模式"),
    OPTIMIZE("APK优化"), REPLACE("XML批量替换"),
    COEXIST("APK共存", "待开发"), OBFUSCATE("RES资源混淆", "未开放"),
    SLIM("RES资源精简"), RESTORE("RES反资源混淆", "未开放"),
    BYPASS("去除签名校验", "未开放"), DECRYPT("DEX字符串解密", "未开放"),
    REUSE("数据复用优化", "分析"), DEX_OBFUSCATE("DEX混淆对抗", "未开放"),
    INJECT("注入日志记录", "未开放"), DEX_SPLIT("DEX重新划分", "分析");

    val parent: ApkPage get() = when (this) {
        INFO, PERMISSIONS, MENU -> INFO
        else -> MENU
    }
}

@Composable
internal fun ApkMenu(scroll: ScrollState, reveal: () -> Float, open: (ApkPage) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val rows = remember { ApkPage.entries.drop(3).chunked(2) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tileHeight = ((maxHeight - 16.dp) / 7).coerceIn(52.dp, 74.dp)
        Card(modifier = Modifier.fillMaxWidth(), colors = apkCardColors(), insideMargin = PaddingValues(0.dp)) {
            Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(vertical = 6.dp)) {
                rows.forEachIndexed { row, pair ->
                    if (row != 0) HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = colors.onSurface.copy(alpha = .075f))
                    val distance = (rows.lastIndex - row) / rows.size.toFloat()
                    // 同行共用一个轻量图层。整个菜单只用一个时间源，不逐个启动动画。
                    Row(Modifier.fillMaxWidth().graphicsLayer {
                        val progress = ((reveal() - .28f * distance) / (1 - .28f * distance)).coerceIn(0f, 1f)
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                        alpha = progress
                        translationY = (1 - progress) * size.height * distance * .75f
                    }, verticalAlignment = Alignment.CenterVertically) {
                        pair.forEach { tool ->
                            Button(modifier = Modifier.weight(1f), minHeight = tileHeight, insideMargin = PaddingValues(0.dp),
                                cornerRadius = 12.dp, colors = ButtonDefaults.buttonColors(color = Color.Transparent),
                                indication = remember { SinkFeedback(sinkAmount = .96f) }, onClick = { open(tool) }) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.Center) {
                                    val pending = tool.status == "未开放" || tool.status == "待开发"
                                    Text(tool.title, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        color = if (pending) colors.onSurface.copy(alpha = .68f) else colors.onSurface)
                                    tool.status?.let { Text(it, style = MiuixTheme.textStyles.footnote2,
                                        color = if (pending) colors.onSurface.copy(alpha = .58f) else colors.primary) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class Report(val heading: String, val rows: List<Pair<String, String>>, val note: String)

private suspend fun analyze(page: ApkPage, file: File): Report {
    fun size(n: Long) = SizeText.formatSize(n)
    if (page == ApkPage.DEX_SPLIT) {
        val dex = ApkTools.dex(file)
        return Report("${dex.size} 个 DEX 文件", dex.map {
            it.name to "${size(it.bytes)}\n${it.classes} 个类 · ${it.methods} 个方法引用 · ${it.fields} 个字段引用"
        }, "按 DEX 头部读取计数。本版只提供划分前的统计和报告。")
    }
    val parts = ApkTools.entries(file)
    return when (page) {
        ApkPage.SLIM -> {
            val res = parts.filter { it.name.startsWith("res/") }
            val groups = res.groupBy { it.name.substringAfter('/').substringBefore('/') }
            Report("${res.size} 个资源文件 · ${size(res.sumOf { it.packed })}",
                groups.map { (key, files) -> Triple(key, files.size, files.sumOf { it.packed }) }
                    .sortedByDescending { it.third }.map { (folder, count, bytes) -> "res/$folder" to "$count 项 · ${size(bytes)}" },
                "按资源目录统计包内占用。未签名包可无损重压 PNG 图像数据，保留资源名、图像和九宫格信息。")
        }
        ApkPage.REUSE -> {
            val groups = ApkTools.repeated(file, parts)
            val extra = groups.sumOf { group -> group.sumOf { it.packed } - group.maxOf { it.packed } }
            Report("${groups.size} 组相同内容 · 重复占用 ${size(extra)}", groups.map { group ->
                "${group.size} 份 · 单份 ${size(group.first().bytes)}" to group.joinToString("\n") { it.name }
            }, "通过 SHA-256 核对重复内容。占用量为重复条目的压缩后大小，仅供优化评估。")
        }
        else -> {
            val rows = parts.groupBy { ApkTools.group(it.name) }.map { (key, files) ->
                key to "${files.size} 项 · 包内 ${size(files.sumOf { it.packed })} · 原始 ${size(files.sumOf { it.bytes })}"
            } + parts.sortedByDescending { it.packed }.take(15).map { it.name to size(it.packed) }
            Report("${parts.size} 个文件 · ${size(file.length())}", rows,
                "各分类占用及最大的 15 个文件。未签名包可以重新压缩并对齐；已签名包仅分析。")
        }
    }
}

@Composable
internal fun ApkToolPage(page: ApkPage, info: ApkPreviewData, signing: ApkSignature?, file: File,
                         downloads: File, browser: BrowserState?, message: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MiuixTheme.colorScheme
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    fun save(suffix: String, write: suspend (File) -> Unit) {
        if (busy) return
        busy = true
        failed = false
        result = null
        scope.launch {
            val notice = FileNotices.start("正在${page.title}", info.label)
            try {
                val dest = withContext(Dispatchers.IO) { ApkTools.publish(downloads, info.label, suffix, write) }
                result = "已保存到 Download/${dest.name}"
                notice.finish("Download/${dest.name}")
                MediaScannerConnection.scanFile(context, arrayOf(dest.path), null, null)
                val location = FileLocation.LocalPath.of(downloads.path)
                for (slot in Slot.entries) if (browser != null && browser.current(slot) == location) {
                    browser.markChanged(slot, location, setOf(dest.name))
                    browser.refreshPane(slot, preserveHighlights = true)
                }
                message("已保存 ${dest.name}")
            } catch (e: CancellationException) {
                notice.finish(info.label, cancelled = true); throw e
            } catch (e: Exception) {
                failed = true
                result = e.message?.take(180) ?: "保存失败，请检查存储空间和权限"
                notice.finish(result.orEmpty(), failed = true)
            } catch (_: LinkageError) {
                failed = true; result = "当前系统不支持该操作"; notice.finish(info.label, failed = true)
            } finally { busy = false }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().weight(1f)) {
            when (page) {
                ApkPage.SIGN -> {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        ApkRow("签名状态", signing?.status ?: "验证中…", signing?.debug == true)
                        signing?.certificates?.forEachIndexed { index, (name, digest) ->
                            PropertyRow("证书 ${index + 1}", name)
                            PropertyRow("SHA-256", digest)
                        }
                        ToolNote(if (signing?.unsigned == true)
                            "用本机 Android 密钥库的测试证书签名，生成独立 APK 副本。首次操作会创建密钥，卸载 CUFiles 后该密钥不可恢复。"
                        else "此处显示当前 APK 的签名和证书。可使用本机测试证书为未签名的 APK 生成副本。")
                    }
                    if (signing?.unsigned == true) {
                        ToolButton("签名并保存副本", busy) { save("-signed.apk") { ApkTools.sign(file, it, info.minSdk) } }
                    } else if (signing?.verified == true) {
                        ToolButton("导出证书信息", busy) { save("-certificate.txt") { target ->
                            target.writeText("${info.packageName}\n${signing.status}\n" + signing.certificates.joinToString("\n") { "${it.first}\nSHA-256 ${it.second}" })
                        } }
                    }
                }
                ApkPage.TRANSLATE, ApkPage.REPLACE -> StringEditor(page, file, busy) { texts, changes, replace ->
                    save("-strings.xml") { ApkTools.writeXml(it, texts, changes, replace) }
                }
                ApkPage.OPTIMIZE, ApkPage.SLIM, ApkPage.REUSE, ApkPage.DEX_SPLIT -> {
                    val analysis by produceState<Result<Report>?>(null, file, page) {
                        value = withContext(Dispatchers.IO) { runCatching { analyze(page, file) } }
                    }
                    val report = analysis?.getOrNull()
                    if (report == null) LoadingOrError(analysis?.exceptionOrNull()) else {
                        Text(report.heading, style = MiuixTheme.textStyles.title4)
                        ToolNote(report.note)
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            if (report.rows.isEmpty()) item { ToolNote("没有符合条件的条目") }
                            items(report.rows) { (key, value) ->
                                Card(Modifier.fillMaxWidth(), colors = apkCardColors(), insideMargin = PaddingValues(12.dp)) {
                                    Text(key, style = MiuixTheme.textStyles.body2)
                                    Text(value, style = MiuixTheme.textStyles.footnote1, color = colors.onSurface.copy(alpha = .78f))
                                }
                            }
                        }
                        if (page == ApkPage.OPTIMIZE && signing?.unsigned == true) {
                            ToolButton("优化并保存未签名副本", busy) { save("-optimized.apk") { ApkTools.optimize(file, it) } }
                        }
                        if (page == ApkPage.SLIM && signing?.unsigned == true) {
                            ToolButton("无损精简 PNG 资源", busy) { save("-slim.apk") { ApkTools.optimize(file, it, slimPng = true) } }
                        }
                        ToolButton("导出分析报告", busy) { save("-${page.title}.txt") { target ->
                            target.bufferedWriter().use { writer ->
                                writer.appendLine(info.packageName).appendLine(report.heading).appendLine(report.note)
                                report.rows.forEach { (key, value) -> writer.appendLine("\n$key\n$value") }
                            }
                        } }
                    }
                }
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(if (page == ApkPage.COEXIST) "APK 共存暂未实现" else "此功能未开放",
                        style = MiuixTheme.textStyles.body1, color = colors.onSurfaceVariantSummary)
                }
            }
        }
        result?.let { Text(it, style = MiuixTheme.textStyles.footnote1, color = if (failed) colors.error else colors.primary,
            modifier = Modifier.padding(vertical = 6.dp)) }
    }
}

@Composable
private fun ToolNote(text: String) {
    Text(text, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
}

@Composable
private fun ToolButton(label: String, busy: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = !busy && enabled, modifier = Modifier.fillMaxWidth().padding(top = 9.dp),
        colors = ButtonDefaults.buttonColorsPrimary()) { Text(if (busy) "处理中…" else label) }
}

@Composable
private fun LoadingOrError(error: Throwable?) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (error != null) Text(error.message ?: "读取失败", color = MiuixTheme.colorScheme.error)
        else CircularProgressIndicator(size = 24.dp)
    }
}

@Composable
private fun ColumnScope.StringEditor(page: ApkPage, file: File, busy: Boolean,
                                     save: (List<ApkText>, Map<String, String>, Pair<String, String>?) -> Unit) {
    val context = LocalContext.current
    val data by produceState<Result<List<ApkText>>?>(null, file) {
        value = withContext(Dispatchers.IO) { runCatching { ApkTools.strings(context, file) } }
    }
    val texts = data?.getOrNull()
    if (texts == null) { LoadingOrError(data?.exceptionOrNull()); return }
    if (texts.isEmpty()) { ToolNote("未找到可读取的字符串资源"); return }
    val batch = page == ApkPage.REPLACE
    var filter by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    val edits = remember { mutableStateMapOf<String, String>() }
    val rows = remember(filter, texts) {
        texts.filter { if (batch) filter.isNotEmpty() && it.value.contains(filter) else
            it.value.contains(filter, true) || it.key.contains(filter, true) }
    }
    TextField(value = filter, onValueChange = { filter = it }, label = if (batch) "查找原文" else "搜索名称或原文",
        singleLine = true, useLabelAsPlaceholder = true, insideMargin = DpSize(14.dp, 10.dp), modifier = Modifier.fillMaxWidth())
    if (batch) TextField(value = replacement, onValueChange = { replacement = it.take(1024) }, label = "替换为（留空则删除匹配文字）",
        singleLine = true, useLabelAsPlaceholder = true, insideMargin = DpSize(14.dp, 10.dp), modifier = Modifier.fillMaxWidth().padding(top = 7.dp))
    ToolNote(if (batch) "匹配 ${rows.size} / ${texts.size} 项 · 只导出替换后的字符串 XML" else
        "当前语言 ${texts.size} 项 · 已编辑 ${edits.size} 项 · 手动翻译后导出 XML")
    LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (rows.isEmpty()) item { ToolNote(if (batch && filter.isEmpty()) "输入原文后显示替换预览" else "无匹配结果") }
        items(rows, key = { it.key }) { row ->
            Card(Modifier.fillMaxWidth(), colors = apkCardColors(), insideMargin = PaddingValues(12.dp)) {
                Text(row.key, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.primary)
                Text(row.value, modifier = Modifier.padding(vertical = 5.dp), style = MiuixTheme.textStyles.body2)
                if (batch) {
                    val preview = row.value.take(512).replace(filter, replacement.take(100)).take(1024)
                    Text(preview.ifBlank { "（空文本）" }, color = MiuixTheme.colorScheme.primary, maxLines = 5, overflow = TextOverflow.Ellipsis)
                } else {
                    TextField(value = edits[row.key].orEmpty(), onValueChange = { text ->
                        if (text.isEmpty()) edits.remove(row.key) else edits[row.key] = text
                    }, label = "译文（留空保留原文）", useLabelAsPlaceholder = true, maxLines = 5,
                        modifier = Modifier.fillMaxWidth(), insideMargin = DpSize(12.dp, 10.dp))
                }
            }
        }
    }
    ToolButton(if (batch) "导出替换结果" else "导出字符串 XML", busy, enabled = !batch || rows.isNotEmpty()) {
        save(texts, edits.toMap(), if (batch) filter to replacement else null)
    }
}
