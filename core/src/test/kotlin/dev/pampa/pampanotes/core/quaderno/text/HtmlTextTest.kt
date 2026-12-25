package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

/** Lotto CK · What is copied from the web or from Word keeps its titles, its lists and its tables. */
class HtmlTextTest {
  private fun read(html: String) = requireNotNull(HtmlText.read(html))
  private fun PageText.lines() = paragraphsForLayout().map { Triple(value.substring(it.start).lineSequence().first(), it.marker, it.style.indent) }
  private fun PageText.look(word: String) = value.indexOf(word).let { at -> spans.firstOrNull { at in it.start until it.end }?.style ?: TextStyle() }

  @Test fun aPageOfTheWeb() {
    val text = read("""<html><head><title>No</title><style>p{color:red}</style></head><body>
      <!--StartFragment--><h2>La luce</h2>
      <p>La <b>rifrazione</b> cambia la
         <i>direzione</i> &egrave; &lt;n&gt;&nbsp;1,5 &#8220;circa&#x201D;.<br>Nuova riga</p>
      <p></p><p style="text-align:center">al centro</p><script>alert('no')</script>
      <blockquote><p>Detto da un altro</p></blockquote><p>H<sub>2</sub>O <a href="https://esempio.it" style="text-decoration:underline">qui</a></p><!--EndFragment--></body></html>""")
    assertEquals("La luce\nLa rifrazione cambia la direzione è <n> 1,5 “circa”.\nNuova riga\nal centro\nDetto da un altro\nH2O qui", text.value)
    assertEquals(TextStyle(fontSize = TextPreset.SUBTITLE.size), text.look("La luce"))
    assertTrue(text.look("rifrazione").bold && text.look("direzione").italic && !text.look("cambia").bold)
    assertEquals(TextScript.SUBSCRIPT, text.look("2O").script)
    assertFalse("a link says it by itself", text.look("qui").underline)
    assertEquals(ParagraphAlignment.CENTER, text.paragraphAt(text.value.indexOf("al centro"))?.style?.alignment)
    assertEquals(true, text.paragraphAt(text.value.indexOf("Detto"))?.style?.quote)
  }

  @Test fun listsInsideOfLists() {
    val text = read("<ul><li>uno<li><p>due</p><p>ancora due</p><ol start=1><li>primo</li><li>secondo</li></ol></li></ul><p>fine</p>" +
      "<ul><li><input type=\"checkbox\" checked disabled> fatto</li><li><input type=checkbox> da fare</li></ul>")
    assertEquals(listOf(Triple("uno", "•", 0), Triple("due", "•", 0), Triple("ancora due", "", 0), Triple("primo", "1.", 1), Triple("secondo", "2.", 1),
      Triple("fatto", "☑", 0), Triple("da fare", "☐", 0)).map { it.first to it.third }, text.lines().map { it.first to it.third })
    assertEquals(listOf("•", "•", "", "1.", "2."), text.lines().take(5).map { it.second })
    assertEquals(listOf(true, false), text.paragraphs.takeLast(2).map { it.style.checked })
    assertEquals("uno\ndue\nancora due\nprimo\nsecondo\nfine\nfatto\nda fare", text.value)
  }

  @Test fun tables() {
    val text = read("Prima<table><thead><tr><th>Grandezza<th>Unit&agrave;</tr></thead><tr><td>lunghezza <b>d'onda</b><td>nm<br>o &#181;m</tr><tr><td colspan=2>fine</td></tr></table>Dopo" +
      "<table><tr><td>a</td><td>b</td></tr></table><table><tr><td>c</td></tr><tr><td>d</td></tr></table><table><tr><td>una sola</td></tr></table>")
    assertEquals("Prima\nDopo\n\nuna sola", text.value)
    assertEquals(listOf(5, 10, 11), text.tables.map { it.offset })
    assertEquals(listOf(listOf("Grandezza", "Unità"), listOf("lunghezza d'onda", "nm\no µm"), listOf("fine", "")), text.tables[0].rows)
    assertEquals(listOf(true, false, false), text.tables.map { it.headerRow })
    // At the beginning it has an empty line above, and more columns than a table can have are words.
    assertEquals("\n", read("<table><tr><td>a<td>b</table>").value)
    val wide = read("<table><tr>" + "<td>x".repeat(13) + "</table>")
    assertTrue(wide.tables.isEmpty())
    assertEquals(List(13) { "x" }.joinToString("\t"), wide.value)
    // One inside of the other is part of its cell.
    assertEquals(listOf(listOf("fuori\ndentro", "z")), read("<table><tr><td>fuori <table><tr><td>dentro</table><td>z</table>").tables.single().rows)
  }

