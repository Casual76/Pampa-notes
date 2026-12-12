package dev.pampa.pampanotes.quaderno.text

import org.junit.Assert.*
import org.junit.Test

class FontSizeInputTest {
  @Test fun numericEntryAcceptsDecimalSeparatorsAndKeepsTheBoundsOfTheExistingControls() {
    assertEquals(8f, parseFontSize("8"))
    assertEquals(144f, parseFontSize("144"))
    assertEquals(39.5f, parseFontSize(" 39,5 "))
    assertEquals(39.5f, parseFontSize("39.5"))
    assertEquals(39.5f, parseFontSize("٣٩٫٥"))
    for (invalid in listOf("", " ", "7.99", "144.01", "-10", "0", "NaN", "1e2", "39..5", "20f")) {
      assertNull(invalid, parseFontSize(invalid))
    }
  }
}
