package dev.pampa.pampanotes.quaderno.editor

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetTransform
import dev.pampa.pampanotes.core.quaderno.input.WritingGuide
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A screen-weight rule below the ink. Its height belongs to the page, its weight to the display. */
internal class WritingLine(private val sheet: NotebookSheet) {
  private val guide = WritingGuide()
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private var lastWidth = 0
  private var lastColor = 0
  private var drawing = false
  private var visible = false
  private var previouslyVisible = false
  private var liftedAt = 0L
  private val expire = Runnable { sheet.invalidate() }

  fun begin(at: SheetPoint, width: Float) {
    if (!sheet.tools.writingGuide) return
    sheet.removeCallbacks(expire)
    previouslyVisible = visible
    drawing = true
    visible = true
    guide.begin(at.x, at.y, sheet.page.width.toDouble(), width.toDouble())
  }

  fun sample(x: Float, y: Float) {
    if (drawing) guide.sample(x.toDouble(), y.toDouble())
  }

  fun finish() {
    if (!drawing) return
    drawing = false
    guide.finish()
    liftedAt = SystemClock.uptimeMillis()
    schedule()
  }

  fun schedule() {
    sheet.removeCallbacks(expire)
    if (!drawing && visible && guide.line.isFinite() && !sheet.tools.keepGuide && sheet.isAttachedToWindow) {
      val remaining = PAUSE_MS - (SystemClock.uptimeMillis() - liftedAt)
      sheet.postDelayed(expire, remaining.coerceAtLeast(0L))
    }
  }

  /** A tentative finger down can turn into a two-finger gesture. */
  fun interrupt() {
    if (!drawing) return
    drawing = false
    visible = previouslyVisible
    guide.cancel()
    schedule()
  }

  fun cancel() {
    drawing = false
    visible = false
    guide.cancel()
    sheet.removeCallbacks(expire)
  }

  fun reset() {
    cancel()
    guide.reset()
  }

  fun draw(canvas: Canvas, view: SheetTransform) {
    if (!visible || !sheet.tools.writingGuide || !guide.line.isFinite()) return
    val y = (view.origin.y + guide.line * view.scale).toFloat()
    if (y < 0 || y > sheet.height || sheet.width <= 0) return
    var intensity = sheet.tools.guideStrength / 100f
    if (!drawing && !sheet.tools.keepGuide) {
      val elapsed = SystemClock.uptimeMillis() - liftedAt - PAUSE_MS
      if (elapsed >= 0) {
        if (elapsed >= FADE_MS || !ValueAnimator.areAnimatorsEnabled()) {
          visible = false
          return
        }
        intensity *= 1f - elapsed.toFloat() / FADE_MS
        sheet.postInvalidateOnAnimation()
      }
    }
    val density = sheet.resources.displayMetrics.density
    val color = if (sheet.dark && sheet.page.paperFollowsTheme) DARK_PAPER else LIGHT_PAPER
    if (lastWidth != sheet.width || lastColor != color) {
      lastWidth = sheet.width
      lastColor = color
      val fade = min(.15f, density * 28 / lastWidth)
      val end = color and 0xffffff
      paint.shader = LinearGradient(0f, 0f, lastWidth.toFloat(), 0f,
        intArrayOf(end, color, color, end), floatArrayOf(0f, fade, 1 - fade, 1f), Shader.TileMode.CLAMP)
    }
    paint.alpha = (255 * intensity).roundToInt().coerceIn(0, 255)
    paint.strokeWidth = max(1f, density * .9f)
    canvas.drawLine(0f, y, lastWidth.toFloat(), y, paint)
  }

  private companion object {
    const val PAUSE_MS = 3200L
    const val FADE_MS = 200L
    val LIGHT_PAPER = 0xff2361be.toInt()
    val DARK_PAPER = 0xff91bcff.toInt()
  }
}
