package dev.pampa.pampanotes.core.quaderno.model

import org.junit.Assert.*
import org.junit.Test

/** N2a · Formato e orientamento della pagina nuova, e passo delle righe della carta. */
class PageFormatTest {
  @Test fun a4PortraitIsTheSizeEveryPageHasHadSoFar() {
    val a4 = pageSize(PageFormat.A4, PageOrientation.PORTRAIT)
    assertEquals(PageSize(1080f, 1528f), a4)
    assertEquals(PageSize(NotePage().width, NotePage().height), a4)
    assertEquals(PageSize(1528f, 1080f), pageSize(PageFormat.A4, PageOrientation.LANDSCAPE))
    assertEquals(PageSize(1080f, 1398f), pageSize(PageFormat.LETTER, PageOrientation.PORTRAIT))
    assertEquals(PageSize(1398f, 1080f), pageSize(PageFormat.LETTER, PageOrientation.LANDSCAPE))
  }

  @Test fun aNewPageFollowsTheScaleOfTheNoteItJoins() {
    // In un PDF da 595 punti la pagina A4 nuova è un A4 di quel PDF, non una pagina tre volte più grande.
    val pdf = NotePage(width = 595f, height = 842f)
    assertEquals(PageSize(595f, 842f), pageSize(PageFormat.A4, PageOrientation.PORTRAIT, pdf.shortSide))
    assertEquals(PageSize(842f, 595f), pageSize(PageFormat.A4, PageOrientation.LANDSCAPE, pdf.shortSide))
    assertEquals(1080f, NotePage(width = 1528f, height = 1080f).shortSide)
  }

  @Test fun knownFormatsAreRecognisedAndOthersAreNot() {
    assertEquals(PageFormat.A4 to PageOrientation.PORTRAIT, formatOf(1080f, 1528f))
    assertEquals(PageFormat.A4 to PageOrientation.LANDSCAPE, formatOf(842f, 595f))
    assertEquals(PageFormat.LETTER to PageOrientation.PORTRAIT, formatOf(612f, 792f))
    assertEquals(PageFormat.SQUARE to PageOrientation.PORTRAIT, formatOf(1080f, 1080f))
    assertEquals(PageFormat.A5 to PageOrientation.PORTRAIT, formatOf(764f, 1081f))
    assertNull(formatOf(1080f, 2000f))
    assertNull(formatOf(1080f, 40_000f))
  }

  @Test fun theRulingPitchFollowsTheChosenSpacing() {
    assertEquals(30f, NotePage().rulingPitch, 0.001f)
    assertEquals(45f, NotePage().withPaperSpacing(150).rulingPitch, 0.001f)
    assertEquals(listOf(75, 100, 125, 150), PaperSpacing.STEPS)
  }

  @Test fun spacingIsAPageAttributeThatDisappearsAtItsDefault() {
    val page = NotePage(attributes = mapOf("future.key" to "x"))
    assertEquals(PaperSpacing.DEFAULT, page.paperSpacing)
    val wide = page.withPaperSpacing(125)
    assertEquals(125, wide.paperSpacing)
    assertEquals(mapOf("future.key" to "x", PaperSpacing.ATTRIBUTE to "125"), wide.attributes)
    assertEquals(page, wide.withPaperSpacing(100))
    // Un valore che questa versione non conosce si disegna come il passo di serie, ma resta scritto.
    val odd = NotePage(attributes = mapOf(PaperSpacing.ATTRIBUTE to "333"))
    assertEquals(PaperSpacing.DEFAULT, odd.paperSpacing)
    assertThrows(IllegalArgumentException::class.java) { page.withPaperSpacing(90) }
  }

  /** Recensione N2a · Una pagina orizzontale scritta prima di N2a (1528×1080, senza attributi) tiene le sue righe. */
  @Test fun aLandscapePageSavedBeforeN2aKeepsItsLinePitch() {
    val old = NotePage(width = 1528f, height = 1080f, paper = Paper.RULED)
    assertEquals(1528f / 36f, old.rulingPitch, 0.001f)
    // Il passo scelto dopo scala quello che la pagina aveva: 150% resta più largo di 100%.
    assertEquals(1528f / 36f * 1.5f, old.withPaperSpacing(150).rulingPitch, 0.001f)
    // Solo le orizzontali nate dalla scelta del formato misurano dal lato corto, e lo dicono nella pagina.
    val created = old.withShortSideRuling()
    assertEquals(1080f / 36f, created.rulingPitch, 0.001f)
    assertEquals(mapOf(PaperSpacing.BASIS to PaperSpacing.SHORT_SIDE), created.attributes)
    assertEquals(1080f / 36f * 1.25f, created.withPaperSpacing(125).rulingPitch, 0.001f)
    val portrait = NotePage()
    assertSame(portrait, portrait.withShortSideRuling())
  }
}
