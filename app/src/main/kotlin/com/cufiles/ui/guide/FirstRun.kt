package com.cufiles.ui.guide

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.data.GrantStateStore
import com.cufiles.data.OnboardingStore
import com.cufiles.ui.AgreementText
import com.cufiles.ui.components.*
import com.cufiles.ui.grant.*
import com.cufiles.ui.settings.SettingsCard
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import com.cufiles.ui.settings.ReadingScaffold
import com.cufiles.ui.settings.settingsPageScroll

@Composable
internal fun FirstRun(resumeAccess: Boolean, onComplete: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val toast = remember { CuToastHostState() }
    val version = AgreementText.VERSION
    val accepted = remember { OnboardingStore.agreementAccepted(context, version) }
    var checked by rememberSaveable(version) { mutableStateOf(accepted) }
    val pending = remember { OnboardingStore.pendingStep(context, version) }
    var step by remember { mutableStateOf(GuideStep.resume(pending, accepted, resumeAccess)) }
    val access = remember { GuideAccess(context) }
    val requestStorage = rememberStorageRequest(access)
    var restoring by remember { mutableStateOf(resumeAccess && accepted && pending == null &&
        GrantStateStore.hasCompletedSetup(context) && ADVANCED_METHODS_IN_UI.any { it in GrantStateStore.authorizedMethods.value }) }
    var leaving by remember { mutableStateOf(false) }
    val scrolls = remember { GuideStep.entries.associateWith { ScrollState(0) } }
    val scroll = scrolls.getValue(step)
    // The bottom spacing of a statement is decorative, so it never costs an extra tap.
    val inset = with(LocalDensity.current) { 12.dp.roundToPx() }
    val more by remember(step, inset) { derivedStateOf {
        step.sections.isNotEmpty() && scroll.maxValue - scroll.value > inset
    } }
    val colors = MiuixTheme.colorScheme

    fun move(target: GuideStep) {
        OnboardingStore.checkpoint(context, version, target.name)
        step = target
    }
    fun back() {
        if (leaving || access.busy) return
        val previous = step.previous
        if (previous == null) activity?.finish() else move(previous)
    }
    fun proceed() {
        if (leaving || access.busy) return
        if (more) {
            scope.launch {
                val distance = (scroll.viewportSize - inset * 2).coerceAtLeast(1)
                scroll.animateScrollTo((scroll.value + distance).coerceAtMost(scroll.maxValue))
            }
            return
        }
        when (step) {
            GuideStep.DISCLAIMER -> {
                val next = step.next(checked, false) ?: return
                OnboardingStore.markAgreementAccepted(context, version)
                move(next)
            }
            GuideStep.ACCESS, GuideStep.READY -> {
                val from = step
                scope.launch {
                    val readable = access.verify()
                    if (step != from || leaving) return@launch
                    if (!readable) {
                        if (from == GuideStep.READY) move(GuideStep.ACCESS)
                        toast.showToast("请先确认文件访问权限", tone = CuToastTone.Error)
                    } else if (from == GuideStep.ACCESS) {
                        from.next(checked, true)?.let(::move)
                    } else {
                        leaving = true
                        GrantStateStore.completeSetup(context)
                        OnboardingStore.checkpoint(context, version, null)
                        onComplete()
                    }
                }
            }
            else -> step.next(checked, false)?.let(::move)
        }
    }
    if (restoring) {
        LaunchedEffect(access) {
            access.refresh(waitForService = true)
            if (access.canContinue && access.verify()) {
                leaving = true
                onComplete()
            } else restoring = false
        }
        Box(Modifier.fillMaxSize().background(colors.background), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(size = 28.dp)
        }
        return
    }
    if (step == GuideStep.ACCESS || step == GuideStep.READY) {
        ObserveGuideAccess(access)
        LaunchedEffect(step, access.canContinue, access.refreshing) {
            if (step == GuideStep.READY && !access.refreshing && !access.canContinue && !leaving) move(GuideStep.ACCESS)
        }
    }
    BackHandler { back() }
    val action = when {
        access.verifying -> "正在验证…"
        more -> "继续阅读"
        step == GuideStep.WELCOME -> "开始设置"
        step == GuideStep.DISCLAIMER -> "同意并继续"
        step == GuideStep.READY -> "进入 CUFiles"
        else -> "下一步"
    }
    val enabled = !leaving && !access.busy && when (step) {
        GuideStep.DISCLAIMER -> more || checked
        GuideStep.ACCESS, GuideStep.READY -> access.canContinue
        else -> true
    }
    val dark = colors.background.luminance() < .5f
    val sky = remember(dark) {
        Brush.verticalGradient(if (dark) listOf(Color(0xff0b1628), Color(0xff050a12), Color.Black)
            else listOf(Color(0xffe3eeff), Color(0xffeff6ff), Color(0xfff8fbff)))
    }
    Scaffold(modifier = Modifier.fillMaxSize().background(sky), containerColor = Color.Transparent,
        snackbarHost = { CuToastHost(toast) }) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
            .windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.TopCenter) {
            val split = maxWidth > 470.dp && maxWidth > maxHeight * 1.12f
            val compact = maxHeight < 690.dp
            val artSize = if (compact) 68.dp else 80.dp
            val topSpace = if (compact) 15.dp else (maxHeight * .076f).coerceAtMost(76.dp)
            val margin = if (compact) 4.dp else 14.dp
            val slide = tween<androidx.compose.ui.unit.IntOffset>(480, easing = CubicBezierEasing(.24f, .82f, .29f, 1f))
            val body = @Composable {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    StepBar(step, !access.busy, compact, ::back)
                    if (!split) {
                        Spacer(Modifier.height(topSpace))
                        GuideArt(step, Modifier.size(artSize), access.grantEvent)
                        Spacer(Modifier.height(if (compact) 2.dp else 6.dp))
                    }
                    AnimatedContent(targetState = step, modifier = Modifier.fillMaxWidth().weight(1f),
                        transitionSpec = {
                            val sign = if (targetState.ordinal > initialState.ordinal) 1 else -1
                            (slideInHorizontally(slide) { it * sign } togetherWith
                                slideOutHorizontally(slide) { -it * sign }).using(null)
                        }, label = "guideText") { page ->
                        Column(Modifier.fillMaxSize().overScrollVertical()
                            .verticalScroll(scrolls.getValue(page), overscrollEffect = null).padding(horizontal = margin, vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(page.title, fontSize = if (compact) 27.sp else 32.sp,
                                lineHeight = if (compact) 35.sp else 42.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 18.dp).semantics { heading() })
                            Text(page.subtitle, fontSize = 14.sp, lineHeight = 20.sp, color = colors.onSurfaceVariantSummary,
                                textAlign = TextAlign.Center, modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = if (compact) 19.dp else 42.dp))
                            when (page) {
                                GuideStep.WELCOME -> FeatureList(ready = false, compact)
                                GuideStep.ACCESS -> AccessOptions(access, compact, requestStorage)
                                GuideStep.READY -> {
                                    FeatureList(ready = true, compact)
                                    OptionalNotifications()
                                    Text("文件访问已就绪", color = colors.primary, style = MiuixTheme.textStyles.body2,
                                        modifier = Modifier.padding(top = 4.dp))
                                }
                                else -> Statement(page) { message -> scope.launch { toast.showToast(message) } }
                            }
                        }
                    }
                    if (step == GuideStep.DISCLAIMER) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).toggleable(value = checked, role = Role.Checkbox,
                            interactionSource = remember { MutableInteractionSource() }, indication = null,
                            onValueChange = { checked = it }).heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Text("我已阅读并同意上述声明和隐私说明", style = MiuixTheme.textStyles.body2)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 26.dp, end = 26.dp, top = 8.dp, bottom = if (compact) 10.dp else 28.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        val height = if (compact) 48.dp else 52.dp
                        if (step == GuideStep.DISCLAIMER) {
                            Button(onClick = {
                                OnboardingStore.clearAgreement(context)
                                activity?.finish()
                            }, modifier = Modifier.weight(1f), minWidth = 0.dp, minHeight = height,
                                insideMargin = PaddingValues(8.dp), cornerRadius = 26.dp) {
                                Text("不同意并退出", style = MiuixTheme.textStyles.button, textAlign = TextAlign.Center)
                            }
                        }
                        Button(onClick = ::proceed, enabled = enabled, colors = ButtonDefaults.buttonColorsPrimary(),
                            modifier = Modifier.weight(1.18f), minWidth = 0.dp, minHeight = height, insideMargin = PaddingValues(8.dp), cornerRadius = 26.dp) {
                            Text(action, style = MiuixTheme.textStyles.button, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
            if (split) {
                Row(Modifier.widthIn(max = 1100.dp).fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(.86f), contentAlignment = Alignment.Center) {
                        GuideArt(step, Modifier.size(102.dp), access.grantEvent)
                    }
                    Box(Modifier.weight(1.14f)) { body() }
                }
            } else Box(Modifier.widthIn(max = 550.dp).fillMaxSize()) { body() }
        }
    }
}

