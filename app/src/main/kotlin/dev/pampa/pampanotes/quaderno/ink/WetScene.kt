package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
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
) {
  var epoch = 0
  var seq = 0L

  companion object {
    const val DRAW = 0
    const val FINISH = 1
    const val DROP = 2
  }
}

/**
 * D40 · Quello che lo strato bagnato mostra, disegnato sul thread di graphics-core (o, nelle prove, su una bitmap).
 * Pulisce e ridisegna solo l'area che cambia: i tratti finiti che la toccano (con la geometria tenuta), i soli tratti
 * del tratto in corso che ci passano, poi toglie i nastri coprenti.
 */
internal class WetScene(private val latency: WetLatency) {
  private class Held(val stroke: PenStroke, val bounds: RectF)

  private val ink = NotebookInkRenderer()
  private val held = ArrayList<Held>()
  private var drawn: WetStroke? = null
  private var drawnEpoch = 0
  private var lastFrame: WetFrame? = null
  private val area = RectF()
  private val screen = RectF()
  private val cleared = RectF()
  private val inverse = Matrix()
  private val box = Rect()
  private val clip = Rect()
  private var pendingReceived = 0L
  private var pendingEvent = 0L

  /** Per le prove: le geometrie costruite dal disegnatore dello strato. */
  internal val geometryBuilds: Int get() = ink.geometryBuilds

  /** Il tratto in corso, con la coda: lo scrive il thread principale prima di chiedere il disegno. */
  @Volatile var latest: WetStroke? = null
  /** L'ultimo disegno chiesto: se il thread è indietro, quelli prima si saltano. */
  @Volatile var newest = 0L
  /** Consegna dell'ultimo punto arrivato sullo schermo, e quando il suo buffer è stato consegnato. */
  @Volatile var drawnReceived = 0L
    private set
  @Volatile var drawnAt = 0L
    private set

  fun draw(canvas: Canvas, token: WetToken) {
    // Un disegno superato da uno più nuovo non serve: il prossimo copre anche la sua area.
    if (token.kind == WetToken.DRAW && token.seq != newest && token.epoch == drawnEpoch) return
    if (token.epoch != drawnEpoch) {
      drawnEpoch = token.epoch
      held.clear()
      drawn = null
      ink.forgetKept()
      canvas.drawColor(0, PorterDuff.Mode.CLEAR)
    }
    val frame = token.frame
    lastFrame = frame
    val next = when (token.kind) {
      WetToken.DRAW -> latest ?: return
      WetToken.FINISH -> token.stroke
      else -> null
    }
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
        // Si ridisegna tutto quello che tocca l'area davvero pulita, in coordinate del foglio.
        cleared.set(box)
        if (frame.matrix.invert(inverse)) inverse.mapRect(cleared) else cleared.set(area)
        val saved = canvas.save()
        try {
          canvas.clipRect(box)
          canvas.drawColor(0, PorterDuff.Mode.CLEAR)
          canvas.clipRect(frame.clip)
          for (stroke in held) if (RectF.intersects(stroke.bounds, cleared)) ink.drawKept(canvas, stroke.stroke, frame.matrix, frame.dark)
          if (next != null) {
            when {
              // Il tratto finito resta sullo strato: la sua geometria si tiene per i disegni che seguono.
              token.kind == WetToken.FINISH -> ink.drawKept(canvas, next.stroke, frame.matrix, frame.dark)
              next.stroke.nativeShape() -> ink.drawLive(canvas, next.stroke, frame.matrix, frame.dark)
              else -> ink.drawLive(canvas, next.stroke, frame.matrix, frame.dark, runsTouching(next.stroke, cleared))
            }
          }
          for (tape in frame.masks) ink.cover(canvas, tape, frame.matrix)
        } finally {
          canvas.restoreToCount(saved)
        }
      }
    }
    when (token.kind) {
      WetToken.DRAW -> {
        drawn = next
        pendingReceived = token.receivedNanos
        pendingEvent = token.eventNanos
      }
      WetToken.FINISH -> {
        drawn = null
        if (next != null) held += Held(next.stroke, RectF().also { WetStroke.bounds(next.stroke, 0, it) })
      }
      else -> drawn = null
    }
  }

  /** Il buffer con gli ultimi disegni è stato consegnato al compositore: qui finisce la misura della latenza. */
  fun presented() {
    val received = pendingReceived
    if (received == 0L) return
    pendingReceived = 0L
    val done = System.nanoTime()
    drawnReceived = received
    drawnAt = done
    if (pendingEvent > 0L) latency.drawn(pendingEvent, received, done)
  }

  /**
   * Tutto quello che lo strato mostra, su un foglio pulito: per lo strato multi-buffer che graphics-core mostra quando
   * il sistema chiede di ridisegnare la superficie, così i tratti non spariscono prima di passare al foglio.
   */
  fun drawAll(canvas: Canvas) {
    canvas.drawColor(0, PorterDuff.Mode.CLEAR)
    val frame = lastFrame ?: return
    val saved = canvas.save()
    try {
      canvas.clipRect(frame.clip)
      for (stroke in held) ink.drawKept(canvas, stroke.stroke, frame.matrix, frame.dark)
      drawn?.let { ink.drawLive(canvas, it.stroke, frame.matrix, frame.dark) }
      for (tape in frame.masks) ink.cover(canvas, tape, frame.matrix)
    } finally {
      canvas.restoreToCount(saved)
    }
  }

  private companion object {
    /** I pixel di sfumatura oltre l'ingombro calcolato. */
    const val EDGE = 2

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
