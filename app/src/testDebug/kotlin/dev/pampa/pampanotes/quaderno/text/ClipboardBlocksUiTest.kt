package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Parcel
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.paragraphsForLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = Application::class)
class ClipboardBlocksUiTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val manager = checkNotNull(app.getSystemService(ClipboardManager::class.java))
  private val view = NotebookTextView(app)
  private val check = ParagraphStyle(list = ParagraphList.CHECKLIST, checked = true, quote = true)
  private val data = listOf(listOf("Nome", "Punti"), listOf("Marta", "20"))
  private val sample = PageText("Inizio\nFine",
    spans = listOf(TextSpan(1, 9, TextStyle(bold = true))),
    paragraphs = listOf(ParagraphSpan(0, check), ParagraphSpan(7, ParagraphStyle(lineSpacing = 150))),
    tables = listOf(TextTable("old", 6, data, false)))

  private fun shortcut(key: Int, shift: Boolean = false) {
    val meta = KeyEvent.META_CTRL_ON or if (shift) KeyEvent.META_SHIFT_ON else 0
    assertTrue(view.onKeyDown(key, KeyEvent(1, 1, KeyEvent.ACTION_DOWN, key, 0, meta)))
  }

  private fun throughParcel() {
    val parcel = Parcel.obtain()
    try {
      checkNotNull(manager.primaryClip).writeToParcel(parcel, 0)
      parcel.setDataPosition(0)
      manager.setPrimaryClip(ClipData.CREATOR.createFromParcel(parcel))
    } finally { parcel.recycle() }
  }

  /** Lotto CK · As a browser puts it: plain words, and how they are next to them. */
  @Test fun whatIsCopiedFromTheWebKeepsItsListAndItsTable() {
    val words = "Prima\nuno\ndue\nNome\tPunti\nMarta\t20"
    val html = "<p>Prima</p><ul><li><b>uno</b></li><li>due</li></ul><table><tr><th>Nome</th><th>Punti</th></tr><tr><td>Marta</td><td>20</td></tr></table>"
    manager.setPrimaryClip(ClipData.newHtmlText("pagina", words, html))
    view.bind(PageText(), false)
    shortcut(KeyEvent.KEYCODE_V)
    val result = view.pageText
    assertEquals("Prima\nuno\ndue\n", result.value)
    assertEquals(listOf(ParagraphList.BULLET, ParagraphList.BULLET), result.paragraphs.map { it.style.list })
    assertEquals(data, result.tables.single().rows)
    assertTrue(result.spans.single().style.bold)
    // Without its look they are only words, and a page which says less than its words is not believed.
    view.bind(PageText(), false)
    view.onTextContextMenuItem(android.R.id.pasteAsPlainText)
    assertEquals(words, view.pageText.value)
    manager.setPrimaryClip(ClipData.newHtmlText("pagina", words, "<p>Prima</p>"))
    view.bind(PageText(), false)
    shortcut(KeyEvent.KEYCODE_V)
    assertEquals(words, view.pageText.value)
  }

  @Test fun cutAndPasteKeepTheEditableTableAndPlainPasteIncludesTheCells() {
    view.bind(sample, false)
    view.setSelection(sample.value.length, 0)
    shortcut(KeyEvent.KEYCODE_X)
    assertEquals("", view.text.toString())
    throughParcel()
    val content = checkNotNull(manager.primaryClip).getItemAt(0)
    assertNull(content.uri)
    assertNull(content.intent)
    assertNull(content.htmlText)
    assertEquals("Inizio\nNome\tPunti\nMarta\t20\nFine", content.text.toString())
    shortcut(KeyEvent.KEYCODE_V)
    val result = view.pageText
    assertEquals(sample.value, result.value)
    assertEquals(sample.spans, result.spans)
    assertEquals(sample.paragraphs, result.paragraphs)
    assertEquals(sample.tables, result.tables.map { it.copy(id = "old") })
    assertNotEquals("old", result.tables.single().id)
    view.setSelection(0, result.value.length)
    shortcut(KeyEvent.KEYCODE_V, shift = true)
    assertEquals(content.text.toString(), view.text.toString())
    assertTrue(view.pageText.tables.isEmpty())
  }

  @Test fun theNativeMenuKeepsTabsLineBreaksEmptyCellsAndSupplementaryCharacters() {
    val first = TextTable("one", 0, listOf(listOf("a\tb", ""), listOf("tè\n🍃", "漢字")))
    val second = TextTable("two", 1, listOf(listOf("")), false)
    val original = PageText("\n\nZ", listOf(TextSpan(1, 3, TextStyle(italic = true))),
      tables = listOf(first, second))
    view.bind(original, false)
    view.setSelection(0, 3)
    assertTrue(view.onTextContextMenuItem(android.R.id.cut))
    throughParcel()
    assertTrue(view.onTextContextMenuItem(android.R.id.paste))
    assertEquals(original.value, view.pageText.value)
    assertEquals(original.tables.map { it.rows }, view.pageText.tables.map { it.rows })
    assertEquals(original.spans, view.pageText.spans)
  }

  @Test fun cuttingAcrossAnInlinePhotoLeavesTheSelectionClipboardAndPhotoAlone() {
    val original = PageText("a\nb", figures = listOf(TextFigure(1, 120, "photo")))
    view.bind(original, false)
    view.setSelection(3, 0)
    manager.setPrimaryClip(ClipData.newPlainText("", "precedente"))
    var changes = 0
    var notices = 0
    view.onChange = { changes++ }
    view.clipboardError = { notices++ }
    shortcut(KeyEvent.KEYCODE_X)
    assertEquals(original, view.pageText)
    assertEquals(3, view.selectionStart)
    assertEquals(0, view.selectionEnd)
    assertEquals(0, changes)
    assertEquals(1, notices)
    assertEquals("precedente", manager.primaryClip!!.getItemAt(0).text.toString())
  }

  @Test fun wholeParagraphsKeepTheirFormattingAcrossAnAndroidParcel() {
    val original = PageText("uno\ndue", paragraphs = listOf(
      ParagraphSpan(0, check), ParagraphSpan(4, ParagraphStyle(list = ParagraphList.NUMBERED, indent = 2), numberStart = 7),
    ))
    view.bind(original, false)
    view.setSelection(0, original.value.length)
    shortcut(KeyEvent.KEYCODE_C)
    throughParcel()
    view.bind(PageText(), false)
    shortcut(KeyEvent.KEYCODE_V)
    assertEquals(original, view.pageText)
  }

  @Test fun pastingACompleteBulletBeforeAnEmptyItemKeepsTheCheckMark() {
    val bullet = ParagraphStyle(list = ParagraphList.BULLET)
    val source = PageText("A\nB\n\nZ", paragraphs = listOf(ParagraphSpan(0, bullet), ParagraphSpan(4, check)),
      tables = listOf(TextTable(offset = 1, rows = data)))
    view.bind(source, false)
    view.setSelection(0, 2)
    shortcut(KeyEvent.KEYCODE_C)
    throughParcel()
    view.setSelection(4)
    shortcut(KeyEvent.KEYCODE_V)
    assertEquals("A\nB\nA\n\nZ", view.pageText.value)
    assertEquals(listOf(1, 5), view.pageText.tables.map { it.offset })
    assertEquals(listOf(ParagraphSpan(0, bullet), ParagraphSpan(4, bullet), ParagraphSpan(6, check)),
      view.pageText.paragraphs)
  }

  @Test fun theFirstWholeItemStillKnowsItsNumberAfterAPartialSelection() {
    val numbered = ParagraphStyle(list = ParagraphList.NUMBERED)
    val source = PageText("aa\nbb\ncc\n-\nZ", paragraphs = listOf(0, 3, 6).map { ParagraphSpan(it, numbered) })
    view.bind(source, false)
    view.setSelection(1, 6)
    shortcut(KeyEvent.KEYCODE_C)
    throughParcel()
    view.setSelection(11)
    shortcut(KeyEvent.KEYCODE_V)
    assertEquals("aa\nbb\ncc\n-\na\nbb\nZ", view.pageText.value)
    assertEquals(ParagraphSpan(13, numbered, numberStart = 2), view.pageText.paragraphs.last())
  }

  @Test fun theIncompleteLastWordRetainsTheDestinationParagraph() {
    val bullet = ParagraphStyle(list = ParagraphList.BULLET)
    val quote = ParagraphStyle(alignment = ParagraphAlignment.CENTER, quote = true)
    val source = PageText("uno\ndue\nZ", paragraphs = listOf(ParagraphSpan(0, bullet), ParagraphSpan(8, quote)))
    view.bind(source, false)
    view.setSelection(0, 5)
    shortcut(KeyEvent.KEYCODE_C)
    view.setSelection(8, 9)
    shortcut(KeyEvent.KEYCODE_V)
    assertEquals("uno\ndue\nuno\nd", view.pageText.value)
    assertEquals(listOf(ParagraphSpan(0, bullet), ParagraphSpan(8, bullet), ParagraphSpan(12, quote)),
      view.pageText.paragraphs)
  }

  @Test fun aTableThatCannotBeEditedOnThisPageDoesNotReplaceTheSelection() {
    val tall = TextTable(offset = 0, rows = List(48) { listOf("Riga $it") })
    val original = PageText("da conservare")
    view.bind(PageText("\n", tables = listOf(tall)), false)
    view.setSelection(0, 1)
    shortcut(KeyEvent.KEYCODE_C)
    throughParcel()
    val sheet = dev.pampa.pampanotes.quaderno.editor.NotebookSheet(app)
    sheet.wet.surfaceFactory = { _, _ -> null }
    sheet.bind(NotePage(text = original), dev.pampa.pampanotes.quaderno.tools.NotebookTools(), false, true)
    var warnings = 0
    sheet.editor.tableTooTall = { warnings++ }
    sheet.editor.setSelection(original.value.length, 0)
    assertTrue(sheet.editor.onTextContextMenuItem(android.R.id.paste))
    assertEquals(original, sheet.editor.pageText)
    assertEquals(original.value.length, sheet.editor.selectionStart)
    assertEquals(0, sheet.editor.selectionEnd)
    assertEquals(1, warnings)
    sheet.bind(NotePage(text = original), dev.pampa.pampanotes.quaderno.tools.NotebookTools(), false, false)
    sheet.editor.setSelection(0)
    assertTrue(sheet.editor.onTextContextMenuItem(android.R.id.paste))
    assertEquals(tall.rows, sheet.editor.pageText.tables.single().rows)
  }

  @Test fun anOrdinaryTableCaptionDoesNotInheritTheNextCheckBox() {
    val original = PageText("A\nB", paragraphs = listOf(ParagraphSpan(2, check)),
      tables = listOf(TextTable(offset = 1, rows = data)))
    for (from in 0..1) {
      view.bind(original, false)
      view.setSelection(from, 2)
      shortcut(KeyEvent.KEYCODE_X)
      shortcut(KeyEvent.KEYCODE_V)
      val result = view.pageText
      assertEquals(original.paragraphs, result.paragraphs)
      assertEquals(original.value, result.value)
      assertEquals(data, result.tables.single().rows)
    }
  }

  @Test fun aTablePastedSomewhereElseDoesNotBringTheNextCheckBoxAlong() {
    val original = PageText("A\nBB", paragraphs = listOf(ParagraphSpan(2, check)),
      tables = listOf(TextTable(offset = 1, rows = data)))
    view.bind(original, false)
    view.setSelection(1, 2)
    shortcut(KeyEvent.KEYCODE_X)
    view.setSelection(2)
    view.setSelection(1)
    shortcut(KeyEvent.KEYCODE_V)
    assertTrue(view.pageText.paragraphs.isEmpty())
    assertEquals(data, view.pageText.tables.single().rows)
  }

  @Test fun changingPagesDropsTheOldCheckMarkEvenWhenTheTextsAreIdentical() {
    val quote = ParagraphStyle(alignment = ParagraphAlignment.CENTER, quote = true)
    val from = PageText("A\nBC\nD", paragraphs = listOf(ParagraphSpan(2, check), ParagraphSpan(5, quote)),
      tables = listOf(TextTable(offset = 1, rows = data)))
    val to = PageText("C\nD", paragraphs = listOf(ParagraphSpan(2, quote)))
    val sheet = dev.pampa.pampanotes.quaderno.editor.NotebookSheet(app)
    sheet.wet.surfaceFactory = { _, _ -> null }
    val pages = listOf(NotePage(id = "a", text = from), NotePage(id = "b", text = to))
    val tools = dev.pampa.pampanotes.quaderno.tools.NotebookTools()
    sheet.bind(pages, 0, tools, false, true)
    sheet.editor.setSelection(0, 3)
    assertTrue(sheet.editor.onTextContextMenuItem(android.R.id.cut))
    assertEquals(to, sheet.editor.pageText)
    sheet.bind(pages, 1, tools, false, true)
    sheet.editor.setSelection(0)
    assertTrue(sheet.editor.onTextContextMenuItem(android.R.id.paste))
    assertEquals(from.value, sheet.editor.pageText.value)
    assertEquals(data, sheet.editor.pageText.tables.single().rows)
    assertEquals(listOf(ParagraphSpan(5, quote)), sheet.editor.pageText.paragraphs)
  }

  @Test fun aDifferentClipboardEntryAtTheSameCaretUsesItsOwnStyle() {
    val from = PageText("Ax\nB\nC", paragraphs = listOf(ParagraphSpan(3, check)),
      tables = listOf(TextTable(offset = 2, rows = data)))
    val quote = ParagraphStyle(alignment = ParagraphAlignment.CENTER, quote = true)
    val replacement = PageText("c\nnuovo", paragraphs = listOf(ParagraphSpan(2, quote)),
      tables = listOf(TextTable(offset = 1, rows = data)))
    view.bind(from, false)
    view.setSelection(1, 4)
    shortcut(KeyEvent.KEYCODE_X)
    assertEquals("A\nC", view.pageText.value)
    val other = NotebookTextView(app)
    other.bind(replacement, false)
    other.setSelection(0, other.length())
    assertTrue(other.onTextContextMenuItem(android.R.id.copy))
    shortcut(KeyEvent.KEYCODE_V)
    assertEquals("Ac\nnuovo\nC", view.pageText.value)
    assertEquals(listOf(ParagraphSpan(3, quote)), view.pageText.paragraphs)
  }

  @Test fun aCutAcrossAnOrdinaryLineBreakRestoresTheNextParagraphAtTheSameCaret() {
    val src = PageText("uno\ndue\ntre\nZ", paragraphs = listOf(ParagraphSpan(4, check),
      ParagraphSpan(8, ParagraphStyle(quote = true)), ParagraphSpan(12, ParagraphStyle(list = ParagraphList.BULLET))))
    for ((start, end) in listOf(0 to 4, 2 to 4, 2 to 5, 5 to 9, 7 to 9)) {
      view.bind(src, false)
      view.setSelection(end, start)
      shortcut(KeyEvent.KEYCODE_X)
      shortcut(KeyEvent.KEYCODE_V)
      assertEquals("$start..$end", src, view.pageText)
    }
  }

  @Test fun aListThatJoinsAnExistingSentenceKeepsTheNextVisibleNumber() {
    val numbered = ParagraphStyle(list = ParagraphList.NUMBERED)
    val src = PageText("aa\nbb\ncc\n-\nXY\nFin", paragraphs = listOf(ParagraphSpan(0, numbered, numberStart = 7),
      ParagraphSpan(3, numbered), ParagraphSpan(6, numbered)), tables = listOf(TextTable(offset = 5, rows = data)))
    view.bind(src, false)
    view.setSelection(0, 9)
    shortcut(KeyEvent.KEYCODE_C)
    throughParcel()
    view.setSelection(12, 13)
    shortcut(KeyEvent.KEYCODE_V)
    assertEquals(listOf(7, 8, 9, 8, 9), view.pageText.paragraphsForLayout().map { it.number })
  }
}
