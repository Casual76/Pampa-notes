package dev.pampa.pampanotes.quaderno.editor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import androidx.annotation.RequiresApi
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import androidx.input.motionprediction.MotionEventPredictor
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.ink.WetGuard
import dev.pampa.pampanotes.quaderno.ink.WetHandoff
import dev.pampa.pampanotes.quaderno.ink.WetStroke
import kotlin.math.ceil
import kotlin.math.floor

/**
 * D40 · Il tratto in corso disegnato subito, come in Samsung Notes. Da Android 10 una SurfaceView sopra il foglio
 * riceve il tratto bagnato sul front buffer di graphics-core (`CanvasFrontBufferedRenderer`), con la geometria di
 * [NotebookInkRenderer]: il tratto finito sul foglio è quello che si vedeva, senza salti. La punta prevista
 * (`MotionEventPredictor`) è solo una coda a schermo. I tratti finiti restano sullo strato finché non c'è una pausa o
 * un altro gesto, poi passano al foglio con [WetHandoff]. Sotto Android 10, o senza accelerazione, resta la via di
 * sempre: il foglio disegna il tratto in corso a ogni fotogramma.
 *
 * Solo la penna usa lo strato. Evidenziatore e nastro restano sul foglio: stanno sotto (o sopra) altri strati della
 * pagina, e sopra a tutto cambierebbero aspetto al sollevamento.
 */
// WetLayer esiste solo da Android 10: lo crea attach() dopo il controllo della versione.
@SuppressLint("NewApi")
internal class SheetWetInk(private val sheet: NotebookSheet) {
  private val handoff = WetHandoff()
  private var layer: WetLayer? = null
  private var predictor: MotionEventPredictor? = null
  private var predictionUnavailable = false
  private var frame: WetFrame? = null
  private var wet: WetStroke? = null
  private var generation = 0
  private var pointerId = -1
  private var lastEventTime = 0L
  private var hiding = false
  private val guard = WetGuard()
  /** Consegna del primo e dell'ultimo punto mandati allo strato in questo tratto. */
  private var firstPosted = 0L
  private var lastPosted = 0L

  /** Spento, il foglio disegna sempre da sé il tratto in corso (prove e confronti). */
  var enabled = true
    set(value) {
      if (!value) handoff()
      field = value
    }

  /** Misure della latenza, per le prove e per `adb shell setprop log.tag.QuadernoInk DEBUG`. */
  val latency = WetLatency()

  /** Tratti già nel documento che lo strato mostra ancora: sullo schermo il foglio li salta. */
  val pending: Set<String> get() = handoff.pending

  /** Il tratto in corso è sullo strato: sullo schermo il foglio non lo disegna. */
  val drawing: Boolean get() = frame != null

  /** C'è uno strato pronto (Android 10 e finestra accelerata). */
  val available: Boolean get() = layer?.valid == true

  private val settle = Runnable { handoff() }
  private val tick = object : Runnable {
    override fun run() {
      if (handoff.frame()) restore() else sheet.postOnAnimation(this)
    }
  }

  fun attach() {
    if (Build.VERSION.SDK_INT < 29 || layer != null || !sheet.isAttachedToWindow || !sheet.isHardwareAccelerated) return
    val created = try {
      WetLayer(sheet.context, latency)
    } catch (_: LinkageError) {
      null
    } catch (_: RuntimeException) {
      null
    } ?: return
    layer = created
    sheet.addWetView(created.view)
  }

  fun detach() {
    sheet.removeCallbacks(settle)
    sheet.removeCallbacks(tick)
    frame = null
    wet = null
    handoff.reset()
    hiding = false
    predictor = null
    val old = layer ?: return
    layer = null
    sheet.removeWetView(old.view)
    old.release()
  }

  /** Un tratto di penna comincia con [event]. `true` se lo disegna lo strato. */
  fun begin(event: MotionEvent, pointer: Int, darkInk: Boolean): Boolean {
    val layer = layer ?: return false
    val view = sheet.transform ?: return false
    sheet.removeCallbacks(settle)
    if (!enabled || !layer.valid) return false
    when (handoff.begin()) {
      WetHandoff.Start.SHEET -> return false
      WetHandoff.Start.CLEAR_THEN_WET -> {
        sheet.removeCallbacks(tick)
        restore()
      }
      WetHandoff.Start.WET -> Unit
    }
    val matrix = Matrix(sheet.screenMatrix())
    val clip = RectF(view.origin.x.toFloat(), view.origin.y.toFloat(),
      (view.origin.x + sheet.page.width * view.scale).toFloat(), (view.origin.y + sheet.page.height * view.scale).toFloat())
    if (!clip.intersect(0f, 0f, sheet.width.toFloat(), sheet.height.toFloat())) {
      handoff.dropped()
      return false
    }
    frame = WetFrame(matrix, clip, darkInk, sheet.coveringTapes())
    generation++
    wet = null
    pointerId = pointer
    lastEventTime = event.eventTime
    predictor()?.record(event)
    return true
  }

