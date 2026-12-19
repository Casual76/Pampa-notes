package dev.pampa.pampanotes.quaderno.text

import android.content.ClipData
import android.os.Parcel
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import java.io.File
import org.junit.Assert.*

/** Use Android's real serialization without reading or changing the person's clipboard. */
internal suspend fun transferLesson(root: File) {
  val rows = listOf(listOf("Oggetto", "Colore"), listOf("☕", "blu"), listOf("🍃", "verde"))
  val source = PageText("Appunti\nEsercizio", listOf(TextSpan(1, 10, TextStyle(bold = true))),
    paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(list = ParagraphList.CHECKLIST, checked = true))),
    tables = listOf(TextTable("original", 7, rows)))
  val encoded = BodyClipboard.encode(source)
  assertTrue(BodyClipboard.canCut(source, encoded))
  val parcel = Parcel.obtain()
  val restored = try {
    ClipData.newPlainText("", encoded).writeToParcel(parcel, 0)
    parcel.setDataPosition(0)
    ClipData.CREATOR.createFromParcel(parcel)
  } finally { parcel.recycle() }
  val text = checkNotNull(restored.getItemAt(0).text)
  assertEquals("Appunti\nOggetto\tColore\n☕\tblu\n🍃\tverde\nEsercizio", text.toString())
  val clip = BodyClipboard.decode(text)
  assertEquals(source, clip.copy(tables = clip.tables.map { it.copy(id = "original") }))

  val store = NotebookStore(root)
  val note = store.save(NotebookDocument(info = NoteInfo(id = "lesson"), pages = listOf(NotePage(text = source))))
  val session = NotebookSession(note) { current, files -> store.save(current, files) }
  suspend fun reopen(): PageText {
    assertTrue(session.flush())
    val disk = NotebookStore(root).load(note.info.id)
    assertEquals(session.state.value.document, disk)
    return disk.pages.single().text
  }
  val page = session.state.value.page
  val editor = PageTextEditor(page.text)
  editor.replace(0, source.value.length, "")
  session.editFrom(page, page.copy(text = editor.page))
  val empty = reopen()
  assertTrue(empty.tables.isEmpty())
  val blank = session.state.value.page
  assertTrue(editor.pasteClipboard(clip))
  session.editFrom(blank, blank.copy(text = editor.page))
  val pasted = reopen()
  assertNotEquals("original", pasted.tables.single().id)
  assertEquals(source, pasted.copy(tables = pasted.tables.map { it.copy(id = "original") }))
  session.undo()
  assertEquals(empty, reopen())
  session.undo()
  assertEquals(source, reopen())
  session.redo()
  session.redo()
  assertEquals(pasted, reopen())
}
