package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReadingPositionsTest {
  private val prefs = ApplicationProvider.getApplicationContext<Context>()
    .getSharedPreferences("quaderno.test.reading", Context.MODE_PRIVATE)

  @Test fun revisitingANoteOrReorderingItsPagesRestoresItsOwnLensById() {
    val pages = List(3) { NotePage() }
    val note = NotebookDocument(pages = pages, paginated = true)
    val book = ReadingPositions(prefs)
    val first = book.view(note.info.id, pages[0].id)
    first[0] = 2.0
    val current = book.view(note.info.id, pages[2].id)
    doubleArrayOf(3.0, 257.5, 800.75).copyInto(current)
    book.save(note.info.id, pages[2].id)
    val opened = ReadingPositions(prefs)
    assertEquals(pages[2].id, opened.lastPage(note.copy(pages = pages.reversed())))
    assertArrayEquals(current, opened.view(note.info.id, pages[2].id), 0.0)
    assertEquals(2.0, opened.view(note.info.id, pages[0].id)[0], 0.0)
    assertNull(opened.lastPage(note.copy(pages = pages.dropLast(1))))
    assertNull(opened.lastPage(note.copy(info = NoteInfo())))
    assertNull(opened.lastPage(note.copy(info = note.info.copy(trashedAt = 1))))
    assertEquals(0.0, opened.view(newId(), pages[0].id)[0], 0.0)
  }

  @Test fun d43_aLensZoomedOutTo75PercentIsRememberedButNothingSmaller() {
    val note = NotebookDocument()
    val page = note.pages.single().id
    val book = ReadingPositions(prefs)
    doubleArrayOf(0.75, 540.0, 1200.0).copyInto(book.view(note.info.id, page))
    book.save(note.info.id, page)
    assertArrayEquals(doubleArrayOf(0.75, 540.0, 1200.0), ReadingPositions(prefs).view(note.info.id, page), 0.0)
    val other = NotebookDocument()
    val otherPage = other.pages.single().id
    doubleArrayOf(0.5, 540.0, 1200.0).copyInto(book.view(other.info.id, otherPage))
    book.save(other.info.id, otherPage)
    assertEquals(0.0, ReadingPositions(prefs).view(other.info.id, otherPage)[0], 0.0)
  }

  @Test fun theListIsBoundedAndIgnoresInvalidValuesWithoutKeepingAnyNoteText() {
    val notes = List(7) { NotebookDocument(info = NoteInfo(title = "a private phrase")) }
    val book = ReadingPositions(prefs, capacity = 3)
    for (note in notes) {
      val pageId = note.pages.single().id
      val view = book.view(note.info.id, pageId)
      doubleArrayOf(2.0, 300.0, 400.0).copyInto(view)
      book.save(note.info.id, pageId)
    }
    val opened = ReadingPositions(prefs, capacity = 3)
    assertEquals(3, notes.count { opened.lastPage(it) != null })
    assertNull(opened.lastPage(notes[0]))
    assertFalse(prefs.all.toString().contains("a private phrase"))
    val last = notes.last()
    val page = last.pages.single().id
    val invalid = opened.view(last.info.id, page)
    invalid[0] = Double.NaN
    opened.save(last.info.id, page)
    val after = ReadingPositions(prefs).view(last.info.id, page)
    assertTrue(after.all { it.isFinite() })
    for (key in prefs.all.keys) prefs.edit().putString(key, "not a position").apply()
    assertNull(ReadingPositions(prefs).lastPage(last))
  }

  @Test fun visitingEightyPagesKeepsTheReadingPointOfTheOtherRecentNotes() {
    val first = NotebookDocument()
    val second = NotebookDocument()
    val lecture = NotebookDocument(paginated = true, pages = List(80) { NotePage() })
    val old = doubleArrayOf(2.0, 480.0, 68_000.0)
    val book = ReadingPositions(prefs)
    for (note in listOf(first, second)) {
      old.copyInto(book.view(note.info.id, note.pages.single().id))
      book.save(note.info.id, note.pages.single().id)
    }
    lecture.pages.forEachIndexed { order, page ->
      doubleArrayOf(1.5, 500.0, 100.0 + order).copyInto(book.view(lecture.info.id, page.id))
    }
    book.save(lecture.info.id, lecture.pages.last().id)
    val reopened = ReadingPositions(prefs)
    for (note in listOf(first, second)) {
      assertEquals(note.pages.single().id, reopened.lastPage(note))
      assertArrayEquals(old, reopened.view(note.info.id, note.pages.single().id), 0.0)
    }
    assertEquals(lecture.pages.last().id, reopened.lastPage(lecture))
    assertEquals(179.0, reopened.view(lecture.info.id, lecture.pages.last().id)[2], 0.0)
    assertEquals(48, org.json.JSONArray(prefs.getString("places", null)).length())
  }

  @Test fun aSecondPageInAnAlreadyFullBookDoesNotEvictAnUnrelatedNote() {
    val book = ReadingPositions(prefs, capacity = 2)
    val a = NotebookDocument()
    val b = NotebookDocument(paginated = true, pages = listOf(NotePage(), NotePage()))
    book.save(a.info.id, a.pages.first().id)
    book.save(b.info.id, b.pages.first().id)
    book.save(b.info.id, b.pages.last().id)
    val reopened = ReadingPositions(prefs, capacity = 2)
    assertEquals(a.pages.first().id, reopened.lastPage(a))
    assertEquals(b.pages.last().id, reopened.lastPage(b))
  }
}
