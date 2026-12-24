package dev.pampa.pampanotes.quaderno

import android.content.Context
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageText
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.search.PendingPdfPage
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.PdfPages
import java.io.IOException
import kotlinx.coroutines.*

/** One reader, with a replaceable request for each page. The queue lives on Main.
 * Reading and closing descriptors, checking the PN and publishing text run on IO. */
internal class PdfSearchQueue(
  private val scope: CoroutineScope,
  private val context: Context,
  private val store: NotebookStore,
  private val index: NotebookSearchIndex,
  private val media: NotebookMedia,
  private val permitted: (String) -> Boolean,
  private val changed: () -> Unit,
) {
  private val waiting = linkedMapOf<Pair<String, String>, PendingPdfPage>()
  private var worker: Job? = null
  private var active: Pair<String, Job>? = null
  @Volatile private var generation = 0L
  val idle get() = worker?.isCompleted != false

  fun offer(pages: List<PendingPdfPage>) {
    if (pages.isEmpty()) return
    val expected = generation
    scope.launch(Dispatchers.Main.immediate) {
      if (expected != generation) return@launch
      for (page in pages) {
        if (!permitted(page.noteId)) continue
        val key = page.noteId to page.pageId
        if ((waiting[key]?.revision ?: -1L) <= page.revision) waiting[key] = page
      }
      if (waiting.isEmpty() || worker?.isActive == true) return@launch
      // Launch lazily so even immediate completion cannot overwrite a more recent job.
      val next = scope.launch(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) { drain() }
      worker = next
      next.start()
    }
  }

  fun revoke(id: String) {
    waiting.keys.removeAll { it.first == id }
    active?.takeIf { it.first == id }?.second?.cancel()
  }

  fun cancel(): Job? {
    generation++
    waiting.clear()
    return worker?.also { it.cancel() }
  }

  private suspend fun drain() = supervisorScope {
    // At most one extra attempt per failed page in this pass. A different note or revision
    // can still open its own copy, even when it references exactly the same bytes.
    val retried = hashSetOf<PendingPdfPage>()
    do {
      val reader = media.pdfPages()
      try {
        while (waiting.isNotEmpty()) {
          var updated = false
          var remaining = 120
          while (waiting.isNotEmpty() && remaining-- > 0) {
            ensureActive()
            val (key, page) = waiting.entries.first().toPair()
            var retry = false
            if (permitted(page.noteId)) {
              val read = async(Dispatchers.IO) { readCurrent(page, reader) }
              active = page.noteId to read
              try {
                if (read.await()) updated = true
              } catch (cancelled: CancellationException) {
                // A lock cancels only this page. Cancelling the worker stops the entire pass.
                ensureActive()
              } catch (failure: Exception) {
                ensureActive()
                retry = failure is IOException && permitted(page.noteId) && retried.add(page)
              } finally {
                if (active?.second === read) active = null
              }
            }
            // A newer revision may have arrived during read(), including a metadata-only edit.
            // So may the same request, after a lock which did not succeed: only the one just read is done.
            if (waiting[key] === page) {
              waiting.remove(key)
              if (retry) waiting[key] = page
            }
          }
          if (updated) {
            withContext(Dispatchers.IO) { index.flush() }
            changed()
          }
        }
      } finally {
        withContext(NonCancellable + Dispatchers.IO) { runCatching { reader.close() } }
      }
      // A caller can enqueue more work while the previous descriptor is being released.
    } while (waiting.isNotEmpty())
  }

  private suspend fun readCurrent(page: PendingPdfPage, reader: PdfPages): Boolean {
    val id = page.noteId
    fun current() = permitted(id) && index.waitingForPdf(page)
    if (!current()) return false
    val header = store.inspect(id)
    val info = header.info
    if (!header.supported || header.revision != page.revision || info.locked || info.trashedAt != null) return false
    val folders = context.notebookFolders()
    if (!folders.classified(info.folderId) || folders.inTrash(info.folderId) || !current()) return false
    currentCoroutineContext().ensureActive()
    if (index.attachCachedPdf(page)) return true
    val text = reader.read(id, page.asset, page.pdfPageIndex) { pdf ->
      currentCoroutineContext().ensureActive()
      if (current()) (pdf as? FluidPageText)?.pageText(page.pdfPageIndex)?.text.orEmpty() else null
    } ?: return false
    currentCoroutineContext().ensureActive()
    if (!current()) return false
    return index.populatePdfText(
      id, page.revision, page.pageIndex, page.pageId, page.asset, page.pdfPageIndex, text, persist = false,
    )
  }
}
