package com.cufiles.data.mcp

import android.content.Context
import com.cufiles.data.StoragePaths
import com.cufiles.data.remote.RemoteCredentials
import com.cufiles.data.remote.SecureCredentialStore
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class Consent(val label: String) {
    ASK("询问"), SAFE("安全操作允许"), ALLOW("全部同意")
}

internal data class McpConfig(
    val address: String = "127.0.0.1",
    val port: Int = 8765,
    val root: String = StoragePaths.PRIMARY,
    val credential: String? = null,
    val consent: Consent = Consent.ASK,
    val disabled: Set<String> = emptySet(),
    val overrides: Map<String, Consent> = emptyMap(),
    val timeout: Int = 60,
    val audio: Boolean = false,
    val onDemand: Boolean = false,
    val codeMode: Boolean = false,
) {
    init {
        require(address == "127.0.0.1" || address == "0.0.0.0")
        require(port in 1024..65535 && timeout in timeouts)
    }

    fun needsConsent(name: String, safe: Boolean, protected: Boolean): Boolean = protected || when (overrides[name] ?: consent) {
        Consent.ASK -> true
        Consent.SAFE -> !safe
        Consent.ALLOW -> false
    }

    companion object {
        val timeouts = listOf(30, 60, 120, 300, 600, 1800)
        fun migrateTimeout(seconds: Int) = timeouts.firstOrNull { it >= seconds } ?: timeouts.last()
    }
}

/** Preferences contain only a reference. Never silently drop authentication on a Keystore failure. */
internal object McpPreferences {
    private const val STORE = "mcp_settings"
    private const val LEGACY = "mcp-bearer"
    private val settings = MutableStateFlow(McpConfig())
    val config = settings.asStateFlow()

    fun install(context: Context) {
        val defaults = McpConfig()
        val p = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        val oldToken = context.getSharedPreferences(SecureCredentialStore.PREFS_NAME, Context.MODE_PRIVATE)
            .contains(SecureCredentialStore.KEY_PREFIX + LEGACY)
        val credential = if (p.contains("credential")) p.getString("credential", null)?.takeIf { it.isNotEmpty() }
            else LEGACY.takeIf { oldToken && p.getBoolean("auth", true) }
        settings.value = runCatching {
            McpConfig(
                address = p.getString("address", null) ?: defaults.address, port = p.getInt("port", defaults.port),
                root = p.getString("root", null) ?: defaults.root, credential = credential,
                consent = Consent.valueOf(p.getString("consent", null) ?: Consent.ASK.name),
                disabled = p.getStringSet("disabled", null).orEmpty().toSet(),
                overrides = p.getStringSet("rules", null).orEmpty().associate {
                    it.substringBefore(':') to Consent.valueOf(it.substringAfter(':'))
                },
                timeout = McpConfig.migrateTimeout(p.getInt("timeout", defaults.timeout)),
                audio = p.getBoolean("audio", false), onDemand = p.getBoolean("onDemand", false),
                codeMode = p.getBoolean("codeMode", false),
            )
        }.getOrDefault(defaults.copy(credential = credential))
        if (p.contains("depth") || p.contains("extensions") || p.contains("auth") || (oldToken && !p.contains("credential"))) {
            save(context, settings.value)
            if (oldToken && credential == null) SecureCredentialStore.remove(LEGACY)
        }
    }

    fun save(context: Context, next: McpConfig) {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit()
            .putString("address", next.address).putInt("port", next.port).putString("root", next.root)
            .putString("credential", next.credential.orEmpty()).putString("consent", next.consent.name)
            .putStringSet("disabled", next.disabled).putStringSet("rules", next.overrides.map { "${it.key}:${it.value.name}" }.toSet())
            .remove("auth").remove("extensions").remove("depth").putInt("timeout", next.timeout)
            .putBoolean("audio", next.audio).putBoolean("onDemand", next.onDemand).putBoolean("codeMode", next.codeMode).apply()
        settings.value = next
    }

    fun token(config: McpConfig): String? {
        val ref = config.credential ?: return null
        return SecureCredentialStore.load(ref)?.bearerToken?.takeIf(String::isNotBlank)
            ?: error("无法读取鉴权令牌，请重新输入")
    }

    suspend fun saveConnection(context: Context, port: Int, token: String, tokenChanged: Boolean) {
        require(port in 1024..65535) { "端口范围为 1024 至 65535" }
        if (!tokenChanged) {
            save(context, config.value.copy(port = port))
            return
        }
        val text = token.trim()
        require(text.length <= 512 && text.all { it in ' '..'~' }) { "鉴权令牌需使用可打印的英文字符、数字或符号" }
        val ref = if (text.isEmpty()) null else "mcp-${UUID.randomUUID()}"
        // Only the Keystore operation leaves Main. Merge the edit into the latest tool and timeout settings.
        try {
            if (ref != null) withContext(Dispatchers.IO) {
                check(SecureCredentialStore.save(ref, RemoteCredentials(bearerToken = text))) { "系统密钥库不可用，无法保存令牌" }
            }
            val current = config.value
            save(context, current.copy(port = port, credential = ref))
            current.credential?.let { SecureCredentialStore.remove(it) }
        } finally {
            if (ref != null && config.value.credential != ref) SecureCredentialStore.remove(ref)
        }
    }
}
