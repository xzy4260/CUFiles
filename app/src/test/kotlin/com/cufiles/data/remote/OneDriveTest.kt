package com.cufiles.data.remote

import com.cufiles.ui.remote.networkRowTitle
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class OneDriveTest {
    private val spec = ProtocolSpec.OneDrive("55c21656-1db8-4ed5-b8ba-717eb36ddbec", "account!A")
    private val config = RemoteConfig.draft(RemoteProtocol.ONEDRIVE).copy(spec = spec, host = "graph.microsoft.com", user = "林舟")

    @Test fun `relinking preserves the alias and removing the store clears the refresh token`() {
        val store = com.cufiles.data.RemoteStoreStore
        val key = SecureCredentialStore.CipherCore.testKey()
        SecureCredentialStore.installForTest(FakePrefs(), SecureCredentialStore.CipherCore(SecureCredentialStore.StaticKeyProvider(key)))
        try {
            val first = DriveAccount("林舟", spec, "first-refresh").save()
            assertFalse(first.encode().contains("first-refresh"))
            store.upsert(first.withName("工作"))
            val second = DriveAccount("林舟", spec, "new-refresh").save()
            assertEquals(first.id, second.id)
            assertEquals("工作", second.displayName)
            val auth = mock { request ->
                val grant = Buffer().apply { request.body!!.writeTo(this) }.readUtf8()
                assertTrue(grant.contains("refresh_token=new-refresh"))
                200 to """{"access_token":"access","refresh_token":"rotated"}"""
            }
            assertEquals("access", OneDriveLogin.refresh(second, auth))
            assertEquals("rotated", store.credentialsOf(second)?.sessionToken)
            store.remove(second.id)
            assertNull(store.credentialsOf(second))
        } finally {
            store.reset()
            SecureCredentialStore.installForTest(null, null)
        }
    }
    private fun mock(handler: (Request) -> Pair<Int, String>) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val (code, value) = handler(request)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test").apply {
            if (code == 302) header("Location", value)
        }.body(value.toResponseBody()).build()
    }.build()

    @Test fun `only the registered redirect and matching state can complete login`() {
        val login = OneDriveLogin(spec.clientId)
        val auth = login.authorizationUrl.toHttpUrl()
        assertEquals("login.microsoftonline.com", auth.host)
        assertEquals("cufiles://oauth", auth.queryParameter("redirect_uri"))
        assertEquals(spec.clientId, auth.queryParameter("client_id"))
        assertEquals("S256", auth.queryParameter("code_challenge_method"))
        assertFalse(auth.toString().contains(login.verifier))
        val redirect = OneDriveLogin.REDIRECT + "?code=test%2Bcode&state=${login.state}"
        assertEquals("test+code", login.codeFrom(redirect))
        assertEquals("a&b=c+", login.codeFrom("cufiles://oauth?code=a%26b%3Dc%2B&state=${login.state}#_"))
        for (other in listOf("https://oauth", "cufiles://oauth.example", "cufiles://oauth/extra", "cufiles://other@oauth", "cufiles://oauth:443")) {
            assertNull(login.codeFrom(redirect.replace(OneDriveLogin.REDIRECT, other)))
        }
        assertThrows(RemoteError.Auth::class.java) { login.codeFrom("$redirect&code=other") }
        assertThrows(RemoteError.Auth::class.java) { login.codeFrom("$redirect&error=access_denied") }
        assertThrows(RemoteError.Auth::class.java) { login.codeFrom("$redirect&bad=%") }
        assertThrows(RemoteError.Auth::class.java) { login.codeFrom("$redirect&state=other") }
        assertThrows(RemoteError.Auth::class.java) { login.codeFrom(redirect.replace(login.state, "other")) }
        val account = login.exchange("test+code", mock { request ->
            when (request.url.encodedPath) {
                "/common/oauth2/v2.0/token" -> {
                    val grant = Buffer().apply { request.body!!.writeTo(this) }.readUtf8()
                    assertTrue(grant.contains("code_verifier=${login.verifier}"))
                    assertTrue(grant.contains("redirect_uri=cufiles%3A%2F%2Foauth"))
                    assertTrue(grant.contains("client_id=${spec.clientId}"))
                    assertFalse(grant.contains("client_secret"))
                    200 to """{"access_token":"access","refresh_token":"refresh"}"""
                }
                "/v1.0/me" -> 200 to """{"displayName":"林舟"}"""
                "/v1.0/me/drive" -> 200 to """{"id":"account!A"}"""
                else -> error("unexpected request")
            }
        })
        assertEquals(config.user, account.name)
        assertEquals(spec, account.spec)
        val restored = RemoteConfig.decode(config.encode())!!
        assertEquals(config, restored)
        assertEquals("林舟", networkRowTitle(restored))
        assertEquals("我的云盘", networkRowTitle(restored.withName("我的云盘")))
    }

    @Test fun `browser callback is bound to a single pending sign in across activity recreation`() {
        val start = OneDriveLogin(spec.clientId)
        val restored = OneDriveLogin(spec.clientId, start.verifier, start.state)
        val callback = "cufiles://oauth/?state=${start.state}&code=a%2Bb%2Fc%3D&session_state=opaque#_"
        assertTrue(OneDriveLogin.matchesPending(callback, restored.state))
        assertEquals("a+b/c=", restored.codeFrom(callback))
        assertEquals(start.authorizationUrl, restored.authorizationUrl)
        assertFalse(OneDriveLogin.matchesPending(callback, null))
        val retry = OneDriveLogin(spec.clientId)
        assertFalse(OneDriveLogin.matchesPending(callback, retry.state))
        assertThrows(RemoteError.Auth::class.java) { retry.codeFrom(callback) }
        for (bad in listOf("cufiles://oauth?state=${start.state}&state=${start.state}",
            "cufiles://oauth?state=%", "cufiles://oauth/?code=x", "cufiles://oauth#?state=${start.state}",
            "cufiles://oauth/other?state=${start.state}", "cufiles://oauth@host?state=${start.state}")) {
            assertFalse(OneDriveLogin.matchesPending(bad, restored.state))
        }
        val cancelled = "cufiles://oauth?error=access_denied&state=${start.state}"
        assertTrue(OneDriveLogin.matchesPending(cancelled, restored.state))
        assertThrows(RemoteError.Auth::class.java) { restored.codeFrom(cancelled) }
    }

    @Test fun `paging download and upload use the correct credentials and fragment lengths`() = runBlocking {
        var refreshCount = 0
        val ranges = mutableListOf<String>()
        val bytes = ByteArray(3276800 + 49) { it.toByte() }
        val uploaded = Buffer()
        val http = mock { request ->
            val path = request.url.encodedPath
            if (request.url.host == "graph.microsoft.com") {
                assertEquals("Bearer access$refreshCount", request.header("Authorization"))
            } else assertNull(request.header("Authorization"))
            when {
                refreshCount == 1 -> 401 to ""
                path.endsWith("/root") -> 200 to """{"id":"root"}"""
                path.endsWith("/children") -> 200 to """{"value":[{"name":"A #1.png","size":5}],"@odata.nextLink":"https://graph.microsoft.com/v1.0/more"}"""
                path.endsWith("/more") -> 200 to """{"value":[{"name":"照片","folder":{}}]}"""
                path.endsWith("/A%20%231.png:/content") -> 302 to "https://files.example.org/data"
                path == "/data" -> 200 to "hello"
                path.endsWith("/createUploadSession") -> 200 to """{"uploadUrl":"https://files.example.org/upload"}"""
                path == "/upload" && request.method == "PUT" -> {
                    ranges += request.header("Content-Range")!!
                    request.body!!.writeTo(uploaded)
                    if (uploaded.size == bytes.size.toLong()) 201 to """{"size":${bytes.size}}""" else 202 to "{}"
                }
                else -> error("unexpected $path")
            }
        }
        val client = OneDriveClient(config, http) { "access${++refreshCount}" }
        client.connect().getOrThrow()
        assertEquals(2, refreshCount)
        val items = client.list("/").getOrThrow()
        assertTrue(items.last().isDirectory)
        assertEquals("hello", client.openRead(items.first().path).getOrThrow().use { String(it.readBytes()) })
        client.writeFile("/video.mp4", bytes.size.toLong(), bytes.inputStream()).getOrThrow()
        assertEquals(listOf("bytes 0-3276799/3276849", "bytes 3276800-3276848/3276849"), ranges)
        assertArrayEquals(bytes, uploaded.readByteArray())
    }

    @Test fun `move uses destination parent id and conflicts never delete the source`() = runBlocking {
        val methods = mutableListOf<String>()
        val http = mock { request ->
            methods.add(request.method)
            when (request.method) {
                "PATCH" -> {
                    val payload = Buffer().apply { request.body!!.writeTo(this) }.readUtf8()
                    assertTrue(payload.contains("\"id\":\"target\""))
                    assertTrue(payload.contains("\"name\":\"note.txt\""))
                    409 to "{}"
                }
                else -> 200 to """{"id":"target"}"""
            }
        }
        val client = OneDriveClient(config, http) { "token" }
        client.connect().getOrThrow()
        assertTrue(client.rename("/a.txt", "/new/note.txt").exceptionOrNull() is RemoteError.Denied)
        assertTrue(client.delete("/").isFailure)
        assertEquals(listOf("GET", "GET", "PATCH"), methods)
    }
}
