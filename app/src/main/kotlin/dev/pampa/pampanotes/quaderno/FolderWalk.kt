package dev.pampa.pampanotes.quaderno

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException

/** A file which can become a note, with the folders which lead to it. The first one is the folder which was chosen. */
internal data class FoundFile(val uri: Uri, val path: List<String>, val name: String)

/** [others]: how many files are there which are not notes. */
internal class FoundFiles(val files: List<FoundFile>, val others: Int)

/** More files than what one import takes: another folder has to be chosen, inside of this one. */
internal class FolderTooLarge : IOException()

/**
 * All the files of a folder chosen on the device, and of the ones inside of it. Only names are read. Hidden ones, and what another
 * program keeps for itself, are not looked at.
 */
internal fun ContentResolver.filesIn(tree: Uri, most: Int = MAX_IMPORTED, checkCancelled: () -> Unit = {}): FoundFiles {
  val found = ArrayList<FoundFile>()
  var others = 0
  var visited = 0
  val seen = hashSetOf<String>()
  fun children(id: String): List<Triple<String, String, String?>> = buildList {
    query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id),
      arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null)?.use { rows ->
      while (rows.moveToNext()) {
        checkCancelled()
        add(Triple(rows.getString(0) ?: continue, rows.getString(1).orEmpty(), rows.getString(2)))
      }
    } ?: throw IOException("The folder cannot be read")
  }
  val root = DocumentsContract.getTreeDocumentId(tree)
  val name = query(DocumentsContract.buildDocumentUriUsingTree(tree, root), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
    ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
  val folders = ArrayDeque(listOf(root to listOf(name).filter { it.isNotBlank() }))
  while (folders.isNotEmpty()) {
    checkCancelled()
    val (id, path) = folders.removeFirst()
    // A link can lead back to a folder which was already seen, and a tree has an end.
    if (!seen.add(id) || path.size > DEEPEST) continue
    if (++visited > MOST_FOLDERS) throw FolderTooLarge()
    // By name, as they are seen: the notes come in with the same order every time.
    for ((child, label, mime) in children(id).sortedBy { it.second.lowercase() }) {
      if (label.startsWith(".") || label.startsWith("~$")) continue
      if (mime == Document.MIME_TYPE_DIR) folders += child to path + label
      else if (!mayBeANote(label, mime)) others++
      else {
        if (found.size == most) throw FolderTooLarge()
        found += FoundFile(DocumentsContract.buildDocumentUriUsingTree(tree, child), path, label)
      }
    }
  }
  return FoundFiles(found, others)
}

/** By its name, or by what the provider says when the name has nothing after the dot. */
internal fun mayBeANote(name: String, mime: String?): Boolean {
  val extension = name.substringAfterLast('.', "").lowercase()
  if (extension.isNotEmpty() && extension.length <= 8) return extension in KNOWN
  return mime != null && (mime == "application/pdf" || mime == "application/sdoc" || mime.startsWith("text/") || mime.startsWith("image/") || mime.startsWith("audio/"))
}

private val KNOWN = setOf("sdocx", "sdoc", "pn", "pdf", "txt", "md", "markdown", "zip", "jpg", "jpeg", "png", "webp", "heic", "heif", "m4a", "mp3", "wav", "ogg", "opus", "aac", "flac", "amr", "3gp", "mp4")
private const val DEEPEST = 20
private const val MOST_FOLDERS = 2_000