  /** La previsione chiede un contesto con lo schermo; senza, il tratto resta senza coda. */
  private fun predictor(): MotionEventPredictor? {
    predictor?.let { return it }
    if (predictionUnavailable) return null
    return try {
      MotionEventPredictor.newInstance(sheet).also { predictor = it }
    } catch (_: RuntimeException) {
      predictionUnavailable = true
      null
    }
  }

  /** Il tratto è cresciuto con [event]: si disegna con la punta prevista. */
  fun update(stroke: PenStroke, event: MotionEvent?) {
    val frame = frame ?: return
    val layer = layer ?: return
    var tail = emptyList<WetStroke.Tip>()
    if (event != null) {
      predictor?.record(event)
      lastEventTime = event.eventTime
      tail = predict()
    }
    val next = WetStroke.of(stroke, generation, tail)
    wet = next
    val now = System.nanoTime()
    if (firstPosted == 0L) firstPosted = now
    lastPosted = now
    layer.post(WetLayer.Work(WetLayer.DRAW, next, frame, event?.nanos() ?: 0L, now))
  }

  /** Una forma riconosciuta prende il posto del tratto. */
  fun replace(stroke: PenStroke) {
    if (frame == null) return
    generation++
    update(stroke, null)
  }

  /** Il tratto è nel documento: lo strato lo tiene finché non passa al foglio. */
  fun finish(stroke: PenStroke) {
    val frame = frame ?: return
    val layer = layer ?: return
    this.frame = null
    wet = null
    // Quanto era indietro lo schermo al sollevamento: l'ultimo punto disegnato contro l'ultimo mandato.
    val now = System.nanoTime()
    val drawn = layer.drawnReceived
    val behind = when {
      lastPosted == 0L -> 0L
      drawn == lastPosted -> layer.drawnAt - drawn
      else -> now - maxOf(drawn, firstPosted)
    }
    firstPosted = 0L
    lastPosted = 0L
    layer.post(WetLayer.Work(WetLayer.FINISH, WetStroke.of(stroke, generation, emptyList()), frame, 0L, now))
    handoff.finished(stroke.id)
    latency.strokeEnded()
    if (guard.stroke(behind)) {
      sheet.postDelayed(settle, SETTLE_MS)
    } else {
      Log.w(WetLatency.TAG, "Lo strato bagnato resta indietro di ${behind / 1_000_000} ms: il tratto torna al foglio")
      enabled = false
    }
  }

  /** Il tratto non è entrato nel documento (palmo, gesto annullato): sparisce anche dallo strato. */
  fun drop() {
    val frame = frame ?: return
    this.frame = null
    wet = null
    firstPosted = 0L
    lastPosted = 0L
    layer?.post(WetLayer.Work(WetLayer.DROP, null, frame, 0L, System.nanoTime()))
    handoff.dropped()
    if (handoff.pending.isNotEmpty()) sheet.postDelayed(settle, SETTLE_MS)
  }

  /**
   * Tutto passa al foglio, nello stesso fotogramma in cui lo strato esce dallo schermo: prima di un altro gesto, di
   * uno zoom, di un cambio di pagina o di strumento, e dopo una pausa nella scrittura.
   */
  fun handoff() {
    sheet.removeCallbacks(settle)
    val layer = layer
    frame = null
    wet = null
    if (layer == null) {
      handoff.hide()
      return
    }
    if (!handoff.hide()) return
    val metrics = sheet.resources.displayMetrics
    layer.view.translationX = metrics.widthPixels * 2f
    layer.view.translationY = metrics.heightPixels * 2f
    hiding = true
    sheet.invalidate()
    sheet.postOnAnimation(tick)
  }

  private fun restore() {
    val layer = layer ?: return
    layer.clear()
    if (hiding) {
      layer.view.translationX = 0f
      layer.view.translationY = 0f
      hiding = false
    }
  }

