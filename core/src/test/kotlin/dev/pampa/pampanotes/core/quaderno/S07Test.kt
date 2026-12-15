package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class S07Test {
  @get:Rule val folder = TemporaryFolder()

  @Test fun exactInkSurvivesFreshStoreAndKeepsOneStrokeAcrossBands() {
    val root = folder.newFolder()
    val note = NotebookStore(root).save(NotebookDocument(pages = listOf(S07.page())))
    val reopened = NotebookStore(root).load(note.info.id)
    assertEquals(note, reopened)
    assertFalse(reopened.paginated)
    val page = reopened.pages.single()
    assertEquals(1600f, page.width, 0f)
    assertEquals(38454f, page.height, 0f)
    assertEquals(5_533, page.strokes.size)
    assertEquals(680_481, page.strokes.sumOf { it.points.size })
    assertEquals(mapOf(122 to 3_756, 121 to 1_769, 1025 to 8), page.strokes.groupingBy { it.points.size }.eachCount())
    val crossing = page.strokes.single { it.id == "cross-0" }.points
    assertTrue(crossing.y(0) < S07.CROSSING_Y && crossing.y(1024) > S07.CROSSING_Y)
    assertEquals(7, page.strokes.count { it.id.startsWith("formula-") && it.points.y(0) > 38_000f })
  }
}
