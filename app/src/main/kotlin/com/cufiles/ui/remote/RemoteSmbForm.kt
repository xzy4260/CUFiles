package com.cufiles.ui.remote

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import com.cufiles.data.remote.*
import com.cufiles.ui.components.CuSymbols
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SmbShare(handle: RemoteFormHandle) {
    val scope = rememberCoroutineScope()
    val state = handle.state
    RemoteFormRow("共享名", handle.config.share, { handle.edit { setSmbShare(it) } })
    RemoteFormActionRow(if (state.discoveringShares) "正在查找共享…" else "浏览共享", symbol = CuSymbols.sync,
        enabled = !state.discoveringShares && handle.config.host.isNotBlank()) {
        val config = handle.config
        val credentials = handle.credentials
        handle.edit { markDiscoveringShares(true) }
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val ref = CredentialRef.newRef()
                try {
                    if (!credentials.isEmpty && !SecureCredentialStore.save(ref, credentials)) {
                        Result.failure(RemoteError.Auth("无法临时保存凭证"))
                    } else SmbRemoteClient(config.withCredential(ref, credentials.state())).use { client ->
                        client.listShares().map { it.items }
                    }
                } finally { SecureCredentialStore.remove(ref) }
            }
            handle.edit { outcome.fold({ onSharesDiscovered(it) }, { onDiscoverFailed(it.message ?: "读取共享失败") }) }
        }
    }
    state.discoverError?.let { RemoteFormNote(it, isWarning = true) }
    state.discoveredShares?.forEach { share -> RemoteFormActionRow(share) { handle.edit { setSmbShare(share) } } }
}

@Composable
internal fun SmbOptions(handle: RemoteFormHandle) {
    val spec = handle.config.smb ?: return
    RemoteFormPickerRow("SMB 版本", SmbDialect.entries.map { it.displayName }, spec.dialect.ordinal,
        onSelectedIndexChange = { index -> handle.edit { setSmbDialect(SmbDialect.entries[index]) } })
}
