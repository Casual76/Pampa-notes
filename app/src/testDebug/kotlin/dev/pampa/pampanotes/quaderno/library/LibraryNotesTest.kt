package dev.pampa.pampanotes.quaderno.library

import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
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
    assertEquals(listOf(deleted), notes.visible(library, LibraryView.Trash))
  }

  @Test fun unknownAncestorsRemainHiddenAfterRecoveryAndEvenWithAnExplicitSearchHit() {
    val hidden = lab.copy(id = "s", folderId = "missing")
    val collection = LibraryNotes(listOf(lab, hidden, home))
    val recovered = library.recover(collection.active)
    assertEquals(listOf(lab, home), collection.visible(recovered, LibraryView.Recent))
    assertEquals(listOf(lab), collection.visible(recovered, LibraryView.Favorites))
    assertEquals(emptyList<NoteInfo>(), collection.visible(recovered.visit("missing"), LibraryView.Folder))
    assertEquals(listOf(lab), collection.visible(recovered, LibraryView.Folder, "citta", setOf("s")))
    val identified = recovered.copy(folders = recovered.folders + ("missing" to LibraryFolder("Fisica")))
    assertEquals(listOf(lab, hidden, home), collection.visible(identified, LibraryView.Recent))
  }

  @Test fun titleSearchRemainsAccentInsensitiveAndCombinesIdsOnceInCatalogOrder() {
    assertEquals(listOf(lab), notes.visible(library, LibraryView.Folder, " CITTA "))
    val hits = setOf("b", "c", "a", "gone", "d")
    assertEquals(listOf(lab, home), notes.visible(library, LibraryView.Folder, "citta", hits))
    assertEquals(listOf(home), notes.visible(library, LibraryView.Folder, " ", hits))
  }

  @Test fun monthGridOrdersEditsStablyWithoutReorderingCatalogSelectionOrSearch() {
    val older = lab.copy(updatedAt = Instant.parse("2024-12-30T00:00:00Z").toEpochMilli())
    val newer = home.copy(updatedAt = Instant.parse("2025-12-31T14:00:00Z").toEpochMilli())
    val tied = newer.copy(id = "aa")
    val middle = newer.copy(id = "m", updatedAt = newer.updatedAt - 1000)
    val collection = LibraryNotes(listOf(older, deleted, middle, newer, tied))
    val recent = collection.visible(library.visit("lab"), LibraryView.Recent)
    val groups = libraryMonths(recent, ZoneOffset.UTC)
    assertEquals(listOf(YearMonth.of(2025, 12), YearMonth.of(2024, 12)), groups.keys.toList())
    assertEquals(listOf(newer, tied, middle, older), groups.values.flatten())
    assertEquals(listOf(older, middle, newer, tied), recent)
    assertEquals(recent, collection.visible(library, LibraryView.Recent, "Roma", setOf("a", "c")))
    assertEquals(listOf(deleted), collection.visible(library, LibraryView.Trash))
    assertEquals(emptyMap<YearMonth, List<NoteInfo>>(), libraryMonths(emptyList(), ZoneOffset.UTC))
  }

  @Test fun monthBoundaryUsesLocalTimeAndTitlesFollowLanguageAndRollover() {
    val december = YearMonth.of(2025, 12)
    val january = december.plusMonths(1)
    val edge = lab.copy(updatedAt = Instant.parse("2025-12-31T23:30:00Z").toEpochMilli())
    assertEquals(december, libraryMonths(listOf(edge), ZoneOffset.UTC).keys.single())
    assertEquals(january, libraryMonths(listOf(edge), ZoneId.of("Europe/Rome")).keys.single())
    assertEquals("Questo mese", libraryMonthTitle(december, december, Locale.ITALY, "Questo mese"))
    assertEquals("Dicembre 2025", libraryMonthTitle(december, january, Locale.ITALY, "Questo mese"))
    assertEquals("December 2025", libraryMonthTitle(december, january, Locale.US, "This month"))
    assertEquals("December 2024", libraryMonthTitle(december.minusYears(1), december, Locale.US, "This month"))
  }
}
