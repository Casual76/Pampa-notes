package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.floor

/** Trasformazione, area del foglio sullo schermo, tema e nastri coprenti di un tratto: fissi finché dura. */
internal class WetFrame(val matrix: Matrix, val clip: RectF, val dark: Boolean, val masks: List<PenStroke>)

/**
 * D40 · Un disegno chiesto allo strato. graphics-core tiene ogni gettone finché lo strato non si svuota
 * (`ParamQueue`), quindi resta di dimensione costante: un disegno legge il tratto in corso da [WetScene.latest], e solo
 * la fine di un tratto porta il tratto finito ([stroke]), che è lo stesso oggetto del documento.
 */
internal class WetToken(
  val kind: Int,
  val stroke: WetStroke?,
  val frame: WetFrame,
  val eventNanos: Long,
  val receivedNanos: Long,
  val generation: Int = 0,
) {
  var epoch = 0
  var seq = 0L

  companion object {
    const val DRAW = 0
    const val FINISH = 1
    const val DROP = 2
    /** Gettone sentinella FIFO accodato dopo `renderer.cancel()` per confermare la fine effettiva di `ClearRequest`. */
    const val CLEAR_ACK = 3
  }
}

/**
 * D40 · Quello che lo strato bagnato mostra, disegnato sul thread di graphics-core (o, nelle prove, su una bitmap).
 * Su hardware (API 29+) compone l'area sporca in un RenderNode fuori schermo e la trasferisce sul front buffer con un
 * solo passaggio `BlendMode.SRC`, così lo scanout del pannello non legge mai un rettangolo azzerato a metà disegno.
 */
internal class WetScene(private val latency: WetLatency) {
  private class Held(val stroke: PenStroke, val bounds: RectF)

  /** Istantanea atomica del tratto in corso: impedisce a un gettone di un tratto vecchio di leggere il tratto nuovo. */
  internal class Latest(val seq: Long, val epoch: Int, val generation: Int, val stroke: WetStroke)

