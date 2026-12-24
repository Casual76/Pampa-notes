package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.quaderno.InkClipboard
import java.io.File
import kotlinx.coroutines.runBlocking

/** La copia interna è immediata. Un taglio con foto resta autorizzato soltanto per la selezione iniziale. */
internal class SelectionCommands(private val sheet: NotebookSheet) {
  private val main = Handler(Looper.getMainLooper())
  private var pendingCut: InkClipboard.Entry? = null
  @Volatile private var generation = 0L
  private var lostFocus = false

  fun windowFocusChanged(focused: Boolean) {
    lostFocus = !focused
    if (!focused) invalidateAccess()
  }

  fun invalidateAccess() {
    generation++
    cancelCut()
  }

  // The first finger can stop a pending transform before SheetTouch
  // knows whether this is an Undo or Redo tap. Each new DOWN replaces
  // this flag. Toolbar and keyboard commands do not go through it.
  private var interruptedWork = false

  fun startGesture(work: SelectionWork) {
    interruptedWork = work.cancelForHistory(sheet)
  }

  fun finishHistoryGesture(step: () -> Unit) {
    val stopped = interruptedWork
    interruptedWork = false
    if (!stopped) step()
  }

  fun cancelCut() {
    cancelPendingCut()
  }

  fun cancelPendingCut(): Boolean {
    val pending = pendingCut ?: return false
    pendingCut = null
    notifyKept(pending)
    return true
  }

  private fun notifyKept(entry: InkClipboard.Entry) {
    sheet.onPictureNotice(if (entry.isCurrent) R.string.qn_cut_copy_only else R.string.qn_cut_cancelled)
  }

  private fun allowed(protectedNote: Boolean): Boolean = sheet.isAttachedToWindow && !lostFocus &&
    sheet.isShown && !sheet.readingOnly && protectedNote == !sheet.offersPicture && sheet.selectionAllowed(protectedNote)

  fun copy(cut: Boolean): Boolean {
    val protectedNote = !sheet.offersPicture
    if (!allowed(protectedNote) || sheet.selection.active) return false
    val source = sheet.page
    val ids = sheet.selection.ids.toSet()
    val content = InkClip.capture(source, ids) ?: return false
    cancelCut()
    val access = generation
    val entry = InkClipboard.copy(sheet.context, sheet.noteId, content, null, protectedNote, sheet.missingMedia)
    if (cut) pendingCut = entry
    sheet.onCopied(entry)
    // Se il foglio è usato senza l'editor, chiudi comunque la copia, anche senza sorgente.
    if (!entry.started.get() && !entry.settled) {
      val copyAsset = sheet.copySelectionAsset
      InkClipboard.fill(sheet.context, entry) { asset, file ->
        requireNotNull(copyAsset)(entry.noteId, asset, file)
      }
    }
    if (!protectedNote) {
      InkClipboard.publish(entry,
        allowed = { generation == access && sheet.noteId == entry.noteId && allowed(false) },
        unavailable = {
          // Un avviso sul taglio annullato o sulle foto rimaste al loro posto ha la precedenza.
          if (generation == access && (!cut || sheet.page !== source && entry.assets.none { entry.lost(it.sha256) })) {
            sheet.onPictureNotice(R.string.qn_selection_internal_only)
          }
        },
      ) {
        entry.done.await()
        if (!entry.ready) null else SelectionPicture.render(source, content,
          valid = { generation == access && entry.isCurrent },
          original = { asset -> entry.files.getValue(asset.sha256) })
      }
    }
    if (cut) {
      if (content.images.isEmpty()) finishCut(entry, source, ids)
      else entry.whenSettled(main) { finishCut(entry, source, ids) }
    }
    return true
  }

  private fun finishCut(entry: InkClipboard.Entry, source: NotePage, ids: Set<String>) {
    if (pendingCut !== entry) return
    pendingCut = null
    if (!allowed(entry.protectedNote) || sheet.noteId != entry.noteId || sheet.page !== source ||
      sheet.selection.active || sheet.selection.ids != ids || sheet.missingMedia != entry.unavailable) {
      notifyKept(entry)
      return
    }
    val content = entry.content
    val copied = entry.assets.filterTo(hashSetOf(), entry::hasFile)
    val kept = content.images.filterNot { it.asset in copied }.mapTo(hashSetOf()) { it.id }
    val removable = buildSet {
      content.strokes.forEach { add(it.id) }
      content.images.forEach { if (it.id !in kept) add(it.id) }
    }
    val edited = source.copy(
      strokes = source.strokes.filterNot { it.id in removable },
      images = source.images.filterNot { !it.locked && it.id in removable },
    )
    if (removable.isEmpty()) {
      // Nothing of it could be copied, and nothing goes away.
      sheet.onCutKept(kept.size)
      return
    }
    if (!InkClipboard.cutIfCurrent(entry, copied) { sheet.cut(edited); sheet.page !== source }) {
      sheet.onPictureNotice(R.string.qn_cut_cancelled)
    } else if (sheet.page === source && removable.isNotEmpty()) {
      notifyKept(entry)
    } else if (kept.isNotEmpty()) {
      sheet.onCutKept(kept.size)
    }
  }

  /** NotebookShare esegue la resa sincrona su IO. La selezione può sparire appena il comando è accettato. */
  fun captureForShare(): (() -> Bitmap?)? {
    if (!allowed(false) || sheet.selection.active) return null
    if (pendingCut != null) {
      sheet.onPictureNotice(R.string.qn_paste_ink_waiting)
      return null
    }
    val source = sheet.page
    val content = InkClip.capture(source, sheet.selection.ids) ?: return null
    val copy = sheet.copySelectionAsset
    if (content.images.any { it.asset.sha256 in sheet.missingMedia || copy == null }) {
      sheet.onPictureNotice(R.string.qn_selection_share_unavailable)
      return null
    }
    val noteId = sheet.noteId
    val cache = sheet.context.cacheDir
    val access = generation
    val revocation = InkClipboard.revocation
    return {
      var file: File? = null
      var previous: Asset? = null
      try {
        SelectionPicture.render(source, content,
          valid = { generation == access && InkClipboard.revocation == revocation },
          original = { asset ->
            val target = file ?: File.createTempFile("qn-image-", ".tmp", cache).also { file = it }
            if (previous != asset) {
              runBlocking { requireNotNull(copy)(noteId, asset, target) }
              previous = asset
            }
            target
          })
      } finally { file?.delete() }
    }
  }
}

/** A photo cut and a transform can both be pending before the controls
 * recompose. Withdraw both before deciding whether to step through history. */
internal fun SelectionWork.cancelForHistory(sheet: NotebookSheet?): Boolean {
  val work = cancel()
  val cut = sheet?.commands?.cancelPendingCut() == true
  return work || cut
}
