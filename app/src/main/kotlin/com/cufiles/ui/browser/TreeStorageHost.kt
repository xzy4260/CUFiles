package com.cufiles.ui.browser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.TreeRecord
import com.cufiles.data.TreeStorage
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Suppress("DEPRECATION")
private fun systemTreePicker(context: Context): Intent {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    // CUFiles also handles OPEN_DOCUMENT_TREE. Explicitly select the system's DocumentsUI.
    val activity = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        .mapNotNull { it.activityInfo }.filter { it.exported && it.packageName != context.packageName &&
            it.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 }
        .maxByOrNull { if (it.packageName.endsWith(".documentsui")) 1 else 0 }
        ?: error("未找到系统文件夹选择器，请检查系统文件应用是否已启用")
    return intent.setClassName(activity.packageName, activity.name)
}

data class TreeOpen(val slot: Slot, val target: FileLocation.SafUri, val names: List<String> = emptyList(), val history: Int = 0)

internal class TreeActions {
    var pending by mutableStateOf<TreeOpen?>(null)
    var edit by mutableStateOf<TreeRecord?>(null)
    var actions by mutableStateOf<TreeRecord?>(null)
    var delete by mutableStateOf<List<TreeRecord>>(emptyList())
    fun open(slot: Slot, target: FileLocation.SafUri) { pending = TreeOpen(slot, target) }
}

@Composable
internal fun rememberTreePicker(trees: TreeStorage, ui: TreeActions, state: BrowserState,
                               message: (String) -> Unit, dismiss: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val uri = data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            val slot = state.activeSlot
            scope.launch {
                try {
                    val record = withContext(Dispatchers.IO) { trees.add(uri, data.flags) }
                    state.treeRecordsChanged()
                    ui.open(slot, record.location)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { message("添加本体存储失败：${e.message ?: "未取得持久访问权限"}") }
            }
        }
    }
    return {
        try { picker.launch(systemTreePicker(context)); dismiss() }
        catch (e: Exception) { message(e.message ?: "无法启动系统文件夹选择器") }
    }
}

