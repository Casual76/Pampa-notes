package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import androidx.annotation.RequiresApi
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import androidx.graphics.surface.SurfaceControlCompat
import androidx.input.motionprediction.MotionEventPredictor
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.ink.WetGuard
import dev.pampa.pampanotes.quaderno.ink.WetFrame
import dev.pampa.pampanotes.quaderno.ink.WetHandoff
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics
import dev.pampa.pampanotes.quaderno.ink.WetInkStatus
import dev.pampa.pampanotes.quaderno.ink.WetLatency
import dev.pampa.pampanotes.quaderno.ink.WetScene
import dev.pampa.pampanotes.quaderno.ink.WetStroke
import dev.pampa.pampanotes.quaderno.ink.WetToken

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
internal class SheetWetInk(private val sheet: NotebookSheet) {
  private val handoff = WetHandoff()
  private var layer: WetSurface? = null
  private var scene: WetScene? = null
  private var epoch = 0
  private var seq = 0L
  /** Gettoni mandati da quando lo strato si è svuotato l'ultima volta: graphics-core li tiene tutti. */
  private var tokens = 0

  /** Chi crea lo strato: il front buffer, o un finto nelle prove. */
  var surfaceFactory: (NotebookSheet, WetScene) -> WetSurface? = { sheet, scene -> frontBufferSurface(sheet, scene) }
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
  private var allowed = true

  /**
   * Lo strato si usa: non spento a mano (prove e confronti) e non spento dal ripiego perché restava indietro.
   * Spegnerlo passa subito i tratti al foglio.
   */
  var enabled: Boolean
    get() = allowed && guard.active
    set(value) {
      allowed = value
      if (!value) {
        handoff()
        if (!hiding && handoff.pending.isEmpty()) detach()
      }
    }

  /** Misure della latenza, per le prove e per `adb shell setprop log.tag.QuadernoInk DEBUG`. */
  val latency = WetLatency()

  /** Tratti già nel documento che lo strato mostra ancora: sullo schermo il foglio li salta. */
  val pending: Set<String> get() = handoff.pending

  /** Il tratto in corso è sullo strato: sullo schermo il foglio non lo disegna. */
  val drawing: Boolean get() = frame != null

  /** C'è uno strato pronto (Android 10 e finestra accelerata). */
  val available: Boolean get() = layer?.valid == true

  /** Il tratto bagnato in corso, per le prove. */
  internal val currentWet: WetStroke? get() = wet

  /** I tratti lenti di fila contati dal ripiego, per le prove. */
  internal val guardStrikes: Int get() = guard.strikes

  private val settle = Runnable { handoff() }
  private val tick = object : Runnable {
    override fun run() {
      if (handoff.frame()) restore() else sheet.postOnAnimation(this)
    }
  }

  fun attach() {
    if (!allowed || layer != null || !guard.active) return
    val created = WetScene(latency)
    val surface = surfaceFactory(sheet, created)
    if (surface == null) {
      publish(WetInkStatus.Mode.UNAVAILABLE)
      return
    }
    scene = created
    layer = surface
    surface.onReset = ::surfaceReset
    sheet.addWetView(surface.view)
    if (WetInkStatus.state.value.mode != WetInkStatus.Mode.ACTIVE) publish(WetInkStatus.Mode.WAITING)
  }

  fun detach() {
    sheet.removeCallbacks(settle)
    sheet.removeCallbacks(tick)
    frame = null
    wet = null
    scene?.latest = null
    handoff.reset()
    hiding = false
    predictor = null
    firstPosted = 0L
    lastPosted = 0L
    tokens = 0
    val old = layer ?: return
    layer = null
    scene = null
    old.onReset = null
    sheet.removeWetView(old.view)
    old.release()
  }

  /** L'app torna in primo piano: uno strato spento dal ripiego si riprova. */
  fun resume() {
    if (guard.active) return
    guard.resume()
    if (sheet.isAttachedToWindow) attach()
  }

  /** Un tratto di penna disegnato dal foglio: dopo un po', uno strato spento dal ripiego si riprova. */
  fun sheetStroke() {
    if (guard.sheetStroke() && sheet.isAttachedToWindow) attach()
  }

  private fun post(token: WetToken) {
    val layer = layer ?: return
    token.epoch = epoch
    token.seq = ++seq
    if (token.kind == WetToken.DRAW) scene?.newest = token.seq
    tokens++
    layer.render(token)
  }

