package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TableEdits
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import org.junit.Assert.*
import org.junit.Test

/** Lotto BS · What is typed under a title, and the rows and columns of a table in the middle and not only at the end. */
class LottoBSTextTest {
  private fun PageTextEditor.type(text: String) = text.forEach { c -> replace(selectionEnd, selectionEnd, c.toString()) }
  private fun PageTextEditor.presets() = page.value.split('\n').runningFold(0) { at, line -> at + line.length + 1 }
    .zip(page.value.split('\n')).filter { it.second.isNotEmpty() }.map { (at, _) -> select(at, at + 1); formatting.preset }

  @Test fun underATitleTheBodyBegins() {
    for (title in listOf(TextPreset.TITLE, TextPreset.SUBTITLE, TextPreset.HEADING_3)) {
      val editor = PageTextEditor(PageText())
      editor.applyPreset(title)
      editor.type("Ottica\n")
      assertEquals("the bar says it before the first letter", TextPreset.BODY, editor.formatting.preset)
      editor.type("La luce\nva dritta")
      assertEquals(listOf(title, TextPreset.BODY, TextPreset.BODY), editor.presets())
    }
  }

  @Test fun aTitleOnTwoLinesAndOneCutInTwoStayTitles() {
    val editor = PageTextEditor(PageText())
    editor.applyPreset(TextPreset.TITLE)
    editor.type("Ottica\n")
    // Chosen again it is a choice, and it lasts.
    editor.applyPreset(TextPreset.TITLE)
    editor.type("geometrica")
    assertEquals(listOf(TextPreset.TITLE, TextPreset.TITLE), editor.presets())
    // An Enter in the middle of the words leaves them as they were.
    editor.select(3, 3)
    editor.type("\n")
    assertEquals(TextPreset.TITLE, editor.presets()[1])
    assertEquals("Ott\nica\ngeometrica", editor.page.value)
  }

  @Test fun wordsMadeLargeOnPurposeGoOnLarge() {
    val editor = PageTextEditor(PageText())
    editor.format { it.copy(fontSize = 60f) }
    editor.type("Grande\nancora")
    editor.select(8, 9)
    assertEquals(60f, editor.formatting.style.fontSize)
  }

  private val rows = listOf(listOf("a", "b"), listOf("c", "d"), listOf("e", "f"))

  @Test fun rowsAndColumnsChangeWhereTheyAre() {
    assertEquals(listOf("a", "", "c", "e"), TableEdits.insertRow(rows, 1).map { it[0] })
    assertEquals(listOf("", "a", "c", "e"), TableEdits.insertRow(rows, 0).map { it[0] })
    assertEquals(listOf("a", "e"), TableEdits.removeRow(rows, 1).map { it[0] })
    assertEquals(listOf("c", "e", "a"), TableEdits.moveRow(rows, 0, 2).map { it[0] })
    assertEquals(listOf("e", "a", "c"), TableEdits.moveRow(rows, 2, 0).map { it[0] })
    assertEquals(listOf(listOf("a", "", "b"), listOf("c", "", "d"), listOf("e", "", "f")), TableEdits.insertColumn(rows, 1))
    assertEquals(listOf(listOf("b"), listOf("d"), listOf("f")), TableEdits.removeColumn(rows, 0))
    assertEquals(listOf(listOf("b", "a"), listOf("d", "c"), listOf("f", "e")), TableEdits.moveColumn(rows, 1, 0))
  }

  @Test fun aTableNeverEndsUpOutOfItsLimits() {
    val one = listOf(listOf("sola"))
    assertSame(one, TableEdits.removeRow(one, 0))
    assertSame(one, TableEdits.removeColumn(one, 0))
    val tall = List(TextTable.MAX_ROWS) { listOf("$it") }
    assertSame(tall, TableEdits.insertRow(tall, 3))
    val wide = listOf(List(TextTable.MAX_COLS) { "$it" })
    assertSame(wide, TableEdits.insertColumn(wide, 3))
    for (changed in listOf(TableEdits.moveRow(rows, 0, 9), TableEdits.moveColumn(rows, 5, 0), TableEdits.insertRow(rows, 7))) assertSame(rows, changed)
  }
}
