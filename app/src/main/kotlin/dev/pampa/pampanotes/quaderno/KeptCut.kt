package dev.pampa.pampanotes.quaderno

import android.content.Context
import android.util.Log
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File

/**
 * What has been cut and is in no note yet. Closing the app must not take it away: the last cut of each note stays here, in the app's own
 * space and out of every backup, until it has been pasted. From here it goes back only to the note from which it was taken, so that a
 * note which has been protected in the meantime keeps its own (D54). It is a small notebook of one page, with its photos.
 */
internal object KeptCut {
  class Cut(val name: String, val content: InkClip.Content, private val store: NotebookStore) {
    val ids: Set<String> = buildSet { content.strokes.forEach { add(it.id) }; content.images.forEach { add(it.id) } }
    fun copy(asset: Asset, file: File) = file.outputStream().use { store.copyAsset(name, asset, it) }
  }

  private const val LASTS_MS = 7 * 24 * 3_600_000L

  private fun root(context: Context) = File(context.noBackupFilesDir, "quaderno-cut")
  private fun folder(context: Context, noteId: String) = File(root(context), noteId)

  /** [files] has the photos by their digest. Those which are not there have stayed in their note. */
  fun write(context: Context, noteId: String, name: String, content: InkClip.Content, files: Map<String, File>) {
    val directory = File(folder(context, noteId), name)
    try {
      directory.mkdirs()
      val images = content.images.filter { it.asset.sha256 in files }
      // The voices belong to the note: here is written only where to find them.
      val voices = content.strokes.mapNotNull { stroke -> stroke.audio?.let { "${stroke.id} ${it.partId} ${it.startMs} ${it.endMs}" } }
      val page = NotePage(text = PageText(voices.joinToString("\n")), strokes = content.strokes.map { it.copy(audio = null) }, images = images)
      NotebookStore(directory).save(NotebookDocument(info = NoteInfo(id = name), pages = listOf(page)),
        images.associate { it.asset.sha256 to files.getValue(it.asset.sha256) })
    } catch (failure: Exception) {
      // It is still in the clipboard, and one undo away. The message could have the name of a photo in it.
      directory.deleteRecursively()
      Log.w("QuadernoKeptCut", "Not kept: ${failure.javaClass.simpleName}")
    }
  }

  /** It takes the place of the ones before it. */
  fun keepOnly(context: Context, noteId: String, name: String) {
    if (File(folder(context, noteId), name).isDirectory) folder(context, noteId).listFiles()?.forEach { if (it.name != name) it.deleteRecursively() }
  }

  /** A file which cannot be read now may be readable later: only its age takes it away. */
  fun read(context: Context, noteId: String, now: Long = System.currentTimeMillis()): Cut? {
    for (directory in folder(context, noteId).listFiles().orEmpty().sortedByDescending { it.lastModified() }) {
      if (now - directory.lastModified() > LASTS_MS) continue
      try {
        val store = NotebookStore(directory)
        val page = store.load(directory.name).pages.single()
        val voices = page.text.value.lineSequence().filter { it.isNotEmpty() }.associate { line ->
          val (stroke, part, start, end) = line.split(' ')
          stroke to AudioAnchor(part, start.toLong(), end.toLong())
        }
        val whole = page.copy(strokes = page.strokes.map { it.copy(audio = voices[it.id]) })
        val all = buildSet { whole.strokes.forEach { add(it.id) }; whole.images.forEach { add(it.id) } }
        InkClip.capture(whole, all)?.let { return Cut(directory.name, it, store) }
      } catch (failure: Exception) {
        Log.w("QuadernoKeptCut", "Not read: ${failure.javaClass.simpleName}")
      }
    }
    return null
  }

  /** All of [noteId], or only the one called [name]: a later one can have taken its place. */
  fun clear(context: Context, noteId: String, name: String? = null) {
    val folder = folder(context, noteId)
    if (name != null) File(folder, name).deleteRecursively()
    if (name == null || folder.listFiles().isNullOrEmpty()) folder.deleteRecursively()
  }

  /** At the start: what is older than a week, and what belongs to notes which are not there any more. */
  fun sweep(context: Context, now: Long = System.currentTimeMillis(), exists: (String) -> Boolean) {
    for (folder in root(context).listFiles().orEmpty()) {
      if (!exists(folder.name)) folder.deleteRecursively()
      else {
        folder.listFiles().orEmpty().filter { now - it.lastModified() > LASTS_MS }.forEach { it.deleteRecursively() }
        if (folder.listFiles().isNullOrEmpty()) folder.delete()
      }
    }
  }
}