  /** Un tratto di penna comincia con [event]. `true` se lo disegna lo strato. */
  fun begin(event: MotionEvent, pointer: Int, darkInk: Boolean): Boolean {
    sheet.removeCallbacks(settle)
    val started = start(event, pointer, darkInk)
    // Se questo tratto passa dal foglio, anche quelli finiti che lo strato tiene ancora devono tornarci, subito.
    if (!started && handoff.pending.isNotEmpty()) handoff()
    return started
  }

  private fun start(event: MotionEvent, pointer: Int, darkInk: Boolean): Boolean {
    val layer = layer ?: return false
    val view = sheet.transform ?: return false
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
    val clip = sheet.pageScreenRect()
    if (!clip.intersect(0f, 0f, sheet.width.toFloat(), sheet.height.toFloat())) {
      handoff.dropped()
      return false
    }
    frame = WetFrame(matrix, clip, darkInk, sheet.coveringTapes())
    generation++
    wet = null
    firstPosted = 0L
    lastPosted = 0L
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
    val scene = scene ?: return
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
    // Il gettone resta piccolo: il tratto lo legge la scena, e il precedente può andarsene.
    scene.latest = next
    post(WetToken(WetToken.DRAW, null, frame, event?.nanos() ?: 0L, now))
  }

  /** Una forma riconosciuta (o lasciata) prende il posto del tratto: si ridisegna tutto. */
  fun replace(stroke: PenStroke) {
    if (frame == null) return
    generation++
    update(stroke, null)
  }

  /** Il tratto è nel documento: lo strato lo tiene finché non passa al foglio. */
  fun finish(stroke: PenStroke) {
    val frame = frame ?: return
    val scene = scene ?: return
    this.frame = null
    wet = null
    scene.latest = null
    // Quanto era indietro lo schermo al sollevamento: l'ultimo punto consegnato contro l'ultimo mandato.
    val now = System.nanoTime()
    val drawn = scene.drawnReceived
    val behind = when {
      lastPosted == 0L -> 0L
      drawn == lastPosted -> scene.drawnAt - drawn
      else -> now - maxOf(drawn, firstPosted)
    }
    firstPosted = 0L
    lastPosted = 0L
    post(WetToken(WetToken.FINISH, WetStroke.of(stroke, generation, emptyList()), frame, 0L, now))
    handoff.finished(stroke.id)
    latency.strokeEnded()
    val ms = behind / 1_000_000
    QuadernoMetrics.recordWetInk(behind)
    if (guard.stroke(behind)) {
      publish(WetInkStatus.Mode.ACTIVE, ms)
      // graphics-core tiene ogni gettone finché lo strato non si svuota: anche scrivendo senza pause, ogni tanto si passa.
      if (handoff.pending.size >= MAX_HELD || tokens >= MAX_TOKENS) handoff()
      else sheet.postDelayed(settle, SETTLE_MS)
    } else {
      Log.w(WetLatency.TAG, "Lo strato bagnato resta indietro di $ms ms: il tratto torna al foglio")
      publish(WetInkStatus.Mode.FELL_BACK, ms)
      handoff()
    }
  }

  /** Il tratto non è entrato nel documento (palmo, gesto annullato): sparisce anche dallo strato. */
  fun drop() {
    val frame = frame ?: return
    this.frame = null
    wet = null
    scene?.latest = null
    firstPosted = 0L
    lastPosted = 0L
    post(WetToken(WetToken.DROP, null, frame, 0L, System.nanoTime()))
    handoff.dropped()
    if (handoff.pending.isNotEmpty()) sheet.postDelayed(settle, SETTLE_MS)
  }

  /**
   * Tutto passa al foglio, nello stesso fotogramma in cui lo strato esce dallo schermo: prima di un altro gesto, di
   * uno zoom, di un cambio di pagina o di strumento, quando qualcosa compare sopra il foglio, e dopo una pausa.
   */
  fun handoff() {
    sheet.removeCallbacks(settle)
    val layer = layer
    frame = null
    wet = null
    scene?.latest = null
    firstPosted = 0L
    lastPosted = 0L
    if (layer == null) {
      handoff.hide()
      return
    }
    if (!handoff.hide()) {
      if (!guard.active && !hiding) detach()
      return
    }
    val metrics = sheet.resources.displayMetrics
    layer.view.translationX = metrics.widthPixels * 2f
    layer.view.translationY = metrics.heightPixels * 2f
    hiding = true
    sheet.invalidate()
    sheet.postOnAnimation(tick)
  }

