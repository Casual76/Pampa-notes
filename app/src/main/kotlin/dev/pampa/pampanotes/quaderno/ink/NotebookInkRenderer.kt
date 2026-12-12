package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.brush.InputToolType
import androidx.ink.brush.StockBrushes
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import dev.antigravity.fluidengine.ink.FluidInk
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.PI

internal enum class InkLayer { ALL, BEHIND_TEXT, TAPE }

class NotebookInkRenderer internal constructor(private val index: InkIndex, private val cachePaths: Boolean) {
  constructor() : this(InkIndex(), true)
  private val clip = Rect()
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private var paths = InkPaths()
  private var tapeShape = TapeShape()
  internal val tapeBuilds get() = tapeShape.builds
  private val tapeLook = TapeLook()
  private var scratch = Path()
  private val cache = HashMap<InkWindow, Geometry>()
  private var cachedPoints = 0
  private var frame = 0L
  private var nativeRenderer: CanvasStrokeRenderer? = null
  private var nativeUnavailable = false
  private val marker by lazy { StockBrushes.marker() }
  private val pressurePen by lazy { StockBrushes.pressurePen() }

  fun draw(canvas: Canvas, strokes: List<PenStroke>, toScreen: Matrix, dark: Boolean) {
    drawLayer(canvas, strokes, toScreen, dark, InkLayer.ALL)
  }

  /**
   * Editor pages must provide a new list for any addition, removal, replacement or reorder.
   * [uncovered] tells how far each tape is uncovered, from 0 to 1: its wash goes under the ink.
   */
  internal fun drawSnapshot(
    canvas: Canvas, strokes: List<PenStroke>, toScreen: Matrix, dark: Boolean, deferTape: Boolean = false,
    uncovered: ((String) -> Float)? = null,
  ) {
    drawLayer(canvas, strokes, toScreen, dark, if (deferTape) InkLayer.BEHIND_TEXT else InkLayer.ALL,
      snapshot = true, uncovered = uncovered)
  }

  internal fun drawLayer(
    canvas: Canvas, strokes: List<PenStroke>, toScreen: Matrix, dark: Boolean,
    layer: InkLayer, snapshot: Boolean = false, uncovered: ((String) -> Float)? = null,
  ) {
    onSheet(canvas, toScreen) {
      frame++
      val drawStroke = { stroke: PenStroke, window: InkWindow ->
        val tape = stroke.brush == Brush.TAPE
        if (layer == InkLayer.ALL || (layer == InkLayer.TAPE) == tape) {
          val geometry = if (cachePaths) cache[window] ?: admit(window) else null
          geometry?.lastFrame = frame
          render(canvas, stroke, window.runs, toScreen, dark, geometry, uncovered?.invoke(stroke.id) ?: 0f)
        } else if (cachePaths && tape) {
          cache[window]?.lastFrame = frame
        }
      }
      val wash = if (uncovered == null || layer == InkLayer.TAPE) null else { stroke: PenStroke, window: InkWindow ->
        val reveal = uncovered(stroke.id)
        if (reveal > 0f) {
          val geometry = if (cachePaths) cache[window] ?: admit(window) else null
          geometry?.lastFrame = frame
          tapeLook.drawUnder(canvas, tapePath(stroke, geometry), displayColor(stroke, dark), reveal)
        }
      }
      if (snapshot) index.visitSnapshot(strokes, clip, wash, drawStroke)
      else index.visit(strokes, clip, wash, drawStroke)
      cache.entries.removeAll {
        val expired = it.value.lastFrame != frame
        if (expired) cachedPoints -= it.key.pointCount
        expired
      }
    }
  }

  /**
   * Complete the screen pass after Android has drawn the editable text child. [unit] is one dp
   * in sheet units, the weight of the soft outline of an uncovered tape.
   */
  internal fun foreground(
    canvas: Canvas, toScreen: Matrix, dark: Boolean, uncovered: ((String) -> Float)? = null, unit: Float = 0f,
  ) {
    onSheet(canvas, toScreen) {
      index.visitTapes { stroke, window ->
        val geometry = if (cachePaths) cache[window] ?: admit(window) else null
        geometry?.lastFrame = frame
        render(canvas, stroke, window.runs, toScreen, dark, geometry, uncovered?.invoke(stroke.id) ?: 0f, unit)
      }
    }
  }

  // The strip under the pen keeps its shape and pattern until its points change: the sheet
  // draws it at every frame, and SheetTouch hands over the same stroke until a new sample.
  private var liveTape: PenStroke? = null
  private var liveGeometry = Geometry()

  fun drawLive(canvas: Canvas, stroke: PenStroke, toScreen: Matrix, dark: Boolean) {
    onSheet(canvas, toScreen) {
      val geometry = if (stroke.brush != Brush.TAPE) null else {
        if (liveTape !== stroke) {
          liveTape = stroke
          liveGeometry = Geometry()
        }
        liveGeometry
      }
      render(canvas, stroke, listOf(0 until stroke.points.size), toScreen, dark, geometry)
    }
  }

  fun clear() {
    index.clear()
    cache.clear()
    cachedPoints = 0
    nativeRenderer = null
    paths = InkPaths()
    tapeShape = TapeShape()
    liveTape = null
    liveGeometry = Geometry()
    scratch = Path()
  }

