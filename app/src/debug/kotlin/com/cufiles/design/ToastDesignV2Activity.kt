package com.cufiles.design

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.cufiles.R
import com.cufiles.theme.CuFilesIconTints
import com.cufiles.theme.CuFilesTheme
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.blendColors
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Toast 设计稿 v2 预览页（**仅 debug 构建存在，不进入 release**）。
 *
 * ```
 * am start -S -W -n com.cufiles/.design.ToastDesignV2Activity --es mode board   --es dir A --es dark 0
 * am start -S -W -n com.cufiles/.design.ToastDesignV2Activity --es mode context --es dir B --es dark 1
 * ```
 *
 * `mode` = board | context；`dir` = A | B；`dark` = 0 | 1；
 * `sample`（仅 context）= copy | trash | error | refresh | drag。
 */
class ToastDesignV2Activity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val mode = intent.getStringExtra("mode") ?: "board"
        val dir = intent.getStringExtra("dir") ?: "A"
        val dark = intent.getStringExtra("dark") == "1"
        val sample = intent.getStringExtra("sample") ?: "copy"
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        setContent {
            CuFilesTheme(darkTheme = dark) {
                if (mode == "context") {
                    ContextPreviewV2(dir = dir, dark = dark, sample = sample)
                } else if (mode == "probe") {
                    ProbePreviewV2(dark = dark)
                } else {
                    BoardPreviewV2(dir = dir, dark = dark)
                }
            }
        }
    }
}

/* ───────────────────────── 上下文预览（真实页面背景 + 真玻璃） ───────────────────────── */

@Composable
private fun ContextPreviewV2(dir: String, dark: Boolean, sample: String) {
    val colors = MiuixTheme.colorScheme
    val backdrop = rememberLayerBackdrop(backgroundColor = colors.background)

    Box(modifier = Modifier.fillMaxSize()) {
        Image(
            painter = painterResource(
                if (dark) R.drawable.toast_lab_bg_dark else R.drawable.toast_lab_bg_light,
            ),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(backdrop),
        )

        if (dir == "B") {
            // HyperOS 系统提示的位置：水平居中、垂直约 65%（下三分之一偏上）。
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 20.dp, end = 20.dp, bottom = 300.dp),
            ) {
                CuInkCapsuleToast(
                    message = when (sample) {
                        "trash" -> "已移入回收站"
                        "error" -> "读不到 back03.mp4"
                        "refresh" -> "已刷新两栏"
                        "drag" -> "请拖到另一栏的文件区域再松手"
                        else -> "已复制路径"
                    },
                    tone = when (sample) {
                        "trash" -> CuToastTone.Success
                        "error" -> CuToastTone.Error
                        else -> CuToastTone.Plain
                    },
                    backdrop = backdrop,
                )
            }
        } else {
            // 底栏 = 50dp + 导航条内边距（实测 74dp）⇒ 提示条底边距屏幕底 74 + 12 = 86dp。
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 20.dp, end = 20.dp, bottom = 86.dp),
            ) {
                when (sample) {
                    "trash" -> CuFrostedPaperToast(
                        title = "已移入回收站",
                        tone = CuToastTone.Success,
                        actionLabel = "撤销",
                        backdrop = backdrop,
                    )
                    "error" -> CuFrostedPaperToast(
                        title = "读不到 back03.mp4",
                        detail = "可能超出大小上限或编码不支持",
                        subjectSymbol = CuSymbols.video,
                        subjectTint = CuFilesIconTints.video(),
                        backdrop = backdrop,
                    )
                    "refresh" -> CuFrostedPaperToast(
                        title = "已刷新两栏",
                        backdrop = backdrop,
                    )
                    "drag" -> CuFrostedPaperToast(
                        title = "请拖到另一栏的文件区域再松手",
                        backdrop = backdrop,
                    )
                    else -> CuFrostedPaperToast(
                        title = "已复制路径",
                        detail = "/storage/emulated/0/Download",
                        backdrop = backdrop,
                    )
                }
            }
        }
    }
}

/* ───────────────────────── 探针：确认玻璃/模糊在本机是否真的生效 ───────────────────────── */

