package com.cufiles.ui.guide

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** One persistent outline and three internal strokes. On interruption, take the current geometry as the new origin. */
@Composable
internal fun GuideArt(step: GuideStep, modifier: Modifier, grantEvent: Int) {
    val motion = remember { IconMotion(step) }
    val blue = MiuixTheme.colorScheme.primary.toArgb()
    val confirmation = remember { Animatable(0f) }
    var seen by remember { mutableIntStateOf(grantEvent) }
    LaunchedEffect(step, grantEvent) {
        if (step == GuideStep.ACCESS && grantEvent != seen) {
            seen = grantEvent
            confirmation.snapTo(0f)
            confirmation.animateTo(1f, tween(640, easing = outCurve))
        }
        confirmation.snapTo(0f)
    }
    LaunchedEffect(step) {
        val duration = motion.begin(step)
        animate(0f, 1f, animationSpec = tween(duration, easing = LinearEasing)) { t, _ -> motion.advance(t) }
    }
    Canvas(modifier) {
        drawIntoCanvas { motion.draw(it.nativeCanvas, min(size.width, size.height) / 80f, center.x, center.y, blue, confirmation.value) }
    }
}

private const val N = 192
private const val INSIDE = 36
private const val CENTER = 40f

// All outlines start at the top and run clockwise. Resampling by length avoids uneven speed at corners.
private fun stroke(points: Int = INSIDE, block: Path.() -> Unit): FloatArray {
    val path = Path().apply(block)
    val measure = PathMeasure(path, false)
    val xy = FloatArray(2)
    return FloatArray(points * 2).also { coordinates ->
        for (i in 0 until points) {
            measure.getPosTan(measure.length * i / (points - 1), xy, null)
            coordinates[i * 2] = xy[0]
            coordinates[i * 2 + 1] = xy[1]
        }
    }
}

private fun segment(x1: Float, y1: Float, x2: Float, y2: Float) = stroke { moveTo(x1, y1); lineTo(x2, y2) }
private fun dot(x: Float, y: Float) = FloatArray(2 * INSIDE) { if (it % 2 == 0) x else y }
private fun circle(r: Float, points: Int = N) = FloatArray(points * 2) { k ->
    val angle = (k / 2) * 2 * PI / (points - 1)
    CENTER + r * (if (k % 2 == 0) sin(angle) else -cos(angle)).toFloat()
}

private class Symbol(val frame: FloatArray, val first: FloatArray, val second: FloatArray, val detail: FloatArray) {
    val lines = arrayOf(frame, first, second, detail)
}

