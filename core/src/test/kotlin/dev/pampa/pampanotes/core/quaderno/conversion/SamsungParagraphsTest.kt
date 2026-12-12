package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.samsung.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CancellationException

class SamsungParagraphsTest {
  @get:Rule val folder = TemporaryFolder()
  private val report = ImportReport()
  private fun property(kind: Int, start: Int, end: Int, code: Int, extra: Long = 0) =
    SamsungRange(kind, start, end, code, extra, true)

  private fun convert(value: String, vararg ranges: SamsungRange): PageText {
    fun part(text: String, properties: List<SamsungRange>) =
      SamsungText(text, emptyList(), properties, emptyList(), emptyList(), byteArrayOf(), 0, byteArrayOf())
    val note = SamsungNote(4000, part("", emptyList()), part(value, ranges.toList()), emptyMap(), emptyList())
    return convertText(note, 1, report, ImportBudget()) {}
  }

  @Test fun anIndentInTheSecondParagraphDoesNotTargetTheSecondCharacter() {
    val body = "Introduzione 📗\nI raggi\r\nFine"
    val result = convert(body, property(3, 0, 1, 0), property(2, 1, 2, 1, 1),
      property(3, 1, 2, 0), property(6, 2, 3, 1))
    val paragraph = ParagraphSpan(body.indexOf("I raggi"), ParagraphStyle(indent = 1))
    assertEquals(PageText(body, paragraphs = listOf(paragraph)), result)
    val store = NotebookStore(folder.newFolder())
    val saved = store.save(NotebookDocument(pages = listOf(NotePage(text = result))))
    assertEquals(result, store.load(saved.info.id).pages.single().text)
  }

  @Test fun theLevelIsUsefulButTheDirectionBitIsNotYetCalibrated() {
    val first = convert("123", property(2, 0, 1, 1, 0))
    val second = convert("123", property(2, 0, 1, 1, 1))
    assertEquals(1, first.paragraphs.single().style.indent)
    assertEquals(1, second.paragraphs.single().style.indent)
    assertNull(first.paragraphs.single().rtl)
    assertNull(second.paragraphs.single().rtl)
    assertEquals(2, report.totals[SamsungWarning.INDENT_DIRECTION_UNVERIFIED])
  }

  @Test fun absoluteAlignmentFollowsTheOriginalParagraphDirectionAndTheLastMatchingOverride() {
    val body = "testo\nמילים\n\nabc\n"
    val result = convert(body, property(3, 0, 5, 1), property(3, 2, 3, 2),
      property(2, 1, 4, 3), property(2, 1, 2, 1), property(2, 3, 4, 0))
    val ranges = result.paragraphs
    assertEquals(listOf(0, 6, 12, 13, 17), ranges.map { it.start })
    assertEquals(listOf(0, 1, 3, 0, 0), ranges.map { it.style.indent })
    assertEquals(listOf(ParagraphAlignment.END, ParagraphAlignment.START, ParagraphAlignment.CENTER,
      ParagraphAlignment.END, ParagraphAlignment.END), ranges.map { it.style.alignment })
  }

  @Test fun outOfRangePropertiesKeepAllTextAndReportTheOmission() {
    val value = "prima\nultima"
    val page = convert(value, property(2, 0, 1, -1), property(3, 0, 1, 3), property(2, 0, 2, 100),
      property(2, 1, 3, 2), property(3, 1, 1, 2), property(3, 0, 2, 2))
    assertEquals(value, page.value)
    assertTrue(page.paragraphs.all { it.style.alignment == ParagraphAlignment.CENTER && it.style.indent == 0 })
    assertEquals(2, page.paragraphs.size)
    assertEquals(5, report.totals[SamsungWarning.PARAGRAPH_STYLE_SKIPPED])
  }

  @Test fun manyOverlappingPropertiesAreCancellableAndBounded() {
    val value = "A\n".repeat(9000)
    val properties = List(4000) { property(2, it, 9000 - it, (it % 5) + 1) }
    var ticks = 0
    assertThrows(CancellationException::class.java) {
      samsungParagraphs(value, properties, report, ImportBudget()) { if (++ticks == 10) throw CancellationException() }
    }
    val result = samsungParagraphs(value, properties, report, ImportBudget()) {}
    assertEquals(9000, result.size)
    assertEquals(5, result[4500].style.indent)
    assertEquals(1, result.last().style.indent)
  }
}
