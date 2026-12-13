package dev.pampa.pampanotes.core.quaderno.library

import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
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
}
