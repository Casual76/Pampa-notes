package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.TextMatch
import dev.pampa.pampanotes.core.quaderno.editing.findTyped
import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

/** Lotto BQ · «Trova» in a note: every way a word is written, and the words of the tables. */
class LottoBQFindTest {
  private fun note(vararg texts: PageText) = NotebookDocument(pages = texts.map { NotePage(text = it) }, paginated = true)
  private fun TextMatch.word() = (cell?.let { c -> source.tables.single { it.id == c.tableId }.rows[c.row][c.column] } ?: source.value)
    .substring(start, end)

  @Test fun aWordIsFoundHoweverItIsAccentedInTheOrderOfReading() {
    val doc = note(PageText("Perché no? perche si. PERCHÉ"), PageText("poi perche\u0301"))
    val found = doc.findTyped("perche").matches
    assertEquals(listOf("Perché", "perche", "PERCHÉ", "perche\u0301"), found.map { it.word() })
    assertEquals(listOf(0, 0, 0, 1), found.map { it.index })
    assertEquals("only one is written so", listOf(false, true, false, false), found.map { it.exact })
    assertEquals(4, doc.findTyped("perché").matches.size)
    // A line break, or two spaces, are looked for as they are.
    val lines = note(PageText("sole\nluce e sole luce"))
    assertEquals(1, lines.findTyped("sole\nluce").matches.size)
    assertEquals(2, lines.findTyped("sole luce").matches.size)
  }

  @Test fun whatIsWrittenAsAskedIsNotHiddenByWhatResemblesIt() {
    // «àna» comes first and touches it, but «ana» is the word which was typed.
    val found = note(PageText("ànana e ànana")).findTyped("ana").matches
    assertEquals(listOf("ana", "ana"), found.map { it.word() })
    assertEquals(listOf(2, 10), found.map { it.start })
    assertTrue(found.all { it.exact })
    // What is turned down because it touches the asked one does not hide the next.
    val row = note(PageText("àaaaà")).findTyped("aa").matches
    assertEquals(listOf(1 to true, 3 to false), row.map { it.start to it.exact })
    // The last one is a single joined letter of a printed book.
    val joined = PageText("ff\uFB00")
    assertEquals(listOf(0, 2), note(joined).findTyped("ff").matches.map { it.start })
    assertTrue(note(joined).findTyped("ff", limit = 1).truncated)
    assertEquals(1, note(PageText("f\uFB00f")).findTyped("ff").matches.size)
    val many = note(PageText("papà papa ".repeat(4)))
    assertEquals(8, many.findTyped("papa").matches.size)
    assertTrue(many.findTyped("papa", limit = 7).truncated)
    assertEquals(listOf(false, true, false), many.findTyped("papa", limit = 3).matches.map { it.exact })
  }

  private val table = TextTable(id = "t", offset = 6, rows = listOf(listOf("Fase", "Mitosi"), listOf("meiosi e mitosi", "mitòsi")))

  @Test fun theWordsOfATableAreFoundWhereTheTableIs() {
    val doc = note(PageText("mitosi\nfine mitosi", tables = listOf(table)), PageText("mitosi"))
    val found = doc.findTyped("mitosi").matches
    assertEquals(listOf(null, "0,1", "1,0", "1,1", null, null), found.map { hit -> hit.cell?.let { "${it.row},${it.column}" } })
    assertTrue(found.filter { it.cell != null }.all { it.crossesBlock })
    assertTrue(found[2].snippet, "meiosi e mitosi" in found[2].snippet)
    assertEquals(listOf("mitosi", "Mitosi", "mitosi", "mitòsi", "mitosi", "mitosi"), found.map { it.word() })
    // The first ones are kept, and it is said that there are others.
    val few = doc.findTyped("mitosi", limit = 3)
    assertTrue(few.truncated)
    assertEquals(found.take(3).map { it.cell }, few.matches.map { it.cell })
    assertFalse(doc.findTyped("mitosi", limit = 6).truncated)
  }

  @Test fun aCellIsNeverReplacedAsIfItWereThePage() {
    val doc = note(PageText("mitosi\nfine mitosi", tables = listOf(table)))
    val session = NotebookSession(doc) { item, _ -> item }
    val found = doc.findTyped("mitosi").matches
    assertFalse(session.replaceTyped(found, "divisione"))
    assertFalse(session.replaceTyped(found.filter { it.cell != null }.take(1), "divisione"))
    assertEquals(doc.pages, session.state.value.document.pages)
    assertTrue(session.replaceTyped(found.filter { it.cell == null }, "divisione"))
    val after = session.state.value.page.text
    assertEquals("divisione\nfine divisione", after.value)
    assertEquals(table.rows, after.tables.single().rows)
  }
}
