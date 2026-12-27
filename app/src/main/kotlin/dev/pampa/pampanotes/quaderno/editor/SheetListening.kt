package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import androidx.core.graphics.withMatrix
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Region
import java.text.BreakIterator
import java.util.Locale
import android.graphics.RectF
import android.text.Layout
import android.view.MotionEvent
import android.view.ViewConfiguration
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import dev.pampa.pampanotes.core.quaderno.timeline.WritingMoment
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import kotlin.math.hypot

internal class SheetListening(private val sheet: NotebookSheet) {
  var index: ListeningIndex? = null
  var currentDocument: (() -> NotebookDocument)? = null
  var onJump: (List<AudioAnchor>) -> Unit = {}
  var onPan: () -> Unit = {}
  private class Tap(val point: ScreenPoint, val noteId: String, val page: NotePage?)
  private var tap: Tap? = null
  private val slop = ViewConfiguration.get(sheet.context).scaledTouchSlop
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val highlight = RectF()
  private val textHighlight = Path()
  private var active: WritingMoment? = null

  fun cancelTap() { tap = null }

  /** L16 · Verifica senza effetti collaterali se un tocco su [point] colpisce un'ancora audio durante la riproduzione. */
  fun hitsAnchorAt(point: ScreenPoint): Boolean = choicesAt(point).isNotEmpty()

  private fun choicesAt(point: ScreenPoint, down: Tap? = null): List<AudioAnchor> {
    if (index == null && currentDocument == null) return emptyList()
    if (sheet.transform == null) return emptyList()
    val slot = sheet.slotAtScreen(point) ?: return emptyList()
    val page = sheet.pages[slot.index]
    // Rebuilding an index under a stationary finger is fine. Replacing the
    // word or page under it must not redirect a tap already in progress.
    if (down != null && (down.noteId != sheet.noteId || down.page !== page)) return emptyList()
    val current = currentDocument?.invoke()
    if (current != null) {
      val live = current.pages.getOrNull(slot.index) ?: return emptyList()
      if (current.draft != null || live.id != page.id || live.strokes !== page.strokes ||
          live.text != page.text) return emptyList()
    }
    val at = sheet.screenToPage(point, slot)
    val x = at.x.toFloat()
    val y = at.y.toFloat()
    val radius = 14.0 * sheet.resources.displayMetrics.density / sheet.pageScale(slot)
    val textAt = if (page.text.anchors.isEmpty()) null
    else if (page.id == sheet.page.id) textPosition(x, y)
    else {
      sheet.staticLayoutFor(page)?.let {
        textPosition(it, NotebookTextView.MARGIN, NotebookTextView.MARGIN, x, y)
      }
    }
    return ListeningIndex.tapOnSheet(index, page, current?.recordings, x, y, radius.toFloat(), textAt) {
      sheet.strokesNear(page, at.x - radius, at.y - radius, at.x + radius, at.y + radius)
    }
  }

