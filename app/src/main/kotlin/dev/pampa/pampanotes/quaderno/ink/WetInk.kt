package dev.pampa.pampanotes.quaderno.ink

import android.graphics.RectF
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
) {
  fun committed() = source

  /** Un punto previsto: posizione sul foglio, millisecondi dopo l'ultimo punto vero, pressione se prevista. */
  class Tip(val x: Float, val y: Float, val afterMs: Int, val pressure: Float?)

  companion object {
    /** Quanti punti prima della fine si ridisegnano: la punta e la resa nativa ritoccano l'ultimo tratto. */
    const val REDRAW_BACK = 8
    /** La punta più larga (pressione e inclinazione al massimo) resta entro 1,2 volte lo spessore. */
    const val REACH = 1.25f

    fun of(stroke: PenStroke, generation: Int, tail: List<Tip>): WetStroke {
      if (tail.isEmpty()) return WetStroke(stroke, stroke, stroke.points.size, generation)
      val p = stroke.points
      val last = p.size - 1
      val builder = InkPoints.Builder(p.size + tail.size)
      for (i in 0 until p.size) builder.add(p.x(i), p.y(i), p.timeMs(i), p.pressure(i), p.tilt(i), p.orientation(i))
      var time = p.timeMs(last)
      for (tip in tail) {
        time = (p.timeMs(last) + tip.afterMs.coerceAtLeast(0)).coerceAtLeast(time).coerceAtMost(MAX_TIME)
        builder.add(tip.x, tip.y, time, tip.pressure?.coerceIn(0f, 1f) ?: p.pressure(last), p.tilt(last), p.orientation(last))
      }
      return WetStroke(stroke, stroke.copy(points = builder.build()), p.size, generation)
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
      val from = if (previous.generation != next.generation || previous.source.id != next.source.id) 0
        else max(0, min(previous.real, next.real) - 1 - REDRAW_BACK)
      bounds(previous.stroke, from, out)
      bounds(next.stroke, from, out)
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
  fun hide(): Boolean {
    if (hidden || (held.isEmpty() && !active)) {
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
 * fila oltre [LIMIT_NANOS] spengono lo strato finché il foglio resta aperto.
 */
internal class WetGuard(private val limitNanos: Long = LIMIT_NANOS) {
  private var slow = 0

  /** Quanto era indietro lo schermo al sollevamento della penna. `false` quando lo strato va spento. */
  fun stroke(behindNanos: Long): Boolean {
    slow = if (behindNanos > limitNanos) slow + 1 else 0
    return slow < STRIKES
  }

  companion object {
    /** Tre fotogrammi a 60 Hz: oltre, il foglio da solo farebbe meglio. */
    const val LIMIT_NANOS = 50_000_000L
    const val STRIKES = 2
  }
}
