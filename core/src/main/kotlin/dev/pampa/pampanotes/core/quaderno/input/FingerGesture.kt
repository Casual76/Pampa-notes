package dev.pampa.pampanotes.core.quaderno.input

enum class FingerGesture { IGNORE, PAN, ZOOM, DRAW }

/** Contare soltanto le dita, esclusi palmo e stilo. La penna a contatto ha la precedenza. */
fun fingerGesture(fingerCount: Int, stylusInContact: Boolean, drawWithFinger: Boolean = false): FingerGesture =
  when {
    stylusInContact -> FingerGesture.IGNORE
    fingerCount == 1 -> if (drawWithFinger) FingerGesture.DRAW else FingerGesture.PAN
    fingerCount == 2 -> FingerGesture.ZOOM
    else -> FingerGesture.IGNORE
  }
