package com.cufiles.data.remote

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 一份凭证（**只在内存里活着**，落盘时必须经 [SecureCredentialStore] 加密）。
 *
 * ## 为什么凭证要独立成一个类型
 *
 * 用户规格表第 0 节原话：*「用户名/密码 —— 保存到 Keychain/Keystore，
 * **别放明文 config**」*。1.5.0 把密码 / 私钥 / secretKey 直接放在
 * [RemoteConfig] 里存进 `SharedPreferences`，那是一笔明确的技术债。
 *
 * 拆成独立类型之后，**"凭证"这个词在代码里有了唯一的载体**：
 * - [RemoteConfig] 只有一个不透明的 [RemoteConfig.credentialRef]；
 * - 协议客户端在 `connect()` 里显式取一次 [RemoteCredentials]；
 * - 日志里只过 [redacted]，不可能"顺手"把密码打进 logcat。
 *
 * ## 六份凭证对应五份规格表
 *
 * | 字段 | 规格表出处 |
 * |---|---|
 * | [password] | FTP / SFTP / SMB / WebDAV 的密码 |
 * | [privateKey] + [passphrase] | SFTP 的私钥与口令 |
 * | [secretKey] | S3 的 Secret Access Key |
 * | [sessionToken] | S3 的 STS 临时凭证（规格表明确要求） |
 * | [bearerToken] | WebDAV 的 Bearer Token 认证 |
 * | [jumpPassword] | SFTP 跳板机的密码（复用主表单结构，凭证也跟着复用） |
 */
