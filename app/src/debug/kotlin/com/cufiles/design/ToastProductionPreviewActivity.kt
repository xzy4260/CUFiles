package com.cufiles.design

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.theme.CuFilesTheme
import com.cufiles.ui.components.CuToastCard
import com.cufiles.ui.components.CuToastTone
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 仅 debug：验证正式 CuToastCard 的语义色与中性灰动作胶囊（不进 release）。 */
class ToastProductionPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val dark = intent.getStringExtra("dark") == "1"
        setContent {
            CuFilesTheme(darkTheme = dark) {
                PreviewBody()
            }
        }
    }
}

@Composable
private fun PreviewBody() {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .padding(horizontal = 20.dp, vertical = 80.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        Text(
            text = "正式 CuToastCard（轻墨）",
            color = colors.onBackground,
            style = MiuixTheme.textStyles.title3.copy(fontWeight = FontWeight.Bold, fontSize = 24.sp),
        )
        Text("Plain · 短句", color = colors.onBackgroundVariant, style = MiuixTheme.textStyles.footnote1)
        CuToastCard(message = "已刷新两栏", tone = CuToastTone.Plain, actionLabel = null, onAction = {})
        Spacer(Modifier.height(4.dp))
        Text("Success · 动作胶囊", color = colors.onBackgroundVariant, style = MiuixTheme.textStyles.footnote1)
        CuToastCard(message = "已移入回收站", tone = CuToastTone.Success, actionLabel = "撤销", onAction = {})
        Spacer(Modifier.height(4.dp))
        Text("Success · 无动作", color = colors.onBackgroundVariant, style = MiuixTheme.textStyles.footnote1)
        CuToastCard(message = "已复制左栏路径", tone = CuToastTone.Success, actionLabel = null, onAction = {})
        Spacer(Modifier.height(4.dp))
        Text("Error · 单行省略", color = colors.onBackgroundVariant, style = MiuixTheme.textStyles.footnote1)
        CuToastCard(
            message = "读不到「back03.mp4」的内容（可能超出大小上限或编码不支持）",
            tone = CuToastTone.Error,
            actionLabel = null,
            onAction = {},
        )
        Spacer(Modifier.height(4.dp))
        Text("Error · 动作", color = colors.onBackgroundVariant, style = MiuixTheme.textStyles.footnote1)
        CuToastCard(message = "目标目录已改变", tone = CuToastTone.Error, actionLabel = "重试", onAction = {})
    }
}
