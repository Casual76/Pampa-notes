package dev.pampa.pampanotes.core.quaderno.library

import androidx.datastore.core.DataStoreFactory
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo.Companion.ROOT
import dev.pampa.pampanotes.core.quaderno.model.Paper
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryPreferencesTest {
  @get:Rule val temporary = TemporaryFolder()

  private val empty = LibraryPreferences()
  private val tree = empty
    .put("a", LibraryFolder("Fisica", icon = "science"))
    .put("b", LibraryFolder("Onde", parentId = "a"))
    .put("c", LibraryFolder("Matematica"))
    .visit("b")

  @Test fun emptyNestedFoldersPathAndPaperSurviveReopeningAndConcurrentUpdates() = runBlocking {
    val file = File(temporary.root, "library.json")
    suspend fun reopen(edit: Boolean): LibraryPreferences {
      val session = SupervisorJob()
      try {
        val store = DataStoreFactory.create(
          serializer = LibrarySerializer,
          scope = CoroutineScope(session + Dispatchers.IO),
        ) { file }
        if (edit) {
          assertEquals(empty, store.data.first())
          store.updateData { tree }
          val paper = async { store.updateData { it.withPaper("b", Paper.GRID) } }
          store.updateData { it.withPaper(ROOT, Paper.RULED) }
          paper.await()
        }
        return store.data.first()
      } finally {
        session.cancelAndJoin()
      }
    }
    val before = reopen(true)
    val restored = reopen(false).recover(emptyList())
    assertEquals(before, restored)
    assertEquals(listOf(ROOT, "a", "b"), restored.lastPath)
    assertEquals("b", restored.currentId)
    assertEquals(tree.folders, restored.folders)
    assertEquals(Paper.RULED, restored.paper(ROOT))
    assertEquals(Paper.PLAIN, restored.paper("a"))
    assertEquals(Paper.GRID, restored.paper("b"))
    assertEquals(Paper.PLAIN, restored.withPaper("b", Paper.PLAIN).paper("b"))
  }

  @Test fun renamedAndMovedParentsKeepIdentityAndRefreshTheBreadcrumb() {
    val moved = tree.put("a", LibraryFolder("Ottica", parentId = "c"))
    assertEquals("Ottica", moved.folders.getValue("a").name)
    assertEquals(listOf(ROOT, "c", "a", "b"), moved.lastPath)
    assertEquals(listOf(ROOT, "c"), moved.visit("c").lastPath)
    assertThrows(IllegalArgumentException::class.java) { moved.put("c", LibraryFolder("C", "b")) }
    assertThrows(IllegalArgumentException::class.java) { moved.put("a", LibraryFolder("A", "a")) }
    assertThrows(IllegalArgumentException::class.java) { moved.put(ROOT, LibraryFolder("Root")) }
    assertThrows(IllegalArgumentException::class.java) { moved.put("x", LibraryFolder("  ")) }
  }

  @Test fun aLostDestinationFallsBackToItsClosestSurvivingAncestor() {
    val lost = tree.copy(folders = tree.folders - "b")
    assertEquals("a", lost.recover(emptyList()).currentId)
    assertEquals(ROOT, lost.copy(folders = emptyMap()).recover(emptyList()).currentId)
  }

  @Test fun missingFoldersReturnOnceAtRootWithoutChangingTheCatalog() {
    val notes = listOf(
      NoteInfo(id = "one", folderId = "orphan"),
      NoteInfo(id = "two", folderId = "orphan"),
      NoteInfo(id = "three", folderId = "b"),
    )
    val repaired = tree.copy(folders = tree.folders - "a").recover(notes)
    assertEquals(setOf("b", "c", "orphan"), repaired.folders.keys)
    assertTrue(repaired.folders.values.all { it.parentId == ROOT })
    assertEquals(listOf(ROOT, "b"), repaired.lastPath)
    assertEquals(listOf("one", "two"), repaired.visit("orphan").visibleNotes(notes, "").map { it.id })
    val renamed = repaired.put("orphan", LibraryFolder("Recupero"))
    assertEquals(renamed, renamed.recover(notes))
    assertEquals("orphan", notes.first().folderId)
  }

  @Test fun aMalformedCycleCannotHideRestoredNotesOrLoopInTheBreadcrumb() {
    val invalid = tree.copy(folders = tree.folders + ("a" to LibraryFolder("Fisica", "b")))
    val repaired = invalid.recover(listOf(NoteInfo(folderId = "b")))
    assertEquals("b", repaired.currentId)
    assertEquals(ROOT, repaired.lastPath.first())
    assertEquals(repaired.lastPath.distinct(), repaired.lastPath)
    assertEquals(repaired, repaired.recover(emptyList()))
  }

  @Test fun searchIsGlobalAndAccentInsensitiveInCatalogOrderAndClearingItRestoresTheFolder() {
    val catalog = listOf(
      NoteInfo(id = "one", title = "Gravità", folderId = "c"),
      NoteInfo(id = "two", title = "La gravita\u0300", folderId = "b"),
      NoteInfo(id = "three", title = "Luce", folderId = "b", tags = setOf("gravita")),
    )
    assertEquals(catalog.take(2), tree.visibleNotes(catalog, "  GRAVITA "))
    assertEquals(catalog.drop(1), tree.visibleNotes(catalog, "  "))
    assertEquals("b", tree.currentId)
  }

  @Test fun aBrokenPreferencesFileIsNotSilentlyReplaced() {
    val file = temporary.newFile().apply { writeText("{") }
    assertThrows(IOException::class.java) {
      runBlocking { file.inputStream().use { LibrarySerializer.readFrom(it) } }
    }
    assertEquals("{", file.readText())
  }

  @Test fun recoveredPathsCannotImplyPermissionForAria() = runBlocking {
    val note = NoteInfo(folderId = "orphan")
    val repaired = tree.recover(listOf(note)).put("orphan", LibraryFolder("Recovered"))
    val bytes = java.io.ByteArrayOutputStream()
    LibrarySerializer.writeTo(repaired.visit("a"), bytes)
    val restored = LibrarySerializer.readFrom(bytes.toByteArray().inputStream())
    assertFalse(restored.classified("orphan"))
    assertTrue(restored.classified(ROOT))
    assertTrue(restored.classified("a"))
    assertFalse(restored.classified("unknown"))
    val broken = tree.copy(folders = tree.folders + ("a" to LibraryFolder("Parent", "b")))
    val fixed = broken.recover(emptyList())
    assertFalse(fixed.classified("a"))
    assertFalse(fixed.classified("b"))
    assertTrue(fixed.classified("c"))
  }

  /** N2a · Il passo delle righe si ricorda per cartella come la carta, e non si scrive finché resta quello di serie. */
  @Test fun theLineSpacingIsRememberedPerFolderAndWrittenOnlyWhenChosen() = runBlocking<Unit> {
    assertEquals(100, tree.spacing("b"))
    val wide = tree.withSpacing("b", 150)
    assertEquals(150, wide.spacing("b"))
    assertEquals(100, wide.spacing("a"))
    assertEquals(tree, wide.withSpacing("b", 100))
    val bytes = java.io.ByteArrayOutputStream().also { LibrarySerializer.writeTo(tree, it) }.toString()
    assertFalse("spacings" in bytes)
    assertEquals(wide, LibrarySerializer.readFrom(java.io.ByteArrayOutputStream().also {
      LibrarySerializer.writeTo(wide, it) }.toByteArray().inputStream()))
    assertThrows(IllegalArgumentException::class.java) { tree.withSpacing("b", 90) }
  }

  /** N3/N4b · L'ordinamento si ricorda per cartella, non si scrive finché resta creazione (D55), e sparisce con il cestino. */
  @Test fun folderSortIsRememberedPerFolderAndCleanedUpOnPurge() = runBlocking<Unit> {
    assertEquals(NoteSort.CREATED, tree.sort("b"))
    val byTitle = tree.withSort("b", NoteSort.TITLE)
    assertEquals(NoteSort.TITLE, byTitle.sort("b"))
    assertEquals(NoteSort.CREATED, byTitle.sort("a"))
    assertEquals(tree, byTitle.withSort("b", NoteSort.CREATED))
    val defaultBytes = java.io.ByteArrayOutputStream().also { LibrarySerializer.writeTo(tree, it) }.toString()
    assertFalse("sorts" in defaultBytes)
    val saved = java.io.ByteArrayOutputStream().also { LibrarySerializer.writeTo(byTitle, it) }.toByteArray()
    assertEquals(byTitle, LibrarySerializer.readFrom(saved.inputStream()))
    val purged = byTitle.trashFolder("b", 10L).purgeFolders(emptyList()) { _, _ -> true }
    assertEquals(NoteSort.CREATED, purged.sort("b"))
    assertFalse("b" in purged.sorts)
  }

  /** N4b · Quando le Impostazioni usano una carta/passo diversi da Bianca/100, la singola cartella può comunque scegliere Bianca/100. */
  @Test fun folderCanExplicitlyOverrideBackToPlainAndDefaultSpacingAgainstSettingsFallback() {
    assertEquals(Paper.GRID, tree.paper("b", fallback = Paper.GRID))
    assertEquals(125, tree.spacing("b", fallback = 125))
    val overridden = tree
      .withPaper("b", Paper.PLAIN, fallback = Paper.GRID)
      .withSpacing("b", 100, fallback = 125)
    assertEquals(Paper.PLAIN, overridden.paper("b", fallback = Paper.GRID))
    assertEquals(100, overridden.spacing("b", fallback = 125))
    // Tornare alla scelta delle Impostazioni rimuove la sovrascrittura della cartella.
    val inherited = overridden
      .withPaper("b", Paper.GRID, fallback = Paper.GRID)
      .withSpacing("b", 125, fallback = 125)
    assertFalse("b" in inherited.papers)
    assertFalse("b" in inherited.spacings)
  }
}
