package com.cufiles.ui.remote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cufiles.data.PrivilegeLog
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

/**
 * **内置**私钥选择器（用户原话：*「导入用内置的选择器而不是系统原生文件选择器」*）。
 *
 * ## 为什么用户会专门提这一条
 *
 * 系统原生 `ACTION_OPEN_DOCUMENT` 在这里有三个具体问题：
 *
 * 1. **多一次跨应用跳转**：选个私钥要离开本应用、进到"文件"应用、再回来，
 *    而私钥文件通常就在 `Download/` 或某个固定目录里；
 * 2. **拿到的常常是 `content://`**：某些 provider 不给真实路径，
 *    `SftpRemoteClient` 需要的 PEM 文本还得再读一遍流（虽然我们支持，但多一层失败点）；
 * 3. **系统界面与本应用语言 / 主题不一致**：用户强调"自定义组件必须与 miuix 无零违和感"，
 *    跳到一个 Material 风格的系统选择器正是最刺眼的那种违和。
 *
 * ## 这个选择器做什么（以及**不做**什么）
 *
 * 它是一个**目录浏览 + 单选**的最小实现：从几个常见位置出发，逐层点进去，
 * 点中一个文件就把内容读成文本交回去。刻意**不做**：
 *
 * - 搜索（私钥不是"找文件"，用户知道自己放在哪）；
 * - 多选（一个私钥就够，多选只会让"到底用了哪个"变成疑问）；
 * - 收藏 / 最近（本应用没有持久化这些信息的地方，加了就是假功能）。
 *
 * ## 已知位置从哪来
 *
 * 私钥在 Android 上通常落在五个地方（`Download` / `Documents` / `Pictures` 的子目录 /
 * 应用私有目录 / 共享存储根）。这里按"最可能"排序列出，用户点进去还能继续下钻。
 * 全部位置都**不可读**时（没有存储权限），界面会直接说明，而不是给一个空列表。
 *
 * @param onPicked 选中一个文件：参数是文件的**绝对路径**与读到的**文本内容**。
 * @param onDismiss 关闭。
 */
