package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

/** Lotto DP · Strokes go back by themselves only on the very same sheet: on another one they are offered apart. */
class InkContinuityTest {
  private fun stroke(id: String) = PenStroke(id = id, points = InkPoints.Builder().apply { add(1f, 1f, 0, .5f); add(9f, 9f, 8, .5f) }.build())
  private val base = NotebookDocument(info = NoteInfo(id = "nota"), revision = 3, pages = listOf(NotePage(id = "p", strokes = listOf(stroke("a")), text = PageText("Onde"))))
  private fun with(change: NotePage.() -> NotePage) = base.copy(revision = 4, pages = listOf(base.pages.single().run { copy(strokes = strokes + stroke("b")) }.change()))

  @Test fun aStrokeMoreIsTheSameSheet() {
    val changes = with { this }.inkChangesSince(base)
    assertFalse(changes.apart)
    assertEquals(listOf("b"), changes.additions.map { it.stroke.id })
    assertFalse("a sheet which goes on can have grown", with { copy(height = height + 100f) }.inkChangesSince(base).apart)
  }

  @Test fun anotherSheetUnderTheSameStrokesIsNot() {
    for ((what, page) in listOf<Pair<String, NotePage.() -> NotePage>>("other words" to { copy(text = PageText("Luce")) }, "another paper" to { copy(paper = Paper.GRID) },
      "another width" to { copy(width = width + 10f) })) assertTrue(what, with(page).inkChangesSince(base).apart)
  }
}
