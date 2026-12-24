package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.ink.PrintedHighlight
import dev.pampa.pampanotes.core.quaderno.ink.PrintedLine
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LottoCFTest {
  @get:Rule val folder = TemporaryFolder()

  /** Its sides say 1000 to 1200, and turned by a quarter it is seen from 800 to 1400. */
  @Test fun aTurnedPhotoIsNotPushedOutOfThePageByNewSpace() {
    val photo = PageImage("foto", Asset("a".repeat(64), 10, "image/png"), 100f, 1000f, 600f, 200f, rotation = 90f)
    fun session(image: PageImage) = NotebookSession(NotebookDocument(paginated = true, pages = listOf(NotePage(id = "p", height = 1528f, images = listOf(image))))) { note, _ -> note }
    val one = session(photo)
    assertTrue(one.insertVerticalSpace(0, 500f, 240f))
    assertEquals("it stops where it touches the edge", 1128f, one.state.value.page.images.single().top, .01f)
    val back = session(photo)
    assertTrue(back.insertVerticalSpace(0, 700f, -500f))
    assertEquals("and does not go over what is above", 900f, back.state.value.page.images.single().top, .01f)
    // It begins above the cut: it is not the photo of what comes below.
    assertFalse(session(photo).insertVerticalSpace(0, 900f, 100f))
    val straight = session(photo.copy(rotation = 0f))
    assertTrue(straight.insertVerticalSpace(0, 900f, 240f))
    assertEquals(1240f, straight.state.value.page.images.single().top, .01f)
  }

  @Test fun theNotesWhichCouldNotBeWrittenAreNamed() {
    val library = folder.newFolder()
    val store = NotebookStore(library)
    fun note(id: String, vararg tags: String) = store.save(NotebookDocument(info = NoteInfo(id = id, tags = tags.toSet())))
    note("a", "Fisica"); note("b", "Fisica", "Esame"); note("c", "Fisica")
    val stuck = File(library, "c.pn.next").apply { mkdir(); resolve("occupato").createNewFile() }
    fun failed(work: (MutableCollection<String>) -> Int): Pair<Int, List<String>> { val out = mutableListOf<String>(); return work(out) to out }
    assertEquals("the one which had it already is not one which failed", 1 to listOf("c"), failed { store.batchUpdateTags(listOf("a", "b", "c"), listOf("Esame"), failed = it) })
    stuck.deleteRecursively()
    // The disk takes nothing more.
    assertTrue(library.setWritable(false))
    try {
      assertEquals(0 to listOf("a", "b", "c"), failed { store.renameTagGlobally("Fisica", "Fisica 2", it) }.let { (count, ids) -> count to ids.sorted() })
      assertEquals(0 to listOf("a", "b", "c"), failed { store.deleteTagGlobally("Fisica", it) }.let { (count, ids) -> count to ids.sorted() })
    } finally { library.setWritable(true) }
    assertEquals(3 to emptyList<String>(), failed { store.renameTagGlobally("Fisica", "Fisica 2", it) })
    assertEquals(3 to emptyList<String>(), failed { store.deleteTagGlobally("Fisica 2", it) })
  }

  /** Lotti CD e CE · Recoloured on a page which has been turned, a line still has its minute. */
  @Test fun aLineOnItsSideKeepsItsMinuteToo() {
    val then = AudioAnchor("lezione", 5_000)
    val word = PrintedLine(100f, 200f, 124f, 400f, vertical = true)
    val page = PrintedHighlight.mark(NotePage(), listOf(word), 1, then)
    val again = PrintedHighlight.mark(page, listOf(word), 2, null)
    assertEquals(listOf(then), again.strokes.map { it.audio })
    assertEquals(2, again.strokes.single().color)
  }
}
