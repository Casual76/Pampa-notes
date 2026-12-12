package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SweepGradient
import android.os.Build
import androidx.core.graphics.ColorUtils
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class LaserStyle { SOLID, OUTLINE, DOT }

/**
 * Screen-space overlay. Only scratch buffers survive the frame, never the gesture. A live tip
 * draws as a comet of the last [WINDOW_MS]; a kept trace ([whole]) draws along its full length
 * with soft ends, so a presenter's earlier marks stay readable.
 */
internal class LaserTrail {
  private val samples = FloatArray(MAX_TRACE_SAMPLES * 2)
  private val centers = FloatArray((MAX_TRACE_STEPS + 1) * 2)
  private val vertices = FloatArray((MAX_TRACE_STEPS + 1) * COLUMNS * 2)
  private val colors = IntArray((MAX_TRACE_STEPS + 1) * COLUMNS)
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
  private val wheel = SweepGradient(0f, 0f, SPECTRUM, null)

  fun draw(
    canvas: Canvas,
    stroke: PenStroke,
    toScreen: Matrix,
    density: Float,
    style: LaserStyle,
    rainbow: Boolean,
    color: Int,
    alpha: Float = 1f,
    whole: Boolean = false,
    tip: Boolean = true,
  ) {
    if (!alpha.isFinite() || alpha <= 0f || !density.isFinite() || density <= 0f) return
    val opacity = alpha.coerceAtMost(1f) * if (rainbow) 1f else Color.alpha(color) / 255f
    if (opacity <= 0f) return
    val dot = style == LaserStyle.DOT
    if (dot && !tip) return
    val count = if (whole && !dot) allSamples(stroke.points) else recentSamples(stroke.points, dot)
    toScreen.mapPoints(samples, 0, samples, 0, count)
    val steps = if (whole) resample(count, wholeStep(count, density), MAX_TRACE_STEPS)
      else resample(count, STEP_DP * density, MAX_STEPS)
    if (steps > 0) {
      beam(canvas, steps, density, style == LaserStyle.OUTLINE, rainbow, color, opacity, whole)
    }
    if (!tip) return
    val saved = canvas.save()
    try {
      canvas.translate(samples[0], samples[1])
      canvas.scale(density, density)
      tip(canvas, rainbow, if (rainbow) SPECTRUM[0] else color, opacity)
    } finally {
      canvas.restoreToCount(saved)
    }
  }

  private fun recentSamples(points: InkPoints, dot: Boolean): Int {
    val last = points.size - 1
    val cutoff = points.timeMs(last) - WINDOW_MS
    val limit = if (dot) 1 else minOf(MAX_SAMPLES, points.size)
    for (offset in 0 until limit) {
      val i = last - offset
      val time = points.timeMs(i)
      val pos = offset * 2
      samples[pos] = points.x(i)
      samples[pos + 1] = points.y(i)
      if (time < cutoff) {
        // Trim within a moving segment, but never bridge a pause longer than the trail.
        val duration = points.timeMs(i + 1) - time
        if (duration > WINDOW_MS) return offset
        val t = (cutoff - time).toFloat() / duration
        samples[pos] += (samples[pos - 2] - samples[pos]) * t
        samples[pos + 1] += (samples[pos - 1] - samples[pos + 1]) * t
      }
      if (time <= cutoff) return offset + 1
    }
    return limit
  }

  /** The newest samples first, like [recentSamples], without the time window. */
  private fun allSamples(points: InkPoints): Int {
    val count = minOf(MAX_TRACE_SAMPLES, points.size)
    val last = points.size - 1
    for (offset in 0 until count) {
      samples[offset * 2] = points.x(last - offset)
      samples[offset * 2 + 1] = points.y(last - offset)
    }
    return count
  }

