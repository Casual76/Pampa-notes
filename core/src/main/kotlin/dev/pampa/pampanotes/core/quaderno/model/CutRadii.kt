package dev.pampa.pampanotes.core.quaderno.model

/** Optional PN v2 stroke attribute. At most the two samples at each end of a fragment
 * can change their painted radius when the next sample is removed or interpolated. */
internal class CutRadii private constructor(
  private val brush: Brush, private val count: Int, private val values: DoubleArray,
) {
  fun at(index: Int, width: Float): Float? {
    val slot = when {
      index < 2 -> index
      index >= count - 2 -> values.size - (count - index)
      else -> return null
    }
    val ratio = values[slot]
    return if (ratio > 0) (ratio * width).toFloat() else null
  }

  companion object {
    const val KEY = "ink.cutRadii"

    fun read(stroke: PenStroke): CutRadii? {
      for (attr in stroke.storedAttributes.asReversed()) {
        val radii = parse(attr) ?: continue
        if (radii.brush == stroke.brush && radii.count == stroke.points.size) return radii
      }
      return null
    }

    /** An old profile still belongs to the old geometry after a change of brush or sample count.
     * Recognize it independently of the current brush so the next cut can replace it safely. */
    fun known(attribute: Pair<String, String>) = parse(attribute) != null

    private fun parse(attribute: Pair<String, String>): CutRadii? {
      if (attribute.first != KEY || attribute.second.length > 128) return null
      val fields = attribute.second.split('/')
      if (fields.size !in 4..6) return null
      val brush = when (fields[0]) {
        Brush.FOUNTAIN.name -> Brush.FOUNTAIN
        Brush.BRUSH.name -> Brush.BRUSH
        Brush.PENCIL.name -> Brush.PENCIL
        else -> return null
      }
      val limit = if (brush == Brush.FOUNTAIN) 1.0 else 1.2
      val count = fields[1].toIntOrNull() ?: return null
      if (count < 2 || fields.size != minOf(4, count) + 2) return null
      val values = DoubleArray(fields.size - 2)
      for (i in values.indices) {
        val text = fields[i + 2]
        if (text == "-") continue
        val ratio = text.toDoubleOrNull() ?: return null
        if (ratio !in .05..limit) return null
        values[i] = ratio
      }
      return CutRadii(brush, count, values)
    }
  }
}
