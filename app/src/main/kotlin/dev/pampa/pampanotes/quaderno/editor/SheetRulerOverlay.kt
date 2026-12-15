package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import dev.pampa.pampanotes.core.quaderno.input.SheetRuler

/**
 * U05 · Disegno a zero allocazioni del righello virtuale da disegno sopra il foglio:
 * corpo traslucido Liquid Glass con tacche graduate su entrambi i bordi lunghi, maniglie circolari
 * di rotazione agli estremi, evidenziazione del bordo agganciato durante il tratto e distintivo centrale
 * con l'angolo corrente (sempre dritto e tinto d'accento allo scatto magnetico).
 */
internal class SheetRulerOverlay {
  private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
  private val edgeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
  }
  private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
  }
  private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
  }
  private val pillFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val pillStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
  private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = Paint.Align.CENTER
    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
  }
  private val bodyRect = RectF()
  private val shadowRect = RectF()
  private val pillRect = RectF()
  private val arcRect = RectF()

  fun draw(
    canvas: Canvas,
    ruler: SheetRuler,
    density: Float,
    darkPaper: Boolean,
    accent: Int,
    activeEdgeSide: Int = 0,
    dragging: Boolean = false,
    segmentLengthUnits: Int? = null,
  ) {
    val d = density.coerceAtLeast(0.5f)
    val hw = ruler.halfWidth.toFloat()
    val hl = ruler.halfLength.toFloat()
    val corner = (10f * d).coerceAtMost(hw * 0.48f)

    val saved = canvas.save()
    try {
      canvas.translate(ruler.cx.toFloat(), ruler.cy.toFloat())
      canvas.rotate(ruler.normalizedDegrees.toFloat())

      // Ombra morbida sotto il corpo.
      shadowRect.set(-hl - 1.5f * d, -hw - 1f * d + 2f * d, hl + 1.5f * d, hw + 3.5f * d)
      shadowPaint.color = if (darkPaper) Color.argb(95, 0, 0, 0) else Color.argb(38, 15, 23, 42)
      canvas.drawRoundRect(shadowRect, corner + d, corner + d, shadowPaint)

      // Corpo traslucido stile vetro satinato.
      bodyRect.set(-hl, -hw, hl, hw)
      bodyPaint.color = when {
        darkPaper && dragging -> Color.argb(218, 44, 48, 58)
        darkPaper -> Color.argb(198, 36, 40, 48)
        dragging -> Color.argb(226, 250, 252, 255)
        else -> Color.argb(210, 246, 248, 252)
      }
      canvas.drawRoundRect(bodyRect, corner, corner, bodyPaint)

      // Bordo sottile ad alto contrasto.
      borderPaint.strokeWidth = 1.25f * d
      borderPaint.color = if (ruler.snapped) {
        (accent and 0x00ffffff) or (if (darkPaper) 0xCC000000.toInt() else 0xB8000000.toInt())
      } else {
        if (darkPaper) Color.argb(150, 255, 255, 255) else Color.argb(110, 30, 41, 59)
      }
      canvas.drawRoundRect(bodyRect, corner, corner, borderPaint)

      // Linea mediana guida discretissima.
      tickPaint.strokeWidth = 0.8f * d
      tickPaint.color = if (darkPaper) Color.argb(36, 255, 255, 255) else Color.argb(32, 15, 23, 42)
      val innerSpan = (hl - corner).coerceAtLeast(0f)
      if (innerSpan > 0f) {
        canvas.drawLine(-innerSpan, 0f, innerSpan, 0f, tickPaint)
      }

      // Tacche graduate su entrambi i bordi lunghi (ogni 5 dp, medie ogni 25 dp, maggiori ogni 50 dp).
      val step = 5f * d
      val maxTickX = (hl - corner - 2f * d).coerceAtLeast(0f)
      val count = (maxTickX / step).toInt()
      val minorLen = (5.5f * d).coerceAtMost(hw * 0.25f)
      val midLen = (9.5f * d).coerceAtMost(hw * 0.40f)
      val majorLen = (13.5f * d).coerceAtMost(hw * 0.54f)
      val tickAlpha = if (darkPaper) 170 else 150
      val tickRgb = if (darkPaper) 0x00FFFFFF else 0x001E293B
      for (i in -count..count) {
        val x = i * step
        val absI = if (i < 0) -i else i
        val isMajor = absI % 10 == 0
        val isMid = !isMajor && absI % 5 == 0
        val len = when {
          isMajor -> majorLen
          isMid -> midLen
          else -> minorLen
        }
        tickPaint.strokeWidth = (if (isMajor) 1.35f else 0.9f) * d
        tickPaint.color = tickRgb or ((if (isMajor) tickAlpha else (tickAlpha * 0.68f).toInt()) shl 24)
        // Bordo superiore (-hw)
        canvas.drawLine(x, -hw + 0.5f * d, x, -hw + len, tickPaint)
        // Bordo inferiore (+hw)
        canvas.drawLine(x, hw - 0.5f * d, x, hw - len, tickPaint)
      }

      // Evidenziazione del bordo agganciato mentre la punta sta tracciando una linea dritta.
      if (activeEdgeSide != 0) {
        val edgeY = if (activeEdgeSide > 0) hw else -hw
        edgeGlowPaint.color = (accent and 0x00ffffff) or 0xEE000000.toInt()
        edgeGlowPaint.strokeWidth = 2.6f * d
        canvas.drawLine(-innerSpan, edgeY, innerSpan, edgeY, edgeGlowPaint)
      }

      // Maniglie di rotazione circolari agli estremi (per ruotare anche con un solo dito o stilo).
      val handleOffset = (hl - handleInsetPx(d).toFloat()).coerceAtLeast(hw)
      val glyphRadius = (10f * d).coerceAtMost(hw * 0.42f)
      if (handleOffset > glyphRadius * 3f) {
        drawRotateHandle(canvas, -handleOffset, glyphRadius, d, darkPaper, accent)
        drawRotateHandle(canvas, handleOffset, glyphRadius, d, darkPaper, accent)
      }

      // Distintivo angolo al centro, contro-ruotato così è sempre perfettamente leggibile dritto (zero allocazioni a riposo).
      canvas.rotate(-ruler.normalizedDegrees.toFloat())
      val degLabel = DEGREE_LABELS[ruler.displayDegrees.coerceIn(0, 179)]
      val label = if (segmentLengthUnits != null && segmentLengthUnits > 0) "$degLabel · $segmentLengthUnits u" else degLabel
      textPaint.textSize = 12.5f * d
      val textW = textPaint.measureText(label)
      val padX = 10f * d
      val pillHalfW = maxOf(textW * 0.5f + padX, 22f * d)
      val pillHalfH = 12.5f * d
      pillRect.set(-pillHalfW, -pillHalfH, pillHalfW, pillHalfH)
      pillFill.color = if (ruler.snapped) {
        accent or 0xFF000000.toInt()
      } else {
        if (darkPaper) Color.argb(235, 28, 32, 40) else Color.argb(242, 255, 255, 255)
      }
      pillStroke.strokeWidth = 1.1f * d
      pillStroke.color = if (ruler.snapped) {
        Color.argb(180, 255, 255, 255)
      } else {
        if (darkPaper) Color.argb(120, 255, 255, 255) else Color.argb(90, 30, 41, 59)
      }
      canvas.drawRoundRect(pillRect, pillHalfH, pillHalfH, pillFill)
      canvas.drawRoundRect(pillRect, pillHalfH, pillHalfH, pillStroke)
      textPaint.color = if (ruler.snapped) {
        if (isLightColor(accent)) Color.BLACK else Color.WHITE
      } else {
        if (darkPaper) Color.WHITE else Color.rgb(15, 23, 42)
      }
      val baseline = -(textPaint.descent() + textPaint.ascent()) * 0.5f
      canvas.drawText(label, 0f, baseline, textPaint)
    } finally {
      canvas.restoreToCount(saved)
    }
  }

  private fun drawRotateHandle(
    canvas: Canvas,
    cx: Float,
    radius: Float,
    d: Float,
    darkPaper: Boolean,
    accent: Int,
  ) {
    handleFill.color = if (darkPaper) Color.argb(165, 24, 28, 36) else Color.argb(215, 255, 255, 255)
    handleStroke.strokeWidth = 1.25f * d
    handleStroke.color = (accent and 0x00ffffff) or (if (darkPaper) 0xD0000000.toInt() else 0xB8000000.toInt())
    canvas.drawCircle(cx, 0f, radius, handleFill)
    canvas.drawCircle(cx, 0f, radius, handleStroke)
    val arcR = radius * 0.54f
    arcRect.set(cx - arcR, -arcR, cx + arcR, arcR)
    handleStroke.strokeWidth = 1.35f * d
    canvas.drawArc(arcRect, -55f, 110f, false, handleStroke)
    canvas.drawArc(arcRect, 125f, 110f, false, handleStroke)
  }

  private fun isLightColor(argb: Int): Boolean {
    val r = Color.red(argb)
    val g = Color.green(argb)
    val b = Color.blue(argb)
    return (0.299 * r + 0.587 * g + 0.114 * b) > 170.0
  }

  companion object {
    private val DEGREE_LABELS = Array(180) { "$it°" }
    fun handleInsetPx(density: Float): Double = 32.0 * density.coerceAtLeast(0.5f)
    fun handleRadiusPx(density: Float): Double = 24.0 * density.coerceAtLeast(0.5f)
    fun outerSnapMarginPx(density: Float): Double = 20.0 * density.coerceAtLeast(0.5f)
    fun innerSnapTolerancePx(density: Float): Double = 10.0 * density.coerceAtLeast(0.5f)
  }
}
