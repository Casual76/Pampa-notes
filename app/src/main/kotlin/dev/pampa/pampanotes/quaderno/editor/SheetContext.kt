package dev.pampa.pampanotes.quaderno.editor

import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import dev.pampa.pampanotes.core.quaderno.aria.TextRange
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.quaderno.aria.AriaFocus
import dev.pampa.pampanotes.quaderno.tools.EditorTool

internal fun NotebookSheet.ariaFocus(): AriaFocus {
  editor.finishEditing()
  val text = page.text.value
  selectedObjects()?.let { (objects, bounds) ->
    val padding = 8f
    bounds.inset(-padding, -padding)
    val area = if (bounds.intersect(0f, 0f, page.width, page.height)) {
      SheetArea(bounds.left.toDouble(), bounds.top.toDouble(), bounds.right.toDouble(), bounds.bottom.toDouble())
    } else null
    return AriaFocus(page.id, null, area, null, text, objects)
  }
  val start = minOf(editor.selectionStart, editor.selectionEnd)
  val end = maxOf(editor.selectionStart, editor.selectionEnd)
  if (tools.selected == EditorTool.TEXT && start in 0 until end && end <= text.length) {
    return AriaFocus(page.id, TextRange(start, end), null, null, text)
  }
  val view = transform
  if (paginated || view == null) return AriaFocus(page.id, null, null, null, text)
  val origin = view.toSheet(ScreenPoint(0.0, 0.0))
  val corner = view.toSheet(ScreenPoint(width.toDouble(), height.toDouble()))
  val left = origin.x.coerceAtLeast(0.0)
  val top = origin.y.coerceAtLeast(0.0)
  val right = minOf(corner.x, page.width.toDouble())
  val bottom = minOf(corner.y, page.height.toDouble())
  if (left >= right || top >= bottom) return AriaFocus(page.id, null, null, null, text)
  val area = SheetArea(left, top, right, bottom)
  val layout = editor.layout
  val first = top.toInt() - editor.totalPaddingTop
  val last = bottom.toInt() - editor.totalPaddingTop - 1
  val visible = if (layout != null && layout.text.length == text.length && first < layout.height && last >= 0) {
    val from = layout.getLineStart(layout.getLineForVertical(first.coerceAtLeast(0)))
    val to = layout.getLineEnd(layout.getLineForVertical(last.coerceAtMost(layout.height - 1)))
    if (from < to) TextRange(from, to) else null
  } else null
  return AriaFocus(page.id, null, area, visible, text)
}
