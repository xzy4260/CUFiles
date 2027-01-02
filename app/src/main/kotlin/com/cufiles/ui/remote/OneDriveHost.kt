package com.cufiles.ui.remote

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cufiles.BuildConfig
import com.cufiles.data.RemoteStoreStore
import com.cufiles.data.remote.OneDriveLogin
import com.cufiles.data.remote.RemoteProtocol
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun StoragePrompt(title: String, message: String, confirm: String, enabled: Boolean = true,
                           onDismiss: () -> Unit, onConfirm: () -> Unit, fields: @Composable () -> Unit = {}) {
    RemoteDialog(onDismiss) { close ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MiuixTheme.textStyles.title4)
            Text(message, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            fields()
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GlassDialogButton(modifier = Modifier.weight(1f), minWidth = 0.dp, onClick = { close(onDismiss) }) { Text("取消") }
                GlassDialogButton(modifier = Modifier.weight(1f), minWidth = 0.dp, role = GlassDialogButtonRole.Primary,
                    enabled = enabled, onClick = { close(onConfirm) }) { Text(confirm, color = MiuixTheme.colorScheme.onPrimary) }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun OneDriveHost(controller: RemoteStoreController) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("onedrive", Context.MODE_PRIVATE) }
    val login = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data ?: return@rememberLauncherForActivityResult
        if (result.resultCode == Activity.RESULT_OK) {
            val client = data.getStringExtra("clientId") ?: return@rememberLauncherForActivityResult
            val verifier = data.getStringExtra("verifier") ?: return@rememberLauncherForActivityResult
            val code = data.getStringExtra("code") ?: return@rememberLauncherForActivityResult
            controller.finishOneDrive(OneDriveLogin(client, verifier), code)
        } else data.getStringExtra("error")?.let(controller.toastSink)
    }
    val config = controller.editing?.takeIf { it.protocol == RemoteProtocol.ONEDRIVE } ?: return
    RemotePickerHost {
        if (controller.editingIsNew) {
            val preset = BuildConfig.ONEDRIVE_CLIENT_ID
            var id by remember { mutableStateOf(preset.ifBlank { prefs.getString("client", "").orEmpty() }) }
            var configure by remember { mutableStateOf(id.isBlank()) }
            StoragePrompt("OneDrive", "你即将登录 OneDrive，请按页面指示操作。", "确定",
                enabled = OneDriveLogin.valid(id) && !controller.loadingDrive, onDismiss = controller::dismissEditing,
                onConfirm = {
                    controller.dismissEditing()
                    if (preset.isEmpty()) prefs.edit().putString("client", id).apply()
                    login.launch(Intent(context, OneDriveSignInActivity::class.java).putExtra("clientId", id))
                }) {
                if (configure) {
                    Text("请填写 Microsoft Entra 中为 CUFiles 注册的应用程序 ID。", style = MiuixTheme.textStyles.footnote1)
                    GlassTextField(id, { id = it.trim() }, label = "应用程序（客户端）ID", singleLine = true,
                        modifier = Modifier.fillMaxWidth(), insideMargin = DpSize(12.dp, 10.dp))
                } else if (preset.isEmpty()) {
                    top.yukonga.miuix.kmp.basic.Button(onClick = { configure = true }) { Text("更改应用 ID") }
                }
            }
        } else {
            var name by remember(config.id) { mutableStateOf(config.displayName) }
            StoragePrompt("重命名 OneDrive", "只更改侧栏名称，留空恢复为 ${config.user}。", "保存",
                onDismiss = controller::dismissEditing, onConfirm = {
                    val saved = config.withName(name.trim())
                    RemoteStoreStore.upsert(saved)
                    controller.onSaved(saved)
                }) {
                GlassTextField(name, { name = it }, label = "显示名称", singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
