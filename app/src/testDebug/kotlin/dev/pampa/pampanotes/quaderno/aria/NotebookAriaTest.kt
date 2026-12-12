package dev.pampa.pampanotes.quaderno.aria

import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import dev.pampa.pampanotes.core.quaderno.aria.TextRange
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookAriaTest {
  @get:Rule val folder = TemporaryFolder()
  private val store by lazy { NotebookStore(folder.newFolder()) }
  private val denied = mutableSetOf<String>()
  private fun CoroutineScope.controller() = NotebookAria(this, store) {
    { info -> info.id !in denied && info.folderId == NoteInfo.ROOT }
  }

  private fun note(title: String = "Fisica"): NotebookDocument {
    val ink = PenStroke(points = InkPoints.Builder().apply { add(130f, 260f, 0) }.build())
    val page = NotePage(text = PageText("Energia e lavoro"), strokes = listOf(ink))
    val voice = RecordingVersion(text = "Solo nella trascrizione", model = "pc")
    return store.save(NotebookDocument(info = NoteInfo(title = title), pages = listOf(page), recordings =
      listOf(Recording(parts = emptyList(), versions = listOf(voice), currentVersion = voice.id))))
  }

  private suspend fun NotebookAria.ready() = withTimeout(5_000) {
    requireNotNull(state.first { it?.busy == false })
  }

  @Test fun changingActionsNeverAddsSpeechAndAChangedDocumentInvalidatesTheSelection() = runBlocking {
    val saved = note()
    val page = saved.pages.single()
    val aria = controller()
    val focus = AriaFocus(page.id, TextRange(0, 7), null, null)
    aria.show(listOf(saved.info.id), focus)
    assertTrue(aria.ready().selectedText)
    for (action in listOf(AriaAction.CHAT, AriaAction.SUMMARY, AriaAction.GRAMMAR)) {
      aria.select(action)
      val current = aria.ready()
      assertEquals("Energia", current.excerpt)
      assertEquals(7, current.characters)
      assertTrue(current.images.isEmpty())
    }
    store.save(saved.copy(pages = listOf(page.copy(text = PageText("Cambiato")))))
    aria.select(AriaAction.SUMMARY)
    assertEquals(AriaIssue.CHANGED, aria.ready().issue)
    assertEquals("", aria.ready().excerpt)
    aria.dismiss()
    assertNull(aria.state.value)
  }

  @Test fun visualContextIsOptionalBoundedAndNeverIncludesTheSourceAudio() = runBlocking {
    val saved = note()
    val page = saved.pages.single()
    val aria = controller()
    val focus = AriaFocus(page.id, null, SheetArea(40.0, 170.0, 300.0, 400.0), TextRange(10, 16))
    aria.show(listOf(saved.info.id), focus)
    val context = aria.ready()
    assertEquals("lavoro", context.excerpt)
    assertEquals(focus.area, context.images.single().area.area)
    assertTrue(context.visibleArea)
    aria.toggleImage(0)
    assertFalse(aria.ready().images.single().included)
    aria.select(AriaAction.SUMMARY)
    assertEquals("Energia e lavoro", aria.ready().excerpt)
    assertTrue(aria.ready().images.isEmpty())
    aria.select(AriaAction.CHAT)
    assertFalse(aria.ready().images.single().included)
    aria.dismiss()
  }

  @Test fun localSearchDoesNotRevealTheTranscriptOrARestrictedTitleAndLatestInputWins() = runBlocking {
    val first = note()
    val hidden = note("Non leggibile")
    denied.add(hidden.info.id)
    val aria = controller()
    aria.show(emptyList())
    aria.search("trascrizione")
    assertTrue(aria.ready().results.isEmpty())
    aria.search("Non leggibile")
    assertTrue(aria.ready().results.isEmpty())
    aria.search("Non esiste")
    aria.search("lavoro")
    assertEquals(listOf(first.info.id), aria.ready().results.map { it.id })
    aria.show(listOf(first.info.id, hidden.info.id))
    assertEquals(AriaIssue.UNAVAILABLE, aria.ready().issue)
    assertTrue(aria.ready().images.isEmpty())
    aria.dismiss()
  }

  @Test fun severalChosenNotesKeepTheirOrderAndNoNewGrantIsInferredAfterRevocation() = runBlocking {
    val first = note("A")
    val second = note("B")
    val aria = controller()
    aria.show(listOf(second.info.id, first.info.id))
    assertEquals(listOf("B", "A"), aria.ready().images.map { it.title })
    assertFalse(aria.ready().excerpt.contains("trascrizione"))
    denied.add(first.info.id)
    aria.select(AriaAction.GRAMMAR)
    assertEquals(AriaIssue.UNAVAILABLE, aria.ready().issue)
    assertTrue(aria.ready().excerpt.isEmpty())
    aria.dismiss()
  }

  @Test fun repeatingTheSameRequestDuringLoadingCannotLeaveThePanelBusy() = runBlocking {
    val note = note()
    val aria = controller()
    aria.show(listOf(note.info.id))
    repeat(4) { aria.select(AriaAction.CHAT) }
    assertEquals("Energia e lavoro", aria.ready().excerpt)
    repeat(4) { aria.search("Energia") }
    assertEquals(note.info.id, aria.ready().results.single().id)
    aria.search("Another")
    aria.dismiss()
    assertNull(aria.state.value)
  }

  @Test fun anImageToggleRechecksAccessAndRemovesExcerptsOnRevocation() = runBlocking {
    val note = note()
    val aria = controller()
    aria.show(listOf(note.info.id))
    assertEquals(1, aria.ready().images.size)
    denied.add(note.info.id)
    aria.toggleImage(0)
    val state = aria.ready()
    assertEquals(AriaIssue.UNAVAILABLE, state.issue)
    assertTrue(state.excerpt.isEmpty())
    assertTrue(state.images.isEmpty())
    aria.dismiss()
  }

  @Test fun deletionDuringTheLastSearchCheckCannotExposeAPreviousTitle() = runBlocking {
    val saved = note()
    var checks = 0
    val aria = NotebookAria(this, store) {
      checks++
      if (checks == 2) store.save(saved.copy(info = saved.info.copy(trashedAt = 123)))
      val check: (NoteInfo) -> Boolean = { true }
      check
    }
    aria.show(emptyList())
    aria.search("Fisica")
    assertTrue(aria.ready().results.isEmpty())
    aria.dismiss()
  }

  @Test fun objectSelectionDoesNotExpandIntoTheTypedBody() = runBlocking {
    val saved = note()
    val page = saved.pages.single()
    val aria = controller()
    val ids = setOf(page.strokes.single().id)
    aria.show(listOf(saved.info.id), AriaFocus(page.id, null, SheetArea(40.0, 60.0, 410.0, 500.0), null, objects = ids))
    val current = aria.ready()
    assertEquals(ids, current.images.single().area.objects)
    assertTrue(current.excerpt.isEmpty())
    aria.select(AriaAction.GRAMMAR)
    assertEquals(AriaIssue.EMPTY, aria.ready().issue)
    assertTrue(aria.ready().excerpt.isEmpty())
    aria.dismiss()
  }
}
