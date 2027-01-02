package com.cufiles.ui.remote

import androidx.compose.animation.Crossfade
import androidx.compose.runtime.Composable
import com.cufiles.data.remote.DavAuth
import com.cufiles.data.remote.RemoteFormState
import com.cufiles.ui.Motion

@Composable
internal fun DavIdentity(handle: RemoteFormHandle) {
    val spec = handle.config.dav ?: return
    RemoteFormPickerRow("认证方式", DavAuth.entries.map { it.displayName }, spec.auth.ordinal,
        onSelectedIndexChange = { index -> handle.edit { setDavAuth(DavAuth.entries[index]) } })
    Crossfade(spec.auth == DavAuth.BEARER, animationSpec = Motion.fade(), label = "davAuth") { token ->
        if (token) SecretField(handle, "Bearer Token", RemoteFormState.SECRET_BEARER, handle.credentials.bearerToken) {
            setBearerToken(it)
        } else androidx.compose.foundation.layout.Column {
            UsernameRow(handle)
            PasswordRow(handle)
        }
    }
}

@Composable
internal fun CertificateRow(accept: Boolean, update: (Boolean) -> Unit) {
    RemoteFormSwitchRow("信任自签名证书", accept, "启用后将跳过证书校验", update)
}