private fun symbol(step: GuideStep): Symbol = when (step) {
    GuideStep.WELCOME -> Symbol(stroke(N) {
        moveTo(40f, 20f); quadTo(42f, 22f, 46f, 22f); lineTo(59f, 22f)
        cubicTo(67f, 22f, 71f, 26f, 71f, 34f); lineTo(71f, 54f)
        cubicTo(71f, 63f, 67f, 67f, 58f, 67f); lineTo(22f, 67f)
        cubicTo(13f, 67f, 9f, 63f, 9f, 54f); lineTo(9f, 26f)
        cubicTo(9f, 17f, 13f, 13f, 22f, 13f); lineTo(29f, 13f)
        quadTo(33f, 13f, 36f, 16f); lineTo(40f, 20f)
    }, segment(9f, 33f, 71f, 33f), segment(22f, 49f, 34f, 49f), dot(22f, 49f))

    GuideStep.USE -> Symbol(stroke(N) {
        moveTo(40f, 10f); lineTo(54f, 10f); cubicTo(63f, 10f, 67f, 14f, 67f, 23f)
        lineTo(67f, 58f); cubicTo(67f, 66f, 63f, 70f, 55f, 70f); lineTo(23f, 70f)
        cubicTo(15f, 70f, 10f, 65f, 10f, 57f); quadTo(10f, 55f, 12f, 55f)
        lineTo(19f, 55f); lineTo(19f, 23f); cubicTo(19f, 14f, 23f, 10f, 32f, 10f); lineTo(40f, 10f)
    }, segment(31f, 26f, 55f, 26f), segment(31f, 40f, 46f, 40f), stroke {
        moveTo(19f, 55f); lineTo(42f, 55f); quadTo(44f, 55f, 44f, 57f); cubicTo(44f, 65f, 48f, 70f, 55f, 70f)
    })

    GuideStep.PRIVACY -> Symbol(stroke(N) {
        moveTo(40f, 9f); cubicTo(45f, 9f, 53f, 15f, 62f, 17f)
        quadTo(68f, 18f, 68f, 24f); cubicTo(68f, 45f, 64f, 58f, 45f, 69f)
        quadTo(40f, 72f, 35f, 69f); cubicTo(16f, 58f, 12f, 45f, 12f, 24f)
        quadTo(12f, 18f, 18f, 17f); cubicTo(27f, 15f, 35f, 9f, 40f, 9f)
    }, stroke { moveTo(23f, 38f); cubicTo(32f, 23f, 48f, 23f, 57f, 38f) },
        stroke { moveTo(23f, 38f); cubicTo(32f, 53f, 48f, 53f, 57f, 38f) }, dot(40f, 38f))

    GuideStep.DISCLAIMER -> Symbol(stroke(N) {
        moveTo(40f, 11f); quadTo(45f, 11f, 48f, 17f); lineTo(70f, 54f)
        cubicTo(74f, 61f, 70f, 68f, 62f, 68f); lineTo(18f, 68f)
        cubicTo(10f, 68f, 6f, 61f, 10f, 54f); lineTo(32f, 17f); quadTo(35f, 11f, 40f, 11f)
    }, segment(40f, 30f, 40f, 44f), dot(40f, 56f), dot(40f, 56f))

    GuideStep.ACCESS -> Symbol(circle(25.5f), segment(40f, 35f, 40f, 14.5f),
        segment(35.67f, 42.5f, 17.92f, 52.75f), segment(44.33f, 42.5f, 62.08f, 52.75f))

    GuideStep.READY -> Symbol(circle(30f), segment(25f, 40f, 36f, 51f),
        segment(36f, 51f, 56f, 29f), dot(36f, 51f))
}

private val outCurve = CubicBezierEasing(.2f, .82f, .26f, 1f)
private val changeCurve = CubicBezierEasing(.42f, .02f, .22f, 1f)
private fun progress(t: Float, begin: Float, end: Float) = ((t - begin) / (end - begin)).coerceIn(0f, 1f)
private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
private fun wave(t: Float) = sin(PI * t).toFloat()

