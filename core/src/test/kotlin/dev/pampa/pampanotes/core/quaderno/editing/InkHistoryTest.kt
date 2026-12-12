package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class InkHistoryTest {
  private val points = InkPoints.Builder(4000).apply {
    repeat(4000) { add(240f + it % 10, 70f, it) }
  }.build()
  private val stroke = PenStroke(brush = Brush.MONOLINE, points = points)
  private val source = NotePage(strokes = listOf(stroke))
  private val target = NotePage(width = 160f, height = 180f)
  private val note = NotebookDocument(pages = listOf(source, target), paginated = true)

  private fun open(value: NotebookDocument = note) = NotebookSession(value, 210_000L) { next, _ ->
    next.validate()
    next.copy(revision = next.revision + 1)
  }

  @Test fun repeatedlyCopyingToANarrowPageCannotAccumulateUnboundedTranslatedBuffers() = runBlocking {
    val session = open()
    repeat(20) {
      session.showPage(0)
      assertTrue(session.transferSelectionAsync(source, setOf(stroke.id), target.id, true))
      val current = session.state.value.page
      assertNotSame(points, current.strokes.single().points)
      session.edit(current.copy(strokes = emptyList()))
    }
    assertTrue(withTimeout(5_000) { session.flush() })
    var depth = 0
    var copies = 0
    while (session.state.value.canUndo) {
      session.undo()
      if (session.state.value.document.pages[1].strokes.isNotEmpty()) copies++
      depth++
    }
    assertEquals(2, copies)
    assertTrue(depth in 3..5)
    repeat(depth) { session.redo() }
    assertTrue(session.state.value.document.pages[1].strokes.isEmpty())
    assertFalse(session.state.value.canRedo)
    assertTrue(withTimeout(5_000) { session.flush() })
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
  }

  @Test fun unchangedSharedInkDoesNotCostItsFullSizeForEachUndoOrRedoStep() = runBlocking {
    val shared = target.copy(width = 350f)
    val session = open(note.copy(pages = listOf(source, shared)))
    repeat(12) {
      session.showPage(0)
      assertTrue(session.transferSelection(source, setOf(stroke.id), shared.id, true))
      val current = session.state.value.page
      assertSame(points, current.strokes.single().points)
      session.edit(current.copy(strokes = emptyList()))
    }
    repeat(24) {
      assertTrue(session.state.value.canUndo)
      session.undo()
    }
    assertFalse(session.state.value.canUndo)
    repeat(24) {
      assertTrue(session.state.value.canRedo)
      session.redo()
    }
    assertFalse(session.state.value.canRedo)
    assertTrue(withTimeout(5_000) { session.flush() })
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
  }

  @Test fun replacingTheSameStrokeCountsOnlyRetiredGeometryAndHonorsBothHistoryDirections() = runBlocking {
    val session = open()
    repeat(16) {
      val current = session.state.value.page
      val old = current.strokes.single()
      session.edit(current.copy(strokes = listOf(old.copy(points = old.points.translated(1f, 0f)))))
    }
    session.undo()
    session.undo()
    assertEquals(254f, session.state.value.page.strokes.single().points.x(0))
    assertFalse(session.state.value.canUndo)
    assertTrue(session.state.value.canRedo)
    session.redo()
    session.redo()
    assertEquals(256f, session.state.value.page.strokes.single().points.x(0))
    assertFalse(session.state.value.canRedo)
    session.undo()
    session.rename("Nuovo ramo")
    assertFalse(session.state.value.canRedo)
    assertTrue(withTimeout(5_000) { session.flush() })
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
  }
}
