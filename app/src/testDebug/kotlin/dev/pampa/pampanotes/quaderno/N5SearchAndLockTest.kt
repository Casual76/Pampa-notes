package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.security.FluidLockedContentTags
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.library.LibraryNotes
import dev.pampa.pampanotes.quaderno.library.LibraryView
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w1040dp-h800dp-xhdpi")
class N5SearchAndLockTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val context: Context get() = app

  @After fun tearDown() {
    InkClipboard.clear(app)
    runBlocking { context.libraryPreferences.updateData { LibraryPreferences() } }
    for (name in listOf("quaderno.device", "quaderno.reading", "quaderno.ink", "quaderno.listening")) {
      app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
    }
    File(app.noBackupFilesDir, "quaderno-search").deleteRecursively()
  }

  private fun newModel(saved: SavedStateHandle = SavedStateHandle()): QuadernoViewModel {
    lateinit var vm: QuadernoViewModel
    rule.runOnUiThread { vm = QuadernoViewModel(app, saved) }
    return vm
  }

  private fun awaitIdle(model: QuadernoViewModel) {
    rule.waitUntil(10_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy && model.session?.state?.value?.save != SaveState.SAVING
    }
    rule.waitForIdle()
  }

  @Test fun richSearchShowsExcerptsFolderScopeTranscriptSectionJumpsToPage7AndSupportsSearchAllFromEditor() {
    runBlocking {
      context.libraryPreferences.updateData {
        LibraryPreferences()
          .put("fis", LibraryFolder("Fisica"))
          .put("sto", LibraryFolder("Storia"))
          .visit("fis")
      }
    }
    val model = newModel()
    awaitIdle(model)

    val pages = (0 until 8).map { i ->
      val body = if (i == 6) {
        "Lezione 7 sulla gravità quantistica e i buchi neri."
      } else {
        "Appunti di pagina ${i + 1} di meccanica."
      }
      NotePage(text = PageText(body))
    }
    val physicsNote = model.store.save(
      NotebookDocument(
        info = NoteInfo(folderId = "fis", title = "Corso Fisica", updatedAt = 2_000L),
        pages = pages,
        paginated = true,
      ),
    )

    val audioBytes = ByteArray(128) { 9 }
    val audioFile = File(app.cacheDir, "n5-audio.m4a").apply { writeBytes(audioBytes) }
    val audioSha = java.security.MessageDigest.getInstance("SHA-256").digest(audioBytes)
      .joinToString("") { "%02x".format(it) }
    val audioAsset = Asset(audioSha, audioBytes.size.toLong(), "audio/mp4")
    val historyNote = model.store.save(
      NotebookDocument(
        info = NoteInfo(folderId = "sto", title = "Seminario Storia", updatedAt = 1_500L),
        pages = listOf(NotePage(text = PageText("Sintesi dell'epoca moderna."))),
        recordings = listOf(
          Recording(
            title = "Audio lezione",
            parts = listOf(RecordingPart(id = "p1", asset = audioAsset, durationMs = 60_000L)),
            currentVersion = "v1",
            versions = listOf(
              RecordingVersion(id = "v1", text = "Il professore cita la gravità della crisi del 1929.", model = "local"),
            ),
          ),
        ),
      ),
      assets = mapOf(audioSha to audioFile),
    )
    audioFile.delete()

    val trashedNote = model.store.save(
      NotebookDocument(
        info = NoteInfo(folderId = "fis", title = "Scarto gravità", trashedAt = 1234L),
        pages = listOf(NotePage(text = PageText("gravità cestinata"))),
      ),
    )

    val fresh = newModel()
    awaitIdle(fresh)
    var authCalls = 0
    val allowAuth = NoteAuthenticator { _, _ -> authCalls++; NoteAuthOutcome.SUCCESS }
    rule.setContent { QuadernoApp(fresh, authenticator = allowAuth) }
    rule.waitForIdle()

    // 1. Ricerca dettagliata: separa risultati scritti (Pagina 7) e Trascrizioni, esclude il cestino.
    val fullRes = runBlocking { fresh.searchDetailed("gravita") }
    assertEquals(listOf(physicsNote.info.id), fullRes.noteHits.map { it.noteId })
    assertEquals(6, fullRes.noteHits.single().pageIndex)
    assertEquals(SearchFieldKind.TEXT, fullRes.noteHits.single().field)
    assertEquals(listOf(historyNote.info.id), fullRes.transcriptHits.map { it.noteId })
    assertTrue(trashedNote.info.id !in fullRes.allNoteIds())

    // 2. Apri la barra di ricerca in biblioteca, digita «gravita», verifica sezioni Note + Trascrizioni e filtro cartella.
    rule.onNodeWithContentDescription(context.getString(R.string.qlibrary_search)).performClick()
    rule.waitForIdle()
    rule.onNode(hasSetTextAction()).performTextInput("gravita")
    rule.waitUntil(10_000L) {
      ShadowLooper.idleMainLooper()
      rule.onAllNodesWithText(context.getString(R.string.qsearch_badge_page, 7)).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNode(hasText(context.getString(R.string.qsearch_section_notes), ignoreCase = true) and isHeading()).assertIsDisplayed()
    rule.onNode(hasText(context.getString(R.string.qsearch_section_transcripts), ignoreCase = true) and isHeading()).assertIsDisplayed()
    rule.onNodeWithText("Seminario Storia").assertIsDisplayed()

    // Filtra «In questa cartella» (Fisica): sparisce «Seminario Storia» (in Storia), resta «Corso Fisica».
    rule.onNodeWithText(context.getString(R.string.qsearch_scope_folder)).performClick()
    rule.waitUntil(10_000L) {
      ShadowLooper.idleMainLooper()
      rule.onAllNodesWithText("Seminario Storia").fetchSemanticsNodes().isEmpty()
    }
    rule.onNodeWithText("Corso Fisica").assertIsDisplayed()

    // 3. Tocca il risultato di pagina 7 -> apre pagina 7 con banner «Trova: «gravita»» e Trova precompilato!
    rule.onNodeWithText(context.getString(R.string.qsearch_badge_page, 7)).performClick()
    awaitIdle(fresh)
    val active = requireNotNull(fresh.session)
    assertEquals(physicsNote.info.id, active.noteId)
    assertEquals(6, active.state.value.index)
    rule.onNodeWithText(context.getString(R.string.qsearch_jump_banner, "gravita")).assertIsDisplayed()

    // Apri Trova dal banner -> il campo ha già «gravita» e offre «Cerca in tutte le note».
    rule.onNodeWithText(context.getString(R.string.qsearch_jump_open_find)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qsearch_all_notes)).assertIsDisplayed().performClick()
    awaitIdle(fresh)
    // Torna in biblioteca con la ricerca attiva e precompilata con «gravita»!
    assertNull(fresh.session)
    rule.waitUntil(10_000L) {
      ShadowLooper.idleMainLooper()
      rule.onAllNodesWithText(context.getString(R.string.qsearch_badge_page, 7)).fetchSemanticsNodes().isNotEmpty()
    }
    assertEquals(0, authCalls)
  }

  @Config(qualifiers = "it-w640dp-h360dp-land-mdpi")
  @Test fun aLongLockedTitleLeavesATouchableViewButtonInLandscape() {
    val model = newModel()
    awaitIdle(model)
    val note = model.store.save(NotebookDocument(
      info = NoteInfo(title = "Lezione ".repeat(150), locked = true), pages = listOf(NotePage()),
    ))
    val fresh = newModel()
    awaitIdle(fresh)
    var prompts = 0
    val auth = NoteAuthenticator { _, _ -> prompts++; NoteAuthOutcome.SUCCESS }
    rule.setContent {
      CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) { QuadernoApp(fresh, authenticator = auth) }
    }
    rule.runOnIdle { fresh.open(note.info.id, auth) }
    rule.waitForIdle()
    awaitIdle(fresh)
    rule.runOnIdle { fresh.onAppBackground() }
    rule.waitForIdle()
    assertTrue(fresh.relocked)
    val before = prompts
    val button = rule.onNodeWithTag(FluidLockedContentTags.View)
    button.performScrollTo().assertIsDisplayed()
    assertTrue(button.fetchSemanticsNode().boundsInRoot.height > 0f)
    button.performTouchInput { click(center) }
    awaitIdle(fresh)
    assertEquals(before + 1, prompts)
    assertFalse(fresh.relocked)
  }

  @Test fun d54PerNoteLockGatesOpenBackgroundRelockHidesFromSearchAriaAndBlocksUnauthorizedActions() {
    runBlocking {
      context.libraryPreferences.updateData {
        LibraryPreferences().put("priv", LibraryFolder("Privata")).visit("priv")
      }
    }
    val model = newModel()
    awaitIdle(model)

    val note = model.store.save(
      NotebookDocument(
        info = NoteInfo(folderId = "priv", title = "Diario personale", tags = setOf("intimo")),
        pages = listOf(NotePage(text = PageText("Password segretissima del diario."))),
      ),
    )

    val fresh = newModel()
    awaitIdle(fresh)
    var nextOutcome = NoteAuthOutcome.UNAVAILABLE
    var authPrompts = 0
    val fakeAuth = NoteAuthenticator { _, _ ->
      authPrompts++
      nextOutcome
    }
    rule.setContent { QuadernoApp(fresh, authenticator = fakeAuth) }
    rule.waitForIdle()

    // Apri la nota non ancora bloccata -> nessuna verifica richiesta.
    fresh.open(note.info.id, fakeAuth)
    awaitIdle(fresh)
    assertNotNull(fresh.session)
    assertEquals(0, authPrompts)

    // 1. Senza blocco schermo sul dispositivo (UNAVAILABLE) non blocca la nota e avvisa l'utente.
    fresh.toggleActiveNoteLock(fakeAuth)
    awaitIdle(fresh)
    assertEquals(1, authPrompts)
    assertFalse(requireNotNull(fresh.session).state.value.document.info.locked)
    assertEquals(context.getString(R.string.qlock_requires_security), fresh.message)
    fresh.dismissMessage()

    // 2. Con autenticazione riuscita (SUCCESS), blocca la nota: purga indice, attiva FLAG_SECURE, blocca background!
    assertFalse(fresh.secureScreen)
    nextOutcome = NoteAuthOutcome.SUCCESS
    fresh.toggleActiveNoteLock(fakeAuth)
    awaitIdle(fresh)
    assertTrue(requireNotNull(fresh.session).state.value.document.info.locked)
    assertTrue("H1: FLAG_SECURE deve attivarsi subito al blocco della nota aperta", fresh.secureScreen)
    assertTrue(runBlocking { fresh.searchDetailed("segretissima") }.isEmpty)
    assertEquals(emptySet<String>(), runBlocking { fresh.search("segretissima") })

    // H11: gli appunti interni copiati dalla nota bloccata vengono svuotati allo sfondo.
    InkClipboard.copy(context, note.info.id, InkClip.Content(emptyList(), emptyList(), 0f, 0f, 10f, 10f), null)
    assertNotNull(InkClipboard.entry)

    // H7 · Export e stampa rifiutano anche la nota bloccata aperta finché non si rimuove il blocco.
    fresh.startExport(listOf(note.info.id))
    awaitIdle(fresh)
    assertNull(fresh.savingIds)
    assertEquals(context.getString(R.string.qlock_action_blocked), fresh.message)
    fresh.dismissMessage()
    fresh.preparePrint()
    awaitIdle(fresh)
    assertNull(fresh.printPreview)
    assertEquals(context.getString(R.string.qlock_action_blocked), fresh.message)
    fresh.dismissMessage()

    // 3. Passaggio in background -> copre l'editor dietro FluidLockedContent, svuota InkClipboard e nasconde da receiveShare!
    rule.runOnIdle { fresh.onAppBackground() }
    rule.waitForIdle()
    assertTrue(fresh.relocked)
    assertNull("H11: InkClipboard deve essere svuotato allo sfondo", InkClipboard.entry)
    // H8: una foto condivisa valida mentre la nota è ribloccata arriva a incomingShare ma NON la offre come "Nota aperta".
    val pngBytes = ByteArrayOutputStream().apply {
      Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, this)
    }.toByteArray()
    val sharedUri = Uri.parse("content://external.gallery/photo/1")
    Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(sharedUri) { ByteArrayInputStream(pngBytes) }
    fresh.receiveShare(listOf(sharedUri))
    awaitIdle(fresh)
    assertNotNull("La foto condivisa valida deve popolare incomingShare", fresh.incomingShare)
    assertNull("H8: la nota ribloccata non può ricevere foto condivise", fresh.incomingShare?.openNote)
    fresh.dismissIncomingShare()

    rule.onNodeWithTag(FluidLockedContentTags.Placeholder).assertIsDisplayed()
    rule.onNodeWithTag(FluidLockedContentTags.View).performClick()
    rule.waitUntil(5_000L) {
      ShadowLooper.idleMainLooper()
      !fresh.relocked
    }
    rule.waitForIdle()
    assertFalse(fresh.relocked)
    rule.onNodeWithTag(FluidLockedContentTags.Placeholder).assertDoesNotExist()

    // 4. Chiudi la nota -> durante la chiusura secureScreen resta attivo fino a settled(); poi in biblioteca tutto è protetto.
    fresh.close()
    awaitIdle(fresh)
    assertNull(fresh.session)
    assertFalse("H2: dopo settled() secureScreen torna falso", fresh.secureScreen)
    rule.onNodeWithText(context.getString(R.string.qlock_hidden)).assertIsDisplayed()
    rule.onAllNodesWithText("intimo").assertCountEquals(0)

    fresh.startExport(listOf(note.info.id))
    awaitIdle(fresh)
    assertNull(fresh.savingIds)
    assertEquals(context.getString(R.string.qlock_action_blocked), fresh.message)
    fresh.dismissMessage()

    fresh.manage(listOf(note.info.id), LibraryAction.Trash)
    awaitIdle(fresh)
    assertNull(fresh.store.load(note.info.id).info.trashedAt)
    assertEquals(context.getString(R.string.qlock_action_blocked), fresh.message)
    fresh.dismissMessage()

    fresh.deleteFolder("priv")
    awaitIdle(fresh)
    assertEquals(context.getString(R.string.qlock_folder_blocked), fresh.message)
    fresh.dismissMessage()

    // 5. Tentativo di apertura annullato -> resta in biblioteca; riuscito -> riapre la nota!
    nextOutcome = NoteAuthOutcome.CANCELLED
    fresh.open(note.info.id, fakeAuth)
    awaitIdle(fresh)
    assertNull(fresh.session)

    nextOutcome = NoteAuthOutcome.SUCCESS
    fresh.open(note.info.id, fakeAuth)
    awaitIdle(fresh)
    assertNotNull(fresh.session)
    assertFalse(fresh.relocked)

    // 6. Rimuovi blocco -> torna ricercabile subito!
    fresh.toggleActiveNoteLock(fakeAuth)
    awaitIdle(fresh)
    assertFalse(requireNotNull(fresh.session).state.value.document.info.locked)
    assertFalse("H1: FLAG_SECURE si disattiva subito alla rimozione del blocco", fresh.secureScreen)
    val afterUnlock = runBlocking { fresh.searchDetailed("segretissima") }
    assertEquals(listOf(note.info.id), afterUnlock.noteHits.map { it.noteId })
  }

  @Test fun hardeningH3H9H12M1BackgroundDuringAuthAutoTitleRootScopeAndSharedTagExclusion() {
    runBlocking {
      context.libraryPreferences.updateData {
        LibraryPreferences().put("sub", LibraryFolder("Sottocartella")).visit(NoteInfo.ROOT)
      }
    }
    val seed = newModel()
    awaitIdle(seed)

    val rootNote = seed.store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Nota in radice", tags = setOf("condiviso")),
        pages = listOf(NotePage(text = PageText("Parola chiave radice"))),
      ),
    )
    val lockedUntitled = seed.store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "", tags = setOf("condiviso"), locked = true),
        pages = listOf(NotePage(text = PageText("Prima riga segretissima"))),
      ),
    )
    val saved = SavedStateHandle()
    val model = newModel(saved)
    awaitIdle(model)

    // M1 · LibraryView.Tag nasconde la nota bloccata anche se condivide il tag «condiviso» con una nota pubblica.
    val prefs = LibraryPreferences().put("sub", LibraryFolder("Sottocartella")).visit(NoteInfo.ROOT)
    val tagVisible = LibraryNotes(listOf(rootNote.info, lockedUntitled.info)).visible(
      library = prefs,
      view = LibraryView.Tag,
      activeTag = "condiviso",
    )
    assertEquals(listOf(rootNote.info.id), tagVisible.map { it.id })

    // H12 · «In questa cartella» nella radice include NoteInfo.ROOT (`subtree(ROOT) + ROOT`) e trova `rootNote`.
    val rootScope = prefs.subtree(NoteInfo.ROOT) + NoteInfo.ROOT
    val rootRes = runBlocking { model.searchDetailed("radice", rootScope) }
    assertEquals(listOf(rootNote.info.id), rootRes.noteHits.map { it.noteId })

    // H9 · Aprire e chiudere una nota bloccata senza titolo non mette la prima riga in SavedStateHandle né in info.title!
    val allowAuth = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
    model.open(lockedUntitled.info.id, allowAuth)
    awaitIdle(model)
    assertTrue(saved.get<String>("openedFirstLine").isNullOrEmpty())

    // H3 · Sfondo durante un dialogo di autenticazione poi annullato -> riblocca la nota invece di lasciarla aperta!
    val authGate = CompletableDeferred<NoteAuthOutcome>()
    val slowAuth = NoteAuthenticator { _, _ -> authGate.await() }
    model.toggleActiveNoteLock(slowAuth)
    rule.waitUntil(5_000L) {
      ShadowLooper.idleMainLooper()
      model.busy
    }
    rule.runOnUiThread { model.onAppBackground() }
    authGate.complete(NoteAuthOutcome.CANCELLED)
    awaitIdle(model)
    assertTrue("H3: sfondo durante auth annullata deve ribloccare la nota", model.relocked)

    // H9 · Chiudere la nota bloccata senza titolo non deve mai rinominarla con la prima riga del corpo.
    model.close()
    awaitIdle(model)
    assertEquals("", model.store.load(lockedUntitled.info.id).info.title)
  }
}