  private val ink = NotebookInkRenderer()
  private val held = ArrayList<Held>()
  // Only the render thread accesses the stroke. Handoff swaps the entire epoch, so an
  // in-flight callback can finish but cannot republish its old sample buffer into the new one.
  private class Preview(val epoch: Int) {
    var drawn: WetStroke? = null
    var pendingReceived = 0L
    var pendingEvent = 0L
  }
  @Volatile private var preview = Preview(0)
  private var drawnEpoch = -1
  private val area = RectF()
  private val screen = RectF()
  private val cleared = RectF()
  private val inverse = Matrix()
  private val box = Rect()
  private val clip = Rect()
  /** Compositing atomico `SRC`: compone l'area sporca fuori schermo (già trasparente) e la copia sul front buffer in un solo passaggio. */
  private val srcLayerPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }

  /** Per le prove: le geometrie costruite dal disegnatore dello strato. */
  internal val geometryBuilds: Int get() = ink.geometryBuilds

  /** Il tratto in corso, pubblicato atomicamente con seq/epoch/generation dal thread principale. */
  @Volatile var latest: Latest? = null
  /** Epoca corrente valida: incrementata sul thread principale a ogni handoff/reset così gettoni vecchi non si mostrano. */
  var activeEpoch: Int
    get() = preview.epoch
    set(value) {
      if (value != preview.epoch) preview = Preview(value)
    }
  /** Ultima epoca il cui handoff HWUI è stato confermato da SurfaceFlinger (monotonica, aggiornabile dal thread Binder). */
  private val handoffCommittedEpoch = AtomicInteger(-1)
  /** Ultima epoca effettivamente disegnata sul front buffer; se diversa da [activeEpoch] lo strato resta nascosto. */
  @Volatile var visibleEpoch: Int = -1
    private set
  /** Coppia atomica consegna/completamento dell'ultimo fotogramma consegnato al compositore. */
  internal class Drawn(val received: Long, val at: Long)

  /** Ultimo punto arrivato sullo schermo e quando il suo buffer è stato consegnato (pubblicazione atomica). */
  @Volatile var lastDrawn: Drawn = Drawn(0L, 0L)
    private set

  /** Vero quando la transazione del front buffer appartiene a un'epoca non più attiva (dopo handoff/clear). */
  fun shouldHideLayer(): Boolean = visibleEpoch != activeEpoch

  /** Registra in modo monotonico il commit HWUI su SurfaceFlinger (una callback tardiva non fa mai regredire l'epoca). */
  fun markHandoffCommitted(epoch: Int) {
    while (true) {
      val current = handoffCommittedEpoch.get()
      if (current >= epoch) return
      if (handoffCommittedEpoch.compareAndSet(current, epoch)) return
    }
  }

  /** Vero quando l'handoff dell'epoca corrente è già stato committato da HWUI su SurfaceFlinger. */
  fun isHandoffCommitted(): Boolean = handoffCommittedEpoch.get() >= activeEpoch

  fun draw(canvas: Canvas, token: WetToken) {
    if (token.kind == WetToken.CLEAR_ACK) return
    // Un gettone di un'epoca già consegnata al foglio non deve mai ridisegnare né rendere visibile lo strato.
    val current = preview
    if (token.epoch != current.epoch) return
    val next: WetStroke? = when (token.kind) {
      WetToken.DRAW -> {
        val snap = latest ?: return
        if (token.seq != snap.seq || token.epoch != snap.epoch || token.generation != snap.generation) return
        snap.stroke
      }
      WetToken.FINISH -> token.stroke
      else -> null
    }
    if (token.epoch != drawnEpoch) {
      drawnEpoch = token.epoch
      held.clear()
      ink.forgetKept()
      ink.resetLiveNative()
      canvas.drawColor(0, PorterDuff.Mode.CLEAR)
    }
    val frame = token.frame
    area.setEmpty()
    if (next != null) WetStroke.damage(current.drawn, next, area)
    else current.drawn?.let { WetStroke.bounds(it.stroke, 0, area) }
    if (!area.isEmpty) {
      frame.matrix.mapRect(screen, area)
      box.set(floor(screen.left).toInt() - EDGE, floor(screen.top).toInt() - EDGE,
        ceil(screen.right).toInt() + EDGE, ceil(screen.bottom).toInt() + EDGE)
      clip.set(floor(frame.clip.left).toInt(), floor(frame.clip.top).toInt(),
        ceil(frame.clip.right).toInt(), ceil(frame.clip.bottom).toInt())
      if (box.intersect(clip)) {
        // Si ridisegna tutto quello che tocca l'area davvero pulita, in coordinate del foglio.
        cleared.set(box)
        if (frame.matrix.invert(inverse)) inverse.mapRect(cleared) else cleared.set(area)
        drawRegionAtomic(canvas, frame, token.kind, next)
      }
    }
    when (token.kind) {
      WetToken.DRAW -> {
        current.drawn = next
        current.pendingReceived = token.receivedNanos
        current.pendingEvent = token.eventNanos
      }
      WetToken.FINISH -> {
        current.drawn = null
        ink.resetLiveNative()
        if (next != null) held += Held(next.stroke, RectF().also { WetStroke.bounds(next.stroke, 0, it) })
      }
      else -> {
        current.drawn = null
        current.pendingReceived = 0L
        current.pendingEvent = 0L
        ink.resetLiveNative()
      }
    }
    if (current === preview) {
      visibleEpoch = token.epoch
    }
  }

  private fun drawRegionAtomic(canvas: Canvas, frame: WetFrame, kind: Int, next: WetStroke?) {
    val clipSaved = canvas.save()
    try {
      canvas.clipRect(box)
      val pixels = box.width().toLong() * box.height().toLong()
      if (pixels <= MAX_ATOMIC_LAYER_PIXELS) {
        // Su rettangoli locali `saveLayer(..., SRC)` nasce già trasparente e copia sul front buffer in un unico passaggio
        // atomico (zero rettangoli vuoti allo scanout e sicuro anche in batch multi-gettone su RecordingCanvas).
        val layerSaved = canvas.saveLayer(
          box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), srcLayerPaint,
        )
        try {
          paintRegionContents(canvas, frame, kind, next)
        } finally {
          canvas.restoreToCount(layerSaved)
        }
      } else {
        // Su aree molto grandi (es. raddrizzamento forma o DROP su tutta la pagina) evitiamo un FBO offscreen multi-MB
        // che su TBDR potrebbe superare la soglia di latenza di WetGuard: pulizia e disegno restano in tile GMEM.
        canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        paintRegionContents(canvas, frame, kind, next)
      }
    } finally {
      canvas.restoreToCount(clipSaved)
    }
  }

  private fun paintRegionContents(canvas: Canvas, frame: WetFrame, kind: Int, next: WetStroke?) {
    canvas.clipRect(frame.clip)
    for (stroke in held) if (RectF.intersects(stroke.bounds, cleared)) ink.drawKept(canvas, stroke.stroke, frame.matrix, frame.dark)
    if (next != null) {
      when {
        // Il tratto finito resta sullo strato: la sua geometria si tiene per i disegni che seguono.
        kind == WetToken.FINISH -> ink.drawKept(canvas, next.stroke, frame.matrix, frame.dark)
        next.isNativeShape -> ink.drawLiveWet(canvas, next.stroke, next.real, next.generation, frame.matrix, frame.dark)
        else -> ink.drawLive(canvas, next.stroke, frame.matrix, frame.dark, runsTouching(next.stroke, cleared))
      }
    }
    for (tape in frame.masks) ink.cover(canvas, tape, frame.matrix)
  }

  /** Il buffer con gli ultimi disegni è stato consegnato al compositore: qui finisce la misura della latenza. */
  fun presented() {
    val current = preview
    val received = current.pendingReceived
    if (received == 0L) return
    current.pendingReceived = 0L
    val done = System.nanoTime()
    lastDrawn = Drawn(received, done)
    if (current.pendingEvent > 0L) latency.drawn(current.pendingEvent, received, done)
  }

  private companion object {
    /** I pixel di sfumatura oltre l'ingombro calcolato. */
    const val EDGE = 4
    /** Oltre ~256×256 px evitiamo un FBO scratch offscreen per restare sotto il budget di latenza TBDR. */
    const val MAX_ATOMIC_LAYER_PIXELS = 65_536L

    /** I tratti (sequenze di segmenti) che passano nell'area, con la punta più larga: gli altri non la toccano. */
    fun runsTouching(stroke: PenStroke, area: RectF): List<IntRange> {
      val p = stroke.points
      if (p.size == 1) return listOf(0..0)
      val pad = stroke.width * WetStroke.REACH
      val runs = ArrayList<IntRange>()
      var start = -1
      for (i in 0 until p.size - 1) {
        val inside = minOf(p.x(i), p.x(i + 1)) - pad <= area.right && maxOf(p.x(i), p.x(i + 1)) + pad >= area.left &&
          minOf(p.y(i), p.y(i + 1)) - pad <= area.bottom && maxOf(p.y(i), p.y(i + 1)) + pad >= area.top
        if (inside && start < 0) start = i
        if (!inside && start >= 0) {
          runs += start..i
          start = -1
        }
      }
      if (start >= 0) runs += start until p.size
      return runs
    }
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
