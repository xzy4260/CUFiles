package com.cufiles.data.mcp

import android.content.Context
import android.util.Base64
import com.cufiles.data.StoragePaths
import com.cufiles.data.remote.RemoteCredentials
import com.cufiles.data.remote.SecureCredentialStore
import java.security.SecureRandom
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class Consent(val label: String) {
    ASK("询问"), SAFE("安全操作允许"), ALLOW("全部同意")
}

internal data class McpConfig(
    val address: String = "127.0.0.1",
    val port: Int = 8765,
    val root: String = StoragePaths.PRIMARY,
    val authenticate: Boolean = true,
    val consent: Consent = Consent.ASK,
    val disabled: Set<String> = emptySet(),
    val overrides: Map<String, Consent> = emptyMap(),
    val protectedTypes: Set<String> = setOf("apk", "zip", "doc", "docx", "pdf", "jpg", "png", "mp4", "mp3"),
    val depth: Int = 0,
    val timeout: Int = 45,
    val audio: Boolean = false,
    val onDemand: Boolean = false,
    val codeMode: Boolean = false,
) {
    init {
        require(address == "127.0.0.1" || (address == "0.0.0.0" && authenticate)) { "局域网监听需要鉴权" }
        require(port in 1024..65535 && timeout in 5..300 && depth in 0..32)
    }

    fun needsConsent(name: String, safe: Boolean, protected: Boolean): Boolean = protected || when (overrides[name] ?: consent) {
        Consent.ASK -> true
        Consent.SAFE -> !safe
        Consent.ALLOW -> false
    }

    companion object {
        fun extensions(text: String): Set<String> {
            val types = text.split(Regex("[，,;；\\s]+")).map { it.removePrefix(".").lowercase(Locale.ROOT) }
                .filter(String::isNotEmpty).toSet()
            require(types.size <= 64 && types.all { it == "*" || it.matches(Regex("[a-z0-9_+-]{1,20}(\\.[a-z0-9_+-]{1,20})*")) }) {
                "请输入扩展名，用逗号分隔，最多 64 种"
            }
            return types
        }
    }
}

/** Keystore is accessed only on explicit token operations or service start, never on an ordinary app launch. */
internal object McpPreferences {
    private const val STORE = "mcp_settings"
    private const val TOKEN = "mcp-bearer"
    private val settings = MutableStateFlow(McpConfig())
    val config = settings.asStateFlow()

    fun install(context: Context) {
        val defaults = McpConfig()
        val p = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        settings.value = runCatching {
            McpConfig(
                address = p.getString("address", null) ?: defaults.address, port = p.getInt("port", defaults.port),
                root = p.getString("root", null) ?: defaults.root, authenticate = p.getBoolean("auth", true),
                consent = Consent.valueOf(p.getString("consent", null) ?: Consent.ASK.name),
                disabled = p.getStringSet("disabled", null).orEmpty().toSet(),
                overrides = p.getStringSet("rules", null).orEmpty().associate {
                    it.substringBefore(':') to Consent.valueOf(it.substringAfter(':'))
                },
                protectedTypes = p.getStringSet("extensions", null)?.toSet() ?: defaults.protectedTypes,
                depth = p.getInt("depth", 0), timeout = p.getInt("timeout", defaults.timeout),
                audio = p.getBoolean("audio", false), onDemand = p.getBoolean("onDemand", false),
                codeMode = p.getBoolean("codeMode", false),
            )
        }.getOrDefault(defaults)
    }

    fun save(context: Context, next: McpConfig) {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit()
            .putString("address", next.address).putInt("port", next.port).putString("root", next.root)
            .putBoolean("auth", next.authenticate).putString("consent", next.consent.name)
            .putStringSet("disabled", next.disabled).putStringSet("rules", next.overrides.map { "${it.key}:${it.value.name}" }.toSet())
            .putStringSet("extensions", next.protectedTypes).putInt("depth", next.depth).putInt("timeout", next.timeout)
            .putBoolean("audio", next.audio).putBoolean("onDemand", next.onDemand).putBoolean("codeMode", next.codeMode).apply()
        settings.value = next
    }

    @Synchronized
    fun token(rotate: Boolean = false): String {
        if (!rotate) SecureCredentialStore.load(TOKEN)?.bearerToken?.takeIf(String::isNotBlank)?.let { return it }
        val value = Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) },
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        check(SecureCredentialStore.save(TOKEN, RemoteCredentials(bearerToken = value))) { "系统密钥库不可用，无法保存令牌" }
        return value
    }
}
