package dev.pampa.pampanotes.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.PenStroke

/**
 * Lotto H · Un intervallo del banco, confinato al thread che disegna. Nessun identificativo,
 * riferimento ai tratti o callback. Nel foglio normale il riferimento è null, anche gli orologi
 * sono spenti. Nei cicli resta solo il controllo locale di null per ciascun punto di misura.
 * Il riferimento si legge una volta all'ingresso del disegno e si passa anche all'indice.
 * I tempi delle fasi sono inclusivi (es. l'unione è parte della geometria TAPE).
 */
internal class ColdDrawStats {
  var indexNs = 0L
  var indexed = 0
  var blocks = 0
  var samples = 0L
  var queryNs = 0L
  var candidates = 0
  var visible = 0
  var newWindows = 0
  var points = 0L
  var cacheNs = 0L
  var hits = 0
  var misses = 0
  var evictions = 0
  val builds = IntArray(Brush.entries.size)
  val geometryNs = LongArray(Brush.entries.size)
  var longBuilds = 0
  var ordinaryBuilds = 0
  var inputSegments = 0L
  var emittedSegments = 0L
  var unions = 0
  var unionNs = 0L
  var roughenNs = 0L
  var tapeRasterNs = 0L
  var paperNs = 0L
  var photosExamined = 0
  var photosVisible = 0
  var photoNs = 0L
  var photoWaitNs = 0L
  var totalNs = 0L

  fun geometry(stroke: PenStroke, start: Long) {
    val brush = stroke.brush
    geometryNs[brush.ordinal] += System.nanoTime() - start
    builds[brush.ordinal]++
    if (brush != Brush.TAPE) {
      if (stroke.points.size > InkIndex.STEP + 1) longBuilds++ else ordinaryBuilds++
    }
  }
}

internal inline val ColdDrawStats?.startNs: Long
  get() = if (this == null) 0L else System.nanoTime()
