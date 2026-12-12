package dev.pampa.pampanotes.core.quaderno.library

import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo.Companion.ROOT
import dev.pampa.pampanotes.core.quaderno.model.Paper
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** N3 · D52: una cartella va nel cestino con tutto quello che contiene, e ne esce allo stesso modo. */
class LibraryTrashTest {
  private val day = 24L * 60 * 60 * 1000
  private val school = LibraryPreferences()
    .put("school", LibraryFolder("Scuola"))
    .put("history", LibraryFolder("Storia", "school"))
    .put("modern", LibraryFolder("Moderna", "history"))
    .put("physics", LibraryFolder("Fisica", "school"))
    .put("home", LibraryFolder("Casa"))
    .withPaper("history", Paper.RULED)
    .visit("modern")

  @Test fun aFolderGoesToTheTrashWithItsSubfoldersAndThePathLeavesIt() {
    val trashed = school.trashFolder("history", at = 500L)
    assertEquals(setOf("history", "modern"), trashed.folders.filterValues { it.trashedAt == 500L }.keys)
    assertNull(trashed.folders.getValue("physics").trashedAt)
    assertTrue(trashed.inTrash("modern"))
    assertTrue(trashed.inTrash("history"))
    assertFalse(trashed.inTrash("school"))
    assertFalse(trashed.inTrash(ROOT))
    assertEquals(listOf(ROOT, "school"), trashed.lastPath)
    assertEquals(listOf("history"), trashed.trashedRoots())
    // La cartella resta classificata: le note eliminate con lei si vedono nel cestino e si ripristinano.
    assertTrue(trashed.classified("modern"))
    assertEquals(setOf("school", "physics", "home"), trashed.withoutTrash().folders.keys)
    assertEquals(setOf("history", "modern"), school.subtree("history"))
    assertThrows(IllegalArgumentException::class.java) { school.trashFolder(ROOT, 1L) }
    assertThrows(IllegalArgumentException::class.java) { school.trashFolder("absent", 1L) }
  }

  @Test fun aSubfolderDeletedEarlierKeepsItsOwnMomentAndStaysInTheTrash() {
    val first = school.trashFolder("modern", at = 100L)
    val both = first.trashFolder("history", at = 200L)
    assertEquals(100L, both.folders.getValue("modern").trashedAt)
    assertEquals(200L, both.folders.getValue("history").trashedAt)
    assertEquals(listOf("history"), both.trashedRoots())
    val restored = both.restoreFolder("history")
    assertNull(restored.folders.getValue("history").trashedAt)
    assertEquals(100L, restored.folders.getValue("modern").trashedAt)
    assertEquals(listOf("modern"), restored.trashedRoots())
  }

  @Test fun restoringANoteBringsBackOnlyTheFoldersAboveIt() {
    val trashed = school.trashFolder("school", at = 300L)
    val revived = trashed.reviveAncestors("modern")
    assertNull(revived.folders.getValue("school").trashedAt)
    assertNull(revived.folders.getValue("history").trashedAt)
    assertNull(revived.folders.getValue("modern").trashedAt)
    assertEquals(300L, revived.folders.getValue("physics").trashedAt)
    assertEquals(listOf("physics"), revived.trashedRoots())
    assertSame(school, school.reviveAncestors("modern"))
    assertSame(school, school.reviveAncestors(ROOT))
  }

