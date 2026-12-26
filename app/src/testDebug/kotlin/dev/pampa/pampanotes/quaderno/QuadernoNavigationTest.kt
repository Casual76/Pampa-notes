package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.OpenedNotes
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** N3 e D55 dal modello vero: cestino, cartelle eliminate, aperture, pagine sopra la biblioteca, Indietro. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-xhdpi")
class QuadernoNavigationTest {
  @get:Rule val rule = createComposeRule()
  private val application = ApplicationProvider.getApplicationContext<Application>()
  private val saved = SavedStateHandle()
  private val day = 86_400_000L
  private lateinit var model: QuadernoViewModel
  private lateinit var back: OnBackPressedDispatcher
  private val seed by lazy { NotebookStore(File(application.filesDir, "quaderno")) }

  private fun launch(now: () -> Long = System::currentTimeMillis, upkeep: (suspend () -> Unit)? = null) {
    rule.runOnUiThread { model = QuadernoViewModel(application, saved, null, null, null, now, upkeep) }
    rule.setContent {
      back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
      QuadernoApp(model)
    }
    await()
  }

  private fun await(vm: QuadernoViewModel = model) {
    rule.waitUntil(10_000L) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      !vm.busy && vm.session?.state?.value?.save != SaveState.SAVING
    }
    rule.waitForIdle()
  }

  /** Un altro avvio dello stesso processo o dopo la sua morte: un modello nuovo sugli stessi dati, senza schermo. */
  private fun relaunch(handle: SavedStateHandle = SavedStateHandle(), now: () -> Long = System::currentTimeMillis): QuadernoViewModel {
    lateinit var next: QuadernoViewModel
    rule.runOnUiThread { next = QuadernoViewModel(application, handle, null, null, null, now, null) }
    await(next)
    return next
  }

  /** Il tempo del cestino di questo dispositivo, scritto come lo scrive l'app. */
  private fun trashClock(elapsed: Long, wall: Long, seen: Map<String, Long>) {
    val entries = seen.entries.joinToString(",") { (key, at) -> "\"$key\":$at" }
    application.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE).edit()
      .putString("trash_clock", "{\"elapsed\":$elapsed,\"wall\":$wall,\"seen\":{$entries}}").commit()
  }

  private fun broken() = File(File(application.filesDir, "quaderno").apply { mkdirs() }, "rotta.pn")
    .writeBytes(ByteArray(64) { 7 })

  private fun folders(build: (LibraryPreferences) -> LibraryPreferences) = runBlocking {
    application.libraryPreferences.updateData(build)
  }

  private fun library() = runBlocking { application.libraryPreferences.data.first() }

  private fun note(title: String, folder: String = NoteInfo.ROOT, trashedAt: Long? = null, created: Long = 1_000L) =
    seed.save(NotebookDocument(info = NoteInfo(title = title, folderId = folder, createdAt = created, trashedAt = trashedAt),
      pages = listOf(NotePage(text = PageText(title)))))

  private fun row(text: String) =
    rule.onNode(hasText(text) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

  private fun bytes() = File(application.filesDir, "quaderno").walkTopDown().filter(File::isFile).sumOf(File::length)

  /** N3, accettazione: due sottocartelle e 15 note vanno nel cestino e tornano tutte, con l'«Annulla» pronto. */
  @Test fun aFolderWithTwoSubfoldersAndFifteenNotesGoesToTheTrashAndComesBack() {
    folders {
      LibraryPreferences().put("subject", LibraryFolder("Storia"))
        .put("one", LibraryFolder("Moderna", "subject"))
        .put("two", LibraryFolder("Antica", "subject"))
        .put("keep", LibraryFolder("Fisica"))
        .visit("one")
    }
    val ids = (0 until 15).map { note("Lezione $it", listOf("subject", "one", "two")[it % 3]).info.id }
    val other = note("Onde", "keep").info.id
    launch()
    rule.runOnIdle { model.deleteFolder("subject") }
    await()
    assertNull(model.message)
    val trashed = model.catalog.notes.filter { it.trashedAt != null }
    assertEquals(ids.toSet(), trashed.map { it.id }.toSet())
    assertEquals(1, trashed.map { it.trashedAt }.distinct().size)
    assertNull(model.catalog.notes.single { it.id == other }.trashedAt)
    assertEquals(setOf("subject", "one", "two"), library().folders.filterValues { it.trashedAt != null }.keys)
    assertEquals(listOf(NoteInfo.ROOT), library().lastPath)
    assertNotNull(model.undo)
    rule.runOnIdle { model.restoreFolder("subject") }
    await()
    assertTrue(model.catalog.notes.all { it.trashedAt == null })
    assertTrue(library().folders.values.all { it.trashedAt == null })
  }

  /** Lotto DB · The app ended while the folder was coming back, or going: what was left in the trash does not stay there to expire. */
  @Test fun aFolderWhichWasHalfwayWhenTheAppEndedIsWholeTheNextTime() {
    folders {
      LibraryPreferences().put("back", LibraryFolder("Storia")).put("under", LibraryFolder("Moderna", "back")).put("gone", LibraryFolder("Fisica"))
        .put("half", LibraryFolder("Greco")).trashFolder("gone", 7_000L).trashFolder("half", 6_000L)
    }
    val out = note("Kant", "back").info.id
    val left = note("Hegel", "under", trashedAt = 5_000L).info.id
    val before = note("Buttata prima", "under", trashedAt = 4_000L).info.id
    val whole = note("Onde", "gone", trashedAt = 7_000L).info.id
    // A backup which was being restored left this one out of the trash, and its folder in it.
    val alone = note("Tornata sola", "half").info.id
    val moving = MovingFolders(application)
    moving.begin(MovingFolders.Move("back", 5_000L))
    moving.begin(MovingFolders.Move("gone", 7_000L))
    launch()
    await()
    val now = model.catalog.notes.associate { it.id to it.trashedAt }
    assertEquals(mapOf(out to null, left to null, before to 4_000L, whole to 7_000L, alone to null), now)
    assertFalse(library().inTrash("half"))
    assertEquals(7_000L, library().folders.getValue("gone").trashedAt)
    assertTrue(moving.waiting.isEmpty())
    // And nothing waits after an ordinary round.
    rule.runOnIdle { model.deleteFolder("back") }
    await()
    assertTrue(moving.waiting.isEmpty())
    rule.runOnIdle { model.restoreFolder("back") }
    await()
    assertTrue(moving.waiting.isEmpty())
    assertEquals(setOf(before, whole), model.catalog.notes.filter { it.trashedAt != null }.mapTo(hashSetOf()) { it.id })
  }

  @Test fun restoringOneNoteBringsBackItsFolderButNotTheOthers() {
    folders { LibraryPreferences().put("subject", LibraryFolder("Storia")).put("one", LibraryFolder("Moderna", "subject")) }
    val kept = note("Kant", "one").info.id
    note("Hegel", "subject")
    launch()
    rule.runOnIdle { model.deleteFolder("subject") }
    await()
    rule.runOnIdle { model.manage(listOf(kept), LibraryAction.Restore) }
    await()
    assertNull(model.catalog.notes.single { it.id == kept }.trashedAt)
    assertEquals(1, model.catalog.notes.count { it.trashedAt != null })
    assertFalse(library().inTrash("one"))
  }

  @Test fun theTrashEmptiesItselfAfterThirtyDaysAndByHandFreeingSpace() {
    val start = System.currentTimeMillis()
    val oldAt = start - 31 * day
    val recentAt = start - day
    val goneAt = start - 40 * day
    val old = note("Vecchia", trashedAt = oldAt).info.id
    val recent = note("Recente", trashedAt = recentAt).info.id
    val alive = note("Viva").info.id
    folders { LibraryPreferences().put("gone", LibraryFolder("Vuota")).trashFolder("gone", goneAt) }
    application.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE).edit()
      .putString("opened", OpenedNotes().record(old, 1L).record(alive, 2L).encode()).commit()
    // M1 · Questo dispositivo le ha viste nel cestino 31 giorni fa (la vecchia e la cartella) e ieri (la recente).
    trashClock(elapsed = 31 * day, wall = start, seen = mapOf(
      "n:$old:$oldAt" to 0L, "n:$recent:$recentAt" to 30 * day, "f:gone:$goneAt" to 0L))
    launch()
    assertEquals(setOf(recent, alive), model.catalog.notes.map { it.id }.toSet())
    assertFalse("gone" in library().folders)
    val before = bytes()
    rule.runOnIdle { model.emptyTrash() }
    await()
    assertEquals(listOf(alive), model.catalog.notes.map { it.id })
    assertTrue(bytes() < before)
    // Una nota eliminata per sempre esce anche dalle aperture di questo dispositivo.
    assertEquals(setOf(alive), model.device.opened.at.keys)
  }

  @Test fun openingANoteIsRememberedForAllNotesAndItCoversTheWholeLibrary() {
    val first = note("Prima").info.id
    launch()
    rule.runOnIdle { model.open(first) }
    await()
    assertTrue(first in model.device.opened.at)
    rule.onNodeWithContentDescription(application.getString(R.string.qnav_open_drawer)).assertDoesNotExist()
    rule.runOnIdle { back.onBackPressed() }
    await()
    assertNull(model.session)
    rule.onNodeWithContentDescription(application.getString(R.string.qnav_open_drawer)).assertExists()
  }

  @Test
  @Config(qualifiers = "it-w1280dp-h800dp-mdpi")
  fun onATabletInLandscapeTheNoteCoversTheSidebarAndBackReturnsToIt() {
    val first = note("Prima").info.id
    launch()
    row(application.getString(R.string.qnav_all)).assertIsDisplayed()
    rule.runOnIdle { model.open(first) }
    await()
    row(application.getString(R.string.qnav_all)).assertDoesNotExist()
    rule.runOnIdle { back.onBackPressed() }
    await()
    assertNull(model.session)
    row(application.getString(R.string.qnav_all)).assertIsDisplayed()
  }

  @Test fun settingsOpenOverTheLibraryAndBackReturnsToIt() {
    note("Prima")
    launch()
    rule.onNodeWithContentDescription(application.getString(R.string.qnav_open_drawer)).performClick()
    row(application.getString(R.string.qnav_settings)).performClick()
    await()
    assertTrue(model.settingsOpen)
    // R38 E-121 · Su telefono (< 840 dp) le Impostazioni aprono l'elenco sezioni: apri «Anteprima e informazioni».
    rule.onNodeWithTag("qsettings:section:Info").performClick()
    await()
    val typesLabel = application.getString(R.string.qnav_settings_types)
    rule.onNodeWithText(typesLabel).performClick()
    rule.runOnIdle { assertTrue(model.device.previewTypes) }
    // Primo Indietro sul telefono torna all'elenco delle sezioni; secondo torna alla biblioteca.
    rule.runOnIdle { back.onBackPressed() }
    await()
    assertTrue(model.settingsOpen)
    rule.runOnIdle { back.onBackPressed() }
    await()
    assertFalse(model.settingsOpen)
    rule.onAllNodesWithText(application.getString(R.string.qnav_type_sheets)).onFirst().assertExists()
  }

  @Test fun backLeavesTheViewsBeforeLeavingTheApp() {
    folders { LibraryPreferences().put("subject", LibraryFolder("Storia")).put("one", LibraryFolder("Moderna", "subject")).visit("one") }
    note("Kant", "one")
    launch()
    rule.onNodeWithContentDescription(application.getString(R.string.qnav_open_drawer)).performClick()
    row(application.getString(R.string.qnav_all)).performClick()
    rule.waitForIdle()
    // Cassetto chiuso, vista «Tutte le note»: Indietro torna alla cartella, poi a quella sopra, poi esce.
    rule.runOnIdle {
      assertTrue(back.hasEnabledCallbacks())
      back.onBackPressed()
    }
    val all = application.getString(R.string.qnav_all)
    rule.waitUntil(5_000) {
      rule.onAllNodesWithText(all).fetchSemanticsNodes().isEmpty() &&
        rule.onAllNodesWithText("Moderna").fetchSemanticsNodes().isNotEmpty()
    }
    rule.runOnIdle { back.onBackPressed() }
    rule.waitUntil(5_000) { library().currentId == "subject" }
    rule.runOnIdle { back.onBackPressed() }
    rule.waitUntil(5_000) { library().currentId == NoteInfo.ROOT }
    rule.runOnIdle { assertFalse(back.hasEnabledCallbacks()) }
  }

  /** N4, accettazione: dal foglio un'altra nota recente in due tocchi, e Indietro torna alla nota di prima. */
  @Test fun fromANoteAnotherRecentOneIsTwoTapsAwayAndBackReturnsToTheFirst() {
    val first = note("Prima").info.id
    val second = note("Seconda").info.id
    launch()
    rule.runOnIdle { model.open(first) }
    await()
    rule.runOnIdle { model.close() }
    await()
    rule.runOnIdle { model.open(second) }
    await()
    rule.onNodeWithContentDescription(application.getString(R.string.qnav_switch)).performClick()
    rule.waitUntil(5_000) { rule.onAllNodesWithText("Prima").fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText("Prima").performClick()
    await()
    assertEquals(first, model.session?.noteId)
    rule.runOnIdle { back.onBackPressed() }
    await()
    assertEquals(second, model.session?.noteId)
    rule.runOnIdle { back.onBackPressed() }
    await()
    assertNull(model.session)
  }

  /** M1 · Un momento di eliminazione vecchio (un altro orologio, una copia) non fa scadere niente al primo avvio. */
  @Test fun aTrashedNoteThisDeviceHasNeverSeenStartsItsThirtyDaysNow() {
    val old = note("Da un altro telefono", trashedAt = System.currentTimeMillis() - 40 * day).info.id
    launch()
    assertTrue(model.catalog.notes.any { it.id == old })
  }

  /** M1 · Un orologio avanti di un mese, senza avvii nel mezzo, non svuota il cestino. */
  @Test fun aClockThatJumpsAMonthAheadDoesNotEmptyTheTrash() {
    val start = System.currentTimeMillis()
    val yesterday = note("Ieri", trashedAt = start - day).info.id
    launch(now = { start })
    val later = relaunch(now = { start + 31 * day })
    assertTrue(later.catalog.notes.any { it.id == yesterday })
  }

  /** M2 · Una nota illeggibile può stare nella cartella eliminata: svuotare non toglie la cartella dall'albero. */
  @Test fun anUnreadableNoteKeepsItsDeletedFolderWhenTheTrashEmpties() {
    val moment = System.currentTimeMillis()
    folders { LibraryPreferences().put("gone", LibraryFolder("Vecchia")).trashFolder("gone", moment) }
    note("Leggibile", "gone", trashedAt = moment)
    broken()
    launch()
    assertEquals(1, model.catalog.unreadable)
    rule.runOnIdle { model.emptyTrash() }
    await()
    assertTrue("gone" in library().folders)
  }

  /** M2 · Con una nota illeggibile la cartella non va nel cestino: potrebbe restarci dentro senza esserlo. */
  @Test fun aFolderIsNotDeletedWhileANoteCannotBeRead() {
    folders { LibraryPreferences().put("subject", LibraryFolder("Storia")) }
    val kept = note("Kant", "subject").info.id
    broken()
    launch()
    rule.runOnIdle { model.deleteFolder("subject") }
    await()
    assertNotNull(model.message)
    assertFalse(library().inTrash("subject"))
    assertNull(model.catalog.notes.single { it.id == kept }.trashedAt)
  }

  /** M3 · Un guasto della manutenzione del cestino non ferma il recupero di una registrazione né la ripresa. */
  @Test fun aFailingTrashUpkeepNeverBlocksVoiceRecoveryOrResume() {
    val draft = seed.save(NotebookDocument(info = NoteInfo(title = "Registrata"), draft = CaptureDraft())).info.id
    val resumed = note("Aperta").info.id
    saved["note"] = resumed
    launch(upkeep = { throw java.io.IOException("biblioteca illeggibile") })
    assertNull(model.store.load(draft).draft)
    assertEquals(resumed, model.session?.noteId)
  }

  /** M4 · Un risultato di Aria aperto da una nota passata con ⇄ si apre, e Indietro torna a quella nota. */
  @Test fun anAriaResultOpensFromANoteReachedWithTheSwitcher() {
    val first = note("Alfa").info.id
    val second = note("Beta").info.id
    val result = note("Risultato").info.id
    launch()
    rule.runOnIdle { model.open(first) }
    await()
    rule.runOnIdle { model.switchTo(second) }
    await()
    rule.runOnIdle {
      model.aria.show(emptyList())
      model.aria.search("Risultato")
    }
    rule.waitUntil(10_000) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      model.aria.state.value?.results?.any { it.id == result } == true
    }
    rule.runOnIdle { model.openAriaResult(result) }
    await()
    assertEquals(result, model.session?.noteId)
    rule.runOnIdle { model.close() }
    await()
    assertEquals(second, model.session?.noteId)
  }

  /** L1 · Una nota di prima che non si apre più svuota il percorso: una nota nuova torna alla biblioteca. */
  @Test fun aBrokenReturnClearsThePathAndANewNoteGoesBackToTheLibrary() {
    val first = note("Alfa").info.id
    val second = note("Beta").info.id
    val third = note("Gamma").info.id
    launch()
    rule.runOnIdle { model.open(first) }
    await()
    rule.runOnIdle { model.switchTo(second) }
    await()
    rule.runOnIdle { model.switchTo(third) }
    await()
    val gone = model.store.load(second)
    model.store.save(gone.copy(info = gone.info.copy(trashedAt = System.currentTimeMillis())))
    rule.runOnIdle { model.close() }
    await()
    assertNull(model.session)
    rule.runOnIdle { model.create(NoteInfo.ROOT, Paper.PLAIN) }
    await()
    assertNotNull(model.session)
    rule.runOnIdle { model.close() }
    await()
    assertNull(model.session)
  }

  /** L4 · «Annulla» funziona anche se nel frattempo si è aperta una nota. */
  @Test fun undoStillWorksAfterOpeningANote() {
    val trashed = note("Da ripristinare").info.id
    val other = note("Aperta").info.id
    launch()
    rule.runOnIdle { model.manage(listOf(trashed), LibraryAction.Trash) }
    await()
    val offer = checkNotNull(model.undo)
    rule.runOnIdle { model.open(other) }
    await()
    rule.runOnIdle { model.settleUndo(offer, perform = true) }
    await()
    assertNull(model.message)
    assertNull(model.catalog.notes.single { it.id == trashed }.trashedAt)
    assertEquals(other, model.session?.noteId)
  }

  /** La pila delle note di prima sopravvive alla morte del processo: Indietro torna dove si era. */
  @Test fun thePathBackSurvivesProcessDeath() {
    val first = note("Alfa").info.id
    val second = note("Beta").info.id
    launch()
    rule.runOnIdle { model.open(first) }
    await()
    rule.runOnIdle { model.switchTo(second) }
    await()
    val snapshot = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
    val revived = relaunch(snapshot)
    assertEquals(second, revived.session?.noteId)
    rule.runOnIdle { revived.close() }
    await(revived)
    assertEquals(first, revived.session?.noteId)
    rule.runOnIdle { revived.close() }
    await(revived)
    assertNull(revived.session)
  }

  /** N2a · «Nuova nota a pagine» chiede il formato; A4 orizzontale nasce più larga che alta. */
  @Test fun aPagedNoteIsCreatedInTheChosenFormat() {
    launch()
    rule.runOnIdle { model.requestPaged(NoteInfo.ROOT, Paper.GRID) }
    rule.onNodeWithText(application.getString(R.string.qpage_a4_landscape)).performClick()
    await()
    val page = requireNotNull(model.session).state.value.page
    assertEquals(PageSize(1528f, 1080f), PageSize(page.width, page.height))
    // Recensione N2a · L'orizzontale nata dal formato misura le righe dal lato corto, come la verticale.
    assertEquals(1080f / 36f, page.rulingPitch, 0.001f)
    assertEquals(Paper.GRID, page.paper)
    assertTrue(model.session!!.state.value.document.paginated)
  }

  /** N2a · Il passo delle righe si cambia dalla nota e la cartella lo ricorda per le note nuove. */
  @Test fun theLineSpacingIsRememberedByTheFolderForNewNotes() {
    folders { LibraryPreferences().put("subject", LibraryFolder("Storia")).withSpacing("subject", 150) }
    launch()
    rule.runOnIdle { model.create("subject", Paper.RULED) }
    await()
    assertEquals(150, model.session!!.state.value.page.paperSpacing)
    rule.runOnIdle { model.spacing(75) }
    await()
    assertEquals(75, model.session!!.state.value.page.paperSpacing)
    rule.waitUntil(5_000) { library().spacing("subject") == 75 }
  }
}
