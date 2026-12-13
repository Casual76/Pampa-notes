package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** N2a · La griglia delle pagine: trascinare, scegliere più pagine, eliminarle, duplicarle, spostarle. */
class PageOrganizerTest {
  @get:Rule val folder = TemporaryFolder()

  private fun stroke(id: String, x: Float) = PenStroke(id = id, points = InkPoints.Builder().apply {
    add(x, 20f, 0)
    add(x + 5f, 25f, 4)
  }.build(), audio = AudioAnchor("part", 10, 20))

  private val pages = List(15) { NotePage(id = "p$it", text = PageText("Pagina ${it + 1}"), strokes = listOf(stroke("s$it", it.toFloat()))) }
  private val book = NotebookDocument(pages = pages, paginated = true,
    recordings = listOf(Recording(parts = listOf(RecordingPart("part", Asset("c".repeat(64), 100, "audio/wav"), 1000)))))

  private fun session(note: NotebookDocument = book) = NotebookSession(note) { next, _ ->
    next.validate()
    next.copy(revision = next.revision + 1)
  }

  private fun NotebookSession.ids() = state.value.document.pages.map { it.id }

  @Test fun aPageDraggedFromTwelveToThreeMovesInOneStepAndTheShownPageStays() {
    val session = session()
    session.showPage(5)
    assertTrue(session.movePages(setOf("p11"), 2))
    assertEquals(listOf("p0", "p1", "p11", "p2", "p3"), session.ids().take(5))
    assertEquals("p5", session.state.value.page.id)
    assertSame(pages[11], session.state.value.document.pages[2])
    session.undo()
    assertEquals(pages.map { it.id }, session.ids())
    session.redo()
    assertEquals("p11", session.ids()[2])
    assertFalse(session.movePages(setOf("p11"), 2))
    assertFalse(session.movePages(setOf("absent"), 0))
  }

  @Test fun severalPagesMoveTogetherInTheirOrder() {
    val session = session()
    assertTrue(session.movePages(setOf("p9", "p1", "p5"), 0))
    assertEquals(listOf("p1", "p5", "p9", "p0", "p2"), session.ids().take(5))
    assertTrue(session.movePages(setOf("p1", "p5"), 99))
    assertEquals(listOf("p1", "p5"), session.ids().takeLast(2))
    assertEquals(15, session.ids().toSet().size)
  }

  @Test fun deletingSeveralPagesKeepsOneAndIsOneStep() {
    val session = session()
    session.showPage(4)
    assertTrue(session.removePages(setOf("p3", "p4", "p5")))
    assertEquals(12, session.ids().size)
    assertEquals("p6", session.state.value.page.id)
    assertFalse(session.removePages(session.ids().toSet()))
    session.undo()
    assertEquals(15, session.ids().size)
    assertEquals("p4", session.state.value.page.id)
  }

  @Test fun duplicatesFollowTheirOriginalsWithFreshIdentitiesAndNoTiming() = runBlocking {
    val session = session()
    session.showPage(2)
    assertTrue(session.duplicatePagesAsync(listOf("p1", "p2")))
    val result = session.state.value.document.pages
    assertEquals(17, result.size)
    assertEquals(listOf("p0", "p1"), result.take(2).map { it.id })
    val copy = result[2]
    assertNotEquals("p1", copy.id)
    assertEquals(pages[1].text, copy.text)
    assertNotEquals("s1", copy.strokes.single().id)
    assertNull(copy.strokes.single().audio)
    assertEquals("p2", result[3].id)
    // D64 · Duplicare apre la copia: con più pagine scelte, la prima.
    assertEquals(copy.id, session.state.value.page.id)
    assertEquals(2, session.state.value.index)
    session.undo()
    assertEquals(15, session.state.value.document.pages.size)
  }

  @Test fun aNewPageTakesTheChosenFormatAndKeepsPaperAndSpacing() {
    val ruled = book.copy(pages = listOf(pages[0].copy(paper = Paper.RULED).withPaperSpacing(125)) + pages.drop(1))
    val session = session(ruled)
    val landscape = pageSize(PageFormat.A4, PageOrientation.LANDSCAPE)
    assertTrue(session.insertPage(landscape))
    val page = session.state.value.page
    assertEquals(1, session.state.value.index)
    assertEquals(landscape, PageSize(page.width, page.height))
    assertEquals(Paper.RULED, page.paper)
    assertEquals(125, page.paperSpacing)
    // Recensione N2a · La pagina orizzontale scelta col formato misura le righe dal lato corto.
    assertEquals(1080f / 36f * 1.25f, page.rulingPitch, 0.001f)
    assertFalse(session.insertPage(PageSize(0f, 100f)))
  }

  /** Accettazione N2: la pagina portata da 12 a 3 ci resta riaprendo, con le sue annotazioni (per identità). */
  @Test fun aReorderSurvivesReopeningWithAnnotationsBoundToThePage() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val saved = store.save(book.copy(recordings = emptyList(),
      pages = pages.map { page -> page.copy(strokes = page.strokes.map { it.copy(audio = null) }) }))
    val session = NotebookSession(saved, store::save)
    assertTrue(session.movePages(setOf("p11"), 2))
    assertTrue(withTimeout(10_000) { session.flush() })
    val reopened = store.load(saved.info.id)
    assertEquals("p11", reopened.pages[2].id)
    assertEquals("s11", reopened.pages[2].strokes.single().id)
    assertEquals(PageText("Pagina 12"), reopened.pages[2].text)
  }
}
