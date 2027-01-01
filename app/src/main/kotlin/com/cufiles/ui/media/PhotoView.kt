package com.cufiles.ui.media

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.Animatable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.*

@Composable
internal fun PhotoCanvas(
    photo: Photo, modifier: Modifier, onTap: () -> Unit, onChange: (Int) -> Unit,
    onZoom: (Float) -> Unit, reset: Int,
) {
    val scope = rememberCoroutineScope()
    val tap by rememberUpdatedState(onTap)
    val change by rememberUpdatedState(onChange)
    val zoom by rememberUpdatedState(onZoom)
    val animated = photo.drawable as? Animatable
    LifecycleEventEffect(Lifecycle.Event.ON_START) { animated?.start() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { animated?.stop() }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            ZoomView(context, photo, scope, { tap() }, { change(it) }, { zoom(it) }).apply {
                setImageDrawable(photo.drawable)
                contentDescription = "图片预览"
            }
        },
        update = { if (it.resetKey != reset) { it.resetKey = reset; it.reset() } },
        onRelease = { it.release() },
    )
}

/** Coordinates are screen pixels. Only the visible part of a downsampled photo needs a sharper tile. */
private class ZoomView(
    context: Context, val photo: Photo, val scope: CoroutineScope, val tap: () -> Unit,
    val change: (Int) -> Unit, val onZoom: (Float) -> Unit,
) : ImageView(context) {
    var resetKey = 0
    private val transform = Matrix()
    private var zoom = 1f
    private var dx = 0f
    private var dy = 0f
    private val density = resources.displayMetrics.density
    private var animation: ValueAnimator? = null
    private var multiTouch = false
    private var startX = 0f
    private var startY = 0f
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var tile: Bitmap? = null
    private val tileTarget = RectF()
    private var job: Job? = null
    private val fit get() = min(width / photo.width.toFloat(), height / photo.height.toFloat())
    private val maxZoom get() = max(6f, 2f / fit).coerceAtMost(64f)
    init { scaleType = ScaleType.MATRIX; isClickable = true }

    private val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean = performClick()
        override fun onDoubleTap(e: MotionEvent): Boolean {
            animateZoom(if (zoom > 1.01f) 1f else min(maxZoom, max(2.5f, 1f / fit)), e.x, e.y)
            multiTouch = true
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (zoom > 1f && !multiTouch && animation == null) {
                dx -= distanceX; dy -= distanceY; applyMatrix()
            }
            return true
        }
    }).apply { setIsLongpressEnabled(false) }
    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var lastX = 0f
        private var lastY = 0f
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            lastX = detector.focusX; lastY = detector.focusY
            return true
        }
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            dx += detector.focusX - lastX; dy += detector.focusY - lastY
            lastX = detector.focusX; lastY = detector.focusY
            zoomAt((zoom * detector.scaleFactor).coerceIn(1f, maxZoom), lastX, lastY)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    override fun performClick(): Boolean { super.performClick(); tap(); return true }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            animation?.cancel(); animation = null; multiTouch = false
            startX = event.x; startY = event.y
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        if (event.pointerCount > 1) multiTouch = true
        scale.onTouchEvent(event); detector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP && !multiTouch && zoom == 1f) {
            val distance = event.x - startX
            if (abs(distance) > 60 * density && abs(distance) > 1.4f * abs(event.y - startY)) {
                change(if (distance < 0) 1 else -1)
            }
        }
        return true
    }

    fun reset() = animateZoom(1f, width / 2f, height / 2f)
    private fun animateZoom(target: Float, x: Float, y: Float) {
        animation?.cancel()
        animation = ValueAnimator.ofFloat(zoom, target).apply {
            duration = 225
            addUpdateListener { zoomAt(it.animatedValue as Float, x, y) }
            start()
        }
    }
    private fun zoomAt(next: Float, x: Float, y: Float) {
        val factor = next / zoom
        dx += (x - width / 2f - dx) * (1f - factor)
        dy += (y - height / 2f - dy) * (1f - factor)
        zoom = next; applyMatrix(); onZoom(zoom)
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyMatrix()
    }
    private fun applyMatrix() {
        val image = drawable ?: return
        if (width <= 0 || height <= 0) return
        val w = photo.width * fit * zoom
        val h = photo.height * fit * zoom
        val maxX = max(0f, (w - width) / 2); val maxY = max(0f, (h - height) / 2)
        dx = dx.coerceIn(-maxX, maxX); dy = dy.coerceIn(-maxY, maxY)
        val left = (width - w) / 2 + dx; val top = (height - h) / 2 + dy
        transform.setScale(w / image.intrinsicWidth.coerceAtLeast(1), h / image.intrinsicHeight.coerceAtLeast(1))
        transform.postTranslate(left, top); imageMatrix = transform
        job?.cancel(); tile = null; invalidate()
        photo.regionFile?.takeIf { zoom > 1.1f }?.let { requestRegion(it, fit * zoom, left, top) }
    }

    @Suppress("DEPRECATION")
    private fun requestRegion(file: File, ratio: Float, left: Float, top: Float) {
        val src = RectF(-left / ratio, -top / ratio, (width - left) / ratio, (height - top) / ratio)
        if (!src.intersect(0f, 0f, photo.width.toFloat(), photo.height.toFloat())) return
        val part = Rect().also { src.roundOut(it) }
        val bounds = RectF(left + part.left * ratio, top + part.top * ratio,
            left + part.right * ratio, top + part.bottom * ratio)
        job = scope.launch {
            delay(145)
            val detail = withContext(Dispatchers.IO) {
                try {
                    val decoder = BitmapRegionDecoder.newInstance(file.path, false)
                    try {
                        var sample = 1
                        while (sample * ratio <= .5f || part.width().toLong() * part.height() / sample / sample > 5_000_000) sample *= 2
                        decoder.decodeRegion(part, BitmapFactory.Options().apply { inSampleSize = sample })
                    } finally { decoder.recycle() }
                } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            }
            tile = detail; tileTarget.set(bounds); invalidate()
        }
    }
    override fun onDraw(canvas: Canvas) {
        val detail = tile
        if (detail == null) super.onDraw(canvas) else canvas.drawBitmap(detail, null, tileTarget, paint)
    }
    fun release() {
        animation?.cancel(); job?.cancel(); tile = null
        (drawable as? Animatable)?.stop(); setImageDrawable(null)
    }
}
