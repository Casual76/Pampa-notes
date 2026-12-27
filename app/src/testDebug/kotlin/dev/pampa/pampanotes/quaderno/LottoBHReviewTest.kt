package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Revisione del Lotto BH · Ripristino con i resti di un salvataggio, cartella SAF che non risponde, foto condivise. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w1220dp-h780dp-land-xhdpi")
class LottoBHReviewTest {
  @get:Rule val temp = TemporaryFolder()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val library get() = File(app.filesDir, "quaderno")
  private val pass = "frase-segreta-bh"

  @After fun clean() {
    library.deleteRecursively()
  }

  private fun note(id: String, text: String, info: NoteInfo.() -> NoteInfo = { this }) =
    NotebookDocument(info = NoteInfo(id = id, title = id).info(), pages = listOf(NotePage(text = PageText(text))))

  private fun capture(store: NotebookStore, into: File, folders: LibraryPreferences = LibraryPreferences()) =
    LocalBackupManager.captureToDirectory(into, temp.newFolder(), store, folders, pass.toCharArray())

  private fun restore(from: File, into: NotebookStore, ready: () -> Boolean = { true }) =
    LocalBackupManager.restoreFromDirectory(from, temp.newFolder(), into, pass.toCharArray(), localProtectionReady = ready)

  // ---------- Ripristino ----------

  @Test fun theLeftoverOfAnInterruptedSaveDoesNotStopTheRestore() {
    val source = NotebookStore(temp.newFolder("origine"))
    for (id in listOf("a-prima", "b-rovinata", "c-dopo")) source.save(note(id, "Testo di $id"))
    val backup = temp.newFolder("backup").also { capture(source, it) }

    for (left in listOf(".pending", ".rollback")) {
      val dir = temp.newFolder("dispositivo$left")
      val broken = File(dir, "b-rovinata.pn").apply { writeText("non è uno zip") }
      val leftover = File(broken.path + left).apply { writeText("interrotto") }
      val local = NotebookStore(dir)

      val restored = restore(backup, local)

      assertEquals(left, 3, restored.restoredNotes)
      assertEquals(left, setOf("Testo di a-prima", "Testo di b-rovinata", "Testo di c-dopo"),
        local.list().mapTo(hashSetOf()) { local.load(it.id).pages.single().text.value })
      // Quello che non si legge resta dov'era: qualcuno potrebbe ancora recuperarlo.
      assertArrayEquals("non è uno zip".toByteArray(), broken.readBytes())
      assertEquals("interrotto", leftover.readText())
    }
  }

  @Test fun tryingAgainAfterAnInterruptedRestoreDoesNotDoubleTheNotes() {
    val source = NotebookStore(temp.newFolder("origine"))
    source.save(note("a-aperta", "Integrali"))
    source.save(note("b-modificata", "Prima"))
    source.save(note("z-protetta", "Privato") { copy(locked = true) })
    val backup = temp.newFolder("backup").also { capture(source, it) }
    val dir = temp.newFolder("dispositivo")
    val local = NotebookStore(dir)

    // Si ferma dopo due note su tre.
    val second = File(dir, "b-modificata.pn")
    assertThrows(SecurityException::class.java) { restore(backup, local) { !second.exists() } }
    assertEquals(2, local.list().size)
    val edited = local.load("b-modificata")
    local.save(edited.copy(pages = listOf(edited.pages.single().copy(text = PageText("Dopo")))))

    assertEquals(3, restore(backup, local).restoredNotes)

    // La nota uguale non si raddoppia, quella cambiata qui tiene tutte e due le versioni.
    assertEquals(listOf("Dopo", "Integrali", "Prima", "Privato"),
      local.list().map { local.load(it.id).pages.single().text.value }.sorted())
    assertTrue(local.load("z-protetta").info.locked)
  }

