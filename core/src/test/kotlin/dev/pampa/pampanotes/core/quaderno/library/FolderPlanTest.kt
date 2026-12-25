package dev.pampa.pampanotes.core.quaderno.library

import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.quaderno.backup.BackupLayout
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.Paper
import org.junit.Assert.*
import org.junit.Test

/** Lotto CL · The folders of a term come in with their notes. */
class FolderPlanTest {
  private val root = NoteInfo.ROOT
  private var next = 0
  private fun id() = "n${next++}"
  private val library = LibraryPreferences(folders = mapOf("uni" to LibraryFolder("Università"), "fis" to LibraryFolder("Fisica", "uni"),
    "old" to LibraryFolder("Chimica", "uni", trashedAt = 5L)))

  @Test fun everyFileGoesWhereItWas() {
    val plan = library.planFolders(root, listOf(listOf("università", " FISICA "), listOf("Università", "Chimica", "Trimestre 1"), listOf("Università", "Chimica"), emptyList(),
      listOf("Università", "Chimica", "Trimestre 1")), ::id)
    assertEquals("the one which is there, whatever its capitals", "fis", plan.destinations[0])
    assertEquals(plan.destinations[1], plan.destinations[4])
    assertEquals(root, plan.destinations[3])
    assertEquals(listOf("Chimica", "Trimestre 1"), plan.created.values.map { it.name })
    assertEquals("not the one in the bin", "uni", plan.created.getValue(plan.destinations[2]).parentId)
    assertEquals(listOf("Università", "Chimica", "Trimestre 1"), plan.label(plan.destinations[1], library, root))
    assertEquals(listOf("Chimica"), plan.label(plan.destinations[2], library, "uni"))
    // Only what is used is made, with the ones around it.
    val made = library.withFolders(plan, setOf(plan.destinations[1]))
    assertEquals(listOf("uni", plan.destinations[2], plan.destinations[1]), made.pathTo(plan.destinations[1]).drop(1))
    assertEquals(library, library.withFolders(plan, setOf("fis")))
    // They did not come in after all, and a second time nothing is made twice.
    assertEquals(library, made.withoutFolders(plan.created, emptySet()))
    assertEquals(made, made.withoutFolders(plan.created, setOf(plan.destinations[1])))
    // Somebody has already put a hand on one of them: it is theirs, and the one around it stays too.
    val inside = plan.destinations[1]
    val theirs = listOf(made.copy(folders = made.folders + (inside to made.folders.getValue(inside).copy(name = "Esame"))), made.trashFolder(inside, 3L),
      made.copy(papers = mapOf(inside to Paper.GRID)), made.copy(sortReversed = setOf(inside)))
    for (library in theirs) assertEquals(library, library.withoutFolders(plan.created, emptySet()))
    assertEquals(made, made.withFolders(plan, plan.destinations.toSet()))
    assertTrue(made.planFolders(root, listOf(listOf("Università", "Chimica", "Trimestre 1")), ::id).created.isEmpty())
  }

  @Test fun aFolderWhichHasGoneInTheMeantimeIsNotBroughtBack() {
    val plan = library.planFolders("fis", listOf(listOf("Laboratorio")), ::id)
    assertThrows(IllegalArgumentException::class.java) { library.trashFolder("uni", 9L).withFolders(plan, plan.destinations.toSet()) }
    // Also one which was already there, and one in the bin is never where one begins.
    assertThrows(IllegalArgumentException::class.java) { library.trashFolder("uni", 9L).withFolders(plan, setOf("fis")) }
    assertThrows(IllegalArgumentException::class.java) { library.planFolders("old", listOf(listOf("x")), ::id) }
    assertTrue("inside of the bin it does not count", "fis" !in library.trashFolder("uni", 9L).planFolders(root, listOf(listOf("Università", "Fisica")), ::id).destinations)
    val long = library.planFolders(root, listOf(listOf("x".repeat(500)), listOf("   "), listOf("a", "", "b")), ::id)
    assertEquals(200, long.created.values.first().name.length)
    val entered = library.withFolders(long, long.destinations.toSet() - root)
    assertTrue("a second time it is the same one", entered.planFolders(root, listOf(listOf("x".repeat(500)), listOf("A\n")), ::id).created.isEmpty())
    assertEquals(root, long.destinations[1])
    assertEquals(listOf("a", "b"), long.label(long.destinations[2], library, root))
  }

  /** Lotto CU · A backup made on purpose does not stop the app, and what comes out of it can always be kept in a copy of the library. */
  @Test fun aTreeWithoutAnEndIsCut() {
    fun folder(id: String, parent: String?, icon: String? = null) = FolderEntity(id, id, parent, icon = icon, createdAt = 1, updatedAt = 1)
    val chain = List(15_000) { folder("f$it", "f${it + 1}", icon = "x".repeat(200)) }
    for (old in listOf(chain, chain.asReversed(), listOf(folder("a", "b"), folder("b", "c"), folder("c", "a")))) {
      val plan = LibraryPreferences().planOldFolders(old, "Registrazioni")
      val made = LibraryPreferences().withFolders(plan.plan, plan.plan.created.keys)
      BackupLayout(made, emptySet()).validate()
      assertTrue(old.all { made.classified(plan.place(it.id)) && made.pathTo(plan.place(it.id)).size <= 70 })
    }
  }
}
