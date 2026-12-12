package dev.pampa.pampanotes.quaderno.library

import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryNotesTest {
  private val lab = NoteInfo(id = "a", folderId = "lab", title = "Città", pinned = true)
  private val home = NoteInfo(id = "b", title = "Roma")
  private val deleted = lab.copy(id = "c", trashedAt = 0L)
  private val orphan = deleted.copy(id = "d", folderId = "unknown")
  private val notes = LibraryNotes(listOf(lab, deleted, home, orphan))
  private val library = LibraryPreferences().put("lab", LibraryFolder("Lab")).recover(notes.active)

  @Test fun onlyActiveNotesRecoverFoldersAndContributeToCounts() {
    assertEquals(setOf("lab"), library.folders.keys)
    assertEquals(mapOf(NoteInfo.ROOT to 2, "lab" to 1), notes.counts(library))
    assertEquals(listOf(home), notes.visible(library, LibraryView.Folder))
    assertEquals(listOf(lab), notes.visible(library.visit("lab"), LibraryView.Folder))
    assertEquals(listOf(lab), notes.visible(library, LibraryView.Favorites))
    assertEquals(listOf(deleted, orphan), notes.visible(library, LibraryView.Trash))
  }

  @Test fun titleSearchRemainsAccentInsensitiveAndCombinesIdsOnceInCatalogOrder() {
    assertEquals(listOf(lab), notes.visible(library, LibraryView.Folder, " CITTA "))
    val hits = setOf("b", "c", "a", "gone", "d")
    assertEquals(listOf(lab, home), notes.visible(library, LibraryView.Folder, "citta", hits))
    assertEquals(listOf(home), notes.visible(library, LibraryView.Folder, " ", hits))
  }
}