  @Test fun theCopyFromTheTrashOfANoteProtectedSinceStaysProtected() {
    val source = NotebookStore(temp.newFolder("origine"))
    source.save(note("diario", "Vecchia versione") { copy(trashedAt = 1_000L) })
    val backup = temp.newFolder("backup").also { capture(source, it) }
    // Dopo il backup la nota è uscita dal cestino ed è stata protetta.
    val local = NotebookStore(temp.newFolder("dispositivo"))
    local.save(note("diario", "Versione di oggi") { copy(locked = true) })

    restore(backup, local)

    assertEquals(2, local.list().size)
    assertTrue("${local.list()}", local.list().all { it.locked })
  }

  /** `DocumentFile.listFiles` risponde «vuota» anche quando la chiavetta non risponde. */
  @Test fun aGenerationWhichCannotBeListedIsNotMistakenForAnInterruptedOne() {
    val provider = Robolectric.buildContentProvider(BackupStick::class.java).create(BackupStick.AUTHORITY).get()
    provider.root = temp.newFolder("chiavetta")
    val source = NotebookStore(temp.newFolder("origine"))
    val first = source.save(note("lezione", "Lunedì"))
    val old = capture(source, provider.root)
    source.save(first.copy(pages = listOf(first.pages.single().copy(text = PageText("Venerdì")))))
    val recent = capture(source, provider.root)
    val tree = DocumentsContract.buildTreeDocumentUri(BackupStick.AUTHORITY, provider.root.name)
    fun listed() = LocalBackupManager.listGenerationsTree(app, tree, pass.toCharArray())
    assertEquals(setOf(old.id, recent.id), listed().versions.mapTo(hashSetOf()) { it.id })

    // It is said, and the other one can still be chosen. Without a choice the newest one is not taken to be another.
    provider.silent = "${recent.id}.snapshot"
    assertEquals(listOf(old.id) to 1, listed().let { found -> found.versions.map { it.id } to found.unreadable })
    assertEquals(old.id, LocalBackupManager.verifyTree(app, tree, pass.toCharArray(), generationId = old.id).latest.id)
    assertThrows(IOException::class.java) { LocalBackupManager.verifyTree(app, tree, pass.toCharArray()) }

    // Una cartella davvero interrotta, che risponde e non ha `size`, si salta come prima.
    provider.silent = null
    assertTrue(File(provider.root, "${recent.id}.snapshot/size").delete())
    assertEquals(listOf(old.id), listed().versions.map { it.id })
  }

  /** Lotto CP · Yesterday's copy does not depend on the ones of other months, and does not read them. */
  @Test fun onlyTheChosenCopyIsReadAndAnotherOneCanBeBroken() {
    val provider = Robolectric.buildContentProvider(BackupStick::class.java).create(BackupStick.AUTHORITY).get()
    provider.root = temp.newFolder("chiavetta")
    val source = NotebookStore(temp.newFolder("origine"))
    val fixed = source.save(note("ferma", "Sempre uguale"))
    val lesson = source.save(note("lezione", "Lunedì"))
    val october = capture(source, provider.root)
    val changed = source.save(lesson.copy(pages = listOf(lesson.pages.single().copy(text = PageText("Venerdì")))))
    val november = capture(source, provider.root)
    source.save(changed.copy(pages = listOf(changed.pages.single().copy(text = PageText("Sabato")))))
    source.save(note("nuova", "Solo di dicembre"))
    val december = capture(source, provider.root)
    val tree = DocumentsContract.buildTreeDocumentUri(BackupStick.AUTHORITY, provider.root.name)
    fun bring(id: UUID?, into: NotebookStore) = runBlocking {
      LocalBackupManager.restoreFromTree(app, tree, into, pass.toCharArray(), generationId = id) { true }
    }

    // The last one cannot be read at all: the one before comes back whole, also with what October had written.
    provider.broken = setOf("${december.id}.snapshot")
    val local = NotebookStore(temp.newFolder("dispositivo"))
    assertEquals(2, bring(november.id, local).restoredNotes)
    assertEquals(setOf("Sempre uguale", "Venerdì"), local.list().mapTo(hashSetOf()) { local.load(it.id).pages.single().text.value })
    assertEquals(fixed.info.id, local.list().single { local.load(it.id).pages.single().text.value == "Sempre uguale" }.id)
    val read = provider.opened.toSet()
    assertTrue(read.none { it.startsWith("${december.id}") })
    val octobers = File(provider.root, "${october.id}.snapshot").list()!!.count { it.endsWith(".obj") }
    assertTrue("$read", read.count { it.startsWith("${october.id}") } in 1 until octobers)
    assertThrows(IOException::class.java) { bring(december.id, NotebookStore(temp.newFolder("altro"))) }

    provider.broken = emptySet()
    val newest = NotebookStore(temp.newFolder("ultimo"))
    assertEquals("without a choice it is the last one", 3, bring(null, newest).restoredNotes)
    // The list of an old copy is ruined: the last one, which needs nothing of it, comes back all the same.
    File(provider.root, "${november.id}.snapshot/${november.id}.obj").run { assertTrue(isFile); writeBytes(ByteArray(length().toInt()) { 7 }) }
    val again = NotebookStore(temp.newFolder("ancora"))
    assertEquals(3, bring(null, again).restoredNotes)
    assertThrows(IOException::class.java) { runBlocking { LocalBackupManager.restoreFromTree(app, tree, newest, "un'altra frase".toCharArray()) { true } } }
  }

