package dev.pampa.pampanotes.quaderno.ink

import android.graphics.RectF
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.max
import kotlin.math.min

/**
 * D40 · Il tratto «bagnato», quello che la penna sta ancora scrivendo: i punti veri più una coda prevista. La coda vive
 * solo sullo strato a bassa latenza e cambia a ogni evento; il documento riceve sempre e solo [committed].
 */
internal class WetStroke private constructor(
  /** Il tratto com'è davvero, senza coda. */
  private val source: PenStroke,
  /** Quello che si disegna: [source] seguito dalla coda. */
  val stroke: PenStroke,
  val real: Int,
  /** Cambia quando il tratto viene sostituito (una forma riconosciuta), non quando si allunga. */
  val generation: Int,
  /** H4 · Risultato pre-calcolato di `stroke.nativeShape()` per evitare 3 scansioni O(N) per fotogramma. */
  val isNativeShape: Boolean,
) {
  fun committed() = source

  /** Un punto previsto: posizione sul foglio, millisecondi dopo l'ultimo punto vero, pressione se prevista. */
  class Tip(val x: Float, val y: Float, val afterMs: Int, val pressure: Float?)

  companion object {
    /** Quanti punti prima della fine si ridisegnano: la punta e la resa nativa ritoccano l'ultimo tratto. */
    const val REDRAW_BACK = 8
    /** La punta più larga (pressione, inclinazione e coda prevista) resta entro il margine dell'indice (2× spessore). */
    const val REACH = 2.0f

    fun of(stroke: PenStroke, generation: Int, tail: List<Tip>): WetStroke {
      val p = stroke.points
      val baseNative = stroke.nativeShape()
      // La coda non deve cambiare la resa del tratto (nativa fino a 512 punti, Path oltre): quella la decide il vero.
      // L3 · Anche oltre la resa nativa limita la coda entro `InkPoints.MAX_POINTS`.
      val room = (if (baseNative) NATIVE_POINTS else InkPoints.MAX_POINTS) - p.size
      val tips = if (room < tail.size) tail.take(room.coerceAtLeast(0)) else tail
      if (tips.isEmpty()) return WetStroke(stroke, stroke, p.size, generation, baseNative)
      val last = p.size - 1
      val builder = InkPoints.Builder(tips.size)
      var time = p.timeMs(last)
      var combinedNative = baseNative
      var prevX = p.x(last)
      var prevY = p.y(last)
      var moved = baseNative
      for (tip in tips) {
        val nextTime = (p.timeMs(last) + tip.afterMs.coerceAtLeast(0)).coerceAtLeast(time).coerceAtMost(MAX_TIME)
        if (nextTime - time > 1000) combinedNative = false
        if (tip.x != prevX || tip.y != prevY) moved = true
        time = nextTime
        prevX = tip.x
        prevY = tip.y
        builder.add(tip.x, tip.y, time, tip.pressure?.coerceIn(0f, 1f) ?: p.pressure(last), p.tilt(last), p.orientation(last))
      }
      val combined = stroke.copy(points = p.withTail(builder.buildOwned()))
      val finalNative = if (baseNative) {
        combinedNative
      } else if (p.size == 1 && stroke.brush == Brush.MONOLINE &&
        combined.points.size in 2..NATIVE_POINTS && moved) {
        combined.nativeShape()
      } else {
        false
      }
      return WetStroke(stroke, combined, p.size, generation, finalNative)
    }

    /**
     * L'area del foglio da ripulire e ridisegnare passando da [previous] a [next]: la fine del tratto con la vecchia e
     * la nuova coda, oppure tutto quello che occupavano i due quando il tratto è stato sostituito.
     */
    fun damage(previous: WetStroke?, next: WetStroke, out: RectF) {
      out.setEmpty()
      if (previous == null) {
        bounds(next.stroke, 0, out)
        return
      }
      val start = max(0, min(previous.real, next.real) - 1 - REDRAW_BACK)
      val from = if (previous.generation != next.generation || previous.source.id != next.source.id ||
        !samePrefix(previous.source.points, next.source.points, start) ||
        previous.isNativeShape != next.isNativeShape) 0 else start
      bounds(previous.stroke, from, out)
      bounds(next.stroke, from, out)
    }

    /**
     * Un tratto che si allunga ha gli stessi punti di prima; una forma riconosciuta (o lasciata) ne ha altrettanti in
     * posizioni diverse. Bastano l'inizio, il mezzo e il punto da cui si ridisegnerebbe.
     */
    private fun samePrefix(a: InkPoints, b: InkPoints, until: Int): Boolean {
      if (until >= a.size || until >= b.size) return a.size == b.size || until == 0
      for (i in intArrayOf(0, until / 2, until)) if (a.x(i) != b.x(i) || a.y(i) != b.y(i)) return false
      return true
    }

    /** Unisce a [out] l'ingombro dei punti da [from] in poi, con la punta più larga possibile. */
    fun bounds(stroke: PenStroke, from: Int, out: RectF) {
      val p = stroke.points
      if (from >= p.size) return
      var left = p.x(from)
      var top = p.y(from)
      var right = left
      var bottom = top
      for (i in from + 1 until p.size) {
        left = min(left, p.x(i))
        top = min(top, p.y(i))
        right = max(right, p.x(i))
        bottom = max(bottom, p.y(i))
      }
      val pad = stroke.width * REACH
      out.union(left - pad, top - pad, right + pad, bottom + pad)
    }

    private const val MAX_TIME = 16_777_215
  }
}

/** Il limite oltre cui [NotebookInkRenderer] passa dalla resa nativa di androidx.ink al Path. */
internal const val NATIVE_POINTS = 512

