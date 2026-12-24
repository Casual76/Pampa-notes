package dev.pampa.pampanotes.core.quaderno.text

import org.junit.Assert.assertEquals
import org.junit.Test

class PrintedTextTest {
  private fun check(printed: String, written: String) = assertEquals(written, PrintedText.unwrap(printed))

  @Test fun aSentenceOfThreeLinesIsASentence() = check(
    "La rivoluzione francese comincia nel\r\n1789 con la presa della Bastiglia, a\r\nParigi, e finisce con Napoleone.",
    "La rivoluzione francese comincia nel 1789 con la presa della Bastiglia, a Parigi, e finisce con Napoleone.")

  @Test fun aWordDividedAtTheEndOfALineIsOne() {
    check("la defini\u0002\r\nzione di limite", "la definizione di limite")
    check("la defini\u0002zione di limite", "la definizione di limite")
    check("la defini-\nzione di limite", "la definizione di limite")
    check("la defini\u0002 zione di limite", "la definizione di limite")
    check("la prima rivoluzione anglo-\nAmericana", "la prima rivoluzione anglo- Americana")
  }

  @Test fun titlesAndListsKeepTheirLines() {
    check("Introduzione\nIl capitolo parla della luce e di come si\npropaga nel vuoto.", "Introduzione\nIl capitolo parla della luce e di come si propaga nel vuoto.")
    check("Le cause principali sono\n• la fame\n• le tasse troppo alte\n1. il debito dello Stato", "Le cause principali sono\n• la fame\n• le tasse troppo alte\n1. il debito dello Stato")
    check("Primo capoverso della pagina.\nSecondo capoverso della pagina.", "Primo capoverso della pagina.\nSecondo capoverso della pagina.")
    check("sopra\n\n\n\nsotto", "sopra\n\nsotto")
    check("a) luce\nb) vetro\nc) prisma", "a) luce\nb) vetro\nc) prisma")
    // The line which ends with half a word is as long as the others.
    check("Titolo\nDi una pagina intera che parla della rifra\u0002\nzione e della luce che arriva dal Sole alla\nTerra.",
      "Titolo\nDi una pagina intera che parla della rifrazione e della luce che arriva dal Sole alla Terra.")
  }

  @Test fun littleOrNothingIsLeftAsItIs() {
    check("luce", "luce")
    check("", "")
    check(" \n ", "")
    check("\n\nluce \n", "luce")
  }
}