  /** Before anything is brought here: a device which fills up halfway is worse than one which says so. */
  @Test fun aCopyWhichDoesNotFitIsNotEvenBegun() {
    val provider = Robolectric.buildContentProvider(BackupStick::class.java).create(BackupStick.AUTHORITY).get()
    provider.root = temp.newFolder("chiavetta")
    val source = NotebookStore(temp.newFolder("origine"))
    source.save(note("lezione", "Lunedì"))
    capture(source, provider.root)
    val tree = androidx.documentfile.provider.DocumentFile.fromTreeUri(app, DocumentsContract.buildTreeDocumentUri(BackupStick.AUTHORITY, provider.root.name))!!
    fun bring(room: Long) = object : File(temp.newFolder().path) {
      override fun getTotalSpace() = 1L shl 40
      override fun getUsableSpace() = room
    }.let { here -> LocalBackupManager.pullGenerationFromTree(app, tree, here, pass.toCharArray(), restoring = true) }
    assertThrows(BackupNeedsSpace::class.java) { bring(1_000) }
    assertNotNull(bring(1L shl 40))
  }

  @Test fun strangeThingsInTheFolderDoNotHideACopy() {
    val provider = Robolectric.buildContentProvider(BackupStick::class.java).create(BackupStick.AUTHORITY).get()
    provider.root = temp.newFolder("chiavetta")
    val source = NotebookStore(temp.newFolder("origine"))
    source.save(note("lezione", "Lunedì"))
    val copy = capture(source, provider.root)
    val folder = File(provider.root, "${copy.id}.snapshot")
    // Two uploads with the same name, and the first one never ended. A file and a folder called as something else.
    File(folder, "size-interrotto").writeBytes(ByteArray(0))
    val data = folder.listFiles()!!.first { it.name.endsWith(".obj") && it.name != "${copy.id}.obj" }
    File(folder, "oggetto-interrotto").writeBytes(ByteArray(3))
    File(provider.root, "copia-interrotta/${data.name}").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(3)) }
    provider.called = mapOf("size-interrotto" to "size", "oggetto-interrotto" to data.name, "copia-interrotta" to folder.name)
    File(provider.root, "${UUID.randomUUID()}.snapshot").writeText("un file")
    File(folder, "${UUID.randomUUID()}.obj").mkdirs()
    File(provider.root, "senza identità").writeText("x")
    provider.nameless = "senza identità"
    // This one does not say how big anything is.
    provider.unsaid = Document.COLUMN_SIZE
    File(folder, "size-interrotto").writeBytes(ByteArray(12))
    val tree = DocumentsContract.buildTreeDocumentUri(BackupStick.AUTHORITY, provider.root.name)
    assertEquals(listOf(copy.id) to 0, LocalBackupManager.listGenerationsTree(app, tree, pass.toCharArray()).let { found -> found.versions.map { it.id } to found.unreadable })
    provider.unsaid = null
    val local = NotebookStore(temp.newFolder("dispositivo"))
    assertEquals(1, runBlocking { LocalBackupManager.restoreFromTree(app, tree, local, pass.toCharArray()) { true } }.restoredNotes)
    assertEquals("Lunedì", local.load("lezione").pages.single().text.value)
  }

  /** «Empty» would be wrong: the next copy would begin as the first one. */
  @Test fun aFolderWhichDoesNotSayWhatIsInItIsNotEmpty() {
    val provider = Robolectric.buildContentProvider(BackupStick::class.java).create(BackupStick.AUTHORITY).get()
    provider.root = temp.newFolder("chiavetta")
    val source = NotebookStore(temp.newFolder("origine"))
    source.save(note("lezione", "Lunedì"))
    capture(source, provider.root)
    val tree = DocumentsContract.buildTreeDocumentUri(BackupStick.AUTHORITY, provider.root.name)
    for (column in listOf(Document.COLUMN_MIME_TYPE, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)) {
      provider.unsaid = column
      assertThrows(column, IOException::class.java) { LocalBackupManager.listGenerationsTree(app, tree, pass.toCharArray()) }
    }
  }

  /** A new copy is not begun next to one which cannot be read, and nothing is brought here to find it out. Who stops waiting is heard. */
  @Test fun aNewCopyLooksAtTheOthersFirst() {
    val provider = Robolectric.buildContentProvider(BackupStick::class.java).create(BackupStick.AUTHORITY).get()
    provider.root = temp.newFolder("chiavetta")
    val source = NotebookStore(temp.newFolder("origine"))
    source.save(note("lezione", "Lunedì"))
    val first = capture(source, provider.root)
    source.save(note("altra", "Martedì"))
    val second = capture(source, provider.root)
    val tree = DocumentsContract.buildTreeDocumentUri(BackupStick.AUTHORITY, provider.root.name)
    File(provider.root, "${first.id}.snapshot/${first.id}.obj").apply { writeBytes(readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }) }
    assertThrows(IOException::class.java) { LocalBackupManager.captureToTree(app, tree, source, LibraryPreferences(), pass.toCharArray()) }
    assertTrue("${provider.opened}", provider.opened.none { it.endsWith(".obj") && !it.endsWith("${first.id}.obj") && !it.endsWith("${second.id}.obj") })
    var asked = 0
    assertThrows(java.util.concurrent.CancellationException::class.java) {
      LocalBackupManager.verifyTree(app, tree, pass.toCharArray(), second.id) { if (++asked > 4) throw java.util.concurrent.CancellationException("via") }
    }
  }

  // ---------- Foto condivise ----------

  private fun photo(directory: File, name: String, color: Int) = File(directory, name).also { file ->
    val bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bitmap.recycle()
  }

  private fun until(what: () -> Boolean) {
    val end = System.currentTimeMillis() + 8_000L
    while (!what()) {
      assertTrue("Tempo scaduto", System.currentTimeMillis() < end)
      ShadowLooper.idleMainLooper()
      Thread.sleep(10)
    }
  }

  /** Un solo passo del thread principale per volta, per fermarsi mentre una foto è in preparazione. */
  private fun step(until: () -> Boolean) {
    val main = ShadowLooper.shadowMainLooper()
    val end = System.currentTimeMillis() + 8_000L
    while (!until()) {
      assertTrue("Tempo scaduto", System.currentTimeMillis() < end)
      if (main.isIdle) Thread.sleep(5) else main.runOneTask()
    }
  }

  /** Aspetta il disco lasciando fermo il thread principale. */
  private fun onDisk(what: () -> Boolean) {
    val end = System.currentTimeMillis() + 8_000L
    while (!what()) {
      assertTrue("Tempo scaduto", System.currentTimeMillis() < end)
      Thread.sleep(5)
    }
  }

  /** Tiene occupato chi misura dove va una foto accanto al testo: chi la inserisce resta in attesa finché non si libera. */
  private fun holdMeasuring(): CountDownLatch {
    val free = CountDownLatch(1)
    repeat(maxOf(2, Runtime.getRuntime().availableProcessors())) {
      CoroutineScope(Dispatchers.Default).launch { free.await(20, TimeUnit.SECONDS) }
    }
    return free
  }

  private fun started() = QuadernoViewModel(app, SavedStateHandle()).also { model -> until { !model.busy } }

  private fun QuadernoViewModel.receive(share: IncomingPhotoShare) {
    javaClass.getDeclaredMethod("setIncomingShare", IncomingPhotoShare::class.java).apply { isAccessible = true }.invoke(this, share)
  }

  @Test fun aProtectedNoteCoveredWhileAPhotoIsBeingPlacedDoesNotLoseThePhotos() {
    val store = NotebookStore(library)
    val note = store.save(note("diario", "Oggi") { copy(locked = true) })
    val model = started()
    val yes = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
    model.open(note.info.id, authenticator = yes)
    until { !model.busy && model.session?.noteId == note.info.id }
    val batch = temp.newFolder("arrivo")
    val photos = listOf(photo(batch, "uno.png", Color.BLUE), photo(batch, "due.png", Color.RED))
    model.receive(IncomingPhotoShare(batch, photos, note.info, emptyList(), text = PageText("Dalla galleria")))

    val free = holdMeasuring()
    model.applyIncomingShareToNote(note.info.id)
    val page = { model.session!!.state.value.page }
    step { "Dalla galleria" in page().text.value }
    model.onAppBackground()
    free.countDown()
    until { !model.busy }

    // Coperta la nota, niente entra più: ma le foto tornano a chiedere dove andare, senza il testo che è già entrato.
    assertTrue(page().images.isEmpty())
    val waiting = model.incomingShare
    assertNotNull("Le foto sono andate perse: ${photos.map { it.exists() }}", waiting)
    assertEquals(photos, waiting!!.files)
    assertTrue(photos.all { it.exists() })
    assertNull(waiting.text)
    assertEquals(app.getString(R.string.qlock_action_blocked), model.message)

    model.onAppResume()
    model.dismissMessage()
    model.unlockActiveNote(yes)
    until { !model.relocked }
    model.applyIncomingShareToNote(note.info.id)
    until { !model.busy && model.incomingShare == null }
    assertEquals(2, page().images.size)
    assertEquals(1, Regex("Dalla galleria").findAll(page().text.value).count())
    model.close()
    until { !model.busy }
    assertEquals(2, store.load(note.info.id).pages.single().images.size)
  }

  @Test fun aConflictWhileAPhotoIsBeingPlacedDoesNotLoseThePhotos() {
    val store = NotebookStore(library)
    val note = store.save(note("lezione", "Oggi"))
    val model = started()
    model.open(note.info.id)
    until { !model.busy && model.session?.noteId == note.info.id }
    val batch = temp.newFolder("arrivo")
    val photos = listOf(photo(batch, "uno.png", Color.BLUE), photo(batch, "due.png", Color.RED))
    model.receive(IncomingPhotoShare(batch, photos, note.info, emptyList(), text = PageText("Dalla galleria")))
    // La stessa nota cambia sul disco: il testo che arriva non si può salvare.
    NotebookStore(library).save(note.copy(pages = listOf(note.pages.single().copy(text = PageText("Altrove")))))

    val free = holdMeasuring()
    model.applyIncomingShareToNote(note.info.id)
    step { "Dalla galleria" in model.session!!.state.value.page.text.value }
    onDisk { model.session!!.state.value.save == SaveState.CONFLICT }
    free.countDown()
    until { !model.busy }

    val waiting = model.incomingShare
    assertEquals(photos, waiting?.files)
    assertTrue(photos.all { it.exists() })
    assertNull(waiting!!.text)
    model.dismissIncomingShare()
    onDisk { !batch.exists() }
  }

  @Test fun aShareSentAwayWhileItsPhotosAreReadEntersNowhere() {
    val store = NotebookStore(library)
    val open = store.save(note("aperta", "Appunti"))
    val other = store.save(note("altra", "Altri appunti"))
    for (target in listOf(other, open)) {
      val model = started()
      model.open(open.info.id)
      until { !model.busy && model.session?.noteId == open.info.id }
      val batch = temp.newFolder("arrivo-${target.info.id}")
      val read = CountDownLatch(1)
      val sentAway = CountDownLatch(1)
      val photo = photo(batch, "foto.png", Color.BLUE)
      // L'ultima foto è letta, chi la aspetta non ha ancora ripreso: qui si tocca «chiudi».
      val files = object : AbstractList<File>() {
        override val size = 1
        override fun get(index: Int) = photo
        override fun iterator() = object : Iterator<File> {
          var next = true
          override fun hasNext() = next.also {
            if (it) return@also
            read.countDown()
            sentAway.await(8, TimeUnit.SECONDS)
          }
          override fun next() = photo.also { next = false }
        }
      }
      model.receive(IncomingPhotoShare(batch, files, open.info, listOf(other.info)))
      model.applyIncomingShareToNote(target.info.id)
      step { read.count == 0L }
      model.dismissIncomingShare()
      onDisk { !batch.exists() }
      sentAway.countDown()
      until { !model.busy }

      val state = model.session!!.state.value
      assertEquals("Mandata via, la scelta non deve cambiare nota (${state.save})", open.info.id, state.document.info.id)
      assertTrue("Una foto già cancellata è entrata nella nota (${state.save})", state.page.images.isEmpty())
      assertNull(model.message)
      model.close()
      until { !model.busy && model.session == null }
    }
  }
}

