package com.cufiles.ui.browser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.TreeRecord
import com.cufiles.data.TreeStorage
import com.cufiles.ui.glass.CuGlassMenuBackdropHost
import kotlinx.coroutines.*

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

data class TreeOpen(val slot: Slot, val target: FileLocation.SafUri, val names: List<String> = emptyList(),
                    val history: Int = 0, val launchProvider: Boolean = false, val providerReturned: Boolean = false)

internal sealed interface SidebarDialog {
    data class Actions(val record: TreeRecord) : SidebarDialog
    data class Rename(val record: TreeRecord) : SidebarDialog
    data class Delete(val records: List<TreeRecord>) : SidebarDialog
    data class Start(val intent: Intent) : SidebarDialog
    data class Html(val draft: String) : SidebarDialog
}

internal class TreeActions {
    private class ProviderVisit(val request: TreeOpen, val origin: FileLocation) {
        var paused = false
    }
    private var visit: ProviderVisit? = null
    var pending by mutableStateOf<TreeOpen?>(null)
    var dialog by mutableStateOf<SidebarDialog?>(null)
        private set
    fun show(request: SidebarDialog) { dialog = request }
    fun remove(records: List<TreeRecord>) { if (records.isNotEmpty()) show(SidebarDialog.Delete(records)) }
    fun clear() { dialog = null }
    fun open(slot: Slot, target: FileLocation.SafUri) { pending = TreeOpen(slot, target) }

    // A launcher intent opens the provider's own task. Its activity result cannot signal our return.
    fun startProvider(request: TreeOpen, origin: FileLocation) {
        visit = ProviderVisit(request, origin)
    }

    fun launchFailed() {
        visit = null
        pending = null
    }

    fun onPause() { visit?.paused = true }

    fun resumeProvider(current: (Slot) -> FileLocation): Boolean {
        val previous = visit?.takeIf { it.paused } ?: return false
        visit = null
        val request = previous.request
        if (pending !== request) return false
        if (current(request.slot) != previous.origin) {
            pending = null
            return false
        }
        pending = request.copy(providerReturned = true)
        return true
    }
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
                catch (e: Exception) { message("添加本地存储失败：${e.message ?: "未取得持久访问权限"}") }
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
                             message: (String) -> Unit, backdrop: CuGlassMenuBackdropHost?,
                             onPreviewHtml: (String) -> Unit, dismiss: () -> Unit) {
    val pending = ui.pending
    val context = LocalContext.current
    fun launch(intent: Intent) {
        val request = pending ?: return
        if (ui.pending !== request) return
        ui.startProvider(request, state.current(request.slot))
        try { context.startActivity(intent) }
        catch (_: Exception) { ui.launchFailed(); message("无法启动提供方应用，已保留当前目录") }
    }
    LaunchedEffect(pending) {
        if (pending == null) return@LaunchedEffect
        val retry = pending.providerReturned
        val target = pending.target
        val before = state.current(pending.slot)
        if (pending.launchProvider && retry) {
            // Error recovery stays in the failed pane, including its search and history.
            ui.pending = null
            if (before == target) state.refreshPane(pending.slot)
            return@LaunchedEffect
        }
        try {
            val record = trees.record(target)
            if (!retry && (pending.launchProvider || withContext(Dispatchers.IO) { trees.stopped(record) })) {
                val intent = trees.launchIntent(record) ?: error("找不到提供方的启动入口，请先手动打开该应用")
                if (pending.launchProvider) launch(intent) else ui.show(SidebarDialog.Start(intent))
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
                ui.show(SidebarDialog.Start(trees.launchIntent(record) ?: throw e))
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
    ui.dialog?.let { request ->
        key(request) {
            SidebarDialogHost(request, backdrop, ui, trees, state, message, onPreviewHtml,
                onStart = ::launch,
                onCancelStart = { ui.pending = null; dismiss(); message("打开失败：已取消启动提供方") })
        }
    }
}
