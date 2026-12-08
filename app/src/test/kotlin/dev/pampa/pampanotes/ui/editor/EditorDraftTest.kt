package dev.pampa.pampanotes.ui.editor

import androidx.lifecycle.SavedStateHandle
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.NoteTagDao
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.core.repo.StorageRepository
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A2 · «+» in una cartella apre l'editor di una **bozza**: la nota nasce solo con qualcosa di scritto, e il titolo
 * segue la prima riga solo per la bozza, finche' nessuno gliene da' uno.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EditorDraftTest {

  private val dispatcher = StandardTestDispatcher()

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After fun tearDown() = Dispatchers.resetMain()

  private fun repositoryBackedBy(store: MutableMap<String, NoteEntity>): NoteRepository {
    val noteDao = mockk<NoteDao>(relaxed = true)
    coEvery { noteDao.inTransaction(any<suspend () -> NoteEntity?>()) } coAnswers { firstArg<suspend () -> NoteEntity?>().invoke() }
    coEvery { noteDao.get(any()) } answers { store[firstArg()] }
    coEvery { noteDao.getAll(any()) } answers { firstArg<List<String>>().mapNotNull { store[it] } }
    coEvery { noteDao.upsert(any()) } answers { firstArg<NoteEntity>().let { store[it.id] = it } }
    coEvery { noteDao.updateTitle(any(), any(), any()) } answers {
      val id = firstArg<String>()
      store[id]?.let { store[id] = it.copy(title = secondArg(), updatedAt = thirdArg()) }
    }
    coEvery { noteDao.updateBody(any(), any(), any()) } answers {
      val id = firstArg<String>()
      store[id]?.let { store[id] = it.copy(body = secondArg(), updatedAt = thirdArg()) }
    }
    return NoteRepository(noteDao, mockk<NoteTagDao>(relaxed = true), mockk<StorageRepository>(relaxed = true))
  }

  private fun draft(repo: NoteRepository) =
    EditorViewModel(SavedStateHandle(mapOf("noteId" to "draft-1", "draftFolder" to "f1")), repo, InMemoryNoteConflictLinks())

  @Test
  fun leavingADraftWithoutWriting_leavesNoNote() = runTest(dispatcher) {
    val store = linkedMapOf<String, NoteEntity>()
    val vm = draft(repositoryBackedBy(store))
    advanceUntilIdle()
    vm.saveNow()
    advanceUntilIdle()
    assertTrue(store.isEmpty())
    // Solo spazi e a capo: ancora niente.
    vm.setBody("  \n\n ")
    vm.saveNow()
    advanceUntilIdle()
    assertTrue("Nessuna nota vuota nel database (e quindi nel sync)", store.isEmpty())
  }

  @Test
  fun firstWrite_createsTheNoteInItsFolder_andTheTitleFollowsTheFirstLine() = runTest(dispatcher) {
    val store = linkedMapOf<String, NoteEntity>()
    val vm = draft(repositoryBackedBy(store))
    advanceUntilIdle()
    vm.setBody("# Rivoluzione francese\nAppunti")
    vm.saveNow()
    advanceUntilIdle()
    val created = store.getValue("draft-1")
    assertEquals("f1", created.folderId)
    assertEquals("Rivoluzione francese", created.title)
    assertEquals("Rivoluzione francese", vm.uiState.value.title)

    // Finche' nessuno lo tocca, il titolo segue la prima riga.
    vm.setBody("# Rivoluzione francese e Terrore\nAppunti")
    vm.saveNow()
    advanceUntilIdle()
    assertEquals("Rivoluzione francese e Terrore", store.getValue("draft-1").title)
  }

  @Test
  fun aRenameElsewhereWins_andStopsTheAutomaticTitle() = runTest(dispatcher) {
    val store = linkedMapOf<String, NoteEntity>()
    val vm = draft(repositoryBackedBy(store))
    advanceUntilIdle()
    vm.setBody("Prima riga")
    vm.saveNow()
    advanceUntilIdle()
    // Il sync (o un'altra pagina) la rinomina mentre l'editor e' aperto.
    store["draft-1"] = store.getValue("draft-1").copy(title = "Rinominata")
    vm.setBody("Un'altra prima riga")
    vm.saveNow()
    advanceUntilIdle()
    assertEquals("Rinominata", store.getValue("draft-1").title)
    assertEquals("Rinominata", vm.uiState.value.title)
    vm.setBody("Ancora un'altra")
    vm.saveNow()
    advanceUntilIdle()
    assertEquals("Rinominata", store.getValue("draft-1").title)
  }

  @Test
  fun aTitleTypedByTheUser_isKept() = runTest(dispatcher) {
    val store = linkedMapOf<String, NoteEntity>()
    val vm = draft(repositoryBackedBy(store))
    advanceUntilIdle()
    vm.setTitle("Il mio titolo")
    vm.setBody("Prima riga del corpo")
    vm.saveNow()
    advanceUntilIdle()
    assertEquals("Il mio titolo", store.getValue("draft-1").title)
    vm.setBody("Un'altra riga")
    vm.saveNow()
    advanceUntilIdle()
    assertEquals("Il mio titolo", store.getValue("draft-1").title)
  }

  @Test
  fun anExistingNoteCalledUntitled_isNeverRenamedAutomatically() = runTest(dispatcher) {
    val store = linkedMapOf(
      "n1" to NoteEntity(id = "n1", folderId = "f1", title = "Senza titolo", body = "", createdAt = 1L, updatedAt = 1L),
    )
    val vm = EditorViewModel(SavedStateHandle(mapOf("noteId" to "n1")), repositoryBackedBy(store), InMemoryNoteConflictLinks())
    advanceUntilIdle()
    vm.setBody("Una prima riga qualsiasi")
    vm.saveNow()
    advanceUntilIdle()
    assertEquals("Senza titolo", store.getValue("n1").title)
    assertEquals("Una prima riga qualsiasi", store.getValue("n1").body)
  }

  @Test
  fun draftAlreadyPersistedByPreviousPane_preservesPreviousTextInConflictCopy() = runTest(dispatcher) {
    val store = linkedMapOf<String, NoteEntity>()
    val repo = repositoryBackedBy(store)
    // Il nuovo pannello apre la bozza mentre il precedente non ha ancora finito di scrivere su Room.
    val vm = draft(repo)
    advanceUntilIdle()
    // Il pannello precedente completa il suo salvataggio con lo stesso noteId.
    repo.createDraft(id = "draft-1", folderId = "f1", title = "Testo pannello A", body = "Testo pannello A")
    // L'utente digita nel nuovo pannello senza aver visto il testo del pannello A.
    vm.setBody("Testo pannello B")
    vm.saveNow()
    advanceUntilIdle()
    assertEquals("Testo pannello B", store.getValue("draft-1").body)
    val conflicts = store.values.filter { it.id != "draft-1" }
    assertEquals("Il testo del pannello precedente finisce in una copia di conflitto", 1, conflicts.size)
    assertEquals("Testo pannello A", conflicts.single().body)
    assertTrue(vm.uiState.value.conflicts.isNotEmpty())
  }
}
