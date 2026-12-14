package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.merge.MergeResult
import dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.text.BODY_SIZE
import dev.pampa.pampanotes.core.quaderno.text.DocumentOutline
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextAttribute
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import dev.pampa.pampanotes.core.quaderno.word.NotebookWord
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class Lotto5CraftCoreTest {

  private fun archiveRoundTrip(doc: NotebookDocument): Pair<NotebookDocument, String> {
    val dir = Files.createTempDirectory("lotto5-pn").toFile()
    try {
      val file = File(dir, "note.pn")
      val profile = NotebookArchive.Profile.PRIVATE
      ZipOutputStream(file.outputStream().buffered()).use { zip ->
        NotebookArchive.Plan(listOf(doc), profile).write(zip, emptySet()) { error("No blobs expected") }
      }
      val jsonText = ZipFile(file).use { zf ->
        zf.entries().asSequence()
          .joinToString("\n") { zf.getInputStream(it).readBytes().decodeToString() }
      }
      val reopened = ZipFile(file).use { NotebookArchive.read(it, profile, verifyAssets = true).single() }
      return reopened to jsonText
    } finally {
      dir.deleteRecursively()
    }
  }

  private fun exportDocxXml(doc: NotebookDocument): String {
    val out = ByteArrayOutputStream()
    NotebookWord.write(doc, out) { _, _, _, _ -> error("No raster graphics expected") }
    ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        if (entry.name == "word/document.xml") return zip.readBytes().decodeToString()
      }
    }
    error("word/document.xml missing from DOCX")
  }

  @Test fun heading3PresetAndOutlineLevelsAndForwardCompatFontRoundTrip() {
    val editor = PageTextEditor()
    editor.replace(0, 0, "Titolo uno\nSottotitolo due\nSezione tre\nTesto corpo")
    editor.select(0, 10); editor.applyPreset(TextPreset.TITLE)
    editor.select(11, 26); editor.applyPreset(TextPreset.SUBTITLE)
    editor.select(27, 38); editor.applyPreset(TextPreset.HEADING_3)

    assertEquals(TextPreset.HEADING_3, editor.formatting.preset)
    assertEquals(32f, editor.formatting.style.fontSize)
    assertTrue(editor.formatting.style.bold)

    // Applica font Serif alla sezione 3 e Monospace a una parola del corpo.
    editor.select(27, 38); editor.setFont(TextFont.SERIF)
    assertEquals(TextFont.SERIF.id, editor.formatting.style.font)
    editor.select(39, 44); editor.setFont(TextFont.MONOSPACE)
    assertEquals(TextFont.MONOSPACE.id, editor.formatting.style.font)

    // Selezione mista tra Serif e Monospace segnala TextAttribute.FONT in mixed.
    editor.select(30, 42)
    assertTrue(TextAttribute.FONT in editor.formatting.mixed)

    // Outline riconosce H1, H2, H3 in ordine esatto.
    val doc = NotebookDocument(pages = listOf(NotePage(text = editor.page)))
    val outline = DocumentOutline.extract(doc)
    assertEquals(listOf(1, 2, 3), outline.map { it.level })
    assertEquals(listOf("Titolo uno", "Sottotitolo due", "Sezione tre"), outline.map { it.title })

    // Round-trip PN v2: DEFAULT omette "font", SERIF/MONOSPACE persistono, chiave futura sconosciuta sopravvive.
    val futureSpan = TextSpan(45, 50, TextStyle(font = "slab_future_v9"))
    val withFuture = doc.copy(pages = listOf(doc.pages.single().copy(
      text = doc.pages.single().text.copy(spans = doc.pages.single().text.spans + futureSpan),
    )))
    val (reopened, json) = archiveRoundTrip(withFuture)
    assertEquals(withFuture.pages.single().text.spans, reopened.pages.single().text.spans)
    assertTrue("Serif font key must be encoded", json.contains("\"serif\""))
    assertTrue("Monospace font key must be encoded", json.contains("\"mono\""))
    assertTrue("Future unknown font must be preserved", json.contains("\"slab_future_v9\""))
    assertEquals(TextFont.DEFAULT, TextFont.fromId("slab_future_v9"))
    assertNull(TextFont.knownOrNull("slab_future_v9"))
    assertEquals(TextFont.DEFAULT, TextFont.knownOrNull(null))

    // Un documento con solo TextFont.DEFAULT non scrive mai la chiave "font" nel JSON PN v2.
    assertFalse("DEFAULT font must be omitted from TextStyle JSON", Json.encodeToString(TextStyle(bold = true)).contains("\"font\""))
    val plainDoc = NotebookDocument(pages = listOf(NotePage(text = PageText("Solo sans", listOf(TextSpan(0, 4, TextStyle(bold = true)))))))
    val (_, plainJson) = archiveRoundTrip(plainDoc)
    assertFalse("DEFAULT font must be omitted for PN v2 byte-compat", plainJson.contains("\"font\""))

    // Caratteri di controllo o font troppo lungo rifiutati dalla validazione.
    val badControl = NotebookDocument(pages = listOf(NotePage(text = PageText("abc", listOf(TextSpan(0, 3, TextStyle(font = "bad\nfont")))))))
    assertThrows(IllegalArgumentException::class.java) { badControl.validate() }
    val tooLong = NotebookDocument(pages = listOf(NotePage(text = PageText("abc", listOf(TextSpan(0, 3, TextStyle(font = "a".repeat(65))))))))
    assertThrows(IllegalArgumentException::class.java) { tooLong.validate() }
    assertFalse(editor.paste(PageText("abc", listOf(TextSpan(0, 3, TextStyle(font = "bad\u0000"))))))
  }

  @Test fun wordDocxEmitsEcma376RFontsBeforeBoldForSerifAndMonoOnly() {
    val text = PageText(
      value = "Sans SerifBold Mono Future",
      spans = listOf(
        TextSpan(0, 4, TextStyle(bold = true)),
        TextSpan(5, 14, TextStyle(bold = true, font = TextFont.SERIF.id)),
        TextSpan(15, 19, TextStyle(font = TextFont.MONOSPACE.id)),
        TextSpan(20, 26, TextStyle(font = "unknown_v99")),
      ),
    )
    val doc = NotebookDocument(pages = listOf(NotePage(text = text)))
    val xml = exportDocxXml(doc)

    assertTrue(
      "ECMA-376 requires <w:rFonts> before <w:b/> inside <w:rPr>",
      xml.contains("""<w:rPr><w:rFonts w:ascii="Georgia" w:hAnsi="Georgia" w:cs="Georgia"/><w:b/><w:bCs/>"""),
    )
    assertTrue(
      "Monospace must emit Courier New <w:rFonts>",
      xml.contains("""<w:rPr><w:rFonts w:ascii="Courier New" w:hAnsi="Courier New" w:cs="Courier New"/>"""),
    )
    assertFalse("Unknown future font must not be injected into XML", xml.contains("unknown_v99"))
  }

  @Test fun allSixNoteTemplatesBuildValidEditableRoundTrippingDocuments() {
    val copies = mapOf(
      NoteTemplateId.LECTURE_CORNELL to NoteTemplateCopy("Appunti Cornell", "Corso e data", "Punti principali", "Sintesi"),
      NoteTemplateId.MEETING to NoteTemplateCopy("Riunione", "Ordine del giorno", "Azioni", tableHeaders = listOf("Tema", "Chi", "Quando")),
      NoteTemplateId.CHECKLIST to NoteTemplateCopy("Lista attività", "Oggi", "In seguito"),
      NoteTemplateId.STUDY_SHEET to NoteTemplateCopy("Scheda di studio", "Concetti chiave", "Domande", tableHeaders = listOf("Concetto", "Spiegazione")),
      NoteTemplateId.MUSIC_STAFF to NoteTemplateCopy("Spartito"),
      NoteTemplateId.ISOMETRIC_SKETCH to NoteTemplateCopy("Schizzo isometrico"),
    )
    for (id in NoteTemplateId.entries) {
      val doc = buildTemplateNote(id, NoteInfo.ROOT, copies.getValue(id), spacing = 125, now = 1_700_000_000_000L)
      doc.validate()
      val (reopened, _) = archiveRoundTrip(doc)
      assertEquals("Round-trip failed for $id", doc.pages, reopened.pages)
      assertEquals("Title must persist for $id", copies.getValue(id).noteTitle, reopened.info.title)
    }

    val cornell = buildTemplateNote(NoteTemplateId.LECTURE_CORNELL, NoteInfo.ROOT, copies.getValue(NoteTemplateId.LECTURE_CORNELL))
    assertFalse(cornell.paginated)
    assertEquals(PaperTemplate.CORNELL, cornell.pages.single().paperTemplate)
    assertEquals(Paper.RULED, cornell.pages.single().paper)
    assertEquals(listOf(1, 2, 3, 3), DocumentOutline.extract(cornell).map { it.level })
    assertTrue(cornell.pages.single().text.paragraphs.count { it.style.list == ParagraphList.BULLET } >= 2)

    val meeting = buildTemplateNote(NoteTemplateId.MEETING, NoteInfo.ROOT, copies.getValue(NoteTemplateId.MEETING))
    assertEquals(1, meeting.pages.single().text.tables.size)
    assertEquals(listOf("Tema", "Chi", "Quando"), meeting.pages.single().text.tables.single().rows.first())
    assertEquals(3, meeting.pages.single().text.paragraphs.count { it.style.list == ParagraphList.CHECKLIST && !it.style.checked })

    val checklist = buildTemplateNote(NoteTemplateId.CHECKLIST, NoteInfo.ROOT, copies.getValue(NoteTemplateId.CHECKLIST))
    assertEquals(PaperTint.CREAM, checklist.pages.single().paperTint)
    assertEquals(5, checklist.pages.single().text.paragraphs.count { it.style.list == ParagraphList.CHECKLIST && !it.style.checked })

    val study = buildTemplateNote(NoteTemplateId.STUDY_SHEET, NoteInfo.ROOT, copies.getValue(NoteTemplateId.STUDY_SHEET))
    assertEquals(PaperTemplate.WIDE_MARGIN, study.pages.single().paperTemplate)
    assertEquals(PaperTint.CREAM, study.pages.single().paperTint)
    assertEquals(1, study.pages.single().text.tables.size)
    assertEquals(2, study.pages.single().text.paragraphs.count { it.style.list == ParagraphList.NUMBERED })

    val staff = buildTemplateNote(NoteTemplateId.MUSIC_STAFF, NoteInfo.ROOT, copies.getValue(NoteTemplateId.MUSIC_STAFF))
    assertTrue(staff.paginated)
    assertEquals(PaperTemplate.STAFF, staff.pages.single().paperTemplate)
    assertTrue(staff.pages.single().height > staff.pages.single().width)

    val iso = buildTemplateNote(NoteTemplateId.ISOMETRIC_SKETCH, NoteInfo.ROOT, copies.getValue(NoteTemplateId.ISOMETRIC_SKETCH))
    assertTrue(iso.paginated)
    assertEquals(PaperTemplate.ISOMETRIC, iso.pages.single().paperTemplate)
    assertTrue("Isometric sketch must be landscape A4", iso.pages.single().width > iso.pages.single().height)
    assertEquals("short", iso.pages.single().attributes["paper.basis"])
    assertEquals(BODY_SIZE, 28f)
  }

  @Test fun hardeningFontValidationAndMergePreservationAndTemplateUtf16Safety() {
    // M9 · Chiavi font di soli spazi o con surrogati UTF-16 spaiati rifiutate da validate(), format() e paste().
    val wsDoc = NotebookDocument(pages = listOf(NotePage(text = PageText("abc", listOf(TextSpan(0, 3, TextStyle(font = "   ")))))))
    assertThrows(IllegalArgumentException::class.java) { wsDoc.validate() }
    val loneSurrogateDoc = NotebookDocument(pages = listOf(NotePage(text = PageText("abc", listOf(TextSpan(0, 3, TextStyle(font = "bad\uD800font")))))))
    assertThrows(IllegalArgumentException::class.java) { loneSurrogateDoc.validate() }
    val editor = PageTextEditor(PageText("abc"))
    editor.select(0, 3)
    assertThrows(IllegalArgumentException::class.java) { editor.format { it.copy(font = "   ") } }
    assertThrows(IllegalArgumentException::class.java) { editor.format { it.copy(font = "\uD800") } }
    assertFalse(editor.paste(PageText("xy", listOf(TextSpan(0, 2, TextStyle(font = "  "))))))
    assertFalse(editor.paste(PageText("xy", listOf(TextSpan(0, 2, TextStyle(font = "a\uDC00"))))))

    // L14 · NotebookMerge.reconcile preserva TextStyle.font (inclusi font futuri sconosciuti) su modifiche indipendenti.
    val basePage = NotePage(
      text = PageText(
        value = "Intro\nCorpo",
        spans = listOf(
          TextSpan(0, 5, TextStyle(font = TextFont.SERIF.id)),
          TextSpan(6, 11, TextStyle(font = "slab_v99")),
        ),
      ),
    )
    val base = NotebookDocument(pages = listOf(basePage))
    val first = base.copy(info = base.info.copy(title = "Titolo locale"))
    val secondEd = PageTextEditor(basePage.text).apply {
      select(basePage.text.value.length)
      replace(basePage.text.value.length, basePage.text.value.length, " remoto")
    }
    val second = base.copy(pages = listOf(basePage.copy(text = secondEd.page)))
    val merged = NotebookMerge.reconcile(base, first, second)
    assertTrue("Independent title + text edits must merge cleanly", merged is MergeResult.Merged)
    val spans = (merged as MergeResult.Merged).note.pages.single().text.spans
    assertTrue("Serif span must survive 3-way merge", spans.any { it.style.font == TextFont.SERIF.id })
    assertTrue("Unknown future font must survive 3-way merge", spans.any { it.style.font == "slab_v99" })

    // M7 · Surrogati UTF-16 spaiati e coppie surrogato a cavallo di MAX_CELL_CHARS vengono sanificati senza eccezioni.
    val emoji = "\uD83D\uDE80" // 2 char UTF-16
    val boundaryHeader = "x".repeat(TextTable.MAX_CELL_CHARS - 1) + emoji
    val hostileCopy = NoteTemplateCopy(
      noteTitle = "Nota \uD800 rotta",
      primaryHeading = "Intestazione \uDC00",
      secondaryHeading = "Sezione \uD800",
      tableHeaders = listOf(boundaryHeader, "Col \uD800", "Col 3"),
      placeholderItems = listOf("Voce \uDC00"),
    )
    val built = buildTemplateNote(NoteTemplateId.MEETING, NoteInfo.ROOT, hostileCopy)
    built.validate()
    val firstHeader = built.pages.single().text.tables.single().rows.first().first()
    assertEquals(TextTable.MAX_CELL_CHARS - 1, firstHeader.length)
    assertFalse(firstHeader.last().isHighSurrogate())
  }
}
