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
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import dev.antigravity.fluidengine.ink.FluidInk
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import java.util.IdentityHashMap
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor

internal enum class InkLayer { ALL, BEHIND_TEXT, TAPE }

/**
 * N1 · Una selezione che si sta muovendo: i tratti [ids] non si disegnano al loro posto ma come [strokes], ciascuno nel
 * proprio piano (velatura del nastro, evidenziatore sotto l'inchiostro, penna, nastro sopra il testo: L9). Con [matrix]
 * sono gli stessi tratti della pagina e la stessa geometria in cache, solo spostata, scalata, allungata o ruotata (M5).
 */
internal class Lifted(val ids: Set<String>, val strokes: List<PenStroke>, val matrix: Matrix?)

/**
 * A display list can be recorded with a clip larger than the View. Use the same
 * Float transform as pageMatrix, with one extra screen pixel at the edges. A
 * revealed tape can also cast a halo outside the bounds of its recorded path.
 */
internal class InkViewport {
  private val bounds = Rect()
  private var halo = 0

  fun set(left: Float, top: Float, width: Int, height: Int, scale: Float, tapeDensity: Float) {
    bounds.set(
      floor((-1.0 - left) / scale).toInt(), floor((-1.0 - top) / scale).toInt(),
      ceil((width + 1.0 - left) / scale).toInt(), ceil((height + 1.0 - top) / scale).toInt(),
    )
    halo = ceil(tapeDensity * TapeLook.OPEN_EDGE_DP * TapeLook.HALO * .5f / scale).toInt()
  }

  fun restrict(clip: Rect): Boolean {
    if (!clip.intersect(bounds)) return false
    if (halo > 0) clip.inset(-halo, -halo)
    return true
  }
}

