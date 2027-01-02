package com.cufiles.ui.browser

import top.yukonga.miuix.kmp.squircle.squircleClip

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cufiles.data.AppIconResolver
import com.cufiles.data.FileEntry
import com.cufiles.ui.Dimens
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.FileKind
import com.cufiles.ui.components.fileTypeIconRes
import com.cufiles.ui.components.fileTypeSymbol
import com.cufiles.ui.components.fileTypeTint
import top.yukonga.miuix.kmp.basic.Icon
import kotlin.math.roundToInt

/**
 * 应用图标的展示边长。
 *
 * **为什么不放进 [Dimens]**：`Dimens` 是全应用尺寸令牌的唯一出处，但那一份当前
 * 正被并行任务（底栏 / 双栏留白）改动，为一个新数值去动共享文件会制造无谓的
 * 冲突。这个值只在本文件用一次，之后若别处也要用，再挪进 `Dimens` 即可
 * —— 常量本身已有唯一名字，挪动是纯机械的。
 *
 * **为什么不是 22dp**：类型图标（[fileTypeSymbol]）是线形字形，22dp 刚好铺满视觉；
 * 应用图标是**自适应图标**（adaptive icon），自带约 1/6 边距的安全区，同样的
 * 22dp 会明显偏小。28dp 让它的可见图形与文件夹字形在同一行里对齐。
 */
internal val ListItemAppIconSize: Dp = 24.dp

/**
 * 列表左侧优先显示应用图标或文件预览，加载期间与无法解码时显示类型图标。
 *
 * ## 什么时候走「应用图标」这条路
 *
 * 只有 [FileEntry.appPackage] 非 `null` 时 —— 也就是 `Android/data/<包名>` 与
 * `Android/obb/<包名>` 这一层的子目录。判定在数据层完成（`data/AndroidAppDirs`），
 * UI 这里不做任何路径猜测。
 *
 * ## 三条硬约束
 *
 * 1. **绝不在主线程碰 `PackageManager`**。取图标是 Binder 往返 + 资源解析，
 *    一屏 20 行就是 20 次；放在组合或测量里必然掉帧。这里一律走
 *    [AppIconResolver.icon]（内部 `withContext(Dispatchers.IO)`）。
 * 2. **只在可见行加载**。本组件挂在 `LazyColumn` 的行里，Compose 只组合可见项，
 *    因此「可见才加载」是结构保证的，不需要额外做窗口裁剪。
 * 3. **加载中 / 失败一律回退文件夹图标**。用户不会看到空白行，
 *    也不会因为某个包被卸载而在列表里留下一个洞。
 *
 * ## 为什么用 [Crossfade] 而不是直接替换
 *
 * 命中缓存时图标是**同一帧**就到的（滚动回头几乎无感）；首次加载则有几十毫秒
 * 延迟。直接替换会让刚出现的行「啪」地换一次图。Crossfade 用
 * [Motion.StateChange] 的短时长把它抹平；参与的行数只有可见项，代价可忽略。
 *
 * @param entry 列表条目。
 * @param size 类型图标的边长（应用图标用 [ListItemAppIconSize]）。
 */
@Composable
internal fun FileEntryIcon(
    entry: FileEntry,
    size: Dp = Dimens.listItemIconSize,
) {
    val appPackage = entry.appPackage
    if (appPackage == null) {
        val kind = if (size == Dimens.listItemIconSize) thumbnailKind(entry) else null
        if (kind == null) FileTypeGlyph(entry, size) else FilePreviewIcon(entry, size, kind)
        return
    }

    val context = LocalContext.current
    val appIconSize = ListItemAppIconSize
    val sizePx = with(LocalDensity.current) { appIconSize.toPx().roundToInt() }
    // 进程级共享缓存：两栏、以及同一包名在多处出现时命中同一份；
    // 每行各建一份 LruCache 等于缓存不存在。
    val resolver = remember(context) { AppIconResolver.get(context) }

    var icon by remember(appPackage, sizePx) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(appPackage, sizePx) {
        // 行复用时先清掉旧包名的图标，避免短暂显示「上一行那个应用」的图标。
        icon = null
        icon = resolver.icon(appPackage, sizePx)?.asImageBitmap()
    }

    Box(
        modifier = Modifier.size(Dimens.listItemIconBoxSize),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(
            targetState = icon,
            animationSpec = Motion.stateChange<Float>(),
            label = "appIcon-$appPackage",
        ) { bitmap ->
            if (bitmap == null) {
                // 占位就是这一行「本来该有的样子」：文件夹图标。
                // 加载完成前、以及加载失败后，用户看到的都是它 —— 没有空白、没有跳动。
                FileTypeGlyph(entry = entry, size = size)
            } else {
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    modifier = Modifier.size(appIconSize).squircleClip(appIconSize / 4),
                )
            }
        }
    }
}

@Composable
private fun FilePreviewIcon(entry: FileEntry, size: Dp, kind: FileKind) {
    val side = Dimens.listItemIconBoxSize
    val frame = rememberThumbnail(entry, kind, dragging = false)
    Box(Modifier.size(side), contentAlignment = Alignment.Center) {
        Crossfade(frame, animationSpec = Motion.stateChange(), label = "fileThumbnail") { bitmap ->
            if (bitmap == null) FileTypeGlyph(entry, size)
            else Image(bitmap.asImageBitmap(), contentDescription = null,
                contentScale = if (kind == FileKind.DOCUMENT) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.size(side).squircleClip(if (kind == FileKind.PACKAGE) 6.dp else 5.dp))
        }
    }
}

/** The drag layer uses the row's exact cache key, even when its tile has a different size. */
@Composable
internal fun dragApkIcon(entry: FileEntry): ImageBitmap? {
    if (thumbnailKind(entry) != FileKind.PACKAGE) return null
    return rememberThumbnail(entry, FileKind.PACKAGE, dragging = true)?.asImageBitmap()
}

@Composable
private fun rememberThumbnail(entry: FileEntry, kind: FileKind, dragging: Boolean): android.graphics.Bitmap? {
    val context = LocalContext.current.applicationContext
    val pixels = with(LocalDensity.current) { Dimens.listItemIconBoxSize.roundToPx().coerceIn(24, 192) }
    val key = remember(entry, pixels) { ThumbnailKey(entry.id, entry.path, entry.lastModified, entry.size, kind, pixels) }
    var frame by remember(key) { mutableStateOf(FileThumbnails.cached(key)) }
    LaunchedEffect(key) {
        if (frame == null) {
            if (!dragging) kotlinx.coroutines.delay(if (entry.remote) 450 else 80)
            frame = FileThumbnails.load(context, entry, key)
        }
    }
    return frame
}

/**
 * 0.1.79：文件类型图标渲染（专属矢量资源优先，其余回退 Miuix 符号）。
 *
 * 图标色统一由 [fileTypeTint] 决定，保证同一类型在列表/占位/编辑器等处一致。
 */
@Composable
private fun FileTypeGlyph(entry: FileEntry, size: Dp) {
    val tint = fileTypeTint(entry)
    val res = fileTypeIconRes(entry)
    if (res != null) {
        Icon(
            painter = painterResource(res),
            contentDescription = null,
            modifier = Modifier.size(size),
            tint = tint,
        )
    } else {
        CuIcon(
            symbol = fileTypeSymbol(entry),
            contentDescription = null,
            size = size,
            tint = tint,
        )
    }
}
