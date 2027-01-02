package com.cufiles.ui.editor

import android.annotation.SuppressLint
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebChromeClient
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.cufiles.core.ArchivePaths
import com.cufiles.data.FileEntry
import com.cufiles.ui.Dimens
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.media.MediaLoadingIndicator
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class PreviewFormat { HTML, MARKDOWN }

internal fun previewFormat(extension: String): PreviewFormat? = when (extension.lowercase(Locale.ROOT)) {
    "html", "htm" -> PreviewFormat.HTML
    "md", "markdown", "mdown", "mkd" -> PreviewFormat.MARKDOWN
    else -> null
}

internal object MarkdownPreview {
    private val extensions = listOf(TablesExtension.create(), StrikethroughExtension.create(), TaskListItemsExtension.create())
    private val parser = Parser.builder().extensions(extensions).build()
    private val renderer = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).sanitizeUrls(true).build()

    fun render(text: String): String = renderer.render(parser.parse(text))
}

private fun Color.css() = String.format(Locale.ROOT, "#%06x", toArgb() and 0xFFFFFF)

private fun markdownPage(text: String, surface: String, ink: String, accent: String) = """
    <!doctype html><html><head><meta charset="utf-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <style>
    body{margin:auto;padding:16px 20px 64px;max-width:48rem;color:$ink;background:$surface;
    font:16px/1.75 system-ui,sans-serif;overflow-wrap:anywhere}h1,h2,h3,h4{line-height:1.32;margin:1.25em 0 .5em}
    h1{font-size:1.8em}h2{font-size:1.45em}body>:first-child{margin-top:.3em}a{color:$accent}
    img{max-width:100%;height:auto}blockquote{border-left:3px solid $accent;margin:1em 0;padding:0 1em;opacity:.82}
    code,pre{border-radius:6px;background:rgba(128,128,128,.14);font: .9em/1.6 monospace}code{padding:2px 5px}
    pre{padding:14px;overflow:auto;border-radius:12px}pre code{padding:0;background:none;font-size:1em}
    table{display:block;overflow:auto;border-collapse:collapse}td,th{padding:6px 12px;border:1px solid rgba(128,128,128,.38)}
    th,tr:nth-child(even){background:rgba(128,128,128,.09)}ul,ol{padding-left:1.5em}li:has(>input[type=checkbox]){list-style:none}
    input[type=checkbox]{accent-color:$accent;margin-left:-1.2em;vertical-align:middle}
    hr{height:1px;background:rgba(128,128,128,.32);border:0;margin:1.5em 0}
    </style></head><body>${MarkdownPreview.render(text)}</body></html>
""".trimIndent()

private const val PreviewHost = "cufiles-preview.invalid"
private val assets = mapOf(
    "css" to "text/css", "js" to "text/javascript", "mjs" to "text/javascript",
    "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif",
    "webp" to "image/webp", "svg" to "image/svg+xml", "avif" to "image/avif", "ico" to "image/x-icon",
    "woff" to "font/woff", "woff2" to "font/woff2", "ttf" to "font/ttf", "otf" to "font/otf",
)

internal fun previewAsset(folder: File, path: String): File? {
    if (path.isEmpty() || '\u0000' in path || path.startsWith('/') || path.split('/').any { it == ".." }) return null
    val root = folder.canonicalFile
    val file = File(root, path).canonicalFile
    return file.takeIf { it.startsWith(root) && it.isFile && it.extension.lowercase() in assets }
}

@Stable
internal class PreviewFindState {
    var open by mutableStateOf(false)
    var query by mutableStateOf("")
        private set
    var count by mutableIntStateOf(0)
        private set
    var current by mutableIntStateOf(0)
        private set
    private var web: WebView? = null

    fun attach(view: WebView) {
        web = view
        view.setFindListener { index, matches, done ->
            if (done && open && query.isNotEmpty() && web === view) {
                count = matches
                current = if (matches == 0) 0 else index + 1
            }
        }
    }

    fun detach(view: WebView) {
        view.setFindListener(null)
        if (web === view) web = null
    }

    fun search(text: String) {
        query = text
        count = 0
        current = 0
        if (text.isEmpty()) web?.clearMatches() else web?.findAllAsync(text)
    }

    fun next(forward: Boolean) { web?.findNext(forward) }
    fun close() { open = false; search("") }
}

@Composable
internal fun PreviewFindBar(find: PreviewFindState) {
    val focus = LocalFocusManager.current
    val colors = MiuixTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(Dimens.topBarHeight).padding(horizontal = Dimens.paneCardInset),
        verticalAlignment = Alignment.CenterVertically) {
        // Miuix disables collapsed fields on older Android versions. The search bar is already open.
        InputField(query = find.query, onQueryChange = find::search, expanded = find.open, onExpandedChange = {},
            label = "在预览中搜索", onSearch = { focus.clearFocus(); find.next(true) }, color = colors.surfaceContainer,
            modifier = Modifier.weight(1f).height(41.dp)
                .semantics { contentDescription = "在预览中搜索" })
        if (find.query.isNotEmpty()) Text("${find.current}/${find.count}", style = MiuixTheme.textStyles.footnote1,
            color = colors.onSurfaceVariantSummary, modifier = Modifier.padding(horizontal = 7.dp))
        EditorAction(CuSymbols.back, "上个", find.count > 0, 90f, compact = true) { focus.clearFocus(); find.next(false) }
        EditorAction(CuSymbols.forward, "下个", find.count > 0, 90f, compact = true) { focus.clearFocus(); find.next(true) }
        EditorAction(CuSymbols.cancel, "关闭搜索", compact = true) { focus.clearFocus(); find.close() }
    }
}

