package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowLooper

/** A folder of the device, as the file manager gives it. */
private class Drive(private val root: File) : ContentProvider() {
  /** A folder whose permission was taken back, and another provider's own columns. */
  var denied: String? = null
  var columns: List<String>? = null
  var flags = emptyMap<String, Int>()
  /** It does not answer until this is open. */
  var gate: java.util.concurrent.CountDownLatch? = null
  override fun onCreate() = true
  private fun file(id: String) = if (id == "radice") root else File(root, id.removePrefix("radice/"))
  override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
    gate?.await()
    val columns = columns?.toTypedArray() ?: requireNotNull(projection)
    val rows = MatrixCursor(columns)
    fun row(id: String) = rows.addRow(columns.map { column ->
      when (column) {
        Document.COLUMN_DOCUMENT_ID -> id
        Document.COLUMN_MIME_TYPE -> if (file(id).isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"
        Document.COLUMN_SIZE -> file(id).length()
        Document.COLUMN_DISPLAY_NAME -> file(id).name
        Document.COLUMN_FLAGS -> flags[file(id).name] ?: 0
        else -> null
      }
    })
    val id = DocumentsContract.getDocumentId(uri)
    if (denied != null && id.endsWith(denied!!)) throw SecurityException("permission revoked")
    if (uri.lastPathSegment == "children") file(id).listFiles().orEmpty().forEach { row("$id/${it.name}") } else row(id)
    return rows
  }
  override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(file(DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.MODE_READ_ONLY)
  override fun getType(uri: Uri) = if (DocumentsContract.getDocumentId(uri).endsWith(".txt")) "text/plain" else "application/octet-stream"
  override fun insert(uri: Uri, values: ContentValues?): Uri? = null
  override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}

/** Lotto CL · The notes of a term come in with their folders. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LottoCLTest {
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val tree = DocumentsContract.buildTreeDocumentUri("prova.disco", "radice")
  private lateinit var drive: Drive
  private val disk by lazy { folder.newFolder("Semestre").also { drive = Drive(it); ShadowContentResolver.registerProviderInternal("prova.disco", drive) } }
  private fun put(path: String, text: String = path) = File(disk, path).apply {
    parentFile!!.mkdirs()
    writeText(text)
    // Robolectric does not open the files of a provider by itself.
    org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(DocumentsContract.buildDocumentUriUsingTree(tree, "radice/$path")) { inputStream() }
  }
  /** The library of the test before is still in memory. */
  @org.junit.Before fun empty() { runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } } }
  private val model by lazy { QuadernoViewModel(app, SavedStateHandle()) }
  private fun ready() {
    val end = System.nanoTime() + 60_000_000_000L
    do { ShadowLooper.idleMainLooper(); Thread.sleep(5) } while (model.busy && System.nanoTime() < end)
    ShadowLooper.idleMainLooper()
    assertFalse(model.busy)
  }
  private fun library() = runBlocking { app.libraryPreferences.data.first() }
  private fun pathOf(info: NoteInfo) = library().pathTo(info.folderId).drop(1).map { library().folders.getValue(it).name }

  @Test fun aFolderComesInWithTheOnesInsideOfIt() {
    runBlocking { app.libraryPreferences.updateData { it.put("fisica", LibraryFolder("fisica")) } }
    put("Fisica/Trimestre 1/Onde.txt")
    put("Fisica/Trimestre 1/Luce.txt")
    put("Fisica/Forze.txt")
    put("Chimica/Vuota/foglio.xls")
    put("Chimica/.nascosta/segreto.txt")
    put("Note sparse.txt")
    ready()
    model.importFolder = NoteInfo.ROOT
    model.chooseFolder(tree)
    ready()
    val review = requireNotNull(model.batch)
    assertEquals("${review.failures.map { it.name to app.getString(it.reason) }}", 4, review.notes.size)
    assertEquals("the sheet of numbers is not a note", 1, review.others)
    assertEquals(setOf("Semestre", "Semestre › Fisica", "Semestre › Fisica › Trimestre 1"), review.names.values.toSet())
    assertEquals("nothing is made until it is confirmed", setOf("fisica"), library().folders.keys)
    model.confirmBatch(false)
    ready()
    assertNull(model.message)
    val notes = NotebookStore(File(app.filesDir, "quaderno")).list().associate { it.title to pathOf(it) }
    assertEquals(mapOf("Onde" to listOf("Semestre", "Fisica", "Trimestre 1"), "Luce" to listOf("Semestre", "Fisica", "Trimestre 1"),
      "Forze" to listOf("Semestre", "Fisica"), "Note sparse" to listOf("Semestre")), notes)
    assertEquals("no empty folder", 4, library().folders.size)
    // The same folder a second time, from inside of the one of the library with its name: no other ones are made.
    model.importFolder = NoteInfo.ROOT
    model.chooseFolder(tree)
    ready()
    assertTrue(requireNotNull(model.batch).folders!!.created.isEmpty())
    model.cancelBatch()
    ready()
    assertEquals(4, library().folders.size)
  }

  @Test fun oneFileAloneKeepsItsFolderAndAnEmptyOneSaysSo() {
    put("Fisica/Onde.txt")
    ready()
    model.importFolder = NoteInfo.ROOT
    model.chooseFolder(tree)
    ready()
    assertEquals(1, requireNotNull(model.batch).notes.size)
    model.cancelBatch()
    ready()
    assertTrue(library().folders.isEmpty())
    File(disk, "Fisica/Onde.txt").delete()
    put("Fisica/calcoli.xlsx")
    model.chooseFolder(tree)
    ready()
    assertNull(model.batch)
    assertEquals(app.getString(R.string.qlottocl_folder_empty), model.message)
  }

  @Test fun moreFilesThanAnImportTakesAreNotReadByHalves() {
    repeat(6) { put("n$it.txt") }
    assertThrows(FolderTooLarge::class.java) { app.contentResolver.filesIn(tree, most = 5) }
    assertEquals(6, app.contentResolver.filesIn(tree, most = 6).files.size)
    for ((name, mime) in listOf("a.sdocx" to null, "B.PDF" to null, "voce.m4a" to "audio/mp4", "foto" to "image/png",
      "Lezione 1.2" to "application/pdf", "Cap. 3" to "text/plain", "Fisica" to "application/sdocx", "Appunti" to "application/vnd.pampa.notes",
      "Note" to "Text/Plain; charset=utf-8", "scritto.a.mano" to "IMAGE/JPEG", "voce 3" to "audio/mp4",
      "Ottica.docx" to "application/octet-stream", "vocale.oga" to "audio/ogg", "voce.webm" to "audio/webm", "voce.3gp" to "video/3gpp")) assertTrue(name, mayBeANote(name, mime))
    for ((name, mime) in listOf("a.xlsx" to "text/plain", "desktop.ini" to null, "senza" to null, "film.mkv" to "video/x-matroska",
      "lezione.mp4" to "video/mp4", "film.webm" to "video/webm", "conti.csv" to "text/csv",
      "disegno.svg" to "image/svg+xml", "scansione" to "image/tiff", "giro.mid" to "audio/midi", "elenco" to "audio/x-mpegurl")) assertFalse(name, mayBeANote(name, mime))
  }

  /** From the review: a note in a folder which was thrown away in the meantime would not be seen anywhere. */
  @Test fun aFolderThrownAwayInTheMeantimeStopsEverything() {
    runBlocking { app.libraryPreferences.updateData { it.put("sem", LibraryFolder("Semestre")).put("fis", LibraryFolder("Fisica", "sem")) } }
    put("Fisica/Onde.txt")
    put("Chimica/Atomo.txt")
    ready()
    model.importFolder = NoteInfo.ROOT
    model.chooseFolder(tree)
    ready()
    assertEquals(1, requireNotNull(model.batch).folders!!.created.size)
    val binned = runBlocking { app.libraryPreferences.updateData { it.trashFolder("fis", 9L) } }
    model.confirmBatch(false)
    ready()
    assertNotNull(model.message)
    assertTrue(NotebookStore(File(app.filesDir, "quaderno")).list().isEmpty())
    assertEquals("and no folder is left without its notes", binned.folders, library().folders)
  }

  private val made = mapOf("fuori" to LibraryFolder("Fuori"), "dentro" to LibraryFolder("Dentro", "fuori"), "piena" to LibraryFolder("Piena"), "sua" to LibraryFolder("Sua"))
  private fun unfinished() {
    // Two imports, one after the other, and neither of them ended.
    ArrivingFolders(app).begin(made - "sua")
    ArrivingFolders(app).begin(made.filterKeys { it == "sua" })
    runBlocking {
      app.libraryPreferences.updateData { made.entries.fold(it) { all, (id, folder) -> all.put(id, folder) }.put("mia", LibraryFolder("Mia")).put("sua", LibraryFolder("Esame")) }
    }
    NotebookStore(File(app.filesDir, "quaderno")).save(NotebookDocument(info = NoteInfo(id = "n", title = "Entrata", folderId = "piena")))
  }

  @Test fun foldersOfAnImportWhichNeverEndedGoAway() {
    unfinished()
    ready()
    assertEquals("not the ones with a note, and not the one which has another name now", setOf("piena", "mia", "sua"), library().folders.keys)
    runBlocking { ArrivingFolders(app).sweep { error("there is nothing to look at") } }
  }

  @Test fun whileANoteCannotBeReadNoFolderIsEmpty() {
    unfinished()
    val file = File(app.filesDir, "quaderno/n.pn")
    val whole = file.readBytes()
    file.writeBytes(whole.copyOf(whole.size / 2))
    ready()
    assertEquals(made.keys + "mia", library().folders.keys)
    file.writeBytes(whole)
    runBlocking { ArrivingFolders(app).sweep { setOf("piena") } }
    assertEquals(setOf("piena", "mia", "sua"), library().folders.keys)
  }

  @Test fun aDiskWhichDoesNotAnswerCanBeLeft() {
    put("Onde.txt")
    ready()
    drive.gate = java.util.concurrent.CountDownLatch(1)
    model.chooseFolder(tree)
    repeat(20) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }
    assertTrue(model.busy)
    model.stopPreparing()
    ready()
    assertNull(model.batch)
    drive.gate!!.countDown()
  }

  @Test fun otherProvidersAnswerInTheirOwnWay() {
    put("Fisica/Onde.txt")
    put("Fisica/Appunti.gdoc.txt")
    put("Chiusa/Atomo.txt")
    drive.denied = "Chiusa"
    drive.flags = mapOf("Appunti.gdoc.txt" to Document.FLAG_VIRTUAL_DOCUMENT)
    drive.columns = listOf(Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID)
    val found = app.contentResolver.filesIn(tree)
    assertEquals(listOf(listOf("Semestre", "Fisica") to "Onde.txt"), found.files.map { it.path to it.name })
    assertEquals(1, found.others)
    assertEquals(listOf(ImportFailure("Chiusa", R.string.qlottocl_folder_closed)), found.closed)
    // Without a name there is still what is inside.
    drive.denied = null
    drive.columns = listOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE)
    assertEquals("nothing here says what it is", 3, app.contentResolver.filesIn(tree).others)
    drive.denied = "radice"
    drive.columns = null
    assertThrows(java.io.IOException::class.java) { app.contentResolver.filesIn(tree) }
  }

  @Test fun aFolderTooFarInIsSaid() {
    put((1..22).joinToString("/") { "f$it" } + "/Onde.txt")
    put("Luce.txt")
    val found = app.contentResolver.filesIn(tree)
    assertEquals(listOf("Luce.txt"), found.files.map { it.name })
    assertEquals(listOf(R.string.qlottocl_folder_deep), found.closed.map { it.reason })
  }
}
