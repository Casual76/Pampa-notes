package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Path
import dev.pampa.pampanotes.core.quaderno.model.PenStroke

/**
 * Quanto costa un nastro a un PDF vettoriale: la sua sagoma curva per il riempimento e per il
 * contorno, la stessa sagoma come ritaglio del motivo, e ogni primitiva del motivo. Si conta con
 * lo stesso codice che disegna, non con il numero dei campioni del tratto.
 */
internal class TapeCost {
  private val shape = TapeShape()
  private val look = TapeLook()
  private val path = Path()

  fun operations(stroke: PenStroke): Long {
    shape.build(stroke, path)
    val outline = shape.segments.toLong()
    val pattern = look.patternOperations(stroke, path).toLong()
    return outline * (if (pattern > 0) 3 else 2) + pattern
  }

  fun bytes(stroke: PenStroke): Long = BASE_BYTES + operations(stroke) * OPERATION_BYTES

  internal companion object {
    const val BASE_BYTES = 256L
    /** The same weight as a point of a pen stroke in the print budget. */
    const val OPERATION_BYTES = 208L
  }
}
