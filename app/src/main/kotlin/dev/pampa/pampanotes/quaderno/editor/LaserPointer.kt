package dev.pampa.pampanotes.quaderno.editor

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Matrix
import android.os.SystemClock
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.ink.LaserStyle
import dev.pampa.pampanotes.quaderno.ink.LaserTrail
import dev.pampa.pampanotes.quaderno.tools.NotebookTools

/** Short ring buffer, independent of the page, its undo stack and any audio clock. */
internal class LaserPointer(private val sheet: NotebookSheet) {
  private val renderer = LaserTrail()
  private val x = FloatArray(CAPACITY)
  private val y = FloatArray(CAPACITY)
  private val time = LongArray(CAPACITY)
  private var tools = NotebookTools()
  private var latest = -1
  private var sample: PenStroke? = null
  private var lastMotion = 0L
  private var liftedAt = 0L
  private val refresh = Runnable { sheet.invalidate() }
  var drawing = false
    private set
  var retained = 0
    private set

  fun begin(settings: NotebookTools) {
    cancel()
    drawing = true
    tools = settings
  }

  fun point(left: Float, top: Float, milliseconds: Long) {
    if (!drawing || !left.isFinite() || !top.isFinite()) return
    if (retained > 0 && x[latest] == left && y[latest] == top) return
    val previous = if (retained > 0) time[latest] else 0L
    latest = (latest + 1) % CAPACITY
    x[latest] = left
    y[latest] = top
    time[latest] = maxOf(previous, milliseconds)
    retained = minOf(CAPACITY, retained + 1)
    sample = null
    lastMotion = SystemClock.uptimeMillis()
  }

  fun finish() {
    drawing = false
    liftedAt = SystemClock.uptimeMillis()
    sheet.removeCallbacks(refresh)
    if (sheet.isAttachedToWindow) sheet.postDelayed(refresh, HOLD_MS)
  }

  fun cancel() {
    if (retained > 0) sheet.invalidate()
    drawing = false
    sample = null
    latest = -1
    retained = 0
    sheet.removeCallbacks(refresh)
  }

  fun draw(canvas: Canvas, matrix: Matrix) {
    if (retained == 0) return
    val now = SystemClock.uptimeMillis()
    val elapsed = if (drawing) 0L else now - liftedAt - HOLD_MS
    val opacity = when {
      drawing || elapsed < 0 -> 1f
      elapsed >= FADE_MS || !ValueAnimator.areAnimatorsEnabled() -> {
        cancel()
        return
      }
      else -> {
        sheet.postInvalidateOnAnimation()
        1f - elapsed.toFloat() / FADE_MS
      }
    }
    val dot = tools.laserStyle == LaserStyle.DOT || now - lastMotion >= LaserTrail.WINDOW_MS
    if (drawing && !dot && retained > 1 && sample == null && sheet.isAttachedToWindow) {
      sheet.removeCallbacks(refresh)
      sheet.postDelayed(refresh, LaserTrail.WINDOW_MS.toLong())
    }
    val stroke = sample ?: snapshot().also { sample = it }
    renderer.draw(canvas, stroke, matrix, sheet.resources.displayMetrics.density,
      if (dot) LaserStyle.DOT else tools.laserStyle, tools.laserRainbow, tools.laserColor, opacity)
  }

  private fun snapshot(): PenStroke {
    val builder = InkPoints.Builder(retained)
    val first = (latest - retained + CAPACITY + 1) % CAPACITY
    val origin = maxOf(time[first], time[latest] - 16_777_215L)
    for (i in 0 until retained) {
      val p = (first + i) % CAPACITY
      builder.add(x[p], y[p], (time[p] - origin).coerceAtLeast(0L).toInt())
    }
    return PenStroke(id = "pointer", brush = Brush.MONOLINE, points = builder.build())
  }

  private companion object {
    const val CAPACITY = LaserTrail.MAX_SAMPLES
    const val HOLD_MS = 160L
    const val FADE_MS = 360L
  }
}
