package com.cufiles.ui.remote

import androidx.compose.runtime.Composable
import com.cufiles.data.remote.FileNameEncoding
import com.cufiles.data.remote.FtpEncryption

@Composable
internal fun FtpEncryptionRow(handle: RemoteFormHandle) {
    val spec = handle.config.ftp ?: return
    RemoteFormPickerRow("加密模式", listOf("不加密", "显式 TLS", "隐式 TLS"), spec.encryption.ordinal,
        onSelectedIndexChange = { index -> handle.edit { changeFtpEncryption(FtpEncryption.entries[index]) } })
}

@Composable
internal fun FtpOptions(handle: RemoteFormHandle) {
    val spec = handle.config.ftp ?: return
    RemoteFormPickerRow("传输模式", listOf("被动", "主动"), if (spec.passive) 0 else 1,
        onSelectedIndexChange = { index -> handle.edit { setFtpPassive(index == 0) } })
    EncodingRow(spec.encoding) { handle.edit { setFtpEncoding(it) } }
    if (spec.encryption != FtpEncryption.NONE) {
        CertificateRow(spec.acceptInvalidCert) { handle.edit { setFtpAcceptInvalidCert(it) } }
    }
}

@Composable
internal fun EncodingRow(value: FileNameEncoding, onChange: (FileNameEncoding) -> Unit) {
    RemoteFormPickerRow("文件名编码", FileNameEncoding.entries.map { it.displayName }, value.ordinal,
        onSelectedIndexChange = { onChange(FileNameEncoding.entries[it]) })
}