private class IconMotion(start: GuideStep) {
    private val shapes = GuideStep.entries.associateWith(::symbol)
    private var target = start
    private var initial = true
    private var opening = true
    private val geometry = shapes.getValue(start).lines.map { it.copyOf() }
    private val from = geometry.map { it.copyOf() }
    private var gear = if (start == GuideStep.ACCESS) 1f else 0f
    private var oldGear = gear
    private var turn = 0f
    private var oldTurn = 0f
    private var pupil = 2.8f
    private var oldPupil = pupil
    private var initialScale = .75f
    private var zoom = initialScale
    private var frame by mutableIntStateOf(0)
    private val path = Path()
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 5.6f
    }
    private val tooth = Path().apply {
        moveTo(35.8f, 14f); lineTo(37.1f, 7.5f); quadTo(37.4f, 6f, 39f, 6f)
        lineTo(41f, 6f); quadTo(42.6f, 6f, 42.9f, 7.5f); lineTo(44.2f, 14f); close()
    }
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG)

    fun begin(next: GuideStep): Int {
        val back = next.ordinal < target.ordinal
        opening = initial
        initial = false
        target = next
        for (i in geometry.indices) geometry[i].copyInto(from[i])
        oldGear = gear
        oldPupil = pupil
        oldTurn = if (turn == 120f) 0f else turn
        initialScale = zoom
        if (opening) {
            circle(19f).copyInto(from[0])
            for (i in 1..3) dot(40f, 40f).copyInto(from[i])
        }
        return when {
            next == GuideStep.ACCESS -> if (back) 840 else 1080
            back -> 560
            opening -> 960
            else -> 820
        }
    }

    fun advance(t: Float) {
        val goal = shapes.getValue(target)
        val wheel = target == GuideStep.ACCESS
        val change = changeCurve.transform(progress(t, 0f, if (wheel) .41f else .62f))
        val settle = wave(progress(t, .34f, .96f))
        val compact = wave(progress(t, 0f, .46f))
        zoom = mix(initialScale, 1f, change) + .045f * settle - .09f * compact
        gear = mix(oldGear, if (wheel) 1f else 0f, change)
        pupil = mix(oldPupil, if (target == GuideStep.PRIVACY) 4f else 2.8f, change)
        turn = if (wheel) mix(oldTurn, 120f, outCurve.transform(progress(t, .22f, 1f)))
            else mix(oldTurn, 0f, change)
        for (i in geometry.indices) {
            val coords = geometry[i]
            val to = goal.lines[i]
            val phase = when {
                i == 0 -> change
                wheel -> changeCurve.transform(progress(t, .05f, .46f))
                else -> changeCurve.transform(progress(t, .03f, .57f))
            }
            val penTravel = when (target) {
                GuideStep.USE -> when (i) {
                    1 -> outCurve.transform(progress(t, .3f, .85f))
                    2 -> outCurve.transform(progress(t, .43f, .99f))
                    else -> 1f
                }
                GuideStep.READY -> when (i) {
                    1 -> outCurve.transform(progress(t, .27f, .55f))
                    2 -> outCurve.transform(progress(t, .45f, .93f))
                    else -> 1f
                }
                GuideStep.WELCOME -> if (i == 2) outCurve.transform(progress(t, .35f, .95f)) else 1f
                else -> 1f
            }
            val curl = .24f * wave(progress(t, .08f, .72f)) * phase
            val blink = .88f * wave(progress(t, .21f, .77f))
            val folder = .23f * wave(progress(t, .06f, .72f)) * phase
            val join = 11f * (1f - outCurve.transform(progress(t, .27f, .55f))) * phase
            for (k in coords.indices step 2) {
                val x = mix(to[0], to[k], penTravel)
                val y = mix(to[1], to[k + 1], penTravel)
                var xx = mix(from[i][k], x, phase)
                var yy = mix(from[i][k + 1], y, phase)
                // Elastic movement belongs to the strokes themselves, including the paper curl and eyelids.
                when (target) {
                    GuideStep.USE -> yy -= (yy - 10f) * curl
                    GuideStep.PRIVACY -> if (i == 1 || i == 2) yy -= (yy - 38f) * blink
                    GuideStep.DISCLAIMER -> if (i != 0) yy += (if (i == 1) -5f else 3f) * settle
                    GuideStep.WELCOME -> yy -= (yy - 67f) * folder
                    GuideStep.READY -> if (i == 2 || i == 3) {
                        xx -= join
                        yy -= join
                    }
                    GuideStep.ACCESS -> Unit
                }
                coords[k] = xx
                coords[k + 1] = yy
            }
        }
        frame++
    }

    fun draw(canvas: Canvas, unit: Float, x: Float, y: Float, blue: Int, confirmation: Float) {
        if (unit <= 0f) return
        canvas.save()
        canvas.translate(x, y)
        val scale = unit * zoom * (1f + .075f * wave(confirmation))
        canvas.scale(scale, scale)
        // Fifteen teeth and three spokes meet again after exactly a third of a turn.
        canvas.rotate(turn + 120f * confirmation)
        canvas.translate(-CENTER, -CENTER)
        pen.color = blue
        solid.color = blue
        if (frame == 0) {
            canvas.drawCircle(CENTER, CENTER, 19f, pen)
            canvas.drawCircle(CENTER, CENTER, 2.8f, solid)
            canvas.restore()
            return
        }
        if (gear > 0f) {
            val depth = progress(gear, .62f, 1f)
            canvas.save()
            repeat(15) {
                canvas.save()
                canvas.scale(depth, depth, 40f, 14.5f)
                canvas.drawPath(tooth, solid)
                canvas.restore()
                canvas.rotate(24f, CENTER, CENTER)
            }
            canvas.restore()
            canvas.save()
            canvas.scale(gear, gear, CENTER, CENTER)
            canvas.drawCircle(CENTER, CENTER, 5.35f, pen)
            canvas.restore()
        }
        for (i in geometry.indices) {
            val points = geometry[i]
            path.rewind()
            path.moveTo(points[0], points[1])
            for (k in 2 until points.size step 2) path.lineTo(points[k], points[k + 1])
            if (i == 0) path.close()
            canvas.drawPath(path, pen)
            if (i != 0) canvas.drawCircle(points[0], points[1], if (i == 3) pupil else 2.8f, solid)
        }
        canvas.restore()
    }
}
