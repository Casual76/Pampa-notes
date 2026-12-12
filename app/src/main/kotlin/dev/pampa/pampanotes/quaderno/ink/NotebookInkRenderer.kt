package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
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
import java.util.IdentityHashMap
import kotlin.math.PI

internal enum class InkLayer { ALL, BEHIND_TEXT, TAPE }

class NotebookInkRenderer internal constructor(private val index: InkIndex, private val cachePaths: Boolean) {
  constructor() : this(InkIndex(), true)
  private val clip = Rect()
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
  private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
  private var paths = InkPaths()
  private var scratch = Path()
  private val cache = HashMap<InkWindow, Geometry>()
  /** Geometrie tenute per identità del tratto: pezzi della gomma (D41), tratti finiti e nastri dello strato (D40). */
  private val kept = IdentityHashMap<PenStroke, Geometry>()
  private var cachedPoints = 0
  private var frame = 0L
  private var nativeRenderer: CanvasStrokeRenderer? = null
  private var nativeUnavailable = false
  /** Quante geometrie (Path o tratti nativi) sono state costruite: per le prove della cache. */
  internal var geometryBuilds = 0
    private set
  private val marker by lazy { StockBrushes.marker() }
  private val pressurePen by lazy { StockBrushes.pressurePen() }

  fun draw(canvas: Canvas, strokes: List<PenStroke>, toScreen: Matrix, dark: Boolean) {
    drawLayer(canvas, strokes, toScreen, dark, InkLayer.ALL)
  }

  /**
   * Editor pages must provide a new list for any addition, removal, replacement or reorder. [skip] names strokes that
   * another layer is showing (D40: the low-latency layer), [pieces] what stands in for a stroke while the eraser is
   * passing (D41): the snapshot, its index and its cached geometry stay those of the page.
   */
  internal fun drawSnapshot(
    canvas: Canvas, strokes: List<PenStroke>, toScreen: Matrix, dark: Boolean, deferTape: Boolean = false,
    skip: Set<String> = emptySet(), pieces: ((PenStroke) -> List<PenStroke>?)? = null,
  ) {
    drawLayer(canvas, strokes, toScreen, dark, if (deferTape) InkLayer.BEHIND_TEXT else InkLayer.ALL, snapshot = true,
      skip = skip, pieces = pieces)
  }

  internal fun drawLayer(
    canvas: Canvas, strokes: List<PenStroke>, toScreen: Matrix, dark: Boolean,
    layer: InkLayer, snapshot: Boolean = false,
    skip: Set<String> = emptySet(), pieces: ((PenStroke) -> List<PenStroke>?)? = null,
  ) {
    onSheet(canvas, toScreen) {
      // I pezzi della gomma che l'ultimo fotogramma non ha usato non servono più.
      if (kept.isNotEmpty()) kept.entries.removeAll { it.value.lastFrame != frame }
      frame++
      val drawStroke = { stroke: PenStroke, window: InkWindow ->
        val tape = stroke.brush == Brush.TAPE
        if (layer == InkLayer.ALL || (layer == InkLayer.TAPE) == tape) {
          val geometry = if (cachePaths) cache[window] ?: admit(window) else null
          geometry?.lastFrame = frame
          val replaced = pieces?.invoke(stroke)
          when {
            replaced != null -> replaced.forEach { renderKept(canvas, it, toScreen, dark, 0f) }
            stroke.id in skip -> Unit
            else -> render(canvas, stroke, window.runs, toScreen, dark, geometry)
          }
        } else if (cachePaths && tape) {
          cache[window]?.lastFrame = frame
        }
      }
      if (snapshot) index.visitSnapshot(strokes, clip, drawStroke)
      else index.visit(strokes, clip, drawStroke)
      cache.entries.removeAll {
        val expired = it.value.lastFrame != frame
        if (expired) cachedPoints -= it.key.pointCount
        expired
      }
    }
  }