data class RemoteCredentials(
    val password: String = "",
    val privateKey: String = "",
    val passphrase: String = "",
    val secretKey: String = "",
    val sessionToken: String = "",
    val bearerToken: String = "",
    val jumpPassword: String = "",
) {

    /** 是否一份凭证都没填。 */
    val isEmpty: Boolean
        get() = password.isEmpty() && privateKey.isEmpty() && passphrase.isEmpty() &&
            secretKey.isEmpty() && sessionToken.isEmpty() && bearerToken.isEmpty() && jumpPassword.isEmpty()

    /** 已保存的凭证**种类**（只有布尔，可安全存进 config / 显示在 UI 上）。 */
    fun state(): CredentialState = CredentialState(
        hasPassword = password.isNotEmpty(),
        hasPrivateKey = privateKey.isNotEmpty(),
        hasPassphrase = passphrase.isNotEmpty(),
        hasSecretKey = secretKey.isNotEmpty(),
        hasSessionToken = sessionToken.isNotEmpty(),
        hasBearerToken = bearerToken.isNotEmpty(),
    )

    /**
     * 打码后的副本（**只用于日志 / 错误信息**）。
     *
     * 与 [RemoteConfig.redacted] 同一口径：非空就给 `***`，空就保持空 ——
     * "这里有个密码"这件事本身对诊断有用，但值不能出现。
     */
    fun redacted(): RemoteCredentials = mapSecrets { if (it.isEmpty()) "" else "***" }

    /** 清掉某一类凭证（UI 的「清除密码」用）。 */
    fun clearPassword(): RemoteCredentials = copy(password = "")

    /** 用一组新值覆盖非空项（"只改密码、别动私钥"这种编辑场景）。 */
    fun merge(other: RemoteCredentials): RemoteCredentials = RemoteCredentials(
        password = other.password.ifEmpty { password },
        privateKey = other.privateKey.ifEmpty { privateKey },
        passphrase = other.passphrase.ifEmpty { passphrase },
        secretKey = other.secretKey.ifEmpty { secretKey },
        sessionToken = other.sessionToken.ifEmpty { sessionToken },
        bearerToken = other.bearerToken.ifEmpty { bearerToken },
        jumpPassword = other.jumpPassword.ifEmpty { jumpPassword },
    )

    private inline fun mapSecrets(transform: (String) -> String): RemoteCredentials = RemoteCredentials(
        password = transform(password),
        privateKey = transform(privateKey),
        passphrase = transform(passphrase),
        secretKey = transform(secretKey),
        sessionToken = transform(sessionToken),
        bearerToken = transform(bearerToken),
        jumpPassword = transform(jumpPassword),
    )

    // ───────────────────────────── 编解码 ─────────────────────────────

    /**
     * 编码成一行 `key=value&…`，供 [SecureCredentialStore] 加密。
     *
     * 复用 [URLEncoder]（与 [RemoteConfig.encode] 同一理由：JVM 单测里是真实
     * 实现，不是桩）。私钥含换行与 `=`，百分号编码能原样往返。
     */
    fun encode(): String = listOf(
        K_PASSWORD to password,
        K_PRIVATE_KEY to privateKey,
        K_PASSPHRASE to passphrase,
        K_SECRET_KEY to secretKey,
        K_SESSION_TOKEN to sessionToken,
        K_BEARER_TOKEN to bearerToken,
        K_JUMP_PASSWORD to jumpPassword,
    ).joinToString("&") { (key, value) -> "$key=${enc(value)}" }

    companion object {
        const val K_PASSWORD = "p"
        const val K_PRIVATE_KEY = "k"
        const val K_PASSPHRASE = "pp"
        const val K_SECRET_KEY = "sk"
        const val K_SESSION_TOKEN = "st"
        const val K_BEARER_TOKEN = "bt"
        const val K_JUMP_PASSWORD = "jp"

        private fun enc(value: String): String = try {
            URLEncoder.encode(value, "UTF-8")
        } catch (_: Throwable) {
            value
        }

        /** 解码 [encode] 的产物；任何缺失字段取空串（一条坏记录不该让凭证整体失效）。 */
        fun decode(raw: String): RemoteCredentials {
            if (raw.isBlank()) return RemoteCredentials()
            val map = LinkedHashMap<String, String>()
            raw.split('&').forEach { segment ->
                val index = segment.indexOf('=')
                if (index <= 0) return@forEach
                val key = segment.substring(0, index)
                val value = segment.substring(index + 1)
                map[key] = try {
                    URLDecoder.decode(value, "UTF-8")
                } catch (_: Throwable) {
                    value
                }
            }
            return RemoteCredentials(
                password = map[K_PASSWORD].orEmpty(),
                privateKey = map[K_PRIVATE_KEY].orEmpty(),
                passphrase = map[K_PASSPHRASE].orEmpty(),
                secretKey = map[K_SECRET_KEY].orEmpty(),
                sessionToken = map[K_SESSION_TOKEN].orEmpty(),
                bearerToken = map[K_BEARER_TOKEN].orEmpty(),
                jumpPassword = map[K_JUMP_PASSWORD].orEmpty(),
            )
        }
    }
}

/**
 * 「哪几类凭证已保存」。
 *
 * **刻意只有布尔**：它会被写进 [RemoteConfig] 的存档、会被显示在 UI 上
 * （"密码已保存，留空则不修改"），因此它绝不能含有凭证值。
 */
data class CredentialState(
    val hasPassword: Boolean = false,
    val hasPrivateKey: Boolean = false,
    val hasPassphrase: Boolean = false,
    val hasSecretKey: Boolean = false,
    val hasSessionToken: Boolean = false,
    val hasBearerToken: Boolean = false,
) {

    /** 是否有任何凭证。 */
    val any: Boolean
        get() = hasPassword || hasPrivateKey || hasPassphrase || hasSecretKey || hasSessionToken || hasBearerToken

    /** 面向用户的摘要（UI 的"凭证"一行副标题）。 */
    fun summary(): String {
        val parts = buildList {
            if (hasPassword) add("密码")
            if (hasPrivateKey) add("私钥")
            if (hasPassphrase) add("私钥口令")
            if (hasSecretKey) add("Secret Key")
            if (hasSessionToken) add("Session Token")
            if (hasBearerToken) add("Bearer Token")
        }
        return if (parts.isEmpty()) "未保存" else "已保存：" + parts.joinToString("、")
    }

    companion object {
        /** 空状态（新配置）。 */
        val NONE: CredentialState = CredentialState()
    }
}
