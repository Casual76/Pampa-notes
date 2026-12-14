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

/**
 * N1 · Una selezione che si sta muovendo: i tratti [ids] non si disegnano al loro posto ma come [strokes], ciascuno nel
 * proprio piano (velatura del nastro, evidenziatore sotto l'inchiostro, penna, nastro sopra il testo: L9). Con [matrix]
 * sono gli stessi tratti della pagina e la stessa geometria in cache, solo spostata, scalata, allungata o ruotata (M5).
 */
internal class Lifted(val ids: Set<String>, val strokes: List<PenStroke>, val matrix: Matrix?)

class NotebookInkRenderer internal constructor(private val index: InkIndex, private val cachePaths: Boolean) {
  constructor() : this(InkIndex(), true)
  private val clip = Rect()
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
  private val holeEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeJoin = Paint.Join.ROUND
    strokeCap = Paint.Cap.ROUND
    xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
  }
  private var paths = InkPaths()
  private var tapeShape = TapeShape()
  internal val tapeBuilds get() = tapeShape.builds
  private val tapeLook = TapeLook()
  private var scratch = Path()
  private val cache = HashMap<InkWindow, Geometry>()
  /**
   * Geometrie tenute per identità del tratto: pezzi della gomma (D41), tratti finiti e nastri coprenti dello strato
   * bagnato (D40). Il nastro sotto la penna ha la sua ([liveTape]): non è mai un pezzo né sullo strato.
   */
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
   * Editor pages must provide a new list for any addition, removal, replacement or reorder.
   * [uncovered] tells how far each tape is uncovered, from 0 to 1: its wash goes under the ink. [skip] names strokes
   * that another layer is showing (D40: the low-latency layer), [pieces] what stands in for a stroke while the eraser
   * is passing (D41): the snapshot, its index and its cached geometry stay those of the page, and the pieces of a tape
   * take its uncovered fraction.
   */
  internal fun drawSnapshot(
    canvas: Canvas, strokes: List<PenStroke>, toScreen: Matrix, dark: Boolean, deferTape: Boolean = false,
    uncovered: ((String) -> Float)? = null, skip: Set<String> = emptySet(),
    pieces: ((PenStroke) -> List<PenStroke>?)? = null, lifted: Lifted? = null,
  ) {
    drawLayer(canvas, strokes, toScreen, dark, if (deferTape) InkLayer.BEHIND_TEXT else InkLayer.ALL,
      snapshot = true, uncovered = uncovered, skip = skip, pieces = pieces, lifted = lifted)
  }

  internal fun drawLayer(
    canvas: Canvas, strokes: List<PenStroke>, toScreen: Matrix, dark: Boolean,
    layer: InkLayer, snapshot: Boolean = false, uncovered: ((String) -> Float)? = null,
    skip: Set<String> = emptySet(), pieces: ((PenStroke) -> List<PenStroke>?)? = null, lifted: Lifted? = null,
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
          val reveal = uncovered?.invoke(stroke.id) ?: 0f
          val replaced = pieces?.invoke(stroke)
          when {
            replaced != null -> replaced.forEach { renderKept(canvas, it, toScreen, dark, reveal, 0f) }
            stroke.id in skip || lifted?.ids?.contains(stroke.id) == true -> Unit
            else -> render(canvas, stroke, window.runs, toScreen, dark, geometry, reveal)
          }
        } else if (cachePaths && tape) {
          cache[window]?.lastFrame = frame
        }
      }
      val wash = if (uncovered == null || layer == InkLayer.TAPE) null else { stroke: PenStroke, window: InkWindow ->
        val reveal = uncovered(stroke.id)
        if (reveal > 0f && lifted?.ids?.contains(stroke.id) != true) {
          val replaced = pieces?.invoke(stroke)
          if (replaced != null) replaced.forEach {
            tapeLook.drawUnder(canvas, tapePath(it, keptGeometry(it)), displayColor(it, dark), reveal)
          } else {
            val geometry = if (cachePaths) cache[window] ?: admit(window) else null
            geometry?.lastFrame = frame
            tapeLook.drawUnder(canvas, tapePath(stroke, geometry), displayColor(stroke, dark), reveal)
          }
        }
      }
      if (snapshot) index.prepareSnapshot(strokes, clip) else index.prepare(strokes, clip)
      // L9 · Ogni tratto sollevato resta nel proprio piano: velature, evidenziatori, penne, nastri.
      if (wash != null) {
        index.visitTapes(wash)
        if (lifted != null) for (stroke in lifted.strokes) if (stroke.brush == Brush.TAPE) {
          val reveal = uncovered?.invoke(stroke.id) ?: 0f
          if (reveal > 0f) drawLiftedWash(canvas, stroke, lifted.matrix, dark, reveal)
        }
      }
      if (layer != InkLayer.TAPE) {
        index.visitMarkers(drawStroke)
        if (lifted != null) for (stroke in lifted.strokes) if (stroke.brush == Brush.HIGHLIGHTER) {
          drawLifted(canvas, stroke, lifted.matrix, toScreen, dark, 0f, 0f)
        }
        index.visitPens(drawStroke)
        if (lifted != null) for (stroke in lifted.strokes) if (stroke.brush != Brush.HIGHLIGHTER && stroke.brush != Brush.TAPE) {
          drawLifted(canvas, stroke, lifted.matrix, toScreen, dark, 0f, 0f)
        }
      }
      index.visitTapes(drawStroke)
      if (lifted != null) for (stroke in lifted.strokes) if (stroke.brush == Brush.TAPE) {
        if (layer == InkLayer.ALL || layer == InkLayer.TAPE) {
          drawLifted(canvas, stroke, lifted.matrix, toScreen, dark, uncovered?.invoke(stroke.id) ?: 0f, 0f)
        } else if (cachePaths && lifted.matrix != null) {
          cache[index.fullWindow(stroke)]?.lastFrame = frame
        }
      }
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
    pieces: ((PenStroke) -> List<PenStroke>?)? = null, lifted: Lifted? = null,
  ) {
    onSheet(canvas, toScreen) {
      index.visitTapes { stroke, window ->
        if (lifted?.ids?.contains(stroke.id) == true) return@visitTapes
        val geometry = if (cachePaths) cache[window] ?: admit(window) else null
        geometry?.lastFrame = frame
        val reveal = uncovered?.invoke(stroke.id) ?: 0f
        val replaced = pieces?.invoke(stroke)
        if (replaced != null) replaced.forEach { renderKept(canvas, it, toScreen, dark, reveal, unit) }
        else render(canvas, stroke, window.runs, toScreen, dark, geometry, reveal, unit)
      }
      if (lifted != null) for (stroke in lifted.strokes) if (stroke.brush == Brush.TAPE) {
        drawLifted(canvas, stroke, lifted.matrix, toScreen, dark, uncovered?.invoke(stroke.id) ?: 0f, unit)
      }
    }
  }

  private val liftedScreen = Matrix()

  /** N1 · Un tratto di una selezione in movimento, sul foglio già trasformato da [onSheet]. */
  private fun drawLifted(
    canvas: Canvas, stroke: PenStroke, matrix: Matrix?, toScreen: Matrix, dark: Boolean, reveal: Float, unit: Float,
  ) {
    if (matrix == null) {
      renderKept(canvas, stroke, toScreen, dark, reveal, unit)
      return
    }
    val window = index.fullWindow(stroke)
    val geometry = if (cachePaths) cache[window] ?: admit(window) else null
    geometry?.lastFrame = frame
    liftedScreen.set(toScreen)
    liftedScreen.preConcat(matrix)
    val saved = canvas.save()
    try {
      canvas.concat(matrix)
      render(canvas, stroke, window.runs, liftedScreen, dark, geometry, reveal, unit)
    } finally {
      canvas.restoreToCount(saved)
    }
  }

  private fun drawLiftedWash(canvas: Canvas, stroke: PenStroke, matrix: Matrix?, dark: Boolean, reveal: Float) {
    val geometry = if (matrix == null) keptGeometry(stroke)
      else if (cachePaths) {
        val window = index.fullWindow(stroke)
        cache[window] ?: admit(window)
      } else null
    geometry?.lastFrame = frame
    val saved = canvas.save()
    try {
      if (matrix != null) canvas.concat(matrix)
      tapeLook.drawUnder(canvas, tapePath(stroke, geometry), displayColor(stroke, dark), reveal)
    } finally {
      canvas.restoreToCount(saved)
    }
  }

  /**
   * D40 · Toglie dallo strato bagnato un nastro coprente, con la stessa sagoma di [TapeShape] che il foglio disegna e il
   * suo bordo: sotto si vede il nastro del foglio, e nient'altro dello strato.
   */
  internal fun cover(canvas: Canvas, stroke: PenStroke, toScreen: Matrix) {
    onSheet(canvas, toScreen) {
      val shape = tapePath(stroke, keptGeometry(stroke))
      canvas.drawPath(shape, hole)
      holeEdge.strokeWidth = (stroke.width * TapeLook.COVERED_EDGE).coerceIn(TapeLook.MIN_EDGE, TapeLook.MAX_EDGE)
      canvas.drawPath(shape, holeEdge)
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
      render(canvas, stroke, listOf(0 until stroke.points.size), toScreen, dark, geometry, live = true)
    }
  }

  /** D40 · Solo i tratti [runs] di un tratto in corso (mai un nastro): quelli che toccano l'area da ridisegnare. */
  internal fun drawLive(canvas: Canvas, stroke: PenStroke, toScreen: Matrix, dark: Boolean, runs: List<IntRange>) {
    if (runs.isEmpty()) return
    onSheet(canvas, toScreen) { render(canvas, stroke, runs, toScreen, dark, null) }
  }

  /** Un tratto ridisegnato spesso, con la geometria tenuta per identità finché [forgetKept] non la lascia andare. */
  internal fun drawKept(canvas: Canvas, stroke: PenStroke, toScreen: Matrix, dark: Boolean) {
    onSheet(canvas, toScreen) { renderKept(canvas, stroke, toScreen, dark, 0f, 0f) }
  }

  internal fun forgetKept(stroke: PenStroke? = null) {
    if (stroke == null) kept.clear() else kept.remove(stroke)
  }

  private fun keptGeometry(stroke: PenStroke): Geometry =
    kept.getOrPut(stroke) { Geometry() }.also { it.lastFrame = frame }

  private fun renderKept(canvas: Canvas, stroke: PenStroke, toScreen: Matrix, dark: Boolean, reveal: Float, unit: Float) {
    render(canvas, stroke, listOf(0 until stroke.points.size), toScreen, dark, keptGeometry(stroke), reveal, unit)
  }

  fun clear() {
    index.clear()
    cache.clear()
    kept.clear()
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
    live: Boolean = false,
  ) {
    val color = displayColor(stroke, dark)
    if (stroke.brush == Brush.TAPE) {
      val pattern = if (live) null else geometry?.let { it.pattern ?: TapePatternCache().also { cache -> it.pattern = cache } }
      tapeLook.draw(canvas, stroke, tapePath(stroke, geometry, live), color, reveal, unit, pattern)
      return
    }
    if (color ushr 24 == 0) return
    if (canvas.isHardwareAccelerated && !nativeUnavailable && geometry?.rejected != true &&
      stroke.points.size in 2..NATIVE_POINTS && (stroke.brush == Brush.MONOLINE || stroke.brush == Brush.BRUSH) &&
      drawNative(canvas, stroke, toScreen, color, geometry)) return
    val path = geometry?.path ?: (if (geometry == null) scratch else Path()).also {
      geometryBuilds++
      paths.build(stroke, runs, it)
      geometry?.path = it
    }
    paint.color = color
    canvas.drawPath(path, paint)
  }

  // A tape's outline depends on the whole strip, so a cached window keeps the whole shape.
  private fun tapePath(stroke: PenStroke, geometry: Geometry?, live: Boolean = false): Path =
    geometry?.path ?: (if (geometry == null) scratch else Path()).also {
      tapeShape.build(stroke, it, live)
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