@Composable
private fun ProbePreviewV2(dark: Boolean) {
    val colors = MiuixTheme.colorScheme
    val backdrop = rememberLayerBackdrop(backgroundColor = colors.background)
    val density = androidx.compose.ui.platform.LocalDensity.current
    val blurPx = with(density) { 24.dp.toPx() }
    val paper = colors.surfaceContainer

    Box(modifier = Modifier.fillMaxSize()) {
        Image(
            painter = painterResource(
                if (dark) R.drawable.toast_lab_bg_dark else R.drawable.toast_lab_bg_light,
            ),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier
                .fillMaxSize()
                .layerBackdrop(backdrop),
        )
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val label = @Composable { s: String ->
                Text(s, color = colors.onSurface, style = MiuixTheme.textStyles.body2)
            }
            // 1：RoundedCornerShape + blur + blendColors
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(70.dp)
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { RoundedCornerShape(20.dp) },
                        effects = {
                            blur(blurPx, blurPx)
                            blendColors(
                                top.yukonga.miuix.kmp.blur.BlurColors(
                                    blendColors = listOf(
                                        top.yukonga.miuix.kmp.blur.BlendColorEntry(paper.copy(alpha = 0.5f)),
                                    ),
                                    brightness = 0f,
                                    contrast = 1f,
                                    saturation = 1f,
                                ),
                            )
                        },
                    )
                    .padding(12.dp),
            ) { label("1 Rounded + blur + blend 50%") }

            // 2：GlassShape + blur + blendColors
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(70.dp)
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { top.yukonga.miuix.kmp.material.GlassShape(20.dp) },
                        effects = {
                            blur(blurPx, blurPx)
                            blendColors(
                                top.yukonga.miuix.kmp.blur.BlurColors(
                                    blendColors = listOf(
                                        top.yukonga.miuix.kmp.blur.BlendColorEntry(paper.copy(alpha = 0.5f)),
                                    ),
                                    brightness = 0f,
                                    contrast = 1f,
                                    saturation = 1f,
                                ),
                            )
                        },
                    )
                    .padding(12.dp),
            ) { label("2 GlassShape + blur + blend 50%") }

            // 3：只有 blendColors（不模糊）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(70.dp)
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { RoundedCornerShape(20.dp) },
                        effects = {
                            blendColors(
                                top.yukonga.miuix.kmp.blur.BlurColors(
                                    blendColors = listOf(
                                        top.yukonga.miuix.kmp.blur.BlendColorEntry(paper.copy(alpha = 0.5f)),
                                    ),
                                    brightness = 0f,
                                    contrast = 1f,
                                    saturation = 1f,
                                ),
                            )
                        },
                    )
                    .padding(12.dp),
            ) { label("3 Rounded + blend only 50%") }

            // 4：先铺不透明底，再叠 drawBackdrop（稳健兜底方案）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(70.dp)
                    .background(paper, RoundedCornerShape(20.dp))
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { RoundedCornerShape(20.dp) },
                        effects = {
                            blur(blurPx, blurPx)
                            blendColors(
                                top.yukonga.miuix.kmp.blur.BlurColors(
                                    blendColors = listOf(
                                        top.yukonga.miuix.kmp.blur.BlendColorEntry(paper.copy(alpha = 0.5f)),
                                    ),
                                    brightness = 0f,
                                    contrast = 1f,
                                    saturation = 1f,
                                ),
                            )
                        },
                    )
                    .padding(12.dp),
            ) { label("4 base + backdrop") }

            Text(
                text = "runtimeShaderSupported = " +
                    top.yukonga.miuix.kmp.material.isRuntimeShaderSupported(),
                color = colors.onSurface,
                style = MiuixTheme.textStyles.body2,
            )
        }
    }
}

/* ───────────────────────── 设计板 ───────────────────────── */

