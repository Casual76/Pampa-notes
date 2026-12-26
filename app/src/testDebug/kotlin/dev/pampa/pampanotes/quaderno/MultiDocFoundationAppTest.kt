package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.security.FluidLockedContentTags
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.quaderno.library.DocumentTypes
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w1040dp-h800dp-xhdpi")
class MultiDocFoundationAppTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val context: Context get() = app

  @Before fun setUp() {
    File(app.filesDir, "quaderno").deleteRecursively()
    File(app.noBackupFilesDir, "quaderno-search").deleteRecursively()
  }

  @After fun tearDown() {
    runBlocking { context.libraryPreferences.updateData { LibraryPreferences() } }
    for (name in listOf("quaderno.device", "quaderno.reading", "quaderno.ink", "quaderno.listening")) {
      app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
    }
    File(app.filesDir, "quaderno").deleteRecursively()
    File(app.noBackupFilesDir, "quaderno-search").deleteRecursively()
  }

  private fun writeFuturePn(
    dir: File,
    id: String,
    kind: String,
    title: String,
    version: Int = 2,
    folderId: String = NoteInfo.ROOT,
    locked: Boolean = false,
  ): File {
    dir.mkdirs()
    val bodyBytes = """{"kind":"$kind","payload":[1,2,3]}""".toByteArray(Charsets.UTF_8)
    val bodyHash = MessageDigest.getInstance("SHA-256").digest(bodyBytes).joinToString("") { "%02x".format(it) }
    val kindPart = if (kind == DocumentKind.NOTE) "" else ""","kind":"$kind""""
    val lockPart = if (!locked) "" else ""","locked":true"""
    val infoJson = """{"id":"$id","title":"$title","folderId":"$folderId","createdAt":1000,"updatedAt":2000,"pinned":false,"tags":[],"cover":null,"conversion":null$lockPart$kindPart}"""
    val indexLine = """{"info":$infoJson,"revision":2,"content":"$bodyHash"}""" + "\n"
    val headerKindPart = if (kind == DocumentKind.NOTE) "" else ""","kind":"$kind""""
    val headerJson = """{"format":"pampa-notes","version":$version,"profile":"PRIVATE","notes":1,"blobs":1$headerKindPart}"""
    val target = File(dir, "$id.pn")
    ZipOutputStream(target.outputStream().buffered()).use { zip ->
      zip.putNextEntry(ZipEntry("records/00000000.jsonl"))
      zip.write(indexLine.toByteArray(Charsets.UTF_8))
      zip.closeEntry()
      zip.putNextEntry(ZipEntry("blobs/$bodyHash"))
      zip.write(bodyBytes)
      zip.closeEntry()
      zip.putNextEntry(ZipEntry("pampa-note.json"))
      zip.write(headerJson.toByteArray(Charsets.UTF_8))
      zip.closeEntry()
    }
    return target
  }

  private fun awaitIdle(model: QuadernoViewModel) {
    rule.waitUntil(10_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy
    }
    rule.waitForIdle()
  }

  @Config(qualifiers = "it-w320dp-h480dp-mdpi")
  @Test fun aLongLockedTitleAlsoScrollsForAFutureDocument() {
    val id = newId()
    writeFuturePn(File(app.filesDir, "quaderno"), id, DocumentKind.NOTE, "Lezione ".repeat(150), version = 3, locked = true)
    var prompts = 0
    val auth = NoteAuthenticator { _, _ -> prompts++; NoteAuthOutcome.SUCCESS }
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent {
      CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) { QuadernoApp(model, authenticator = auth) }
    }
    awaitIdle(model)
    rule.runOnIdle { model.open(id, auth) }
    rule.waitForIdle()
    awaitIdle(model)
    rule.runOnIdle { model.onAppBackground() }
    rule.waitForIdle()
    assertTrue(model.unsupportedRelocked)
    val before = prompts
    val button = rule.onNodeWithTag(FluidLockedContentTags.View)
    button.performScrollTo().assertIsDisplayed()
    assertTrue(button.fetchSemanticsNode().boundsInRoot.height > 0f)
    button.performTouchInput { click(center) }
    awaitIdle(model)
    assertEquals(before + 1, prompts)
    assertFalse(model.unsupportedRelocked)
  }

  @Test fun documentTypesRoutesByKindAndSurfacesFutureTabsAutomatically() {
    val note = NoteInfo(title = "Appunti", kind = DocumentKind.NOTE)
    val sheet = NoteInfo(title = "Spese", kind = DocumentKind.SHEET)
    val slides = NoteInfo(title = "Tesi", kind = DocumentKind.SLIDES)
    val unknown = NoteInfo(title = "Lavagna", kind = "whiteboard")

    assertEquals(listOf(DocumentTypes.Documents), DocumentTypes.available(preview = false, notes = listOf(note)))
    val withSheet = DocumentTypes.available(preview = false, notes = listOf(note, sheet))
    assertEquals(listOf(DocumentTypes.Documents, DocumentTypes.Sheets), withSheet)
    val withAll = DocumentTypes.available(preview = false, notes = listOf(note, sheet, slides, unknown))
    assertEquals(listOf(DocumentTypes.Documents, DocumentTypes.Sheets, DocumentTypes.Slides), withAll)

    assertTrue(DocumentTypes.Documents.accepts(note))
    assertTrue("Un tipo sconosciuto futuro non deve sparire dalla biblioteca", DocumentTypes.Documents.accepts(unknown))
    assertFalse(DocumentTypes.Documents.accepts(sheet))
    assertTrue(DocumentTypes.Sheets.accepts(sheet))
    assertFalse(DocumentTypes.Sheets.accepts(slides))
    assertTrue(DocumentTypes.Slides.accepts(slides))
  }

  @Test fun libraryDisplaysFutureDocumentOpensReadOnlyPageAndProtectsDiskBytes() {
    val storeDir = File(app.filesDir, "quaderno")
    val sheetId = newId()
    val sheetFile = writeFuturePn(storeDir, sheetId, DocumentKind.SHEET, "Budget Trimestrale")
    val sheetShaBefore = NotebookArchive.sha256(sheetFile)

    val v3Id = newId()
    val v3File = writeFuturePn(storeDir, v3Id, DocumentKind.NOTE, "Appunti Futuri V3", version = 3)
    val v3ShaBefore = NotebookArchive.sha256(v3File)

    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    awaitIdle(model)

    assertEquals(0, model.catalog.unreadable)
    assertEquals(setOf(sheetId, v3Id), model.catalog.unsupported)

    // Il documento v3 compare subito sotto Documenti con l'etichetta «Richiede un aggiornamento».
    rule.onNodeWithText("Appunti Futuri V3").assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.qmulti_requires_update)).assertIsDisplayed()

    // Toccando il documento futuro si apre la schermata sola lettura sulla rotta editor:<id>.
    rule.onNodeWithText("Appunti Futuri V3").performClick()
    awaitIdle(model)
    assertNull("Non deve mai aprirsi l'editor di note su un documento non supportato", model.session)
    assertEquals(v3Id, model.unsupportedOpen?.info?.id)
    assertEquals(3, model.unsupportedOpen?.containerVersion)
    rule.onNodeWithText(context.getString(R.string.qmulti_unsupported_title)).assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.qmulti_back_to_library)).performClick()
    awaitIdle(model)
    assertNull(model.unsupportedOpen)

    // Anche il foglio di calcolo (tab Fogli comparsa automaticamente!) si apre in sola lettura.
    rule.onNodeWithText(context.getString(R.string.qnav_type_sheets)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText("Budget Trimestrale").assertIsDisplayed().performClick()
    awaitIdle(model)
    assertEquals(sheetId, model.unsupportedOpen?.info?.id)
    rule.onNodeWithText(context.getString(R.string.qmulti_unsupported_title)).assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.qmulti_back_to_library)).performClick()
    awaitIdle(model)

    // Tutte le mutazioni (cestino, copertina, export, condivisione) rifiutano con messaggio dedicato e 0 byte toccati.
    val expectedMsg = context.getString(R.string.qmulti_unsupported_action)
    rule.runOnUiThread { model.manage(listOf(sheetId), LibraryAction.Trash) }
    awaitIdle(model)
    assertEquals(expectedMsg, model.message)
    rule.runOnUiThread { model.dismissMessage() }

    rule.runOnUiThread { model.cover(sheetId, Cover.COAST) }
    awaitIdle(model)
    assertEquals(expectedMsg, model.message)
    rule.runOnUiThread { model.dismissMessage() }

    rule.runOnUiThread { model.startExport(listOf(sheetId)) }
    awaitIdle(model)
    assertEquals(expectedMsg, model.message)
    assertNull(model.savingIds)
    rule.runOnUiThread { model.dismissMessage() }

    rule.runOnUiThread { model.shareNotePdf(sheetId) }
    awaitIdle(model)
    assertEquals(expectedMsg, model.message)
    assertNull(model.pendingShare)
    rule.runOnUiThread { model.dismissMessage() }

    // Anche una cartella che contiene un documento futuro non viene eliminata.
    val folderId = "folder-future"
    val nestedId = newId()
    val nestedFile = writeFuturePn(storeDir, nestedId, DocumentKind.SLIDES, "Slide Corso", folderId = folderId)
    val nestedShaBefore = NotebookArchive.sha256(nestedFile)
    runBlocking {
      context.libraryPreferences.updateData { it.put(folderId, LibraryFolder("Corso")).visit(NoteInfo.ROOT) }
    }
    rule.runOnUiThread { model.deleteFolder(folderId) }
    awaitIdle(model)
    assertEquals(context.getString(R.string.qmulti_folder_blocked), model.message)

    // Tutti i file futuri restano bit-per-bit identici su disco.
    assertEquals(sheetShaBefore, NotebookArchive.sha256(sheetFile))
    assertEquals(v3ShaBefore, NotebookArchive.sha256(v3File))
    assertEquals(nestedShaBefore, NotebookArchive.sha256(nestedFile))
  }

  @Test fun lockedFutureDocumentEnforcesD54AndUnclassifiedSheetHidesTab() {
    val storeDir = File(app.filesDir, "quaderno")
    val lockedId = newId()
    writeFuturePn(storeDir, lockedId, DocumentKind.NOTE, "Riservato V3", version = 3, locked = true)
    // Medium #7: un foglio in cartella NON classificata non deve mai far comparire la scheda Fogli.
    val hiddenSheetId = newId()
    writeFuturePn(storeDir, hiddenSheetId, DocumentKind.SHEET, "Nascosto", folderId = "unclassified-xyz")

    var authOutcome = NoteAuthOutcome.CANCELLED
    val auth = NoteAuthenticator { _, _ -> authOutcome }

    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model, authenticator = auth) }
    awaitIdle(model)

    // La scheda Fogli NON deve comparire perché l'unico foglio è in cartella non classificata.
    rule.onNodeWithText(context.getString(R.string.qnav_type_sheets)).assertDoesNotExist()

    // High #3: export su documento futuro bloccato deve dare qlock_action_blocked (non qmulti_unsupported_action).
    rule.runOnUiThread { model.startExport(listOf(lockedId)) }
    awaitIdle(model)
    assertEquals(context.getString(R.string.qlock_action_blocked), model.message)
    rule.runOnUiThread { model.dismissMessage() }

    // Blocker #1: toccare il documento futuro bloccato senza autenticazione riuscita NON lo apre.
    rule.onNodeWithText("Riservato V3").assertIsDisplayed().performClick()
    awaitIdle(model)
    assertNull(model.unsupportedOpen)
    assertFalse(model.secureScreen)

    // Con autenticazione riuscita si apre protetto da FLAG_SECURE e si riblocca su ON_STOP.
    authOutcome = NoteAuthOutcome.SUCCESS
    rule.onNodeWithText("Riservato V3").performClick()
    awaitIdle(model)
    assertEquals(lockedId, model.unsupportedOpen?.info?.id)
    assertTrue("FLAG_SECURE deve restare attivo su documento futuro bloccato", model.secureScreen)
    assertFalse(model.unsupportedRelocked)
    rule.onNodeWithText(context.getString(R.string.qmulti_unsupported_title)).assertIsDisplayed()

    rule.runOnUiThread { model.onAppBackground() }
    rule.waitForIdle()
    assertTrue("Su ON_STOP il documento futuro bloccato va coperto", model.unsupportedRelocked)
    assertTrue(model.secureScreen)
    rule.onNodeWithText(context.getString(R.string.qmulti_unsupported_title)).assertDoesNotExist()

    // Dopo sblocco da FluidLockedContent torna visibile, e alla chiusura resta sicuro fino a settled().
    rule.runOnUiThread { model.unlockUnsupportedDocument(auth) }
    awaitIdle(model)
    assertFalse(model.unsupportedRelocked)
    rule.onNodeWithText(context.getString(R.string.qmulti_unsupported_title)).assertIsDisplayed()
  }
}
