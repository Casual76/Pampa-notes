package dev.pampa.pampanotes.core.quaderno.ink

/** The tape renderer adds both a safety margin and a wavy edge outside the nominal square. */
object TapeBounds {
  const val EXPAND = .08f
  const val ROUGHNESS = .022f
  const val MIN_ROUGHNESS = .2f
  const val MAX_ROUGHNESS = 2.4f
  const val COVERED_EDGE = .03f
  const val MIN_EDGE = .7f
  const val MAX_EDGE = 2.4f
  const val THIN = 6f
  fun radius(width: Float): Float {
    val wave = (width * ROUGHNESS).coerceIn(MIN_ROUGHNESS, MAX_ROUGHNESS)
    val edge = if (width <= THIN) 0f else (width * COVERED_EDGE).coerceIn(MIN_EDGE, MAX_EDGE)
    return width * (.5f + EXPAND) + wave + edge * .5f
  }
}
