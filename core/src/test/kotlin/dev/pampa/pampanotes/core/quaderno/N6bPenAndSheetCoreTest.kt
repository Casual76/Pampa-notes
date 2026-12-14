package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.ink.SelectionEdits
import dev.pampa.pampanotes.core.quaderno.input.PageStrip
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.BODY_SIZE
import dev.pampa.pampanotes.core.quaderno.text.DocumentOutline
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test

/** N6b / D49 · Prove pure nel core per formati A5/Quadrata, tinta carta, frecce, lazo spessore/punta, sfoglio e indice. */
class N6bPenAndSheetCoreTest {

  private fun strokeFrom(
    id: String = "s1",
    brush: Brush = Brush.FOUNTAIN,
    width: Float = 4f,
    color: Int = 0xff112233.toInt(),
    vararg xy: Float,
  ): PenStroke {
    val pts = InkPoints.Builder(xy.size / 2)
    for (i in xy.indices step 2) {
      pts.add(xy[i], xy[i + 1], i * 5, 0.5f, 0.2f, 0f)
    }
    return PenStroke(id = id, brush = brush, color = color, width = width, points = pts.build())
  }

  private fun arrowPoints(
    tailX: Float, tailY: Float,
    tipX: Float, tipY: Float,
    wing1X: Float, wing1Y: Float,
    wing2X: Float, wing2Y: Float,
    returnToTip: Boolean = true,
  ): FloatArray {
    val coords = ArrayList<Float>()
    fun segment(ax: Float, ay: Float, bx: Float, by: Float, steps: Int, includeStart: Boolean) {
      val start = if (includeStart) 0 else 1
      for (k in start..steps) {
        val t = k.toFloat() / steps
        coords += ax + (bx - ax) * t
        coords += ay + (by - ay) * t
      }
    }
    segment(tailX, tailY, tipX, tipY, 8, includeStart = true)
    segment(tipX, tipY, wing1X, wing1Y, 4, includeStart = false)
    if (returnToTip) {
      segment(wing1X, wing1Y, tipX, tipY, 4, includeStart = false)
      segment(tipX, tipY, wing2X, wing2Y, 4, includeStart = false)
    } else {
      segment(wing1X, wing1Y, wing2X, wing2Y, 5, includeStart = false)
    }
    return coords.toFloatArray()
  }

  // --- A5 & Square page formats ---

  @Test fun a5AndSquareSizesAndPdfScaling() {
    assertEquals(PageSize(764f, 1081f), pageSize(PageFormat.A5, PageOrientation.PORTRAIT))
    assertEquals(PageSize(1081f, 764f), pageSize(PageFormat.A5, PageOrientation.LANDSCAPE))
    assertEquals(PageSize(1080f, 1080f), pageSize(PageFormat.SQUARE, PageOrientation.PORTRAIT))
    assertEquals(PageSize(1080f, 1080f), pageSize(PageFormat.SQUARE, PageOrientation.LANDSCAPE))

    val pdf = NotePage(width = 595f, height = 842f, pdf = PdfBackground(Asset("a".repeat(64), 100L, "application/pdf"), 0))
    assertEquals(595f, referenceShortSide(pdf), 0.001f)
    assertEquals(PageSize(421f, 596f), pageSize(PageFormat.A5, PageOrientation.PORTRAIT, referenceShortSide(pdf)))
    assertEquals(PageSize(595f, 595f), pageSize(PageFormat.SQUARE, PageOrientation.PORTRAIT, referenceShortSide(pdf)))

    // Su una pagina A5 standard il riferimento risale a 1080 così una nuova A5 resta A5 e non si restringe ad A6.
    val a5Page = NotePage(width = 764f, height = 1081f)
    assertEquals(DEFAULT_SHORT_SIDE, referenceShortSide(a5Page), 0.001f)
    assertEquals(PageFormat.A5 to PageOrientation.PORTRAIT, formatOf(764f, 1081f))
    assertEquals(PageFormat.A5 to PageOrientation.LANDSCAPE, formatOf(1081f, 764f))
    assertEquals(PageFormat.SQUARE to PageOrientation.PORTRAIT, formatOf(1080f, 1080f))
  }

  // --- Paper background tint ---

