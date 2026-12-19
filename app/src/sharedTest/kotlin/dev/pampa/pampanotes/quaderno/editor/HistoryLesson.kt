package dev.pampa.pampanotes.quaderno.editor

import android.view.View.MeasureSpec
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import org.junit.Assert.*

/** A two-page lesson. The last two pen strokes still belong to Redo
 * when a new part is added to the same (synthetic) recording. */
internal suspend fun historyLesson(root: File, sheet: NotebookSheet, gesture: suspend (() -> Unit) -> Unit) {
  val (part, wav) = lessonAudio(root)
  val store = NotebookStore(root.resolve("notes"))
  val note = store.save(NotebookDocument(info = NoteInfo(id = "lesson"), paginated = true,
    pages = listOf(NotePage(id = "a"), NotePage(id = "b")),
    recordings = listOf(Recording("voice", parts = listOf(part)))), mapOf(part.asset.sha256 to wav))
  val session = store.editSession(note, { page, _ -> page }, {})
  val pages = mutableListOf(note.pages)
  suspend fun verify() {
    assertTrue(session.flush())
    assertEquals(session.state.value.document, store.load(session.noteId))
    store.verifyAsset(session.noteId, part.asset)
  }
  gesture {
    sheet.noteId = session.noteId
    sheet.bind(note.pages, 0, NotebookTools(), false, true)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
  }
  repeat(70) { step ->
    val index = step / 5 % 2
    val current = pages.last()[index]
    val next = when {
      step % 5 == 0 -> current.copy(text = PageText(current.text.value + "Riga $step\n"))
      step % 5 == 2 -> current.copy(strokes = current.strokes.dropLast(1))
      else -> {
        val stroke = PenStroke(id = "s$step", brush = Brush.PENCIL, width = 6f,
          audio = AudioAnchor(part.id, step * 30L, step * 30L + 10L), points = InkPoints.Builder().apply {
            repeat(30) { i -> add(100f + i * 5, 120f + step * 10 + i % 3, i, .6f, .4f, .2f) }
          }.build())
        current.copy(strokes = current.strokes + stroke)
      }
    }
    pages += pages.last().toMutableList().apply { set(index, next) }
    gesture {
      session.showPage(index)
      assertEquals(next, session.editFrom(current, next))
      sheet.displayState(session.state.value, null)
      assertEquals(next, sheet.page)
    }
  }
  suspend fun step(redo: Boolean, state: Int) = gesture {
    assertTrue(sheet.stepHistory(session, redo))
    assertEquals(pages[state], session.state.value.document.pages)
    assertEquals(session.state.value.page, sheet.page)
  }
  verify()
  repeat(64) { i ->
    step(false, 69 - i)
    if (i == 31 || i == 63) verify()
  }
  assertFalse(session.state.value.canUndo)
  repeat(62) { i -> step(true, 7 + i) }
  val draft = CaptureDraft(recordingId = "voice", title = "Lezione", append = true)
  assertTrue(session.reserveRecording(draft))
  step(true, 69)
  assertEquals(draft, session.state.value.document.draft)
  assertTrue(session.finishRecording(draft.partId, part.copy(id = draft.partId), wav))
  step(true, 70)
  assertFalse(session.state.value.canRedo)
  assertEquals(listOf(part.id, draft.partId), session.state.value.document.recordings.single().parts.map { it.id })
  verify()
  assertTrue(session.finishIfSaved(session.state.value.document.revision))
}
