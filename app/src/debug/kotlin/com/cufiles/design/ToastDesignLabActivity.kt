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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.cufiles.R
import com.cufiles.theme.CuFilesTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 仅 debug 构建存在的 Toast 设计稿预览页（不进入 release 包）。
 *
 * adb 用法：
 * ```
 * am start -n com.cufiles/.design.ToastDesignLabActivity --es mode context --es dark 0
 * am start -n com.cufiles/.design.ToastDesignLabActivity --es mode board --es dark 1
 * ```
 */
class ToastDesignLabActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val mode = intent.getStringExtra("mode") ?: "board"
        val dark = intent.getStringExtra("dark") == "1"
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        setContent {
            CuFilesTheme(darkTheme = dark) {
                if (mode == "context") ContextPreview(dark) else BoardPreview(dark)
            }
        }
    }
}

@Composable
private fun ContextPreview(dark: Boolean) {
    Box(modifier = Modifier.fillMaxSize()) {
        Image(
            painter = painterResource(
                if (dark) R.drawable.toast_lab_bg_dark else R.drawable.toast_lab_bg_light,
            ),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(start = 20.dp, end = 20.dp, bottom = 112.dp),
        ) {
            CuToastPrototype(
                message = "已复制路径：/storage/emulated/0/Download",
                kind = CuToastKind.Success,
            )
        }
    }
}

@Composable
private fun BoardPreview(dark: Boolean) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 22.dp, vertical = 16.dp),
    ) {
        Text(
            text = "Miuix Toast",
            color = colors.onBackground,
            style = MiuixTheme.textStyles.title2.copy(fontWeight = FontWeight.Bold, fontSize = 28.sp),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (dark) "深色 · 纯黑底 / 石墨胶囊 / 1dp 暖白描边" else "浅色 · 灰底 / 墨玉胶囊 / 语义徽标",
            color = colors.onBackgroundVariant,
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 13.sp, letterSpacing = 0.2.sp),
        )
        Spacer(Modifier.height(22.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .background(colors.surfaceContainer)
                .padding(horizontal = 4.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Sample(label = "信息 · 自动宽度") {
                CuToastPrototype(message = "已刷新两栏", kind = CuToastKind.Info)
            }
            Sample(label = "成功 · 语义徽标") {
                CuToastPrototype(message = "已复制左栏路径", kind = CuToastKind.Success)
            }
            Sample(label = "失败 · 最多 3 行") {
                CuToastPrototype(
                    message = "读不到「back03.mp4」的内容（可能超出大小上限或编码不支持）",
                    kind = CuToastKind.Error,
                )
            }
            Sample(label = "可选动作 · 撤销胶囊") {
                CuToastPrototype(
                    message = "已移入回收站",
                    kind = CuToastKind.Success,
                    actionLabel = "撤销",
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            SpecChip("超椭圆 24dp")
            SpecChip("最小高 48dp")
            SpecChip("正文 14sp Medium")
            SpecChip("徽标 30dp")
        }
        Spacer(Modifier.height(14.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(colors.surfaceContainer)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DesignNote("墨玉胶囊", "延续 MIUI 深色浮条；浅色近黑、深色石墨并加 1dp 暖白描边。")
            DesignNote("语义徽标", "30dp 超椭圆色块：蓝＝信息，绿＝成功，珊瑚红＝失败。")
            DesignNote("动作胶囊", "可选「撤销」出口；半透明品牌蓝，不抢正文。")
            DesignNote("动效节奏", "上浮 8dp + 0.92→1 弹簧 + 淡入；停留 4s，退场 140ms 收退。")
        }
    }
}

@Composable
private fun DesignNote(title: String, body: String) {
    val colors = MiuixTheme.colorScheme
    Row(verticalAlignment = Alignment.Top) {
        Text(
            text = title,
            color = colors.onSurfaceContainer,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                lineHeight = 18.sp,
            ),
        )
        Spacer(Modifier.width(14.dp))
        Text(
            text = body,
            color = colors.onSurfaceContainerVariant,
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp, lineHeight = 18.sp),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun Sample(label: String, content: @Composable () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            color = colors.onSurfaceContainerVariant,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp, letterSpacing = 0.4.sp),
        )
        content()
    }
}

@Composable
private fun SpecChip(text: String) {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceContainerHigh)
            .padding(horizontal = 9.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            color = colors.onSurfaceContainerHigh,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp),
            maxLines = 1,
        )
    }
}
