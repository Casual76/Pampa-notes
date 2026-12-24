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
import java.util.UUID

/**
 * What has been cut and is in no note yet. Closing the app must not take it away: it stays here, in the app's own space and out of every
 * backup, until it has been pasted or something else is copied. It is a small notebook of one page, with its photos.
 */
internal object KeptCut {
  class Cut(val noteId: String, val protectedNote: Boolean, val content: InkClip.Content, private val store: NotebookStore) {
    fun copy(asset: Asset, file: File) = file.outputStream().use { store.copyAsset(ID, asset, it) }
  }

  private const val ID = "cut"
  private const val LASTS_MS = 7 * 24 * 3_600_000L

  private fun root(context: Context) = File(context.noBackupFilesDir, "quaderno-cut")

  /** [files] has the photos by their digest. Those which are not there have stayed in their note. */
  fun write(context: Context, noteId: String, protectedNote: Boolean, content: InkClip.Content, files: Map<String, File>) {
    val directory = File(root(context), UUID.randomUUID().toString())
    try {
      directory.mkdirs()
      val images = content.images.filter { it.asset.sha256 in files }
      // The voices belong to the note: here is written only where to find them.
      val voices = content.strokes.mapNotNull { stroke -> stroke.audio?.let { "${stroke.id} ${it.partId} ${it.startMs} ${it.endMs}" } }
      val page = NotePage(text = PageText(voices.joinToString("\n")), strokes = content.strokes.map { it.copy(audio = null) }, images = images)
      NotebookStore(directory).save(NotebookDocument(info = NoteInfo(id = ID, title = noteId, locked = protectedNote), pages = listOf(page)),
        images.associate { it.asset.sha256 to files.getValue(it.asset.sha256) })
      root(context).listFiles()?.forEach { if (it != directory) it.deleteRecursively() }
    } catch (failure: Exception) {
      // It is still in the clipboard, as before.
      Log.w("QuadernoKeptCut", "Not kept", failure)
      directory.deleteRecursively()
    }
  }

  fun read(context: Context, now: Long = System.currentTimeMillis()): Cut? {
    for (directory in root(context).listFiles().orEmpty().sortedByDescending { it.lastModified() }) {
      val found = runCatching {
        val store = NotebookStore(directory)
        val note = store.load(ID)
        if (now - note.info.createdAt !in 0..LASTS_MS) return@runCatching null
        val page = note.pages.single()
        val voices = page.text.value.lineSequence().filter { it.isNotEmpty() }.associate { line ->
          val (stroke, part, start, end) = line.split(' ')
          stroke to AudioAnchor(part, start.toLong(), end.toLong())
        }
        val whole = page.copy(strokes = page.strokes.map { it.copy(audio = voices[it.id]) })
        InkClip.capture(whole, buildSet { whole.strokes.forEach { add(it.id) }; whole.images.forEach { add(it.id) } })
          ?.let { Cut(note.info.title, note.info.locked, it, store) }
      }.getOrNull()
      if (found != null) return found
      directory.deleteRecursively()
    }
    return null
  }

  fun clear(context: Context) {
    root(context).deleteRecursively()
  }
}
