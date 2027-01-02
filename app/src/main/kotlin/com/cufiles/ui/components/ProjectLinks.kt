package com.cufiles.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.R
import com.cufiles.data.BuildOrigin
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Book
import top.yukonga.miuix.kmp.icon.symbol.FeedbackFill
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme

private fun Context.openProjectUrl(url: String, onMessage: (String) -> Unit) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        return
    } catch (_: android.content.ActivityNotFoundException) {
        // 设备未安装浏览器。
    } catch (_: SecurityException) {
        // 当前用户不允许启动浏览器。
    }
    val copied = try {
        getSystemService(ClipboardManager::class.java)?.let {
            it.setPrimaryClip(ClipData.newPlainText("GitHub", url))
            true
        } ?: false
    } catch (_: SecurityException) { false }
    onMessage(getString(if (copied) R.string.source_open_error else R.string.source_unavailable))
}

@Composable
internal fun RepositoryLink(onMessage: (String) -> Unit, modifier: Modifier = Modifier) {
    val url = BuildOrigin.current.repositoryUrl
    val context = LocalContext.current
    val colors = MiuixTheme.colorScheme
    val tint = if (url != null) colors.primary else colors.onSurfaceVariantSummary
    val label = stringResource(if (url == null) R.string.source_unpublished else R.string.source_github)
    Row(modifier.squircleClip(14.dp).then(if (url != null) Modifier.clickable(role = Role.Button) {
        context.openProjectUrl(url, onMessage)
    } else Modifier).heightIn(min = 48.dp).padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_github), null, modifier = Modifier.size(17.dp), tint = tint)
        Text(label, color = tint, fontSize = 15.sp)
    }
}

@Composable
internal fun ProjectActions(onMessage: (String) -> Unit, onOpenLicenses: () -> Unit) {
    val context = LocalContext.current
    val origin = BuildOrigin.current
    ArrowPreference(
        title = stringResource(R.string.source_github),
        startAction = { Icon(painterResource(R.drawable.ic_github), null, modifier = Modifier.size(22.dp)) },
        enabled = origin.repositoryUrl != null,
        onClick = { origin.repositoryUrl?.let { context.openProjectUrl(it, onMessage) } },
    )
    ArrowPreference(
        title = stringResource(R.string.about_submit_issue),
        startAction = { CuIcon(MiuixIcons.Symbol.FeedbackFill, null, size = 22.dp) },
        enabled = origin.issuesUrl != null,
        onClick = { origin.issuesUrl?.let { context.openProjectUrl(it, onMessage) } },
    )
    ArrowPreference(
        title = stringResource(R.string.about_licenses),
        startAction = { CuIcon(MiuixIcons.Symbol.Book, null, size = 22.dp) },
        onClick = onOpenLicenses,
    )
}

@Composable
internal fun BuildLink(visible: Boolean, onMessage: (String) -> Unit) {
    val build = BuildOrigin.current
    val url = build.commitUrl ?: return
    val context = LocalContext.current
    val tint = MiuixTheme.colorScheme.primary
    val action = stringResource(R.string.about_commit_link)
    Row(Modifier.squircleClip(16.dp).then(if (visible) Modifier.clickable(role = Role.Button, onClickLabel = action) {
        context.openProjectUrl(url, onMessage)
    } else Modifier).heightIn(min = 48.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(painter = painterResource(R.drawable.ic_build_commit), contentDescription = null, tint = tint, modifier = Modifier.size(19.dp))
        Text(build.shortSha, color = tint, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}