  fun input(event: MotionEvent) {
    if (index == null && currentDocument == null) {
      tap = null
      return
    }
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        if (!sheet.readingOnly && (event.isStylus(0) || sheet.tools.selected == EditorTool.TEXT || sheet.tools.drawWithFinger)) {
          tap = null
          onPan()
        } else {
          val start = ScreenPoint(event.x.toDouble(), event.y.toDouble())
          val page = sheet.slotAtScreen(start)?.let { sheet.pages[it.index] }
          tap = Tap(start, sheet.noteId, page)
        }
      }
      MotionEvent.ACTION_CANCEL -> tap = null
      MotionEvent.ACTION_POINTER_DOWN -> {
        tap = null
        onPan()
      }
      MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
        val down = tap ?: return
        val point = down.point
        if (hypot(event.x - point.x, event.y - point.y) > slop) {
          tap = null
          onPan()
        } else if (event.actionMasked == MotionEvent.ACTION_UP) {
          tap = null
          if (event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()) return
          val anchors = choicesAt(point, down)
          if (anchors.isNotEmpty()) onJump(anchors)
        }
      }
    }
  }

  internal fun textPosition(x: Float, y: Float): Int? {
    val editor = sheet.editor
    val layout = editor.layout ?: return null
    return textPosition(layout, editor.totalPaddingLeft, editor.totalPaddingTop, x, y)
  }

  private fun textPosition(layout: Layout, padLeft: Int, padTop: Int, x: Float, y: Float): Int? {
    val localX = x - padLeft
    val localY = y - padTop
    if (localY < 0f || localY >= layout.height) return null
    val line = layout.getLineForVertical(localY.toInt())
    if (localX < layout.getLineLeft(line) || localX > layout.getLineRight(line)) return null
    val end = layout.getLineVisibleEnd(line)
    if (end <= layout.getLineStart(line)) return null
    val offset = layout.getOffsetForHorizontal(line, localX).coerceAtMost(end)
    val chars = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(layout.text.toString()) }
    val shape = Path()
    val clipped = Region(0, 0, layout.width, layout.height)
    val area = Region()
    val candidates = listOf(offset, chars.preceding(offset))
    for (start in candidates) {
      if (start !in layout.getLineStart(line) until end || !chars.isBoundary(start)) continue
      val next = chars.following(start)
      if (next <= start) continue
      layout.getSelectionPath(start, next, shape)
      area.setPath(shape, clipped)
      if (area.contains(localX.toInt(), localY.toInt())) return start
    }
    return null
  }

  fun follow(moment: WritingMoment?, tint: Int) {
    // H3 · Se la pagina attiva è appena cambiata verso `moment.pageId` con `highlight` ancora vuoto, non uscire subito.
    val needsLocateNow = moment != null && highlight.isEmpty && moment.pageId == sheet.page.id
    if (moment == active && paint.color == tint && !needsLocateNow) return
    active = moment
    paint.color = tint
    highlight.setEmpty()
    textHighlight.rewind()
    if (moment != null && moment.pageId == sheet.page.id) {
      if (moment.strokeId != null || !sheet.isLayoutRequested) locate(moment)
      else sheet.post { if (moment == active && highlight.isEmpty) locate(moment) }
    }
    sheet.invalidate()
  }

  fun laidOut() {
    val current = active ?: return
    if (current.pageId == sheet.page.id && highlight.isEmpty) locate(current)
  }

  private fun locate(moment: WritingMoment) {
    if (moment.pageId != sheet.page.id) return
    val view = sheet.transform ?: return
    if (moment.strokeId != null) {
      val stroke = sheet.page.strokes.firstOrNull { it.id == moment.strokeId } ?: return
      val points = stroke.points
      highlight.set(points.x(0), points.y(0), points.x(0), points.y(0))
      for (i in 1 until points.size) highlight.union(points.x(i), points.y(i))
      highlight.inset(-stroke.width, -stroke.width)
    } else {
      val editor = sheet.editor
      val layout = editor.layout ?: return
      val start = moment.textStart ?: return
      val end = moment.textEnd ?: return
      if (start !in 0 until end || end > editor.length() || end > layout.text.length) return
      layout.getSelectionPath(start, end, textHighlight)
      textHighlight.offset(editor.totalPaddingLeft.toFloat(), editor.totalPaddingTop.toFloat())
      textHighlight.computeBounds(highlight, true)
    }
    val scale = sheet.pageScale()
    val margin = (6 * sheet.resources.displayMetrics.density / scale).toFloat()
    highlight.inset(-margin, -margin)
    val pos = sheet.pageToScreen(dev.pampa.pampanotes.core.quaderno.input.SheetPoint(
      highlight.centerX().toDouble(), highlight.top.toDouble()))
    val x = pos.x
    val y = pos.y
    val dx = if (x !in sheet.width * .08..sheet.width * .92) sheet.width * .5 - x else 0.0
    val dy = if (y !in sheet.height * .08..sheet.height * .85) sheet.height * .35 - y else 0.0
    if ((dx != 0.0 || dy != 0.0) && !sheet.isBusyWriting()) sheet.display(view.panBy(dx, dy))
    sheet.invalidate()
  }

  fun draw(canvas: Canvas, matrix: Matrix) {
    if (highlight.isEmpty || active?.pageId != sheet.page.id) return
    val original = paint.alpha
    paint.alpha = 54
    if (!textHighlight.isEmpty) {
      canvas.withMatrix(matrix) { drawPath(textHighlight, paint) }
    } else {
      val frame = RectF()
      matrix.mapRect(frame, highlight)
      val radius = sheet.resources.displayMetrics.density * 6f
      canvas.drawRoundRect(frame, radius, radius, paint)
    }
    paint.alpha = original
  }
}