@Composable
private fun BoardPreviewV2(dir: String, dark: Boolean) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(
            text = if (dir == "B") "轻墨 Ink Capsule" else "霜纸 Frosted Paper",
            color = colors.onBackground,
            style = MiuixTheme.textStyles.title2.copy(fontWeight = FontWeight.Bold, fontSize = 24.sp),
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = if (dir == "B") {
                "备选 · HyperOS 系统提示的原形：极小 / 单行 / 居中"
            } else {
                "主推 · CUFiles 自己的纸，被抬到最高一层"
            },
            color = colors.onBackgroundVariant,
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.5.sp),
        )
        Spacer(Modifier.height(14.dp))

        // 样本区铺成一张白卡 —— 提示条最常见的情形就是压在列表白卡上。
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(colors.surfaceContainer)
                .padding(horizontal = 4.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            if (dir == "B") {
                SampleV2("短信息 · 无符号") { CuInkCapsuleToast(message = "已刷新两栏") }
                SampleV2("成功 · 16dp 圆头勾") {
                    CuInkCapsuleToast(message = "已移入回收站", tone = CuToastTone.Success)
                }
                SampleV2("失败 · 16dp 错误符号") {
                    CuInkCapsuleToast(message = "读不到 back03.mp4", tone = CuToastTone.Error)
                }
                SampleV2("长句 · 单行省略") {
                    CuInkCapsuleToast(message = "请拖到另一栏的文件区域再松手")
                }
            } else {
                SampleV2("短信息 · 不画任何符号") {
                    CuFrostedPaperToast(title = "已刷新两栏")
                }
                SampleV2("成功 · 圆头勾 + 中性动作") {
                    CuFrostedPaperToast(
                        title = "已移入回收站",
                        tone = CuToastTone.Success,
                        actionLabel = "撤销",
                    )
                }
                SampleV2("双层 · 标题 + 说明") {
                    CuFrostedPaperToast(
                        title = "已复制路径",
                        detail = "/storage/emulated/0/Download",
                    )
                }
                SampleV2("失败 · 对象图标（视频类型色）") {
                    CuFrostedPaperToast(
                        title = "读不到 back03.mp4",
                        detail = "可能超出大小上限或编码不支持",
                        subjectSymbol = CuSymbols.video,
                        subjectTint = CuFilesIconTints.video(),
                    )
                }
                SampleV2("长句 · 标题两行") {
                    CuFrostedPaperToast(title = "已复制左栏路径到剪贴板，可在地址栏直接粘贴")
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        if (dir == "B") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SpecChipV2("超椭圆 20dp")
                SpecChipV2("固定高 40dp")
                SpecChipV2("正文 14sp")
                SpecChipV2("上限 320dp")
            }
            Spacer(Modifier.height(12.dp))
            NotesCardV2(
                listOf(
                    "系统提示" to "HyperOS 提示的原形：深色、极小、单行、居中，一眼就是「系统」。",
                    "没有动作" to "带「撤销」出口时不适用 —— 那种情况自动降级到 A。",
                    "代价" to "浅色下仍是一块深墨压在白纸上；与 v1 同色系，但去掉了徽标并缩小到 40dp。",
                ),
            )
            Spacer(Modifier.height(12.dp))
            // 降级规则：一旦需要动作或副信息，B 让位给 A。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(colors.surfaceContainer)
                    .padding(horizontal = 4.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "降级规则 · 需要动作 / 副信息时自动换成霜纸",
                    color = colors.onSurfaceContainerVariant,
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp, letterSpacing = 0.3.sp),
                )
                CuFrostedPaperToast(
                    title = "已移入回收站",
                    tone = CuToastTone.Success,
                    actionLabel = "撤销",
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SpecChipV2("超椭圆 24dp")
                SpecChipV2("最小高 52dp")
                SpecChipV2("标题 15sp")
                SpecChipV2("上限 340dp")
            }
            Spacer(Modifier.height(12.dp))
            NotesCardV2(
                listOf(
                    "材质反相" to "浅色是白纸（真模糊 + 86% 纸色），不再是黑条；提示条就是被抬高的那张卡。",
                    "取消徽标" to "默认不画符号；成功用任务栏那枚圆头勾，失败用 error 语义色。",
                    "信息分层" to "标题 + 说明两行，与三点菜单同一套排版；路径不再挤成一条长行。",
                    "动作" to "中性灰胶囊 —— 品牌蓝留给选中态与主按钮，提示条不抢。",
                ),
            )
        }
    }
}

@Composable
private fun NotesCardV2(notes: List<Pair<String, String>>) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(colors.surfaceContainer)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        notes.forEach { (title, body) ->
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    text = title,
                    color = colors.onSurfaceContainer,
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    ),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = body,
                    color = colors.onSurfaceContainerVariant,
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun SampleV2(label: String, content: @Composable () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            color = colors.onSurfaceContainerVariant,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp, letterSpacing = 0.3.sp),
        )
        content()
    }
}

@Composable
private fun SpecChipV2(text: String) {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(colors.surfaceContainerHigh)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        Text(
            text = text,
            color = colors.onSurfaceContainerHigh,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp),
            maxLines = 1,
        )
    }
}
