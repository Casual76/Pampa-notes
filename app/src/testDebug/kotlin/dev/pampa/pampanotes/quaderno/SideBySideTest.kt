package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto AT · Two notes next to each other: where they were read, the ink in progress and the window around them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class SideBySideTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val desk by lazy {
    SideBySide(rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }
  private val swap = R.string.qlotto6_split_swap
  private val close = R.string.qlotto6_split_close
  private val pen = MotionEvent.TOOL_TYPE_STYLUS

  // ---------- D1, D2, D3 · one place for each note ----------

  @Test fun aSwapOpensTheExercisesWhereTheyWereRead() = desk.run {
    openBoth(); val (_, right) = readBoth(); swap()
    assertPlace("exercises in the editor", right, editor())
  }

  @Test fun aSwapShowsTheLessonWhereItWasRead() = desk.run {
    openBoth(); val (left, _) = readBoth(); swap()
    assertPlace("lesson in the pane", left, pane())
  }

  @Test fun fourSwapsDoNotMoveEitherNote() = desk.run {
    openBoth(); val (left, right) = readBoth()
    repeat(2) {
      swap(); assertPlace("exercises in the editor", right, editor()); assertPlace("lesson in the pane", left, pane())
      swap(); assertPlace("lesson in the editor", left, editor()); assertPlace("exercises in the pane", right, pane())
    }
  }

  @Test fun theCorrectedPageStaysInFrontAfterTheSecondSwap() = desk.run {
    openBoth(); val (left, _) = readBoth(); swap()
    rule.runOnIdle { editor().scrollToPage(2) }; settle()
    val before = strokes().size
    draw(at(editor(), .3f, .4f))
    assertEquals("the correction is on page 3", before + 1, strokes().size)
    val corrected = half(editor())
    assertEquals(2, corrected.page)
    swap()
    assertPlace("the corrected exercise in the pane", corrected, pane())
    assertPlace("lesson in the editor", left, editor())
  }

  @Test fun theNarrowWindowKeepsPageZoomAndPosition() = desk.run {
    openBoth(); val (left, right) = readBoth()
    resize(700); assertNull(pane()); resize(1280)
    assertPlace("lesson", left, editor()); assertPlace("exercises", right, pane())
  }

  @Test fun homeAndTheNarrowWindowKeepThePlace() = desk.run {
    openBoth(); val (left, right) = readBoth()
    home(); assertPlace("exercises after Home", right, pane())
    resize(700); resize(1280)
    assertPlace("exercises after Home and a narrow window", right, pane())
    swap()
    assertPlace("exercises in the editor", right, editor()); assertPlace("lesson in the pane", left, pane())
  }

  @Test fun sidewaysPagesKeepTheirPlaceToo() = desk.run {
    openBoth { device.choosePageScrollMode(PageScrollMode.HORIZONTAL) }
    val (left, right) = readBoth()
    swap(); assertPlace("exercises in the editor", right, editor()); assertPlace("lesson in the pane", left, pane())
    swap(); assertPlace("lesson in the editor", left, editor()); assertPlace("exercises in the pane", right, pane())
  }

  @Test fun closingAndChoosingAnotherNoteKeepEachPlace() = desk.run {
    openBoth(); val (_, right) = readBoth()
    val other = model.store.save(NotebookDocument(info = NoteInfo(title = "Formule", folderId = NoteInfo.ROOT),
      pages = List(3) { NotePage(text = PageText("Formule $it")) }, paginated = true))
    beside(other)
    tapPane(R.string.qn_next)
    val formulas = half(pane())
    assertEquals(1, formulas.page)
    beside(exercises); assertPlace("exercises after another note", right, pane())
    tapPane(close); assertNull(pane())
    beside(other); assertPlace("formulas after ×", formulas, pane())
    beside(exercises); assertPlace("exercises after ×", right, pane())
  }

  // ---------- What is seen ----------

  /** On a real screen a view paints wherever it wants: the pane was all that could be seen, over the editor and the bars. */
  @Test @Config(sdk = [32]) fun eachHalfPaintsOnlyItself() {
    // Before Android 13 the glass can also be painted on a bitmap, and a receiver has to be allowed by hand.
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    desk.run {
      openBoth()
      settle()
      val window = rule.runOnUiThread<Bitmap> {
        Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
      }
      val pane = pane()!!
      val place = rule.runOnUiThread<IntArray> { IntArray(2).also(pane::getLocationInWindow) }
      val around = rule.runOnUiThread<Int> { pane.surround!! }
      fun share(across: IntRange, down: IntRange, what: (Int) -> Boolean): Float {
        var good = 0; var all = 0
        for (x in across step 4) for (y in down step 4) { all++; if (what(window.getPixel(x, y))) good++ }
        return good / all.toFloat()
      }
      // The lesson is on white paper in its own half, and over the exercises there are their title and their buttons.
      val paper = share(0 until place[0], place[1] until 800) { it == android.graphics.Color.WHITE }
      assertTrue("the paper of the lesson: $paper", paper > .3f)
      val header = share(place[0] until place[0] + pane.width, 0 until place[1]) { it != around }
      assertTrue("the header of the pane: $header", header > .05f)
      window.recycle()
    }
  }

  // ---------- D4 · the window changes under a contact ----------

  private fun SideBySide.writeWhile(tool: Int = pen, y: Float = .7f, end: SideBySide.Contacts.(Int) -> Unit = { up(it) },
    change: SideBySide.Contacts.() -> Unit) {
    Contacts().run {
      val writer = down(at(editor(), .25f, y), tool)
      write(writer, 1..6)
      change()
      write(writer, 7..12)
      end(writer)
    }
    settle()
  }

  private fun assertOneStroke(before: List<PenStroke>, control: PenStroke?, points: Int) {
    val after = desk.strokes()
    assertEquals("exactly one stroke", before.size + 1, after.size)
    assertEquals(after.size, after.distinctBy { it.id }.size)
    assertEquals(before.map { it.id }, after.map { it.id }.filter { id -> before.any { it.id == id } })
    val stroke = after.single { new -> before.none { it.id == new.id } }
    assertEquals("samples received before the change", points, stroke.points.size)
    if (control != null) for (i in 0 until points) assertEquals("sample $i", control.points.x(i), stroke.points.x(i), 1f)
  }

  private fun SideBySide.control(tool: Int = pen): PenStroke {
    val before = strokes()
    writeWhile(tool, y = .55f) {}
    return strokes().single { new -> before.none { it.id == new.id } }.also { assertEquals(13, it.points.size) }
  }

  @Test fun aWidthChangeKeepsTheStrokeOnceAndThePenGoesOn() = desk.run {
    openBoth()
    val control = control()
    for ((from, change) in listOf<Pair<Int, SideBySide.Contacts.() -> Unit>>(
      1280 to { resize(1000, settle = false) },
      1280 to { resize(700, settle = false) },
      1000 to { resize(1280, settle = false) },
      700 to { resize(1280, settle = false) },
      1280 to { rule.runOnUiThread { model.device.chooseSplitRatio(.62f) }; rule.waitForIdle() },
    )) {
      resize(from)
      rule.runOnUiThread { model.device.chooseSplitRatio(.56f) }; settle()
      val before = strokes()
      writeWhile(change = change)
      resize(1280); rule.runOnUiThread { model.device.chooseSplitRatio(.56f) }; settle()
      // Another width has another scale: the control keeps its own.
      assertOneStroke(before, control.takeIf { from == 1280 }, 7)
      // The next contact is an ordinary one, and Undo removes only that.
      draw(at(editor(), .25f, .8f))
      assertEquals(before.size + 2, strokes().size)
      tap(R.string.qtools_undo)
      assertEquals(before.size + 1, strokes().size)
      tap(R.string.qtools_undo)
      assertEquals("one Undo removes the interrupted stroke", before.map { it.id }, strokes().map { it.id })
    }
  }

  @Test fun theWindowWithoutAPaneKeepsTheStrokeToo() = desk.run {
    openBoth(); tapPane(close)
    val control = control(); val before = strokes()
    writeWhile { resize(1000, settle = false) }
    resize(1280)
    assertOneStroke(before, control, 7)
  }

  @Test fun aStrokeWhichLengthensThePaperIsKeptAndTheNextOneLandsUnderThePen() = desk.run {
    start()
    open(model.store.save(NotebookDocument(info = NoteInfo(title = "Foglio continuo", folderId = NoteInfo.ROOT))))
    fun paper() = rule.runOnIdle { editor().page.height }
    // Look at the end of the paper, where a stroke asks for more.
    repeat(4) {
      Contacts().run {
        val finger = down(at(editor(), .6f, .7f))
        for (i in 1..10) { move(finger to at(editor(), .6f, .7f - i * .05f)) }
        up(finger)
      }
      settle()
    }
    val height = paper(); val before = strokes()
    writeWhile(y = .9f) { resize(900, settle = false) }
    assertEquals(before.size + 1, strokes().size)
    assertEquals(7, strokes().last().points.size)
    assertTrue("the paper grew: $height, ${paper()}", paper() > height)
    rule.runOnIdle { assertEquals("the view knows the longer paper", editor().strip.height, editor().transform!!.sheetHeight, .5) }
    val nib = at(editor(), .3f, .5f)
    draw(nib)
    val wanted = rule.runOnIdle {
      val origin = IntArray(2).also(editor()::getLocationInWindow)
      editor().transform!!.toSheet(ScreenPoint((nib.x - origin[0]).toDouble(), (nib.y - origin[1]).toDouble()))
    }
    assertEquals(wanted.x.toFloat(), strokes().last().points.x(0), 1f)
    assertEquals(wanted.y.toFloat(), strokes().last().points.y(0), 1f)
  }

  @Test fun aChangeOfHeightDoesNotInterruptTheStroke() = desk.run {
    openBoth(); val control = control(); val before = strokes()
    writeWhile { resize(1280, 600, settle = false) }
    assertOneStroke(before, control, 13)
  }

  @Test fun aFingerKeepsItsStrokeWhenItLifts() = desk.run {
    openBoth { device.chooseDrawWithFinger(true) }
    val finger = MotionEvent.TOOL_TYPE_FINGER
    val control = control(finger); val before = strokes()
    writeWhile(finger) { resize(1000, settle = false) }
    resize(1280)
    assertOneStroke(before, control, 7)
  }

  @Test fun aWithdrawnFingerLeavesNothingAfterAResize() = desk.run {
    openBoth { device.chooseDrawWithFinger(true) }
    val finger = MotionEvent.TOOL_TYPE_FINGER
    control(finger); val before = strokes().map { it.id }
    writeWhile(finger, end = { cancel() }) { resize(1000, settle = false) }
    assertEquals("ACTION_CANCEL", before, strokes().map { it.id })
    resize(1280)
    writeWhile(finger, end = { grow(it, 90f); up(it) }) { resize(1000, settle = false) }
    assertEquals("the contact became a palm", before, strokes().map { it.id })
    resize(1280)
    draw(at(editor(), .25f, .8f))
    assertEquals("the pen writes at once", before.size + 1, strokes().size)
  }

  // ---------- D5 · ⇄ and × while something is writing, and the palm ----------

  @Test fun aSwapKeepsTheStrokeInTheNoteWhereItBegan() = desk.run {
    openBoth()
    writeWhile { tap(onPane(swap)); settle() }
    assertEquals(exercises.info.id, model.session!!.noteId)
    assertEquals(lesson.pages.sumOf { it.strokes.size } + 1, saved(lesson).size)
    assertEquals(exercises.pages.sumOf { it.strokes.size }, saved(exercises).size)
    // The pen still down does not write in the note which arrived. The next stroke does.
    draw(at(editor(), .25f, .8f))
    assertEquals(exercises.pages.sumOf { it.strokes.size } + 1, strokes().size)
  }

  @Test fun theCloseButtonKeepsTheStroke() = desk.run {
    openBoth(); val control = control(); val before = strokes()
    writeWhile { tap(onPane(close)); settle() }
    assertNull(pane())
    beside(exercises)
    assertOneStroke(before, control, 7)
  }

  /** The finger which writes and the one which presses ⇄ or × are two contacts of one gesture. */
  @Test fun aFingerStrokeSurvivesARealTap() = desk.run {
    openBoth { device.chooseDrawWithFinger(true) }
    var before = saved(lesson).size
    for (samples in listOf(6, 50)) for (label in listOf(swap, close)) {
      Contacts().run {
        val writer = down(at(editor(), .2f, .7f))
        write(writer, 1..minOf(samples, 25))
        if (samples > 25) repeat(samples - 25) { i -> write(writer, (24 - i % 12)..(24 - i % 12)) }
        tap(onPane(label)); settle()
        write(writer, 26..28); up(writer)
      }
      settle()
      if (label == swap) {
        assertEquals("$samples samples and ⇄", exercises.info.id, model.session!!.noteId)
        assertEquals(exercises.pages.sumOf { it.strokes.size }, saved(exercises).size)
        swap()
      } else {
        assertNull("$samples samples and ×", pane())
        beside(exercises)
      }
      assertEquals("$samples samples, ${app.getString(label)}", ++before, strokes().size)
    }
    dieAndReturn()
    assertEquals("in the file", before, saved(lesson).size)
  }

  /** Two fingers at rest on the paper are not yet a zoom: the stroke is still being written. */
  @Test fun aSecondFingerAtRestDoesNotCostTheStroke() = desk.run {
    openBoth { device.chooseDrawWithFinger(true) }
    val finger = MotionEvent.TOOL_TYPE_FINGER
    for ((name, change) in listOf<Pair<String, () -> Unit>>(
      "nothing happens" to { },
      "a narrower window" to { resize(1000, settle = false) },
      "a swap" to { rule.runOnUiThread { model.swapWithReference(auth) }; settle() },
    )) {
      val before = strokes().map { it.id }
      Contacts().run {
        val writer = down(at(editor(), .2f, .7f), finger)
        write(writer, 1..6)
        val other = down(at(editor(), .7f, .4f), finger)
        ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS)
        change()
        up(writer); up(other)
      }
      settle()
      if (model.session!!.noteId == exercises.info.id) swap()
      resize(1280)
      assertEquals(name, 7, strokes().single { it.id !in before }.points.size)
    }
  }

  @Test fun aZoomDuringTheResizeLeavesNoInk() = desk.run {
    openBoth { device.chooseDrawWithFinger(true) }
    val before = strokes().size
    Contacts().run {
      val a = down(at(editor(), .3f, .5f)); write(a, 1..3)
      val b = down(at(editor(), .7f, .5f))
      for (i in 1..8) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS); move(a to at(editor(), .3f - i * .01f, .5f), b to at(editor(), .7f + i * .01f, .5f)) }
      resize(1000, settle = false)
      up(b); up(a)
    }
    settle()
    assertEquals(before, strokes().size)
  }

  @Test fun undoAndRedoTakeTheInterruptedStrokeWhole() = desk.run {
    openBoth(); val before = strokes().map { it.id }
    writeWhile { resize(1000, settle = false) }
    resize(1280)
    val after = strokes().map { it.id }
    assertEquals(before.size + 1, after.size)
    tap(R.string.qtools_undo); assertEquals(before, strokes().map { it.id })
    tap(R.string.qtools_redo); assertEquals(after, strokes().map { it.id })
    assertEquals(7, strokes().single { it.id !in before }.points.size)
    swap(); assertEquals("in the file", after, saved(lesson).map { it.id })
  }

  @Test fun aRestingHandDoesNotPressTheButtonsOfThePane() = desk.run {
    openBoth(); val control = control()
    for (label in listOf(swap, close)) {
      for ((name, rest) in listOf<Pair<String, SideBySide.Contacts.() -> Unit>>(
        "60 dp" to { tap(onPane(label), size = 60f) },
        "200 dp" to { tap(onPane(label), size = 200f) },
        "growing" to { val hand = down(onPane(label), size = 20f); grow(hand, 70f); grow(hand, 12f); up(hand) },
        "withdrawn" to { tap(onPane(label), withdrawn = true) },
      )) {
        val before = strokes()
        writeWhile { rest(); settle() }
        assertEquals("$name on ${app.getString(label)}", lesson.info.id, model.session!!.noteId)
        assertNotNull("$name on ${app.getString(label)}", pane())
        assertOneStroke(before, control, 13)
      }
      Contacts().tap(onPane(label), size = 80f); settle()
      assertEquals("a hand without the pen", lesson.info.id, model.session!!.noteId)
      assertNotNull("a hand without the pen", pane())
    }
  }

  @Test fun anOrdinaryFingerOrALargeThumbStillPressesThem() = desk.run {
    openBoth()
    Contacts().tap(onPane(swap), size = 70f); settle()
    assertEquals(exercises.info.id, model.session!!.noteId)
    Contacts().tap(onPane(swap)); settle()
    assertEquals(lesson.info.id, model.session!!.noteId)
    Contacts().tap(onPane(close)); settle()
    assertNull(pane())
  }

  /** Every gesture counts its contacts from zero again, so an earlier tap says nothing about the hand of this one. */
  @Test fun aHandOnThePaperDoesNotDisableThemAfterAnEarlierTap() = desk.run {
    openBoth()
    fun withAHandOnThePaper(label: Int) { Contacts().run {
      val palm = down(at(editor(), .2f, .8f), size = 120f); tap(onPane(label)); settle(); up(palm) }; settle() }
    Contacts().tap(onPane(R.string.qn_dark)); settle()
    withAHandOnThePaper(swap)
    assertEquals("⇄", exercises.info.id, model.session!!.noteId)
    Contacts().tap(onPane(R.string.qn_light)); settle()
    withAHandOnThePaper(close)
    assertNull("×", pane())
  }

  @Test fun aRefusedPalmDoesNotRefuseTheNextFinger() = desk.run {
    openBoth(); val count = strokes().size
    Contacts().tap(onPane(swap), size = 90f); settle()
    assertEquals(lesson.info.id, model.session!!.noteId)
    writeWhile { tap(onPane(swap)); settle() }
    assertEquals("another gesture", exercises.info.id, model.session!!.noteId)
    swap()
    // The same, without ever lifting the pen: the finger takes the number the palm had.
    writeWhile(y = .6f) {
      tap(onPane(swap), size = 90f); settle()
      assertEquals(lesson.info.id, model.session!!.noteId)
      tap(onPane(swap)); settle()
    }
    assertEquals("the same gesture", exercises.info.id, model.session!!.noteId)
    assertEquals(count + 2, saved(lesson).size)
  }

  /** The hand rests on the bar of the pane and the same hand's pen reaches for ⇄. */
  private fun theHandRestsWhile(tool: Int) = desk.run {
    openBoth()
    Contacts().run {
      val palm = down(onPane(R.string.qn_dark), size = 120f); val nib = down(onPane(swap), tool)
      ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS); up(nib); settle(); up(palm)
    }
    settle()
    assertEquals(exercises.info.id, model.session!!.noteId)
  }

  @Test fun thePenPressesTheButtonsWhileTheHandRestsOnThem() = theHandRestsWhile(pen)

  @Test fun theEraserEndPressesThemAsWell() = theHandRestsWhile(MotionEvent.TOOL_TYPE_ERASER)

  @Test fun aPalmOnTheButtonsStillRefusesAfterAnEarlierTap() = desk.run {
    openBoth()
    Contacts().tap(onPane(R.string.qn_dark)); settle()
    for (label in listOf(swap, close)) {
      Contacts().run {
        val palm = down(onPane(R.string.qn_light), size = 90f)
        tap(onPane(label)); settle()
        up(palm)
      }
      settle()
      assertEquals(lesson.info.id, model.session!!.noteId); assertNotNull(pane())
      writeWhile { tap(onPane(label), size = 60f); settle() }
      assertEquals(lesson.info.id, model.session!!.noteId); assertNotNull(pane())
    }
    assertTrue("the paper did not change either", rule.runOnIdle { pane()!!.dark })
  }

  // ---------- D6 · the keyboard ----------

  @Test fun thePaneLeavesTheKeyboardToTheText() = desk.run {
    openBoth()
    val keyboard = shadowOf(app.getSystemService(InputMethodManager::class.java))
    fun writing() = rule.runOnIdle { editor().editor.hasFocus() to keyboard.isSoftInputVisible }
    tap(R.string.qtools_keyboard)
    Contacts().tap(at(editor(), .3f, .2f)); settle()
    resize(700); assertEquals("writing at 700 dp", true to true, writing())
    val cursor = rule.runOnIdle { editor().editor.selectionStart }
    resize(1280)
    assertNotNull(pane())
    assertEquals("the text keeps focus and keyboard", true to true, writing())
    assertEquals(cursor, rule.runOnIdle { editor().editor.selectionStart })
    // Reading the active note is still a choice which closes the keyboard.
    rule.runOnIdle { editor().readingOnly = true }
    assertEquals("reading the active note", false to false, writing())
  }

  // ---------- D7 · the process does not survive ----------

  @Test fun theProcessBringsBackBothNotesWhereTheyWere() = desk.run {
    openBoth(); val (left, right) = readBoth()
    dieAndReturn()
    assertPlace("lesson", left, editor()); assertPlace("exercises", right, pane())
    dieAndReturn()
    assertPlace("exercises, a second time", right, pane())
  }

  @Test fun aSwapOrACloseBeforeTheProcessDiesIsRemembered() = desk.run {
    openBoth(); swap(); dieAndReturn()
    assertEquals(exercises.info.id, model.session!!.noteId)
    assertEquals(lesson.info.id, pane()?.noteId)
    tapPane(close); dieAndReturn()
    assertNotNull(model.session); assertNull(pane())
  }

  private fun staysClosed(hide: SideBySide.() -> Unit) = desk.run {
    openBoth()
    dieAndReturn { hide() }
    assertEquals("the active note opens as usual", lesson.info.id, model.session!!.noteId)
    assertNull("no pane", pane()); assertNull(model.referenceDoc)
    assertNull("no error either", model.message)
    draw(at(editor(), .25f, .8f))
    assertEquals(lesson.pages.sumOf { it.strokes.size } + 1, strokes().size)
  }

  @Test fun aMissingNoteLeavesThePaneClosed() = staysClosed {
    assertTrue(File(app.filesDir, "quaderno/${exercises.info.id}.pn").delete())
  }

  @Test fun aNoteInTheBinLeavesThePaneClosed() = staysClosed {
    val note = model.store.load(exercises.info.id)
    model.store.save(note.copy(info = note.info.copy(trashedAt = System.currentTimeMillis())))
  }

  @Test fun aNoteProtectedMeanwhileLeavesThePaneClosed() = staysClosed {
    val note = model.store.load(exercises.info.id)
    model.store.save(note.copy(info = note.info.copy(locked = true)))
  }

  @Test fun anUnreadableNoteLeavesThePaneClosed() = staysClosed {
    File(app.filesDir, "quaderno/${exercises.info.id}.pn").writeText("not a note")
  }

  @Test fun aProtectedNoteIsNeverInTheSavedState() = desk.run {
    openBoth(); tapPane(close)
    val secret = model.store.save(NotebookDocument(info = NoteInfo(title = "Diario segreto", folderId = NoteInfo.ROOT, locked = true),
      pages = listOf(NotePage(text = PageText("parole private")))))
    beside(secret)
    assertEquals("unlocked, it can be read", secret.info.id, pane()?.noteId)
    fun state() = handle.keys().joinToString { "$it=${handle.get<Any?>(it)}" }
    for (word in listOf(secret.info.id, "segreto", "private")) assertFalse(word, word in state())
    dieAndReturn()
    assertEquals(lesson.info.id, model.session!!.noteId)
    assertNull(pane()); assertNull(model.referenceDoc)
    for (word in listOf(secret.info.id, "segreto", "private")) assertFalse(word, word in state())
  }

  // ---------- D54 · where a protected note was read ----------

  private fun SideBySide.places() = app.getSharedPreferences("quaderno.reading", 0).getString("places", "").orEmpty()

  @Test fun aProtectedNoteLeavesNoPlaceInThePreferences() = desk.run {
    openBoth(); tapPane(close)
    val secret = model.store.save(NotebookDocument(info = NoteInfo(title = "Diario segreto", folderId = NoteInfo.ROOT, locked = true),
      pages = List(3) { NotePage(text = PageText("parole private")) }, paginated = true))
    beside(secret); tapPane(R.string.qn_next)
    val read = half(pane()); assertEquals(1, read.page)
    home(); assertFalse("in the pane", secret.info.id in places())
    beside(secret); assertPlace("the place lives as long as the process", read, pane())
    swap(); home(); assertFalse("in the editor", secret.info.id in places())
    rule.runOnUiThread { model.unlockActiveNote(auth) }; settle()
    assertPlace("in the editor", read, editor())
    swap(); assertFalse("leaving the editor", secret.info.id in places())
    assertTrue("an ordinary note is still remembered", lesson.info.id in places())
    dieAndReturn(); assertFalse("after the process", secret.info.id in places())
  }

  @Test fun protectingANoteForgetsThePlaceAlreadyWritten() = desk.run {
    openBoth(); val (left, right) = readBoth(); home()
    assertTrue(lesson.info.id in places() && exercises.info.id in places())
    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }; settle()
    assertTrue(model.session!!.state.value.document.info.locked)
    assertFalse("protected here", lesson.info.id in places())
    assertTrue(exercises.info.id in places())
    home(); assertFalse(lesson.info.id in places())
    rule.runOnUiThread { model.unlockActiveNote(auth); model.message = null }; settle()
    swap(); assertPlace("lesson", left, pane()); swap(); assertPlace("exercises", right, pane())
    dieAndReturn { val note = model.store.load(exercises.info.id); model.store.save(note.copy(info = note.info.copy(locked = true))) }
    assertFalse("protected by another device", exercises.info.id in places())
  }

  /** The note is protected in its file, then any operation reads the catalogue again while the note is on screen. */
  private fun SideBySide.protectElsewhere(note: NotebookDocument) {
    val now = model.store.load(note.info.id)
    model.store.save(now.copy(info = now.info.copy(locked = true)))
    readTheCatalogue()
    assertTrue(rule.runOnIdle { model.catalog.notes.first { it.id == note.info.id }.locked })
  }

  private fun SideBySide.readTheCatalogue() {
    val other = model.store.save(NotebookDocument(info = NoteInfo(title = "Altra", folderId = NoteInfo.ROOT)))
    rule.runOnUiThread { model.cover(other.info.id, null) }; settle()
  }

  @Test fun aNoteProtectedElsewhereLeavesThePaneAndItsPlaceIsForgotten() = desk.run {
    openBoth(); readBoth(); home()
    assertTrue(exercises.info.id in places())
    protectElsewhere(exercises)
    assertNull("the pane does not go on showing it", rule.runOnIdle { model.referenceDoc })
    val state = handle.keys().joinToString { "$it=${handle.get<Any?>(it)}" }
    assertFalse("nothing in the saved state", exercises.info.id in state)
    assertFalse("the catalogue forgets its place", exercises.info.id in places())
    home(); assertFalse("and nothing writes it again", exercises.info.id in places())
    assertTrue("an ordinary note is still remembered", lesson.info.id in places())
    dieAndReturn(); assertFalse("after the process", exercises.info.id in places())
  }

  @Test fun theOpenNoteProtectedElsewhereForgetsItsPlace() = desk.run {
    openBoth(); readBoth(); home()
    assertTrue(lesson.info.id in places())
    protectElsewhere(lesson)
    assertFalse("the catalogue forgets its place", lesson.info.id in places())
    home(); assertFalse("the editor still holds the older note", lesson.info.id in places())
    assertTrue(exercises.info.id in places())
  }

  @Test fun thePlaceOfAProtectedNoteIsNotWrittenAfterItIsDeleted() = desk.run {
    openBoth(); tapPane(close)
    val secret = model.store.save(NotebookDocument(info = NoteInfo(title = "Diario", folderId = NoteInfo.ROOT, locked = true),
      pages = List(3) { NotePage(text = PageText("parole private")) }, paginated = true))
    beside(secret); tapPane(R.string.qn_next); tapPane(close); home()
    assertFalse(secret.info.id in places())
    app.filesDir.resolve("quaderno").listFiles()!!.filter { secret.info.id in it.name }.forEach { assertTrue(it.deleteRecursively()) }
    readTheCatalogue()
    assertTrue(rule.runOnIdle { model.catalog.notes.none { it.id == secret.info.id } })
    home(); assertFalse("deleted", secret.info.id in places())
    dieAndReturn(); home(); assertFalse("after the process", secret.info.id in places())
  }

  @Test fun aNoteWhichIsNoLongerProtectedIsRememberedAgain() = desk.run {
    openBoth(); readBoth()
    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }; settle(); home()
    assertFalse(lesson.info.id in places())
    rule.runOnUiThread { model.unlockActiveNote(auth) }; settle()
    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }; settle()
    assertFalse(model.session!!.state.value.document.info.locked)
    home(); assertTrue(lesson.info.id in places())
  }

  @Test fun turningThePagesOfThePaneDoesNotRewriteThePreferences() = desk.run {
    openBoth(); home()
    var writes = 0
    val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> writes++ }
    val preferences = app.getSharedPreferences("quaderno.reading", 0)
    preferences.registerOnSharedPreferenceChangeListener(listener)
    repeat(2) { tapPane(R.string.qn_next) }; tapPane(R.string.qn_prev)
    assertEquals("turning pages", 0, writes)
    val read = half(pane()); assertEquals(1, read.page)
    home(); assertTrue("leaving the app writes them", writes > 0)
    preferences.unregisterOnSharedPreferenceChangeListener(listener)
    dieAndReturn(); assertPlace("exercises", read, pane())
  }

  // ---------- D8, D9 · the window and the paper of the pane ----------

  @Test fun aSwapKeepsTheFullScreen() = desk.run {
    openBoth(); tap(R.string.qn_fullscreen)
    assertTrue(shows(R.string.qn_fullscreen_leave))
    repeat(3) { swap(); assertTrue("after swap ${it + 1}", shows(R.string.qn_fullscreen_leave)) }
    tap(R.string.qn_fullscreen_leave)
    assertFalse(shows(R.string.qn_fullscreen_leave))
    swap()
    assertFalse("leaving is kept as well", shows(R.string.qn_fullscreen_leave))
  }

  @Test fun theFullScreenReturnsWithTheProcessAndEndsWithTheNote() = desk.run {
    openBoth(); tap(R.string.qn_fullscreen); swap()
    dieAndReturn()
    assertTrue(shows(R.string.qn_fullscreen_leave))
    val other = model.store.save(NotebookDocument(info = NoteInfo(title = "Formule", folderId = NoteInfo.ROOT)))
    rule.runOnUiThread { model.switchTo(other.info.id, auth) }; settle()
    assertEquals(other.info.id, model.session!!.noteId)
    assertFalse("another note opens as usual", shows(R.string.qn_fullscreen_leave))
  }

  @Test fun theDarkPaperOfThePaneStaysUntilItCloses() = desk.run {
    openBoth()
    fun dark() = rule.runOnIdle { pane()!!.dark to editor().dark }
    assertEquals(false to false, dark())
    tapPane(R.string.qn_dark); assertEquals(true to false, dark())
    resize(700); resize(1280); assertEquals("after the narrow window", true to false, dark())
    swap(); assertEquals("after a swap", true to false, dark())
    swap(); assertEquals("after two swaps", true to false, dark())
    tapPane(close); beside(exercises)
    assertEquals("a pane opened again follows the theme", false to false, dark())
  }

  @Test fun theWholeLesson() { assertEquals(2, desk.wholeLesson(narrow = 700, wide = 1280)) }

  /** The pane reaches the end of a note before the editor does. That must not move the place of the editor. */
  @Test fun aPlaceAtTheEndOfTheNoteComesBackExactly() = desk.run {
    openBoth()
    for ((width, height) in listOf(1280 to 800, 720 to 1230)) {
      resize(width, height)
      rule.runOnIdle { editor().scrollToPage(lesson.pages.lastIndex) }; settle()
      val end = half(editor()); assertEquals(lesson.pages.lastIndex, end.page)
      repeat(3) {
        swap(); assertEquals("in the pane", end.page, half(pane()).page); assertEquals(end.zoom, half(pane()).zoom, .02)
        swap(); assertPlace("back in the editor, $width by $height, ${it + 1}", end, editor())
      }
    }
  }

  /** The shape of a portrait tablet: more than one page in each half. */
  @Test fun theWholeLessonInATallWindow() {
    val tall = SideBySide(rule, ApplicationProvider.getApplicationContext(),
      { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) }, width = 720, height = 1230)
    assertEquals(2, tall.wholeLesson(narrow = 600, wide = 720))
  }
}
