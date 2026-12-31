package com.cufiles.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import com.cufiles.core.FileLocation
import kotlinx.coroutines.delay

/**
 * 文件区目录推入的唯一转场宿主（0.1.63）。
 *
 * ## 为什么不再用 `AnimatedContent`
 *
 * 0.1.62 为了让旧页（一屏 13 行 `FileRow`）的卸载不落在可见动画末尾，把退场
 * `AnimatedContent` 的时长拉长到 420ms。副作用是：进入文件夹后的 0.5s 内按返回时，
 * 上一次转场仍在运行 —— `AnimatedContent` 的中断路径会把「返回」渲染成另一套动画
 * （旧页整页向右扫过 + 新页淡入），与正常返回的 180ms 推入明显不同。
 *
 * 这里把「可见转场」和「旧页延迟卸载」彻底拆开：
 * - 可见转场只有一套：入场与退场都是 [Motion.DirectoryPush]（180ms），按方向推
 *   1/6 栏宽（[Motion.DirectoryPushFraction]）——进入、返回、连点完全同源；
 * - 目标页始终绘制在旧页之上并铺不透明底，180ms 后目标页已经盖满整栏；
 * - 旧页只在 180ms 后**原地藏在目标页下面**继续保留组合，到
 *   [Motion.DirectoryOldPageRetention] 才真正移除 —— 卸载成本仍被挪出可见动画帧，
 *   但不会再有第二段全宽滑动，也不会再打断 `AnimatedContent` 的中断路径。
 *
 * 可见转场一结束（180ms）本宿主就不再处于「动画中」；420ms 内再次返回只是换一对
 * 新旧页重新播放同一套 180ms 推入，不会触发另一套返回动画。
 */
@Composable
fun DirectoryPushHost(
    target: FileLocation,
    forward: (FileLocation, FileLocation) -> Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (FileLocation) -> Unit,
) {
    val latestForward by rememberUpdatedState(forward)
    var current by remember { mutableStateOf(target) }
    var outgoing by remember { mutableStateOf<FileLocation?>(null) }
    var direction by remember { mutableIntStateOf(1) }
    val progress = remember { Animatable(1f) }

    LaunchedEffect(target) {
        if (target == current) return@LaunchedEffect
        val from = current
        direction = if (latestForward(from, target)) 1 else -1
        outgoing = from
        current = target
        progress.snapTo(0f)
        // 0.1.83：先把新页在起始位移上组合/测量/布局一帧，再开始 180ms 推入动画。
        // 新页一屏 FileRow 的首次组合成本因此落在动画起步前的那一帧，而不是动画帧里，
        // 避免点击文件夹进入动画时因整页首次组合掉帧。
        withFrameNanos { }
        progress.animateTo(
            targetValue = 1f,
            animationSpec = Motion.directoryPush(),
        )
        // 可见推入已经结束：旧页此刻完全被新的不透明页盖住，保持组合到静止后再卸载，
        // 把 LazyColumn 的卸载成本从可见动画帧里挪走。
        delay((Motion.DirectoryOldPageRetention - Motion.DirectoryPush).coerceAtLeast(0).toLong())
        if (outgoing == from) outgoing = null
    }

    Box(modifier) {
        outgoing?.let { page ->
            key(page) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val dir = direction
                            val push = Motion.DirectoryPushFraction
                            translationX = -dir * push * progress.value * size.width
                        },
                ) {
                    content(page)
                }
            }
        }
        key(current) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val dir = direction
                        val push = Motion.DirectoryPushFraction
                        translationX = dir * push * (1f - progress.value) * size.width
                    },
            ) {
                content(current)
            }
        }
    }
}