@Composable
private fun StepBar(step: GuideStep, enabled: Boolean, compact: Boolean, back: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val count = GuideStep.entries.size
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp).heightIn(min = if (compact) 46.dp else 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(62.dp)) {
            if (step.previous != null) IconButton(onClick = back, enabled = enabled) { CuIcon(CuSymbols.back, "上一步") }
        }
        Spacer(Modifier.weight(1f))
        Text("${step.ordinal + 1} / $count", style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary,
            textAlign = TextAlign.Center, modifier = Modifier.width(62.dp).semantics { stateDescription = "第 ${step.ordinal + 1} 步，共 $count 步" })
    }
}

@Composable
private fun FeatureList(ready: Boolean, compact: Boolean) {
    val features = if (ready) listOf(
        Triple(CuSymbols.folder, "选择目标目录", "在另一栏打开文件要去的文件夹。"),
        Triple(CuSymbols.moveFile, "长按或拖动", "长按选择操作，或拖到另一栏。"),
        Triple(CuSymbols.selectAll, "右滑多选", "在文件行向右滑动，再点选其他文件。"),
    ) else listOf(
        Triple(CuSymbols.gridView, "双栏协作", "一边找文件，一边选目标目录。"),
        Triple(CuSymbols.pencil, "直接查看与编辑", "预览音频、字体和压缩包，编辑文本。"),
        Triple(CuSymbols.cloud, "连接网络存储", "在本机和远程目录之间传输文件。"),
    )
    SettingsCard {
        for ((i, feature) in features.withIndex()) {
            if (i > 0) HorizontalDivider(Modifier.padding(start = 64.dp, end = 17.dp), color = MiuixTheme.colorScheme.dividerLine)
            BasicComponent(title = feature.second, summary = feature.third,
                insideMargin = PaddingValues(horizontal = 18.dp, vertical = if (compact) 10.dp else 16.dp), startAction = {
                    CuIcon(feature.first, null, tint = MiuixTheme.colorScheme.primary, size = 27.dp, modifier = Modifier.padding(end = 8.dp))
                })
        }
    }
}

