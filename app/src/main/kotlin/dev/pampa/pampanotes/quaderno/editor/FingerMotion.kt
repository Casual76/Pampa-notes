package dev.pampa.pampanotes.quaderno.editor

import dev.pampa.pampanotes.core.quaderno.input.SheetTransform
import dev.pampa.pampanotes.core.quaderno.model.NotePage

/** A third finger may arrive after a valid pinch, just as a second may arrive
 * after a pan. Each rejected contact retracts only the motion it took part in. */
internal class FingerMotion(private val sheet: NotebookSheet) {
  // Android uses a 32-bit mask of pointer ids. Array indices in the events can change.
  private val frames = arrayOfNulls<SheetTransform>(32)
  private val order = IntArray(frames.size)
  private var added = 0
  private var last: SheetTransform? = null
  private var source: NotePage? = null
  private var preview: NotePage? = null
  private var pull = 0.0

  fun begin(id: Int) {
    clear()
    contact(id)
    last = sheet.transform
  }

  fun contact(id: Int) {
    if (id !in frames.indices) return
    frames[id] = sheet.transform
    order[id] = ++added
  }

  fun beforeMoving(view: SheetTransform) {
    if (view === last) return
    // A resize or external jump supersedes the earlier position.
    for (i in frames.indices) if (frames[i] != null) frames[i] = view
  }

  fun afterMoving() {
    last = sheet.transform
  }

  fun withdraw(ids: Int, followPage: Boolean = true) {
    if (added == 0 || last !== sheet.transform) return
    var which = -1
    for (i in frames.indices) {
      if (ids and (1 shl i) != 0 && frames[i] != null && (which < 0 || order[i] < order[which])) which = i
    }
    if (which == -1) return
    val original = frames[which] ?: return
    if (original !== last) {
      sheet.display(original, fromScroll = followPage)
      last = sheet.transform
    }
  }

  // Pulling beyond the bottom normally grows the document. Show the extra
  // paper while moving, but do not save it until the contact is accepted.
  fun pan(view: SheetTransform, dx: Double, dy: Double, canExtend: Boolean, slop: Int): SheetTransform {
    val moved = view.panBy(dx, dy)
    if (!canExtend || sheet.paginated || dy >= 0.0 || moved.origin.y != view.origin.y ||
      view.origin.y + view.sheetHeight * view.scale > view.viewport.heightPx + 1) {
      pull = 0.0
      return moved
    }
    pull += dy
    if (-pull <= slop) return moved
    val longer = sheet.extendAt(view.sheetHeight)
    if (longer.height <= view.sheetHeight) return moved
    source = sheet.page
    preview = longer
    val distance = pull
    pull = 0.0
    return view.withSheetHeight(longer.height.toDouble()).panBy(dx, distance)
  }

  fun paperForDrawing(page: NotePage) = if (page === source) preview ?: page else page

  fun commitPull() {
    val longer = preview ?: return
    if (source !== sheet.page || last !== sheet.transform) return
    sheet.change(longer)
    if (sheet.page.height >= longer.height) {
      source = null
      preview = null
    }
  }

  // An external zoom can inherit the provisional height. Bound it before
  // installing the matrix for the text and the ink, not during that update.
  fun onPaper(view: SheetTransform): SheetTransform {
    val paper = preview ?: return view
    if (sheet.paginated || sheet.page.id != paper.id || view.sheetHeight != paper.height.toDouble()) return view
    val height = maxOf(sheet.page.height.toDouble(), sheet.editor.measuredHeight.toDouble())
    if (height >= view.sheetHeight) return view
    val reduced = view.withSheetHeight(height)
    // The old centre can be in the discarded area. Persist the point now
    // visible at the centre, so a later extension cannot move the reader.
    return if (reduced.readingPoint.y <= height) reduced else reduced.withSheetHeight(height)
  }

  fun abandonPull() {
    pull = 0.0
    if (preview == null) return
    val view = sheet.transform
    val paper = view?.let { onPaper(it) }
    // A second finger can land on the extra paper. Its withdrawal must not
    // restore an extent which no longer exists in the document.
    for (i in frames.indices) frames[i]?.let { frames[i] = onPaper(it) }
    preview = null
    source = null
    if (paper != null && paper !== view) {
      sheet.display(paper, fromScroll = true)
      last = sheet.transform
    }
  }

  fun accept() {
    if (added != 0) frames.fill(null)
    added = 0
  }

  fun clear() {
    abandonPull()
    accept()
    last = null
  }
}
