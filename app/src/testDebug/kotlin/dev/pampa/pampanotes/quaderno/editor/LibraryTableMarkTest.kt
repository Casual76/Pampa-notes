package dev.pampa.pampanotes.quaderno.editor

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.os.Looper
import android.view.View.MeasureSpec
import android.view.inputmethod.InputMethodManager
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.ui.R as EngineR
import dev.pampa.pampanotes.core.quaderno.editing.textMatchAt
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.text.TextTableRenderer
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class LibraryTableMarkTest {
  private val sheet = NotebookSheet(ApplicationProvider.getApplicationContext<Application>())
  private val editor = sheet.editor
  private val cell = "eco\n".repeat(26) + "🍐 blu ambra fine"
  private val start = cell.indexOf("ambra")
  private val rows = listOf(listOf("uno", "due", "tre"), listOf("ambra", "", cell))
  private val text = PageText("ambra verde\nancora\nfine", tables = listOf(
    TextTable("prima", 11, rows), TextTable("seconda", 18, rows),
  ))
  private val page = NotePage(id = "p", width = 901f, height = 5300f, text = text)
  private val pen = NotebookTools()

  private fun layout(width: Int = 720, height: Int = 420) {
    sheet.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, width, height)
  }

  private fun mark() = sheet.readingMark.visitCell(page.id, text, "seconda", 1, 2, start, start + 5, Color.RED)

  private fun measure(table: TextTable) = TextTableRenderer.measure(table, editor.width - editor.paddingLeft - editor.paddingRight,
    editor.resources.getFont(EngineR.font.inter_regular), editor.resources.getFont(EngineR.font.inter_bold), sheet.dark)

  // Calcolo indipendente dal codice di visita, a partire dalla griglia effettivamente disegnata.
  private fun wordOnPage(): RectF {
    val table = text.tables.last()
    val grid = measure(table)
    val bounds = requireNotNull(TextTableRenderer.boundsOf(editor.layout!!, table, grid.width))
    val lines = grid.layouts[1][2]
    val line = lines.getLineForOffset(start)
    val x = editor.totalPaddingLeft + grid.colWidths[0] + grid.colWidths[1] + 12
    val y = editor.totalPaddingTop + bounds.top + 14 + grid.rowHeights[0] + 8
    return RectF(x + lines.getPrimaryHorizontal(start), y + lines.getLineTop(line),
      x + lines.getPrimaryHorizontal(start + 5), y + lines.getLineBottom(line))
  }

  private fun pixels(): IntArray {
    val bitmap = Bitmap.createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888)
    sheet.draw(Canvas(bitmap))
    return IntArray(sheet.width * sheet.height).also {
      bitmap.getPixels(it, 0, sheet.width, 0, 0, sheet.width, sheet.height)
      bitmap.recycle()
    }
  }

  private fun wordOnScreen(): RectF {
    assertTrue(sheet.readingMark.visible)
    val expected = wordOnPage()
    sheet.pageMatrix().mapRect(expected)
    assertTrue("Parola fuori vista $expected", RectF(0f, 0f, sheet.width.toFloat(), sheet.height.toFloat()).contains(expected))
    return expected
  }

  private fun assertWordPainted() {
    val expected = wordOnScreen()
    val marked = pixels()
    sheet.readingMark.clear()
    val plain = pixels()
    val changed = Rect()
    for (i in marked.indices) {
      if (marked[i] == plain[i]) continue
      val x = i % sheet.width
      val y = i / sheet.width
      changed.union(x, y, x + 1, y + 1)
    }
    assertEquals(expected.left, changed.left.toFloat(), 2f)
    assertEquals(expected.top, changed.top.toFloat(), 2f)
    assertEquals(expected.right, changed.right.toFloat(), 2f)
    assertEquals(expected.bottom, changed.bottom.toFloat(), 2f)
    val center = changed.centerY() * sheet.width + changed.centerX()
    assertTrue(Color.red(marked[center]) > Color.green(marked[center]))
  }

  @Test fun readingScrollsToTheWordInTheSecondTable() {
    sheet.readingOnly = true
    sheet.bind(page, pen, dark = false, paginated = true)
    mark()
    layout()
    assertWordPainted()
    mark()
    layout(width = 460, height = 750)
    assertWordPainted()
    assertEquals(page, sheet.page)
  }

  @Test fun writingShowsTheCellWithoutChangingTools() {
    val ink = PenStroke(id = "ink", points = InkPoints.Builder().apply {
      add(120f, 80f, 0)
      add(160f, 90f, 10)
    }.build())
    val target = page.copy(strokes = listOf(ink))
    val pages = listOf(NotePage(width = 1200f), target, NotePage())
    sheet.bind(pages, 1, pen, dark = true, paginated = true)
    layout()
    assertTrue(sheet.strip.continuous)
    sheet.selectWhenShown(setOf(ink.id))
    sheet.restore(SheetPoint(60.0, 140.0), 2.75)
    sheet.onChange = { fail("La ricerca non modifica la pagina") }
    sheet.onActivePage = { fail("Il salto non cambia pagina") }
    sheet.onEditTable = { _, _ -> fail("Apertura indesiderata della tabella") }
    mark()
    assertEquals(2.75, sheet.transform!!.zoom, 0.0)
    assertEquals(1, sheet.activeIndex)
    assertEquals(setOf(ink.id), sheet.selectedObjects()!!.first)
    assertSame(pen, sheet.tools)
    assertFalse(editor.hasFocus())
    assertSame(target, sheet.page)
    assertWordPainted()
  }

  @Test fun libraryBodyWorksInWritingWhileLocalFindKeepsItsContract() {
    sheet.bind(page, pen, dark = false, paginated = false)
    layout()
    val hit = requireNotNull(page.textMatchAt(0, 0, 5))
    sheet.readingMark.visit(hit, Color.RED)
    assertFalse(sheet.readingMark.visible)
    mark()
    sheet.readingMark.visit(hit, Color.RED, fromLibrary = true)
    assertTrue(sheet.readingMark.visible)
    val body = pixels()
    sheet.readingMark.clear()
    val plain = pixels()
    val table = requireNotNull(TextTableRenderer.boundsOf(editor.layout!!, text.tables.first(), editor.layout!!.width))
    val limit = sheet.pageToScreen(SheetPoint(0.0, editor.totalPaddingTop + table.top.toDouble())).y
    assertTrue(body.indices.any { body[it] != plain[it] })
    assertFalse(body.indices.any { it / sheet.width > limit + 1 && body[it] != plain[it] })
    sheet.readingOnly = true
    sheet.readingMark.visit(hit, Color.RED)
    layout()
    assertTrue(sheet.readingMark.visible)
  }

  @Test fun keyboardStaysHiddenWithOrWithoutAnExistingEditorFocusAndSelection() {
    val activity = Robolectric.buildActivity(Activity::class.java).setup()
    try {
      activity.get().setContentView(sheet)
      sheet.requestFocus()
      val ime = requireNotNull(sheet.context.getSystemService(InputMethodManager::class.java))
      val visibility = shadowOf(ime)
      val typing = NotebookTools(selected = EditorTool.TEXT)
      sheet.bind(listOf(page), 0, typing, dark = true, paginated = true, fromLibrary = true)
      val looper = shadowOf(Looper.getMainLooper())
      looper.idle()
      assertFalse(editor.hasFocus())
      assertFalse(visibility.isSoftInputVisible)
      sheet.onChange = { fail("La visita ha modificato la nota") }
      for (focused in listOf(false, true)) {
        if (focused) assertTrue(editor.focusForTyping(false))
        editor.setSelection(9, 2)
        looper.idle()
        layout()
        val before = editor.selectionStart to editor.selectionEnd
        assertEquals(setOf(2, 9), setOf(before.first, before.second))
        mark()
        looper.idle()
        wordOnScreen()
        assertSame(typing, sheet.tools)
        assertEquals(focused, editor.hasFocus())
        assertFalse(visibility.isSoftInputVisible)
        assertEquals(before, editor.selectionStart to editor.selectionEnd)
        assertEquals(text, editor.pageText)
        sheet.readingMark.visit(page.textMatchAt(0, 0, 5)!!, Color.BLUE, fromLibrary = true)
        looper.idle()
        assertTrue(sheet.readingMark.visible)
        assertEquals(focused, editor.hasFocus())
        assertFalse(visibility.isSoftInputVisible)
        assertEquals(before, editor.selectionStart to editor.selectionEnd)
      }
      editor.setSelection(0)
      assertFalse(sheet.readingMark.visible)
    } finally {
      activity.pause().stop().destroy()
    }
  }

  @Test fun opaqueTapeStillCoversTheHighlightAndRevealingItShowsTheWord() {
    sheet.reducedMotion = true
    sheet.bind(page, pen, false, true)
    layout()
    val word = wordOnPage()
    val tape = PenStroke("t", Brush.TAPE, Color.BLUE, 72f, InkPoints.Builder().apply {
      add(word.left - 32f, word.centerY(), 0)
      add(word.right + 32f, word.centerY(), 20)
    }.build())
    sheet.bind(page.copy(strokes = listOf(tape)), pen, false, true)
    mark()
    assertTrue(sheet.readingMark.visible)
    assertTrue(sheet.study.revealed.isEmpty())
    val covered = pixels()
    sheet.readingMark.clear()
    assertArrayEquals(covered, pixels())
    sheet.study.revealAll()
    mark()
    assertWordPainted()
  }

  @Test fun staleIdsSourceAndInvalidLocalOffsetsNeverMoveOrPaint() {
    sheet.readingOnly = true
    sheet.bind(page, pen, false, true)
    layout()
    val before = sheet.transform
    val otherRows = listOf(rows.first(), listOf("ambra", "", cell.replace("ambra", "viola")))
    val changed = text.copy(tables = listOf(text.tables.first(), text.tables.last().copy(rows = otherRows)))
    fun reject(id: String = page.id, source: PageText = text, table: String = "seconda",
               row: Int = 1, column: Int = 2, from: Int = start, to: Int = start + 5) {
      sheet.readingMark.visitCell(id, source, table, row, column, from, to, Color.RED)
      assertFalse(sheet.readingMark.visible)
      assertSame(before, sheet.transform)
    }
    reject(id = "altra")
    reject(source = changed)
    reject(source = text.copy(value = text.value.replace("verde", "rossa")))
    reject(table = "assente")
    reject(row = -1)
    reject(column = 3)
    reject(from = -1)
    reject(from = start + 5)
    reject(to = cell.length + 1)
    reject(from = cell.indexOf("🍐") + 1)
    sheet.requestLayout()
    mark()
    sheet.bind(page.copy(text = changed), pen, false, true)
    layout()
    assertFalse(sheet.readingMark.visible)
    sheet.bind(page, pen, false, true)
    layout()
    mark()
    assertTrue(sheet.readingMark.visible)
    sheet.bind(page.copy(id = "p2"), pen, false, true)
    assertFalse(sheet.readingMark.visible)
  }

  @Test fun editsModeAndNoteChangesRetireTheMarkEvenWithTheSamePageId() {
    sheet.bind(page, pen, false, false)
    layout()
    mark()
    assertTrue(sheet.readingMark.visible)
    sheet.noteId = "altra"
    assertFalse(sheet.readingMark.visible)
    mark()
    assertTrue(sheet.readingMark.visible)
    sheet.readingOnly = true
    assertFalse(sheet.readingMark.visible)
    sheet.readingOnly = false
    layout()
    mark()
    assertTrue(sheet.readingMark.visible)
    editor.text.replace(0, 5, "viola")
    assertFalse(sheet.readingMark.visible)
    assertEquals("viola", sheet.page.text.value.take(5))
    mark()
    layout()
    assertFalse(sheet.readingMark.visible)
  }

  @Test fun truncatedWordOnlyOutlinesItsOwnVisibleCellAndNeverTheFollowingRow() {
    val tail = "\n".repeat(1600) + "ambra"
    val table = TextTable("grande", 0, List(5) { listOf(tail) })
    val source = PageText("\ndopo", tables = listOf(table))
    sheet.bind(page.copy(text = source, height = 140000f), pen, false, false)
    layout()
    val grid = measure(table)
    assertEquals(120000, grid.totalHeight)
    var y = 14
    val cut = grid.rowHeights.indices.first { r ->
      y += grid.rowHeights[r]
      y > grid.totalHeight - 14
    }
    fun visit(row: Int) = sheet.readingMark.visitCell(page.id, source, table.id, row, 0, 1600, 1605, Color.RED)
    visit(cut)
    assertTrue(sheet.readingMark.visible)
    val outline = pixels()
    sheet.readingMark.clear()
    val normal = pixels()
    val changed = outline.indices.filter { outline[it] != normal[it] }
    assertTrue(changed.isNotEmpty())
    val top = changed.first() / sheet.width
    assertFalse(changed.any { it / sheet.width > top + 5 && it % sheet.width in 100..620 })
    val before = sheet.transform
    visit(cut + 1)
    assertFalse(sheet.readingMark.visible)
    assertSame(before, sheet.transform)
  }

  @Test fun continuousStripNeverProjectsAnOverflowingTableOntoTheNextPage() {
    sheet.bind(listOf(page.copy(height = 620f), NotePage()), 0, pen, false, true)
    layout()
    val before = sheet.transform
    mark()
    assertFalse(sheet.readingMark.visible)
    assertSame(before, sheet.transform)
    sheet.readingMark.visit(page.textMatchAt(0, 19, 23)!!, Color.BLUE, fromLibrary = true)
    assertFalse(sheet.readingMark.visible)
    assertSame(before, sheet.transform)
  }

  @Test fun theWholeWordRemainsVisibleWhenItFitsAtTheChosenZoom() {
    val word = "WWWWWWW"
    val line = "normale normale $word dopo"
    val target = page.copy(text = PageText(line))
    sheet.bind(target, pen, false, false)
    layout()
    sheet.restore(SheetPoint(410.0, 140.0), 2.75)
    val offset = line.indexOf(word)
    sheet.readingMark.visit(requireNotNull(target.textMatchAt(0, offset, offset + word.length)), Color.RED, true)
    val path = android.graphics.Path()
    requireNotNull(editor.layout).getSelectionPath(offset, offset + word.length, path)
    val bounds = RectF()
    path.computeBounds(bounds, true)
    bounds.offset(editor.totalPaddingLeft.toFloat(), editor.totalPaddingTop.toFloat())
    sheet.pageMatrix().mapRect(bounds)
    assertTrue(bounds.width() < sheet.width)
    assertTrue(bounds.toString(), bounds.left >= 0f && bounds.right <= sheet.width)
  }
}
