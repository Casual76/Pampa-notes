package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.word.NotebookWord
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class N6LinksAndTablesCoreTest {
  @get:Rule val temp = TemporaryFolder()

  @Test fun textLinksDetectSafeExternalUrlsAndRejectDangerousSchemes() {
    val body = buildString {
      append("Vedi https://it.wikipedia.org/wiki/Fisica_(scienza). ")
      append("Contatta mailto:prof@esempio.it, oppure http://esempio.org/guida?a=1&b=2! ")
      append("Rifiuta file:///etc/passwd content://app/secret javascript:alert(1) intent://scan/#Intent;end")
    }
    val links = TextLinks.find(body)
    assertEquals(
      listOf(
        "https://it.wikipedia.org/wiki/Fisica_(scienza)",
        "mailto:prof@esempio.it",
        "http://esempio.org/guida?a=1&b=2",
      ),
      links.map { it.url },
    )
    for (link in links) {
      assertEquals(link.url, body.substring(link.start, link.end))
    }
    assertNull(TextLinks.normalizeSafeUrl("file:///sdcard/note.pn"))
    assertNull(TextLinks.normalizeSafeUrl("content://dev.pampa.pampanotes/x"))
    assertNull(TextLinks.normalizeSafeUrl("javascript:alert(1)"))
    assertNull(TextLinks.normalizeSafeUrl("intent://foo#Intent;end"))
    assertNull(TextLinks.normalizeSafeUrl("https://esempio.it/\nheader"))
    assertNull(TextLinks.normalizeSafeUrl("https://esempio.it/" + "a".repeat(2100)))
  }

  @Test fun table3x4SurvivesEditUndoReopenSearchAndWordExport() = runBlocking {
    val store = NotebookStore(temp.newFolder("n6-notes"))
    val index = NotebookSearchIndex(temp.newFolder("n6-index"))
    try {
      val editor = PageTextEditor(PageText("Introduzione con https://esempio.it/corso"))
      editor.select(editor.page.value.length)
      val inserted = editor.insertTable(rows = 3, cols = 4, headerRow = true)
      val filledRows = listOf(
        listOf("Materia", "Giorno", "Aula", "Crediti"),
        listOf("Fisica", "Lunedì", "A1", "9"),
        listOf("Analisi & Logica", "Mercoledì", "B2", "12"),
      )
      assertTrue(editor.updateTable(inserted.id, filledRows, headerRow = true))

      // Digitazione prima della tabella sposta l'offset in modo esatto, anche con PendingTextEdits.
      val beforeOffset = editor.page.tables.single().offset
      val batch = PendingTextEdits()
      batch.record(0, 0, 5)
      assertTrue(batch.commit(editor, "PRE: " + editor.page.value))
      assertEquals(beforeOffset + 5, editor.page.tables.single().offset)
      assertEquals('\n', editor.page.value[editor.page.tables.single().offset])

      val doc = store.save(
        NotebookDocument(
          info = NoteInfo(title = "Piano studi"),
          pages = listOf(NotePage(text = editor.page)),
        ),
      )

      // 1. Sopravvive alla riapertura dal disco.
      val reopened = store.load(doc.info.id)
      val table = reopened.pages.single().text.tables.single()
      assertEquals(3, table.rows.size)
      assertEquals(4, table.columnCount)
      assertEquals("Analisi & Logica", table.rows[2][0])
      assertEquals("12", table.rows[2][3])

      // 2. La nota con tabella NON è vuota (recordingsOnly) ed è trovata dalla ricerca N5.
      assertFalse(doc.info.id in store.recordingsOnly(listOf(doc.info.id)))
      index.sync(store)
      val hit = index.search("Mercoledi")
      assertEquals(listOf(doc.info.id), hit.noteHits.map { it.noteId })

      // 3. Undo/Redo nella sessione conserva e ripristina la tabella in un passo solo.
      val session = NotebookSession(reopened) { d, f -> store.save(d, f) }
      val deleted = PageTextEditor(reopened.pages.single().text).apply { assertTrue(deleteTable(table.id)) }.page
      session.edit(reopened.pages.single().copy(text = deleted))
      assertTrue(session.state.value.page.text.tables.isEmpty())
      session.undo()
      assertEquals(table, session.state.value.page.text.tables.single())
      assertTrue(session.flush())

      // 4. Esportazione Word (.docx) genera una vera tabella <w:tbl> 3×4 e un <w:hyperlink> esterno!
      val docx = ByteArrayOutputStream()
      NotebookWord.write(reopened, docx) { _, _, _, _ -> error("no graphics expected") }
      val entries = mutableMapOf<String, String>()
      ZipInputStream(docx.toByteArray().inputStream()).use { zip ->
        var entry = zip.nextEntry
        while (entry != null) {
          entries[entry.name] = zip.readBytes().decodeToString()
          entry = zip.nextEntry
        }
      }
      val documentXml = entries.getValue("word/document.xml")
      val relsXml = entries.getValue("word/_rels/document.xml.rels")
      assertTrue("Word deve contenere <w:tbl>", documentXml.contains("<w:tbl>"))
      assertTrue("Word deve marcare la riga di intestazione", documentXml.contains("<w:tblHeader/>"))
      assertEquals(3, "<w:tr>".toRegex().findAll(documentXml).count())
      assertEquals(12, "<w:tc>".toRegex().findAll(documentXml).count())
      assertTrue("Word deve fare l'escape di & nelle celle", documentXml.contains("Analisi &amp; Logica"))
      assertTrue("Word deve contenere <w:hyperlink>", documentXml.contains("""<w:hyperlink r:id="link1">"""))
      assertTrue(
        "rels deve puntare all'URL esterno",
        relsXml.contains("""Id="link1"""") && relsXml.contains("""Target="https://esempio.it/corso"""") &&
          relsXml.contains("""TargetMode="External""""),
      )
      // M4 · Ordine ECMA-376 CT_TblCellMar: top, left, bottom, right
      assertTrue(
        "Ordine XSD tblCellMar atteso",
        documentXml.contains("""<w:tblCellMar><w:top w:w="80" w:type="dxa"/><w:left w:w="120" w:type="dxa"/><w:bottom w:w="80" w:type="dxa"/><w:right w:w="120" w:type="dxa"/></w:tblCellMar>"""),
      )
    } finally {
      index.close()
    }
  }

  @Test fun pendingTextEditsAtomicallyRemapCoexistingFigureAndTableWithoutCollision() {
    // B2 · Controesempio esatto della review: figura a 2 e tabella a 1 con 2 edit adiacenti fusi in un no-op testuale.
    val original = PageText(
      value = "a\n\nb",
      figures = listOf(TextFigure(offset = 2, height = 50)),
      tables = listOf(TextTable(id = "tbl-b2", offset = 1, rows = listOf(listOf("X")))),
    )
    val editor = PageTextEditor(original)
    val batch = PendingTextEdits()
    batch.record(0, 2, 1) // rimuove "a\n" (e la tabella a 1), sposta figura da 2 -> 1
    batch.record(1, 2, 3) // sostituisce "\nb" con "\n\nb"
    assertTrue(batch.commit(editor, "a\n\nb"))
    assertEquals(listOf(1), editor.page.figures.map { it.offset })
    assertTrue(editor.page.tables.isEmpty())
  }

  @Test fun continueTextPreservesTableAnchoredBeforeCutAndValidateRejectsDuplicateTableIds(): Unit = runBlocking {
    val store = NotebookStore(temp.newFolder("n6-h3"))
    // H3 · continueText(offset) non deve distruggere una tabella ancorata a offset - 1
    val tbl = TextTable(id = "tbl-keep", offset = 4, rows = listOf(listOf("A", "B")))
    val page = NotePage(text = PageText(value = "ciao\nseguito", tables = listOf(tbl)))
    val doc = store.save(NotebookDocument(pages = listOf(page), paginated = true))
    val session = NotebookSession(doc) { d, f -> store.save(d, f) }
    session.continueText(5)
    assertEquals(2, session.state.value.document.pages.size)
    assertEquals(listOf("tbl-keep"), session.state.value.document.pages[0].text.tables.map { it.id })
    assertEquals("seguito", session.state.value.document.pages[1].text.value)

    // M1 · validate() rifiuta TextTable.id duplicati tra pagine diverse
    val dup = TextTable(id = "dup-id", offset = 0, rows = listOf(listOf("1")))
    val invalid = NotebookDocument(
      pages = listOf(
        NotePage(text = PageText("\n", tables = listOf(dup))),
        NotePage(text = PageText("\n", tables = listOf(dup))),
      ),
    )
    assertThrows(IllegalArgumentException::class.java) { invalid.validate() }
  }

  @Test fun textLinksNormalizeUppercaseSchemesAndRejectXmlIllegalOrPhishingUrls() {
    // H6 · Schema normalizzato in minuscolo per Android IntentFilter
    assertEquals("https://ESEMPIO.IT/Path", TextLinks.normalizeSafeUrl("HTTPS://ESEMPIO.IT/Path"))
    assertEquals("mailto:Docente@Scuola.it", TextLinks.normalizeSafeUrl("MAILTO:Docente@Scuola.it"))
    // H7 · Rifiuta caratteri XML-illegali, BiDi, userInfo phishing e domini degeneri
    assertNull(TextLinks.normalizeSafeUrl("https://esempio.it/\uFFFF"))
    assertNull(TextLinks.normalizeSafeUrl("https://esempio.it/\u202Eevil"))
    assertNull(TextLinks.normalizeSafeUrl("https://trusted.com@evil.com/login"))
    assertNull(TextLinks.normalizeSafeUrl("https://.."))
    assertNull(TextLinks.normalizeSafeUrl("mailto:a@."))
    assertNull(TextLinks.normalizeSafeUrl("mailto:a@b.it?subject=x"))
  }

  @Test fun delayedImeTypingPreservesEditedDeletedAndUndoneTables(): Unit = runBlocking {
    val store = NotebookStore(temp.newFolder("n6-h4"))
    // H4 Controesempio A: modifica e cancellazione tabella in `current`, poi arriva callback IME ritardata da `before`.
    val tOld = TextTable(id = "t1", offset = 3, rows = listOf(listOf("old")))
    val tNew = tOld.copy(rows = listOf(listOf("new")))
    val beforePage = NotePage(id = "p1", text = PageText("abc\ndef", tables = listOf(tOld)))
    val editedImePage = beforePage.copy(
      text = PageText("xabc\ndef", tables = listOf(tOld.copy(offset = 4))),
    )
    val docEdited = store.save(NotebookDocument(pages = listOf(beforePage.copy(text = PageText("abc\ndef", tables = listOf(tNew))))))
    val sessionA = NotebookSession(docEdited) { d, f -> store.save(d, f) }
    sessionA.editFrom(beforePage, editedImePage)
    val afterEdit = sessionA.state.value.page.text
    assertEquals("xabc\ndef", afterEdit.value)
    assertEquals(listOf(tNew.copy(offset = 4)), afterEdit.tables)

    val docDeleted = store.save(NotebookDocument(pages = listOf(beforePage.copy(text = PageText("abc\ndef", tables = emptyList())))))
    val sessionDel = NotebookSession(docDeleted) { d, f -> store.save(d, f) }
    sessionDel.editFrom(beforePage, editedImePage)
    assertEquals("xabc\ndef", sessionDel.state.value.page.text.value)
    assertTrue("La tabella eliminata non deve risorgere su IME ritardata", sessionDel.state.value.page.text.tables.isEmpty())

    // H4 Controesempio B: Undo di `deleteTable` ripristina `tOld` in `current`, poi arriva IME da `before` (tables = []).
    val beforeEmpty = NotePage(id = "p2", text = PageText("abc\ndef", tables = emptyList()))
    val imeFromEmpty = beforeEmpty.copy(text = PageText("xabc\ndef", tables = emptyList()))
    val docRestored = store.save(NotebookDocument(pages = listOf(beforeEmpty.copy(text = PageText("abc\ndef", tables = listOf(tOld))))))
    val sessionUndo = NotebookSession(docRestored) { d, f -> store.save(d, f) }
    sessionUndo.editFrom(beforeEmpty, imeFromEmpty)
    val afterUndo = sessionUndo.state.value.page.text
    assertEquals("xabc\ndef", afterUndo.value)
    assertEquals(listOf(tOld.copy(offset = 4)), afterUndo.tables)
  }
}
