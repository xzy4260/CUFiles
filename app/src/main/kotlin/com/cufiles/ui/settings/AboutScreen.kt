package com.cufiles.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.R
import com.cufiles.data.AppInfo
import com.cufiles.ui.components.BuildLink
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.components.ProjectActions
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/** 头部与链接在同一个可滚动区域内，避免透明占位层拦截点击。 */
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    onMessage: (String) -> Unit,
    onOpenLicenses: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val listState = rememberLazyListState()
    val header = com.cufiles.ui.glass.rememberScrollHeader(listState.canScrollBackward)
    val context = LocalContext.current
    val versionText = remember(context) {
        AppInfo.formatVersion(AppInfo.versionName(context), AppInfo.versionCode(context))
    }
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val logoBlend = remember(isDark) { AboutBlend.logo(isDark) }
    val scrollProgress by remember {
        derivedStateOf {
            val header = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 }
            when {
                listState.firstVisibleItemIndex > 0 -> 1f
                header == null || header.size == 0 -> 0f
                else -> (listState.firstVisibleItemScrollOffset.toFloat() / header.size).coerceIn(0f, 1f)
            }
        }
    }
    val shaderSupported = !com.cufiles.data.AppSettings.lightRendering && isRuntimeShaderSupported()
    val backdrop: LayerBackdrop? = if (shaderSupported) {
        rememberLayerBackdrop(onDrawUnderlay = { drawRect(colors.surface) })
    } else {
        null
    }
    BackHandler(onBack = onBack)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        topBar = {
            header.Bar(transparentAtRest = true) {
                TopAppBar(
                    title = stringResource(R.string.settings_about_entry),
                    expandable = false,
                    color = Color.Transparent,
                    scrollBehavior = scrollBehavior,
                    titleColor = MiuixTheme.colorScheme.onSurface,
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            CuIcon(
                                symbol = CuSymbols.back,
                                contentDescription = stringResource(R.string.action_back),
                            )
                        }
                    },
                )
            }
        },
    ) { padding ->
        AboutEffectBackground(
            modifier = Modifier.fillMaxSize(),
            backgroundModifier = backdrop?.let { Modifier.layerBackdrop(it) } ?: Modifier,
            alpha = { 1f - scrollProgress },
        ) {
            BoxWithConstraints(Modifier.fillMaxSize().then(header.content())
                .padding(bottom = padding.calculateBottomPadding()).consumeWindowInsets(padding)) {
                val compact = maxHeight < 520.dp
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(top = padding.calculateTopPadding()),
                    modifier = Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical()
                        .nestedScroll(scrollBehavior.nestedScrollConnection),
                    overscrollEffect = null,
                ) {
                    item(key = "aboutHeader") {
                        AboutHeader(versionText, { if (compact) 0f else scrollProgress }, logoBlend, backdrop, compact, onMessage)
                    }
                    item(key = "projectActions") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                            if (!compact) Spacer(Modifier.fillParentMaxHeight())
                            val card = Modifier.widthIn(max = 720.dp).fillMaxWidth()
                            if (backdrop != null) {
                                GlassCard(modifier = card.padding(horizontal = SettingsCardHorizontalOutset)
                                    .padding(bottom = SettingsCardBottomOutset)) {
                                    ProjectActions(onMessage, onOpenLicenses)
                                }
                            } else {
                                SettingsCard(modifier = card) { ProjectActions(onMessage, onOpenLicenses) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutHeader(
    versionText: String,
    scrollProgress: () -> Float,
    logoBlend: List<top.yukonga.miuix.kmp.blur.BlendColorEntry>,
    backdrop: LayerBackdrop?,
    compact: Boolean,
    onMessage: (String) -> Unit,
) {
    val size = if (compact) 76.dp else 112.dp
    val visible by rememberUpdatedState(scrollProgress)
    val linksEnabled by remember { derivedStateOf { visible() < .19f } }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp)
            .padding(top = if (compact) 12.dp else 92.dp, bottom = if (compact) 24.dp else 116.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .requiredSize(size)
                .graphicsLayer {
                    val iconProgress = ((scrollProgress() - 0.35f) / 0.15f).coerceIn(0f, 1f)
                    alpha = 1f - iconProgress
                    val scale = 1f - iconProgress * 0.05f
                    scaleX = scale
                    scaleY = scale
                },
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_about_logo),
                contentDescription = stringResource(R.string.app_name),
                modifier = Modifier.requiredSize(size),
            )
        }

        Text(
            text = stringResource(R.string.app_name),
            modifier = Modifier
                .padding(top = AboutHeaderNameGap, bottom = AboutHeaderNameBottomGap)
                .graphicsLayer {
                    val nameProgress = ((scrollProgress() - 0.20f) / 0.15f).coerceIn(0f, 1f)
                    alpha = 1f - nameProgress
                    val scale = 1f - nameProgress * 0.05f
                    scaleX = scale
                    scaleY = scale
                }
                .aboutHeaderBlur(
                    backdrop = backdrop,
                    cornerRadius = AboutNameCorner,
                    blurRadius = AboutNameBlurRadius,
                    logoBlend = logoBlend,
                ),
            color = MiuixTheme.colorScheme.onSurface,
            fontSize = AboutNameFontSize,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
        )

        Column(Modifier.fillMaxWidth().graphicsLayer {
            val progress = ((scrollProgress() - .05f) / .15f).coerceIn(0f, 1f)
            alpha = 1f - progress
            scaleX = 1f - progress * .05f
            scaleY = scaleX
        }, horizontalAlignment = Alignment.CenterHorizontally) {
            BuildLink(visible = linksEnabled, onMessage = onMessage)
            Text(
                text = stringResource(R.string.about_version, versionText),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun Modifier.aboutHeaderBlur(
    backdrop: LayerBackdrop?,
    cornerRadius: Dp,
    blurRadius: Float,
    logoBlend: List<top.yukonga.miuix.kmp.blur.BlendColorEntry>,
): Modifier = if (backdrop == null) {
    this
} else {
    textureBlur(
        backdrop = backdrop,
        shape = RoundedCornerShape(cornerRadius),
        blurRadius = blurRadius,
        noiseCoefficient = BlurDefaults.NoiseCoefficient,
        colors = BlurColors(blendColors = logoBlend),
        contentBlendMode = BlendMode.DstIn,
    )
}

private val AboutHeaderNameGap = 12.dp
private val AboutHeaderNameBottomGap = 2.dp
private val AboutNameCorner = 16.dp
private const val AboutNameBlurRadius = 150f
private val AboutNameFontSize = 35.sp