@Composable
private fun Statement(step: GuideStep, onMessage: (String) -> Unit) {
    val colors = MiuixTheme.colorScheme
    SettingsCard {
        Column(Modifier.padding(horizontal = 19.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            for (section in step.sections) Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(section.title, style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.SemiBold)
                Text(section.body, style = MiuixTheme.textStyles.body2, lineHeight = 22.sp, color = colors.onSurfaceVariantSummary)
                if (section.showRepository) RepositoryLink(onMessage)
            }
        }
    }
    if (step == GuideStep.USE) Text("版本 ${AgreementText.VERSION}  ·  ${AgreementText.EFFECTIVE_DATE} 生效",
        style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary, modifier = Modifier.padding(horizontal = 18.dp))
}

@Composable
internal fun NoticesPage(onBack: () -> Unit, onMessage: (String) -> Unit) {
    BackHandler(onBack = onBack)
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    ReadingScaffold("使用声明与隐私", onBack) { padding, behavior ->
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            contentAlignment = Alignment.TopCenter) {
            SelectionContainer {
                LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize().settingsPageScroll(behavior), overscrollEffect = null,
                    state = list, contentPadding = PaddingValues(top = padding.calculateTopPadding(),
                        bottom = padding.calculateBottomPadding() + 22.dp)) {
                    for (step in GuideStep.entries.filter { it.sections.isNotEmpty() }) item(step.name) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(step.title, style = MiuixTheme.textStyles.title3, modifier = Modifier.fillMaxWidth()
                                .padding(start = 26.dp, top = 18.dp, bottom = 12.dp).semantics { heading() })
                            Statement(step, onMessage)
                        }
                    }
                }
            }
        }
    }
}
