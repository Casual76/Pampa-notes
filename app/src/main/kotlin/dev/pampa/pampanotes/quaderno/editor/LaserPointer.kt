package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import android.graphics.Matrix
import android.os.SystemClock
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.ink.LaserStyle
import dev.pampa.pampanotes.quaderno.ink.LaserTrail
import dev.pampa.pampanotes.quaderno.tools.NotebookTools

/**
 * What the presenter has pointed at, independent of the page, its undo stack and any audio
 * clock. Every trace stays while the pen keeps coming back; [HOLD_MS] after the last lift the
 * whole trail fades out together (D42).
 */
internal class LaserPointer(private val sheet: NotebookSheet) {
  private val renderer = LaserTrail()
  private val traces = ArrayList<Trace>()
  private val fade = FluidCurve(FluidMotion.gentle())
  private var tools = NotebookTools()
  private var liftedAt = 0L
  private val refresh = Runnable { sheet.invalidate() }
  var drawing = false
    private set
  val retained get() = traces.sumOf { it.size }

  /** One pen contact, in sheet coordinates, oldest sample first. */
  private class Trace {
    var x = FloatArray(32)
    var y = FloatArray(32)
    var time = LongArray(32)
    var size = 0
    var sample: PenStroke? = null

    fun add(left: Float, top: Float, milliseconds: Long) {
      if (size > 0 && x[size - 1] == left && y[size - 1] == top) return
      if (size == TRACE_CAPACITY) thin()
      if (size == x.size) {
        x = x.copyOf(minOf(size * 2, TRACE_CAPACITY))
        y = y.copyOf(x.size)
        time = time.copyOf(x.size)
      }
      time[size] = maxOf(if (size > 0) time[size - 1] else 0L, milliseconds)
      x[size] = left
      y[size] = top
      size++
      sample = null
    }

    // A very long contact keeps its shape with half the samples, never losing its start.
    private fun thin() {
      var kept = 0
      for (i in 0 until size) if (i % 2 == 0 || i == size - 1) {
        x[kept] = x[i]
        y[kept] = y[i]
        time[kept] = time[i]
        kept++
      }
      size = kept
    }

    fun stroke(): PenStroke = sample ?: run {
      val builder = InkPoints.Builder(size)
      val origin = maxOf(time[0], time[size - 1] - 16_777_215L)
      for (i in 0 until size) builder.add(x[i], y[i], (time[i] - origin).coerceAtLeast(0L).toInt())
      PenStroke(id = "pointer", brush = Brush.MONOLINE, points = builder.build()).also { sample = it }
    }
  }

  fun begin(settings: NotebookTools) {
    // A trail that has already faded starts over; one still on screen keeps growing.
    if (!drawing && traces.isNotEmpty() && SystemClock.uptimeMillis() - liftedAt >= HOLD_MS) traces.clear()
    sheet.removeCallbacks(refresh)
    if (traces.lastOrNull()?.size == 0) traces.removeAt(traces.lastIndex)
    traces.add(Trace())
    while (traces.size > MAX_TRACES || retained > CAPACITY) traces.removeAt(0)
    drawing = true
    tools = settings
  }

  fun point(left: Float, top: Float, milliseconds: Long) {
    if (!drawing || !left.isFinite() || !top.isFinite()) return
    traces.last().add(left, top, milliseconds)
    while (traces.size > 1 && retained > CAPACITY) traces.removeAt(0)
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
    traces.clear()
    sheet.removeCallbacks(refresh)
  }

  fun draw(canvas: Canvas, matrix: Matrix) {
    if (retained == 0) return
    val elapsed = if (drawing) -1L else SystemClock.uptimeMillis() - liftedAt - HOLD_MS
    val opacity = if (elapsed < 0) 1f else {
      val progress = fade.at(elapsed)
      if (progress >= 1f) {
        cancel()
        return
      }
      sheet.postInvalidateOnAnimation()
      1f - progress
    }
    val density = sheet.resources.displayMetrics.density
    val last = traces.indexOfLast { it.size > 0 }
    for ((i, trace) in traces.withIndex()) {
      if (trace.size == 0) continue
      renderer.draw(canvas, trace.stroke(), matrix, density, tools.laserStyle, tools.laserRainbow, tools.laserColor,
        opacity, whole = true, tip = i == last)
    }
  }

  internal companion object {
    /** Samples kept over all traces: the oldest traces go first. */
    const val CAPACITY = 8 * LaserTrail.MAX_TRACE_SAMPLES
    const val TRACE_CAPACITY = LaserTrail.MAX_TRACE_SAMPLES
    const val MAX_TRACES = 64
    const val HOLD_MS = 5000L
  }
}
