package dev.pampa.pampanotes.core.quaderno.legacy

import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.text.HtmlText
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto CT · A handout in Word comes in with its titles, its lists and its tables. */
class WordHtmlTest {
  @get:Rule val folder = TemporaryFolder()
  private val spaces = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
    "xmlns:m=\"http://schemas.openxmlformats.org/officeDocument/2006/math\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\""

  private fun file(body: String, vararg others: Pair<String, String>): File = folder.newFile().also { file ->
    ZipOutputStream(file.outputStream()).use { zip ->
      fun put(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
      put("word/document.xml", "<w:document $spaces><w:body>$body</w:body></w:document>")
      for ((name, text) in others) put(name, text)
    }
  }
  private fun p(text: String, style: String? = null, more: String = "") = "<w:p><w:pPr>${style?.let { "<w:pStyle w:val=\"$it\"/>" }.orEmpty()}$more</w:pPr>${run(text)}</w:p>"
  private fun run(text: String, look: String = "") = "<w:r><w:rPr>$look</w:rPr><w:t xml:space=\"preserve\">$text</w:t></w:r>"
  private fun item(text: String, list: Int, level: Int = 0) = p(text, more = "<w:numPr><w:ilvl w:val=\"$level\"/><w:numId w:val=\"$list\"/></w:numPr>")
  private fun read(body: String, vararg others: Pair<String, String>): PageText = HtmlText.readAll(WordHtml.read(file(body, *others)), 100_000)
  private fun PageText.lines() = value.split('\n')

  @Test fun titlesAreTitlesInWhateverLanguageWordIs() {
    val styles = "word/styles.xml" to "<w:styles $spaces><w:style w:styleId=\"Titolo1\"><w:name w:val=\"heading 1\"/></w:style><w:style w:styleId=\"xyz\"><w:name w:val=\"heading 2\"/></w:style>" +
      "<w:style w:styleId=\"Sommario1\"><w:name w:val=\"toc 1\"/></w:style></w:styles>"
    val text = read(p("Indice 3", "Sommario1") + p("Ottica", "Titolo1") + p("La luce", "xyz") + "<w:p>${run("La ")}${run("rifrazione", "<w:b/>")}${run(" è ")}${run("qui", "<w:i/><w:b w:val=\"0\"/>")}</w:p>", styles)
    assertEquals(listOf("Ottica", "La luce", "La rifrazione è qui"), text.lines().filter { it.isNotEmpty() })
    val sizes = text.spans.filter { it.style.fontSize != null }.map { text.value.substring(it.start, it.end) to it.style.fontSize!! }
    assertEquals(listOf("Ottica", "La luce"), sizes.map { it.first })
    assertTrue(sizes[0].second > sizes[1].second)
    assertEquals(listOf("rifrazione"), text.spans.filter { it.style.bold && it.style.fontSize == null }.map { text.value.substring(it.start, it.end) })
    assertEquals(listOf("qui"), text.spans.filter { it.style.italic }.map { text.value.substring(it.start, it.end) })
  }

  @Test fun listsKeepTheirSignsAndTheirDepth() {
    val numbering = "word/numbering.xml" to "<w:numbering $spaces><w:abstractNum w:abstractNumId=\"7\"><w:lvl w:ilvl=\"0\"><w:numFmt w:val=\"decimal\"/></w:lvl><w:lvl w:ilvl=\"1\"><w:numFmt w:val=\"bullet\"/></w:lvl></w:abstractNum>" +
      "<w:num w:numId=\"1\"><w:abstractNumId w:val=\"7\"/></w:num></w:numbering>"
    val text = read(item("Uno", 1) + item("dentro", 1, level = 1) + item("Due", 1) + p("Fine"), numbering)
    assertEquals(listOf("Uno", "dentro", "Due", "Fine"), text.lines().filter { it.isNotEmpty() })
    val lists = text.paragraphs.filter { it.style.list != ParagraphList.NONE }
    assertEquals(listOf(ParagraphList.NUMBERED, ParagraphList.BULLET, ParagraphList.NUMBERED), lists.map { it.style.list })
    assertEquals(listOf(0, 1, 0), lists.map { it.style.indent })
  }

  @Test fun aTableHasItsCellsAndItsHeading() {
    fun cell(text: String, more: String = "") = "<w:tc><w:tcPr>$more</w:tcPr>$text</w:tc>"
    val table = "<w:tbl><w:tblPr><w:tblLook w:firstRow=\"1\"/></w:tblPr><w:tr>${cell(p("Colore"))}${cell(p("nm") + p("(vuoto)"))}</w:tr>" +
      "<w:tr>${cell(p("Rosso"), "<w:vMerge w:val=\"restart\"/>")}${cell(p("700"))}</w:tr><w:tr>${cell(p("sotto"), "<w:vMerge/>")}${cell(p("650"))}</w:tr></w:tbl>"
    val text = read(p("Prima") + table + p("Dopo"))
    assertEquals(listOf(listOf("Colore", "nm\n(vuoto)"), listOf("Rosso", "700"), listOf("", "650")), text.tables.single().rows)
    assertTrue(text.tables.single().headerRow)
    assertEquals(listOf("Prima", "Dopo"), text.lines().filter { it.isNotEmpty() })
  }

  @Test fun whatIsNotOfTheTextStaysOut() {
    val notes = "word/footnotes.xml" to "<w:footnotes $spaces><w:footnote w:id=\"-1\"><w:p>${run("riga")}</w:p></w:footnote><w:footnote w:id=\"4\"><w:p>${run(" Vedi Snell.")}</w:p></w:footnote></w:footnotes>"
    val body = "<w:p>${run("Vale")}<w:r><w:footnoteReference w:id=\"4\"/></w:r><w:del><w:r><w:delText>cancellato</w:delText></w:r></w:del><w:r><w:instrText>PAGE</w:instrText></w:r>${run(" sempre &lt;b&gt; &amp; oggi")}" +
      "<m:oMath><m:r><m:t>n=c/v</m:t></m:r></m:oMath></w:p>" +
      "<w:p><w:r><mc:AlternateContent><mc:Choice><a:blip r:embed=\"x\"/></mc:Choice><mc:Fallback>${p("doppione")}</mc:Fallback></mc:AlternateContent></w:r></w:p>"
    val file = file(body, notes)
    val text = HtmlText.readAll(WordHtml.read(file), 1_000).value.replace(Regex("\\s+"), " ").trim()
    assertEquals("Vale1 sempre <b> & oggin=c/v 1 Vedi Snell.", text)
  }

  @Test fun aFormulaSaysInOneLineWhatItSaid() {
    fun r(text: String) = "<m:r><m:t>$text</m:t></m:r>"
    fun fraction(up: String, down: String) = "<m:f><m:num>$up</m:num><m:den>$down</m:den></m:f>"
    fun formula(inside: String) = "<w:p><m:oMath>$inside</m:oMath></w:p>"
    val root = "<m:rad><m:radPr><m:degHide m:val=\"1\"/></m:radPr><m:deg/><m:e>${r("x+1")}</m:e></m:rad>"
    val sum = "<m:nary><m:naryPr><m:chr m:val=\"∑\"/></m:naryPr><m:sub>${r("i=1")}</m:sub><m:sup>${r("n")}</m:sup><m:e>${r("i")}</m:e></m:nary>"
    val power = "<m:sSup><m:e>${r("mv")}</m:e><m:sup>${r("2")}</m:sup></m:sSup>"
    val text = read(formula(fraction(r("a"), r("b"))) + formula(fraction(r("1"), r("2")) + power) + formula(root) + formula(sum) +
      formula("<m:d><m:e>${fraction(r("a+b"), r("2x"))}</m:e></m:d>") +
      "<w:p><w:r><w:t>Angolo </w:t><w:sym w:font=\"Symbol\" w:char=\"F061\"/><w:sym w:font=\"Symbol\" w:char=\"F0A3\"/></w:r></w:p>")
    assertEquals(listOf("a/b", "1/2mv^2", "√(x+1)", "∑_(i=1)^ni", "((a+b)/(2x))", "Angolo α≤"), text.lines())
  }

  @Test fun aStyleCanComeFromAnotherOne() {
    val styles = "word/styles.xml" to "<w:styles $spaces><w:style w:styleId=\"Capitolo\"><w:name w:val=\"Capitolo\"/><w:basedOn w:val=\"T1\"/></w:style><w:style w:styleId=\"T1\"><w:name w:val=\"heading 1\"/></w:style>" +
      "<w:style w:styleId=\"Punto\"><w:name w:val=\"Punto\"/><w:pPr><w:numPr><w:numId w:val=\"3\"/></w:numPr></w:pPr></w:style></w:styles>"
    val numbering = "word/numbering.xml" to "<w:numbering $spaces><w:abstractNum w:abstractNumId=\"7\"><w:lvl w:ilvl=\"0\"><w:numFmt w:val=\"decimal\"/></w:lvl></w:abstractNum><w:abstractNum w:abstractNumId=\"8\"><w:lvl w:ilvl=\"0\"><w:numFmt w:val=\"none\"/></w:lvl></w:abstractNum>" +
      "<w:num w:numId=\"3\"><w:abstractNumId w:val=\"7\"/></w:num><w:num w:numId=\"4\"><w:abstractNumId w:val=\"8\"/></w:num></w:numbering>"
    val text = read(p("Ottica", "Capitolo") + p("Primo", "Punto") + p("Sciolto", "Punto", "<w:numPr><w:numId w:val=\"0\"/></w:numPr>") + item("Senza segno", 4), styles, numbering)
    assertEquals(listOf("Ottica", "Primo", "Sciolto", "Senza segno"), text.lines())
    assertNotNull(text.spans.first { it.start == 0 }.style.fontSize)
    assertEquals(listOf(text.value.indexOf("Primo")), text.paragraphs.filter { it.style.list == ParagraphList.NUMBERED }.map { it.start })
  }

  @Test fun whatIsAnchoredInALineComesAfterIt() {
    val box = "<w:r><mc:AlternateContent><mc:Choice><w:txbxContent>${p("Nel riquadro")}</w:txbxContent></mc:Choice><mc:Fallback><w:txbxContent>${p("Nel riquadro")}</w:txbxContent></mc:Fallback></mc:AlternateContent></w:r>"
    val text = read("<w:p>${run("Prima ", "<w:b/>")}$box${run("e dopo", "<w:b/>")}</w:p>" + p("") + p("") + p("Fine"))
    assertEquals(listOf("Prima e dopo", "Nel riquadro", "", "Fine"), text.lines())
    assertEquals(listOf("Prima e dopo"), text.spans.filter { it.style.bold }.map { text.value.substring(it.start, it.end) })
    // A box in a box, and a table in a box: each of their words once.
    fun box(inside: String) = "<w:r><w:txbxContent>$inside</w:txbxContent></w:r>"
    val inner = read("<w:p>${run("Uno")}${box("<w:p>${run("Due")}${box("<w:p>${run("Tre")}${box(p("Quattro"))}</w:p>")}</w:p>")}</w:p>")
    assertEquals(listOf("Uno", "Due", "Tre", "Quattro"), inner.lines())
    val table = read("<w:p>${run("Prima")}${box("<w:tbl><w:tr><w:tc>${p("a")}</w:tc><w:tc>${p("b")}</w:tc></w:tr></w:tbl>")}</w:p>")
    assertEquals(listOf("a", "b"), table.tables.single().rows.single())
    // Small to write, and it does not take for ever to read.
    read("<w:p>".repeat(60) + "</w:p>".repeat(60) + p("Fine"))
    // How it was before the last change is not how it is.
    val changed = read("<w:p><w:pPr><w:jc w:val=\"center\"/><w:pPrChange><w:pPr><w:jc w:val=\"right\"/></w:pPr></w:pPrChange></w:pPr>${run("Al centro", "<w:rPrChange><w:rPr><w:b/></w:rPr></w:rPrChange>")}</w:p>")
    assertEquals(dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment.CENTER, changed.paragraphs.single().style.alignment)
    assertTrue(changed.spans.isEmpty())
  }

  @Test fun nothingIsCutInTheMiddle() {
    val long = "parola ".repeat(500).trim()
    val framed = "<w:tbl><w:tr><w:tc>${p(long)}</w:tc></w:tr></w:tbl>"
    assertEquals(long, read(framed).value)
    val beside = "<w:tbl><w:tr><w:tc>${p("Riassunto")}</w:tc><w:tc>${p(long)}</w:tc></w:tr></w:tbl>"
    val text = read(p("Prima") + beside)
    assertTrue(text.tables.isEmpty())
    assertTrue(long in text.value && "Riassunto" in text.value)
  }

  @Test fun aBrokenOrAnEndlessFileIsRefused() {
    assertTrue(WordHtml.isWord(file("")))
    assertThrows(IOException::class.java) { WordHtml.read(file("<w:p>")) }
    assertThrows(HtmlText.TooLong::class.java) { HtmlText.readAll(WordHtml.read(file(p("parola ".repeat(300)))), 1_000) }
    val outside = folder.newFile().apply { writeText("segreto") }
    val evil = folder.newFile().also { file ->
      ZipOutputStream(file.outputStream()).use { zip ->
        zip.putNextEntry(ZipEntry("word/document.xml"))
        zip.write("<!DOCTYPE x [<!ENTITY e SYSTEM \"${outside.toURI()}\">]><w:document $spaces><w:body><w:p><w:r><w:t>a&e;b</w:t></w:r></w:p></w:body></w:document>".toByteArray())
        zip.closeEntry()
      }
    }
    assertThrows("a text which stands for another one", IOException::class.java) { WordHtml.read(evil) }
    // Small to send, and endless to read.
    assertThrows(HtmlText.TooLong::class.java) { WordHtml.read(file(List(200) { p("a".repeat(50_000)) }.joinToString(""))) }
    assertThrows(IOException::class.java) { WordHtml.read(file("<w:p><w:r>".repeat(100) + "</w:r></w:p>".repeat(100))) }
    var asked = 0
    assertThrows(java.util.concurrent.CancellationException::class.java) {
      WordHtml.read(file(List(2_000) { p("riga $it") }.joinToString(""))) { if (++asked > 3) throw java.util.concurrent.CancellationException() }
    }
  }
}