  private inline fun onSheet(canvas: Canvas, toScreen: Matrix, block: () -> Unit) {
    val saved = canvas.save()
    try {
      canvas.concat(toScreen)
      if (canvas.getClipBounds(clip)) block()
    } finally {
      canvas.restoreToCount(saved)
    }
  }

  private class Geometry {
    var lastFrame = 0L
    var path: Path? = null
    var native: Stroke? = null
    var nativeColor = 0
    var rejected = false
    var pattern: TapePatternCache? = null
  }

  private fun admit(window: InkWindow): Geometry? {
    if (cache.size >= MAX_SHAPES || cachedPoints + window.pointCount > MAX_POINTS) return null
    cachedPoints += window.pointCount
    return Geometry().also { cache[window] = it }
  }

  private fun render(
    canvas: Canvas,
    stroke: PenStroke,
    runs: List<IntRange>,
    toScreen: Matrix,
    dark: Boolean,
    geometry: Geometry?,
    reveal: Float = 0f,
    unit: Float = 0f,
  ) {
    val color = displayColor(stroke, dark)
    if (stroke.brush == Brush.TAPE) {
      val pattern = geometry?.let { it.pattern ?: TapePatternCache().also { cache -> it.pattern = cache } }
      tapeLook.draw(canvas, stroke, tapePath(stroke, geometry), color, reveal, unit, pattern)
      return
    }
    if (color ushr 24 == 0) return
    if (canvas.isHardwareAccelerated && !nativeUnavailable && geometry?.rejected != true &&
      stroke.points.size in 2..512 && (stroke.brush == Brush.MONOLINE || stroke.brush == Brush.BRUSH) &&
      drawNative(canvas, stroke, toScreen, color, geometry)) return
    val path = geometry?.path ?: (if (geometry == null) scratch else Path()).also {
      paths.build(stroke, runs, it)
      geometry?.path = it
    }
    paint.color = color
    canvas.drawPath(path, paint)
  }

  // A tape's outline depends on the whole strip, so a cached window keeps the whole shape.
  private fun tapePath(stroke: PenStroke, geometry: Geometry?): Path =
    geometry?.path ?: (if (geometry == null) scratch else Path()).also {
      tapeShape.build(stroke, it)
      geometry?.path = it
    }

  private fun displayColor(stroke: PenStroke, dark: Boolean): Int {
    val rgb = stroke.color and 0xffffff
    val original = stroke.color ushr 24
    val alpha = when (stroke.brush) {
      Brush.TAPE -> 255
      Brush.HIGHLIGHTER -> if (original == 255) 96 else original
      Brush.PENCIL -> (original * 0.76f).toInt()
      else -> original
    }
    val swap = dark && stroke.brush != Brush.TAPE && (rgb == 0 || rgb == 0xffffff)
    return (alpha shl 24) or (if (swap) rgb xor 0xffffff else rgb)
  }

  private fun drawNative(
    canvas: Canvas,
    stroke: PenStroke,
    toScreen: Matrix,
    color: Int,
    geometry: Geometry?,
  ): Boolean {
    try {
      if (!FluidInk.nativeAvailable) {
        nativeUnavailable = true
        return false
      }
      val renderer = nativeRenderer ?: CanvasStrokeRenderer.create().also { nativeRenderer = it }
      val native = geometry?.takeIf { it.nativeColor == color }?.native ?: nativeStroke(stroke, color)
      if (native == null) {
        geometry?.rejected = true
        return false
      }
      geometry?.native = native
      geometry?.nativeColor = color
      val saved = canvas.save()
      try {
        renderer.draw(canvas, native, toScreen)
      } finally {
        canvas.restoreToCount(saved)
      }
      return true
    } catch (_: LinkageError) {
      nativeUnavailable = true
    } catch (_: RuntimeException) {
      geometry?.rejected = true
    }
    return false
  }

  private fun nativeStroke(stroke: PenStroke, color: Int): Stroke? {
    val p = stroke.points
    val batch = MutableStrokeInputBatch()
    var moved = false
    for (i in 0 until p.size) {
      if (i > 0) {
        if (p.timeMs(i) - p.timeMs(i - 1) > 1000) return null
        if (p.x(i) != p.x(i - 1) || p.y(i) != p.y(i - 1)) moved = true
      }
      batch.add(
        InputToolType.STYLUS, p.x(i), p.y(i), p.timeMs(i).toLong(),
        pressure = p.pressure(i) ?: StrokeInput.NO_PRESSURE,
        tiltRadians = p.tilt(i)?.coerceAtMost((PI / 2).toFloat()) ?: StrokeInput.NO_TILT,
        orientationRadians = p.orientation(i)?.mod((2 * PI).toFloat()) ?: StrokeInput.NO_ORIENTATION,
      )
    }
    if (!moved) return null
    val family = if (stroke.brush == Brush.MONOLINE) marker else pressurePen
    val epsilon = minOf(stroke.width * 0.1f, 0.05f)
    return Stroke(InkBrush.createWithColorIntArgb(family, color, stroke.width, epsilon), batch)
  }

  private companion object {
    const val MAX_SHAPES = 1024
    const val MAX_POINTS = 65_536
  }
}
