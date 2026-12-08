package dev.pampa.pampanotes.ui.editor

import androidx.lifecycle.SavedStateHandle
import dev.antigravity.fluidengine.revisions.FluidVersionDecision
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.NoteTagDao
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.core.repo.StorageRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorConflictResolutionTest {

  private val dispatcher = StandardTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  private fun note(id: String, title: String, body: String, updatedAt: Long = 1_000L) = NoteEntity(
    id = id,
    folderId = "f1",
    title = title,
    body = body,
    createdAt = 500L,
    updatedAt = updatedAt,
  )

  private fun realRepositoryBackedBy(store: MutableMap<String, NoteEntity>): NoteRepository {
    val noteDao = mockk<NoteDao>(relaxed = true)
    val tagDao = mockk<NoteTagDao>(relaxed = true)
    val storage = mockk<StorageRepository>(relaxed = true)

    coEvery { noteDao.inTransaction(any<suspend () -> NoteEntity?>()) } coAnswers {
      val block = firstArg<suspend () -> NoteEntity?>()
      block()
    }
    coEvery { noteDao.get(any()) } answers { store[firstArg()] }
    coEvery { noteDao.getAll(any()) } answers { firstArg<List<String>>().mapNotNull { store[it] } }
    coEvery { noteDao.upsert(any()) } answers {
      val entity = firstArg<NoteEntity>()
      store[entity.id] = entity
    }
    coEvery { noteDao.updateTitle(any(), any(), any()) } answers {
      val id = firstArg<String>()
      val title = secondArg<String>()
      val ts = thirdArg<Long>()
      store[id]?.let { store[id] = it.copy(title = title, updatedAt = ts) }
    }
    coEvery { noteDao.updateBody(any(), any(), any()) } answers {
      val id = firstArg<String>()
      val body = secondArg<String>()
      val ts = thirdArg<Long>()
      store[id]?.let { store[id] = it.copy(body = body, updatedAt = ts) }
    }
    coEvery { noteDao.delete(any()) } answers { store.remove(firstArg()) }
    return NoteRepository(noteDao, tagDao, storage)
  }

  @Test
  fun saveConflict_keepCurrent_deletesCopyInTransactionAndClearsPersistedLinks() = runTest(dispatcher) {
    val store = linkedMapOf("n1" to note("n1", "Appunti", "Originale", updatedAt = 1_000L))
    val repo = realRepositoryBackedBy(store)
    val links = InMemoryNoteConflictLinks()

    val vm = EditorViewModel(SavedStateHandle(mapOf("noteId" to "n1")), repo, links)
    advanceUntilIdle()

    // Simula un sync arrivato mentre l'utente stava modificando la nota.
    store["n1"] = store["n1"]!!.copy(body = "Versione da altro dispositivo", updatedAt = 2_000L)
    vm.setBody("Versione locale")
    vm.saveNow()
    advanceUntilIdle()

    val conflict = vm.uiState.value.conflicts.single()
    assertEquals(listOf(conflict.conflictNoteId), links.get("n1"))
    assertTrue(conflict.conflictNoteId in store)

    val mainToken = vm.uiState.value.currentRevisionToken
    var resolved = false
    vm.resolveConflict(
      FluidVersionDecision(keep = listOf(mainToken), shown = listOf(mainToken, conflict.revisionToken)),
    ) { resolved = true }
    advanceUntilIdle()

    assertTrue(resolved)
    assertNull(vm.uiState.value.conflictTitle)
    assertTrue(vm.uiState.value.conflicts.isEmpty())
    assertTrue(links.get("n1").isEmpty())
    assertFalse(conflict.conflictNoteId in store)
    assertEquals("Versione locale", store["n1"]?.body)
  }

  @Test
  fun saveConflict_keepOther_preservesUnsavedTitleEditAndUpdatesBaseBody() = runTest(dispatcher) {
    val store = linkedMapOf("n1" to note("n1", "Appunti", "Originale", updatedAt = 1_000L))
    val repo = realRepositoryBackedBy(store)
    val links = InMemoryNoteConflictLinks()

    val vm = EditorViewModel(SavedStateHandle(mapOf("noteId" to "n1")), repo, links)
    advanceUntilIdle()

    store["n1"] = store["n1"]!!.copy(body = "Versione dal tablet", updatedAt = 2_000L)
    vm.setBody("Versione locale")
    vm.saveNow()
    advanceUntilIdle()

    val conflict = vm.uiState.value.conflicts.single()
    // Rinomina la nota SENZA attendere il timer di salvataggio automatico, poi sceglie «Tieni l'altra».
    vm.setTitle("Appunti rinominati")
    val mainToken = vm.uiState.value.currentRevisionToken

    var resolved = false
    vm.resolveConflict(
      FluidVersionDecision(keep = listOf(conflict.revisionToken), shown = listOf(mainToken, conflict.revisionToken)),
    ) { resolved = true }
    advanceUntilIdle()

    assertTrue(resolved)
    assertEquals("Appunti rinominati", vm.uiState.value.title)
    assertEquals("Appunti rinominati", store["n1"]?.title)
    assertEquals("Versione dal tablet", vm.uiState.value.body)
    assertEquals("Versione dal tablet", store["n1"]?.body)
    assertFalse(conflict.conflictNoteId in store)

    // Una modifica successiva salva contro `baseBody = "Versione dal tablet"` senza falsi conflitti.
    vm.setBody("Versione dal tablet + aggiunta")
    vm.saveNow()
    advanceUntilIdle()
    assertTrue(vm.uiState.value.conflicts.isEmpty())
    assertEquals("Versione dal tablet + aggiunta", store["n1"]?.body)
  }

  @Test
  fun saveConflict_decideLater_reopeningEditorReloadsUnresolvedConflicts() = runTest(dispatcher) {
    val store = linkedMapOf("n1" to note("n1", "Appunti", "Originale", updatedAt = 1_000L))
    val repo = realRepositoryBackedBy(store)
    val links = InMemoryNoteConflictLinks()

    val firstVm = EditorViewModel(SavedStateHandle(mapOf("noteId" to "n1")), repo, links)
    advanceUntilIdle()

    store["n1"] = store["n1"]!!.copy(body = "Dal tablet", updatedAt = 2_000L)
    firstVm.setBody("Dal telefono")
    firstVm.saveNow()
    advanceUntilIdle()

    val createdId = firstVm.uiState.value.conflicts.single().conflictNoteId
    assertEquals(listOf(createdId), links.get("n1"))

    // Simula «Decidi dopo» + chiusura/ricreazione del ViewModel (o morte del processo).
    val reopenedVm = EditorViewModel(SavedStateHandle(mapOf("noteId" to "n1")), repo, links)
    advanceUntilIdle()

    assertEquals(1, reopenedVm.uiState.value.conflicts.size)
    assertEquals(createdId, reopenedVm.uiState.value.conflicts.single().conflictNoteId)
    assertEquals("Dal tablet", reopenedVm.uiState.value.conflicts.single().otherBody)
    assertEquals(store[createdId]?.title, reopenedVm.uiState.value.conflictTitle)
  }

  @Test
  fun resolveConflict_whenDbChangesAfterSheetOpens_refusesOverwriteAndUpdatesTokens() = runTest(dispatcher) {
    val store = linkedMapOf("n1" to note("n1", "Appunti", "Originale", updatedAt = 1_000L))
    val repo = realRepositoryBackedBy(store)
    val links = InMemoryNoteConflictLinks()

    val vm = EditorViewModel(SavedStateHandle(mapOf("noteId" to "n1")), repo, links)
    advanceUntilIdle()

    store["n1"] = store["n1"]!!.copy(body = "Remoto 1", updatedAt = 2_000L)
    vm.setBody("Locale 1")
    vm.saveNow()
    advanceUntilIdle()

    val conflict = vm.uiState.value.conflicts.single()
    val shownMainToken = vm.uiState.value.currentRevisionToken
    val shownCopyToken = conflict.revisionToken

    // Dopo l'apertura del foglio, il sync aggiorna la nota principale a Remoto 2.
    store["n1"] = store["n1"]!!.copy(body = "Remoto 2 piu' recente", updatedAt = 3_000L)

    var resolved = false
    vm.resolveConflict(
      FluidVersionDecision(keep = listOf(shownCopyToken), shown = listOf(shownMainToken, shownCopyToken)),
    ) { resolved = true }
    advanceUntilIdle()

    // Non deve sovrascrivere Remoto 2 ne' cancellare la copia di conflitto; aggiorna il token per il foglio.
    assertFalse(resolved)
    assertEquals("Remoto 2 piu' recente", store["n1"]?.body)
    assertTrue(conflict.conflictNoteId in store)
    assertEquals("Remoto 2 piu' recente", vm.uiState.value.body)
    assertTrue(vm.uiState.value.currentRevisionToken != shownMainToken)
  }

  @Test
  fun resolveConflict_whenCopyChangesAfterSheetOpens_refusesDeleteAndRefreshesCopy() = runTest(dispatcher) {
    val store = linkedMapOf("n1" to note("n1", "Appunti", "Originale", updatedAt = 1_000L))
    val repo = realRepositoryBackedBy(store)
    val links = InMemoryNoteConflictLinks()

    val vm = EditorViewModel(SavedStateHandle(mapOf("noteId" to "n1")), repo, links)
    advanceUntilIdle()

    store["n1"] = store["n1"]!!.copy(body = "Copia v1", updatedAt = 2_000L)
    vm.setBody("Mia versione")
    vm.saveNow()
    advanceUntilIdle()

    val conflict = vm.uiState.value.conflicts.single()
    val shownMainToken = vm.uiState.value.currentRevisionToken
    val shownCopyToken = conflict.revisionToken

    // La copia di conflitto cambia altrove prima della conferma «Tieni attuale».
    store[conflict.conflictNoteId] = store[conflict.conflictNoteId]!!.copy(body = "Copia v2 aggiornata", updatedAt = 4_000L)

    var resolved = false
    vm.resolveConflict(
      FluidVersionDecision(keep = listOf(shownMainToken), shown = listOf(shownMainToken, shownCopyToken)),
    ) { resolved = true }
    advanceUntilIdle()

    assertFalse(resolved)
    assertTrue(conflict.conflictNoteId in store)
    assertEquals("Copia v2 aggiornata", vm.uiState.value.conflicts.single().otherBody)
    assertTrue(vm.uiState.value.conflicts.single().revisionToken != shownCopyToken)
  }

  @Test
  fun resolveConflict_preservesTitleEditTypedWhileRepositorySuspends() = runTest(dispatcher) {
    val repo = mockk<NoteRepository>(relaxed = true)
    val links = InMemoryNoteConflictLinks()
    val base = note("n1", "Appunti", "Originale", updatedAt = 1_000L)
    val conflictCopy = note("c1", "Appunti (conflitto — altrove, 12/03 10:00)", "Dal tablet", updatedAt = 2_000L)
    val gate = CompletableDeferred<NoteRepository.ConflictResolutionResult>()

    coEvery { repo.get("n1") } returns base
    coEvery { repo.saveEdit("n1", null, "Locale", "Originale", any()) } returns conflictCopy
    coEvery { repo.resolveConflict("n1", any(), any(), any(), any(), any(), any()) } coAnswers { gate.await() }
    coEvery { repo.saveEdit("n1", "Titolo durante attesa", null, "Dal tablet", any()) } returns null

    val vm = EditorViewModel(SavedStateHandle(mapOf("noteId" to "n1")), repo, links)
    advanceUntilIdle()

    vm.setBody("Locale")
    vm.saveNow()
    advanceUntilIdle()

    val conflict = vm.uiState.value.conflicts.single()
    val mainToken = vm.uiState.value.currentRevisionToken

    vm.resolveConflict(FluidVersionDecision(keep = listOf(conflict.revisionToken), shown = listOf(mainToken, conflict.revisionToken)))
    dispatcher.scheduler.runCurrent()

    // L'utente modifica il titolo mentre `resolveConflict` e' sospeso sul DB.
    vm.setTitle("Titolo durante attesa")
    gate.complete(NoteRepository.ConflictResolutionResult.Applied(title = "Appunti", body = "Dal tablet", updatedAt = 5_000L))
    advanceUntilIdle()

    assertEquals("Titolo durante attesa", vm.uiState.value.title)
    assertEquals("Dal tablet", vm.uiState.value.body)
    coVerify(atLeast = 1) { repo.saveEdit("n1", "Titolo durante attesa", null, "Dal tablet", any()) }
  }

  @Test
  fun titleOnlyAutosave_doesNotOverwriteSyncedBodyOrCreateSpuriousConflict() = runTest(dispatcher) {
    val store = linkedMapOf("n1" to note("n1", "Appunti", "Corpo iniziale", updatedAt = 1_000L))
    val repo = realRepositoryBackedBy(store)
    val links = InMemoryNoteConflictLinks()

    val vm = EditorViewModel(SavedStateHandle(mapOf("noteId" to "n1")), repo, links)
    advanceUntilIdle()

    // Il sync aggiorna il corpo in DB mentre l'editor e' aperto; l'utente rinomina SOLO il titolo.
    store["n1"] = store["n1"]!!.copy(body = "Corpo arrivato dal sync", updatedAt = 2_000L)
    vm.setTitle("Titolo rinominato")
    vm.saveNow()
    advanceUntilIdle()

    assertEquals("Titolo rinominato", store["n1"]?.title)
    assertEquals("Corpo arrivato dal sync", store["n1"]?.body)
    assertEquals(1, store.size)
    assertTrue(vm.uiState.value.conflicts.isEmpty())
    assertTrue(links.get("n1").isEmpty())
  }

  @Test
  fun conflictLink_isPersistedBeforeRoomCommitSoProcessDeathNeverOrphansCopy() = runTest(dispatcher) {
    val store = linkedMapOf("n1" to note("n1", "Appunti", "Originale", updatedAt = 1_000L))
    val links = InMemoryNoteConflictLinks()
    val noteDao = mockk<NoteDao>(relaxed = true)
    val tagDao = mockk<NoteTagDao>(relaxed = true)
    val storage = mockk<StorageRepository>(relaxed = true)
    var linksAtCommitTime: List<String> = emptyList()

    coEvery { noteDao.inTransaction(any<suspend () -> NoteEntity?>()) } coAnswers {
      firstArg<suspend () -> NoteEntity?>().invoke()
    }
    coEvery { noteDao.get(any()) } answers { store[firstArg()] }
    coEvery { noteDao.getAll(any()) } answers { firstArg<List<String>>().mapNotNull { store[it] } }
    coEvery { noteDao.upsert(any()) } answers {
      val entity = firstArg<NoteEntity>()
      linksAtCommitTime = links.snapshot("n1")
      store[entity.id] = entity
    }
    coEvery { noteDao.updateBody(any(), any(), any()) } answers {
      val id = firstArg<String>()
      store[id]?.let { store[id] = it.copy(body = secondArg(), updatedAt = thirdArg()) }
    }

    val repo = NoteRepository(noteDao, tagDao, storage)
    val vm = EditorViewModel(SavedStateHandle(mapOf("noteId" to "n1")), repo, links)
    advanceUntilIdle()

    store["n1"] = store["n1"]!!.copy(body = "Dal tablet", updatedAt = 2_000L)
    vm.setBody("Versione locale")
    vm.saveNow()
    advanceUntilIdle()

    val created = store.values.single { it.id != "n1" }
    assertTrue(
      "L'id della copia di conflitto deve essere gia' salvato su disco prima del commit Room",
      created.id in linksAtCommitTime,
    )
    assertEquals(listOf(created.id), links.get("n1"))
  }

  @Test
  fun refreshConflicts_preservesEditsTypedWhileLookupSuspends() = runTest(dispatcher) {
    val repo = mockk<NoteRepository>(relaxed = true)
    val links = InMemoryNoteConflictLinks()
    val base = note("n1", "Titolo 1", "Corpo 1", updatedAt = 1_000L)
    val copy = note("c1", "Titolo 1 (conflitto)", "Dal tablet", updatedAt = 2_000L)
    links.add("n1", "c1")
    val lookupGate = CompletableDeferred<List<NoteEntity>>()

    coEvery { repo.get("n1") } returns base
    coEvery { repo.getAll(listOf("c1")) } returns listOf(copy)

    val vm = EditorViewModel(SavedStateHandle(mapOf("noteId" to "n1")), repo, links)
    advanceUntilIdle()

    coEvery { repo.get("n1") } returns base.copy(title = "Titolo remoto", body = "Corpo remoto", updatedAt = 3_000L)
    coEvery { repo.getAll(listOf("c1")) } coAnswers { lookupGate.await() }

    vm.refreshConflicts()
    dispatcher.scheduler.runCurrent()

    // L'utente digita mentre `loadPersistedConflicts` e' sospeso: non deve mai perdere la battitura.
    vm.setTitle("Titolo digitato")
    vm.setBody("Corpo digitato")
    lookupGate.complete(listOf(copy))
    dispatcher.scheduler.runCurrent()

    assertEquals("Titolo digitato", vm.uiState.value.title)
    assertEquals("Corpo digitato", vm.uiState.value.body)
  }

  @Test
  fun resolveConflict_staleShownClearsSavingIndicator() = runTest(dispatcher) {
    val store = linkedMapOf("n1" to note("n1", "Appunti", "Originale", updatedAt = 1_000L))
    val repo = realRepositoryBackedBy(store)
    val links = InMemoryNoteConflictLinks()

    val vm = EditorViewModel(SavedStateHandle(mapOf("noteId" to "n1")), repo, links)
    advanceUntilIdle()

    store["n1"] = store["n1"]!!.copy(body = "Altrove", updatedAt = 2_000L)
    vm.setBody("Locale")
    vm.saveNow()
    advanceUntilIdle()

    // Innesca salvataggio pianificato (`saving = true`), poi invia una decisione stantia.
    vm.setTitle("Nuovo titolo")
    dispatcher.scheduler.runCurrent()
    assertTrue(vm.uiState.value.saving)

    var resolved = false
    vm.resolveConflict(FluidVersionDecision(keep = listOf("vecchio"), shown = listOf("vecchio", "c-vecchio"))) { resolved = true }
    dispatcher.scheduler.runCurrent()

    assertFalse(resolved)
    // Completa il salvataggio ripianificato per il titolo modificato: alla fine `saving` torna false.
    advanceUntilIdle()
    assertFalse(vm.uiState.value.saving)
    assertEquals("Nuovo titolo", store["n1"]?.title)
  }
}