  /** Complete the screen pass after Android has drawn the editable text child. */
  internal fun foreground(
    canvas: Canvas, toScreen: Matrix, dark: Boolean, revealed: Set<String> = emptySet(), outline: Float = 0f,
    pieces: ((PenStroke) -> List<PenStroke>?)? = null,
  ) {
    onSheet(canvas, toScreen) {
      index.visitTapes { stroke, window ->
        val geometry = if (cachePaths) cache[window] ?: admit(window) else null
        geometry?.lastFrame = frame
        val replaced = pieces?.invoke(stroke)
        if (replaced != null) replaced.forEach { renderKept(canvas, it, toScreen, dark, if (stroke.id in revealed) outline else 0f) }
        else render(canvas, stroke, window.runs, toScreen, dark, geometry, if (stroke.id in revealed) outline else 0f)
      }
    }
  }

  /** D40 · Toglie dallo strato bagnato la sagoma di un nastro coprente: sotto si vede il nastro del foglio. */
  internal fun cover(canvas: Canvas, stroke: PenStroke, toScreen: Matrix) {
    onSheet(canvas, toScreen) {
      val geometry = kept.getOrPut(stroke) { Geometry() }
      geometry.lastFrame = frame
      val path = geometry.path ?: Path().also {
        geometryBuilds++
        paths.build(stroke, listOf(0 until stroke.points.size), it)
        geometry.path = it
      }
      canvas.drawPath(path, hole)
    }
  }

  fun drawLive(canvas: Canvas, stroke: PenStroke, toScreen: Matrix, dark: Boolean) {
    onSheet(canvas, toScreen) {
      render(canvas, stroke, listOf(0 until stroke.points.size), toScreen, dark, null)
    }
  }

  /** D40 · Solo i tratti [runs] di un tratto in corso: quelli che toccano l'area da ridisegnare. */
  internal fun drawLive(canvas: Canvas, stroke: PenStroke, toScreen: Matrix, dark: Boolean, runs: List<IntRange>) {
    if (runs.isEmpty()) return
    onSheet(canvas, toScreen) { render(canvas, stroke, runs, toScreen, dark, null) }
  }

  /** Un tratto ridisegnato spesso, con la geometria tenuta per identità finché [forgetKept] non la lascia andare. */
  internal fun drawKept(canvas: Canvas, stroke: PenStroke, toScreen: Matrix, dark: Boolean) {
    onSheet(canvas, toScreen) { renderKept(canvas, stroke, toScreen, dark, 0f) }
  }

  internal fun forgetKept(stroke: PenStroke? = null) {
    if (stroke == null) kept.clear() else kept.remove(stroke)
  }

  private fun renderKept(canvas: Canvas, stroke: PenStroke, toScreen: Matrix, dark: Boolean, outline: Float) {
    val geometry = kept.getOrPut(stroke) { Geometry() }
    geometry.lastFrame = frame
    render(canvas, stroke, listOf(0 until stroke.points.size), toScreen, dark, geometry, outline)
  }

  fun clear() {
    index.clear()
    cache.clear()
    kept.clear()
    cachedPoints = 0
    nativeRenderer = null
    paths = InkPaths()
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
    outline: Float = 0f,
  ) {
    val color = displayColor(stroke, dark)
    if (color ushr 24 == 0) return
    if (canvas.isHardwareAccelerated && !nativeUnavailable && geometry?.rejected != true &&
      stroke.points.size in 2..NATIVE_POINTS && (stroke.brush == Brush.MONOLINE || stroke.brush == Brush.BRUSH) &&
      drawNative(canvas, stroke, toScreen, color, geometry)) return
    val path = geometry?.path ?: (if (geometry == null) scratch else Path()).also {
      geometryBuilds++
      paths.build(stroke, runs, it)
      geometry?.path = it
    }
    if (outline > 0) {
      edge.color = color
      edge.alpha = 128
      edge.strokeWidth = minOf(outline, stroke.width * .2f)
      canvas.drawPath(path, edge)
    } else {
      paint.color = color
      canvas.drawPath(path, paint)
    }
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
      val native = geometry?.takeIf { it.nativeColor == color }?.native ?: nativeStroke(stroke, color).also { geometryBuilds++ }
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
