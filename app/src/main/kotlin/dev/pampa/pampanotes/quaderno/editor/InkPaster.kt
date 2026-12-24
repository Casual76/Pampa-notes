package dev.pampa.pampanotes.quaderno.editor

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.PasteResult
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.quaderno.InkClipboard
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * N1 · Incolla la voce degli appunti in una pagina di una nota, in un passo di storia. Le foto che la nota ha già (anche
 * nella sua storia) non chiedono file; le altre arrivano dagli appunti con un collegamento (o una copia, dove il
 * collegamento non si può) in una cartella di questo incolla, che la nota toglie dopo averle salvate. Una foto persa (mai
 * arrivata negli appunti, o tolta dalla cache) resta fuori, e l'esito lo dice: i tratti arrivano lo stesso.
 */
internal class InkPaster(private val cacheDir: File) {
  sealed interface Outcome {
    /** Gli appunti sono vuoti. */
    data object Empty : Outcome
    /** Le foto si stanno ancora copiando: fra un istante ci saranno (o si sapranno perse). */
    data object Waiting : Outcome
    /** La selezione è più grande del foglio. */
    data object TooLarge : Outcome
    /** La nota supererebbe il budget di modifica. */
    data object Limit : Outcome
    /** La pagina non c'è più o il documento rifiuta il risultato. */
    data object Refused : Outcome
    /** Incollati [ids]; [missingPhotos] foto non sono arrivate. Se non è arrivato niente, [ids] è vuoto. */
    data class Pasted(val ids: Set<String>, val missingPhotos: Int) : Outcome
  }

  /** [session] è la nota che riceve: le foto che ha già, anche nella sua storia, non chiedono file. */
  suspend fun paste(
    entry: InkClipboard.Entry?, session: NotebookSession, pageId: String, at: SheetPoint,
    allowed: () -> Boolean = { true },
  ): Outcome {
    if (entry == null) return Outcome.Empty
    fun available() = entry.isCurrent && allowed() && (if (entry.own) session.noteId == entry.noteId
      else !entry.protectedNote || session.noteId == entry.noteId && session.state.value.document.info.locked)
    if (!available()) return Outcome.Refused
    val page = session.state.value.page.takeIf { it.id == pageId } ?: return Outcome.Refused
    // Prima si guarda, senza toccare niente: una foto ancora in viaggio fa aspettare tutto l'incolla.
    val needed = ArrayList<PageImage>()
    val kept = hashSetOf<String>()
    var missing = 0
    for (image in entry.content.images) {
      val sha = image.asset.sha256
      when {
        session.retains(sha) -> kept += image.id
        entry.hasFile(image.asset) -> needed += image
        entry.lost(sha) || entry.settled -> missing++
        else -> return Outcome.Waiting
      }
    }
    var folder: File? = null
    val files = HashMap<String, File>()
    var handedOver = false
    try {
      if (needed.isNotEmpty()) {
        val target = File(cacheDir, "clipboard-paste/${UUID.randomUUID()}")
        folder = target
        withContext(Dispatchers.IO) {
          target.mkdirs()
          for (image in needed) {
            val sha = image.asset.sha256
            if (sha in files) continue
            val source = entry.files[sha] ?: continue
            val copy = File(target, sha)
            try {
              try {
                Files.createLink(copy.toPath(), source.toPath())
              } catch (_: IOException) {
                source.copyTo(copy, overwrite = true)
              } catch (_: UnsupportedOperationException) {
                source.copyTo(copy, overwrite = true)
              }
              if (copy.length() == image.asset.bytes) files[sha] = copy else copy.delete()
            } catch (_: IOException) {
              copy.delete()
            }
          }
        }
        for (image in needed) {
          if (image.asset.sha256 in files) kept += image.id else missing++
        }
      }
      val group = if (missing == 0) entry.content else withContext(Dispatchers.Default) {
        InkClip.withAvailableImages(entry.content, kept)
      }
      if (!available() || session.state.value.page !== page) return Outcome.Refused
      if (group == null) return Outcome.Pasted(emptySet(), missing)
      // What was cut here only changes place, and keeps the minute in which it was written.
      val voices = if (!entry.cut || entry.noteId != session.noteId) emptyMap() else session.state.value.document.let { note ->
        note.recordings.flatMap { it.parts }.associateTo(hashMapOf()) { it.id to it.durationMs }.apply { note.draft?.let { put(it.partId, Long.MAX_VALUE / 2) } }
      }
      val placed = InkClip.place(group, page, at, voices) ?: return Outcome.TooLarge
      val cleanup = folder
      val onSaved: () -> Unit = if (files.isNotEmpty()) ({ cleanup?.deleteRecursively() }) else ({})
      val result = synchronized(session) {
        if (session.state.value.page !== page) return Outcome.Refused
        session.paste(pageId, placed.strokes, placed.images, files, onSaved = onSaved)
      }
      return when (result) {
        PasteResult.PASTED -> {
          handedOver = files.isNotEmpty()
          Outcome.Pasted(buildSet {
            placed.strokes.forEach { add(it.id) }
            placed.images.forEach { add(it.id) }
          }, missing)
        }
        PasteResult.LIMIT -> Outcome.Limit
        PasteResult.NO_PAGE, PasteResult.MISSING_FILES, PasteResult.INVALID -> Outcome.Refused
      }
    } finally {
      // Se la nota non ha preso le foto (o non c'erano), la cartella di questo incolla non serve a nessuno.
      if (!handedOver) folder?.let { withContext(NonCancellable + Dispatchers.IO) { it.deleteRecursively() } }
    }
  }
}