  // A long trace takes longer steps rather than losing its oldest part.
  private fun wholeStep(count: Int, density: Float): Float {
    var length = 0f
    for (i in 1 until count) {
      length += hypot(samples[i * 2] - samples[i * 2 - 2], samples[i * 2 + 1] - samples[i * 2 - 1])
    }
    return maxOf(STEP_DP * density, length / MAX_TRACE_STEPS * 1.01f)
  }

  // Walk backwards from the exact tip. Equal spacing keeps the taper and hue independent of
  // event batching and bounds work even for a single segment crossing the entire page.
  private fun resample(count: Int, step: Float, maxSteps: Int): Int {
    centers[0] = samples[0]
    centers[1] = samples[1]
    var steps = 0
    var needed = step
    for (i in 1 until count) {
      val x = samples[i * 2 - 2]
      val y = samples[i * 2 - 1]
      val dx = samples[i * 2] - x
      val dy = samples[i * 2 + 1] - y
      val length = hypot(dx, dy)
      while (needed <= length) {
        steps++
        centers[steps * 2] = x + dx * (needed / length)
        centers[steps * 2 + 1] = y + dy * (needed / length)
        if (steps == maxSteps) return steps
        needed += step
      }
      needed -= length
    }
    return steps
  }

  private fun beam(
    canvas: Canvas, steps: Int, density: Float, outline: Boolean, rainbow: Boolean, color: Int, opacity: Float,
    whole: Boolean,
  ) {
    // Each row spans the beam, from one transparent edge to the other. The hollow version
    // has two transparent inner vertices so the paper is never erased or painted over.
    var previousX = 0f
    var previousY = 0f
    for (row in 0..steps) {
      val index = (steps - row) * 2
      val left = (index - 2).coerceAtLeast(0)
      val right = (index + 2).coerceAtMost(steps * 2)
      var dx = centers[right] - centers[left]
      var dy = centers[right + 1] - centers[left + 1]
      // Keep the two edges on their own sides when the tip doubles back.
      if (dx == 0f && dy == 0f) {
        dx = previousX
        dy = previousY
      } else if (dx * previousX + dy * previousY < 0f) {
        dx = -dx
        dy = -dy
      }
      previousX = dx
      previousY = dy
      val t = row.toFloat() / steps
      // A comet thins out towards its tail; a kept trace only softens its two ends.
      val fade = if (whole) {
        val end = (minOf(row, steps - row) / END_ROWS).coerceAtMost(1f)
        end * (2f - end)
      } else t * (2f - t)
      val size = density * (.5f + .5f * fade) / hypot(dx, dy).coerceAtLeast(.001f)
      val normalX = -dy * size
      val normalY = dx * size
      val tint = if (rainbow) spectrum(1f - t) else color
      val strength = opacity * fade
      fun pair(column: Int, radius: Float, rgb: Int, intensity: Float) {
        val a = row * COLUMNS + column
        val b = row * COLUMNS + COLUMNS - 1 - column
        val nx = normalX * radius
        val ny = normalY * radius
        vertices[a * 2] = centers[index] + nx
        vertices[a * 2 + 1] = centers[index + 1] + ny
        vertices[b * 2] = centers[index] - nx
        vertices[b * 2 + 1] = centers[index + 1] - ny
        colors[a] = ColorUtils.setAlphaComponent(rgb, (255f * strength * intensity).roundToInt())
        colors[b] = colors[a]
      }
      pair(0, if (outline) 8f else 7f, tint, 0f)
      pair(1, if (outline) 5.9f else 3.9f, tint, .24f)
      pair(2, if (outline) 5.1f else 3.1f, rim(tint), .76f)
      pair(3, if (outline) 4.3f else 2.2f, tint, 1f)
      pair(4, if (outline) 3.0f else 1.5f, tint, 1f)
      pair(5, if (outline) 2.2f else .5f, tint, if (outline) 0f else 1f)
    }
    paint.color = Color.WHITE
    if (Build.VERSION.SDK_INT < 29 && canvas.isHardwareAccelerated) {
      drawLines(canvas, steps, density, outline)
    } else {
      canvas.drawVertices(Canvas.VertexMode.TRIANGLES, (steps + 1) * COLUMNS * 2, vertices, 0,
        null, 0, colors, 0, INDICES, 0, steps * INDICES_PER_STEP, paint)
    }
  }

