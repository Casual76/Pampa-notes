package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.ReadingPositions
import dev.pampa.pampanotes.quaderno.QuadernoApp
import dev.pampa.pampanotes.quaderno.QuadernoViewModel
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1220dp-h780dp-land-mdpi")
class HistoryDispatchTest {
  @get:Rule val rule = createComposeRule()
  private val app get() = ApplicationProvider.getApplicationContext<Application>()
  private val models = ViewModelStore()
  private lateinit var model: QuadernoViewModel

  @After fun close() {
    rule.runOnUiThread { models.clear() }
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
  }

  private fun ready() {
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy
    }
    rule.waitForIdle()
    assertNull(model.message)
  }

  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance()
      .getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }

  private val restore by lazy { androidx.compose.ui.test.junit4.StateRestorationTester(rule) }

  private fun open(
    crossPage: Boolean = false, initial: String = "a", height: Float = 1528f, restoring: Boolean = false, alone: Boolean = false,
  ) {
    val first = NotePage(id = "a", height = height, text = PageText(initial))
    val doc = NotebookDocument(info = NoteInfo(id = "n", title = "Lezione"), paginated = true,
      pages = listOfNotNull(first, NotePage(id = "b").takeUnless { alone }))
    val store = NotebookStore(File(app.filesDir, "quaderno"))
    if (crossPage) {
      val (part, wav) = lessonAudio(File(app.cacheDir, "cross-page"))
      val line = PenStroke(id = "line", points = InkPoints.Builder().apply {
        add(100f, 220f, 0)
        add(500f, 220f, 400)
      }.build())
      val text = PageText("alpha", spans = listOf(TextSpan(1, 3, TextStyle(italic = true))),
        anchors = listOf(TextAnchor(1, 3, AudioAnchor("part", 100))))
      store.save(doc.copy(
        pages = listOf(first.copy(text = text, strokes = listOf(line)), NotePage(id = "b", text = PageText("beta"))),
        recordings = listOf(Recording("voice", parts = listOf(part))),
      ), mapOf(part.asset.sha256 to wav))
    } else store.save(doc)
    val factory = viewModelFactory { initializer { QuadernoViewModel(app, SavedStateHandle()) } }
    rule.runOnUiThread { model = ViewModelProvider(models, factory)[QuadernoViewModel::class.java] }
    if (restoring) restore.setContent { QuadernoApp(model) } else rule.setContent { QuadernoApp(model) }
    ready()
    rule.runOnIdle { model.open("n") }
    ready()
  }

  @Test fun androidUndoAndTheNextKeystrokeShareTheRestoredPage() {
    open()
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
    val session = requireNotNull(model.session)
    rule.runOnIdle {
      val shown = sheet()
      val editor = shown.editor
      val ime = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
      ime.setSelection(0, 1)
      editor.toggleItalic()
      assertTrue(session.state.value.page.text.spans.single().style.italic)
      ime.setSelection(1, 1)
      assertTrue(editor.onTextContextMenuItem(android.R.id.undo))
      assertEquals(PageText("a"), session.state.value.page.text)
      assertSame(session.state.value.page, shown.page)
      ime.commitText("b", 1)
    }
    assertTrue(runBlocking { session.flush() })
    val stored = NotebookStore(File(app.filesDir, "quaderno")).load("n")
    assertEquals(PageText("ab"), stored.pages[0].text)
    assertFalse(session.state.value.canRedo)
  }

  @Test fun bothPageOrderAndActivePageAreAvailableBeforeTheNextFrame() {
    open()
    val session = requireNotNull(model.session)
    rule.runOnIdle { assertTrue(session.movePages(setOf("b"), 0)) }
    ready()
    rule.runOnIdle {
      val shown = sheet()
      assertEquals(listOf("b", "a"), shown.pages.map { it.id })
      shown.onUndoGesture()
      assertEquals(listOf("a", "b"), shown.pages.map { it.id })
      assertSame(session.state.value.page, shown.page)
      shown.onRedoGesture()
      assertEquals(listOf("b", "a"), shown.pages.map { it.id })
      assertSame(session.state.value.page, shown.page)
    }
  }

  @Test fun undoingAMoveDoesNotBringTheOtherPagesSelection() {
    open(crossPage = true)
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
    val session = requireNotNull(model.session)
    assertTrue(runBlocking { session.transferSelectionAsync(session.state.value.page, setOf("line"), "b", false) })
    ready()
    rule.runOnIdle {
      val editor = sheet().editor
      requireNotNull(editor.onCreateInputConnection(EditorInfo())).setSelection(1, 3)
      assertTrue(editor.onTextContextMenuItem(android.R.id.undo))
    }
    ready()
    rule.runOnIdle {
      val editor = sheet().editor
      assertTrue(requireNotNull(editor.onCreateInputConnection(EditorInfo())).commitText("X", 1))
    }
    assertTrue(runBlocking { session.flush() })
    val stored = NotebookStore(File(app.filesDir, "quaderno")).load("n")
    val first = stored.pages.first()
    assertEquals("Xalpha", first.text.value)
    assertEquals(listOf(TextAnchor(2, 4, AudioAnchor("part", 100))), first.text.anchors)
    assertEquals(listOf(TextSpan(2, 4, TextStyle(italic = true))), first.text.spans)
    assertEquals("line", first.strokes.single().id)
    assertEquals("beta", stored.pages.last().text.value)
    assertTrue(stored.pages.last().strokes.isEmpty())
  }

  @Test fun undoingAMovePicksUpTheViewsOfBothPages() {
    open(crossPage = true)
    val session = requireNotNull(model.session)
    val views = ReadingPositions(app.getSharedPreferences("history-test-places", 0))
    val first = doubleArrayOf(2.0, 500.0, 1_100.0)
    val other = doubleArrayOf(1.5, 500.0, 700.0)
    rule.runOnIdle {
      val shown = sheet()
      shown.bind(session.state.value.document.pages, 0, shown.tools, false, true, horizontalPaging = true)
      assertTrue(runBlocking { session.transferSelectionAsync(session.state.value.page, setOf("line"), "b", false) })
      shown.bind(session.state.value.document.pages, 1, shown.tools, false, true, horizontalPaging = true)
      shown.lastViewPageId = "b"
      first.copyInto(views.view("n", "a"))
      other.copyInto(views.view("n", "b"))
      shown.lastView = views.view("n", "b")
      shown.onReadingView = { page, z, x, y -> doubleArrayOf(z, x, y).copyInto(views.view("n", page)) }
      assertTrue(shown.stepHistory(session, redo = false, reading = views))
      assertEquals("a", shown.page.id)
      assertArrayEquals(first, views.view("n", "a"), .01)
      assertArrayEquals(other, views.view("n", "b"), .01)
    }
  }

  @Test fun physicalKeysContinueAtTheEndOfARestoredWordEvenWithThePenSelected() {
    open(initial = "")
    val session = requireNotNull(model.session)
    fun key(code: Int, ctrl: Boolean = false) {
      val now = android.os.SystemClock.uptimeMillis()
      val meta = if (ctrl) KeyEvent.META_CTRL_ON else 0
      for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
        sheet().dispatchKeyEvent(KeyEvent(now, now, action, code, 0, meta))
      }
    }
    rule.runOnIdle {
      val sheet = sheet()
      assertEquals(dev.pampa.pampanotes.quaderno.tools.EditorTool.PEN, sheet.tools.selected)
      sheet.requestFocus()
      key(KeyEvent.KEYCODE_A)
      assertEquals("a", session.state.value.page.text.value)
      key(KeyEvent.KEYCODE_Z, ctrl = true)
      assertEquals("", session.state.value.page.text.value)
      key(KeyEvent.KEYCODE_Y, ctrl = true)
      assertEquals("a", session.state.value.page.text.value)
      key(KeyEvent.KEYCODE_B)
    }
    assertTrue(runBlocking { session.flush() })
    assertEquals("ab", NotebookStore(File(app.filesDir, "quaderno")).load("n").pages.first().text.value)
  }

  // Force a session update while Android holds the input batch. Ordinary UI Undo
  // settles first, so calling it through the toolbar cannot exercise this race.
  @Test fun twoImeCorrectionsPreserveTheRestoredMiddleWord() = restoreDuringTyping(0)
  @Test fun oneWholeReplacementDropsTheRestoredMiddleWord() = restoreDuringTyping(1)
  @Test fun insertingAnIdenticalLetterKeepsTheOriginalWordAddress() = restoreDuringTyping(2)

  private fun restoreDuringTyping(mode: Int) {
    open(crossPage = true)
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
    val session = requireNotNull(model.session)
    val page = session.state.value.page
    rule.runOnIdle { session.edit(page.copy(text = PageText("alpha"))) }
    ready()
    rule.runOnIdle {
      val ime = requireNotNull(sheet().editor.onCreateInputConnection(EditorInfo()))
      ime.beginBatchEdit()
      when (mode) {
        0 -> {
          ime.setSelection(0, 1)
          ime.commitText("A", 1)
          ime.setSelection(4, 5)
          ime.commitText("A", 1)
        }
        1 -> {
          ime.setSelection(0, 5)
          ime.commitText("AlphA", 1)
        }
        else -> {
          ime.setSelection(1, 1)
          ime.commitText("l", 1)
        }
      }
      session.undo()
      assertEquals(page.text, session.state.value.page.text)
      ime.endBatchEdit()
    }
    assertTrue(runBlocking { session.flush() })
    val written = NotebookStore(File(app.filesDir, "quaderno")).load("n").pages.first().text
    val expected = when (mode) {
      0 -> page.text.copy(value = "AlphA")
      1 -> PageText("AlphA")
      else -> page.text.copy(value = "allpha",
        spans = listOf(TextSpan(2, 4, TextStyle(italic = true))),
        anchors = listOf(TextAnchor(2, 4, AudioAnchor("part", 100))))
    }
    assertEquals(expected, written)
  }

  private fun keyboard() {
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
    ready()
  }

  private fun press(code: Int, ctrl: Boolean = false) {
    val now = android.os.SystemClock.uptimeMillis()
    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single()
    for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
      val handled = activity.dispatchKeyEvent(KeyEvent(now, now, action, code, 0, if (ctrl) KeyEvent.META_CTRL_ON else 0))
      if (action == KeyEvent.ACTION_DOWN) assertTrue(handled)
    }
  }

  private fun onDisk(): List<PageText> {
    val session = requireNotNull(model.session)
    assertTrue(runBlocking { session.flush() })
    val document = NotebookStore(File(app.filesDir, "quaderno")).load("n")
    document.validate()
    assertEquals(session.state.value.document, document)
    return document.pages.map { it.text }
  }

  @Test fun toolbarUndoAndRedoCoverTheEntirePassAcrossTheTwoVisiblePages() {
    open(initial = "")
    val session = requireNotNull(model.session)
    val pages = session.state.value.document.pages
    rule.runOnIdle {
      for (i in pages.indices) {
        val y = if (i == 0) 1460f else 68f
        val row = PenStroke(id = "row$i", points = InkPoints.Builder().apply {
          add(300f, y, 0)
          add(700f, y, 100)
        }.build())
        assertNotNull(session.editFrom(pages[i], pages[i].copy(strokes = listOf(row))))
      }
    }
    fun tool(id: Int) {
      rule.onNodeWithContentDescription(app.getString(id)).performScrollTo().performClick()
      ready()
    }
    tool(R.string.qtools_eraser)
    val before = session.state.value.document.pages
    val down = android.os.SystemClock.uptimeMillis()
    fun send(action: Int, page: Int, ms: Long) = rule.runOnIdle {
      val shown = sheet()
      if (action == MotionEvent.ACTION_DOWN) shown.restore(SheetPoint(540.0, 1528.0), 1.0)
      assertEquals(0..1, shown.visiblePageRange())
      val at = shown.pageToScreen(SheetPoint(500.0, if (page == 0) 1390.0 else 130.0), shown.strip.slot(page))
      val pen = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_STYLUS }
      val pos = MotionEvent.PointerCoords().apply { x = at.x.toFloat(); y = at.y.toFloat(); pressure = .5f }
      val event = MotionEvent.obtain(down, down + ms, action, 1, arrayOf(pen), arrayOf(pos),
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
      try { shown.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    send(MotionEvent.ACTION_DOWN, 0, 0)
    send(MotionEvent.ACTION_MOVE, 1, 16)
    assertEquals(before, session.state.value.document.pages)
    send(MotionEvent.ACTION_UP, 1, 32)
    val after = session.state.value.document.pages
    assertTrue(after.all { it.strokes.isEmpty() })
    onDisk()
    tool(R.string.qtools_undo)
    assertEquals(before, session.state.value.document.pages)
    onDisk()
    tool(R.string.qtools_redo)
    assertEquals(after, session.state.value.document.pages)
    onDisk()
  }

  @Test fun horizontalSwipeUpdatesTheEditorBeforeAKeyInTheSameFrame() {
    open(crossPage = true)
    rule.runOnIdle { model.device.choosePageScrollMode(dev.pampa.pampanotes.quaderno.PageScrollMode.HORIZONTAL) }
    keyboard()
    val original = requireNotNull(model.session).state.value.page.text
    rule.runOnIdle {
      val sheet = sheet()
      val old = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
      old.setSelection(3, 1)
      val down = android.os.SystemClock.uptimeMillis() - 90
      for (i in 0..6) {
        val action = when (i) {
          0 -> MotionEvent.ACTION_DOWN
          6 -> MotionEvent.ACTION_UP
          else -> MotionEvent.ACTION_MOVE
        }
        val point = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coordinates = MotionEvent.PointerCoords().apply {
          x = sheet.width * (.8f - i * .1f)
          y = sheet.height * .55f
          pressure = 1f
        }
        val event = MotionEvent.obtain(down, down + 15 * i, action, 1, arrayOf(point), arrayOf(coordinates),
          0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
      }
      assertEquals("b", requireNotNull(model.session).state.value.page.id)
      old.commitText("late", 1)
      press(KeyEvent.KEYCODE_X)
    }
    ready()
    val pages = onDisk()
    assertEquals(original, pages[0])
    assertEquals("xbeta", pages[1].value)
  }

  @Test fun firstKeyOnNextPageKeepsItsCursorAfterRecreation() {
    open(crossPage = true, restoring = true)
    keyboard()
    val next = requireNotNull(rule.onNodeWithContentDescription(app.getString(R.string.qn_next))
      .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)
    rule.runOnIdle {
      sheet().editor.setSelection(3, 1)
      assertTrue(next())
      press(KeyEvent.KEYCODE_X)
    }
    ready()
    restore.emulateSavedInstanceStateRestore()
    ready()
    rule.runOnIdle {
      requireNotNull(sheet().editor.onCreateInputConnection(EditorInfo())).commitText("y", 1)
    }
    ready()
    assertEquals(listOf("alpha", "xybeta"), onDisk().map { it.value })
  }

  @Test fun continuePageCarriesTheCursorBeforeTheNextEdit() =
    continuePage(Selection.END, KeyEvent.KEYCODE_X) { it + "x" }

  @Test fun deleteAfterContinueActsOnTheLastCharacterOfTheTail() =
    continuePage(Selection.END, KeyEvent.KEYCODE_DEL) { it.dropLast(1) }

  @Test fun aSelectionAcrossTheSplitCannotReplaceHalfTheSelectedText() =
    continuePage(Selection.CROSSING, KeyEvent.KEYCODE_X) { "x" + it }

  @Test fun reversedSelectionEntirelyInTheTailStillRefersToTheSameLetters() =
    continuePage(Selection.TAIL, KeyEvent.KEYCODE_X) { it.dropLast(2) + "x" }

  private enum class Selection { CROSSING, END, TAIL }

  private fun continuePage(selection: Selection, key: Int, expected: (String) -> String) {
    val body = "uno\ndue\ntre\nquattro\ncinque\nsei"
    open(initial = body, height = 240f)
    keyboard()
    val action = requireNotNull(rule.onNodeWithText(app.getString(R.string.qlottoch_flow))
      .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)
    lateinit var split: List<String>
    rule.runOnIdle {
      val editor = sheet().editor
      when (selection) {
        Selection.END -> editor.setSelection(body.length)
        Selection.CROSSING -> editor.setSelection(1, body.length)
        Selection.TAIL -> editor.setSelection(body.length, body.length - 2)
      }
      assertTrue(action())
      split = requireNotNull(model.session).state.value.document.pages.map { it.text.value }
      // The empty page which was there is the next one.
      assertEquals(2, split.size)
      assertTrue(split[1].endsWith("sei"))
      press(key)
    }
    ready()
    assertEquals(listOf(split.first(), expected(split[1])), onDisk().map { it.value })
  }

  @Test @Config(sdk = [34])
  fun insertingAPictureBetweenTwoCorrectionsCannotDoubleTheWord() = addPhotoWhileTyping(at = 2)

  @Test @Config(sdk = [34])
  fun theMiddleAudioReferenceMovesWithTheWholeWordBelowThePhoto() = addPhotoWhileTyping(at = 0)

  @Test @Config(sdk = [34])
  fun aPhotoInsideACompositionCannotRestoreTheReplacedCharacters() = addPhotoWhileTyping(at = 2, composing = true)

  private fun addPhotoWhileTyping(at: Int, composing: Boolean = false) {
    open(crossPage = true)
    keyboard()
    val session = requireNotNull(model.session)
    val input = rule.runOnIdle {
      val ime = requireNotNull(sheet().editor.onCreateInputConnection(EditorInfo()))
      sendPhoto(ime, at)
      if (composing) {
        ime.setSelection(1, 3)
        assertTrue(ime.setComposingText("xx", 1))
      } else {
        assertTrue(ime.beginBatchEdit())
        ime.setSelection(0, 1)
        assertTrue(ime.commitText("A", 1))
        ime.setSelection(4, 5)
        assertTrue(ime.commitText("A", 1))
      }
      ime
    }
    ready()
    val withPhoto = session.state.value.page.text
    rule.runOnIdle {
      assertEquals(at, withPhoto.figures.single().offset)
      if (composing) input.finishComposingText() else input.endBatchEdit()
      assertEquals(session.state.value.page.text.value, sheet().editor.text.toString())
    }
    val page = onDisk().first()
    assertEquals(if (composing) "axx\nha" else "AlphA".replaceRange(at, at, "\n"), page.value)
    assertEquals(if (composing) 3 else at, page.figures.single().offset)
    if (!composing) {
      val linked = page.anchors.joinToString("") { page.value.substring(it.start, it.end) }
      assertEquals("lp", linked)
      assertTrue(page.anchors.all { it.audio == AudioAnchor("part", 100) })
      // A reserved line inserted inside the italic word inherits its style.
      // Both capitalizations leave all ranges exactly as after photo insertion.
      assertEquals(withPhoto.copy(value = page.value), page)
      val middle = if (at == 2) 1 else 2
      assertEquals(listOf(TextSpan(middle, 4, TextStyle(italic = true))), page.spans)
    }
  }

  private fun sendPhoto(ime: android.view.inputmethod.InputConnection, at: Int) {
    val uri = android.net.Uri.parse("content://example.quaderno/lessons/1")
    val bytes = java.io.ByteArrayOutputStream()
    val bitmap = android.graphics.Bitmap.createBitmap(40, 10, android.graphics.Bitmap.Config.ARGB_8888)
    try {
      bitmap.eraseColor(android.graphics.Color.BLUE)
      assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bytes))
    } finally { bitmap.recycle() }
    org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { bytes.toByteArray().inputStream() }
    ime.setSelection(at, at)
    val description = android.content.ClipDescription("prova", arrayOf("image/png"))
    assertTrue(ime.commitContent(android.view.inputmethod.InputContentInfo(uri, description, null), 0, null))
  }

  @Test fun startOfPageAndPhysicalKeyboardSurviveAWindowRecreation() {
    open(crossPage = true, restoring = true)
    keyboard()
    val next = requireNotNull(rule.onNodeWithContentDescription(app.getString(R.string.qn_next))
      .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)
    rule.runOnIdle {
      assertTrue(next())
      press(KeyEvent.KEYCODE_FORWARD_DEL)
      assertEquals(0, sheet().editor.selectionStart)
      assertEquals("eta", sheet().editor.text.toString())
    }
    ready()
    restore.emulateSavedInstanceStateRestore()
    ready()
    rule.runOnIdle {
      assertEquals(0, sheet().editor.selectionStart)
      assertEquals(0, sheet().editor.selectionEnd)
      press(KeyEvent.KEYCODE_Y)
    }
    ready()
    assertEquals(listOf("alpha", "yeta"), onDisk().map { it.value })
  }

  @Test fun textCommittedAtTheLastInstantChangesTheOverflowOffset() {
    val body = "uno\ndue\ntre\nquattro\ncinque\nsei"
    open(initial = body, height = 240f)
    keyboard()
    val action = requireNotNull(rule.onNodeWithText(app.getString(R.string.qlottoch_flow))
      .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)
    rule.runOnIdle {
      val old = requireNotNull(sheet().editor.onCreateInputConnection(EditorInfo()))
      old.beginBatchEdit()
      old.setSelection(0, 0)
      old.commitText("nota ", 1)
      assertTrue(action())
      old.endBatchEdit()
    }
    ready()
    assertEquals(listOf("nota uno\ndue\ntre\n", "quattro\ncinque\nsei"), onDisk().map { it.value })
  }

  @Test fun repeatingTheSplitPutsTheCaretBackAfterTheLastWord() {
    val body = "uno\ndue\ntre\nquattro\ncinque\nsei"
    open(initial = body, height = 240f)
    keyboard()
    val action = requireNotNull(rule.onNodeWithText(app.getString(R.string.qlottoch_flow))
      .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)
    rule.runOnIdle {
      sheet().editor.setSelection(body.length)
      assertTrue(action())
      press(KeyEvent.KEYCODE_Z, ctrl = true)
      press(KeyEvent.KEYCODE_Y, ctrl = true)
      press(KeyEvent.KEYCODE_X)
    }
    ready()
    assertEquals(listOf("uno\ndue\ntre\n", "quattro\ncinque\nseix"), onDisk().map { it.value })
  }

  @Test @Config(sdk = [34])
  fun retypingTheSameLastLetterDoesNotReattachItsOldAudio() {
    open(crossPage = true)
    keyboard()
    val input = rule.runOnIdle {
      val ime = requireNotNull(sheet().editor.onCreateInputConnection(EditorInfo()))
      sendPhoto(ime, 2)
      ime.beginBatchEdit()
      ime.setSelection(1, 3)
      assertTrue(ime.commitText("X", 1))
      assertTrue(ime.commitText("p", 1))
      ime
    }
    ready()
    rule.runOnIdle { input.endBatchEdit() }
    val page = onDisk().first()
    assertEquals("aX\npha", page.value)
    assertTrue(page.anchors.isEmpty())
    rule.runOnIdle {
      press(KeyEvent.KEYCODE_Z, ctrl = true)
      press(KeyEvent.KEYCODE_Y, ctrl = true)
    }
    assertEquals(page, onDisk().first())
  }

  @Test @Config(sdk = [34])
  fun reorderingIdenticalLettersMovesOnlyTheInterveningPhoto() {
    open(initial = "aaaa")
    keyboard()
    val input = rule.runOnIdle {
      val ime = requireNotNull(sheet().editor.onCreateInputConnection(EditorInfo()))
      sendPhoto(ime, 2)
      ime.beginBatchEdit()
      ime.setSelection(0, 1)
      ime.commitText("", 1)
      ime.setSelection(3, 3)
      ime.commitText("a", 1)
      ime
    }
    ready()
    rule.runOnIdle {
      assertEquals(2, requireNotNull(model.session).state.value.page.text.figures.single().offset)
      input.endBatchEdit()
      assertEquals("a\naaa", sheet().editor.text.toString())
    }
    assertEquals(1, onDisk().first().figures.single().offset)
  }

  private fun continueAction() = requireNotNull(rule.onNodeWithText(app.getString(R.string.qlottoch_flow))
    .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)

  @Test fun repeatingATypedLetterIsNotAnotherPageSplit() {
    val body = "uno\ndue\ntre\nquattro\ncinque\nsei"
    open(initial = body, height = 240f)
    keyboard()
    val split = continueAction()
    rule.runOnIdle {
      val field = sheet().editor
      field.setSelection(body.length, body.length - 3)
      assertTrue(split())
      field.setSelection(field.length())
      press(KeyEvent.KEYCODE_A)
      press(KeyEvent.KEYCODE_Z, ctrl = true)
    }
    ready()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_prev)).performClick()
    ready()
    rule.runOnIdle {
      press(KeyEvent.KEYCODE_Y, ctrl = true)
      val field = sheet().editor
      assertEquals("quattro\ncinque\nseia", field.text.toString())
      assertEquals(field.selectionStart, field.selectionEnd)
      press(KeyEvent.KEYCODE_X)
    }
    assertEquals("quattro\ncinque\nseia", onDisk()[1].value.replace("x", ""))
  }

  @Test fun repeatingASplitOverALongTextStillRestoresTheCaret() {
    val body = "uno\ndue\ntre\nquattro\ncinque\nsei\nsette\notto\nnove"
    open(initial = body, height = 240f)
    keyboard()
    val split = continueAction()
    rule.runOnIdle {
      val field = sheet().editor
      field.setSelection(field.length())
      assertTrue(split())
    }
    ready()
    rule.runOnIdle {
      press(KeyEvent.KEYCODE_Z, ctrl = true)
      press(KeyEvent.KEYCODE_Y, ctrl = true)
      press(KeyEvent.KEYCODE_X)
    }
    assertEquals(listOf("uno\ndue\ntre\n", "quattro\ncinque\nsei\nsette\notto\nnovex"), onDisk().map { it.value })
  }

  @Test fun theSplitSelectionSurvivesRecreationBetweenUndoAndRedo() = splitSelection(alone = true)

  @Test fun theSplitSelectionComesBackAlsoOnAPageWhichWasThere() = splitSelection(alone = false)

  private fun splitSelection(alone: Boolean) {
    val body = "uno\ndue\ntre\nquattro\ncinque\nsei"
    open(initial = body, height = 240f, restoring = true, alone = alone)
    keyboard()
    val split = continueAction()
    rule.runOnIdle {
      sheet().editor.setSelection(body.length, body.length - 3)
      assertTrue(split())
      press(KeyEvent.KEYCODE_Z, ctrl = true)
    }
    ready()
    restore.emulateSavedInstanceStateRestore()
    ready()
    rule.runOnIdle {
      press(KeyEvent.KEYCODE_Y, ctrl = true)
      press(KeyEvent.KEYCODE_X)
    }
    assertEquals("quattro\ncinque\nx", onDisk()[1].value)
  }
}