  private fun predict(): List<WetStroke.Tip> {
    val predicted = predictor?.predict() ?: return emptyList()
    try {
      val view = sheet.transform ?: return emptyList()
      val index = predicted.findPointerIndex(pointerId).takeIf { it >= 0 } ?: return emptyList()
      val width = sheet.page.width.toDouble()
      val height = sheet.page.height.toDouble()
      val stylus = predicted.isStylus(index)
      val tips = ArrayList<WetStroke.Tip>(predicted.historySize + 1)
      for (h in 0..predicted.historySize) {
        val present = h == predicted.historySize
        val x = if (present) predicted.getX(index) else predicted.getHistoricalX(index, h)
        val y = if (present) predicted.getY(index) else predicted.getHistoricalY(index, h)
        if (!x.isFinite() || !y.isFinite()) continue
        val time = if (present) predicted.eventTime else predicted.getHistoricalEventTime(h)
        val point = view.toSheet(ScreenPoint(x.toDouble(), y.toDouble()))
        val pressure = if (!stylus) null
          else (if (present) predicted.getPressure(index) else predicted.getHistoricalPressure(index, h))
            .takeIf { it.isFinite() && it in 0f..1f }
        tips += WetStroke.Tip(point.x.coerceIn(0.0, width).toFloat(), point.y.coerceIn(0.0, height).toFloat(),
          (time - lastEventTime).toInt(), pressure)
      }
      return tips
    } finally {
      predicted.recycle()
    }
  }

  private fun MotionEvent.nanos(): Long = if (Build.VERSION.SDK_INT >= 34) eventTimeNanos else eventTime * 1_000_000L

  private companion object {
    /** Una pausa nella scrittura: i tratti finiti passano al foglio. */
    const val SETTLE_MS = 500L
  }
}

/** Trasformazione, area del foglio sullo schermo, tema e nastri coprenti di un tratto: fissi finché dura. */
internal class WetFrame(val matrix: Matrix, val clip: RectF, val dark: Boolean, val masks: List<PenStroke>)