private class PreviewClient(private val folder: File?, val ready: () -> Unit, val failed: () -> Unit) : WebViewClient() {
    private var frameRequested = false

    // loadDataWithBaseURL only enqueues the document. Wait for Chromium to make the new frame drawable.
    override fun onPageCommitVisible(view: WebView, url: String?) = requestFrame(view)
    override fun onPageFinished(view: WebView, url: String?) = requestFrame(view)

    private fun requestFrame(view: WebView) {
        if (frameRequested) return
        frameRequested = true
        view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) = ready()
        })
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        request.url.host != PreviewHost || request.url.fragment == null || request.url.path != "/"

    // Only relative presentation assets can come from disk. The document itself always comes from the buffer.
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val uri = request.url
        // loadDataWithBaseURL gives Chromium the main document as a data URL. Let it consume those bytes.
        if (uri.scheme == "data" || uri.scheme == "blob" || uri.scheme == "about") return null
        if (folder != null && uri.scheme == "https" && uri.host == PreviewHost && request.method == "GET") {
            try {
                val file = previewAsset(folder, uri.path.orEmpty().removePrefix("/"))
                if (file != null) return WebResourceResponse(assets[file.extension.lowercase()], null, file.inputStream())
            } catch (_: Exception) { /* Missing assets use WebView's normal placeholder. */ }
        }
        return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), byteArrayOf().inputStream())
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        failed()
        return true
    }
}

@Composable
internal fun EditorPreview(entry: FileEntry, format: PreviewFormat, text: String, partial: Boolean, find: PreviewFindState) {
    val folder = remember(entry) {
        if (entry.document != null || entry.remote || ArchivePaths.isVirtualPath(entry.path)) null else File(entry.path).parentFile
    }
    key(entry.id) { WebPreview(folder, format, text, partial, find) }
}

@Composable
internal fun HtmlPreviewScreen(html: String, entered: Boolean, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val find = remember { PreviewFindState() }
    var title by remember(html) { mutableStateOf("") }
    com.cufiles.ui.glass.WebPreviewScaffold(title.ifBlank { "单文件 HTML 预览" }, onBack) {
        // Draw the loading UI before the first, potentially expensive, system WebView constructor.
        if (entered) WebPreview(null, PreviewFormat.HTML, html, false, find, onTitle = { title = it })
        else PreviewLoading()
    }
}

@Composable
private fun PreviewLoading() {
    Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surfaceContainer), contentAlignment = Alignment.Center) {
        MediaLoadingIndicator(32.dp)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebPreview(folder: File?, format: PreviewFormat, text: String, partial: Boolean, find: PreviewFindState,
                       onTitle: ((String) -> Unit)? = null) {
    val colors = MiuixTheme.colorScheme
    val context = LocalContext.current
    val surface = colors.surfaceContainer
    val ink = colors.onSurface
    val accent = colors.primary
    val markdown = format == PreviewFormat.MARKDOWN
    val titleChanged by rememberUpdatedState(onTitle)
    var error by remember { mutableStateOf<String?>(null) }
    val web = remember(folder, format, find) {
        try {
            WebView(context).apply {
                settings.apply {
                    allowFileAccess = false
                    allowContentAccess = false
                    blockNetworkLoads = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    javaScriptEnabled = !markdown
                    builtInZoomControls = true
                    displayZoomControls = false
                }
                if (onTitle != null) webChromeClient = object : WebChromeClient() {
                    override fun onReceivedTitle(view: WebView, title: String?) {
                        val value = title.orEmpty().trim().take(512)
                        titleChanged?.invoke(if (value == view.url || value.startsWith("https://$PreviewHost/") ||
                            value == "about:blank" || value.startsWith("data:text/html")) "" else value)
                    }
                }
            }
        } catch (_: RuntimeException) { null } catch (_: LinkageError) { null }
    }
    Column(Modifier.fillMaxSize().background(surface)) {
        if (partial) Text("部分预览，当前只读", style = MiuixTheme.textStyles.footnote1,
            color = accent, modifier = Modifier.padding(horizontal = 18.dp, vertical = 5.dp))
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (web == null || error != null) {
                Text(error ?: "系统 WebView 不可用，请安装或启用后重试", color = ink, modifier = Modifier.padding(24.dp))
                return@Box
            }
            val palette = if (markdown) Triple(surface, ink, accent) else null
            var rendering by remember(web, text, palette) { mutableStateOf(true) }
            // Chromium owns the accelerated surface. Never record this AndroidView in a blur backdrop.
            AndroidView(factory = { web.also(find::attach) }, modifier = Modifier.fillMaxSize().imePadding(),
                onRelease = { find.detach(it); it.webChromeClient = null; it.destroy() }, update = {})
            LaunchedEffect(web, text, palette) {
                try {
                    val html = if (markdown) withContext(Dispatchers.Default) {
                        markdownPage(text, surface.css(), ink.css(), accent.css())
                    } else text
                    web.webViewClient = PreviewClient(folder, ready = { rendering = false },
                        failed = { error = "网页渲染已停止，请退出预览后重试" })
                    web.loadDataWithBaseURL("https://$PreviewHost/", html, "text/html", "UTF-8", null)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = "无法加载预览" }
                catch (_: StackOverflowError) { error = "文档嵌套过深，无法预览" }
                catch (_: OutOfMemoryError) { error = "可用内存不足，无法预览" }
            }
            if (rendering) PreviewLoading()
        }
    }
}
