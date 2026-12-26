package dev.pampa.pampanotes.core.quaderno.library

import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import org.junit.Assert.*
import org.junit.Test

/** D55 · Nelle cartelle si va per creazione; «Tutte le note» per ultima apertura. */
class LibraryOrderTest {
  private val notes = listOf(
    NoteInfo(id = "a", createdAt = 10L, updatedAt = 90L),
    NoteInfo(id = "b", createdAt = 30L, updatedAt = 40L),
    NoteInfo(id = "c", createdAt = 20L, updatedAt = 20L),
    NoteInfo(id = "d", createdAt = 30L, updatedAt = 31L),
  )

  @Test fun insideAFolderTheNewestCreationComesFirstAndTiesFollowTheIdentity() {
    assertEquals(listOf("b", "d", "c", "a"), LibraryOrder.byCreation(notes).map { it.id })
  }

  @Test fun notesCreatedOrOpenedInTheSameMillisecondFollowTheirIdentity() {
    // Un'importazione a gruppi crea più note nello stesso millisecondo: l'ordine non dipende da quello del catalogo.
    val batch = listOf(NoteInfo(id = "z", createdAt = 5L, updatedAt = 5L), NoteInfo(id = "a", createdAt = 5L, updatedAt = 5L))
    assertEquals(listOf("a", "z"), LibraryOrder.byCreation(batch).map { it.id })
    assertEquals(listOf("a", "z"), LibraryOrder.byLastOpened(batch, emptyMap()).map { it.id })
    assertEquals(listOf("a", "z"), LibraryOrder.byLastOpened(batch, mapOf("a" to 9L, "z" to 9L)).map { it.id })
  }

  @Test fun allNotesFollowTheLastOpeningAndFallBackToTheLastChange() {
    val opened = mapOf("c" to 100L, "b" to 35L)
    // c aperta per ultima; a mai aperta ma cambiata a 90; b aperta a 35; d mai aperta, cambiata a 31.
    assertEquals(listOf("c", "a", "b", "d"), LibraryOrder.byLastOpened(notes, opened).map { it.id })
    assertEquals(listOf("a", "b", "d", "c"), LibraryOrder.byLastOpened(notes, emptyMap()).map { it.id })
  }

  @Test fun openingsAreBoundedAndForgetNotesThatAreGone() {
    var openings = OpenedNotes(capacity = 3)
    openings = openings.record("a", 1L).record("b", 2L).record("c", 3L).record("a", 4L).record("d", 5L)
    assertEquals(mapOf("c" to 3L, "a" to 4L, "d" to 5L), openings.at)
    assertEquals(listOf("d", "a", "c"), openings.recent())
    assertEquals(listOf("a", "c"), openings.recent(except = "d"))
    assertEquals(mapOf("a" to 4L), openings.retain(setOf("a", "b")).at)
    // Un orologio tornato indietro non rimette in fondo la nota aperta adesso.
    assertEquals(listOf("c", "d", "a"), openings.record("c", 0L).recent())
    assertThrows(IllegalArgumentException::class.java) { OpenedNotes(capacity = 0) }
  }

  @Test fun openingsSurviveTheirOwnTextAndIgnoreDamagedEntries() {
    val openings = OpenedNotes().record("a", 1L).record("b", 2L)
    assertEquals(openings, OpenedNotes.decode(openings.encode()))
    assertEquals(OpenedNotes(), OpenedNotes.decode("{"))
    assertEquals(OpenedNotes(), OpenedNotes.decode(null))
    assertEquals(mapOf("ok" to 3L), OpenedNotes.decode("""[["ok",3],["../x",4],["bad"],[5,6]]""").at)
  }

  @Test fun folderSortSupportsModifiedAndTitleWithBlankTitlesLast() {
    val titled = listOf(
      NoteInfo(id = "u1", title = "", createdAt = 50L, updatedAt = 10L),
      NoteInfo(id = "z", title = "Zolfo", createdAt = 10L, updatedAt = 90L),
      NoteInfo(id = "a", title = "àncora", createdAt = 20L, updatedAt = 40L),
      NoteInfo(id = "b", title = "Acqua", createdAt = 30L, updatedAt = 70L),
      NoteInfo(id = "u2", title = "   ", createdAt = 60L, updatedAt = 80L),
    )
    assertEquals(listOf("z", "u2", "b", "a", "u1"), LibraryOrder.sort(titled, NoteSort.MODIFIED).map { it.id })
    assertEquals(listOf("b", "a", "z", "u2", "u1"), LibraryOrder.sort(titled, NoteSort.TITLE, java.util.Locale.ITALY).map { it.id })
    assertEquals(listOf("u2", "u1", "b", "a", "z"), LibraryOrder.sort(titled, NoteSort.CREATED).map { it.id })
  }

  @Test fun autoTitleTakesFirstTypedLineIgnoringInlinePhotosAndRespectingSurrogates() {
    val blank = dev.pampa.pampanotes.core.quaderno.model.NotebookDocument()
    assertEquals("", AutoTitle.derive(blank))
    val withPhoto = dev.pampa.pampanotes.core.quaderno.model.NotebookDocument(
      pages = listOf(
        dev.pampa.pampanotes.core.quaderno.model.NotePage(
          text = dev.pampa.pampanotes.core.quaderno.model.PageText("\n  \uFFFC \n  Lezione   3:\tTermodinamica \nSeconda riga"),
        ),
      ),
    )
    assertEquals("Lezione 3: Termodinamica", AutoTitle.derive(withPhoto))
    val emojiPrefix = "A".repeat(AutoTitle.MAX_LENGTH - 1) + "\uD83D\uDE00tail"
    val truncated = AutoTitle.firstLine(emojiPrefix)
    assertEquals("A".repeat(AutoTitle.MAX_LENGTH - 1), truncated)
    assertFalse(truncated.last().isHighSurrogate())
  }

  /** Lotto CZ · Which line gives the title, and whether somebody has gone on after it. */
  @Test fun aTitleIsFinishedOnlyWhenSomethingFollowsIt() {
    fun note(vararg pages: String) = NotebookDocument(pages = pages.map { NotePage(text = PageText(it)) })
    for (unfinished in listOf(note(""), note("Lezi"), note("Lezi\n"), note("\n\nLezi"), note("\uFFFC\nLezi"), note("", "Lezi"), note("Lezi", "\n \u2028")))
      assertFalse(unfinished.pages.joinToString("|") { it.text.value }, AutoTitle.isFinished(unfinished))
    for (finished in listOf(note("Lezione 4\nIl primo principio"), note("Lezione 4", "Il primo principio"), note("", "Lezione 4", "Corpo"),
      note("Lezione 4\u2028Corpo"), note("Lezi", "A\nB")))
      assertTrue(finished.pages.joinToString("|") { it.text.value }, AutoTitle.isFinished(finished))
  }
}
