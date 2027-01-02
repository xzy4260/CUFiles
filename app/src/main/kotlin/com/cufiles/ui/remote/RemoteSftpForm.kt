package com.cufiles.ui.remote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import com.cufiles.data.remote.RemoteFormState
import com.cufiles.data.remote.SftpAuth

@Composable
internal fun SftpIdentity(handle: RemoteFormHandle, importKey: () -> Unit) {
    val auth = handle.config.sftp?.auth ?: return
    RemoteFormPickerRow("登录方式", SftpAuth.entries.map { it.displayName }, auth.ordinal,
        onSelectedIndexChange = { index -> handle.edit { setSftpAuth(SftpAuth.entries[index]) } })
    UsernameRow(handle, "root")
    AnimatedVisibility(auth != SftpAuth.PUBLIC_KEY) { PasswordRow(handle) }
    AnimatedVisibility(auth == SftpAuth.PUBLIC_KEY || auth == SftpAuth.PASSWORD_AND_KEY) {
        Column {
            RemoteFormActionRow(if (handle.credentials.privateKey.isBlank()) "导入私钥" else "更换私钥",
                handle.config.sftp?.privateKeyPath?.substringAfterLast('/')?.ifBlank { null }, onClick = importKey)
            SecretField(handle, "私钥口令", RemoteFormState.SECRET_PASSPHRASE, handle.credentials.passphrase) { setPassphrase(it) }
        }
    }
}
