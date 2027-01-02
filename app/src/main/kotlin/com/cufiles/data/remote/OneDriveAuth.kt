package com.cufiles.data.remote

import com.cufiles.data.RemoteStoreStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.TimeUnit
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

internal val driveHttp by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(90, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS).build()
}

/** Native public client. The verifier and authorization code live only for one sign-in. */
internal class OneDriveLogin(val clientId: String, val verifier: String = nonce(), val state: String = nonce()) {
    val authorizationUrl: String get() = "$AUTHORITY/authorize".toHttpUrl().newBuilder()
        .addQueryParameter("client_id", clientId).addQueryParameter("response_type", "code")
        .addQueryParameter("redirect_uri", REDIRECT).addQueryParameter("response_mode", "query")
        .addQueryParameter("prompt", "select_account").addQueryParameter("scope", SCOPE)
        .addQueryParameter("state", state).addQueryParameter("code_challenge_method", "S256")
        .addQueryParameter("code_challenge", encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())))
        .build().toString()

    fun codeFrom(url: String): String? {
        val params = responseParams(url) ?: return null
        if (params["state"]?.singleOrNull() != state) throw RemoteError.Auth("登录状态不匹配，请重试")
        if ("error" in params) throw RemoteError.Auth(if (params["error"]?.singleOrNull() == "access_denied")
            "已取消 OneDrive 授权" else "Microsoft 授权未完成，请重试")
        return params["code"]?.singleOrNull()?.takeIf { it.isNotBlank() }
            ?: throw RemoteError.Auth("未取得 Microsoft 授权，请检查应用注册和帐户权限")
    }

    fun exchange(code: String, http: OkHttpClient = driveHttp): DriveAccount {
        val token = tokens(clientId, http, FormBody.Builder().add("grant_type", "authorization_code")
            .add("code", code).add("code_verifier", verifier).add("redirect_uri", REDIRECT))
        val access = token.getString("access_token")
        val refresh = token.optString("refresh_token").ifBlank { throw RemoteError.Auth("未取得 OneDrive 离线授权") }
        fun info(path: String): JSONObject {
            val request = Request.Builder().url("$GRAPH/$path").header("Authorization", "Bearer $access").build()
            return http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw driveError(response.code, "网盘信息")
                JSONObject(response.body!!.string())
            }
        }
        val me = info("me?\$select=displayName,userPrincipalName")
        val drive = info("me/drive?\$select=id,owner")
        val name = me.optString("displayName", "").ifBlank { me.optString("userPrincipalName", "") }
            .ifBlank { drive.optJSONObject("owner")?.optJSONObject("user")?.optString("displayName").orEmpty() }
            .ifBlank { "OneDrive" }
        return DriveAccount(name, ProtocolSpec.OneDrive(clientId, drive.getString("id")), refresh)
    }

    companion object {
        const val GRAPH = "https://graph.microsoft.com/v1.0"
        const val REDIRECT = "cufiles://oauth"
        // Custom Tabs can normalize a bare authority to a path of '/'. Accept only this exact endpoint.
        private fun responseParams(url: String): Map<String, List<String>>? {
            val target = url.substringBefore('?').substringBefore('#')
            if (target != REDIRECT && target != "$REDIRECT/") return null
            return try {
                URI(url).rawQuery.orEmpty().split('&').groupBy(
                    { URLDecoder.decode(it.substringBefore('='), "UTF-8") },
                    { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") },
                )
            } catch (_: IllegalArgumentException) { throw RemoteError.Auth("Microsoft 登录回调无效") }
            catch (_: java.net.URISyntaxException) { throw RemoteError.Auth("Microsoft 登录回调无效") }
        }

        fun matchesPending(url: String, expected: String?): Boolean {
            if (expected.isNullOrBlank()) return false
            return try { responseParams(url)?.get("state")?.singleOrNull() == expected }
            catch (_: RemoteError.Auth) { false }
        }
        private const val AUTHORITY = "https://login.microsoftonline.com/common/oauth2/v2.0"
        private const val SCOPE = "offline_access User.Read Files.ReadWrite"
        private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        private fun nonce() = encode(ByteArray(32).also { SecureRandom().nextBytes(it) })

        private fun tokens(clientId: String, http: OkHttpClient, grant: FormBody.Builder): JSONObject {
            val form = grant.add("client_id", clientId).add("scope", SCOPE).build()
            val request = Request.Builder().url("$AUTHORITY/token").post(form).build()
            return http.newCall(request).execute().use {
                if (!it.isSuccessful) throw RemoteError.Auth("Microsoft 授权失败，请重新登录 OneDrive（${it.code}）")
                JSONObject(it.body!!.string())
            }
        }

        // Separate connections may share a refresh token when copying within one drive.
        private val locks = Array(16) { Any() }
        fun lock(id: String) = locks[id.hashCode() and 15]
        fun refresh(config: RemoteConfig, http: OkHttpClient): String = synchronized(lock(config.id)) {
            val ref = config.credentialRef ?: throw RemoteError.Auth("请重新登录 OneDrive")
            val saved = SecureCredentialStore.load(ref)?.takeIf { it.sessionToken.isNotBlank() }
                ?: throw RemoteError.Auth("请重新登录 OneDrive")
            val token = tokens((config.spec as ProtocolSpec.OneDrive).clientId, http, FormBody.Builder()
                .add("grant_type", "refresh_token").add("refresh_token", saved.sessionToken))
            val next = token.optString("refresh_token").ifBlank { saved.sessionToken }
            if (next != saved.sessionToken && !SecureCredentialStore.replace(ref, saved, saved.copy(sessionToken = next))) {
                throw RemoteError.Auth("网盘凭证已变更，请重新连接")
            }
            token.getString("access_token")
        }
    }
}

internal class DriveAccount(val name: String, val spec: ProtocolSpec.OneDrive, private val refresh: String) {
    fun save(): RemoteConfig {
        val previous = RemoteStoreStore.stores.value.firstOrNull { (it.spec as? ProtocolSpec.OneDrive)?.driveId == spec.driveId }
        val config = (previous ?: RemoteConfig.draft(RemoteProtocol.ONEDRIVE))
            .copy(spec = spec, user = name, host = "graph.microsoft.com")
        return RemoteStoreStore.upsertWithCredentials(config, RemoteCredentials(sessionToken = refresh))
            ?: throw RemoteError.Auth("无法安全保存 OneDrive 凭证")
    }
}

internal fun driveError(code: Int, path: String): RemoteError = when (code) {
    401 -> RemoteError.Auth("请重新登录 OneDrive")
    403 -> RemoteError.Denied("没有此 OneDrive 项目的访问权限")
    404 -> RemoteError.NotFound(path)
    409, 412 -> RemoteError.Denied("目标已存在或内容已变更")
    429 -> RemoteError.Io("OneDrive 请求频繁，请稍后重试")
    507 -> RemoteError.Io("OneDrive 剩余空间不足")
    else -> RemoteError.Io("OneDrive 请求失败（HTTP $code）")
}
