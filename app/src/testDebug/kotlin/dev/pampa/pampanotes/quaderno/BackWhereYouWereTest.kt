package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto AU · Android ended the process: the open note comes back in reading mode if it was, with the cursor where it was. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class BackWhereYouWereTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val desk by lazy {
    SideBySide(rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }
  private val close = R.string.qlotto6_split_close

  private fun SideBySide.reading() = rule.runOnIdle { editor().readingOnly }
  private fun SideBySide.cursor() = rule.runOnIdle { editor().editor.let { it.selectionStart to it.selectionEnd } }
  private fun SideBySide.typing(start: Int, end: Int = start) {
    if (rule.runOnIdle { editor().tools.selected } != EditorTool.TEXT) tap(R.string.qtools_keyboard)
    Contacts().tap(at(editor(), .3f, .2f)); settle()
    rule.runOnIdle { editor().editor.setSelection(start, end) }; settle()
    assertEquals(start to end, cursor())
  }
  private fun SideBySide.change(edit: (NotebookDocument) -> NotebookDocument) {
    model.store.save(edit(model.store.load(lesson.info.id)))
  }
  /** Everything the saved state holds, as text. */
  private fun SideBySide.left(): String {
    rule.runOnUiThread { handle.savedStateProvider().saveState() }
    fun text(value: Any?): String = when (value) {
      is android.os.Bundle -> value.keySet().joinToString(prefix = "{", postfix = "}") { @Suppress("DEPRECATION") "$it=${text(value.get(it))}" }
      is IntArray -> value.toList().toString()
      else -> value.toString()
    }
    return handle.keys().joinToString { "$it=${text(handle.get<Any?>(it))}" }
  }

  @Test fun readingModeNextToAnotherNote() = desk.run {
    openBoth(); tap(R.string.qn_reading); assertTrue(reading())
    dieAndReturn()
    assertEquals(lesson.info.id, model.session!!.noteId)
    assertTrue(reading()); assertNotNull(pane())
    // It is a choice like any other: it can be left, and a second death keeps that too.
    tap(R.string.qn_reading_leave); assertFalse(reading())
    dieAndReturn(); assertFalse(reading())
    val before = strokes().size
    draw(at(editor(), .25f, .7f)); assertEquals(before + 1, strokes().size)
  }
  @Test fun readingModeAlone() = desk.run {
    openBoth(); tapPane(close); tap(R.string.qn_reading)
    dieAndReturn(); assertTrue(reading())
    val before = strokes().size
    draw(at(editor(), .25f, .7f)); assertEquals("reading: no ink", before, strokes().size)
    dieAndReturn(); assertTrue("twice in a row", reading())
  }

  @Test fun theCursorAlone() = desk.run {
    openBoth(); tapPane(close); typing(37)
    dieAndReturn(); assertEquals(37 to 37, cursor())
    rule.runOnIdle { editor().editor.let { it.text!!.insert(it.selectionStart, "QUI") } }; settle()
    waitForTheFile()
    assertEquals(37, model.store.load(lesson.info.id).pages.first().text.value.indexOf("QUI"))
  }
  @Test fun theCursorNextToAnotherNoteOnTheThirdPage() = desk.run {
    openBoth(); rule.runOnIdle { editor().scrollToPage(2) }; settle(); typing(21, 29)
    dieAndReturn()
    assertEquals(2, half(editor()).page); assertEquals("a selection too", 21 to 29, cursor())
  }
  @Test fun theCursorAfterARotationAndAProcess() = desk.run {
    openBoth(); tapPane(close); typing(37)
    recreate(); settle(); assertEquals(37 to 37, cursor())
    dieAndReturn(); assertEquals(37 to 37, cursor())
    recreate(); settle(); assertEquals(37 to 37, cursor())
  }

  @Test fun aShorterTextTakesTheCursorToItsEnd() = desk.run {
    openBoth(); tapPane(close); typing(37)
    dieAndReturn { change { it.copy(pages = it.pages.map { page -> page.copy(text = PageText("Corto")) }) } }
    assertEquals(5 to 5, cursor())
  }
  @Test fun theCursorNeverSplitsACharacter() = desk.run {
    openBoth(); tapPane(close); typing(6)
    dieAndReturn { change { it.copy(pages = it.pages.map { page -> page.copy(text = PageText("Corto\uD83D\uDE00 e lungo")) }) } }
    assertEquals(5 to 5, cursor())
  }
  @Test fun aFlagIsOneCharacter() = desk.run {
    openBoth(); tapPane(close); typing(7)
    dieAndReturn { change { it.copy(pages = it.pages.map { page -> page.copy(text = PageText("Corto\uD83C\uDDEE\uD83C\uDDF9 e lungo")) }) } }
    assertNotEquals("in the middle of the flag", 7 to 7, cursor())
  }
  /** The same numbers are other words: they would be replaced by the first key. */
  @Test fun aSelectionInATextWrittenElsewhereBecomesACursor() = desk.run {
    openBoth(); tapPane(close); typing(21, 29)
    dieAndReturn { change { it.copy(pages = it.pages.map { page -> page.copy(text = PageText("Aggiunta altrove.\n${page.text.value}")) }) } }
    assertEquals(29 to 29, cursor())
  }
  /** Ink written elsewhere changes the revision, not the words. */
  @Test fun aSelectionSurvivesInkWrittenElsewhere() = desk.run {
    openBoth(); tapPane(close); typing(21, 29)
    dieAndReturn { change { it.copy(pages = it.pages.map { page -> page.copy(strokes = page.strokes.dropLast(1)) }) } }
    assertEquals(21 to 29, cursor())
  }
  @Test fun aPageWhichHasGoneLeavesTheOneInItsPlace() = desk.run {
    openBoth(); tapPane(close); rule.runOnIdle { editor().scrollToPage(2) }; settle(); typing(21); tap(R.string.qn_reading)
    dieAndReturn { change { it.copy(pages = it.pages.take(2) + it.pages.drop(3)) } }
    assertEquals(2, half(editor()).page); assertTrue(reading())
    assertEquals("a page never written on starts from its beginning", 0 to 0, cursor())
  }
  @Test fun theLastPageHasGone() = desk.run {
    openBoth(); tapPane(close); rule.runOnIdle { editor().scrollToPage(3) }; settle()
    dieAndReturn { change { it.copy(pages = it.pages.take(2)) } }
    assertEquals(1, half(editor()).page)
  }

  @Test fun theOtherNoteStartsFromItsOwnPlace() = desk.run {
    openBoth(); typing(37); tap(R.string.qn_reading)
    swap(); assertFalse("reading belongs to the lesson", reading()); assertEquals(0 to 0, cursor())
    dieAndReturn()
    assertEquals(exercises.info.id, model.session!!.noteId)
    assertFalse(reading()); assertEquals(0 to 0, cursor())
  }
  @Test fun theLibraryLeavesNothing() = desk.run {
    openBoth(); typing(37); tap(R.string.qn_reading)
    rule.runOnUiThread { model.close() }; settle()
    assertFalse(left(), lesson.info.id in left())
    dieAndReturn(); assertNull(model.session)
    open(lesson); assertFalse(reading())
  }
  /** Android can end the process again before the note is back. */
  @Test fun twoDeathsBeforeTheNoteIsBack() = desk.run {
    openBoth(); tapPane(close); typing(37); tap(R.string.qn_reading)
    dieAndReturn {
      rule.runOnUiThread { handle.savedStateProvider().saveState() }
      val kept = androidx.lifecycle.SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) })
      rule.runOnUiThread { QuadernoViewModel(app, kept); kept.savedStateProvider().saveState() }
      assertTrue(kept.get<android.os.Bundle>("place")!!.getBoolean("reading"))
    }
    assertTrue(reading())
  }

  /** The same while its file is being read: the note, its page, its place and the note beside it are still to come. */
  @Test fun endedWhileTheNoteIsBeingRead() = desk.run {
    openBoth(); rule.runOnIdle { editor().scrollToPage(2) }; settle(); typing(21); tap(R.string.qn_reading)
    dieAndReturn {
      rule.runOnUiThread { handle.savedStateProvider().saveState() }
      val kept = androidx.lifecycle.SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) })
      val all = kept.keys()
      // Whoever removes a key also gives up its live data: this sees it however quick the file is.
      lateinit var note: Any
      rule.runOnUiThread { note = kept.getLiveData<String>("note") }
      lateinit var second: QuadernoViewModel
      rule.runOnUiThread { second = QuadernoViewModel(app, kept) }
      val end = System.nanoTime() + 20_000_000_000L
      var steps = 0
      while (rule.runOnUiThread<Boolean> { second.session == null }) {
        assertTrue("the note never returns", System.nanoTime() < end)
        rule.runOnUiThread {
          if (second.session != null) return@runOnUiThread
          kept.savedStateProvider().saveState()
          assertTrue("step ${steps++}: ${kept.keys()} instead of $all", kept.keys().containsAll(all))
          assertFalse("step $steps: the place", kept.get<android.os.Bundle>("place")!!.isEmpty)
          ShadowLooper.runMainLooperOneTask()
        }
      }
      rule.runOnUiThread { assertSame("the note was never forgotten", note, kept.getLiveData<String>("note")) }
      rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); !second.busy }
    }
    assertEquals(2, half(editor()).page); assertTrue(reading()); assertEquals(21 to 21, cursor()); assertNotNull(pane())
  }
  /** A note which can no longer be opened does not come back for ever. */
  @Test fun aNoteWhichHasGoneLeavesNoPlace() = desk.run {
    openBoth(); typing(37)
    dieAndReturn { change { it.copy(info = it.info.copy(trashedAt = System.currentTimeMillis())) } }
    assertNull(model.session)
    val state = left()
    assertTrue(state, "place={}" in state)
    for (key in listOf("note", "page", "reference", "unsupported")) assertNull("$key: $state", handle.get<Any?>(key))
    rule.runOnUiThread { model.message = null }; dieAndReturn()
    assertNull(model.session); assertNull(model.message)
  }

  // ---------- D54 ----------

  @Test fun protectedWhileTheAppWasDeadAndEndedAgain() = desk.run {
    openBoth(); tapPane(close); typing(37)
    dieAndReturn {
      change { it.copy(info = it.info.copy(locked = true)) }
      rule.runOnUiThread { handle.savedStateProvider().saveState() }
      val kept = androidx.lifecycle.SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) })
      lateinit var second: QuadernoViewModel
      rule.runOnUiThread { second = QuadernoViewModel(app, kept) }
      rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); !second.busy }
      rule.runOnUiThread { kept.savedStateProvider().saveState() }
      assertTrue(kept.get<android.os.Bundle>("place")!!.isEmpty)
    }
  }

  private fun SideBySide.nothingLeft(what: String) {
    val state = left()
    assertTrue("$what: $state", "place={}" in state)
    assertFalse("$what, its first line: $state", "lezione 12" in state || "parole private" in state)
  }
  @Test fun aProtectedNoteLeavesNothing() = desk.run {
    openBoth(); tapPane(close)
    val secret = model.store.save(NotebookDocument(info = NoteInfo(title = "Diario", folderId = NoteInfo.ROOT, locked = true),
      pages = listOf(NotePage(text = PageText("parole private, molto private")))))
    rule.runOnUiThread { model.close() }; settle(); open(secret)
    typing(12); tap(R.string.qn_reading)
    nothingLeft("open")
    // In memory it lasts as long as the process: a rotation keeps it.
    recreate(); settle()
    if (model.relocked) { rule.runOnUiThread { model.unlockActiveNote(auth) }; settle() }
    assertTrue(reading()); assertEquals(12, cursor().first)
    home(); nothingLeft("covered")
    dieAndReturn()
    rule.runOnUiThread { model.unlockActiveNote(auth) }; settle()
    assertFalse(reading()); assertEquals(0, cursor().first)
  }
  @Test fun aNoteProtectedNowLeavesNothing() = desk.run {
    openBoth(); tapPane(close); typing(37); tap(R.string.qn_reading)
    assertTrue("37" in left())
    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }; settle()
    nothingLeft("protected here")
    rule.runOnUiThread { model.message = null; model.toggleActiveNoteLock(auth) }; settle()
    assertTrue("open again: ${left()}", "reading=true" in left())
  }
  @Test fun aNoteProtectedElsewhereLeavesNothing() = desk.run {
    openBoth(); tapPane(close); typing(37); tap(R.string.qn_reading)
    change { it.copy(info = it.info.copy(locked = true)) }
    rule.runOnUiThread { model.cover(exercises.info.id, null) }; settle()
    nothingLeft("protected elsewhere")
  }
  @Test fun protectedWhileTheAppWasDead() = desk.run {
    openBoth(); tapPane(close); typing(37); tap(R.string.qn_reading)
    dieAndReturn { change { it.copy(info = it.info.copy(locked = true)) } }
    nothingLeft("protected meanwhile")
    rule.runOnUiThread { model.unlockActiveNote(auth) }; settle()
    assertFalse(reading()); assertEquals(0, cursor().first)
  }
}