@Composable
internal fun TreeStorageHost(trees: TreeStorage, ui: TreeActions, state: BrowserState,
                             message: (String) -> Unit, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val pending = ui.pending
    var prompt by remember(pending) { mutableStateOf<Intent?>(null) }
    var launched by remember(pending) { mutableStateOf(false) }
    var retry by remember(pending) { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { retry = true }
    LaunchedEffect(pending, retry) {
        if (pending == null || (launched && !retry)) return@LaunchedEffect
        val target = pending.target
        val before = state.current(pending.slot)
        try {
            val record = trees.record(target)
            if (!retry && withContext(Dispatchers.IO) { trees.stopped(record) }) {
                prompt = trees.launchIntent(record) ?: error("提供方应用尚未启动，请先手动打开该应用")
                return@LaunchedEffect
            }
            val resolved = try {
                withContext(Dispatchers.IO) {
                    val folder = trees.resolve(target, pending.names)
                    trees.children(folder)
                    folder
                }
            } catch (e: CancellationException) { throw e }
            catch (e: SecurityException) { throw IllegalStateException("授权已失效，请重新选择该文件夹", e) }
            catch (e: Exception) {
                if (retry || pending.names.isNotEmpty()) throw e
                prompt = trees.launchIntent(record) ?: throw e
                return@LaunchedEffect
            }
            if (ui.pending == pending && state.current(pending.slot) == before) {
                state.closeSearch()
                when {
                    pending.history != 0 -> state.completeTreeHistory(pending)
                    before == resolved -> state.refreshPane(pending.slot)
                    else -> state.navigateTo(pending.slot, resolved)
                }
                dismiss()
            }
            ui.pending = null
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { ui.pending = null; dismiss(); message("打开失败：${e.message ?: "文件提供方未响应"}") }
    }
    prompt?.let { intent ->
        fun cancel() { ui.pending = null; dismiss(); message("打开失败：已取消启动提供方") }
        TreeDialog("启动提供方应用？", "该文件夹的提供方尚未启动或暂时无法访问。启动后返回 CUFiles 可继续打开。", ::cancel) {
            TreeButtons("启动", ::cancel) {
                try { launched = true; prompt = null; launcher.launch(intent) }
                catch (_: Exception) { ui.pending = null; message("无法启动提供方应用，已保留当前目录") }
            }
        }
    }
    ui.actions?.let { record ->
        TreeDialog(record.title, record.location.displayPath, { ui.actions = null }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(modifier = Modifier.weight(1f), onClick = { ui.actions = null; ui.delete = listOf(record) }) {
                    Text("删除", color = MiuixTheme.colorScheme.error)
                }
                Button(modifier = Modifier.weight(1f), onClick = { ui.actions = null; ui.edit = record }) { Text("编辑") }
            }
        }
    }
    ui.edit?.let { record ->
        var name by remember(record) { mutableStateOf(record.title) }
        var error by remember(record) { mutableStateOf<String?>(null) }
        fun save() {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { trees.rename(record, name) }
                    ui.edit = null
                    state.treeRecordsChanged()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = "重命名失败：${e.message ?: "无法保存记录"}" }
            }
        }
        TreeDialog("重命名记录", "仅修改侧栏名称，原文件夹和编号保持不变。", { ui.edit = null }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                InputField(name, { name = it.take(128); error = null }, onSearch = { save() }, expanded = true,
                    onExpandedChange = {}, label = "记录名称", leadingIcon = { Spacer(Modifier.width(16.dp)) },
                    modifier = Modifier.fillMaxWidth().height(48.dp).semantics { contentDescription = "记录名称" })
                error?.let { Text(it, color = MiuixTheme.colorScheme.error) }
                TreeButtons("确定", { ui.edit = null }, ::save)
            }
        }
    }
    if (ui.delete.isNotEmpty()) {
        val records = ui.delete
        val label = if (records.size == 1) "「${records.first().title}」" else "这 ${records.size} 条"
        TreeDialog("删除${label}记录？", "仅删除记录并移除侧栏入口，不会删除原文件夹及其中的文件。", { ui.delete = emptyList() }) {
            TreeButtons("仅删除记录", { ui.delete = emptyList() }) {
                ui.delete = emptyList()
                scope.launch {
                    val removed = mutableSetOf<Long>()
                    try {
                        for (record in records) { withContext(Dispatchers.IO) { trees.remove(record) }; removed += record.number }
                        message("已删除记录，原文件夹已保留")
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { message("删除记录失败") }
                    finally { state.treeRecordsChanged(removed) }
                }
            }
        }
    }
}

@Composable
private fun TreeDialog(title: String, summary: String, cancel: () -> Unit, body: @Composable () -> Unit) {
    // The drawer is a sibling above Scaffold.popupHost. A separate window covers either entry point.
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val colors = MiuixTheme.colorScheme
        Card(modifier = Modifier.padding(20.dp).widthIn(max = 420.dp).fillMaxWidth(),
            colors = CardDefaults.defaultColors(color = colors.surfaceVariant, contentColor = colors.onSurface),
            cornerRadius = 28.dp, insideMargin = PaddingValues(22.dp)) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(title, style = MiuixTheme.textStyles.title3, maxLines = 2)
                Text(summary, style = MiuixTheme.textStyles.body2, color = colors.onSurfaceVariantSummary)
                body()
            }
        }
    }
}

@Composable
private fun TreeButtons(label: String, cancel: () -> Unit, confirm: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(modifier = Modifier.weight(1f), onClick = cancel) { Text("取消") }
        Button(modifier = Modifier.weight(1f), onClick = confirm, colors = ButtonDefaults.buttonColorsPrimary()) { Text(label) }
    }
}