/** Una cartella vera dietro a `OpenDocumentTree`. [silent] è una sottocartella che per ora non risponde. */
internal class BackupStick : ContentProvider() {
  lateinit var root: File
  var silent: String? = null
  /** What was read of it, and what cannot be. */
  val opened = mutableListOf<String>()
  var broken: Set<String> = emptySet()
  /** How some files are called, when it is not their name: on some disks two can have the same one. */
  var called: Map<String, String> = emptyMap()
  /** A row without its identifier. */
  var nameless: String? = null
  /** A column which it does not know. */
  var unsaid: String? = null

  override fun onCreate() = true
  override fun getType(uri: Uri): String? = null
  override fun insert(uri: Uri, values: ContentValues?): Uri? = null
  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
  override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

  private fun file(uri: Uri) = File(root.parentFile, DocumentsContract.getDocumentId(uri))

  override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
    val file = file(uri)
    if (file.parentFile!!.name in broken) throw java.io.FileNotFoundException("settore rovinato")
    synchronized(opened) { opened += file.relativeTo(root).path }
    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
  }

  override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor {
    val target = file(uri)
    val children = uri.lastPathSegment == "children"
    check(!children || target.name != silent) { "La chiavetta non risponde" }
    val columns = (projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE))
      .filter { !children || it != unsaid }
    return MatrixCursor(columns.toTypedArray()).apply {
      // What is left of an upload comes first.
      val all = if (children) target.listFiles()!!.sortedByDescending { it.name in called } else listOf(target)
      for (item in all) addRow(columns.map { column ->
        when (column) {
          Document.COLUMN_DOCUMENT_ID -> item.relativeTo(root.parentFile!!).path.takeIf { item.name != nameless }
          Document.COLUMN_DISPLAY_NAME -> called[item.name] ?: item.name
          Document.COLUMN_SIZE -> item.length()
          Document.COLUMN_MIME_TYPE -> if (item.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"
          else -> null
        }
      })
    }
  }

  companion object {
    const val AUTHORITY = "bh.chiavetta"
  }
}