  @Test fun wordWritesItsListsAsLines() {
    fun line(level: Int, sign: String, words: String) = "<p class=MsoListParagraphCxSpMiddle style='text-indent:-18.0pt;mso-list:l0 level$level lfo1'><![if !supportLists]>" +
      "<span style='mso-list:Ignore'>$sign<span style='font:7.0pt \"Times New Roman\"'>&nbsp;&nbsp;&nbsp; </span></span><![endif]><b style='mso-bidi-font-weight:normal'>$words<o:p></o:p></b></p>"
    val text = read("<p class=MsoNormal>Prima</p>" + line(1, "1.", "Alfa") + line(2, "&middot;", "Beta") + "<p class=MsoNormal>Dopo<o:p></o:p></p>")
    assertEquals("Prima\nAlfa\nBeta\nDopo", text.value)
    assertEquals(listOf(Triple("Alfa", "1.", 0), Triple("Beta", "•", 1)), text.lines())
    assertTrue(text.look("Alfa").bold)
  }

  /** The first cut is of who copies: it can be in the middle of anything. */
  @Test fun aTableWhichIsCopiedByHalves() {
    val text = read("<html><body><table><tbody><!--StartFragment--><tr><td>Nome</td><td>Punti</td></tr><tr><td>Marta</td><td>20</td></tr><!--EndFragment--></tbody></table></body></html>")
    assertEquals(listOf(listOf("Nome", "Punti"), listOf("Marta", "20")), text.tables.single().rows)
    assertEquals(listOf(listOf("a", "b")), read("<td>a</td><td>b</td>").tables.single().rows)
    assertEquals(listOf(listOf("fuori\nA B", "z")), read("<table><tr><td>fuori <table><tr><td>A</td><td>B</td></tr></table></td><td>z</td></tr></table>").tables.single().rows)
    val named = read("Prima<table><caption>Tabella <b>1</b><tr><td>a<td>b</table>dopo")
    assertEquals("Prima\nTabella 1\ndopo", named.value)
    assertEquals(listOf(15 to listOf(listOf("a", "b"))), named.tables.map { it.offset to it.rows })
    val after = read("<tr><td>Nome</td><td>Punti</td></tr><p>Conclusione</p>")
    assertEquals(listOf(listOf("Nome", "Punti")), after.tables.single().rows)
    assertTrue(after.value.endsWith("\nConclusione"))
    assertTrue(read("<tr><td>a</td><td>b</td></tr>sotto").value.endsWith("\nsotto"))
    assertEquals("the words between two rows are one cell", listOf(3, 3), read("<table><tr><td colspan=3>Titolo</td></tr><tr><td>A</td><td>B</td></tr>x</table>").tables.single().rows.map { it.size })
    val lost = read("<table>nota<tr><td>a</td><td>b</td></tr></table>")
    assertTrue("nothing is missing", lost.tables.single().rows.flatten().containsAll(listOf("nota", "a", "b")))
  }

  @Test fun theSignsOfWordAreNotNumbers() {
    for (sign in listOf("&#183;", "&#8226;", "&#xB7;", "·")) {
      val text = read("<p class=MsoListParagraph style='mso-list:l0 level1 lfo1'><![if !supportLists]><span>$sign&nbsp;</span><![endif]>Voce</p>")
      assertEquals(sign, ParagraphList.BULLET, text.paragraphs.single().style.list)
    }
    val text = read("<div class=MsoListParagraph style='mso-list:l0 level1 lfo1'><![if !supportLists]>1.<![endif]>Voce</div><h2>Titolo</h2><blockquote>Detto</blockquote>")
    assertEquals(listOf(ParagraphList.NUMBERED, ParagraphList.NONE), text.paragraphs.map { it.style.list })
    val open = read("<p class=MsoListParagraph style='mso-list:l0 level1 lfo1'><![if !supportLists]>1.<![endif]>Voce<h2>Titolo</h2>")
    assertEquals(listOf(0), open.paragraphs.map { it.start })
  }

