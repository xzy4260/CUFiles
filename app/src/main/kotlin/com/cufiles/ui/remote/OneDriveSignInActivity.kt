package com.cufiles.ui.remote

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.cufiles.data.remote.OneDriveLogin
import com.cufiles.data.remote.RemoteError
import com.cufiles.theme.CuFilesTheme
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Isolated from the HTML viewer. No JavaScript interface, file access or external intents. */
class OneDriveSignInActivity : ComponentActivity() {
    private var loading by mutableStateOf(true)
    private var domain by mutableStateOf("login.microsoftonline.com")
    private var failure by mutableStateOf(false)
    private lateinit var login: OneDriveLogin

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val client = intent.getStringExtra("clientId").orEmpty()
        if (!OneDriveLogin.valid(client)) { finish(); return }
        login = OneDriveLogin(client)
        setContent {
            CuFilesTheme {
                Scaffold(containerColor = MiuixTheme.colorScheme.background, contentWindowInsets = WindowInsets(0)) {
                    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { finish() }) { CuIcon(CuSymbols.cancel, "取消登录") }
                            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                Text("登录 OneDrive", style = MiuixTheme.textStyles.body1)
                                Text(domain, style = MiuixTheme.textStyles.footnote2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                            if (loading) InfiniteProgressIndicator(Modifier.padding(end = 14.dp).size(22.dp))
                        }
                        if (failure) {
                            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("无法载入 Microsoft 登录页")
                                Button(onClick = { failure = false }, modifier = Modifier.padding(16.dp)) { Text("重试") }
                            }
                        } else AndroidView(factory = { signInView() }, modifier = Modifier.fillMaxSize(),
                            onRelease = { it.stopLoading(); it.destroy() })
                    }
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun signInView() = WebView(this).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        isSaveEnabled = false
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.scheme != "https") return true
                if (!request.isForMainFrame) return false
                if (url.toString().substringBefore('?') == OneDriveLogin.REDIRECT) {
                    if (isFinishing) return true
                    try {
                        val code = login.codeFrom(url.toString()) ?: return true
                        setResult(RESULT_OK, Intent().putExtra("clientId", login.clientId)
                            .putExtra("code", code).putExtra("verifier", login.verifier))
                    } catch (error: RemoteError) {
                        setResult(RESULT_CANCELED, Intent().putExtra("error", error.userMessage))
                    }
                    finish()
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                domain = android.net.Uri.parse(url).host.orEmpty()
                loading = true
            }
            override fun onPageFinished(view: WebView, url: String) { loading = false }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && !isFinishing) { loading = false; failure = true }
            }
        }
        loadUrl(login.authorizationUrl)
    }
}