  @Test fun paperTintUsesAttributeAndOmitsWhiteDefault() {
    val base = NotePage(attributes = mapOf("future.key" to "keep"))
    assertEquals(PaperTint.WHITE, base.paperTint)
    assertFalse(PaperTint.ATTRIBUTE in base.attributes)

    val cream = base.withPaperTint(PaperTint.CREAM)
    assertEquals(PaperTint.CREAM, cream.paperTint)
    assertEquals("cream", cream.attributes[PaperTint.ATTRIBUTE])
    assertEquals("keep", cream.attributes["future.key"])

    val backToWhite = cream.withPaperTint(PaperTint.WHITE)
    assertEquals(base, backToWhite)
    assertFalse(PaperTint.ATTRIBUTE in backToWhite.attributes)

    // Valore sconosciuto da una versione futura: si disegna bianco ma non viene perso.
    val future = NotePage(attributes = mapOf(PaperTint.ATTRIBUTE to "aurora"))
    assertEquals(PaperTint.WHITE, future.paperTint)
    assertEquals("aurora", future.attributes[PaperTint.ATTRIBUTE])

    // Ogni tinta ha uno sfondo distinto in tema chiaro e in tema scuro.
    for (tint in PaperTint.entries) {
      assertNotEquals(tint.lightArgb, tint.darkArgb)
      assertEquals(tint.lightArgb, tint.backgroundArgb(dark = false))
      assertEquals(tint.darkArgb, tint.backgroundArgb(dark = true))
    }
  }

  // --- Arrow shape straightening ---

  @Test fun horizontalArrowSnapsCleanlyWithSymmetricalChevron() {
    // Freccia disegnata a mano leggermente storta (~2°) da (100,200) a (300,205) con due ali.
    val pts = arrowPoints(100f, 200f, 300f, 205f, 265f, 180f, 268f, 228f, returnToTip = true)
    val raw = strokeFrom("arrow", Brush.MONOLINE, 4f, xy = pts)
    val snapped = InkEdits.straighten(raw)
    assertNotSame(raw, snapped)
    assertEquals(raw.id, snapped.id)
    // Coda invariata; punta raddrizzata in orizzontale (y == 200).
    assertEquals(100f, snapped.points.x(0), 0.1f)
    assertEquals(200f, snapped.points.y(0), 0.1f)
    // Il punto più a destra è la punta a y == 200.
    var maxX = Float.NEGATIVE_INFINITY
    var tipY = 0f
    for (i in 0 until snapped.points.size) {
      if (snapped.points.x(i) > maxX) {
        maxX = snapped.points.x(i)
        tipY = snapped.points.y(i)
      }
    }
    assertTrue("Punta vicina a x=300", abs(maxX - 300f) < 2f)
    assertEquals(200f, tipY, 0.2f)
    // Ali simmetriche sopra e sotto y=200.
    val minY = (0 until snapped.points.size).minOf { snapped.points.y(it) }
    val maxY = (0 until snapped.points.size).maxOf { snapped.points.y(it) }
    assertTrue(minY < 190f)
    assertTrue(maxY > 210f)
    assertEquals(200f - minY, maxY - 200f, 0.5f)
  }

  @Test fun barbedArrowWithoutReturningToTipIsAlsoRecognised() {
    val pts = arrowPoints(50f, 50f, 250f, 250f, 210f, 240f, 240f, 210f, returnToTip = false)
    val raw = strokeFrom("diag", Brush.FOUNTAIN, 3.5f, xy = pts)
    val snapped = InkEdits.straighten(raw)
    assertNotSame(raw, snapped)
    // Direzione diagonale mantenuta.
    assertEquals(50f, snapped.points.x(0), 0.1f)
    assertEquals(50f, snapped.points.y(0), 0.1f)
    val maxDist = (0 until snapped.points.size).maxOf {
      hypot((snapped.points.x(it) - 50f).toDouble(), (snapped.points.y(it) - 50f).toDouble())
    }
    assertEquals(hypot(200.0, 200.0), maxDist, 3.0)
  }

  @Test fun singleHookOrLetterLOrVIsNotMistakenForArrow() {
    // Solo un'ala (forma di "7" o gancio): non è una freccia a due ali.
    val hook = strokeFrom("hook", xy = floatArrayOf(
      0f, 0f, 40f, 0f, 80f, 0f, 120f, 0f, 160f, 0f, 200f, 0f,
      180f, 20f, 165f, 35f, 155f, 45f, 150f, 50f,
    ))
    assertSame(hook, InkEdits.straighten(hook))

    // Lettera L.
    val letterL = strokeFrom("L", xy = floatArrayOf(
      20f, 20f, 20f, 60f, 20f, 100f, 20f, 140f, 20f, 180f,
      40f, 180f, 60f, 180f, 80f, 180f, 100f, 180f, 120f, 180f,
    ))
    assertSame(letterL, InkEdits.straighten(letterL))
  }

