package com.cufiles.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.R
import com.cufiles.ui.Motion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal class LicenseEntry(val name: String, val license: String, vararg val assets: String)

private const val APACHE = "Apache-2.0"
internal val licenseGroups = linkedMapOf(
    "应用" to listOf(LicenseEntry("CUFiles", "GNU AGPL-3.0", "AGPL-3.0")),
    "界面与运行环境" to listOf(
        LicenseEntry("Miuix", "Apache-2.0", APACHE),
        LicenseEntry("AndroidX · Jetpack Compose", "Apache-2.0", APACHE),
        LicenseEntry("Kotlin · Coroutines · Serialization", "Apache-2.0", APACHE),
        LicenseEntry("MaterialKolor", "MIT · Apache-2.0", "MaterialKolor", APACHE),
        LicenseEntry("Guava · FailureAccess", "Apache-2.0", "Guava-NOTICE", APACHE),
        LicenseEntry("JSpecify · Poko · JetBrains Annotations", "Apache-2.0", APACHE),
        LicenseEntry("Desugar JDK Libraries", "GPL-2.0 · Classpath Exception", "Desugar"),
    ),
    "媒体、字体与文档" to listOf(
        LicenseEntry("FFmpeg", "LGPL-2.1-or-later", "FFmpeg", "FFmpeg-LGPL-2.1"),
        LicenseEntry("Media3 · ExifInterface · AndroidSVG", "Apache-2.0", "Viewer-NOTICE", APACHE),
        LicenseEntry("FreeType", "FreeType License", "FreeType"),
        LicenseEntry("Brotli", "MIT", "Brotli"),
        LicenseEntry("CommonMark Java", "BSD-2-Clause", "CommonMark"),
    ),
    "文件、归档与授权" to listOf(
        LicenseEntry("Android apksig · Zip4j", "Apache-2.0", APACHE),
        LicenseEntry("Apache Commons", "Apache-2.0 · 版权声明", "Commons-NOTICE", APACHE),
        LicenseEntry("XZ for Java", "0BSD", "XZ"),
        LicenseEntry("Junrar", "UnRAR License", "Junrar"),
        LicenseEntry("Shizuku API", "MIT", "Shizuku"),
        LicenseEntry("Dhizuku API", "MIT", "Dhizuku"),
    ),
    "网络与基础组件" to listOf(
        LicenseEntry("JSch · JZlib · jBCrypt", "BSD 风格许可 · ISC", "JSch"),
        LicenseEntry("SMBJ · ASN One", "Apache-2.0", APACHE),
        LicenseEntry("Bouncy Castle", "Bouncy Castle Licence", "BouncyCastle"),
        LicenseEntry("SLF4J", "MIT", "SLF4J"),
    ),
)

@Composable
internal fun LicensesScreen(onBack: () -> Unit) {
    val list = rememberLazyListState()
    val listBar = MiuixScrollBehavior()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val entry = remember(selected) { licenseGroups.values.flatten().find { it.name == selected } }
    fun back() { if (selected != null) selected = null else onBack() }
    BackHandler { back() }
    // Keep the list's collapse and scroll position together across the reader transition.
    AnimatedContent(entry, modifier = Modifier.fillMaxSize(), transitionSpec = {
        val sign = if (targetState == null) -1 else 1
        slideInHorizontally(Motion.standard(Motion.PageEnter)) { it * sign } togetherWith
            slideOutHorizontally(Motion.standard(Motion.PageEnter)) { -it * sign }
    }, label = "licenseReader") { item ->
        if (item == null) {
            ReadingScaffold(stringResource(R.string.about_licenses), ::back, listBar) { padding, behavior ->
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                    contentAlignment = Alignment.TopCenter) {
                    LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize().settingsPageScroll(behavior),
                        state = list, overscrollEffect = null, contentPadding = PaddingValues(
                            top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 20.dp)) {
                        for ((title, entries) in licenseGroups) item(key = title) {
                            Column {
                                CuSmallTitle(text = title)
                                SettingsCard {
                                    for (component in entries) ArrowPreference(title = component.name,
                                        summary = component.license, onClick = { selected = component.name })
                                }
                            }
                        }
                    }
                }
            }
        } else ReadingScaffold(item.name, ::back) { padding, behavior ->
            LicenseText(item, padding, behavior)
        }
    }
}

@Composable
private fun LicenseText(item: LicenseEntry, padding: PaddingValues, behavior: ScrollBehavior) {
    val assets = LocalContext.current.assets
    val text by produceState<String?>(null, item) {
        value = withContext(Dispatchers.IO) {
            try {
                item.assets.joinToString("\n\n") { file -> assets.open("licenses/$file.txt").bufferedReader().use { it.readText() } }
            } catch (_: java.io.IOException) { "无法读取许可文件" }
        }
    }
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        contentAlignment = Alignment.Center) {
        val body = text
        if (body == null) InfiniteProgressIndicator(color = MiuixTheme.colorScheme.primary)
        else SelectionContainer(Modifier.widthIn(max = 720.dp).fillMaxSize().settingsPageScroll(behavior)
            .verticalScroll(rememberScrollState(), overscrollEffect = null).padding(padding)) {
            Text(body, style = MiuixTheme.textStyles.body2, lineHeight = 23.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 16.dp))
        }
    }
}
