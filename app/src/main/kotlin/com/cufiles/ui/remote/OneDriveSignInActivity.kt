package com.cufiles.ui.remote

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.cufiles.BuildConfig
import com.cufiles.data.remote.OneDriveLogin
import com.cufiles.data.remote.RemoteError
import com.cufiles.theme.CuFilesTheme
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val PENDING = "pendingState"
private const val VERIFIER = "pkceVerifier"
private const val CALLBACK = "com.cufiles.ONEDRIVE_CALLBACK"
private val Context.loginPrefs get() = getSharedPreferences("onedrive", Context.MODE_PRIVATE)

/** Legacy Custom Tabs return through a VIEW intent. Never accept a redirect without an outstanding request. */
class OneDriveRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (intent.action == Intent.ACTION_VIEW && uri != null &&
            OneDriveLogin.matchesPending(uri.toString(), loginPrefs.getString(PENDING, null))) {
            startActivity(Intent(this, OneDriveSignInActivity::class.java).apply {
                action = CALLBACK
                data = uri
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            })
        }
        finish()
    }
}

class OneDriveSignInActivity : ComponentActivity() {
    private var login by mutableStateOf<OneDriveLogin?>(null)
    private var embedded by mutableStateOf(false)
    private var loading by mutableStateOf(true)
    private var domain by mutableStateOf("login.microsoftonline.com")
    private var problem by mutableStateOf<String?>(null)
    private var web: WebView? = null
    private val provider by lazy {
        CustomTabsClient.getPackageName(this, listOf("com.android.chrome", "com.microsoft.emmx", "org.mozilla.firefox"))
    }

    // Auth Tab returns the URI directly. A Custom Tab may deliver cancellation before onNewIntent.
    // Keep the transaction alive until a matching redirect, explicit retry or user exit.
    private val tab = AuthTabIntent.registerActivityResultLauncher(this) { result ->
        if (!isFinishing && !embedded) {
            val uri = result.resultUri
            if (result.resultCode == AuthTabIntent.RESULT_OK && uri != null) {
                if (!complete(uri)) problem = "登录回调无效，请重试"
            } else problem = "登录尚未完成"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val state = savedInstanceState?.getString(PENDING)
        val verifier = savedInstanceState?.getString(VERIFIER)
        if (state != null && verifier != null) {
            login = OneDriveLogin(BuildConfig.ONEDRIVE_CLIENT_ID, verifier, state)
            embedded = savedInstanceState.getBoolean("embedded")
            problem = savedInstanceState.getString("problem")
        }
        if (intent.action == CALLBACK) {
            if (!complete(intent.data)) finish()
            return
        }
        setContent { CuFilesTheme { SignInPage() } }
        if (login == null) begin(useEmbedded = provider == null)
    }

    private fun begin(useEmbedded: Boolean) {
        val request = OneDriveLogin(BuildConfig.ONEDRIVE_CLIENT_ID)
        login = request
        embedded = useEmbedded
        problem = null
        loading = true
        domain = "login.microsoftonline.com"
        loginPrefs.edit().putString(PENDING, if (useEmbedded) null else request.state).apply()
        if (useEmbedded) return
        try {
            val auth = AuthTabIntent.Builder().build()
            auth.intent.setPackage(requireNotNull(provider))
            auth.launch(tab, Uri.parse(request.authorizationUrl), Uri.parse(OneDriveLogin.REDIRECT).scheme!!)
        } catch (_: ActivityNotFoundException) {
            begin(useEmbedded = true)
        } catch (_: SecurityException) {
            begin(useEmbedded = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == CALLBACK && !embedded) complete(intent.data)
    }

    private fun complete(uri: Uri?): Boolean {
        val request = login ?: return false
        if (isFinishing || uri == null || !OneDriveLogin.matchesPending(uri.toString(), request.state)) return false
        try {
            val code = request.codeFrom(uri.toString()) ?: return false
            setResult(RESULT_OK, Intent().putExtra("code", code).putExtra("verifier", request.verifier))
        } catch (error: RemoteError.Auth) {
            setResult(RESULT_CANCELED, Intent().putExtra("error", error.userMessage))
        }
        finish()
        return true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // Android may reclaim this activity while the browser or Authenticator is foregrounded.
        login?.let {
            outState.putString(PENDING, it.state)
            outState.putString(VERIFIER, it.verifier)
            outState.putBoolean("embedded", embedded)
            outState.putString("problem", problem)
        }
        super.onSaveInstanceState(outState)
    }

    override fun finish() {
        if (login?.state == loginPrefs.getString(PENDING, null)) loginPrefs.edit().remove(PENDING).apply()
        login = null
        super.finish()
    }

    override fun onPause() { web?.onPause(); super.onPause() }
    override fun onResume() {
        super.onResume()
        web?.apply { onResume(); postInvalidateOnAnimation() }
    }

    @Composable
    private fun SignInPage() {
        val request = login ?: return
        val error = problem
        Scaffold(containerColor = MiuixTheme.colorScheme.background, contentWindowInsets = WindowInsets(0)) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { finish() }) { CuIcon(CuSymbols.cancel, "取消登录") }
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text("登录 OneDrive", style = MiuixTheme.textStyles.body1)
                        Text(domain, style = MiuixTheme.textStyles.footnote2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    if (embedded && error == null) IconButton(onClick = { begin(true) }) { CuIcon(CuSymbols.refresh, "重新登录") }
                }
                if (embedded && error == null) key(request) {
                    LaunchedEffect(loading) {
                        if (loading) { delay(45000); if (loading) problem = "登录页加载超时" }
                    }
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        AndroidView(factory = { signInView(request) }, modifier = Modifier.fillMaxSize(),
                            onRelease = { if (web === it) web = null; it.stopLoading(); it.destroy() })
                        if (loading) InfiniteProgressIndicator(Modifier.align(Alignment.Center).size(30.dp))
                    }
                } else Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    if (error == null) InfiniteProgressIndicator(Modifier.size(32.dp))
                    Text(error ?: "正在等待 Microsoft 授权", style = MiuixTheme.textStyles.body1)
                    if (error != null) Button(onClick = { begin(provider == null) }, colors = ButtonDefaults.buttonColorsPrimary()) {
                        Text("重新登录")
                    }
                    if (provider != null) Button(onClick = { begin(true) }) { Text("使用内置登录页") }
                }
            }
        }
    }

    /** Fallback for devices without a browser that can host tabs. No JavaScript bridge or file access. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun signInView(request: OneDriveLogin) = WebView(this).apply {
        web = this
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        isSaveEnabled = false
        webViewClient = object : WebViewClient() {
            private fun current(view: WebView) = web === view && login === request && !isFinishing

            override fun shouldOverrideUrlLoading(view: WebView, navigation: WebResourceRequest): Boolean {
                if (!current(view)) return true
                val uri = navigation.url
                if (navigation.isForMainFrame && uri.scheme == "cufiles") {
                    if (!complete(uri)) problem = "登录回调无效，请重试"
                    return true
                }
                return uri.scheme != "https"
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (!current(view)) return
                val uri = Uri.parse(url)
                if (complete(uri)) return
                domain = uri.host.orEmpty()
                loading = true
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (current(view) && view.url == url && !complete(Uri.parse(url))) loading = false
            }
            override fun onReceivedError(view: WebView, navigation: WebResourceRequest, error: WebResourceError) {
                if (current(view) && navigation.isForMainFrame && !complete(navigation.url)) problem = "无法载入 Microsoft 登录页"
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (current(view)) problem = "登录页已停止运行，请重试"
                return true
            }
        }
        loadUrl(request.authorizationUrl)
    }
}
