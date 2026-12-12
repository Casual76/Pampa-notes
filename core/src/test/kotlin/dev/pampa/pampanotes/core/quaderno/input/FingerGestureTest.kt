package dev.pampa.pampanotes.core.quaderno.input

import org.junit.Assert.assertEquals
import org.junit.Test

class FingerGestureTest {

  @Test
  fun `un dito scorre e due ingrandiscono anche senza avere mai usato la penna`() {
    assertEquals(FingerGesture.PAN, fingerGesture(1, stylusInContact = false))
    assertEquals(FingerGesture.ZOOM, fingerGesture(2, stylusInContact = false))
    assertEquals(FingerGesture.DRAW, fingerGesture(1, stylusInContact = false, drawWithFinger = true))
    assertEquals(FingerGesture.ZOOM, fingerGesture(2, stylusInContact = false, drawWithFinger = true))
  }

  @Test
  fun `niente segni o navigazione accidentali durante il tratto di penna`() {
    for (count in 0..3) {
      assertEquals(FingerGesture.IGNORE, fingerGesture(count, stylusInContact = true, drawWithFinger = true))
    }
    assertEquals(FingerGesture.IGNORE, fingerGesture(0, stylusInContact = false))
    assertEquals(FingerGesture.IGNORE, fingerGesture(3, stylusInContact = false))
  }
}
