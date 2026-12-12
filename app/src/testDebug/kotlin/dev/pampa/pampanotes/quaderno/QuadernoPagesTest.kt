package dev.pampa.pampanotes.quaderno

import org.junit.Assert.assertEquals
import org.junit.Test

/** D50, D55 · L'ordine fisso delle pagine: la biblioteca in fondo, sopra o le Impostazioni o la nota. */
class QuadernoPagesTest {
  @Test fun theLibraryIsAlwaysAtTheBottomAndTheNoteWins() {
    assertEquals(listOf(LIBRARY_PAGE), quadernoStack(editing = null, settings = false))
    assertEquals(listOf(LIBRARY_PAGE, SETTINGS_PAGE), quadernoStack(editing = null, settings = true))
    assertEquals(listOf(LIBRARY_PAGE, "editor:n1"), quadernoStack(editing = "n1", settings = false))
    // Una nota aperta da un risultato di Aria mentre le Impostazioni erano su: vince la nota, a tutto schermo.
    assertEquals(listOf(LIBRARY_PAGE, "editor:n1"), quadernoStack(editing = "n1", settings = true))
  }
}
