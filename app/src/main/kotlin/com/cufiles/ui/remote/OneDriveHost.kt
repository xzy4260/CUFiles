package com.cufiles.ui.remote

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
    val login = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data ?: return@rememberLauncherForActivityResult
        if (result.resultCode == Activity.RESULT_OK) {
            val verifier = data.getStringExtra("verifier") ?: return@rememberLauncherForActivityResult
            val code = data.getStringExtra("code") ?: return@rememberLauncherForActivityResult
            controller.finishOneDrive(OneDriveLogin(BuildConfig.ONEDRIVE_CLIENT_ID, verifier), code)
        } else data.getStringExtra("error")?.let(controller.toastSink)
    }
    val config = controller.editing?.takeIf { it.protocol == RemoteProtocol.ONEDRIVE } ?: return
    RemotePickerHost {
        if (controller.editingIsNew) {
            StoragePrompt("OneDrive", "你即将登录 OneDrive，请按页面指示操作。", "确定",
                enabled = !controller.loadingDrive, onDismiss = controller::dismissEditing,
                onConfirm = {
                    controller.dismissEditing()
                    login.launch(Intent(context, OneDriveSignInActivity::class.java))
                })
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