  // --- Lasso thickness & brush editing ---

  @Test fun selectionAdjustUpdatesThicknessAndBrushAtomicallyAndProtectsTape() {
    val pen = strokeFrom("p1", Brush.FOUNTAIN, 3.5f, 0xff000000.toInt(), 4f, 40f, 100f, 40f)
    val marker = strokeFrom("m1", Brush.HIGHLIGHTER, 20f, 0x80ffda27.toInt(), 50f, 80f, 150f, 80f)
    val tape = strokeFrom("t1", Brush.TAPE, 30f, 0xfffff0a0.toInt(), 50f, 120f, 200f, 120f)
    val page = NotePage(strokes = listOf(pen, marker, tape))

    val edited = SelectionEdits.adjust(
      page = page,
      selected = setOf("p1", "m1", "t1"),
      scale = 1f,
      degrees = 0f,
      rgb = 0x00cc3311,
      strokeWidth = 12f,
      brush = Brush.PENCIL,
    )
    assertNotNull(edited)
    val outPen = edited!!.strokes.first { it.id == "p1" }
    val outMarker = edited.strokes.first { it.id == "m1" }
    val outTape = edited.strokes.first { it.id == "t1" }

    assertEquals(Brush.PENCIL, outPen.brush)
    assertEquals(12f, outPen.width, 0.001f)
    assertEquals(0xffcc3311.toInt(), outPen.color)
    // Il tratto di penna vicino al bordo (x=4) viene riportato dentro il foglio col nuovo mezzo spessore (6).
    assertTrue("Tratto spesso tenuto dentro il foglio", outPen.points.x(0) >= 5.9f)

    // Evidenziatore cambia spessore e colore (mantenendo alpha), ma resta HIGHLIGHTER.
    assertEquals(Brush.HIGHLIGHTER, outMarker.brush)
    assertEquals(12f, outMarker.width, 0.001f)
    assertEquals(0x80cc3311.toInt(), outMarker.color)

    // Il nastro non cambia né pennello né spessore.
    assertEquals(Brush.TAPE, outTape.brush)
    assertEquals(30f, outTape.width, 0.001f)

    // Validazione parametri invalidi.
    assertNull(SelectionEdits.adjust(page, setOf("p1"), 1f, 0f, null, strokeWidth = 0f))
    assertNull(SelectionEdits.adjust(page, setOf("p1"), 1f, 0f, null, strokeWidth = 2000f))
    assertNull(SelectionEdits.adjust(page, setOf("p1"), 1f, 0f, null, brush = Brush.TAPE))
    assertNull(SelectionEdits.adjust(page, setOf("p1"), 1f, 0f, null, brush = Brush.HIGHLIGHTER))
  }

  // --- Horizontal PageStrip mode (D49) ---

  @Test fun horizontalPageStripKeepsAllSlotsValidAndCentersActiveGeometry() {
    val p0 = NotePage(id = "p0", width = 1080f, height = 1528f)
    val p1 = NotePage(id = "p1", width = 1528f, height = 1080f)
    val p2 = NotePage(id = "p2", width = 764f, height = 1081f)
    val pages = listOf(p0, p1, p2)

    val continuous = PageStrip(pages, paginated = true, continuousScroll = true, activeIndex = 1)
    assertTrue(continuous.continuous)

    val horizontal = PageStrip(pages, paginated = true, continuousScroll = false, activeIndex = 1)
    assertFalse(horizontal.continuous)
    assertEquals(3, horizontal.size)
    assertEquals(1528.0, horizontal.width, 0.001)
    assertEquals(1080.0, horizontal.height, 0.001)
    assertEquals(0.0, horizontal.slot(1).top, 0.001)
    assertEquals(1.0, horizontal.slot(1).scale, 0.001)
    assertEquals("p1", horizontal.slot(1).id)
    assertFalse(continuous.matchesGeometry(pages, paginated = true, continuousScroll = false, activeIndex = 1))
    assertFalse(horizontal.matchesGeometry(pages, paginated = true, continuousScroll = false, activeIndex = 2))
    assertTrue(horizontal.matchesGeometry(pages, paginated = true, continuousScroll = false, activeIndex = 1))
  }

  // --- Document Outline (H1/H2/H3) ---

