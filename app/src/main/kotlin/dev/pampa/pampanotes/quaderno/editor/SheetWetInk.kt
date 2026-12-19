package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.PorterDuff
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
import java.util.concurrent.Executor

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
  /**
   * Su API 33+ traccia il ciclo atomico di handoff:
   * 1. `atomicHandoffEpoch`: `hideForHandoff` ha agganciato `setVisibility(sc, false)` al prossimo draw HWUI;
   *    finché SurfaceFlinger non conferma il commit (`onAtomicHandoffCommitted`) nessun nuovo tratto riparte sullo strato.
   * 2. `atomicClearingEpoch`: dopo il commit HWUI abbiamo invocato `layer.clear()` (`renderer.cancel()`); finché
   *    `ClearRequest` non termina la pulizia GPU del `HardwareBuffer` (evitando flash di vecchi tratti con `syncFence=null`),
   *    eventuali tratti immediati passano dal foglio.
   */
  private var atomicHandoffEpoch = -1
  private var atomicClearingEpoch = -1
  private val guard = WetGuard()
  /** Tracciamento non-allocante dei campioni del tratto corrente: primo mandato, coda in volo e ultimo mandato. */
  private var strokeFirstPosted = 0L
  private var firstPendingPosted = 0L
  private var nextPendingPosted = 0L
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
        if (!hiding && !inAtomicHandoff && handoff.pending.isEmpty()) detach()
      }
    }

  private val inAtomicHandoff: Boolean
    get() = atomicHandoffEpoch >= 0 || atomicClearingEpoch >= 0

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
  private val atomicFallback = Runnable { finishAtomicFallback() }
  private val tick = object : Runnable {
    override fun run() {
      if (handoff.frame()) restore() else sheet.postOnAnimation(this)
    }
  }

  fun attach() {
    if (!allowed || layer != null || !guard.active) return
    val created = WetScene(latency)
    created.activeEpoch = epoch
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
    sheet.removeCallbacks(atomicFallback)
    frame = null
    wet = null
    epoch++
    scene?.activeEpoch = epoch
    scene?.markHandoffCommitted(epoch)
    scene?.latest = null
    handoff.reset()
    hiding = false
    atomicHandoffEpoch = -1
    atomicClearingEpoch = -1
    predictor = null
    strokeFirstPosted = 0L
    firstPendingPosted = 0L
    nextPendingPosted = 0L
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

  private fun post(token: WetToken, strokeForLatest: WetStroke? = null) {
    val layer = layer ?: return
    token.epoch = epoch
    token.seq = ++seq
    if (token.kind == WetToken.DRAW && strokeForLatest != null) {
      scene?.latest = WetScene.Latest(token.seq, token.epoch, token.generation, strokeForLatest)
    }
    tokens++
    layer.render(token)
  }

  /** Un tratto di penna comincia con [event]. `true` se lo disegna lo strato. */
  fun begin(event: MotionEvent, pointer: Int, darkInk: Boolean): Boolean {
    sheet.removeCallbacks(settle)
    val started = start(event, pointer, darkInk)
    // Se questo tratto passa dal foglio, anche quelli finiti che lo strato tiene ancora devono tornarci, subito.
    if (!started && (handoff.pending.isNotEmpty() || tokens > 0)) handoff()
    return started
  }

  private fun start(event: MotionEvent, pointer: Int, darkInk: Boolean): Boolean {
    val layer = layer ?: return false
    val view = sheet.transform ?: return false
    if (!enabled || !layer.valid) return false
    // Finché l'handoff atomico API 33+ o la pulizia GPU del buffer sono in corso, il tratto passa dal foglio:
    // nessun `applyTransactionOnDraw` ritardato può nascondere il tratto nuovo e nessun vecchio tratto può lampeggiare.
    if (inAtomicHandoff) return false
    when (handoff.begin()) {
      WetHandoff.Start.SHEET -> return false
      WetHandoff.Start.CLEAR_THEN_WET -> {
        sheet.removeCallbacks(tick)
        restore()
        if (!enabled || this.layer == null) {
          handoff.dropped()
          return false
        }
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
    strokeFirstPosted = 0L
    firstPendingPosted = 0L
    nextPendingPosted = 0L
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
    val drawn = scene.lastDrawn.received
    if (strokeFirstPosted == 0L) strokeFirstPosted = now
    when {
      firstPendingPosted == 0L || (drawn != 0L && drawn == lastPosted) -> {
        // Coda effettivamente svuotata prima di questo campione: riparte da `now` senza sommare pause ferme.
        firstPendingPosted = now
        nextPendingPosted = 0L
      }
      drawn != 0L && drawn - firstPendingPosted >= 0L -> {
        // Il primo campione in coda è uscito, ma restano campioni successivi in volo: conserva l'età del più vecchio.
        firstPendingPosted = when {
          nextPendingPosted != 0L && nextPendingPosted - drawn > 0L -> nextPendingPosted
          lastPosted != 0L && lastPosted - drawn > 0L -> lastPosted
          else -> now
        }
        nextPendingPosted = if (firstPendingPosted == now) 0L else now
      }
      nextPendingPosted == 0L -> {
        nextPendingPosted = now
      }
    }
    lastPosted = now
    // Il gettone resta piccolo: il tratto è pubblicato atomicamente con seq/epoch/generation prima del render.
    post(WetToken(WetToken.DRAW, null, frame, event?.nanos() ?: 0L, now, generation), next)
  }

  /** Una forma riconosciuta (o lasciata) prende il posto del tratto: si ridisegna tutto. */
  fun replace(stroke: PenStroke) {
    if (frame == null) return
    generation++
    update(stroke, null)
  }

  /**
   * Il tratto è nel documento: lo strato lo tiene finché non passa al foglio.
   * Restituisce `true` solo se il tratto resta effettivamente trattenuto sullo strato bagnato (`stroke.id in pending`);
   * `false` se lo strato era già stato consegnato al foglio o se questo tratto ha innescato subito `handoff()`.
   */
  fun finish(stroke: PenStroke, shapeDropped: Boolean): Boolean {
    val frame = frame ?: return false
    val scene = scene ?: return false
    // A final historical sample can leave a recognized shape without another MOVE.
    if (shapeDropped) generation++
    this.frame = null
    wet = null
    scene.latest = null
    // Quanto era indietro lo schermo al sollevamento: massimo tra il tempo di consegna dell'ultimo campione
    // completato di questo tratto e l'età reale del campione più vecchio ancora in volo (mai le pause ferme).
    val now = System.nanoTime()
    val lastDrawn = scene.lastDrawn
    val drawn = lastDrawn.received
    val completed = if (strokeFirstPosted != 0L && drawn != 0L && drawn - strokeFirstPosted >= 0L) {
      (lastDrawn.at - drawn).coerceAtLeast(0L)
    } else 0L
    val inFlight = when {
      lastPosted == 0L || drawn == lastPosted -> 0L
      firstPendingPosted != 0L && (drawn == 0L || firstPendingPosted - drawn > 0L) -> (now - firstPendingPosted).coerceAtLeast(0L)
      nextPendingPosted != 0L && (drawn == 0L || nextPendingPosted - drawn > 0L) -> (now - nextPendingPosted).coerceAtLeast(0L)
      else -> (now - lastPosted).coerceAtLeast(0L)
    }
    val behind = if (lastPosted == 0L) 0L else maxOf(completed, inFlight)
    strokeFirstPosted = 0L
    firstPendingPosted = 0L
    nextPendingPosted = 0L
    lastPosted = 0L
    latency.strokeEnded()
    val ms = behind / 1_000_000
    QuadernoMetrics.recordWetInk(behind)
    val guardOk = guard.stroke(behind)
    val immediateHandoff = !guardOk || handoff.pending.size + 1 >= MAX_HELD || tokens + 1 >= MAX_TOKENS
    if (guardOk) {
      publish(WetInkStatus.Mode.ACTIVE, ms)
    } else {
      Log.w(WetLatency.TAG, "Lo strato bagnato resta indietro di $ms ms: il tratto torna al foglio")
      publish(WetInkStatus.Mode.FELL_BACK, ms)
    }
    if (immediateHandoff) {
      // Non postiamo un `WetToken.FINISH` morto in volo subito prima dell'handoff: passiamo subito al foglio.
      handoff.finished(stroke.id)
      handoff()
      return false
    }
    post(WetToken(WetToken.FINISH, WetStroke.of(stroke, generation, emptyList()), frame, 0L, now, generation))
    handoff.finished(stroke.id)
    sheet.postDelayed(settle, SETTLE_MS)
    return true
  }

  /** Il tratto non è entrato nel documento (palmo, gesto annullato): sparisce anche dallo strato. */
  fun drop() {
    val frame = frame ?: return
    this.frame = null
    wet = null
    scene?.latest = null
    strokeFirstPosted = 0L
    firstPendingPosted = 0L
    nextPendingPosted = 0L
    lastPosted = 0L
    // ParamQueue keeps DROP and the earlier DRAW tokens even when nothing was committed.
    if (tokens + 1 >= MAX_TOKENS) {
      handoff()
      return
    }
    post(WetToken(WetToken.DROP, null, frame, 0L, System.nanoTime(), generation))
    handoff.dropped()
    sheet.postDelayed(settle, SETTLE_MS)
  }

  /**
   * Tutto passa al foglio, nello stesso fotogramma in cui lo strato esce dallo schermo: prima di un altro gesto, di
   * uno zoom, di un cambio di pagina o di strumento, quando qualcosa compare sopra il foglio, e dopo una pausa.
   */
  fun handoff(immediate: Boolean = false) {
    sheet.removeCallbacks(settle)
    val layer = layer
    frame = null
    wet = null
    scene?.latest = null
    strokeFirstPosted = 0L
    firstPendingPosted = 0L
    nextPendingPosted = 0L
    lastPosted = 0L
    if (layer == null) {
      handoff.hide()
      return
    }
    if (immediate && inAtomicHandoff) {
      finishAtomicFallback()
      return
    }
    if (!handoff.hide(queued = tokens > 0)) {
      if (!enabled && !hiding && !inAtomicHandoff) detach()
      return
    }
    epoch++
    val handoffEpoch = epoch
    scene?.activeEpoch = handoffEpoch
    val canDrawNextFrame = !immediate && sheet.isAttachedToWindow && sheet.isShown && sheet.windowVisibility == View.VISIBLE
    if (canDrawNextFrame && layer.hideForHandoff(sheet, handoffEpoch) { onAtomicHandoffCommitted(handoffEpoch) }) {
      atomicHandoffEpoch = handoffEpoch
      atomicClearingEpoch = -1
      sheet.removeCallbacks(tick)
      sheet.removeCallbacks(atomicFallback)
      sheet.postDelayed(atomicFallback, ATOMIC_TIMEOUT_MS)
      sheet.invalidate()
      return
    }
    if (immediate) {
      // La vista sta sparendo (es. onVisibilityAggregated(false)): HWUI non disegnerà subito, puliamo subito.
      scene?.markHandoffCommitted(handoffEpoch)
      tokens = 0
      atomicHandoffEpoch = -1
      atomicClearingEpoch = -1
      sheet.removeCallbacks(tick)
      sheet.removeCallbacks(atomicFallback)
      handoff.reset()
      layer.clear()
      if (!enabled) detach()
      return
    }
    val metrics = sheet.resources.displayMetrics
    layer.view.translationX = metrics.widthPixels * 2f
    layer.view.translationY = metrics.heightPixels * 2f
    hiding = true
    sheet.invalidate()
    sheet.postOnAnimation(tick)
  }

  /**
   * Conferma SurfaceFlinger che il frame HWUI di `NotebookSheet` e `setVisibility(frontSC, false)` sono andati in onda
   * insieme: ora possiamo svuotare in sicurezza il front buffer GPU senza mai far sparire i tratti né lasciarli sporchi.
   */
  private fun onAtomicHandoffCommitted(committedEpoch: Int) {
    if (atomicHandoffEpoch != committedEpoch) return
    val currentLayer = layer ?: return
    atomicHandoffEpoch = -1
    atomicClearingEpoch = committedEpoch
    scene?.markHandoffCommitted(committedEpoch)
    tokens = 0
    currentLayer.clear {
      sheet.post { onAtomicClearCompleted(committedEpoch) }
    }
  }

  private fun onAtomicClearCompleted(clearedEpoch: Int) {
    if (atomicClearingEpoch != clearedEpoch) return
    sheet.removeCallbacks(atomicFallback)
    atomicClearingEpoch = -1
    handoff.reset()
    if (!enabled) detach()
  }

  /** Paracadute se il sistema scarta `applyTransactionOnDraw` (es. finestra sospesa): sblocca sempre lo strato. */
  private fun finishAtomicFallback() {
    sheet.removeCallbacks(atomicFallback)
    if (!inAtomicHandoff) return
    val currentLayer = layer
    atomicHandoffEpoch = -1
    atomicClearingEpoch = -1
    epoch++
    scene?.activeEpoch = epoch
    scene?.markHandoffCommitted(epoch)
    scene?.latest = null
    tokens = 0
    handoff.reset()
    currentLayer?.clear()
    if (!enabled) detach()
  }

  /** La superficie è stata rifatta (o la sta ridisegnando il sistema): i tratti tornano al foglio, lo strato riparte. */
  private fun surfaceReset() {
    if (inAtomicHandoff) finishAtomicFallback() else handoff()
  }

  private fun restore() {
    val layer = layer ?: return
    epoch++
    scene?.activeEpoch = epoch
    scene?.markHandoffCommitted(epoch)
    scene?.latest = null
    tokens = 0
    layer.clear()
    atomicHandoffEpoch = -1
    atomicClearingEpoch = -1
    sheet.removeCallbacks(atomicFallback)
    if (hiding) {
      layer.view.translationX = 0f
      layer.view.translationY = 0f
      hiding = false
    }
    // Spento dal ripiego o disabilitato dall'esterno: superficie e thread se ne vanno.
    if (!enabled) detach()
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
    /** Tempo massimo d'attesa per `addTransactionCommittedListener` + `ClearRequest` prima del ripristino di sicurezza. */
    const val ATOMIC_TIMEOUT_MS = 250L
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
  /**
   * Su API 33+ nasconde lo strato front-buffer nella stessa transazione SurfaceFlinger del prossimo disegno HWUI di
   * [hostView] (`commitTransactionOnDraw`), marcando subito [handoffEpoch] come committata sul thread Binder e
   * notificando [onCommitted] sul thread principale.
   * Restituisce `false` dove non supportato (API 29–32 o prove JVM): il chiamante ripiega sullo spostamento fuori schermo.
   */
  fun hideForHandoff(hostView: View, handoffEpoch: Int, onCommitted: () -> Unit): Boolean = false
  /** Svuota lo strato (già nascosto) e lascia andare i gettoni che graphics-core teneva; invoca [onCleared] a fine GPU clear. */
  fun clear(onCleared: (() -> Unit)? = null)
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
  @Volatile private var frontControl: SurfaceControlCompat? = null
  @Volatile private var pendingClearCallback: (() -> Unit)? = null
  @Volatile private var activeClearSeq = 0L
  private var clearSeqGen = 0L
  /** Toccato solo sul `CanvasRenderThread` (FIFO): conferma la sequenza del gettone sentinella `CLEAR_ACK` dopo `ClearRequest`. */
  private var completedClearSeq = 0L
  private var lastSurfaceWidth = 0
  private var lastSurfaceHeight = 0
  private var lastSurfaceFormat = 0
  private var lastDisplayRotation = -1
  private val lifecycle = object : SurfaceHolder.Callback2 {
    override fun surfaceCreated(holder: SurfaceHolder) = Unit
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
      val rotation = view.display?.rotation ?: -1
      val hadSurface = lastSurfaceWidth > 0 && lastSurfaceHeight > 0
      val changed = lastSurfaceWidth != width || lastSurfaceHeight != height ||
        lastSurfaceFormat != format || lastDisplayRotation != rotation
      lastSurfaceWidth = width
      lastSurfaceHeight = height
      lastSurfaceFormat = format
      lastDisplayRotation = rotation
      if (hadSurface && changed) {
        frontControl = null
        activeClearSeq = 0L
        pendingClearCallback = null
        onReset?.invoke()
      }
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) {
      frontControl = null
      activeClearSeq = 0L
      pendingClearCallback = null
      lastSurfaceWidth = 0
      lastSurfaceHeight = 0
      lastSurfaceFormat = 0
      lastDisplayRotation = -1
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

  override fun hideForHandoff(hostView: View, handoffEpoch: Int, onCommitted: () -> Unit): Boolean {
    if (Build.VERSION.SDK_INT < 33 || !hostView.isAttachedToWindow) return false
    val root = hostView.rootSurfaceControl ?: return false
    val sc = frontControl?.takeIf { it.isValid() } ?: return false
    val mainExec = hostView.context.mainExecutor
    return runCatching {
      SurfaceControlCompat.Transaction()
        .setVisibility(sc, false)
        .addTransactionCommittedListener(
          DIRECT_EXECUTOR,
          object : SurfaceControlCompat.TransactionCommittedListener {
            override fun onTransactionCommitted() {
              // Aggiorna subito sul thread Binder di SurfaceFlinger (zero latenza Looper Main) così nessun
              // `onBufferReady` in volo può ri-mostrare il front buffer sopra un foglio già spostato o un dialog.
              scene.markHandoffCommitted(handoffEpoch)
              mainExec.execute(onCommitted)
            }
          },
        )
        .commitTransactionOnDraw(root)
      true
    }.getOrDefault(false)
  }

  override fun clear(onCleared: (() -> Unit)?) {
    val r = renderer
    if (r == null || !valid) {
      activeClearSeq = 0L
      pendingClearCallback = null
      r?.cancel()
      onCleared?.invoke()
      return
    }
    val seq = if (onCleared != null) ++clearSeqGen else 0L
    activeClearSeq = seq
    pendingClearCallback = onCleared
    r.cancel()
    if (onCleared != null) {
      // Sentinella FIFO accodata subito dopo `ClearRequest`: garantisce la conferma anche se `cancel()` ha annullato
      // un `DrawParamRequest` già in volo su GPU (dove `onFrameCancelled` salta `onBufferReady`).
      val ack = WetToken(WetToken.CLEAR_ACK, null, EMPTY_WET_FRAME, 0L, 0L, 0).apply {
        epoch = scene.activeEpoch
        this.seq = seq
      }
      r.renderFrontBufferedLayer(ack)
    }
  }

  override fun release() {
    frontControl = null
    activeClearSeq = 0L
    pendingClearCallback = null
    lastSurfaceWidth = 0
    lastSurfaceHeight = 0
    lastSurfaceFormat = 0
    lastDisplayRotation = -1
    view.holder.removeCallback(lifecycle)
    renderer?.release(true)
    renderer = null
  }

  override var onReset: (() -> Unit)? = null

  override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: WetToken) {
    if (param.kind == WetToken.CLEAR_ACK) {
      completedClearSeq = param.seq
      return
    }
    completedClearSeq = 0L
    scene.draw(canvas, param)
  }

  override fun onFrontBufferedLayerRenderComplete(
    frontBufferedLayerSurfaceControl: SurfaceControlCompat, transaction: SurfaceControlCompat.Transaction,
  ) {
    val ackSeq = completedClearSeq
    completedClearSeq = 0L
    frontControl = frontBufferedLayerSurfaceControl
    if (scene.shouldHideLayer()) {
      // Prima del commit HWUI lasciamo il front buffer visibile (lo nasconderà `commitTransactionOnDraw` in sync col
      // foglio); dopo il commit HWUI teniamo il layer nascosto e notifichiamo la fine effettiva di `ClearRequest`+`CLEAR_ACK`.
      if (scene.isHandoffCommitted()) {
        transaction.setVisibility(frontBufferedLayerSurfaceControl, false)
        if (ackSeq != 0L && ackSeq == activeClearSeq) {
          val cb = pendingClearCallback
          if (cb != null) {
            pendingClearCallback = null
            cb()
          }
        }
      }
    } else {
      scene.presented()
    }
  }

  override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<WetToken>) {
    // Lo strato multi-buffer non deve mai fissare tratti: i tratti finiti vivono sul foglio e quelli bagnati solo sul
    // front buffer. Pulirlo sempre evita tratti fantasma permanenti dopo `surfaceRedrawNeeded`.
    canvas.drawColor(0, PorterDuff.Mode.CLEAR)
  }

  private companion object {
    val DIRECT_EXECUTOR = Executor { it.run() }
    val EMPTY_WET_FRAME = WetFrame(Matrix(), RectF(), false, emptyList())
  }
}
