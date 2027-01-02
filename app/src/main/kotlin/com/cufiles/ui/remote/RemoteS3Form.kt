package com.cufiles.ui.remote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.Composable
import com.cufiles.data.remote.RemoteFormState
import com.cufiles.data.remote.S3Addressing

@Composable
internal fun S3Identity(handle: RemoteFormHandle) {
    RemoteFormRow("Access Key", handle.config.accessKey, { handle.edit { setAccessKey(it) } })
    SecretField(handle, "Secret Key", RemoteFormState.SECRET_ACCESS_KEY, handle.credentials.secretKey) { setSecretKey(it) }
    val session = handle.config.s3?.useSessionToken == true
    RemoteFormSwitchRow("使用临时凭证", session) { handle.edit { setS3SessionTokenEnabled(it) } }
    AnimatedVisibility(session) {
        SecretField(handle, "Session Token", RemoteFormState.SECRET_SESSION_TOKEN, handle.credentials.sessionToken) { setSessionToken(it) }
    }
}

@Composable
internal fun S3Options(handle: RemoteFormHandle) {
    val spec = handle.config.s3 ?: return
    RemoteFormPickerRow("访问方式", S3Addressing.entries.map { it.displayName }, spec.addressing.ordinal,
        onSelectedIndexChange = { index -> handle.edit { setS3Addressing(S3Addressing.entries[index]) } })
    if (spec.secureEndpoint) CertificateRow(!spec.tlsVerify) { handle.edit { setS3TlsVerify(!it) } }
}