/**
 * La resa nativa vale per la monolinea tra 2 e [NATIVE_POINTS] punti, senza pause oltre il secondo e con un
 * movimento. Per il pennello il profilo di AndroidX ha larghezze diverse da quelle della gomma e della stampa.
 * Usa quindi la stessa sagoma a pressione sullo strato bagnato, sul foglio e in uscita.
 */
internal fun PenStroke.nativeShape(): Boolean {
  if (brush != Brush.MONOLINE) return false
  val p = points
  if (p.size !in 2..NATIVE_POINTS) return false
  var moved = false
  for (i in 1 until p.size) {
    if (p.timeMs(i) - p.timeMs(i - 1) > 1000) return false
    if (p.x(i) != p.x(i - 1) || p.y(i) != p.y(i - 1)) moved = true
  }
  return moved
}

/**
 * D40 · Chi mostra un tratto appena finito. Mentre si scrive, i tratti finiti restano sullo strato bagnato e il foglio
 * li salta ([pending]); alla prima pausa (o a qualunque altro gesto, zoom, cambio di pagina) passano al foglio nello
 * stesso fotogramma in cui lo strato si sposta fuori schermo, come fa androidx.ink sotto Android 13. Lo strato si
 * svuota solo dopo [HANDOFF_FRAMES] fotogrammi, quando quel fotogramma è certamente sullo schermo; un tratto che
 * comincia prima di [EARLY_FRAMES] passa dal foglio, dopo svuota lo strato e lo riprende subito.
 */
internal class WetHandoff {
  enum class Start { WET, CLEAR_THEN_WET, SHEET }

  private val held = LinkedHashSet<String>()
  val pending: Set<String> get() = held
  private var active = false
  private var hidden = false
  private var frames = 0

  val ready: Boolean get() = !hidden

  fun begin(): Start {
    val start = when {
      !hidden -> Start.WET
      frames >= EARLY_FRAMES -> Start.CLEAR_THEN_WET.also { hidden = false }
      else -> return Start.SHEET
    }
    active = true
    return start
  }

  /** Il tratto bagnato è nel documento e resta sullo strato finché non si passa la mano. */
  fun finished(id: String) {
    active = false
    held.add(id)
  }

  /** Il tratto bagnato è stato annullato (palmo, gesto interrotto): lo strato lo cancella da solo. */
  fun dropped() {
    active = false
  }

  /** Consegna tutto al foglio. `true` se lo strato teneva qualcosa e va spostato fuori schermo in questo fotogramma. */
  fun hide(queued: Boolean = false): Boolean {
    if (hidden || (held.isEmpty() && !active && !queued)) {
      held.clear()
      active = false
      return false
    }
    held.clear()
    active = false
    hidden = true
    frames = 0
    return true
  }

  /** Lo strato è stato rifatto da capo (finestra chiusa e riaperta). */
  fun reset() {
    held.clear()
    active = false
    hidden = false
    frames = 0
  }

  /** Un fotogramma dopo lo spostamento. `true` quando lo strato si può svuotare e rimettere al suo posto. */
  fun frame(): Boolean {
    if (!hidden) return false
    if (++frames < HANDOFF_FRAMES) return false
    hidden = false
    return true
  }

  companion object {
    const val EARLY_FRAMES = 3
    const val HANDOFF_FRAMES = 5
  }
}

/**
 * D40 · Lo strato bagnato deve arrivare prima del foglio. Dove non c'è un front buffer vero (l'emulatore software, un
 * dispositivo senza `USAGE_FRONT_BUFFER`) graphics-core copia il buffer a ogni disegno e può restare indietro di
 * secondi: allora il tratto torna al foglio, com'era prima. Un tratto lento si perdona (il primo, con il JIT); due di
 * fila oltre [LIMIT_NANOS] spengono lo strato. Dopo [RETRY_AFTER] tratti disegnati dal foglio, o alla ripresa
 * dell'app, lo si riprova: un tratto lento lo rispegne subito, uno veloce lo tiene acceso.
 */
internal class WetGuard(private val limitNanos: Long = LIMIT_NANOS) {
  private var slow = 0
  private var resting = 0
  val strikes: Int get() = slow
  var active = true
    private set

  /** Quanto era indietro lo schermo al sollevamento della penna. `false` quando lo strato va spento. */
  fun stroke(behindNanos: Long): Boolean {
    slow = if (behindNanos > limitNanos) slow + 1 else 0
    if (slow >= STRIKES) active = false
    return active
  }

  /** Un tratto disegnato dal foglio mentre lo strato è spento. `true` quando è ora di riprovarlo. */
  fun sheetStroke(): Boolean {
    if (active || ++resting < RETRY_AFTER) return false
    resting = 0
    slow = STRIKES - 1
    active = true
    return true
  }

  /** L'app torna in primo piano: lo strato si riprova da capo. */
  fun resume() {
    slow = 0
    resting = 0
    active = true
  }

  companion object {
    /** Tre fotogrammi a 60 Hz: oltre, il foglio da solo farebbe meglio. */
    const val LIMIT_NANOS = 50_000_000L
    const val STRIKES = 2
    const val RETRY_AFTER = 30
  }
}

/**
 * D40 · Lo stato dello strato bagnato per la riga di diagnosi nelle impostazioni della penna: sul tablet si vede se il
 * tratto istantaneo è attivo e quanto era indietro l'ultimo tratto (al sollevamento, fino alla consegna del buffer).
 */
internal object WetInkStatus {
  enum class Mode { UNAVAILABLE, WAITING, ACTIVE, FELL_BACK }
  data class State(val mode: Mode = Mode.UNAVAILABLE, val lastMs: Long = -1L)
  val state = kotlinx.coroutines.flow.MutableStateFlow(State())
}