  @Test fun marksWrittenByHand() {
    assertEquals("testo e altro", read("<a title=d'onda>testo</a> e altro").value)
    assertEquals("testo", read("<p title=\"a > b\">testo</p>").value)
    assertEquals("dopo", read("<style/><title/>dopo").value)
    assertEquals("Parole vere", read("<style/><p>Parole vere</p><style>p{color:red}</style>").value)
    // What was copied ends in the middle of it: it is not words.
    assertEquals("Uno", read("<html><!--StartFragment--><p>Uno</p><style>.box { color: red }<!--EndFragment--></style></html>").value)
    assertEquals("Uno", read("<p>Uno</p><script>alert('no')").value)
  }

  /** Half of a letter is not one, and the words around it are still words. */
  @Test fun lettersOfTwoHalves() {
    val long = "a".repeat(TextTable.MAX_CELL_CHARS - 2)
    assertEquals("$long😀", read("<h1>Titolo</h1><table><tr><td>$long😀</td><td>ok</td></tr></table>").tables.single().rows[0][0])
    // One more, and the table cannot hold it: its words go outside of it, all of them.
    val more = read("<table><tr><td>a$long😀</td><td>ok</td></tr></table>")
    assertTrue(more.tables.isEmpty())
    assertEquals("a$long😀\tok", more.value)
    val half = read("<b>\uD83D</b>\uDE00!")
    assertEquals("😀!", half.value)
    assertEquals(listOf(0 to 2), half.spans.map { it.start to it.end })
    assertEquals("x\uFFFD", read("x\uD83D").value)
    assertEquals("a\uFFFD", read("<table><tr><td>a\uD83D</td><td>b</td></tr></table>").tables.single().rows[0][0])
  }

  @Test(timeout = 20_000) fun nobodyCanStopItWithAPage() {
    val sparse = "<table><tr>" + "<td colspan=12>".repeat(5_000) + "<tr><td>a".repeat(5_000) + "</table>"
    assertTrue(read(sparse).tables.isEmpty())
    assertNotNull(HtmlText.read("&".repeat(150_000) + "<!--" + "x".repeat(2_000_000) + "-->"))
    assertNull(HtmlText.read("<style>".repeat(100_000) + "x"))
  }

  /** Google Docs puts everything in a bold which is not. */
  @Test fun theLookIsWhatIsSeen() {
    val text = read("<b style=\"font-weight:normal;\"><p dir=\"ltr\"><span style=\"font-size:11pt;font-weight:400\">piano </span><span style=\"font-weight:700;text-decoration:line-through\">forte</span></p></b>")
    assertEquals("piano forte", text.value)
    assertEquals(listOf(TextSpan(6, 11, TextStyle(bold = true, strike = true))), text.spans)
    assertEquals("a\n  b\tc", read("<pre>a\n  b\tc</pre>").value)
  }

  @Test fun whatIsBrokenIsStillWords() {
    for (nothing in listOf("", "<p> </p>", "<!-- <b>no</b> -->", "<script>x</script>", "<img src=x>")) assertNull(nothing, HtmlText.read(nothing))
    assertEquals("a < b & c", read("a < b & c").value)
    assertEquals("x", read("</b></p>x</table></li>").value)
    assertEquals("dentro", read("<b".repeat(3) + ">" + "<div>".repeat(5_000) + "dentro").value)
    assertNull("too long: the plain words are as good", HtmlText.read("a".repeat(HtmlText.MAX_TEXT + 1)))
    // Any pieces in any order never stop it, and what comes out is a text which can be kept.
    val pieces = listOf("<p>", "</p>", "<ul>", "</ul>", "<ol>", "<li>", "</li>", "<table>", "</table>", "<tr>", "</tr>", "<td>", "<th colspan=3>", "</td>", "<br>", "<b>", "</b>",
      "<h1>", "</h1>", "<blockquote>", "parola", " ", "\n", "&amp;", "&", "<", ">", "<!--", "-->", "<![if !supportLists]>", "<![endif]>", "<p style='mso-list:l0 level2'>",
      "<input type=checkbox checked>", "<pre>", "</pre>", "<span style='font-weight:bold'>", "</span>", "é", "😀", "<div align=right>", "</div>")
    val random = Random(1226)
    repeat(20_000) {
      val html = buildString { repeat(random.nextInt(1, 40)) { append(pieces.random(random)) } }
      val text = HtmlText.read(html) ?: return@repeat
      val pasted = PageTextEditor(PageText("prima dopo")).apply { select(6, 6) }
      assertTrue(html, pasted.pasteClipboard(text))
      NotebookDocument(pages = listOf(NotePage(text = pasted.page))).validate()
    }
  }
}
