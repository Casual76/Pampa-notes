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
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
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
  override fun onCreate() = true
  private fun file(id: String) = if (id == "radice") root else File(root, id.removePrefix("radice/"))
  override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
    val columns = requireNotNull(projection)
    val rows = MatrixCursor(columns)
    fun row(id: String) = rows.addRow(columns.map { column ->
      when (column) {
        Document.COLUMN_DOCUMENT_ID -> id
        Document.COLUMN_MIME_TYPE -> if (file(id).isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"
        Document.COLUMN_SIZE -> file(id).length()
        Document.COLUMN_DISPLAY_NAME -> file(id).name
        else -> null
      }
    })
    val id = DocumentsContract.getDocumentId(uri)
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
  private val disk by lazy { folder.newFolder("Semestre").also { ShadowContentResolver.registerProviderInternal("prova.disco", Drive(it)) } }
  private fun put(path: String, text: String = path) = File(disk, path).apply {
    parentFile!!.mkdirs()
    writeText(text)
    // Robolectric does not open the files of a provider by itself.
    org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(DocumentsContract.buildDocumentUriUsingTree(tree, "radice/$path")) { inputStream() }
  }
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
    for ((name, mime) in listOf("a.sdocx" to null, "B.PDF" to null, "voce.m4a" to "audio/mp4", "foto" to "image/png")) assertTrue(name, mayBeANote(name, mime))
    for ((name, mime) in listOf("a.xlsx" to "text/plain", "desktop.ini" to null, "senza" to null, "film.mkv" to "video/x-matroska")) assertFalse(name, mayBeANote(name, mime))
  }
}
