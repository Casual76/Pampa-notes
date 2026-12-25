package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.PageList
import dev.pampa.pampanotes.quaderno.editor.ThumbnailSources
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.quaderno.media.PdfPages
import dev.pampa.pampanotes.quaderno.text.TextTableRenderer
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Lotto BH · Regressioni di affidabilità, backup/ripristino SAF, condivisioni D54,
 * ciclo di vita PDF fuori dal main thread, cache tabelle D54 e cancellazione Aria/miniature.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// ImageDecoder legge le foto da file su questo SDK.
@Config(sdk = [34], application = Application::class, qualifiers = "it-w1220dp-h780dp-land-xhdpi")
class LottoBHReliabilityAppTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val appQuadernoDir get() = File(app.filesDir, "quaderno")

  @After fun cleanQuadernoFiles() {
    TextTableRenderer.clearCache()
    appQuadernoDir.deleteRecursively()
  }

  private fun writeSamplePng(file: File, width: Int = 800, height: Int = 400): File {
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bmp.eraseColor(Color.BLUE)
    FileOutputStream(file).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    bmp.recycle()
    return file
  }

  private fun pumpUntil(timeoutMs: Long = 8_000L, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
      assertTrue("Timeout attesa condizione Lotto BH", System.currentTimeMillis() < deadline)
      ShadowLooper.idleMainLooper()
      Thread.sleep(15)
    }
  }

  /** La biblioteca si carica da sola: prima di allora ogni comando risponde «Attendi». */
  private fun freshModel() = QuadernoViewModel(app, SavedStateHandle()).also { model -> pumpUntil { !model.busy } }

  private fun QuadernoViewModel.receive(share: IncomingPhotoShare) {
    javaClass.getDeclaredMethod("setIncomingShare", IncomingPhotoShare::class.java).apply { isAccessible = true }.invoke(this, share)
  }

  private fun measuredTables(): Int = TextTableRenderer.javaClass.getDeclaredField("measureCache").apply { isAccessible = true }
    .get(TextTableRenderer).let { (it as Map<*, *>).size }

  // ── Fix 1: Snapshot SAF incompleta priva del marcatore `size` ────────────────────────────────────────

  @Test fun safIncompleteSnapshotWithoutSizeIsIgnoredAndDoesNotBrickFutureBackups() {
    val store = NotebookStore(temp.newFolder("src-store"))
    store.save(NotebookDocument(info = NoteInfo(title = "Lezione 1"), pages = listOf(NotePage(text = PageText("Testo")))))
    val remoteDir = temp.newFolder("saf-remote")
    val staging = temp.newFolder("stage")
    val pass = "frase-segreta-bh".toCharArray()

    val gen1 = LocalBackupManager.captureToDirectory(remoteDir, staging, store, LibraryPreferences(), pass.copyOf())

    // Simula un caricamento SAF ucciso da SIGKILL/scollegamento prima di scrivere il file atomico `size`.
    val orphanUuid = UUID.randomUUID()
    val orphanSnap = File(remoteDir, "$orphanUuid.snapshot").apply { mkdirs() }
    File(orphanSnap, "${UUID.randomUUID()}.obj").writeBytes(byteArrayOf(1, 2, 3, 4))

    // Interrotto proprio mentre scriveva `size`: il file c'è, vuoto o a metà.
    val halfWritten = listOf(0, 3).map { bytes ->
      File(remoteDir, "${UUID.randomUUID()}.snapshot").apply {
        mkdirs()
        File(this, "${UUID.randomUUID()}.obj").writeBytes(byteArrayOf(1, 2, 3, 4))
        File(this, "size").writeBytes(ByteArray(bytes))
      }
    }

    val tree = DocumentFile.fromFile(remoteDir)

    val listRepo = temp.newFolder("pulled-list")
    LocalBackupManager.pullManifestsFromTree(app, tree, listRepo)
    assertFalse("Snapshot incompleta senza `size` non deve entrare nello staging", File(listRepo, orphanSnap.name).exists())
    val catalog = LocalBackupManager.listGenerationsDirectory(listRepo, pass.copyOf())
    for (snapshot in halfWritten) assertFalse(File(listRepo, snapshot.name).exists())
    assertEquals(0, catalog.unreadable)
    assertEquals(listOf(gen1.id), catalog.versions.map { it.id })

    val captureRepo = temp.newFolder("pulled-capture")
    assertEquals(gen1.id, LocalBackupManager.pullGenerationFromTree(app, tree, captureRepo, pass.copyOf()))
    assertFalse("Snapshot incompleta senza `size` non deve bloccare nuovi backup", File(captureRepo, orphanSnap.name).exists())
    for (snapshot in halfWritten) assertFalse(File(captureRepo, snapshot.name).exists())
    val gen2 = LocalBackupManager.captureToDirectory(captureRepo, staging, store, LibraryPreferences(), pass.copyOf())
    assertNotEquals(gen1.id, gen2.id)

    // Una snapshot con `size` presente resta invece verificata: passphrase errata deve ancora fallire.
    assertThrows(IOException::class.java) {
      LocalBackupManager.listGenerationsDirectory(listRepo, "frase-errata-999".toCharArray())
    }
  }

  // ── Fix 2: `.pn` locale corrotto/0 byte e cartelle preservate su ripristino parziale ──────────────────

  @Test fun restoreSucceedsWhenLocalPnIsCorruptOrZeroBytesAndPreservesFoldersOnPartialFailure() {
    // Il ripristino segue l'ordine dei nomi: nel caso C la nota ordinaria deve venire prima.
    val srcStore = NotebookStore(temp.newFolder("src"))
    val folderId = "f-analisi"
    val folders = LibraryPreferences(folders = mapOf(folderId to LibraryFolder(name = "Analisi")))
    val openNote = srcStore.save(
      NotebookDocument(
        info = NoteInfo(id = "a-ordinaria", title = "Appunti ordinari", folderId = folderId),
        pages = listOf(NotePage(text = PageText("Integrali"))),
      ),
    )
    val lockedNote = srcStore.save(
      NotebookDocument(
        info = NoteInfo(id = "z-riservata", title = "Appunti riservati", folderId = folderId, locked = true),
        pages = listOf(NotePage(text = PageText("Privato D54"))),
      ),
    )
    val backupDir = temp.newFolder("backup")
    val staging = temp.newFolder("stage")
    val pass = "frase-segreta-bh".toCharArray()
    LocalBackupManager.captureToDirectory(backupDir, staging, srcStore, folders, pass.copyOf())

    // Caso A: `.pn` locale corrotto (garbage bytes) e Caso B: `.pn` locale da 0 byte.
    for ((label, corruptBytes) in listOf("corrupt" to "non-e-uno-zip".toByteArray(), "zero" to ByteArray(0))) {
      val targetDir = temp.newFolder("target-$label")
      val targetStore = NotebookStore(targetDir)
      val corruptFile = File(targetDir, "${openNote.info.id}.pn").apply { writeBytes(corruptBytes) }
      assertEquals(1, targetStore.catalog().unreadable)
      assertTrue(targetStore.hasStoredFile(openNote.info.id))

      val partialOut = AtomicReference<LibraryPreferences?>(null)
      val result = LocalBackupManager.restoreFromDirectory(
        targetDir = backupDir,
        privateStagingParent = staging,
        store = targetStore,
        passphrase = pass.copyOf(),
        beforeNotes = partialOut::set,
        localProtectionReady = { true },
      )
      assertEquals(label, 2, result.restoredNotes)
      assertEquals(label, 1, result.lockedNotes)
      assertArrayEquals("Il file locale corrotto non deve essere sovrascritto", corruptBytes, corruptFile.readBytes())
      val restoredNotes = targetStore.list()
      assertEquals(label, 2, restoredNotes.size)
      assertTrue(label, restoredNotes.any { it.id != openNote.info.id && it.folderId == folderId && !it.locked })
      assertTrue(label, restoredNotes.any { it.id == lockedNote.info.id && it.folderId == folderId && it.locked })
      assertEquals("Analisi", partialOut.get()?.folders?.get(folderId)?.name)
    }

    // Caso C: fallimento a metà ripristino dopo aver già salvato la prima nota -> le cartelle erano già state consegnate.
    val partialDir = temp.newFolder("target-partial")
    val partialStore = NotebookStore(partialDir)
    val partialFolders = AtomicReference<LibraryPreferences?>(null)
    val openFile = File(partialDir, "${openNote.info.id}.pn")
    assertThrows(SecurityException::class.java) {
      LocalBackupManager.restoreFromDirectory(
        targetDir = backupDir,
        privateStagingParent = staging,
        store = partialStore,
        passphrase = pass.copyOf(),
        beforeNotes = partialFolders::set,
        // Vero durante verify/restore/nota ordinaria; diventa falso subito dopo che la nota ordinaria è stata salvata.
        localProtectionReady = { !openFile.exists() },
      )
    }
    assertEquals("La nota ordinaria già salvata resta nello store", 1, partialStore.list().size)
    assertEquals(
      "Le cartelle ripristinate devono essere esposte anche su errore parziale",
      "Analisi",
      partialFolders.get()?.folders?.get(folderId)?.name,
    )
  }

  // ── Fix 7: Cache statica `TextTableRenderer` azzerata alla chiusura/background di nota riferimento D54 ─

  @Test fun lockedReferenceNoteClearsStaticTextTableCacheOnCloseAndBackground() {
    val store = NotebookStore(appQuadernoDir)
    val mainNote = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Principale aperta"),
        pages = listOf(NotePage(text = PageText("Testo normale"))),
      ),
    )
    val secretTable = TextTable(
      id = "tbl-d54",
      offset = 0,
      rows = listOf(listOf("Segreto", "42"), listOf("Valore", "99")),
      headerRow = true,
    )
    val lockedRef = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Riferimento protetto", locked = true),
        pages = listOf(NotePage(text = PageText("\n", tables = listOf(secretTable)))),
      ),
    )

    val model = freshModel()
    model.open(mainNote.info.id)
    pumpUntil { !model.busy && model.session?.noteId == mainNote.info.id }

    model.openReference(lockedRef.info.id) { _, _ -> NoteAuthOutcome.SUCCESS }
    pumpUntil { !model.busy && model.referenceDoc?.info?.id == lockedRef.info.id }

    TextTableRenderer.measure(secretTable, 600, Typeface.DEFAULT, Typeface.DEFAULT_BOLD, dark = false)
    assertTrue("Cache tabelle deve essere popolata", measuredTables() > 0)

    model.closeReference()
    assertEquals("Chiudere una nota riferimento D54 deve svuotare la cache tabelle", 0, measuredTables())

    // Anche su `onAppBackground()` con nota principale sbloccata + nota riferimento D54 aperta.
    model.openReference(lockedRef.info.id) { _, _ -> NoteAuthOutcome.SUCCESS }
    pumpUntil { !model.busy && model.referenceDoc?.info?.id == lockedRef.info.id }
    TextTableRenderer.measure(secretTable, 600, Typeface.DEFAULT, Typeface.DEFAULT_BOLD, dark = false)
    assertTrue(measuredTables() > 0)

    model.onAppBackground()
    assertEquals("Background con riferimento D54 deve svuotare la cache tabelle", 0, measuredTables())
    model.close()
  }

  // ── Fix 3: `applyIncomingShareToNote` (geometria pagina destinazione + non distruzione su errore) ───

  private fun QuadernoViewModel.shareThree(target: NoteInfo?, create: Boolean): List<PageImage> {
    val batch = temp.newFolder()
    val files = List(3) { writeSamplePng(File(batch, "foto$it.png"), width = 600 + it * 10, height = 700) }
    receive(IncomingPhotoShare(batch, files, openNote = null, targets = listOfNotNull(target)))
    if (create) applyIncomingShareToNewNote() else applyIncomingShareToNote(target!!.id)
    pumpUntil { !busy && incomingShare == null }
    return session!!.state.value.page.images
  }

  /** Lotto BP · Three pages of a blackboard sent together from the gallery. */
  @Test fun photosSharedTogetherAreOneBelowTheOther() {
    val model = freshModel()
    val fresh = model.shareThree(null, create = true)
    fun check(images: List<PageImage>) {
      assertEquals(3, images.size)
      for ((above, below) in images.zipWithNext()) assertTrue("$images", below.top >= above.top + above.height)
      val page = model.session!!.state.value.page
      assertTrue("the sheet holds them all", page.height >= images.last().let { it.top + it.height })
    }
    check(fresh)
    val sheet = NotebookStore(appQuadernoDir).save(NotebookDocument(info = NoteInfo(title = "Lavagna"), paginated = false))
    check(model.shareThree(sheet.info, create = false))
    model.session!!.undo()
    assertEquals("they came together", emptyList<PageImage>(), model.session!!.state.value.page.images)
    // On a page there is no room below: none is hidden exactly behind another.
    val page = NotebookStore(appQuadernoDir).save(NotebookDocument(info = NoteInfo(title = "Quaderno"), paginated = true))
    val piled = model.shareThree(page.info, create = false)
    assertEquals(3, piled.size)
    for ((above, below) in piled.zipWithNext()) assertTrue("a strip of each is in view: $piled", below.top - above.top > 40f)
    assertTrue(piled.all { it.top >= 0f && it.top + it.height <= model.session!!.state.value.page.height })
  }

  /** Lotto BP · The sheet has no room for another photo in its text: it is said, and the photo can go elsewhere. */
  @Test fun aPhotoWhichTheNoteDoesNotTakeIsOfferedAgain() {
    val spaces = PageText("\n".repeat(10_000), figures = List(10_000) { TextFigure(it, 1, null) })
    val note = NotebookStore(appQuadernoDir).save(NotebookDocument(info = NoteInfo(title = "Piena"), pages = listOf(NotePage(text = spaces)),
      paginated = false))
    val first = NotebookStore(appQuadernoDir).save(NotebookDocument(info = NoteInfo(title = "Prima")))
    val model = freshModel()
    model.open(first.info.id)
    pumpUntil { !model.busy && model.session != null }
    val batch = temp.newFolder()
    val png = writeSamplePng(File(batch, "foto.png"))
    model.receive(IncomingPhotoShare(batch, listOf(png), text = PageText("Compiti"), openNote = first.info, targets = listOf(note.info)))
    model.applyIncomingShareToNote(note.info.id)
    pumpUntil { !model.busy && model.message != null }
    assertEquals(app.getString(R.string.qn_photo_failed), model.message)
    val page = model.session!!.state.value.page
    assertTrue(page.images.isEmpty())
    assertTrue(page.text.value.endsWith("Compiti"))
    val again = model.incomingShare!!
    assertEquals(listOf(png), again.files)
    assertNull("the text is already in", again.text)
    assertEquals("the note in view is another one now", note.info.id, again.openNote!!.id)
    assertEquals(listOf(first.info.id), again.targets.map { it.id })
    model.applyIncomingShareToNote(first.info.id)
    pumpUntil { !model.busy && model.incomingShare == null }
    assertEquals(1, NotebookStore(appQuadernoDir).load(first.info.id).pages.single().images.size)
    assertFalse(png.exists())
  }

  /** Lotto BP · The first photo is in the note and not yet on the disk, which is full: sending away the other one does not lose it. */
  @Test fun sendingAwayARefusedPhotoLeavesTheOneToSave() {
    val spaces = PageText("\n".repeat(9_999), figures = List(9_999) { TextFigure(it, 1, null) })
    val note = NotebookStore(appQuadernoDir).save(NotebookDocument(info = NoteInfo(title = "Quasi piena"), pages = listOf(NotePage(text = spaces)),
      paginated = false))
    val model = freshModel()
    model.open(note.info.id)
    pumpUntil { !model.busy && model.session != null }
    val session = model.session!!
    val batch = temp.newFolder()
    val files = List(2) { writeSamplePng(File(batch, "foto$it.png"), width = 600 + it * 10) }
    model.receive(IncomingPhotoShare(batch, files, text = PageText("Compiti"), openNote = note.info, targets = emptyList()))
    assertTrue(appQuadernoDir.setWritable(false))
    try {
      model.applyIncomingShareToNote(note.info.id)
      pumpUntil { !model.busy && model.incomingShare?.files == listOf(files[1]) }
      assertEquals(SaveState.FAILED, session.state.value.save)
      model.dismissIncomingShare()
      pumpUntil { !files[1].exists() }
      assertTrue(files[0].isFile)
    } finally { assertTrue(appQuadernoDir.setWritable(true)) }
    session.retry()
    pumpUntil { session.state.value.save == SaveState.SAVED }
    val saved = NotebookStore(appQuadernoDir).load(note.info.id).pages.single()
    assertEquals(1, saved.images.size)
    assertTrue(saved.text.value.contains("Compiti"))
    pumpUntil { !batch.exists() }
  }

  /** Lotto BP · Two pages are in view and the photo falls on the one which was not written last. */
  @Test fun aPhotoGoesOnThePageItFallsOn() {
    val note = NotebookStore(appQuadernoDir).save(NotebookDocument(info = NoteInfo(title = "Dispensa"), paginated = true,
      pages = List(3) { NotePage(text = PageText("Pagina $it")) }))
    val model = freshModel()
    model.open(note.info.id)
    pumpUntil { !model.busy && model.session?.noteId == note.info.id }
    assertEquals(0, model.session!!.state.value.index)
    val png = writeSamplePng(temp.newFile("trascinata.png"))
    val uri = android.net.Uri.parse("content://example.quaderno/foto/1")
    org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { png.inputStream() }
    fun drop(page: String) = dev.pampa.pampanotes.quaderno.media.IncomingPhoto(uri).offer {
      model.receivePhoto(page, dev.pampa.pampanotes.core.quaderno.input.SheetPoint(400.0, 500.0), it)
    }
    assertTrue(drop(note.pages[1].id))
    pumpUntil { !model.busy }
    val state = model.session!!.state.value
    assertNull(model.message)
    assertEquals(listOf(0, 1, 0), state.document.pages.map { it.images.size })
    assertEquals("and there it goes on", 1, state.index)
    assertFalse("a page which is gone", drop("altra"))
  }

  @Test fun incomingShareUsesDestinationPageGeometryAndPreservesFilesWhenAppendFails() {
    val store = NotebookStore(appQuadernoDir)
    val portrait = NotePage(width = 500f, height = 800f, text = PageText("Pagina 1 stretta"))
    val landscape = NotePage(width = 1600f, height = 900f, text = PageText("Pagina 2 larga"))
    val multiPage = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Multi pagina"),
        pages = listOf(portrait, landscape),
        paginated = true,
      ),
    )
    val fullNote = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Nota destinazione"),
        pages = listOf(NotePage(text = PageText("Testo esistente"))),
        paginated = false,
      ),
    )

    val model = freshModel()
    model.open(multiPage.info.id)
    pumpUntil { !model.busy && model.session?.noteId == multiPage.info.id }
    // Restiamo su pagina 0 (500f di larghezza): la condivisione di testo+foto deve usare la geometria di pagina 1 (1600f).
    assertEquals(0, model.session!!.state.value.index)

    val batch1 = temp.newFolder("share-geo")
    val png1 = writeSamplePng(File(batch1, "foto.png"), width = 800, height = 400)
    model.receive(
      IncomingPhotoShare(
        batchDir = batch1,
        files = listOf(png1),
        openNote = multiPage.info,
        targets = listOf(multiPage.info, fullNote.info),
        text = PageText("Appunto condiviso"),
      ),
    )
    model.applyIncomingShareToNote(multiPage.info.id)
    pumpUntil { !model.busy && model.incomingShare == null }

    val destPage = model.session!!.state.value.document.pages.last()
    assertEquals("Deve trovarsi sull'ultima pagina", 1, model.session!!.state.value.index)
    assertTrue("Il testo condiviso deve arrivare sull'ultima pagina", destPage.text.value.contains("Appunto condiviso"))
    val imageWidth = destPage.images.firstOrNull()?.width ?: 0f
    assertTrue(
      "L'immagine deve essere scalata sulla pagina larga (1600f), non su pagina 0 (500f): trovato $imageWidth",
      imageWidth > 600f,
    )

    // Caso B (`sameOpen == false`): appendShared fallisce (testo rifiutato da PageTextEditor.paste) -> non distrugge `batchDir` né `incomingShare`.
    val batch2 = temp.newFolder("share-full")
    val png2 = writeSamplePng(File(batch2, "al sicuro.png"), width = 200, height = 200)
    model.receive(
      IncomingPhotoShare(
        batchDir = batch2,
        files = listOf(png2),
        openNote = multiPage.info,
        targets = listOf(fullNote.info),
        text = PageText("Questo testo non entra\uD800"),
      ),
    )
    model.applyIncomingShareToNote(fullNote.info.id)
    pumpUntil { !model.busy && model.message != null }

    assertNotNull("La scelta di condivisione deve restare aperta se l'append fallisce", model.incomingShare)
    assertTrue("Il file condiviso non deve essere cancellato se l'append fallisce", png2.exists())
    assertEquals(app.getString(R.string.qn_failed), model.message)

    // Caso C (D54 relock race su `sameOpen == true`): `onAppBackground()` scatta mentre `stagePlacements` è su IO.
    val lockedNote = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Nota D54 condivisa", locked = true),
        pages = listOf(NotePage(text = PageText("Segreto originale"))),
      ),
    )
    model.close()
    pumpUntil { !model.busy && model.session == null }
    model.open(lockedNote.info.id, authenticator = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS })
    pumpUntil { !model.busy && model.session?.noteId == lockedNote.info.id }
    val batch3 = temp.newFolder("share-relock")
    val png3 = writeSamplePng(File(batch3, "foto-d54.png"), width = 800, height = 600)
    model.receive(
      IncomingPhotoShare(
        batchDir = batch3,
        files = listOf(png3),
        openNote = lockedNote.info,
        targets = emptyList(),
        text = PageText("Non deve entrare dopo relock"),
      ),
    )
    model.applyIncomingShareToNote(lockedNote.info.id)
    model.onAppBackground()
    pumpUntil { !model.busy }
    assertEquals(app.getString(R.string.qlock_action_blocked), model.message)
    val reloadedLocked = store.load(lockedNote.info.id)
    assertEquals("Segreto originale", reloadedLocked.pages.single().text.value)
    assertTrue("Nessuna immagine deve essere aggiunta alla nota D54 ribloccata", reloadedLocked.pages.single().images.isEmpty())
    assertTrue("I file condivisi non devono essere distrutti su blocco D54", png3.exists())
    model.close()
  }

  /** Condivisa dalla galleria, scelta la nota, e subito di nuovo in galleria: una nota normale prende lo stesso la foto. */
  @Test fun goingBackToTheGalleryDoesNotLoseThePhoto() {
    val store = NotebookStore(appQuadernoDir)
    val open = store.save(NotebookDocument(info = NoteInfo(title = "Aperta"), pages = listOf(NotePage(text = PageText("Appunti")))))
    val other = store.save(NotebookDocument(info = NoteInfo(title = "Altra"), pages = listOf(NotePage(text = PageText("Altri appunti")))))
    val model = freshModel()
    model.open(open.info.id)
    pumpUntil { !model.busy && model.session?.noteId == open.info.id }
    for (target in listOf(open, other)) {
      val batch = temp.newFolder("galleria-${target.info.title}")
      model.receive(IncomingPhotoShare(batch, listOf(writeSamplePng(File(batch, "foto.png"))), open.info, listOf(other.info)))
      model.applyIncomingShareToNote(target.info.id)
      model.onAppBackground()
      pumpUntil { !model.busy }
      assertNull(target.info.title, model.incomingShare)
      assertEquals(target.info.id, model.session!!.noteId)
      assertEquals(target.info.title, 1, model.session!!.state.value.page.images.size)
      model.onAppResume()
    }
    model.close()
  }

  /** Senza testo la foto entra nella pagina letta per ultima, e deve essere disposta su quella. */
  @Test fun aPhotoAloneIsPlacedOnThePageWhichOpens() {
    val store = NotebookStore(appQuadernoDir)
    val open = store.save(NotebookDocument(info = NoteInfo(title = "Aperta"), pages = listOf(NotePage())))
    val pages = listOf(NotePage(width = 500f, height = 800f), NotePage(width = 1600f, height = 900f))
    val target = store.save(NotebookDocument(info = NoteInfo(title = "Due formati"), pages = pages, paginated = true))
    val model = freshModel()
    model.reading.visit(target.info.id, pages[1].id)
    model.open(open.info.id)
    pumpUntil { !model.busy && model.session?.noteId == open.info.id }
    val batch = temp.newFolder("pagina-letta")
    model.receive(IncomingPhotoShare(batch, listOf(writeSamplePng(File(batch, "foto.png"))), open.info, listOf(target.info)))
    model.applyIncomingShareToNote(target.info.id)
    pumpUntil { !model.busy && model.session?.noteId == target.info.id }
    val state = model.session!!.state.value
    assertEquals(1, state.index)
    assertTrue("${state.page.images}", state.page.images.single().width > 600f)
    model.close()
  }

  // ── Fix 5: `NotebookMedia.pdfPages().read` e `NotebookPdfReader.bitmap` fuori dal main thread + recycle ─

  @Test fun pdfCloseOnFailureRunsOffMainThreadAndReaderBitmapRecyclesOnPause() {
    val store = NotebookStore(temp.newFolder("pdf-store"))
    val pdfFile = temp.newFile("doc.pdf").apply { writeText("%PDF-1.7\n%%EOF\n") }
    val asset = Asset(NotebookArchive.sha256(pdfFile), pdfFile.length(), "application/pdf")
    val note = store.save(
      NotebookDocument(
        paginated = true,
        pages = listOf(NotePage(width = 595f, height = 842f, pdf = PdfBackground(asset, 0))),
      ),
      mapOf(asset.sha256 to pdfFile),
    )

    val closedOnMain = AtomicBoolean(false)
    val closeCount = AtomicInteger(0)
    val renderStarted = CompletableDeferred<Unit>()
    val allowFinish = CompletableDeferred<Unit>()
    val renderedBitmaps = mutableListOf<Bitmap>()
    val failRender = AtomicBoolean(false)

    val media = NotebookMedia(app, store) { _, _ ->
      object : NotebookPdf {
        override val count = 1
        override val locked = false
        override suspend fun size(index: Int) = IntSize(595, 842)
        override suspend fun render(index: Int, target: IntSize): ImageBitmap {
          if (failRender.get()) throw IOException("errore simulato")
          renderStarted.complete(Unit)
          allowFinish.await()
          return Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
            .also { renderedBitmaps += it }
            .asImageBitmap()
        }
        override fun close() {
          closeCount.incrementAndGet()
          if (Looper.myLooper() == Looper.getMainLooper()) closedOnMain.set(true)
        }
      }
    }

    // 1. Errore in `pdfPages().read(...)` invocato da `Dispatchers.Main.immediate`: `close()` deve girare su IO.
    failRender.set(true)
    val pages = media.pdfPages()
    val errorCaught = AtomicBoolean(false)
    val done = AtomicBoolean(false)
    CoroutineScope(Dispatchers.Main.immediate).launch {
      try {
        pages.render(note.info.id, asset, 0, 200) {}
      } catch (_: IOException) {
        errorCaught.set(true)
      } finally {
        done.set(true)
      }
    }
    pumpUntil { done.get() }
    assertTrue("Attesa IOException", errorCaught.get())
    assertEquals(1, closeCount.get())
    assertFalse("NotebookPdf.close() su errore non deve mai girare sul main thread", closedOnMain.get())

    // 2. `NotebookPdfReader.bitmap(...)` interrotto da `pause()` dopo la resa: nessuna fuga di Bitmap.
    runBlocking {
      failRender.set(false)
      val reader = NotebookPdfReader(note.info.id, media)
      val bitmapJob = async(Dispatchers.IO) {
        reader.bitmap(PdfBackground(asset, 0), 200)
      }
      withTimeout(5_000) { renderStarted.await() }
      reader.pause()
      allowFinish.complete(Unit)
      try {
        bitmapJob.await()
        fail("Attesa CancellationException dopo pause()")
      } catch (_: CancellationException) {
        // atteso
      }
      reader.dispose()
      assertFalse("NotebookPdf.close() non deve mai girare sul main thread", closedOnMain.get())
      assertTrue(renderedBitmaps.isNotEmpty())
    }
  }

  // ── Fix 6: `ThumbnailSources.pdf` ricicla la Bitmap su cancellazione e `PageList` chiude fuori dal main ─

  @Test fun thumbnailSourcesRecyclesBitmapWhenCancelled() = runBlocking {
    val store = NotebookStore(temp.newFolder("thumb-store"))
    val pdfFile = temp.newFile("thumb.pdf").apply { writeText("%PDF-1.7\n%%EOF\n") }
    val asset = Asset(NotebookArchive.sha256(pdfFile), pdfFile.length(), "application/pdf")
    val note = store.save(
      NotebookDocument(
        paginated = true,
        pages = listOf(NotePage(width = 595f, height = 842f, pdf = PdfBackground(asset, 0))),
      ),
      mapOf(asset.sha256 to pdfFile),
    )

    val renderStarted = CompletableDeferred<Unit>()
    val finishRender = CompletableDeferred<Unit>()
    val closedOnMain = AtomicBoolean(false)
    val closes = AtomicInteger(0)
    val renderedCopies = mutableListOf<Bitmap>()
    val allocated = AtomicReference<Bitmap?>(null)

    val media = NotebookMedia(app, store)
    val fakePages = object : PdfPages {
      override suspend fun render(
        noteId: String, asset: Asset, index: Int, maxEdge: Int, onRead: (Long) -> Unit,
      ): Bitmap {
        renderStarted.complete(Unit)
        finishRender.await()
        return Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888).also { allocated.set(it) }
      }
      override suspend fun <T> read(
        noteId: String, asset: Asset, index: Int, onRead: (Long) -> Unit, block: suspend (NotebookPdf) -> T,
      ): T = throw UnsupportedOperationException()
      override fun close() {
        closes.incrementAndGet()
        if (Looper.myLooper() == Looper.getMainLooper()) closedOnMain.set(true)
      }
    }

    val sources = ThumbnailSources(note.info.id, media) { fakePages }
    val job = launch(Dispatchers.Default) {
      try {
        renderedCopies += sources.pdf(asset, 0, 120)
      } catch (_: CancellationException) {
        // atteso: `renderedCopies` resta vuoto e la bitmap interna viene riciclata da `ThumbnailSources.pdf`.
      }
    }
    withTimeout(5_000) { renderStarted.await() }
    job.cancel()
    finishRender.complete(Unit)
    withTimeout(5_000) { job.join() }

    assertTrue("Nessuna Bitmap deve tornare a un chiamante cancellato", renderedCopies.isEmpty())
    val bmp = requireNotNull(allocated.get()) { "Render deve aver prodotto una Bitmap" }
    assertTrue("La Bitmap allocata deve essere riciclata su cancellazione", bmp.isRecycled)
    sources.markClosed()
    try {
      sources.pdf(asset, 0, 120)
      fail("Dopo markClosed() pdf() deve rifiutare subito")
    } catch (_: CancellationException) {
      // atteso
    }
    withContext(Dispatchers.IO) { sources.close() }
    assertFalse(closedOnMain.get())
  }

  @Test fun pageListDisposesOpenPdfOffMainThread() {
    val store = NotebookStore(temp.newFolder("pagelist-store"))
    val pdfFile = temp.newFile("pagelist.pdf").apply { writeText("%PDF-1.7\n%%EOF\n") }
    val asset = Asset(NotebookArchive.sha256(pdfFile), pdfFile.length(), "application/pdf")
    val note = store.save(
      NotebookDocument(
        paginated = true,
        pages = listOf(NotePage(width = 595f, height = 842f, pdf = PdfBackground(asset, 0))),
      ),
      mapOf(asset.sha256 to pdfFile),
    )
    val quickCloses = AtomicInteger(0)
    val quickClosedOnMain = AtomicBoolean(false)
    val drawn = AtomicBoolean(false)
    val quickMedia = NotebookMedia(app, store) { _, _ ->
      object : NotebookPdf {
        override val count = 1
        override val locked = false
        override suspend fun size(index: Int) = IntSize(595, 842)
        override suspend fun render(index: Int, target: IntSize): ImageBitmap {
          drawn.set(true)
          return Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
        override fun close() {
          quickCloses.incrementAndGet()
          if (Looper.myLooper() == Looper.getMainLooper()) quickClosedOnMain.set(true)
        }
      }
    }
    val session = NotebookSession(note) { next, _ -> next.copy(revision = next.revision + 1) }
    var mounted by mutableStateOf(true)
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            if (mounted) {
              val state by session.state.collectAsState()
              PageList(state, session, visible = true, media = quickMedia) {}
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitUntil(10_000) { drawn.get() }
    rule.runOnIdle { mounted = false }
    rule.waitForIdle()
    rule.waitUntil(5_000) { quickCloses.get() == 1 }
    assertFalse("Smontare PageList visibile deve chiudere il PDF fuori dal main thread", quickClosedOnMain.get())
  }
}
