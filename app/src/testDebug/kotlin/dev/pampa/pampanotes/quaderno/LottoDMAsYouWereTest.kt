package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.EditorPlace
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.SheetBitmaps
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Lotto DM · As you were: ⇄ carries reading mode, manual sheet theme and writing tools; uncovered study tapes
 * survive rotation, window resize and process death (respecting D54 and a cap); failed attachments retry once on return.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class LottoDMAsYouWereTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val desk by lazy {
    SideBySide(rule, app, { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }

  @After fun cleanPrefs() {
    for (name in listOf("quaderno.device", "quaderno.ink", "quaderno.reading")) {
      app.getSharedPreferences(name, Application.MODE_PRIVATE).edit().clear().commit()
    }
    File(app.filesDir, "quaderno").deleteRecursively()
  }

  private fun tapeStroke(id: String, y: Float = 120f) = PenStroke(
    id = id,
    brush = Brush.TAPE,
    color = 0xff3068be.toInt(),
    width = 48f,
    points = InkPoints.Builder().apply { add(80f, y, 0); add(320f, y, 60) }.build(),
  )

  private fun SideBySide.noteWithTapes(title: String, locked: Boolean = false, pages: List<NotePage>): NotebookDocument =
    model.store.save(NotebookDocument(
      info = NoteInfo(title = title, folderId = NoteInfo.ROOT, locked = locked),
      pages = pages,
      paginated = pages.size > 1,
    ))

  private fun SideBySide.selectTool(tool: EditorTool) {
    val label = when (tool) {
      EditorTool.PEN -> R.string.qtools_pen
      EditorTool.HIGHLIGHTER -> R.string.qtools_highlighter
      EditorTool.TAPE -> R.string.qtools_tape
      EditorTool.ERASER -> R.string.qtools_eraser
      EditorTool.LASSO -> R.string.qtools_lasso
      EditorTool.LASER -> R.string.qtools_laser
      EditorTool.TEXT -> R.string.qtools_keyboard
    }
    rule.onAllNodesWithContentDescription(app.getString(label), useUnmergedTree = true).onFirst().performScrollTo().performClick()
    settle()
    assertEquals(tool, rule.runOnIdle { editor().tools.selected })
  }

  private fun SideBySide.toggleEditorPaperTheme(toDark: Boolean) {
    tap(R.string.qn_options)
    val label = app.getString(if (toDark) R.string.qn_dark else R.string.qn_light)
    rule.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()
    settle()
    assertEquals(toDark, rule.runOnIdle { editor().dark })
  }

  private fun SideBySide.savedStateText(): String {
    rule.runOnUiThread { handle.savedStateProvider().saveState() }
    fun text(value: Any?): String = when (value) {
      is Bundle -> value.keySet().sorted().joinToString(prefix = "{", postfix = "}") {
        @Suppress("DEPRECATION") "$it=${text(value.get(it))}"
      }
      is IntArray -> value.toList().toString()
      else -> value.toString()
    }
    return handle.keys().sorted().joinToString { "$it=${text(handle.get<Any?>(it))}" }
  }

  // ---------- 1 · ⇄ carries reading mode, manual sheet theme and PEN / HIGHLIGHTER / TAPE ----------

  @Test fun switchToCarriesReadingModeManualThemeAndWritingToolsOnly() = desk.run {
    openBoth(); tapPane(R.string.qlotto6_split_close)
    val third = model.store.save(NotebookDocument(info = NoteInfo(title = "Formule", folderId = NoteInfo.ROOT),
      pages = listOf(NotePage(text = PageText("Terza nota")))))

    // Reading mode + manual dark + HIGHLIGHTER stay across ⇄ (switchTo).
    selectTool(EditorTool.HIGHLIGHTER)
    toggleEditorPaperTheme(toDark = true)
    tap(R.string.qn_reading)
    assertTrue(rule.runOnIdle { editor().readingOnly })

    rule.runOnUiThread { model.switchTo(exercises.info.id, auth) }; settle()
    assertEquals(exercises.info.id, model.session!!.noteId)
    assertTrue("reading stays", rule.runOnIdle { editor().readingOnly })
    assertTrue("manual dark stays", rule.runOnIdle { editor().dark })
    tap(R.string.qn_reading_leave)
    assertEquals("highlighter stays under reading mode", EditorTool.HIGHLIGHTER, rule.runOnIdle { editor().tools.selected })

    // TAPE stays across ⇄; manual light stays too even when device theme is DARK.
    selectTool(EditorTool.TAPE)
    rule.runOnUiThread { model.switchTo(third.info.id, auth) }; settle()
    assertEquals(third.info.id, model.session!!.noteId)
    assertFalse("leaving reading mode stays", rule.runOnIdle { editor().readingOnly })
    assertTrue("manual dark still stays", rule.runOnIdle { editor().dark })
    assertEquals("tape stays", EditorTool.TAPE, rule.runOnIdle { editor().tools.selected })

    // Transient tools (ERASER, LASSO, LASER, TEXT) reset to PEN across ⇄.
    for (transient in listOf(EditorTool.ERASER, EditorTool.LASSO, EditorTool.LASER, EditorTool.TEXT)) {
      selectTool(transient)
      val next = if (model.session!!.noteId == exercises.info.id) third.info.id else exercises.info.id
      rule.runOnUiThread { model.switchTo(next, auth) }; settle()
      assertEquals("$transient must return to PEN", EditorTool.PEN, rule.runOnIdle { editor().tools.selected })
    }

    // Manual LIGHT choice stays across ⇄ even when Settings theme is DARK.
    rule.runOnUiThread { model.device.chooseTheme(ThemeChoice.DARK) }; settle()
    assertTrue("dark theme setting applied", rule.runOnIdle { editor().dark })
    toggleEditorPaperTheme(toDark = false)
    val next = if (model.session!!.noteId == exercises.info.id) third.info.id else exercises.info.id
    rule.runOnUiThread { model.switchTo(next, auth) }; settle()
    assertFalse("manual light choice survives ⇄ under dark setting", rule.runOnIdle { editor().dark })
  }

  @Test fun swapWithReferenceCarriesStudyStateAndKeepsPaneReadOnly() = desk.run {
    openBoth()
    selectTool(EditorTool.HIGHLIGHTER)
    toggleEditorPaperTheme(toDark = true)
    tap(R.string.qn_reading)

    swap()
    assertEquals(exercises.info.id, model.session!!.noteId)
    assertEquals(lesson.info.id, pane()?.noteId)
    assertTrue("reading stays on swap", rule.runOnIdle { editor().readingOnly })
    assertTrue("manual dark stays on swap", rule.runOnIdle { editor().dark })
    assertFalse("pane keeps its own light theme", rule.runOnIdle { pane()!!.dark })
    assertTrue("pane stays read-only", rule.runOnIdle { pane()!!.readingOnly })
    tap(R.string.qn_reading_leave)
    assertEquals(EditorTool.HIGHLIGHTER, rule.runOnIdle { editor().tools.selected })

    // Swapping in edit mode with TAPE keeps TAPE in editor while reference pane stays read-only.
    selectTool(EditorTool.TAPE)
    swap()
    assertEquals(lesson.info.id, model.session!!.noteId)
    assertFalse(rule.runOnIdle { editor().readingOnly })
    assertEquals(EditorTool.TAPE, rule.runOnIdle { editor().tools.selected })
    assertTrue("pane stays read-only after edit-mode swap", rule.runOnIdle { pane()!!.readingOnly })

    // Transient tool resets to PEN on swap.
    selectTool(EditorTool.ERASER)
    swap()
    assertEquals(EditorTool.PEN, rule.runOnIdle { editor().tools.selected })
  }

  /** Android can close the app in the middle of a sentence: the same note comes back with the keyboard, and not with the pen. */
  @Test fun theSameNoteComesBackWithTheToolItHad() = desk.run {
    openBoth(); tapPane(R.string.qlotto6_split_close)
    for (tool in listOf(EditorTool.TEXT, EditorTool.LASSO, EditorTool.HIGHLIGHTER)) {
      selectTool(tool)
      dieAndReturn()
      assertEquals(tool, rule.runOnIdle { editor().tools.selected })
    }
  }

  /** «Apri» of the pages just sent is not ⇄: a note opened from there begins as any other. */
  @Test fun aNoteOpenedFromANoticeBeginsAsAnyOther() = desk.run {
    openBoth(); tapPane(R.string.qlotto6_split_close)
    selectTool(EditorTool.HIGHLIGHTER)
    toggleEditorPaperTheme(toDark = true)
    val page = model.session!!.state.value.page.id
    rule.runOnUiThread { model.sendPages(setOf(page), null, false) }
    settle()
    val open = hasText(app.getString(R.string.qlottoby_open)) and hasClickAction()
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); rule.onAllNodes(open).fetchSemanticsNodes().isNotEmpty() }
    rule.onNode(open).performClick()
    settle()
    assertNotEquals(lesson.info.id, model.session!!.noteId)
    assertEquals(EditorTool.PEN, rule.runOnIdle { editor().tools.selected })
    assertFalse(rule.runOnIdle { editor().dark })
  }

  @Test fun librarySearchNewNoteAndAriaResetToDefaults() = desk.run {
    openBoth(); tapPane(R.string.qlotto6_split_close)
    fun enterCustomStudyState() {
      selectTool(EditorTool.HIGHLIGHTER)
      toggleEditorPaperTheme(toDark = true)
      tap(R.string.qn_reading)
      assertTrue(rule.runOnIdle { editor().readingOnly })
      assertTrue(rule.runOnIdle { editor().dark })
    }
    fun assertFreshDefaults(origin: String, expectedReading: Boolean = false) {
      assertEquals("$origin: reading", expectedReading, rule.runOnIdle { editor().readingOnly })
      assertFalse("$origin: default light paper", rule.runOnIdle { editor().dark })
      if (!expectedReading) assertEquals("$origin: pen", EditorTool.PEN, rule.runOnIdle { editor().tools.selected })
    }

    // 1. Opening from library resets everything.
    enterCustomStudyState()
    rule.runOnUiThread { model.close() }; settle()
    assertNull(model.session)
    open(exercises)
    assertFreshDefaults("library")

    // 2. Opening from search resets tool and paper (and reading unless search asked for reading).
    enterCustomStudyState()
    rule.runOnUiThread { model.close() }; settle()
    rule.runOnUiThread {
      model.openFromSearch(SearchJump(lesson.info.id, "Analisi", SearchFieldKind.TITLE, pageId = lesson.pages.first().id, readingOnly = false), auth)
    }; settle()
    assertNull(model.message)
    assertFreshDefaults("search")

    // Search opened in reading mode keeps its own reading rule while resetting paper and tool.
    enterCustomStudyState()
    rule.runOnUiThread { model.close() }; settle()
    rule.runOnUiThread {
      model.openFromSearch(SearchJump(lesson.info.id, "Analisi", SearchFieldKind.TITLE, pageId = lesson.pages.first().id, readingOnly = true), auth)
    }; settle()
    assertNull(model.message)
    assertFreshDefaults("search-reading", expectedReading = true)
    tap(R.string.qn_reading_leave)
    assertFalse(rule.runOnIdle { editor().readingOnly })
    assertEquals(EditorTool.PEN, rule.runOnIdle { editor().tools.selected })

    // 3. Creating a new note resets everything.
    enterCustomStudyState()
    rule.runOnUiThread { model.close() }; settle()
    rule.runOnUiThread { model.create(NoteInfo.ROOT, Paper.PLAIN) }; settle()
    assertFreshDefaults("new note")

    // 4. Opening a note via back stack (close returning to previous note, not ⇄) resets everything.
    rule.runOnUiThread { model.close() }; settle()
    open(lesson)
    enterCustomStudyState()
    rule.runOnUiThread { model.switchTo(exercises.info.id, auth) }; settle()
    assertTrue(rule.runOnIdle { editor().readingOnly })
    rule.runOnUiThread { model.close() }; settle()
    assertEquals(lesson.info.id, model.session!!.noteId)
    assertFreshDefaults("close back")
  }

  @Test fun protectedNoteKeepsAuthAndD54RulesAcrossSwitch() = desk.run {
    openBoth(); tapPane(R.string.qlotto6_split_close)
    val secret = model.store.save(NotebookDocument(
      info = NoteInfo(title = "Segreta", folderId = NoteInfo.ROOT, locked = true),
      pages = listOf(NotePage(text = PageText("Contenuto protetto"))),
    ))
    selectTool(EditorTool.HIGHLIGHTER)
    toggleEditorPaperTheme(toDark = true)
    tap(R.string.qn_reading)

    // Refused authentication keeps the current note open and untouched.
    var authCalls = 0
    rule.runOnUiThread {
      model.switchTo(secret.info.id, { _, _ -> authCalls++; NoteAuthOutcome.CANCELLED })
    }; settle()
    assertEquals(1, authCalls)
    assertEquals(lesson.info.id, model.session!!.noteId)
    assertTrue(rule.runOnIdle { editor().readingOnly })

    // Authenticated switch enters the protected note, but leaves NOTHING in SavedStateHandle (D54).
    rule.runOnUiThread { model.switchTo(secret.info.id, auth) }; settle()
    assertEquals(secret.info.id, model.session!!.noteId)
    assertFalse(model.relocked)
    assertTrue("place={}" in savedStateText())
    assertTrue(rule.runOnIdle { editor().readingOnly })
    assertTrue(rule.runOnIdle { editor().dark })
    tap(R.string.qn_reading_leave)
    assertEquals(EditorTool.HIGHLIGHTER, rule.runOnIdle { editor().tools.selected })

    // After process death, protected note comes back covered and fresh (nothing leaked).
    dieAndReturn()
    assertTrue(model.relocked)
    rule.runOnUiThread { model.unlockActiveNote(auth) }; settle()
    assertFalse(rule.runOnIdle { editor().readingOnly })
    assertFalse(rule.runOnIdle { editor().dark })
    assertEquals(EditorTool.PEN, rule.runOnIdle { editor().tools.selected })
  }

  @Test fun removedNoteDuringSwitchKeepsCurrentNoteAndNeverLeaksCarry() = desk.run {
    openBoth()
    val tape = tapeStroke("kept-tape")
    val first = noteWithTapes("Prima", pages = listOf(NotePage(id = "p-a", text = PageText("A"), strokes = listOf(tape))))
    val doomed = model.store.save(NotebookDocument(info = NoteInfo(title = "Sparisce", folderId = NoteInfo.ROOT)))
    val fresh = model.store.save(NotebookDocument(info = NoteInfo(title = "Dopo", folderId = NoteInfo.ROOT)))

    tapPane(R.string.qlotto6_split_close)
    rule.runOnUiThread { model.close() }; settle()
    open(first)
    selectTool(EditorTool.HIGHLIGHTER)
    toggleEditorPaperTheme(toDark = true)
    tap(R.string.qn_reading)
    rule.runOnIdle { editor().study.revealAll() }; settle()
    assertTrue(rule.runOnIdle { editor().study.isRevealed("kept-tape") })

    // Case A: target deleted right before switchTo -> stays on first with reading, dark, highlighter and tape intact.
    assertTrue(File(app.filesDir, "quaderno/${doomed.info.id}.pn").delete())
    rule.runOnUiThread { model.switchTo(doomed.info.id, auth) }; settle()
    assertEquals(first.info.id, model.session!!.noteId)
    assertEquals(app.getString(R.string.qlottocf_not_opened), model.message)
    rule.runOnUiThread { model.dismissMessage() }; settle()
    assertTrue(rule.runOnIdle { editor().readingOnly })
    assertTrue(rule.runOnIdle { editor().dark })
    assertTrue("uncovered tape kept on refused switch", rule.runOnIdle { editor().study.isRevealed("kept-tape") })
    tap(R.string.qn_reading_leave)
    assertFalse(rule.runOnIdle { editor().readingOnly })
    assertEquals(EditorTool.HIGHLIGHTER, rule.runOnIdle { editor().tools.selected })

    // Case B: swapWithReference when reference note was deleted -> stays on current note with its study state and tapes intact.
    val refDoomed = model.store.save(NotebookDocument(info = NoteInfo(title = "RifSparisce", folderId = NoteInfo.ROOT)))
    beside(refDoomed)
    assertNotNull(pane())
    tap(R.string.qn_reading)
    assertTrue(File(app.filesDir, "quaderno/${refDoomed.info.id}.pn").delete())
    rule.runOnUiThread { model.swapWithReference(auth) }; settle()
    assertEquals(first.info.id, model.session!!.noteId)
    assertNull("deleted reference pane closed", pane())
    rule.runOnUiThread { model.dismissMessage() }; settle()
    assertTrue(rule.runOnIdle { editor().readingOnly })
    assertTrue(rule.runOnIdle { editor().dark })
    assertTrue(rule.runOnIdle { editor().study.isRevealed("kept-tape") })
    tap(R.string.qn_reading_leave)
    assertFalse(rule.runOnIdle { editor().readingOnly })
    assertEquals(EditorTool.HIGHLIGHTER, rule.runOnIdle { editor().tools.selected })

    // Case C: target AND current note both gone -> falls back to library and does NOT leak carry to next library open.
    rule.runOnUiThread { model.dismissMessage() }
    tap(R.string.qn_reading)
    assertTrue(File(app.filesDir, "quaderno/${first.info.id}.pn").delete())
    rule.runOnUiThread { model.switchTo(doomed.info.id, auth) }; settle()
    assertNull(model.session)
    rule.runOnUiThread { model.dismissMessage() }
    open(fresh)
    assertFalse(rule.runOnIdle { editor().readingOnly })
    assertFalse(rule.runOnIdle { editor().dark })
    assertEquals(EditorTool.PEN, rule.runOnIdle { editor().tools.selected })
  }

  @Test fun twoQuickSwitchesInARowKeepStudyState() = desk.run {
    openBoth()
    val third = model.store.save(NotebookDocument(info = NoteInfo(title = "Terza", folderId = NoteInfo.ROOT),
      pages = listOf(NotePage(text = PageText("Terza")))))
    selectTool(EditorTool.HIGHLIGHTER)
    toggleEditorPaperTheme(toDark = true)
    tap(R.string.qn_reading)

    // Two fast swaps in a row before the exit animation finishes.
    hurry {
      rule.runOnUiThread { model.swapWithReference(auth) }; opened(exercises); moving(32)
      rule.runOnUiThread { model.swapWithReference(auth) }; opened(lesson)
    }
    assertEquals(lesson.info.id, model.session!!.noteId)
    assertTrue("reading survives two quick swaps", rule.runOnIdle { editor().readingOnly })
    assertTrue("dark survives two quick swaps", rule.runOnIdle { editor().dark })
    tap(R.string.qn_reading_leave)
    assertEquals("highlighter survives two quick swaps", EditorTool.HIGHLIGHTER, rule.runOnIdle { editor().tools.selected })

    // Two fast switchTo calls in a row (A -> B -> C).
    selectTool(EditorTool.TAPE)
    tap(R.string.qn_reading)
    hurry {
      rule.runOnUiThread { model.switchTo(exercises.info.id, auth) }; opened(exercises); moving(16)
      rule.runOnUiThread { model.switchTo(third.info.id, auth) }; opened(third)
    }
    assertEquals(third.info.id, model.session!!.noteId)
    assertTrue("reading survives two quick switchTo", rule.runOnIdle { editor().readingOnly })
    assertTrue("dark survives two quick switchTo", rule.runOnIdle { editor().dark })
    tap(R.string.qn_reading_leave)
    assertEquals("tape survives two quick switchTo", EditorTool.TAPE, rule.runOnIdle { editor().tools.selected })
  }

  // ---------- 2 · TapeStudy persistence across rotation, resize and process death ----------

  @Test fun uncoveredTapesSurviveRotationWindowResizeWithPaneAndProcessDeath() = desk.run {
    start()
    val mainNote = noteWithTapes("Studio", pages = listOf(
      NotePage(id = "p0", text = PageText("Pagina 1"), strokes = listOf(tapeStroke("t0a", 120f), tapeStroke("t0b", 260f))),
      NotePage(id = "p1", text = PageText("Pagina 2"), strokes = listOf(tapeStroke("t1a", 120f), tapeStroke("t1b", 260f))),
    ))
    val refNote = noteWithTapes("Affiancata", pages = listOf(
      NotePage(id = "rp0", text = PageText("Rif"), strokes = listOf(tapeStroke("rt0", 120f), tapeStroke("rt1", 260f))),
    ))
    open(mainNote); beside(refNote)

    // Uncover t0a on page 0 (leaving t0b covered), scroll to page 1 and uncover t1a (leaving t1b covered).
    rule.runOnIdle { editor().study.next() }; settle()
    assertTrue(rule.runOnIdle { editor().study.isRevealed("t0a") })
    assertFalse(rule.runOnIdle { editor().study.isRevealed("t0b") })
    rule.runOnIdle { editor().scrollToPage(1) }; settle()
    rule.runOnIdle { editor().study.next() }; settle()
    assertTrue(rule.runOnIdle { editor().study.isRevealed("t1a") })
    assertFalse(rule.runOnIdle { editor().study.isRevealed("t1b") })
    assertTrue(rule.runOnIdle { editor().study.isRevealed("t0a") })

    // Also uncover rt0 in the reference pane (leaving rt1 covered).
    rule.runOnIdle { pane()!!.study.next() }; settle()
    assertTrue(rule.runOnIdle { pane()!!.study.isRevealed("rt0") })
    assertFalse(rule.runOnIdle { pane()!!.study.isRevealed("rt1") })

    fun assertState(stage: String) {
      assertTrue("$stage: t1a", rule.runOnIdle { editor().study.isRevealed("t1a") })
      assertFalse("$stage: t1b", rule.runOnIdle { editor().study.isRevealed("t1b") })
      assertTrue("$stage: t0a on other page", rule.runOnIdle { editor().study.isRevealed("t0a") })
      assertFalse("$stage: t0b on other page", rule.runOnIdle { editor().study.isRevealed("t0b") })
      assertTrue("$stage: pane rt0", rule.runOnIdle { pane()!!.study.isRevealed("rt0") })
      assertFalse("$stage: pane rt1", rule.runOnIdle { pane()!!.study.isRevealed("rt1") })
    }

    // Window resize hiding and bringing back the reference pane (1280 -> 700 -> 1280).
    resize(700); assertNull(pane())
    assertTrue("t1a while narrow", rule.runOnIdle { editor().study.isRevealed("t1a") })
    resize(1280); assertNotNull(pane())
    assertState("after resize")

    // Rotation (Activity recreate with same ViewModel).
    val beforeSheet = rule.runOnIdle { editor() }
    recreate(); settle()
    assertNotSame(beforeSheet, rule.runOnIdle { editor() })
    assertState("after rotation")

    // Process death (only SavedStateHandle + disk survive).
    dieAndReturn()
    assertState("after process death")

    // Scrolling back to page 0 still shows t0a uncovered and t0b covered.
    rule.runOnIdle { editor().scrollToPage(0) }; settle()
    assertTrue(rule.runOnIdle { editor().study.isRevealed("t0a") })
    assertFalse(rule.runOnIdle { editor().study.isRevealed("t0b") })

    // Reopening from library covers everything again.
    rule.runOnUiThread { model.close() }; settle()
    assertNull(model.session)
    open(mainNote)
    assertFalse("reopened from library: t0a covered", rule.runOnIdle { editor().study.isRevealed("t0a") })
    assertFalse("reopened from library: t1a covered", rule.runOnIdle { editor().study.isRevealed("t1a") })
  }

  @Test fun coverAllAndErasedTapeStayCoveredAfterRotationAndProcessDeath() = desk.run {
    start()
    val note = noteWithTapes("Nastri", pages = listOf(
      NotePage(id = "p0", text = PageText("Testo"), strokes = listOf(tapeStroke("keep", 120f), tapeStroke("erase", 260f))),
    ))
    open(note)
    rule.runOnIdle { editor().study.revealAll() }; settle()
    assertTrue(rule.runOnIdle { editor().study.isRevealed("keep") })
    assertTrue(rule.runOnIdle { editor().study.isRevealed("erase") })

    // Erase one tape and immediately Undo before any rotation: erased tape MUST NOT return uncovered on rotation/death.
    rule.runOnIdle {
      val page = model.session!!.state.value.page
      model.session!!.edit(page.copy(strokes = page.strokes.filterNot { it.id == "erase" }))
    }; settle()
    assertFalse(rule.runOnIdle { editor().study.isRevealed("erase") })
    assertTrue(rule.runOnIdle { editor().study.isRevealed("keep") })

    rule.runOnIdle { model.session!!.undo() }; settle()
    assertFalse("undo restores tape covered", rule.runOnIdle { editor().study.isRevealed("erase") })
    recreate(); settle()
    assertFalse("erased tape stays covered after rotation", rule.runOnIdle { editor().study.isRevealed("erase") })
    assertTrue("kept tape stays uncovered after rotation", rule.runOnIdle { editor().study.isRevealed("keep") })
    dieAndReturn()
    assertFalse("erased tape does not come back after process death", rule.runOnIdle { editor().study.isRevealed("erase") })
    assertTrue("kept tape survives process death", rule.runOnIdle { editor().study.isRevealed("keep") })

    // «Copri tutto» persists across rotation and process death.
    rule.runOnIdle { editor().study.coverAll() }; settle()
    assertFalse(rule.runOnIdle { editor().study.isRevealed("keep") })
    recreate(); settle()
    assertFalse("coverAll holds after rotation", rule.runOnIdle { editor().study.isRevealed("keep") })
    dieAndReturn()
    assertFalse("coverAll holds after process death", rule.runOnIdle { editor().study.isRevealed("keep") })

    // A tape deleted on disk while process was dead never comes back even if Bundle had its id.
    rule.runOnIdle { editor().study.revealAll() }; settle()
    dieAndReturn {
      val doc = model.store.load(note.info.id)
      val without = doc.pages.first().let { it.copy(strokes = it.strokes.filterNot { s -> s.id == "erase" }) }
      model.store.save(doc.copy(pages = listOf(without)))
    }
    assertFalse("deleted on disk never returns", rule.runOnIdle { editor().study.isRevealed("erase") })
    assertTrue(rule.runOnIdle { editor().study.isRevealed("keep") })
  }

  @Test fun revealedTapesAreCappedAtMaxLimit() = desk.run {
    start()
    val count = EditorPlace.MAX_REVEALED_TAPES + 40
    val strokes = List(count) { i -> tapeStroke("t$i", 40f + i * 2f) }
    val note = noteWithTapes("Tanti", pages = listOf(NotePage(id = "p0", text = PageText("Tanti"), strokes = strokes)))
    open(note)
    rule.runOnIdle { editor().study.revealAll() }; settle()
    assertEquals(count, rule.runOnIdle { editor().study.revealed.size })

    rule.runOnUiThread { handle.savedStateProvider().saveState() }
    val savedTapes = handle.get<Bundle>("place")?.getBundle("tapes")?.getStringArrayList("p0")
    assertNotNull(savedTapes)
    assertEquals("saved ids must be capped", EditorPlace.MAX_REVEALED_TAPES, savedTapes!!.size)

    dieAndReturn()
    assertEquals("restored ids capped", EditorPlace.MAX_REVEALED_TAPES, rule.runOnIdle { editor().study.revealed.size })

    // Also verify EditorPlace.restore enforces the cap against an oversized Bundle.
    val oversized = Bundle().apply {
      putString("note", note.info.id)
      putBundle("tapes", Bundle().apply { putStringArrayList("p0", ArrayList(strokes.map { it.id })) })
    }
    val restored = EditorPlace.restore(oversized, note)
    assertNotNull(restored)
    assertEquals(EditorPlace.MAX_REVEALED_TAPES, restored!!.revealedTapes.values.sumOf { it.size })
  }

  @Test fun protectedNoteRevealedTapesNeverLeaveMemory() = desk.run {
    start()
    val secret = noteWithTapes("Segreto", locked = true, pages = listOf(
      NotePage(id = "sp0", text = PageText("Privato"), strokes = listOf(tapeStroke("secret-tape-1", 120f))),
    ))
    val ordinary = noteWithTapes("Pubblica", locked = false, pages = listOf(
      NotePage(id = "op0", text = PageText("Pubblico"), strokes = listOf(tapeStroke("open-tape-1", 120f))),
    ))
    open(secret)
    rule.runOnIdle { editor().study.revealAll() }; settle()
    assertTrue(rule.runOnIdle { editor().study.isRevealed("secret-tape-1") })

    val state = savedStateText()
    assertTrue("place empty for locked note: $state", "place={}" in state)
    assertTrue("place bundle is empty", handle.get<Bundle>("place")!!.isEmpty)
    assertFalse("no tape id in saved state", "secret-tape-1" in state)
    assertFalse("no text in saved state", "Privato" in state)

    // In memory it survives rotation while unlocked.
    recreate(); settle()
    if (model.relocked) { rule.runOnUiThread { model.unlockActiveNote(auth) }; settle() }
    assertTrue("in-memory rotation keeps tape", rule.runOnIdle { editor().study.isRevealed("secret-tape-1") })
    assertTrue("still nothing in saved state", "place={}" in savedStateText())

    // After process death, nothing was persisted: tape starts covered again.
    dieAndReturn()
    assertTrue(model.relocked)
    rule.runOnUiThread { model.unlockActiveNote(auth) }; settle()
    assertFalse("covered after process death", rule.runOnIdle { editor().study.isRevealed("secret-tape-1") })

    // Also as reference pane: locked reference note leaves nothing in referenceTapes.
    rule.runOnUiThread { model.close() }; settle()
    open(ordinary); beside(secret)
    rule.runOnIdle { pane()!!.study.revealAll() }; settle()
    assertTrue(rule.runOnIdle { pane()!!.study.isRevealed("secret-tape-1") })
    val refState = savedStateText()
    assertTrue("referenceTapes empty for locked ref: $refState", "referenceTapes={}" in refState)
    assertFalse("no secret tape id in saved state", "secret-tape-1" in refState)
  }

  // ---------- 3 · Unloaded attachment (loadError) retried once on return to app ----------

  private fun startWithPdf(openPdf: suspend (android.content.Context, File) -> NotebookPdf): QuadernoViewModel {
    val handle = SavedStateHandle()
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, handle, openPdf = openPdf) }
    val window = object : WindowInfo {
      override val isWindowFocused = true
      override val containerDpSize = DpSize(1280.dp, 800.dp)
      override val containerSize = IntSize((1280 * app.resources.displayMetrics.density).toInt(), (800 * app.resources.displayMetrics.density).toInt())
    }
    rule.runOnUiThread {
      rule.activity.setContent {
        val holder = rememberSaveableStateHolder()
        CompositionLocalProvider(LocalWindowInfo provides window) {
          Box(Modifier.fillMaxSize().wrapContentSize(Alignment.TopStart, unbounded = true)) {
            Box(Modifier.requiredSize(1280.dp, 800.dp)) {
              holder.SaveableStateProvider("quaderno") { QuadernoApp(model) }
            }
          }
        }
      }
    }
    rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); !model.busy }
    rule.waitForIdle()
    return model
  }

  private fun pdfNote(store: NotebookStore, title: String, pages: Int = 1): NotebookDocument {
    val pdfFile = File(app.cacheDir, "$title.pdf").apply { writeText("%PDF-1.6\n%$title\n%%EOF") }
    val asset = Asset(NotebookArchive.sha256(pdfFile), pdfFile.length(), "application/pdf")
    return store.save(
      NotebookDocument(
        info = NoteInfo(title = title, folderId = NoteInfo.ROOT),
        pages = List(pages) { i -> NotePage(id = "$title-p$i", pdf = PdfBackground(asset, i)) },
        paginated = true,
      ),
      mapOf(asset.sha256 to pdfFile),
    )
  }

  private fun drawSheets() = rule.runOnUiThread {
    fun walk(view: View) {
      if (view is NotebookSheet && view.isAttachedToWindow && view.width > 0 && view.height > 0) {
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try { view.draw(android.graphics.Canvas(bmp)) } finally { bmp.recycle() }
      }
      if (view is android.view.ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
    }
    walk(rule.activity.window.decorView)
  }

  private fun waitFor(predicate: () -> Boolean) {
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper(10, TimeUnit.MILLISECONDS)
      drawSheets()
      predicate()
    }
    rule.waitForIdle()
  }

  private fun mediaErrors(): Int =
    rule.onAllNodesWithText(app.getString(R.string.qn_media_error)).fetchSemanticsNodes().size

  private fun leaveAndReturn() {
    rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
    rule.waitForIdle()
    rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
    rule.waitForIdle()
    drawSheets()
  }

  @Test fun transientAttachmentErrorRetriesOnceOnReturnInEditorAndReferencePane() {
    val fail = AtomicBoolean(true)
    val mainPage2Attempts = AtomicInteger(0)
    val refAttempts = AtomicInteger(0)
    val model = startWithPdf { _, file ->
      val isMain = "MainPdf" in file.readText()
      object : NotebookPdf {
        override val count = if (isMain) 2 else 1
        override val locked = false
        override suspend fun size(index: Int) = IntSize(620, 800)
        override suspend fun render(index: Int, target: IntSize): ImageBitmap {
          if (isMain && index == 1) mainPage2Attempts.incrementAndGet()
          if (!isMain) refAttempts.incrementAndGet()
          if (fail.get()) throw IOException("temporary failure")
          return ImageBitmap(target.width.coerceAtLeast(1), target.height.coerceAtLeast(1))
        }
        override fun close() = Unit
      }
    }
    val main = pdfNote(model.store, "MainPdf", pages = 2)
    val ref = pdfNote(model.store, "RefPdf", pages = 1)
    rule.runOnUiThread { model.open(main.info.id) }
    waitFor { !model.busy && model.session?.noteId == main.info.id }
    // Turn to page 2 first so we also exercise non-initial page state capture in LifecycleStartEffect.
    rule.runOnUiThread { model.session!!.showPage(1) }
    waitFor { model.session!!.state.value.index == 1 }
    rule.runOnUiThread { model.openReference(ref.info.id) }
    waitFor { !model.busy && model.referenceDoc?.info?.id == ref.info.id }

    // Both editor (on page 2) and reference pane fail initially and show the attachment error banner.
    waitFor { mediaErrors() == 2 && mainPage2Attempts.get() >= 1 && refAttempts.get() >= 1 }
    val mainBefore = mainPage2Attempts.get()
    val refBefore = refAttempts.get()

    // Issue resolves while in another app; returning retries both automatically once and clears both banners.
    fail.set(false)
    leaveAndReturn()
    waitFor { mainPage2Attempts.get() == mainBefore + 1 && refAttempts.get() == refBefore + 1 && mediaErrors() == 0 }
    ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
    drawSheets()
    rule.waitForIdle()
    assertEquals(0, mediaErrors())
    assertEquals("main page 2 retried once on return", mainBefore + 1, mainPage2Attempts.get())
    assertEquals("ref retried once on return", refBefore + 1, refAttempts.get())
  }

  @Test fun corruptAttachmentRetriesOnlyOnceAcrossReturnsInEditorAndReferencePane() {
    val mainAttempts = AtomicInteger(0)
    val refAttempts = AtomicInteger(0)
    val model = startWithPdf { _, file ->
      val isMain = "CorruptMain" in file.readText()
      object : NotebookPdf {
        override val count = 1
        override val locked = false
        override suspend fun size(index: Int) = IntSize(620, 800)
        override suspend fun render(index: Int, target: IntSize): ImageBitmap {
          if (isMain) mainAttempts.incrementAndGet() else refAttempts.incrementAndGet()
          throw IOException("corrupt pdf")
        }
        override fun close() = Unit
      }
    }
    val main = pdfNote(model.store, "CorruptMain", pages = 1)
    val ref = pdfNote(model.store, "CorruptRef", pages = 1)
    rule.runOnUiThread { model.open(main.info.id) }
    waitFor { !model.busy && model.session?.noteId == main.info.id }
    rule.runOnUiThread { model.openReference(ref.info.id) }
    waitFor { !model.busy && model.referenceDoc?.info?.id == ref.info.id }

    // Initial load fails once in both panes.
    waitFor { mediaErrors() == 2 }
    assertEquals(1, mainAttempts.get())
    assertEquals(1, refAttempts.get())

    // First return to app: retries ONCE in both panes, fails again, shows banner again.
    leaveAndReturn()
    waitFor { mainAttempts.get() == 2 && refAttempts.get() == 2 && mediaErrors() == 2 }

    // Second return to app: MUST NOT retry again (no infinite retry loop).
    leaveAndReturn()
    ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)
    rule.waitForIdle()
    drawSheets()
    ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)
    rule.waitForIdle()
    assertEquals("editor must not retry a second time automatically", 2, mainAttempts.get())
    assertEquals("reference pane must not retry a second time automatically", 2, refAttempts.get())
    assertEquals(2, mediaErrors())

    // Manual tap on the error banner still allows an explicit retry.
    rule.onAllNodesWithText(app.getString(R.string.qn_media_error)).onFirst().performClick()
    waitFor { mainAttempts.get() + refAttempts.get() == 5 && mediaErrors() == 2 }
  }

  @Test fun sheetBitmapsRetryOnceRetriesCorruptPhotoOnlyOnce() = runTest {
    val attempts = AtomicInteger(0)
    var fail = true
    val asset = Asset("a".repeat(64), 100, "image/png")
    val page = NotePage(images = listOf(PageImage("img", asset, 10f, 10f, 100f, 100f)))
    val sheet = NotebookSheet(app).apply {
      bind(page, dev.pampa.pampanotes.quaderno.tools.NotebookTools(), dark = false, paginated = false)
      measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
      layout(0, 0, 800, 800)
    }
    var failures = 0
    val cache = SheetBitmaps("photo-retry", NotebookMedia(app, NotebookStore(File(app.cacheDir, "dm-bitmaps"))), this,
      loadPhoto = { _, _, locked ->
        locked()
        attempts.incrementAndGet()
        if (fail) throw IOException("broken")
        Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
      }).apply { onFailure = { failures++ } }
    cache.bind(page)

    // Initial load fails.
    assertNull(cache.get(sheet, asset, null, allowLoad = true))
    testScheduler.advanceUntilIdle()
    assertEquals(1, attempts.get())
    assertEquals(1, failures)
    assertTrue(cache.hasFailures)

    // What cannot be read now keeps its only attempt, and its notice; the same out of sight.
    assertFalse(cache.retryOnce { false })
    cache.bind(NotePage(id = page.id))
    assertFalse(cache.retryOnce())
    cache.bind(page)
    assertTrue(cache.hasFailures)
    // First auto-retry tries once and fails again.
    assertTrue(cache.retryOnce())
    assertFalse(cache.hasFailures)
    assertNull(cache.get(sheet, asset, null, allowLoad = true))
    testScheduler.advanceUntilIdle()
    assertEquals(2, attempts.get())
    assertEquals(2, failures)

    // Second auto-retry does nothing.
    assertFalse(cache.retryOnce())
    assertNull(cache.get(sheet, asset, null, allowLoad = true))
    testScheduler.advanceUntilIdle()
    assertEquals(2, attempts.get())

    // Manual retry clears the auto-retry guard and succeeds once healthy.
    fail = false
    cache.retry()
    assertNull(cache.get(sheet, asset, null, allowLoad = true))
    testScheduler.advanceUntilIdle()
    assertEquals(3, attempts.get())
    assertNotNull(cache.get(sheet, asset, null, allowLoad = true))
    cache.dispose()
  }
}