  /** La superficie è stata rifatta (o la sta ridisegnando il sistema): i tratti tornano al foglio, lo strato riparte. */
  private fun surfaceReset() {
    handoff()
    epoch++
  }

  private fun restore() {
    val layer = layer ?: return
    epoch++
    tokens = 0
    layer.clear()
    if (hiding) {
      layer.view.translationX = 0f
      layer.view.translationY = 0f
      hiding = false
    }
    // Spento dal ripiego: superficie e thread se ne vanno finché non lo si riprova.
    if (!guard.active) detach()
  }

  private fun publish(mode: WetInkStatus.Mode, ms: Long = WetInkStatus.state.value.lastMs) {
    WetInkStatus.state.value = WetInkStatus.State(mode, ms)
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
        val point = sheet.screenToPage(ScreenPoint(x.toDouble(), y.toDouble()))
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
    /** Oltre questi tratti finiti o gettoni, anche senza pause, si passa al foglio e lo strato si svuota. */
    const val MAX_HELD = 64
    const val MAX_TOKENS = 16_384
  }
}

/**
 * D40 · Lo strato a bassa latenza visto dal foglio. In produzione è il front buffer di graphics-core
 * ([frontBufferSurface]); nelle prove un finto che trattiene i gettoni come fa `ParamQueue`.
 */
internal interface WetSurface {
  val view: View
  val valid: Boolean
  /** Chiede un disegno: [WetScene.draw] lo farà sul thread dello strato. */
  fun render(token: WetToken)
  /** Svuota lo strato (già fuori schermo) e lascia andare i gettoni che graphics-core teneva. */
  fun clear()
  fun release()
  /** La superficie è stata rifatta o ridisegnata dal sistema. */
  var onReset: (() -> Unit)?
}

/** Il front buffer di graphics-core, da Android 10 e solo in una finestra accelerata. */
internal fun frontBufferSurface(sheet: View, scene: WetScene): WetSurface? {
  if (Build.VERSION.SDK_INT < 29 || !sheet.isHardwareAccelerated) return null
  return try {
    FrontBufferSurface(sheet.context, scene)
  } catch (_: LinkageError) {
    null
  } catch (_: RuntimeException) {
    null
  }
}

@RequiresApi(29)
private class FrontBufferSurface(context: Context, private val scene: WetScene) :
  WetSurface, CanvasFrontBufferedRenderer.Callback<WetToken> {

  override val view = SurfaceView(context).apply {
    setZOrderOnTop(true)
    holder.setFormat(PixelFormat.TRANSLUCENT)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    isFocusable = false
    isClickable = false
  }
  private var renderer: CanvasFrontBufferedRenderer<WetToken>? = CanvasFrontBufferedRenderer(view, this)
  private val lifecycle = object : SurfaceHolder.Callback2 {
    override fun surfaceCreated(holder: SurfaceHolder) = Unit
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
      onReset?.invoke()
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) {
      onReset?.invoke()
    }
    override fun surfaceRedrawNeeded(holder: SurfaceHolder) {
      onReset?.invoke()
    }
  }

  init {
    view.holder.addCallback(lifecycle)
  }

  override val valid: Boolean get() = renderer?.isValid() == true && view.holder.surface?.isValid == true

  override fun render(token: WetToken) {
    renderer?.renderFrontBufferedLayer(token)
  }

  override fun clear() {
    renderer?.cancel()
  }

  override fun release() {
    view.holder.removeCallback(lifecycle)
    renderer?.release(true)
    renderer = null
  }

  override var onReset: (() -> Unit)? = null

  override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: WetToken) {
    scene.draw(canvas, param)
  }

  override fun onFrontBufferedLayerRenderComplete(
    frontBufferedLayerSurfaceControl: SurfaceControlCompat, transaction: SurfaceControlCompat.Transaction,
  ) {
    scene.presented()
  }

  override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<WetToken>) {
    // Ci si arriva solo quando il sistema chiede di ridisegnare la superficie: si mostra lo stesso, finché il foglio
    // non riprende i tratti.
    scene.drawAll(canvas)
  }
}