  @Test fun expiredAndEmptyFoldersLeaveTheLibraryWithTheirPaper() {
    val trashed = school.trashFolder("history", at = 0L)
      .put("later", LibraryFolder("Dopo"))
      .trashFolder("later", at = 20 * day)
    val note = NoteInfo(id = "n", folderId = "modern", trashedAt = 0L)
    val now = 31 * day
    // Una nota ancora dentro tiene la cartella, anche scaduta.
    assertEquals(trashed, trashed.purgeFolders(listOf(note)) { _, at -> TrashPolicy.expired(at, now) })
    val purged = trashed.purgeFolders(emptyList()) { _, at -> TrashPolicy.expired(at, now) }
    assertFalse("history" in purged.folders)
    assertFalse("modern" in purged.folders)
    assertTrue("later" in purged.folders)
    assertEquals(Paper.PLAIN, purged.paper("history"))
    assertFalse("history" in purged.papers)
    val emptied = trashed.purgeFolders(emptyList()) { _, _ -> true }
    assertEquals(setOf("later"), trashed.purgeFolders(emptyList()) { id, _ -> id == "history" }.trashedRoots().toSet())
    assertEquals(setOf("school", "physics", "home"), emptied.folders.keys)
  }

  @Test fun theTrashKeepsANoteThirtyDays() {
    val trashedAt = 1_000L
    assertFalse(TrashPolicy.expired(trashedAt, trashedAt + 30 * day - 1))
    assertTrue(TrashPolicy.expired(trashedAt, trashedAt + 30 * day))
    assertEquals(30, TrashPolicy.daysLeft(trashedAt, trashedAt))
    assertEquals(30, TrashPolicy.daysLeft(trashedAt, trashedAt + 1))
    assertEquals(1, TrashPolicy.daysLeft(trashedAt, trashedAt + 29 * day + 1))
    assertEquals(0, TrashPolicy.daysLeft(trashedAt, trashedAt + 40 * day))
    // Un orologio di un altro dispositivo avanti non fa scadere niente prima del tempo.
    assertFalse(TrashPolicy.expired(trashedAt + 5 * day, trashedAt))
    assertEquals(30, TrashPolicy.daysLeft(trashedAt + 5 * day, trashedAt))
    val notes = listOf(
      NoteInfo(id = "old", trashedAt = 0L),
      NoteInfo(id = "new", trashedAt = 25 * day),
      NoteInfo(id = "active"),
    )
    assertEquals(listOf("old"), TrashPolicy.expiredNotes(notes, 31 * day).map { it.id })
  }

  @Test fun anUntouchedLibraryIsWrittenByteForByteAsBefore() = runBlocking {
    fun bytes(value: LibraryPreferences) = ByteArrayOutputStream().also {
      runBlocking { LibrarySerializer.writeTo(value, it) }
    }.toString(Charsets.UTF_8)
    assertFalse("trashedAt" in bytes(school))
    val trashed = school.trashFolder("history", at = 42L)
    val text = bytes(trashed)
    assertTrue("trashedAt" in text)
    assertEquals(trashed, LibrarySerializer.readFrom(text.byteInputStream()))
  }

  @Test fun aFolderWithTwoSubfoldersAndFifteenNotesComesBackWhole() {
    val library = LibraryPreferences()
      .put("subject", LibraryFolder("Materia"))
      .put("one", LibraryFolder("Uno", "subject"))
      .put("two", LibraryFolder("Due", "subject"))
    val notes = (0 until 15).map { NoteInfo(id = "n$it", folderId = listOf("subject", "one", "two")[it % 3]) }
    val scope = library.subtree("subject")
    assertEquals(15, notes.count { it.folderId in scope })
    val trashed = library.trashFolder("subject", at = 7L)
    assertTrue(notes.all { trashed.inTrash(it.folderId) && trashed.classified(it.folderId) })
    val back = trashed.restoreFolder("subject")
    assertEquals(library.folders, back.folders)
    assertTrue(notes.none { back.inTrash(it.folderId) })
  }

  /** L3 · Da qui in avanti un campo nuovo nell'albero non rende illeggibili le cartelle. */
  @Test fun aTreeWrittenByANewerBuildStillReads() = runBlocking {
    val text = """{"folders":{"a":{"name":"Fisica","colour":"blue"}},"lastPath":["root","a"],"layout":"grid"}"""
    val read = LibrarySerializer.readFrom(text.byteInputStream())
    assertEquals("Fisica", read.folders.getValue("a").name)
    assertEquals("a", read.currentId)
  }
}
