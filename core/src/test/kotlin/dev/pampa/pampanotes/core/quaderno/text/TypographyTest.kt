package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import java.io.File
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class TypographyTest {
  private val audio = AudioAnchor("old", 20, 40)
  private val newAudio = AudioAnchor("live", 300)

  @Test fun directPresetsChangeSizeAndWeightWithoutErasingTheOtherAttributes() {
    val ink = TextStyle(italic = true, color = 123, underline = true)
    val page = PageText("a🦊bc", listOf(TextSpan(1, 3, ink)), listOf(TextAnchor(0, 5, audio)))
    val editor = PageTextEditor(page)
    editor.select(4, 2)
    editor.applyPreset(TextPreset.TITLE)
    assertEquals(4, editor.selectionStart)
    assertEquals(1, editor.selectionEnd)
    assertEquals(ink.copy(bold = true, fontSize = 48f), editor.runs.first().style)
    assertEquals(TextPreset.TITLE, editor.formatting.preset)
    editor.applyPreset(TextPreset.SUBTITLE)
    assertEquals(36f, editor.formatting.style.fontSize)
    assertEquals(TextPreset.SUBTITLE, editor.formatting.preset)
    editor.applyPreset(TextPreset.BODY)
    assertEquals(page, editor.page)
    editor.select(1)
    editor.applyPreset(TextPreset.TITLE)
    editor.toggleScript(TextScript.SUPERSCRIPT)
    assertEquals(page, editor.page)
    editor.replace(1, 1, "X", recordedAt = newAudio)
    assertEquals(TextStyle(true, fontSize = 48f, script = TextScript.SUPERSCRIPT), editor.runs.first().style)
    assertEquals(listOf(TextAnchor(0, 1, audio), TextAnchor(1, 2, newAudio), TextAnchor(2, 6, audio)), editor.page.anchors)
  }

  @Test fun scriptsAreExclusiveAndSurviveOverlapsAndMixedToggles() {
    val editor = PageTextEditor(PageText("123", listOf(
      TextSpan(1, 3, TextStyle(script = TextScript.SUBSCRIPT)), TextSpan(0, 3, TextStyle(bold = true)))))
    editor.select(0, 3)
    assertEquals(setOf(TextAttribute.SCRIPT), editor.formatting.mixed)
    editor.toggleScript(TextScript.SUPERSCRIPT)
    assertEquals(TextStyle(bold = true, script = TextScript.SUPERSCRIPT), editor.runs.single().style)
    editor.toggleScript(TextScript.SUBSCRIPT)
    assertEquals(TextScript.SUBSCRIPT, editor.formatting.style.script)
    editor.toggleScript(TextScript.SUBSCRIPT)
    assertEquals(TextStyle(bold = true), editor.runs.single().style)
  }

  @Test fun paragraphSelectionIsHalfOpenAndIncludesEmptyLinesAndTheFinalCaret() {
    val original = PageText("א\n\nabc\n", anchors = listOf(TextAnchor(0, 6, audio)))
    val editor = PageTextEditor(original)
    editor.select(3, 0)
    editor.setAlignment(ParagraphAlignment.END)
    editor.changeIndent(1)
    editor.toggleList(ParagraphList.BULLET)
    assertEquals(listOf(0, 2), editor.page.paragraphs.map { it.start })
    assertEquals(original.value, editor.page.value)
    assertSame(original.anchors, editor.page.anchors)
    assertEquals(3, editor.selectionStart)
    editor.select(0, 5)
    assertTrue(ParagraphAttribute.ALIGNMENT in editor.formatting.mixedParagraph)
    editor.select(7)
    editor.toggleList(ParagraphList.CHECKLIST)
    editor.toggleChecked()
    assertTrue(editor.formatting.paragraph.checked)
    editor.replace(7, 7, "fine\n", newAudio)
    assertEquals(listOf(0, 2, 7, 12), editor.page.paragraphs.map { it.start })
    assertEquals(listOf("•", "•", "☑", "☐"), editor.page.paragraphsForLayout().map { it.marker })
    assertEquals(TextAnchor(7, 12, newAudio), editor.page.anchors.last())
    editor.toggleList(ParagraphList.CHECKLIST)
    assertEquals(ParagraphStyle(), editor.formatting.paragraph)
    assertEquals(3, editor.page.paragraphs.size)
  }

  @Test fun deletingWholeLinesPreservesTheFollowingParagraphAndJoiningUsesTheFirst() {
    val editor = PageTextEditor(PageText("abc\ndef\nxyz"))
    editor.toggleList(ParagraphList.NUMBERED)
    editor.select(4)
    editor.setAlignment(ParagraphAlignment.CENTER)
    editor.select(10)
    editor.changeIndent(1)
    editor.replace(0, 4, "")
    assertEquals(ParagraphAlignment.CENTER, editor.formatting.paragraph.alignment)
    assertEquals(ParagraphList.NONE, editor.formatting.paragraph.list)
    editor.replace(3, 4, "")
    assertEquals(ParagraphAlignment.CENTER, editor.page.paragraphs.single().style.alignment)
    editor.replace(0, 0, "X\nY\n")
    assertEquals(listOf(0, 2, 4), editor.page.paragraphs.map { it.start })
    editor.select(0, editor.page.value.length)
    editor.setAlignment(ParagraphAlignment.START)
    assertTrue(editor.page.paragraphs.isEmpty())
  }

  @Test fun pastingNewLinesInFrontOfACheckedTaskKeepsTheCheckWithTheOriginalText() {
    val editor = PageTextEditor(PageText("done"))
    editor.toggleList(ParagraphList.CHECKLIST)
    editor.toggleChecked()
    editor.replace(0, 0, "start\nnext\n• ", newAudio)
    assertEquals("start\nnext\n• done", editor.page.value)
    assertEquals(listOf(false, false, true), editor.page.paragraphs.map { it.style.checked })
    assertEquals(listOf(TextAnchor(0, 13, newAudio)), editor.page.anchors)
  }

  @Test fun deletingTheLineBeforeAnEmptyStyledCaretRetainsTheTrailingParagraph() {
    val editor = PageTextEditor(PageText("old\n"))
    editor.select(4)
    editor.toggleList(ParagraphList.BULLET)
    editor.replace(0, 4, "")
    assertEquals(ParagraphList.BULLET, editor.formatting.paragraph.list)
    editor.replace(0, 0, "new")
    assertEquals("•", editor.page.paragraphsForLayout().single().marker)
  }

  @Test fun numberedItemsRespectDepthAndGapsAndDoNotDuplicateMarkersAcrossPageCuts() {
    val source = PageText("a\nb\ncd\ne\nf\ng", listOf(TextSpan(3, 8, TextStyle(script = TextScript.SUPERSCRIPT))),
      listOf(TextAnchor(2, 7, audio)))
    val editor = PageTextEditor(source)
    editor.select(0, source.value.length)
    editor.toggleList(ParagraphList.NUMBERED)
    editor.select(2)
    editor.changeIndent(1)
    editor.select(9)
    editor.toggleList(ParagraphList.NUMBERED)
    val body = editor.page
    assertEquals(listOf("1.", "1.", "2.", "3.", "1."), body.paragraphsForLayout().map { it.marker })
    val left = body.slice(0, 5)
    val right = body.slice(5, body.value.length)
    assertEquals("a\nb\nc", left.value)
    assertEquals("d\ne\nf\ng", right.value)
    assertEquals(listOf("", "3.", "1."), right.paragraphsForLayout().map { it.marker })
    assertEquals(listOf("2.", "3.", "1."), body.slice(4, body.value.length).paragraphsForLayout().map { it.marker })
    assertEquals(listOf(0, 2), body.slice(0, 4).paragraphs.map { it.start })
    assertEquals(listOf(TextAnchor(0, 2, audio)), right.anchors)
    assertEquals(listOf(source.spans.single().copy(start = 0, end = 3)), right.spans)
    assertEquals(PageText(), body.slice(0, 0))
    assertThrows(IllegalArgumentException::class.java) { PageText("🦊").slice(1, 2) }
  }

  @Test fun provisionalInsertionPreservesParagraphsAndTimesOnlyNewCharacters() {
    val editor = PageTextEditor(PageText("uno\ndue", anchors = listOf(TextAnchor(0, 7, audio))))
    editor.select(4)
    editor.toggleList(ParagraphList.CHECKLIST)
    editor.toggleChecked()
    editor.select(1)
    editor.toggleScript(TextScript.SUBSCRIPT)
    val batch = PendingTextEdits()
    batch.record(1, 0, 1)
    batch.record(1, 1, 3)
    assertTrue(batch.commit(editor, "u🦊\nno\ndue", newAudio))
    assertEquals(listOf(TextAnchor(0, 1, audio), TextAnchor(1, 4, newAudio), TextAnchor(4, 10, audio)), editor.page.anchors)
    assertEquals(7, editor.page.paragraphs.single().start)
    assertTrue(editor.page.paragraphs.single().style.checked)
    assertEquals(TextScript.SUBSCRIPT, editor.runs.single().style.script)
  }

  @Test fun pnRoundTripPreservesTypographyAndLegacyDefaultsHaveTheSameBytes() {
    val json = Json { encodeDefaults = true }
    assertEquals("""{"value":"","spans":[],"anchors":[]}""", json.encodeToString(PageText()))
    assertFalse("script" in json.encodeToString(TextStyle()))
    val editor = PageTextEditor(PageText("x\ny"))
    editor.select(0, 3)
    editor.applyPreset(TextPreset.TITLE)
    editor.toggleScript(TextScript.SUBSCRIPT)
    editor.setAlignment(ParagraphAlignment.CENTER)
    editor.toggleList(ParagraphList.CHECKLIST)
    editor.toggleChecked()
    val note = NotebookDocument(NoteInfo(), pages = listOf(NotePage(text = editor.page)))
    val file = File.createTempFile("typography", ".pn")
    try {
      ZipOutputStream(file.outputStream()).use {
        NotebookArchive.Plan(listOf(note), NotebookArchive.Profile.CURRENT).write(it, emptySet()) { error("No assets") }
      }
      assertEquals(note, NotebookArchive.readCurrent(file).single())
    } finally {
      file.delete()
    }
  }

  @Test fun invalidOffsetsAndInconsistentParagraphDataAreRejectedOnRead() {
    val format = ParagraphStyle(indent = 1)
    fun invalid(vararg starts: Int) = assertThrows(IllegalArgumentException::class.java) {
      PageText("ab\nc", paragraphs = starts.map { ParagraphSpan(it, format) })
    }
    invalid(-1)
    invalid(1)
    invalid(4)
    invalid(3, 3)
    invalid(3, 0)
    assertThrows(IllegalArgumentException::class.java) { ParagraphStyle(checked = true) }
    assertThrows(IllegalArgumentException::class.java) { ParagraphStyle(indent = -1) }
  }

  @Test fun arbitraryReplacementsKeepParagraphsSortedOnActualLineBoundaries() {
    val random = Random(458)
    val editor = PageTextEditor()
    repeat(750) {
      val old = editor.page.value
      val start = random.nextInt(old.length + 1)
      val end = random.nextInt(start, old.length + 1)
      editor.select(start, end)
      editor.toggleList(ParagraphList.entries.random(random))
      val text = listOf("x\n", "\n\n", "", "abc", "aa\nb\nc").random(random)
      editor.replace(start, end, text)
      assertEquals(old.replaceRange(start, end, text), editor.page.value)
      val offsets = editor.page.paragraphs.map { it.start }
      assertEquals(offsets.sorted().distinct(), offsets)
      assertTrue(offsets.all { it == 0 || editor.page.value[it - 1] == '\n' })
    }
  }
}
