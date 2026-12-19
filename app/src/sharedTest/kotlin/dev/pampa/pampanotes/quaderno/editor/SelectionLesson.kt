package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.view.View.MeasureSpec
import dev.pampa.pampanotes.core.quaderno.ink.SelectionEdits
import dev.pampa.pampanotes.core.quaderno.ink.tipRadius
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.ReadingPositions
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import org.junit.Assert.*

/** Duplicate in the tight corner, drag only the copy, then transfer the
 * original onto a smaller page. All checks use a synthetic note and WAV. */
internal suspend fun selectionLesson(root: File, sheet: NotebookSheet, gesture: suspend (() -> Unit) -> Unit) {
  val (part, wav) = lessonAudio(root)
  val tip = PenStroke(id = "pencil", brush = Brush.PENCIL, width = 20f, audio = AudioAnchor("part", 100, 160),
    points = InkPoints.Builder().apply { add(1056f, 1490f, 0, 1f, 1.3f, 0f) }.build())
  val radius = tip.tipRadius(0)
  assertTrue(radius > 23f)
  val pages = listOf(NotePage(id = "a", strokes = listOf(tip)),
    NotePage(id = "b", width = 720f, height = 900f, strokes = listOf(tip.copy(id = "prior", audio = null,
      points = InkPoints.Builder().apply { add(210f, 300f, 0) }.build()))))
  val store = NotebookStore(root.resolve("notes"))
  val note = store.save(NotebookDocument(info = NoteInfo(id = "lesson"), paginated = true, pages = pages,
    recordings = listOf(Recording("voice", parts = listOf(part)))), mapOf(part.asset.sha256 to wav))
  val session = store.editSession(note, { page, _ -> page }, {})
  val reading = ReadingPositions(sheet.context.getSharedPreferences("quaderno-selection-lesson", Context.MODE_PRIVATE))
  val ids = setOf(tip.id)
  suspend fun verify() {
    assertTrue(session.flush())
    assertEquals(session.state.value.document, store.load(session.noteId))
    store.verifyAsset(session.noteId, part.asset)
  }
  gesture {
    sheet.noteId = session.noteId
    sheet.commitPage = { old, next -> session.editFrom(old, next) }
    sheet.bind(note.pages, 0, NotebookTools(selected = EditorTool.LASSO), false, true)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
    sheet.selectWhenShown(ids)
    val from = sheet.page
    val next = checkNotNull(SelectionEdits.duplicateIn(session.state.value.document, from, ids))
    checkNotNull(session.editFrom(from, next))
    sheet.showSelectionResult(session, reading, from)
    val copy = sheet.page.strokes.last()
    assertEquals(setOf(copy.id), sheet.selectedObjects()?.first)
    assertTrue(checkNotNull(sheet.selectionOutline()).centerY() in 0f..sheet.height.toFloat())
    assertEquals(1038f, copy.points.x(0), .001f)
    assertEquals(1472f, copy.points.y(0), .001f)
    assertNull(copy.audio)
    sheet.selection.begin(Grip.MOVE, SheetPoint(1038.0, 1472.0))
    sheet.selection.drag(SheetPoint(1300.0, 1700.0))
    sheet.selection.finish()
    val moved = sheet.page.strokes.last()
    assertEquals(copy.id, moved.id)
    assertEquals(sheet.page.width, moved.points.x(0) + radius, .001f)
    assertEquals(sheet.page.height, moved.points.y(0) + radius, .001f)
    assertEquals(tip, sheet.page.strokes.first())
  }
  verify()
  val from = session.state.value.page
  val target = session.state.value.document.pages[1]
  assertTrue(session.transferSelectionAsync(from, ids, target.id, copy = false))
  gesture {
    sheet.showSelectionResult(session, reading, target)
    assertEquals(ids, sheet.selectedObjects()?.first)
    assertTrue(checkNotNull(sheet.selectionOutline()).centerY() in 0f..sheet.height.toFloat())
    val arrival = sheet.page.strokes.last()
    assertEquals(tip.audio, arrival.audio)
    assertEquals(720f, arrival.points.x(0) + radius, .001f)
    assertEquals(900f, arrival.points.y(0) + radius, .001f)
    assertEquals(target.strokes.first(), sheet.page.strokes.first())
  }
  verify()
  gesture {
    assertTrue(sheet.stepHistory(session, redo = false, reading))
    assertEquals(from, sheet.page)
    assertNull(sheet.selectedObjects())
  }
  verify()
  gesture {
    assertTrue(sheet.stepHistory(session, redo = true, reading))
    assertEquals(target.id, sheet.page.id)
    assertEquals(tip.audio, sheet.page.strokes.last().audio)
  }
  verify()
}