class NotebookInkRenderer internal constructor(
  private val index: InkIndex, private val cachePaths: Boolean,
) {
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
  private var pendingTape = Path()
  /** P1 · Cache LRU a budget punti/forme per evitare ricostruzioni Path a 120 Hz su zoom-out 75% e fogli densi (S07). */
  private val cache = LinkedHashMap<InkWindow, Geometry>(256, 0.75f, true)
  /**
   * Geometrie tenute per identità del tratto: pezzi della gomma (D41), tratti finiti e nastri coprenti dello strato
   * bagnato (D40). Il nastro sotto la penna ha la sua ([liveTape]): non è mai un pezzo né sullo strato.
   */
  private val kept = IdentityHashMap<PenStroke, Geometry>()
  private var cachedPoints = 0
  private var frame = 0L
  private var nativeRenderer: CanvasStrokeRenderer? = null
  private var nativeUnavailable = false
  /** H4 · Stato incrementale `InProgressStroke` sul thread bagnato per evitare ri-tassellazione C++ O(N) ad ogni move. */
  private var liveNativeStroke: InProgressStroke? = null
  private var liveNativeId: String? = null
  private var liveNativeGeneration = -1
  private var liveNativeColor = 0
  private var liveNativeBrush: Brush? = null
  private var liveNativeWidth = 0f
  private var liveNativeEnqueuedReal = 0
  private var liveNativeLastTimeMs = 0L
  private var liveNativeLastX = Float.NaN
  private var liveNativeLastY = Float.NaN
  private var liveNativeLastInputTime = -1
  private var liveNativeFirstX = 0f
  private var liveNativeFirstY = 0f
  private var liveNativeRejected = false
  private val liveRealBatch by lazy { MutableStrokeInputBatch() }
  private val livePredBatch by lazy { MutableStrokeInputBatch() }
  private val emptyPredBatch by lazy { MutableStrokeInputBatch() }
  /** Quante geometrie (Path o tratti nativi) sono state costruite: per le prove della cache. */
  internal var geometryBuilds = 0
    private set
  private val marker by lazy { StockBrushes.marker() }

  fun draw(canvas: Canvas, strokes: List<PenStroke>, toScreen: Matrix, dark: Boolean) {
    drawLayer(canvas, strokes, toScreen, dark, InkLayer.ALL)
  }

  /**
   * Editor pages must provide a new list for any addition, removal, replacement or reorder.
   * [uncovered] tells how far each tape is uncovered, from 0 to 1: its wash goes under the ink. [skip] names strokes
   * that another layer is showing (D40: the low-latency layer), [pieces] what stands in for a stroke while the eraser
   * is passing (D41): the snapshot, its index and its cached geometry stay those of the page, and the pieces of a tape
   * take its uncovered fraction. [marker] is the highlighter still under the pen, over the others and under the ink: where
   * it will be when it is lifted.
   */
  internal fun drawSnapshot(
    canvas: Canvas, strokes: List<PenStroke>, toScreen: Matrix, dark: Boolean, deferTape: Boolean = false,
    uncovered: ((String) -> Float)? = null, skip: Set<String> = emptySet(),
    pieces: ((PenStroke) -> List<PenStroke>?)? = null, lifted: Lifted? = null,
    viewport: InkViewport? = null, marker: PenStroke? = null,
  ) {
    drawLayer(canvas, strokes, toScreen, dark, if (deferTape) InkLayer.BEHIND_TEXT else InkLayer.ALL,
      snapshot = true, uncovered = uncovered, skip = skip, pieces = pieces, lifted = lifted, viewport = viewport, live = marker)
  }

  internal fun drawLayer(
    canvas: Canvas, strokes: List<PenStroke>, toScreen: Matrix, dark: Boolean,
    layer: InkLayer, snapshot: Boolean = false, uncovered: ((String) -> Float)? = null,
    skip: Set<String> = emptySet(), pieces: ((PenStroke) -> List<PenStroke>?)? = null, lifted: Lifted? = null,
    viewport: InkViewport? = null, live: PenStroke? = null,
  ) {
    val observer = index.stats
    onSheet(canvas, toScreen) {
      // I pezzi della gomma che l'ultimo fotogramma non ha usato non servono più.
      if (kept.isNotEmpty()) kept.entries.removeAll { it.value.lastFrame != frame }
      frame++
      val drawStroke = { stroke: PenStroke, window: InkWindow ->
        val tape = stroke.brush == Brush.TAPE
        if (layer == InkLayer.ALL || (layer == InkLayer.TAPE) == tape) {
          val geometry = if (cachePaths) cached(window, observer) else null
          geometry?.lastFrame = frame
          val reveal = if (tape) uncovered?.invoke(stroke.id) ?: 0f else 0f
          val replaced = pieces?.invoke(stroke)
          when {
            replaced != null -> replaced.forEach { renderKept(canvas, it, toScreen, dark, reveal, 0f, observer) }
            stroke.id in skip || lifted?.ids?.contains(stroke.id) == true -> Unit
            else -> render(canvas, stroke, window.runs, toScreen, dark, geometry, observer, reveal)
          }
        } else if (cachePaths && tape) {
          cached(window, observer, create = false)?.lastFrame = frame
        }
      }
      val wash = if (uncovered == null || layer == InkLayer.TAPE) null else { stroke: PenStroke, window: InkWindow ->
        val reveal = uncovered(stroke.id)
        if (reveal > 0f && lifted?.ids?.contains(stroke.id) != true) {
          val replaced = pieces?.invoke(stroke)
          if (replaced != null) replaced.forEach {
            drawWash(canvas, it, keptGeometry(it), dark, reveal, observer)
          } else {
            val geometry = if (cachePaths) cached(window, observer) else null
            geometry?.lastFrame = frame
            drawWash(canvas, stroke, geometry, dark, reveal, observer)
          }
        }
      }
      if (viewport != null && !viewport.restrict(clip)) {
        index.resetLayers()
        return@onSheet
      }
      if (snapshot) index.prepareSnapshot(strokes, clip, observer) else index.prepare(strokes, clip, observer)
      // L9 · Ogni tratto sollevato resta nel proprio piano: velature, evidenziatori, penne, nastri.
      if (wash != null) {
        index.visitTapeShapes(wash)
        if (lifted != null) for (stroke in lifted.strokes) if (stroke.brush == Brush.TAPE) {
          val reveal = uncovered?.invoke(stroke.id) ?: 0f
          if (reveal > 0f) drawLiftedWash(canvas, stroke, lifted.matrix, dark, reveal, observer)
        }
      }
      if (layer != InkLayer.TAPE) {
        index.visitMarkers(drawStroke)
        if (lifted != null) for (stroke in lifted.strokes) if (stroke.brush == Brush.HIGHLIGHTER) {
          drawLifted(canvas, stroke, lifted.matrix, toScreen, dark, 0f, 0f, observer)
        }
        if (live != null) render(canvas, live, listOf(0 until live.points.size), toScreen, dark, null, observer)
        index.visitPens(drawStroke)
        if (lifted != null) for (stroke in lifted.strokes) if (stroke.brush != Brush.HIGHLIGHTER && stroke.brush != Brush.TAPE) {
          drawLifted(canvas, stroke, lifted.matrix, toScreen, dark, 0f, 0f, observer)
        }
      }
      index.visitTapeShapes(drawStroke)
      if (lifted != null) for (stroke in lifted.strokes) if (stroke.brush == Brush.TAPE) {
        if (layer == InkLayer.ALL || layer == InkLayer.TAPE) {
          drawLifted(canvas, stroke, lifted.matrix, toScreen, dark, uncovered?.invoke(stroke.id) ?: 0f, 0f, observer)
        } else if (cachePaths && lifted.matrix != null) {
          cached(index.fullWindow(stroke, observer), observer, create = false)?.lastFrame = frame
        }
      }
      if (strokes.isEmpty() && cache.isNotEmpty()) {
        cache.clear()
        cachedPoints = 0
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
    val observer = index.stats
    onSheet(canvas, toScreen) {
      index.visitTapeShapes { stroke, window ->
        if (lifted?.ids?.contains(stroke.id) == true) return@visitTapeShapes
        val geometry = if (cachePaths) cached(window, observer) else null
        geometry?.lastFrame = frame
        val reveal = uncovered?.invoke(stroke.id) ?: 0f
        val replaced = pieces?.invoke(stroke)
        if (replaced != null) replaced.forEach { renderKept(canvas, it, toScreen, dark, reveal, unit, observer) }
        else render(canvas, stroke, window.runs, toScreen, dark, geometry, observer, reveal, unit)
      }
      if (lifted != null) for (stroke in lifted.strokes) if (stroke.brush == Brush.TAPE) {
        drawLifted(canvas, stroke, lifted.matrix, toScreen, dark, uncovered?.invoke(stroke.id) ?: 0f, unit, observer)
      }
    }
  }

  private val liftedScreen = Matrix()

  /** N1 · Un tratto di una selezione in movimento, sul foglio già trasformato da [onSheet]. */
  private fun drawLifted(
    canvas: Canvas, stroke: PenStroke, matrix: Matrix?, toScreen: Matrix, dark: Boolean, reveal: Float, unit: Float,
    observer: ColdDrawStats?,
  ) {
    if (matrix == null) {
      renderKept(canvas, stroke, toScreen, dark, reveal, unit, observer)
      return
    }
    val window = index.fullWindow(stroke, observer)
    val geometry = if (cachePaths) cached(window, observer) else null
    geometry?.lastFrame = frame
    liftedScreen.set(toScreen)
    liftedScreen.preConcat(matrix)
    val saved = canvas.save()
    try {
      canvas.concat(matrix)
      render(canvas, stroke, window.runs, liftedScreen, dark, geometry, observer, reveal, unit)
    } finally {
      canvas.restoreToCount(saved)
    }
  }

  private fun drawWash(
    canvas: Canvas, stroke: PenStroke, geometry: Geometry?, dark: Boolean, reveal: Float, observer: ColdDrawStats?,
  ) {
    val path = tapePath(stroke, geometry, observer)
    val color = displayColor(stroke, dark)
    val start = observer.startNs
    tapeLook.drawUnder(canvas, path, color, reveal)
    observer?.let { it.tapeRasterNs += System.nanoTime() - start }
  }

  private fun drawLiftedWash(
    canvas: Canvas, stroke: PenStroke, matrix: Matrix?, dark: Boolean, reveal: Float, observer: ColdDrawStats?,
  ) {
    val geometry = if (matrix == null) keptGeometry(stroke)
      else if (cachePaths) {
        val window = index.fullWindow(stroke, observer)
        cached(window, observer)
      } else null
    geometry?.lastFrame = frame
    val saved = canvas.save()
    try {
      if (matrix != null) canvas.concat(matrix)
      drawWash(canvas, stroke, geometry, dark, reveal, observer)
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
      val shape = tapePath(stroke, keptGeometry(stroke), index.stats)
      canvas.drawPath(shape, hole)
      holeEdge.strokeWidth = (stroke.width * TapeLook.COVERED_EDGE).coerceIn(TapeLook.MIN_EDGE, TapeLook.MAX_EDGE)
      canvas.drawPath(shape, holeEdge)
    }
  }

  // The strip under the pen keeps its shape and pattern until its points change: the sheet
  // draws it at every frame, and SheetTouch hands over the same stroke until a new sample.
  private var liveTape: PenStroke? = null
  private var liveGeometry = Geometry()

  internal fun forgetTapePreview() {
    if (liveTape == null) return
    liveTape = null
    liveGeometry = Geometry()
  }

  fun drawLive(canvas: Canvas, stroke: PenStroke, toScreen: Matrix, dark: Boolean) {
    onSheet(canvas, toScreen) {
      val geometry = if (stroke.brush != Brush.TAPE) null else {
        if (liveTape !== stroke) {
          liveTape = stroke
          liveGeometry = Geometry()
        }
        liveGeometry
      }
      render(canvas, stroke, listOf(0 until stroke.points.size), toScreen, dark, geometry, index.stats, live = true)
    }
  }

  /**
   * H4 · Disegno incrementale sul front buffer per tratti nativi (`MONOLINE` fino a `NATIVE_POINTS`):
   * accoda ad `InProgressStroke` solo i nuovi campioni reali e la coda predetta, evitando ri-tassellazione O(N).
   */
  internal fun drawLiveWet(
    canvas: Canvas,
    stroke: PenStroke,
    realCount: Int,
    generation: Int,
    toScreen: Matrix,
    dark: Boolean,
  ) {
    onSheet(canvas, toScreen) {
      val color = displayColor(stroke, dark)
      if (color ushr 24 == 0) return@onSheet
      if (canvas.isHardwareAccelerated && !nativeUnavailable &&
        stroke.points.size in 2..NATIVE_POINTS && stroke.brush == Brush.MONOLINE &&
        drawNativeInProgress(canvas, stroke, realCount, generation, toScreen, color)) return@onSheet
      geometryBuilds++
      paths.build(stroke, listOf(0 until stroke.points.size), scratch)
      paint.color = color
      canvas.drawPath(scratch, paint)
    }
  }

  /** Reimposta lo stato `InProgressStroke` a fine tratto, annullamento o cambio epoca. */
  internal fun resetLiveNative() {
    liveNativeId = null
    liveNativeGeneration = -1
    liveNativeColor = 0
    liveNativeBrush = null
    liveNativeWidth = 0f
    liveNativeEnqueuedReal = 0
    liveNativeLastTimeMs = 0L
    liveNativeLastX = Float.NaN
    liveNativeLastY = Float.NaN
    liveNativeLastInputTime = -1
    liveNativeRejected = false
  }

  /** D40 · Solo i tratti [runs] di un tratto in corso (mai un nastro): quelli che toccano l'area da ridisegnare. */
  internal fun drawLive(canvas: Canvas, stroke: PenStroke, toScreen: Matrix, dark: Boolean, runs: List<IntRange>) {
    if (runs.isEmpty()) return
    onSheet(canvas, toScreen) { render(canvas, stroke, runs, toScreen, dark, null, index.stats) }
  }

  /** Un tratto ridisegnato spesso, con la geometria tenuta per identità finché [forgetKept] non la lascia andare. */
  internal fun drawKept(canvas: Canvas, stroke: PenStroke, toScreen: Matrix, dark: Boolean) {
    onSheet(canvas, toScreen) { renderKept(canvas, stroke, toScreen, dark, 0f, 0f, index.stats) }
  }

  internal fun forgetKept(stroke: PenStroke? = null) {
    if (stroke == null) kept.clear() else kept.remove(stroke)
  }

  private fun keptGeometry(stroke: PenStroke): Geometry =
    kept.getOrPut(stroke) { Geometry() }.also { it.lastFrame = frame }

  private fun renderKept(
    canvas: Canvas, stroke: PenStroke, toScreen: Matrix, dark: Boolean, reveal: Float, unit: Float, observer: ColdDrawStats?,
  ) {
    render(canvas, stroke, listOf(0 until stroke.points.size), toScreen, dark, keptGeometry(stroke), observer, reveal, unit)
  }

  fun clear() {
    index.clear()
    cache.clear()
    kept.clear()
    cachedPoints = 0
    nativeRenderer = null
    resetLiveNative()
    liveNativeStroke = null
    paths = InkPaths()
    tapeShape = TapeShape()
    forgetTapePreview()
    scratch = Path()
    pendingTape = Path()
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

  private class Geometry(val tapeKey: InkWindow? = null) {
    var weight = 0
    var lastFrame = 0L
    var path: Path? = null
    var native: Stroke? = null
    var nativeColor = 0
    var rejected = false
    private var pattern: TapePatternCache? = null

    fun patternCache(): TapePatternCache {
      // Anche se la LRU rifiuta la sagoma, componi il motivo in una Picture per
      // questo solo disegno. La registrazione copia il clip di pendingTape.
      if (tapeKey != null && weight == 0) return TapePatternCache()
      return pattern ?: TapePatternCache().also { pattern = it }
    }
  }

  // Anche il passaggio che rinvia il nastro legge la LRU (senza ammettere una nuova forma).
  @Suppress("NOTHING_TO_INLINE")
  private inline fun cached(window: InkWindow, observer: ColdDrawStats?, create: Boolean = true): Geometry? {
    val start = observer.startNs
    val found = cache[window]
    val result = when {
      found != null || !create -> found
      // Ammissione solo quando tapePath conosce il numero di comandi della sagoma.
      window.tape -> Geometry(tapeKey = window)
      else -> admit(window, Geometry(), window.pointCount, observer)
    }
    observer?.let {
      if (found == null) it.misses++ else it.hits++
      it.cacheNs += System.nanoTime() - start
    }
    return result
  }

  private fun admit(window: InkWindow, geometry: Geometry, weight: Int, observer: ColdDrawStats?): Geometry? {
    if (weight > MAX_POINTS) return null
    if (cache.size >= MAX_SHAPES || cachedPoints + weight > MAX_POINTS) {
      val iter = cache.entries.iterator()
      while (iter.hasNext() && (cache.size >= MAX_SHAPES || cachedPoints + weight > MAX_POINTS)) {
        val eldest = iter.next()
        // M1 · LinkedHashMap accessOrder mette i nodi del frame corrente in coda: appena incontriamo `lastFrame == frame`
        // tutti i successivi sono del frame corrente → `break` O(1) ammortizzato anziché scansione O(N²).
        if (eldest.value.lastFrame == frame) break
        cachedPoints -= eldest.value.weight
        iter.remove()
        observer?.let { it.evictions++ }
      }
    }
    if (cache.size >= MAX_SHAPES || cachedPoints + weight > MAX_POINTS) return null
    cachedPoints += weight
    geometry.weight = weight
    cache[window] = geometry
    return geometry
  }

  private fun render(
    canvas: Canvas,
    stroke: PenStroke,
    runs: List<IntRange>,
    toScreen: Matrix,
    dark: Boolean,
    geometry: Geometry?,
    observer: ColdDrawStats?,
    reveal: Float = 0f,
    unit: Float = 0f,
    live: Boolean = false,
  ) {
    val color = displayColor(stroke, dark)
    if (stroke.brush == Brush.TAPE) {
      val skipOutline = live && stroke.points.size > 2
      val path = tapePath(stroke, geometry, observer, live)
      val pattern = if (live || stroke.tape?.isDefault != false) null else geometry?.patternCache()
      val start = observer.startNs
      tapeLook.draw(canvas, stroke, path, color, reveal, unit, pattern, skipOutline)
      observer?.let { it.tapeRasterNs += System.nanoTime() - start }
      return
    }
    if (color ushr 24 == 0) return
    if (canvas.isHardwareAccelerated && !nativeUnavailable && geometry?.rejected != true &&
      stroke.points.size in 2..NATIVE_POINTS && stroke.brush == Brush.MONOLINE &&
      drawNative(canvas, stroke, toScreen, color, geometry, observer)) return
    val path = geometry?.path ?: (if (geometry == null) scratch else Path()).also {
      geometryBuilds++
      val start = observer.startNs
      paths.build(stroke, runs, it)
      observer?.geometry(stroke, start)
      geometry?.path = it
    }
    paint.color = color
    canvas.drawPath(path, paint)
  }

  // Per i nastri anche la chiave è quella del tratto intero, indipendente dalla zona visibile.
  private fun tapePath(stroke: PenStroke, geometry: Geometry?, observer: ColdDrawStats?, live: Boolean = false): Path {
    geometry?.path?.let { return it }
    val key = geometry?.tapeKey
    val path = when {
      geometry == null -> scratch
      key != null -> pendingTape
      else -> Path() // live o pezzo conservato per identità
    }
    tapeShape.build(stroke, path, live, observer)
    if (key != null) {
      val start = observer.startNs
      // Un quadTo per campione, un moveTo e un close per contorno.
      val verbs = tapeShape.segments + 2 * tapeShape.contours
      val admitted = admit(key, geometry, maxOf(1, verbs), observer)
      observer?.let { it.cacheNs += System.nanoTime() - start }
      // In caso di rifiuto solo il disegno corrente usa il Path, senza conservarlo.
      if (admitted == null) return path
      pendingTape = Path()
    }
    geometry?.path = path
    return path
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
    observer: ColdDrawStats?,
  ): Boolean {
    try {
      if (!FluidInk.nativeAvailable) {
        nativeUnavailable = true
        return false
      }
      val renderer = nativeRenderer ?: CanvasStrokeRenderer.create().also { nativeRenderer = it }
      val native = geometry?.takeIf { it.nativeColor == color }?.native ?: run {
        val start = observer.startNs
        nativeStroke(stroke, color).also {
          geometryBuilds++
          observer?.geometry(stroke, start)
        }
      }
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

  private fun drawNativeInProgress(
    canvas: Canvas,
    stroke: PenStroke,
    realCount: Int,
    generation: Int,
    toScreen: Matrix,
    color: Int,
  ): Boolean {
    try {
      if (!FluidInk.nativeAvailable) {
        nativeUnavailable = true
        return false
      }
      val p = stroke.points
      val safeReal = realCount.coerceIn(1, p.size)
      val same = liveNativeId == stroke.id &&
        liveNativeGeneration == generation &&
        liveNativeColor == color &&
        liveNativeBrush == stroke.brush &&
        liveNativeWidth == stroke.width &&
        safeReal >= liveNativeEnqueuedReal &&
        p.x(0) == liveNativeFirstX &&
        p.y(0) == liveNativeFirstY
      if (!same) {
        val inProgress = liveNativeStroke ?: InProgressStroke().also { liveNativeStroke = it }
        val epsilon = minOf(stroke.width * 0.1f, 0.05f)
        inProgress.start(InkBrush.createWithColorIntArgb(marker, color, stroke.width, epsilon))
        liveNativeId = stroke.id
        liveNativeGeneration = generation
        liveNativeColor = color
        liveNativeBrush = stroke.brush
        liveNativeWidth = stroke.width
        liveNativeEnqueuedReal = 0
        liveNativeLastTimeMs = 0L
        liveNativeLastX = Float.NaN
        liveNativeLastY = Float.NaN
        liveNativeLastInputTime = -1
        liveNativeFirstX = p.x(0)
        liveNativeFirstY = p.y(0)
        liveNativeRejected = false
        geometryBuilds++
      }
      if (liveNativeRejected) return false
      val inProgress = liveNativeStroke ?: return false
      liveRealBatch.clear()
      var lastX = liveNativeLastX
      var lastY = liveNativeLastY
      var lastT = liveNativeLastInputTime
      for (i in liveNativeEnqueuedReal until safeReal) {
        val t = p.timeMs(i)
        if (i > 0 && t - p.timeMs(i - 1) > 1000) {
          liveNativeRejected = true
          return false
        }
        val x = p.x(i)
        val y = p.y(i)
        // H1 · libink.so rifiuta campioni consecutivi con identico (x, y, elapsed_time).
        if (lastT >= 0 && x == lastX && y == lastY && t == lastT) continue
        liveRealBatch.add(
          InputToolType.STYLUS, x, y, t.toLong(),
          pressure = p.pressure(i) ?: StrokeInput.NO_PRESSURE,
          tiltRadians = p.tilt(i)?.coerceIn(0f, HALF_PI_F) ?: StrokeInput.NO_TILT,
          orientationRadians = safeOrientation(p.orientation(i)),
        )
        lastX = x
        lastY = y
        lastT = t
      }
      livePredBatch.clear()
      var predX = lastX
      var predY = lastY
      var predT = lastT
      for (i in safeReal until p.size) {
        val t = p.timeMs(i)
        if (predT >= 0 && (t < predT || t - predT > 1000)) break
        val x = p.x(i)
        val y = p.y(i)
        // H1 · Salta eventuali tip predetti duplicati (es. bordo foglio clampato o afterMs <= 0) senza avvelenare il tratto.
        if (predT >= 0 && x == predX && y == predY && t == predT) continue
        livePredBatch.add(
          InputToolType.STYLUS, x, y, t.toLong(),
          pressure = p.pressure(i) ?: StrokeInput.NO_PRESSURE,
          tiltRadians = p.tilt(i)?.coerceIn(0f, HALF_PI_F) ?: StrokeInput.NO_TILT,
          orientationRadians = safeOrientation(p.orientation(i)),
        )
        predX = x
        predY = y
        predT = t
      }
      try {
        inProgress.enqueueInputs(liveRealBatch, livePredBatch)
      } catch (_: RuntimeException) {
        // H1 · Se un tip predetto viene respinto dal nativo, ritenta coi soli punti reali prima di degradare il tratto.
        if (livePredBatch.size > 0) {
          inProgress.enqueueInputs(liveRealBatch, emptyPredBatch)
        } else {
          throw IllegalStateException("Real input batch rejected")
        }
      }
      liveNativeEnqueuedReal = safeReal
      liveNativeLastX = lastX
      liveNativeLastY = lastY
      liveNativeLastInputTime = lastT
      // BLOCKER-1 · `InProgressStroke.updateShape()` richiede un tempo strettamente non-decrescente (`libink.so`):
      // usare il tempo reale monotonico (mai il timestamp predetto che può accorciarsi al fotogramma successivo!).
      val elapsedMs = maxOf(liveNativeLastTimeMs, p.timeMs(safeReal - 1).toLong())
      liveNativeLastTimeMs = elapsedMs
      inProgress.updateShape(elapsedMs)
      val renderer = nativeRenderer ?: CanvasStrokeRenderer.create().also { nativeRenderer = it }
      val saved = canvas.save()
      try {
        renderer.draw(canvas, inProgress, toScreen)
      } finally {
        canvas.restoreToCount(saved)
      }
      return true
    } catch (_: LinkageError) {
      nativeUnavailable = true
    } catch (_: RuntimeException) {
      liveNativeRejected = true
      liveNativeStroke = null
    }
    return false
  }

  /** H1 · libink.so impone strettamente [0, 2*pi): valori negativi minuscoli possono arrotondare a 2*pi in IEEE-754. */
  private fun safeOrientation(raw: Float?): Float {
    val rad = raw ?: return StrokeInput.NO_ORIENTATION
    val wrapped = rad.mod(TWO_PI_F)
    return if (!wrapped.isFinite() || wrapped < 0f || wrapped >= TWO_PI_F) 0f else wrapped
  }

  internal fun nativeStroke(stroke: PenStroke, color: Int): Stroke? {
    val p = stroke.points
    val batch = MutableStrokeInputBatch()
    var moved = false
    for (i in 0 until p.size) {
      if (i > 0) {
        if (p.timeMs(i) - p.timeMs(i - 1) > 1000) return null
        if (p.x(i) != p.x(i - 1) || p.y(i) != p.y(i - 1)) moved = true
        // As under the pen: a sample which differs only in its pressure is refused, and the whole stroke with it.
        else if (p.timeMs(i) == p.timeMs(i - 1)) continue
      }
      batch.add(
        InputToolType.STYLUS, p.x(i), p.y(i), p.timeMs(i).toLong(),
        pressure = p.pressure(i) ?: StrokeInput.NO_PRESSURE,
        tiltRadians = p.tilt(i)?.coerceIn(0f, HALF_PI_F) ?: StrokeInput.NO_TILT,
        orientationRadians = safeOrientation(p.orientation(i)),
      )
    }
    if (!moved) return null
    val epsilon = minOf(stroke.width * 0.1f, 0.05f)
    return Stroke(InkBrush.createWithColorIntArgb(marker, color, stroke.width, epsilon), batch)
  }

  private companion object {
    const val MAX_SHAPES = 4096
    const val MAX_POINTS = 262_144
    const val HALF_PI_F = (PI / 2.0).toFloat()
    const val TWO_PI_F = (2.0 * PI).toFloat()
  }
}
