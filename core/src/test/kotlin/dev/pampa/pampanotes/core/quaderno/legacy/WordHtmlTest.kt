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
  private fun read(body: String, vararg others: Pair<String, String>): PageText = HtmlText.readAll(WordHtml.read(file(body, *others)).html, 100_000)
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
    val words = WordHtml.read(file)
    assertEquals(1, words.pictures)
    val text = HtmlText.readAll(words.html, 1_000).value.replace(Regex("\\s+"), " ").trim()
    assertEquals("Vale1 sempre <b> & oggin=c/v 1 Vedi Snell.", text)
  }

  @Test fun aBrokenOrAnEndlessFileIsRefused() {
    assertTrue(WordHtml.isWord(file("")))
    assertThrows(IOException::class.java) { WordHtml.read(file("<w:p>")) }
    assertThrows(HtmlText.TooLong::class.java) { HtmlText.readAll(WordHtml.read(file(p("parola ".repeat(300)))).html, 1_000) }
    val outside = folder.newFile().apply { writeText("segreto") }
    val evil = folder.newFile().also { file ->
      ZipOutputStream(file.outputStream()).use { zip ->
        zip.putNextEntry(ZipEntry("word/document.xml"))
        zip.write("<!DOCTYPE x [<!ENTITY e SYSTEM \"${outside.toURI()}\">]><w:document $spaces><w:body><w:p><w:r><w:t>a&e;b</w:t></w:r></w:p></w:body></w:document>".toByteArray())
        zip.closeEntry()
      }
    }
    assertFalse("segreto" in runCatching { WordHtml.read(evil).html }.getOrDefault(""))
    var asked = 0
    assertThrows(java.util.concurrent.CancellationException::class.java) {
      WordHtml.read(file(List(2_000) { p("riga $it") }.joinToString(""))) { if (++asked > 3) throw java.util.concurrent.CancellationException() }
    }
  }
}
