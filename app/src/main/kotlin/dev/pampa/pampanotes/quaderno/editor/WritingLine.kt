package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetTransform
import dev.pampa.pampanotes.core.quaderno.input.WritingGuide
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A screen-weight rule below the ink. Its height belongs to the page, its weight to the display.
 * It grows out of the pen when it appears, slides to a new line instead of blinking, and fades
 * after the pause (D44). The motion is FluidMotion's, and none with reduced motion.
 */
internal class WritingLine(private val sheet: NotebookSheet) {
  private val guide = WritingGuide()
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private var lastWidth = 0
  private var lastColor = 0
  private var drawing = false
  private var visible = false
  private var previouslyVisible = false
  private var faded = false
  private var liftedAt = 0L
  private val expire = Runnable { sheet.invalidate() }
  private val enter = FluidCurve(FluidMotion.smooth())
  private val slide = FluidCurve(FluidMotion.standard())
  private val leave = FluidCurve(FluidMotion.gentle())
  private var entering = false
  private var enterStart = 0L
  private var enterX = 0.0
  // The line on screen, in sheet units: where it comes from and where it is going.
  private var toY = Double.NaN
  private var fromY = Double.NaN
  private var moveStart = 0L

  fun begin(at: SheetPoint, width: Float): Boolean {
    if (!sheet.tools.writingGuide) return false
    sheet.removeCallbacks(expire)
    // An off-screen rule may have had no frames during the entire pause.
    val elapsed = SystemClock.uptimeMillis() - liftedAt - PAUSE_MS
    if (!drawing && visible && !sheet.tools.keepGuide && elapsed >= 0 &&
      leave.at(elapsed, sheet.reducedMotion) >= 1f
    ) hide()
    previouslyVisible = active
    val wasFaded = faded
    faded = false
    drawing = true
    if (!visible || !toY.isFinite()) appear(at.x)
    visible = true
    guide.begin(at.x, at.y, sheet.page.width.toDouble(), width.toDouble())
    if (toY.isNaN() && guide.line.isFinite()) {
      track(SystemClock.uptimeMillis())
      return true
    }
    return wasFaded && toY.isFinite()
  }

  // Remember the tip's origin. A slow first stroke must not consume the entrance before a base exists.
  private fun appear(x: Double) {
    entering = !sheet.reducedMotion
    enterX = x
    toY = Double.NaN
  }

  private fun shownY(now: Long) = fromY + (toY - fromY) * slide.at(now - moveStart, sheet.reducedMotion)

  /** Follow the guide to its line: the first position is taken as is, a new line is reached by a slide. */
  private fun track(now: Long): Double {
    val target = guide.line
    if (!target.isFinite()) return target
    if (sheet.reducedMotion) {
      toY = target
      snapAnimations()
    } else if (toY.isNaN()) {
      enterStart = now
      fromY = target
      toY = target
      moveStart = 0L
    } else if (target != toY) {
      fromY = shownY(now)
      toY = target
      moveStart = now
    }
    return target
  }

  val active: Boolean get() = visible && sheet.tools.writingGuide && toY.isFinite()

  val animating: Boolean
    get() {
      if (sheet.reducedMotion || !visible || !sheet.tools.writingGuide || !toY.isFinite()) return false
      val now = SystemClock.uptimeMillis()
      return entering || slide.running(now - moveStart, reducedMotion = false)
    }

  /** T16 · Chiude subito le molle in corso quando viene attivato il movimento ridotto. */
  fun snapAnimations() {
    entering = false
    if (toY.isFinite()) {
      fromY = toY
      moveStart = 0L
    }
  }

  fun sample(x: Float, y: Float): Boolean {
    if (!drawing) return false
    val beforeToY = toY
    val now = SystemClock.uptimeMillis()
    guide.sample(x.toDouble(), y.toDouble())
    track(now)
    return toY.toBits() != beforeToY.toBits()
  }

  fun finish(): Boolean {
    if (!drawing) return false
    val beforeToY = toY
    drawing = false
    guide.finish()
    val now = SystemClock.uptimeMillis()
    track(now)
    liftedAt = now
    schedule()
    return toY.toBits() != beforeToY.toBits()
  }

  fun schedule() {
    sheet.removeCallbacks(expire)
    if (!drawing && visible && toY.isFinite() && !sheet.tools.keepGuide && sheet.isAttachedToWindow) {
      val remaining = PAUSE_MS - (SystemClock.uptimeMillis() - liftedAt)
      sheet.postDelayed(expire, remaining.coerceAtLeast(0L))
    }
  }

  /** A tentative finger down can turn into a two-finger gesture. */
  fun interrupt() {
    if (!drawing) return
    drawing = false
    visible = previouslyVisible
    if (!visible) toY = Double.NaN
    guide.cancel()
    schedule()
  }

  fun cancel(): Boolean {
    val hadVisible = visible && toY.isFinite()
    drawing = false
    hide()
    guide.cancel()
    sheet.removeCallbacks(expire)
    return hadVisible
  }

  private fun hide() {
    visible = false
    faded = false
    toY = Double.NaN
    entering = false
  }

  fun reset() {
    cancel()
    guide.reset()
  }

  fun draw(canvas: Canvas, view: SheetTransform) {
    if (!visible || !sheet.tools.writingGuide) return
    val now = SystemClock.uptimeMillis()
    val line = when {
      track(now).isFinite() -> shownY(now)
      // A new line without a base yet (its first stroke, or a dot or an accent that cannot give
      // one): the previous guide stays where it was, during the stroke and after it.
      toY.isFinite() -> shownY(now)
      else -> return
    }
    val reduced = sheet.reducedMotion
    var animating = !reduced && toY.isFinite() && slide.running(now - moveStart, reduced)
    var intensity = sheet.tools.guideStrength / 100f
    if (!drawing && !sheet.tools.keepGuide) {
      val elapsed = now - liftedAt - PAUSE_MS
      if (elapsed >= 0) {
        val gone = leave.at(elapsed, reduced)
        if (gone >= 1f) {
          hide()
          return
        }
        faded = true
        intensity *= 1f - gone
        animating = !reduced
      }
    }
    var grown = 1f
    if (entering) {
      grown = enter.at(now - enterStart, reduced).coerceIn(0f, 1f)
      if (enter.running(now - enterStart, reduced)) animating = true else entering = false
    }
    val origin = sheet.pageOrigin()
    val scale = sheet.pageScale()
    val y = (origin.y + line * scale).toFloat()
    val target = (origin.y + toY * scale).toFloat()
    // A slide can start outside the viewport. Keep it running if it will enter the visible page.
    if (sheet.width <= 0 || y < 0 && target < 0 || y > sheet.height && target > sheet.height) {
      if (faded) hide()
      return
    }
    if (animating) sheet.postInvalidateOnAnimation()
    if (y < 0 || y > sheet.height || grown <= 0f) return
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
    paint.alpha = (255 * intensity * grown).roundToInt().coerceIn(0, 255)
    paint.strokeWidth = max(1f, density * .9f)
    // While it appears the rule spreads out from the pen to both edges.
    val pen = (origin.x + enterX * scale).toFloat().coerceIn(0f, lastWidth.toFloat())
    val left = if (grown < 1f) pen * (1f - grown) else 0f
    val right = if (grown < 1f) pen + (lastWidth - pen) * grown else lastWidth.toFloat()
    canvas.drawLine(left, y, right, y, paint)
  }

  private companion object {
    const val PAUSE_MS = 3200L
    val LIGHT_PAPER = 0xff2361be.toInt()
    val DARK_PAPER = 0xff91bcff.toInt()
  }
}