  @Test fun documentOutlineExtractsHeadingsAcrossPagesAndSkipsBodyListsAndQuotes() {
    val ed1 = PageTextEditor(PageText("Capitolo 1\nSottotitolo uno\nParagrafo normale\nVoce grassetto corta\nElemento lista grassetto\nCitazione grassetto"))
    // Riga 0: "Capitolo 1" -> TITLE (H1)
    ed1.select(0, 10)
    ed1.applyPreset(TextPreset.TITLE)
    // Riga 1: "Sottotitolo uno" -> SUBTITLE (H2)
    val s1 = ed1.page.value.indexOf("Sottotitolo uno")
    ed1.select(s1, s1 + "Sottotitolo uno".length)
    ed1.applyPreset(TextPreset.SUBTITLE)
    // Riga 3: "Voce grassetto corta" -> Bold body <= 80 chars (H3)
    val s3 = ed1.page.value.indexOf("Voce grassetto corta")
    ed1.select(s3, s3 + "Voce grassetto corta".length)
    ed1.toggleBold()
    // Riga 4: "Elemento lista grassetto" -> Checklist + bold -> escluso
    val s4 = ed1.page.value.indexOf("Elemento lista grassetto")
    ed1.select(s4, s4 + "Elemento lista grassetto".length)
    ed1.toggleBold()
    ed1.toggleList(ParagraphList.CHECKLIST)
    // Riga 5: "Citazione grassetto" -> Quote + bold -> escluso
    val s5 = ed1.page.value.indexOf("Citazione grassetto")
    ed1.select(s5, s5 + "Citazione grassetto".length)
    ed1.toggleBold()
    ed1.toggleQuote()

    val longBold = "Questo è un paragrafo molto lungo tutto in grassetto che supera chiaramente gli ottanta caratteri previsti per una intestazione"
    val ed2 = PageTextEditor(PageText("Capitolo 2\n$longBold"))
    ed2.select(0, 10)
    ed2.applyPreset(TextPreset.TITLE)
    val lb = ed2.page.value.indexOf(longBold)
    ed2.select(lb, lb + longBold.length)
    ed2.toggleBold()

    val doc = NotebookDocument(
      pages = listOf(NotePage(id = "pg1", text = ed1.page), NotePage(id = "pg2", text = ed2.page)),
      paginated = true,
    )

    val items = DocumentOutline.extract(doc)
    assertEquals(4, items.size)

    assertEquals(1, items[0].level)
    assertEquals("Capitolo 1", items[0].title)
    assertEquals(0, items[0].pageIndex)
    assertEquals("pg1", items[0].pageId)
    assertEquals(0, items[0].offset)

    assertEquals(2, items[1].level)
    assertEquals("Sottotitolo uno", items[1].title)

    assertEquals(3, items[2].level)
    assertEquals("Voce grassetto corta", items[2].title)

    assertEquals(1, items[3].level)
    assertEquals("Capitolo 2", items[3].title)
    assertEquals(1, items[3].pageIndex)
    assertEquals("pg2", items[3].pageId)

    // Limite maxItems rispettato.
    assertEquals(2, DocumentOutline.extract(doc, maxItems = 2).size)
    // Nota vuota -> indice vuoto.
    assertTrue(DocumentOutline.extract(NotebookDocument()).isEmpty())
    assertTrue(BODY_SIZE == 28f)
  }

  // --- Regression tests from independent adversarial review ---

  @Test fun shortArrowDoesNotThrowAndLollipopLoopIsRejected() {
    // BLOCKER #1: shaftLen = 30.0 (< 12 / 0.35 = 34.29) must never throw IllegalArgumentException.
    val shortPts = arrowPoints(0f, 0f, 30f, 0f, 20f, 6f, 20f, -6f, returnToTip = true)
    val shortRaw = strokeFrom("short-arrow", Brush.MONOLINE, 3f, xy = shortPts)
    val shortSnapped = InkEdits.straighten(shortRaw)
    assertNotSame(shortRaw, shortSnapped)

    // MEDIUM #10: straight line ending in a circular lollipop loop must NOT snap to an arrow.
    val lollipopCoords = ArrayList<Float>()
    for (k in 0..8) {
      lollipopCoords += k * 12.5f
      lollipopCoords += 0f
    }
    for (k in 1..16) {
      val angle = k * 2.0 * kotlin.math.PI / 16.0
      lollipopCoords += (85.0 + 15.0 * kotlin.math.cos(angle)).toFloat()
      lollipopCoords += (15.0 * kotlin.math.sin(angle)).toFloat()
    }
    val lollipop = strokeFrom("lollipop", Brush.MONOLINE, 3f, xy = lollipopCoords.toFloatArray())
    assertSame("Un anello finale (lecca-lecca) non deve diventare una freccia", lollipop, InkEdits.straighten(lollipop))
  }