@Composable
fun KeyFilePickerDialog(
    visible: Boolean,
    onPicked: (path: String, content: String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val colors = MiuixTheme.colorScheme
    // 当前目录（null = 根列表）。
    var current by remember { mutableStateOf<File?>(null) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }

    // 进目录 / 回列表时重算一次（不做实时监听：私钥文件不会在浏览过程中变化）。
    androidx.compose.runtime.LaunchedEffect(current) {
        val dir = current
        if (dir == null) {
            entries = keySearchRoots()
            error = null
            return@LaunchedEffect
        }
        loading = true
        val result = withContext(Dispatchers.IO) {
            runCatching {
                (dir.listFiles() ?: emptyArray())
                    .filter { !it.name.startsWith(".") }
                    .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                    .toList()
            }
        }
        loading = false
        result.onSuccess {
            entries = it
            error = null
        }.onFailure {
            PrivilegeLog.warn("KeyPicker", "列目录失败：${dir.absolutePath}", it)
            entries = emptyList()
            error = "无法读取这个目录（可能没有存储权限）"
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(colors.surface)
                .heightIn(max = 520.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 顶栏：返回上一层 + 标题（当前路径）+ 关闭
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    // 上一层；已经是根列表时关闭。
                                    val dir = current
                                    if (dir == null) onDismiss() else current = dir.parentFile
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        CuIcon(
                            symbol = if (current == null) CuSymbols.cancel else CuSymbols.back,
                            contentDescription = if (current == null) "关闭" else "上一级",
                            size = 20.dp,
                            tint = colors.onSurface,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = current?.absolutePath ?: "选择私钥文件",
                        style = MiuixTheme.textStyles.title4,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (current != null) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { onDismiss() },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            CuIcon(
                                symbol = CuSymbols.cancel,
                                contentDescription = "关闭",
                                size = 18.dp,
                                tint = colors.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
                Text(
                    text = "只读取文本内容（PEM / OpenSSH）；不走系统文件选择器",
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
                AnimatedVisibility(
                    visible = error != null,
                    enter = expandVertically(Motion.stateChange()) + fadeIn(Motion.stateChange()),
                    exit = shrinkVertically(Motion.stateChange()) + fadeOut(Motion.stateChange()),
                ) {
                    Text(
                        text = error.orEmpty(),
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.error,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(entries, key = { it.absolutePath }) { file ->
                        val isKey = looksLikeKeyFile(file.name)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {
                                        if (file.isDirectory) {
                                            current = file
                                        } else {
                                            val text = readKeyText(file)
                                            if (text.isNullOrBlank()) {
                                                error = "读不出这个文件（空文件 / 不是文本 / 没有权限）"
                                            } else {
                                                onPicked(file.absolutePath, text)
                                            }
                                        }
                                    },
                                )
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CuIcon(
                                symbol = if (file.isDirectory) CuSymbols.folder else CuSymbols.file,
                                contentDescription = null,
                                size = 20.dp,
                                tint = if (isKey) colors.primary else colors.onSurfaceVariantSummary,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = file.name,
                                    style = MiuixTheme.textStyles.body2,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!file.isDirectory) {
                                    Text(
                                        text = if (isKey) "疑似私钥 · ${file.length()} 字节" else "${file.length()} 字节",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = colors.onSurfaceVariantSummary,
                                    )
                                }
                            }
                            if (isKey) {
                                CuIcon(
                                    symbol = CuSymbols.check,
                                    contentDescription = null,
                                    size = 16.dp,
                                    tint = colors.primary,
                                )
                            }
                        }
                    }
                    if (entries.isEmpty() && !loading && error == null) {
                        item(key = "empty") {
                            Text(
                                text = if (current == null) {
                                    "没有找到可读的目录（请先授予存储权限）"
                                } else {
                                    "这个目录是空的"
                                },
                                style = MiuixTheme.textStyles.footnote1,
                                color = colors.onSurfaceVariantSummary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/**
 * 私钥可能的落点（按"最可能"排序）。
 *
 * 用 `java.io.File` 而不是 `DocumentsContract`：私钥从电脑拷过来时就在共享存储的
 * 普通目录里，`File` 直接可读；而 SAF 的树遍历需要每个 provider 单独授权，
 * 对"挑一个文件"这个动作是过度设计。
 */
private fun keySearchRoots(): List<File> {
    val candidates = listOf(
        "/sdcard/Download",
        "/sdcard/Documents",
        "/sdcard",
        "/storage/emulated/0/Download",
        "/storage/emulated/0/Documents",
        "/storage/emulated/0",
    )
    val seen = LinkedHashSet<String>()
    return candidates.mapNotNull { path ->
        val file = File(path)
        if (!file.isDirectory || !file.canRead()) return@mapNotNull null
        val canonical = runCatching { file.canonicalPath }.getOrDefault(path)
        if (!seen.add(canonical)) null else file
    }
}

/** 文件名看起来像不像私钥（用于高亮，不影响可选性）。 */
private fun looksLikeKeyFile(name: String): Boolean {
    val lower = name.lowercase()
    return lower.endsWith(".pem") || lower.endsWith(".key") || lower.endsWith(".ppk") ||
        lower.contains("id_rsa") || lower.contains("id_ed25519") || lower.contains("id_ecdsa") ||
        lower.contains("private") || lower.contains("ssh")
}

/** 读一个文件的文本（限制大小：私钥不会有几 MB，超了多半是选错了文件）。 */
private fun readKeyText(file: File): String? = try {
    if (file.length() > MAX_KEY_BYTES) {
        null
    } else {
        file.readText(Charsets.UTF_8)
    }
} catch (t: Throwable) {
    PrivilegeLog.warn("KeyPicker", "读取私钥失败：${file.absolutePath}", t)
    null
}

/** 私钥文件的体积上限（1MB；正常 OpenSSH 私钥 2~4KB）。 */
private const val MAX_KEY_BYTES: Long = 1024L * 1024L

/**
 * 「导入密钥」按钮背后的**动作**：打开内置选择器，选中后**先置空再填充**。
 *
 * 用户原话：*「点导入后内容填充到输入框就行，若输入框有内容先置空再填充」*。
 * 因此 [onPicked] 里的顺序是**先** `setPrivateKey("")`、**再**写内容 ——
 * 两步在同一次 `handle.edit {}` 里，所以不会闪一帧空框。
 *
 * 抽成独立函数是为了让"先置空"这条规则有一个**可读的名字**，
 * 而不是藏在 `onPicked` 的 lambda 里（那种地方最容易在后续重构中被"顺手简化"）。
 */
@Composable
internal fun rememberKeyImportAction(
    handle: RemoteFormHandle,
    onWindowsClose: () -> Unit,
): (path: String, content: String) -> Unit {
    return remember(handle) {
        { path: String, content: String ->
            handle.edit {
                // ① 先置空（用户明确要求）。
                setPrivateKey("", com.cufiles.data.remote.KeySource.INLINE)
                // ② 再填充。
                setPrivateKey(content, com.cufiles.data.remote.KeySource.FILE)
                setPrivateKeyPath(path)
            }
            onWindowsClose()
        }
    }
}

/** 一个不可见的占位，保证 `AnimatedVisibility` 在空内容下仍有稳定高度。 */
@Composable
internal fun ZeroHeightBox() {
    Box(modifier = Modifier.size(width = 1.dp, height = 1.dp))
}

/** 一段可选中的等宽文本（指纹 / 地址预览用）。 */
@Composable
internal fun MonospaceBlock(text: String, tint: androidx.compose.ui.graphics.Color) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            color = tint,
        )
    }
}

/** 分隔线之上的小标题（卡片内用，比 SmallTitle 轻一档）。 */
@Composable
internal fun InlineLabel(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(start = 20.dp, top = 8.dp, bottom = 2.dp),
    )
}

/** 空实现占位（避免未使用告警；UI 里当"没有动作"时的默认值）。 */
internal val NoOpAction: () -> Unit = {}

/** 一行等比占位（`Arrangement` 需要）。 */
internal val RowGap = Arrangement.spacedBy(8.dp)

/** 与 `BasicComponent` 同形的一行（用于把自定义动作塞进卡片）。 */
@Composable
internal fun ConfigActionRow(
    title: String,
    summary: String?,
    onClick: () -> Unit,
    symbol: top.yukonga.miuix.kmp.symbol.VariableSymbol,
    tint: androidx.compose.ui.graphics.Color? = null,
) {
    BasicComponent(
        title = title,
        summary = summary,
        onClick = onClick,
        startAction = {
            CuIcon(
                symbol = symbol,
                contentDescription = null,
                size = 20.dp,
                tint = tint ?: MiuixTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 14.dp),
            )
        },
    )
}