/** Lo strato vero. Il disegno avviene sul thread di graphics-core; tutto il resto sul thread principale. */
@RequiresApi(29)
internal class WetLayer(context: Context, private val latency: WetLatency) :
  CanvasFrontBufferedRenderer.Callback<WetLayer.Work> {

  class Work(val kind: Int, val wet: WetStroke?, val frame: WetFrame, val eventNanos: Long, val receivedNanos: Long) {
    var epoch = 0
    var seq = 0L
  }

  private class Held(val stroke: PenStroke, val bounds: RectF)

  val view = SurfaceView(context).apply {
    setZOrderOnTop(true)
    holder.setFormat(PixelFormat.TRANSLUCENT)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    isFocusable = false
    isClickable = false
  }
  private var renderer: CanvasFrontBufferedRenderer<Work>? = CanvasFrontBufferedRenderer(view, this)
  @Volatile private var epoch = 0
  private var seq = 0L
  /** L'ultimo disegno chiesto: se il thread del renderer è indietro, quelli prima si saltano. */
  @Volatile private var newest = 0L
  /** Consegna e fine del disegno dell'ultimo punto arrivato sullo schermo. */
  @Volatile var drawnReceived = 0L
    private set
  @Volatile var drawnAt = 0L
    private set

  // Solo sul thread del renderer.
  private val ink = NotebookInkRenderer()
  private val held = ArrayList<Held>()
  private var drawn: WetStroke? = null
  private var drawnEpoch = 0
  private val area = RectF()
  private val screen = RectF()
  private val box = Rect()
  private val clip = Rect()

  val valid: Boolean get() = renderer?.isValid() == true && view.holder.surface?.isValid == true

  fun post(work: Work) {
    work.epoch = epoch
    work.seq = ++seq
    if (work.kind == DRAW) newest = work.seq
    renderer?.renderFrontBufferedLayer(work)
  }

  /** Svuota lo strato (già fuori schermo). Il lavoro successivo riparte da un foglio trasparente. */
  fun clear() {
    epoch++
    renderer?.cancel()
  }

  fun release() {
    renderer?.release(true)
    renderer = null
  }

  override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: Work) {
    // Un disegno superato da uno più nuovo non serve: il prossimo copre anche la sua area.
    if (param.kind == DRAW && param.seq != newest && param.epoch == drawnEpoch) return
    if (param.epoch != drawnEpoch) {
      drawnEpoch = param.epoch
      held.clear()
      drawn = null
      canvas.drawColor(0, PorterDuff.Mode.CLEAR)
    }
    val frame = param.frame
    val next = param.wet
    area.setEmpty()
    if (next != null) WetStroke.damage(drawn, next, area)
    else drawn?.let { WetStroke.bounds(it.stroke, 0, area) }
    if (!area.isEmpty) {
      frame.matrix.mapRect(screen, area)
      box.set(floor(screen.left).toInt() - EDGE, floor(screen.top).toInt() - EDGE,
        ceil(screen.right).toInt() + EDGE, ceil(screen.bottom).toInt() + EDGE)
      clip.set(floor(frame.clip.left).toInt(), floor(frame.clip.top).toInt(),
        ceil(frame.clip.right).toInt(), ceil(frame.clip.bottom).toInt())
      if (box.intersect(clip)) {
        val saved = canvas.save()
        try {
          canvas.clipRect(box)
          canvas.drawColor(0, PorterDuff.Mode.CLEAR)
          canvas.clipRect(frame.clip)
          for (stroke in held) if (RectF.intersects(stroke.bounds, area)) ink.drawLive(canvas, stroke.stroke, frame.matrix, frame.dark)
          if (next != null) ink.drawLive(canvas, next.stroke, frame.matrix, frame.dark)
          for (tape in frame.masks) ink.cover(canvas, tape, frame.matrix)
        } finally {
          canvas.restoreToCount(saved)
        }
      }
    }
    when (param.kind) {
      DRAW -> drawn = next
      FINISH -> {
        drawn = null
        if (next != null) held += Held(next.stroke, RectF().also { WetStroke.bounds(next.stroke, 0, it) })
      }
      else -> drawn = null
    }
    if (param.kind == DRAW) {
      val done = System.nanoTime()
      drawnReceived = param.receivedNanos
      drawnAt = done
      if (param.eventNanos > 0L) latency.drawn(param.eventNanos, param.receivedNanos, done)
    }
  }

  override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<Work>) {
    // Lo strato non consegna mai il tratto qui: lo disegna il foglio (vedi WetHandoff).
  }

  companion object {
    const val DRAW = 0
    const val FINISH = 1
    const val DROP = 2
    /** I pixel di sfumatura oltre l'ingombro calcolato. */
    private const val EDGE = 2
  }
}

/**
 * La latenza dello strato bagnato, in nanosecondi: dal tempo dell'evento (il sensore) e dalla sua consegna al foglio
 * fino alla fine del disegno sul front buffer. Sul front buffer i pixel vanno sullo schermo al passaggio successivo
 * della scansione (entro un refresh). A tratto finito, con `log.tag.QuadernoInk` a DEBUG, una riga nel registro.
 */
internal class WetLatency {
  private val total = LongArray(CAPACITY)
  private val render = LongArray(CAPACITY)
  private var count = 0

  /** Per le prove strumentali: ogni punto disegnato (evento, consegna, fine del disegno). */
  @Volatile var listener: ((Long, Long, Long) -> Unit)? = null

  @Synchronized fun drawn(eventNanos: Long, receivedNanos: Long, drawnNanos: Long) {
    listener?.invoke(eventNanos, receivedNanos, drawnNanos)
    if (count >= CAPACITY) return
    total[count] = (drawnNanos - eventNanos).coerceAtLeast(0L)
    render[count] = (drawnNanos - receivedNanos).coerceAtLeast(0L)
    count++
  }

  @Synchronized fun summary(): String = "evento→disegno ${stats(total)} | consegna→disegno ${stats(render)}"

  fun strokeEnded() {
    if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, summary())
    synchronized(this) { count = 0 }
  }

  private fun stats(values: LongArray): String {
    if (count == 0) return "n=0"
    val sorted = values.copyOf(count).also { it.sort() }
    fun ms(v: Long) = "%.1f".format(java.util.Locale.ROOT, v / 1_000_000.0)
    return "n=$count p50=${ms(sorted[count / 2])} p95=${ms(sorted[(count * 95 / 100).coerceAtMost(count - 1)])} " +
      "max=${ms(sorted[count - 1])} ms"
  }

  companion object {
    const val TAG = "QuadernoInk"
    private const val CAPACITY = 4096
  }
}
