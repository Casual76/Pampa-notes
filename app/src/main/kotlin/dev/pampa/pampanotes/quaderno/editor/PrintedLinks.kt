package dev.pampa.pampanotes.quaderno.editor

import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.pdfTurns
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.quaderno.media.PrintedLink
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** How the sheet reads where the pages of its [note] lead to. The answer is for the finger, on the main thread. */
internal fun CoroutineScope.printedLinks(pdf: NotebookPdfReader, note: () -> NotebookDocument): (NotePage, (List<PrintedLink>) -> Unit) -> Job =
  { page, done ->
    launch(Dispatchers.Main) {
      done(try { pdf.links(note(), page.id) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() })
    }
  }

/** Lotto DO · The index of a handout, its references and its addresses, touched where they are printed. */
internal class PrintedLinks(private val sheet: NotebookSheet) {
  private var request: Job? = null
  private var found: (() -> Unit)? = null
  private var waiting = false
  private val go = Runnable {
    waiting = false
    found?.invoke()
  }

  /** The next contact is about something else. */
  fun forget() {
    request?.cancel()
    request = null
    found = null
    waiting = false
    sheet.removeCallbacks(go)
  }

  /** What is printed at [at] leads somewhere, unless a photo is over it. Not before [wait]: the touch can be the first of two. */
  fun follow(at: ScreenPoint, wait: Long = 0L) {
    forget()
    val read = sheet.readLinks ?: return
    val slot = sheet.slotAtScreen(at) ?: return
    val page = sheet.pages[slot.index]
    val pdf = page.pdf ?: return
    val point = sheet.screenToPage(at, slot)
    if (pdf.asset.sha256 in sheet.missingMedia || page.images.any { it.contains(point) }) return
    val view = sheet.transform ?: return
    val open = sheet.page.id
    val typing = sheet.editor.isFocused
    if (wait > 0L) {
      waiting = true
      sheet.postDelayed(go, wait)
    }
    val reach = sheet.resources.displayMetrics.density * REACH_DP / sheet.pageScale(slot)
    request = read(page) { links ->
      request = null
      val hit = links.map { it to it.distance(point.x, point.y, page) }.filter { it.second <= reach }
        // Of two on the same words, the smaller one is the one which was meant.
        .minWithOrNull(compareBy<Pair<PrintedLink, Double>>({ it.second }, { it.first.area.run { width * height } }))?.first
      if (hit != null) found = {
        found = null
        // The PDF can have been slow: whoever has moved the sheet, opened a panel or gone to write in the meantime stays there.
        val now = sheet.pages.indexOfFirst { it.id == page.id && it.pdf == pdf && it.pdfTurns == page.pdfTurns }
        val still = sheet.page.id == open && sheet.transform?.let { it.zoom == view.zoom && it.origin == view.origin } == true
        if (now >= 0 && still && sheet.hasWindowFocus() && !sheet.noteClosed() && !sheet.writesElsewhere() && typing == sheet.editor.isFocused) {
          // Whoever goes back comes to the page which was touched.
          if (now != sheet.activeIndex) sheet.activatePage(now, notifySession = true)
          sheet.onPrintedLink(hit)
        }
      }
      if (!waiting) found?.invoke()
    }
  }

  private fun PrintedLink.distance(x: Double, y: Double, page: NotePage): Double {
    fun out(at: Double, from: Float, to: Float, side: Float) = max(0.0, max(from * side - at, at - to * side))
    return max(out(x, area.left, area.right, page.width), out(y, area.top, area.bottom, page.height))
  }

  private companion object {
    /** The lines of an index are thin, and close to each other. */
    const val REACH_DP = 8f
  }
}
