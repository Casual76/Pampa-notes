package dev.pampa.pampanotes.quaderno

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.export.PampaNoteFormat
import java.io.IOException

/** A file which can become a note, with the folders which lead to it. The first one is the folder which was chosen. */
internal data class FoundFile(val uri: Uri, val path: List<String>, val name: String)

/** [others]: how many files are there which are not notes. [closed]: folders inside of this one which could not be read, or are too far in. */
internal class FoundFiles(val files: List<FoundFile>, val others: Int, val closed: List<ImportFailure>)

/** More [files] than what one import takes, or more folders than what one waits for: another one has to be chosen, inside of this one. */
internal class FolderTooLarge(val files: Boolean) : IOException()

private class Found(val id: String, val name: String, val mime: String?, val virtual: Boolean)

/** Its columns can come in another order, or not all of them. The other app can also take its permission back: it says nothing about what is inside. */
private fun ContentResolver.documents(uri: Uri): List<Found>? = try {
  query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS), null, null, null)?.use { rows ->
    fun text(name: String) = rows.getColumnIndex(name).takeIf { it >= 0 && !rows.isNull(it) }?.let(rows::getString)
    buildList {
      while (rows.moveToNext()) {
        val id = text(Document.COLUMN_DOCUMENT_ID) ?: continue
        val flags = rows.getColumnIndex(Document.COLUMN_FLAGS).takeIf { it >= 0 && !rows.isNull(it) }?.let(rows::getInt) ?: 0
        add(Found(id, text(Document.COLUMN_DISPLAY_NAME).orEmpty(), text(Document.COLUMN_MIME_TYPE), flags and Document.FLAG_VIRTUAL_DOCUMENT != 0))
      }
    }
  }
} catch (cancelled: java.util.concurrent.CancellationException) {
  throw cancelled
} catch (_: RuntimeException) {
  null
}

/**
 * All the files of a folder chosen on the device, and of the ones inside of it. Only names are read. Hidden ones, and what another
 * program keeps for itself, are not looked at.
 */
internal fun ContentResolver.filesIn(tree: Uri, most: Int = MAX_IMPORTED, checkCancelled: () -> Unit = {}): FoundFiles {
  val found = ArrayList<FoundFile>()
  val closed = ArrayList<ImportFailure>()
  var others = 0
  var visited = 0
  val seen = hashSetOf<String>()
  val root = try { DocumentsContract.getTreeDocumentId(tree) } catch (error: IllegalArgumentException) { throw IOException(error) }
  val name = documents(DocumentsContract.buildDocumentUriUsingTree(tree, root))?.firstOrNull()?.name.orEmpty()
  val folders = ArrayDeque(listOf(root to listOf(name).filter { it.isNotBlank() }))
  while (folders.isNotEmpty()) {
    checkCancelled()
    val (id, path) = folders.removeFirst()
    // A link can lead back to a folder which was already seen, and a tree has an end.
    if (!seen.add(id)) continue
    if (path.size > DEEPEST) {
      closed += ImportFailure(path.last(), R.string.qlottocl_folder_deep)
      continue
    }
    if (++visited > MOST_FOLDERS) throw FolderTooLarge(files = false)
    val inside = documents(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id))
    if (inside == null) {
      if (id == root) throw IOException("The folder cannot be read")
      // The others come in, and of this one it is said.
      closed += ImportFailure(path.last(), R.string.qlottocl_folder_closed)
      continue
    }
    // By name, as they are seen: the notes come in with the same order every time.
    for (one in inside.sortedBy { it.name.lowercase() }) {
      checkCancelled()
      if (one.name.startsWith(".") || one.name.startsWith("~$")) continue
      if (one.mime == Document.MIME_TYPE_DIR) folders += one.id to path + one.name
      else if (one.virtual || !mayBeANote(one.name, one.mime)) others++
      else {
        if (found.size == most) throw FolderTooLarge(files = true)
        found += FoundFile(DocumentsContract.buildDocumentUriUsingTree(tree, one.id), path, one.name)
      }
    }
  }
  return FoundFiles(found, others, closed)
}

/** By its name, or by what the provider says when what follows the last dot is not a kind of file: «Lezione 1.2» can be a PDF. */
internal fun mayBeANote(name: String, mime: String?): Boolean {
  // A film is copied whole before knowing that there is no voice alone in it.
  if (mime?.startsWith("video/") == true) return false
  val extension = name.substringAfterLast('.', "").lowercase()
  if (extension in KNOWN) return true
  val said = mime in NOTES || mime != null && (mime.startsWith("image/") || mime.startsWith("audio/"))
  if (said) return true
  val kind = extension.length in 1..8 && extension.all { it in 'a'..'z' || it in '0'..'9' } && extension.any { it in 'a'..'z' }
  return !kind && mime?.startsWith("text/") == true
}

private val NOTES = setOf("application/pdf", "application/sdoc", "application/sdocx", PampaNoteFormat.MIME_TYPE)
private val KNOWN = setOf("sdocx", "sdoc", "pn", "pdf", "txt", "md", "markdown", "zip", "jpg", "jpeg", "png", "webp", "heic", "heif", "m4a", "mp3", "wav", "ogg", "opus", "aac", "flac", "amr", "3gp", "mp4")
private const val DEEPEST = 20
private const val MOST_FOLDERS = 2_000
