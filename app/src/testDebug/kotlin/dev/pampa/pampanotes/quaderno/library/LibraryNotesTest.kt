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
    assertEquals(setOf(lab, home), collection.visible(recovered, LibraryView.All).toSet())
    assertEquals(listOf(lab), collection.visible(recovered, LibraryView.Favorites))
    // Una cartella aperta che non si può mostrare torna alla radice, come il titolo della schermata.
    assertEquals(listOf(home), collection.visible(recovered.visit("missing"), LibraryView.Folder))
    assertEquals(listOf(lab), collection.visible(recovered, LibraryView.Folder, "citta", setOf("s")))
    val identified = recovered.copy(folders = recovered.folders + ("missing" to LibraryFolder("Fisica")))
    assertEquals(setOf(lab, hidden, home), collection.visible(identified, LibraryView.All).toSet())
  }

  @Test fun foldersFollowCreationAndAllNotesFollowTheLastOpening() {
    val first = home.copy(id = "first", createdAt = 10L, updatedAt = 500L)
    val second = home.copy(id = "second", createdAt = 20L, updatedAt = 20L)
    val third = home.copy(id = "third", createdAt = 30L, updatedAt = 30L)
    val elsewhere = lab.copy(id = "elsewhere", createdAt = 40L, updatedAt = 40L, pinned = true)
    val collection = LibraryNotes(listOf(first, second, third, elsewhere))
    fun shown(view: LibraryView, opened: Map<String, Long> = emptyMap(), recordings: Set<String> = emptySet()) =
      librarySections(view, collection.visible(library, view, recordings = recordings), opened, ZoneOffset.UTC, false)
        .flatMap { it.second }
    // Le azioni restano nell'ordine del catalogo; la griglia va per creazione.
    assertEquals(listOf(first, second, third), collection.visible(library, LibraryView.Folder))
    assertEquals(listOf(third, second, first), shown(LibraryView.Folder))
    val opened = mapOf("second" to 900L, "elsewhere" to 100L)
    assertEquals(listOf(second, first, elsewhere, third), shown(LibraryView.All, opened))
    assertEquals(listOf(null), librarySections(LibraryView.All, collection.active, opened, ZoneOffset.UTC, false).map { it.first })
    assertEquals(listOf(elsewhere), shown(LibraryView.Favorites, opened))
    assertEquals(listOf(third), shown(LibraryView.Recordings, recordings = setOf("third", "gone")))
    // D56 · Una registrazione senza appunti sta in Registrazioni e nella sua cartella, non in «Tutte le note».
    assertEquals(listOf(second, first, elsewhere), shown(LibraryView.All, opened, recordings = setOf("third")))
    assertEquals(listOf(third, second, first), shown(LibraryView.Folder, recordings = setOf("third")))
    // Un tipo senza note (fogli, presentazioni in anteprima) svuota ogni vista ma non tocca le cartelle.
    val sheets = DocumentTypes.available(preview = true).last()
    assertEquals(emptyList<NoteInfo>(), collection.visible(library, LibraryView.All, type = sheets))
    assertEquals(mapOf(NoteInfo.ROOT to 4, "lab" to 1), collection.counts(library))
  }

  @Test fun theTrashShowsTheNotesOfDeletedFoldersNewestFirstButNeverAnUnclassifiedOne() {
    val tree = library.put("sub", LibraryFolder("Sotto", "lab"))
    val early = lab.copy(id = "early", folderId = "sub", trashedAt = 5L)
    val late = home.copy(id = "late", trashedAt = 9L)
    val withFolder = lab.copy(id = "with", folderId = "sub", trashedAt = 7L)
    val collection = LibraryNotes(listOf(lab, early, late, withFolder, orphan))
    val trashed = tree.trashFolder("sub", 7L)
    val trash = collection.visible(trashed, LibraryView.Trash)
    assertEquals(listOf(late, withFolder, early), librarySections(LibraryView.Trash, trash, emptyMap(), ZoneOffset.UTC, false)
      .single().second)
    assertEquals(listOf("sub" to 1), collection.trashedFolders(trashed))
    assertEquals(emptyList<Pair<String, Int>>(), collection.trashedFolders(tree))
    // La cartella eliminata non si mostra, e le sue note non sono fra «Tutte le note».
    assertEquals(setOf("lab"), trashed.forDisplay().folders.keys)
    assertEquals(listOf(lab), collection.visible(trashed, LibraryView.All))
  }

  @Test fun titleSearchRemainsAccentInsensitiveAndCombinesIdsOnceInCatalogOrder() {
    assertEquals(listOf(lab), notes.visible(library, LibraryView.Folder, " CITTA "))
    val hits = setOf("b", "c", "a", "gone", "d")
    assertEquals(listOf(lab, home), notes.visible(library, LibraryView.Folder, "citta", hits))
    assertEquals(listOf(home), notes.visible(library, LibraryView.Folder, " ", hits))
  }

  @Test fun monthGridGroupsByCreationStablyWithoutReorderingSearch() {
    val older = lab.copy(createdAt = Instant.parse("2024-12-30T00:00:00Z").toEpochMilli())
    val newer = home.copy(createdAt = Instant.parse("2025-12-31T14:00:00Z").toEpochMilli(), updatedAt = 0L)
    val tied = newer.copy(id = "aa")
    val middle = newer.copy(id = "m", createdAt = newer.createdAt - 1000)
    val collection = LibraryNotes(listOf(older, deleted, middle, newer, tied))
    val groups = libraryMonths(listOf(older, middle, newer, tied), ZoneOffset.UTC)
    assertEquals(listOf(YearMonth.of(2025, 12), YearMonth.of(2024, 12)), groups.keys.toList())
    // A parità di creazione decide l'identità: «aa» prima di «b».
    assertEquals(listOf(tied, newer, middle, older), groups.values.flatten())
    assertEquals(listOf(older, middle, newer, tied), collection.visible(library, LibraryView.All, "Roma", setOf("a", "c")))
    assertEquals(listOf(deleted), collection.visible(library, LibraryView.Trash))
    assertEquals(emptyMap<YearMonth, List<NoteInfo>>(), libraryMonths(emptyList(), ZoneOffset.UTC))
  }

  @Test fun monthBoundaryUsesLocalTimeAndTitlesFollowLanguageAndRollover() {
    val december = YearMonth.of(2025, 12)
    val january = december.plusMonths(1)
    val edge = lab.copy(createdAt = Instant.parse("2025-12-31T23:30:00Z").toEpochMilli())
    assertEquals(december, libraryMonths(listOf(edge), ZoneOffset.UTC).keys.single())
    assertEquals(january, libraryMonths(listOf(edge), ZoneId.of("Europe/Rome")).keys.single())
    assertEquals("Questo mese", libraryMonthTitle(december, december, Locale.ITALY, "Questo mese"))
    assertEquals("Dicembre 2025", libraryMonthTitle(december, january, Locale.ITALY, "Questo mese"))
    assertEquals("December 2025", libraryMonthTitle(december, january, Locale.US, "This month"))
    assertEquals("December 2024", libraryMonthTitle(december.minusYears(1), december, Locale.US, "This month"))
  }
}