  // Hardware Canvas on Android 8 and 9 ignores drawVertices.
  private fun drawLines(canvas: Canvas, steps: Int, density: Float, outline: Boolean) {
    fun rail(row: Int, column: Int, border: Boolean) {
      val end = (row * COLUMNS + column) * 2
      val start = end - COLUMNS * 2
      fun middle(i: Int) = (vertices[i] + vertices[i + 2]) * .5f
      paint.color = colors[row * COLUMNS + if (border) 2 else 3]
      canvas.drawLine(middle(start), middle(start + 1), middle(end), middle(end + 1), paint)
    }
    for (pass in 0..1) {
      val border = pass == 0
      paint.strokeWidth = density * ((if (outline) 2f else 4f) + if (border) 1.5f else 0f)
      for (row in 1..steps) {
        if (outline) {
          rail(row, 3, border)
          rail(row, COLUMNS - 5, border)
        } else rail(row, 5, border)
      }
    }
  }

  private fun tip(canvas: Canvas, rainbow: Boolean, tint: Int, opacity: Float) {
    fun ring(radius: Float, width: Float, color: Int, intensity: Float) {
      paint.color = ColorUtils.setAlphaComponent(color, (opacity * intensity * 255f).roundToInt())
      paint.strokeWidth = width
      canvas.drawCircle(0f, 0f, radius, paint)
    }
    paint.style = Paint.Style.STROKE
    ring(8.5f, 3f, tint, .10f)
    ring(6.5f, 1.5f, rim(tint), .82f)
    if (rainbow) paint.shader = wheel
    ring(4.7f, 2.3f, tint, 1f)
    paint.shader = null
    ring(3.1f, 1.1f, Color.WHITE, .95f)
    paint.style = Paint.Style.FILL
    paint.color = ColorUtils.setAlphaComponent(tint, (opacity * 255f).roundToInt())
    canvas.drawCircle(0f, 0f, 2.7f, paint)
  }

  private fun rim(color: Int): Int {
    val brightness = 3 * Color.red(color) + 6 * Color.green(color) + Color.blue(color)
    return if (brightness < 650) Color.WHITE else 0xff301e3d.toInt()
  }

  private fun spectrum(fraction: Float): Int {
    val position = fraction * (SPECTRUM.size - 2)
    val index = position.toInt()
    return ColorUtils.blendARGB(SPECTRUM[index], SPECTRUM[index + 1], position - index)
  }

  internal companion object {
    const val WINDOW_MS = 400
    const val MAX_SAMPLES = 128
    const val STEP_DP = 3f
    const val MAX_STEPS = 80
    const val MAX_TRACE_SAMPLES = 1024
    const val MAX_TRACE_STEPS = 640
    private const val END_ROWS = 4f
    const val COLUMNS = 12
    const val INDICES_PER_STEP = (COLUMNS - 1) * 6
    private val SPECTRUM = intArrayOf(0xffff3158.toInt(), 0xffff791e.toInt(), 0xffffc526.toInt(),
      0xff23cd82.toInt(), 0xff00bce4.toInt(), 0xff4162fa.toInt(), 0xffa646ec.toInt(), 0xffff3158.toInt())
    private val INDICES = ShortArray(MAX_TRACE_STEPS * INDICES_PER_STEP).apply {
      var index = 0
      for (row in 0 until MAX_TRACE_STEPS) {
        for (column in 0 until COLUMNS - 1) {
          val a = row * COLUMNS + column
          val b = a + COLUMNS
          this[index++] = a.toShort()
          this[index++] = b.toShort()
          this[index++] = (a + 1).toShort()
          this[index++] = (a + 1).toShort()
          this[index++] = b.toShort()
          this[index++] = (b + 1).toShort()
        }
      }
    }
  }
}