  @Test fun documentOutlineHandlesOverlappingSpansSurrogatePairsAndCollapsedSpaces() {
    // HIGH #2: 118 ASCII chars + emoji surrogate pair + trailing text must never produce an unpaired surrogate.
    val withEmoji = "A".repeat(118) + "\uD83D\uDE80" + " coda"
    // HIGH #2: 60 'a' + 5 spaces + 59 'b' collapses to 120 chars and must NOT be falsely truncated.
    val collapsed120 = "a".repeat(60) + "     " + "b".repeat(59)
    // HIGH #3: overlapping + out-of-order spans (bold + fontSize=48 in separate overlapping spans).
    val full = "$withEmoji\n$collapsed120\nTitolo sovrapposto"
    val line2Start = withEmoji.length + 1
    val line3Start = line2Start + collapsed120.length + 1
    val pageText = PageText(
      value = full,
      spans = listOf(
        TextSpan(line3Start, full.length, TextStyle(bold = true)),
        TextSpan(0, withEmoji.length, TextStyle(fontSize = 48f, bold = true)),
        TextSpan(line3Start, full.length, TextStyle(fontSize = 48f)),
        TextSpan(line2Start, line2Start + collapsed120.length, TextStyle(fontSize = 36f)),
      ),
    )
    val items = DocumentOutline.extract(NotebookDocument(pages = listOf(NotePage(id = "p1", text = pageText))))
    assertEquals(3, items.size)
    // Emoji truncated safely without dangling high surrogate.
    val firstTitle = items[0].title
    assertTrue(firstTitle.endsWith("…"))
    for (i in firstTitle.indices) {
      val c = firstTitle[i]
      if (c.isHighSurrogate()) assertTrue(i + 1 < firstTitle.length && firstTitle[i + 1].isLowSurrogate())
      if (c.isLowSurrogate()) assertTrue(i > 0 && firstTitle[i - 1].isHighSurrogate())
    }
    // Collapsed 120-char heading kept intact without ellipsis.
    assertEquals("a".repeat(60) + " " + "b".repeat(59), items[1].title)
    // Overlapping bold + 48f spans merged into H1.
    assertEquals(1, items[2].level)
    assertEquals("Titolo sovrapposto", items[2].title)
  }

  @Test fun horizontalPageStripQueriesAlwaysAddressActivePage() {
    // HIGH #5: visibleRange, pageAt, nearestPage, activeIndex must respect !continuous with pages.size > 1.
    val pages = listOf(
      NotePage(id = "p0", width = 1080f, height = 1528f),
      NotePage(id = "p1", width = 1528f, height = 1080f),
      NotePage(id = "p2", width = 764f, height = 1081f),
    )
    val strip = PageStrip(pages, paginated = true, continuousScroll = false, activeIndex = 1)
    assertEquals(1..1, strip.visibleRange(0.0, 500.0))
    assertEquals("p1", strip.pageAt(500.0)?.id)
    assertNull(strip.pageAt(1200.0))
    assertEquals("p1", strip.nearestPage(500.0).id)
    assertEquals(1, strip.activeIndex(0.0, 500.0, preferred = 0))
  }

  @Test fun selectionAdjustAllowsOverridingThickStrokeWhileScalingUp() {
    // MEDIUM #9: stroke of width 600 scaled 2x with explicit strokeWidth = 10f must succeed instead of failing measure().
    val thick = strokeFrom("thick", Brush.MONOLINE, 600f, 0xff000000.toInt(), 400f, 400f, 500f, 400f)
    val page = NotePage(width = 2000f, height = 2000f, strokes = listOf(thick))
    val adjusted = SelectionEdits.adjust(page, setOf("thick"), scale = 2f, degrees = 0f, rgb = null, strokeWidth = 10f)
    assertNotNull(adjusted)
    assertEquals(10f, adjusted!!.strokes.single().width, 0.001f)
  }

  @Test fun consecutiveA5PagesInsidePdfKeepPdfScale() {
    // LOW #15: adding A5 from an already-added A5 page inside a PDF note must stay 421x596, never shrink to A6.
    val pdf = NotePage(id = "pdf", width = 595f, height = 842f, pdf = PdfBackground(Asset("b".repeat(64), 100L, "application/pdf"), 0))
    val pdfA5 = NotePage(id = "a5", width = 421f, height = 596f)
    assertEquals(595f, referenceShortSide(pdfA5, listOf(pdf, pdfA5)), 0.001f)
    assertEquals(595f, referenceShortSide(pdfA5), 0.001f)
  }
}
