package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.ui.fluid.FluidColorPickerStrings
import dev.antigravity.fluidengine.ui.fluid.FluidColorPickerTags
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1220dp-h780dp-land-mdpi")
class NotebookWorkspaceTest {
  @get:Rule val rule = createComposeRule()
  private val context = ApplicationProvider.getApplicationContext<Application>()
  private lateinit var model: QuadernoViewModel
  private val session get() = checkNotNull(model.session)

  private fun ready() {
    rule.waitUntil(20_000L) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      !model.busy
    }
    rule.waitForIdle()
    assertNull(model.message)
  }

  private var night by androidx.compose.runtime.mutableStateOf(false)

  /** Lotto BQ · The evening theme of the phone comes on while the note is open. */
  @Test fun theOpenSheetFollowsThePhoneUntilSomebodyChooses() {
    open()
    fun dark() = rule.runOnIdle { sheet().dark }
    assertFalse(dark())
    rule.runOnIdle { night = true }
    assertTrue("the bars are dark, and so is the sheet", dark())
    rule.runOnIdle { night = false }
    assertFalse(dark())
    button(R.string.qn_options).performClick()
    row(R.string.qn_dark).performScrollTo().performClick()
    assertTrue(dark())
    rule.runOnIdle { night = true }
    rule.runOnIdle { night = false }
    assertTrue("a choice made here stays", dark())
  }

  /** Lotto BQ · A table lies between two of the words which were found: showing them must not put it under the next key. */
  @Test fun whatIsShownOnTheSheetNeverTakesATableAway() {
    open()
    val table = TextTable(id = "t", offset = 4, rows = listOf(listOf("Fase", "sole luce")))
    rule.runOnIdle { session.edit(session.state.value.page.copy(text = PageText("sole\nluce e sole luce", tables = listOf(table)))) }
    action(R.string.qtools_keyboard)
    fun find(results: Int, type: Boolean) {
      button(R.string.qn_options).performClick()
      row(R.string.qn_find).performScrollTo().performClick()
      // The panel remembers the words for as long as the note is open.
      if (type) rule.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("sole luce")
      val count = context.getString(R.string.qn_find_count, 1, results, 1)
      rule.waitUntil(20_000) { rule.onAllNodesWithText(count).fetchSemanticsNodes().isNotEmpty() }
    }
    find(3, type = true)
    row(R.string.qn_find_show).performScrollTo().performClick()
    rule.waitForIdle()
    rule.runOnIdle {
      val sheet = sheet()
      assertTrue(sheet.readingMark.visible)
      assertEquals(sheet.editor.selectionStart, sheet.editor.selectionEnd)
      requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo())).commitText("X", 1)
    }
    rule.waitForIdle()
    rule.runOnIdle {
      val text = session.state.value.page.text
      assertEquals("Xsole\nluce e sole luce", text.value)
      assertEquals(table.rows, text.tables.single().rows)
    }
    // The next one is in the table: its cell is marked.
    find(3, type = false)
    button(R.string.qn_find_next).performScrollTo().performClick()
    row(R.string.qn_find_show).performScrollTo().performClick()
    rule.waitForIdle()
    rule.runOnIdle { assertTrue(sheet().readingMark.visible) }
  }

  /** Lotto BS · The outline takes to a title with the pen in hand too, and again after the page has gone elsewhere. */
  @Test fun theOutlineTakesToATitleWithEveryTool() {
    open()
    val title = TextStyle(bold = true, fontSize = 48f)
    val words = "Introduzione\n" + "riga\n".repeat(120) + "Conclusione\n" + "riga\n".repeat(20)
    val at = words.indexOf("Conclusione")
    val content = PageText(words, spans = listOf(TextSpan(0, 12, title), TextSpan(at, at + 11, title)))
    rule.runOnIdle { session.edit(session.state.value.page.copy(text = content, height = 9_000f)) }
    ready()
    fun jump() {
      button(R.string.qn_options).performClick()
      row(R.string.qn6b_outline).performScrollTo().performClick()
      rule.onNodeWithText("Conclusione").performScrollTo().performClick()
      rule.waitForIdle()
      ready()
    }
    jump()
    rule.runOnIdle {
      assertEquals(EditorTool.PEN, sheet().tools.selected)
      assertTrue("${sheet().visibleCenter()}", sheet().visibleCenter().y > 3_000)
      assertTrue(sheet().readingMark.visible)
    }
    action(R.string.qtools_keyboard)
    repeat(2) {
      jump()
      rule.runOnIdle {
        assertTrue("time $it: ${sheet().visibleCenter()}", sheet().visibleCenter().y > 3_000)
        sheet().scrollToPage(0)
      }
      rule.waitForIdle()
      rule.runOnIdle { assertTrue(sheet().visibleCenter().y < 1_000) }
    }
  }

  private fun open(big: Boolean = false, transcript: Boolean = false, rtl: Boolean = big) {
    rule.runOnUiThread { model = QuadernoViewModel(context, SavedStateHandle()) }
    rule.setContent {
      CompositionLocalProvider(
        LocalDensity provides Density(1f, if (big) 2f else 1f),
        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        androidx.compose.ui.platform.LocalConfiguration provides android.content.res.Configuration(context.resources.configuration).apply {
          uiMode = uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv() or
            if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO
        },
      ) { QuadernoApp(model) }
    }
    ready()
    if (transcript) {
      val v = RecordingVersion(text = "Luce verde", model = "Locale")
      val rec = Recording(title = "Esempio", parts = emptyList(), versions = listOf(v), currentVersion = v.id)
      val source = model.store.save(NotebookDocument(recordings = listOf(rec)))
      rule.runOnIdle { model.open(source.info.id) }
    } else rule.runOnIdle { model.create(NoteInfo.ROOT, Paper.PLAIN) }
    ready()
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

  private fun button(label: Int) = rule.onNodeWithContentDescription(context.getString(label))
  private fun row(label: Int) = rule.onNodeWithText(context.getString(label))
  private fun action(label: Int) = button(label).performScrollTo().assertIsDisplayed().performClick()

  @Test fun theWheelAndFullPickerStayAboveThePaperUntilDismissed() {
    open()
    val note = session.state.value.document
    val before = rule.runOnIdle { sheet().transform!! }
    button(R.string.qtools_wheel).assertIsDisplayed().performClick()
    fun choose(label: String, page: Int = R.string.qtools_wheel) {
      val wheel = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, context.getString(page))
      val target = rule.onNode(hasContentDescription(label) and hasAnyAncestor(wheel))
      if (!target.isDisplayed()) target.performScrollTo()
      target.assertIsDisplayed().performTouchInput { click() }
      rule.waitForIdle()
    }
    choose(context.getString(R.string.qtools_pen))
    choose(context.getString(R.string.qtools_monoline), R.string.qtools_pen)
    rule.runOnIdle { assertEquals(Brush.MONOLINE, sheet().tools.pen.brush) }
    choose(context.getString(R.string.qtools_color))
    choose(FluidColorPickerStrings.of(FluidLanguage.Italian).custom, R.string.qtools_color)
    rule.mainClock.advanceTimeBy(600)
    rule.onNodeWithTag(FluidColorPickerTags.Picker).assertExists()
    val canvas = rule.runOnIdle { sheet() }
    rule.runOnIdle {
      val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single()
      (activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed()
    }
    rule.mainClock.advanceTimeBy(700)
    rule.onNodeWithTag(FluidColorPickerTags.Picker).assertDoesNotExist()
    button(R.string.qtools_close).assertIsDisplayed().performClick()
    rule.runOnIdle {
      assertSame(canvas, sheet())
      assertFalse(canvas.wheelOpen())
      assertEquals(before.readingPoint, canvas.transform!!.readingPoint)
      assertEquals(before.zoom, canvas.transform!!.zoom, 0.0)
      assertEquals(note, session.state.value.document)
    }
  }

  @Test fun formattingSitsBelowTheSameToolsAndSupportsDirectListsAndIndentation() {
    open()
    val pen = button(R.string.qtools_pen).assertIsDisplayed().getUnclippedBoundsInRoot()
    action(R.string.qtools_keyboard)
    val tool = button(R.string.qn_use_pen).assertIsDisplayed().getUnclippedBoundsInRoot()
    val format = button(R.string.qn_bold).assertIsDisplayed().getUnclippedBoundsInRoot()
    assertTrue("$tool / $format", tool.bottom <= format.top)
    assertEquals(pen.left.value, tool.left.value, 1f)
    button(R.string.qtools_highlighter).assertIsDisplayed()
    rule.onAllNodesWithContentDescription(context.getString(R.string.qtools_undo)).assertCountEquals(1)
    rule.runOnIdle { sheet().editor.text.append("Laboratorio") }
    action(R.string.qtype_checklist)
    action(R.string.qtype_increase)
    rule.runOnIdle {
      val paragraph = session.state.value.page.text.paragraphs.single().style
      assertEquals(ParagraphList.CHECKLIST, paragraph.list)
      assertEquals(1, paragraph.indent)
    }
    action(R.string.qtype_numbers)
    action(R.string.qtype_decrease)
    action(R.string.qtype_bullets)
    action(R.string.qtools_highlighter)
    button(R.string.qn_bold).assertDoesNotExist()
    rule.runOnIdle {
      val text = session.state.value.page.text
      assertEquals("Laboratorio", text.value)
      assertEquals(ParagraphList.BULLET, text.paragraphs.single().style.list)
      assertEquals(0, text.paragraphs.single().style.indent)
      assertEquals(EditorTool.HIGHLIGHTER, sheet().tools.selected)
    }
  }

  private fun insets(keyboard: Int) {
    rule.runOnUiThread {
      var view: View = sheet()
      while (view !is ComposeView) view = view.parent as View
      view.dispatchApplyWindowInsets(WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48))
        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard))
        .setVisible(WindowInsetsCompat.Type.ime(), keyboard > 0).build().toWindowInsets())
    }
    rule.waitForIdle()
  }

  @Test fun theSheetGoesBackToItsSizeWhenTheEyedropperHasClosedTheKeyboard() {
    open()
    insets(keyboard = 0)
    action(R.string.qtools_keyboard)
    val still = rule.runOnIdle { sheet().height }
    insets(keyboard = 320)
    val typing = rule.runOnIdle { sheet().height }
    assertNotEquals(still, typing)
    rule.runOnUiThread { sheet().showWheel() }
    button(R.string.qtools_color).performClick()
    button(R.string.qlotto4_eyedropper).performClick()
    button(R.string.qlotto4_eyedropper_cancel).assertIsDisplayed()
    insets(keyboard = 0)
    button(R.string.qlotto4_eyedropper_cancel).performClick()
    assertEquals(still, rule.runOnIdle { sheet().height })
  }

  @Config(qualifiers = "it-w360dp-h740dp-mdpi")
  @Test fun aTallerEyedropperCapsuleDoesNotMoveTheSheetUnderThePen() {
    open(big = true, rtl = false)
    val still = rule.runOnIdle { sheet().height }
    rule.runOnUiThread { sheet().showWheel() }
    // A testo doppio la ruota esce in parte dallo schermo del telefono: si scelgono le sue voci come fa TalkBack.
    button(R.string.qtools_color).performSemanticsAction(SemanticsActions.OnClick)
    button(R.string.qlotto4_eyedropper).performSemanticsAction(SemanticsActions.OnClick)
    button(R.string.qlotto4_eyedropper_cancel).assertIsDisplayed()
    // Il suggerimento va su due righe: la capsula è più alta di quella degli strumenti, il foglio resta com'era.
    assertEquals(still, rule.runOnIdle { sheet().height })
    button(R.string.qlotto4_eyedropper_cancel).performClick()
    assertEquals(still, rule.runOnIdle { sheet().height })
  }

  @Config(qualifiers = "it-w360dp-h740dp-mdpi")
  @Test fun onAPhoneASelectionLeavesTheToolsWhereTheyWereScrolled() {
    open()
    val stroke = PenStroke(id = "s", points = InkPoints.Builder().apply { add(80f, 80f, 0); add(240f, 120f, 12) }.build())
    rule.runOnIdle { session.edit(session.state.value.page.copy(strokes = listOf(stroke))) }
    ready()
    val undo = button(R.string.qtools_undo).performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
    rule.runOnIdle { sheet().selectWhenShown(setOf("s")) }
    button(R.string.qn_delete).assertExists()
    button(R.string.qtools_undo).assertDoesNotExist()
    rule.runOnIdle { sheet().clearSelection() }
    assertEquals(undo, button(R.string.qtools_undo).assertIsDisplayed().getUnclippedBoundsInRoot())
  }

  @Test fun fullScreenKeepsKeyboardSelectionToolsAndTheVoiceAction() {
    open()
    action(R.string.qtools_keyboard)
    rule.runOnIdle {
      val editor = sheet().editor
      editor.text.append("Colori complementari")
      editor.setSelection(0, 6)
      sheet().restore(SheetPoint(420.0, 190.0), 2.0)
    }
    button(R.string.qn_fullscreen).performClick()
    button(R.string.qn_title).assertDoesNotExist()
    button(R.string.qn_options).assertDoesNotExist()
    button(R.string.qn_voice).assertIsDisplayed()
    button(R.string.qn_fullscreen_leave).assertIsDisplayed()
    button(R.string.qn_bold).assertIsDisplayed()
    button(R.string.qtools_lasso).assertIsDisplayed()
    rule.runOnIdle {
      val editor = sheet().editor
      assertEquals(0, editor.selectionStart)
      assertEquals(6, editor.selectionEnd)
      assertEquals(2.0, sheet().transform!!.zoom, 0.001)
    }
    action(R.string.qn_bold)
    button(R.string.qn_fullscreen_leave).performClick()
    button(R.string.qn_title).assertIsDisplayed()
    button(R.string.qn_insert).assertIsDisplayed()
    rule.runOnIdle {
      assertEquals(6, session.state.value.page.text.spans.single().end)
      assertTrue(session.state.value.page.text.spans.single().style.bold)
      assertEquals(EditorTool.TEXT, sheet().tools.selected)
    }
  }

  @Test fun aReadOnlySheetDoesNotAllowDelayedInputAndRestoresTheWritingTool() {
    open()
    action(R.string.qtools_keyboard)
    val input = rule.runOnIdle {
      val editor = sheet().editor
      editor.text.append("Elementi")
      editor.setSelection(3)
      requireNotNull(editor.onCreateInputConnection(EditorInfo()))
    }
    button(R.string.qn_reading).performClick()
    button(R.string.qn_reading_leave).assertIsDisplayed()
    button(R.string.qtools_keyboard).assertDoesNotExist()
    button(R.string.qn_insert).assertDoesNotExist()
    rule.runOnIdle {
      val sheet = sheet()
      input.commitText("Errato", 1)
      input.closeConnection()
      assertFalse(sheet.editor.focusForTyping())
      assertNull(sheet.editor.onCreateInputConnection(EditorInfo()))
      assertEquals("Elementi", sheet.editor.text.toString())
      assertEquals("Elementi", session.state.value.page.text.value)
    }
    button(R.string.qn_reading_leave).performClick()
    button(R.string.qn_bold).assertIsDisplayed()
    rule.runOnIdle {
      val editor = sheet().editor
      assertTrue(editor.isEnabled)
      assertEquals(3, editor.selectionStart)
      assertNotNull(editor.onCreateInputConnection(EditorInfo()))
    }
  }

  @Test fun fullScreenKeepsTheSameViewAndBackReturnsToTheTitleBeforeClosing() {
    open()
    val initial = rule.runOnIdle {
      session.edit(session.state.value.page.copy(height = 6_000f))
      sheet()
    }
    rule.runOnIdle { initial.restore(SheetPoint(540.0, 2220.0), 2.5) }
    button(R.string.qn_fullscreen).performClick()
    rule.runOnIdle {
      assertSame(initial, sheet())
      assertEquals(2220.0, sheet().visibleCenter().y, .01)
      assertEquals(2.5, sheet().transform!!.zoom, .001)
      val current = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).single() as androidx.activity.ComponentActivity
      current.onBackPressedDispatcher.onBackPressed()
    }
    button(R.string.qn_fullscreen).assertIsDisplayed()
    rule.runOnIdle { assertSame(initial, sheet()) }
  }

  @Test fun onlyTheModalTableSheetHidesTheNoteCommandsFromTalkBack() {
    open()
    val options = button(R.string.qn_options)
    options.assertIsDisplayed()
    button(R.string.qn_insert).performClick()
    // Sul tablet il menu è parallelo. Il foglio della tabella, invece, blocca la pagina.
    options.assertExists()
    row(R.string.qn6_table_insert).performScrollTo().performClick()
    rule.waitForIdle()
    row(R.string.qn6_table_insert_action).assertIsDisplayed()
    options.assertDoesNotExist()
    row(R.string.qn_cancel).performClick()
    rule.waitForIdle()
    options.assertIsDisplayed().performClick()
    row(R.string.qn_find).assertExists()
  }

  @Test fun insertMenuHasOnlyInsertionCommandsAndStaysByItsButton() {
    open()
    val origin = button(R.string.qn_insert).assertIsDisplayed().getUnclippedBoundsInRoot()
    button(R.string.qn_insert).performClick()
    val option = row(R.string.qn_photo).assertIsDisplayed().getUnclippedBoundsInRoot()
    assertTrue(option.top > origin.bottom && option.left < origin.right && option.right > origin.left)
    row(R.string.qn_paste_photo).assertIsDisplayed()
    row(R.string.qn_add_pdf_note).assertIsDisplayed()
    row(R.string.qn_add_page).assertDoesNotExist()
    row(R.string.qn_print).assertDoesNotExist()
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    row(R.string.qn_add_pdf_note).assertDoesNotExist()
    rule.runOnIdle { assertFalse(session.state.value.document.paginated) }
  }

  @Test fun favoriteFromTheNoteAndUndoRoundTripWithTheCurrentDocument() {
    open()
    button(R.string.qn_options).performClick()
    row(R.string.qlibrary_pin).performScrollTo().performClick()
    rule.runOnIdle { assertTrue(session.state.value.document.info.pinned) }
    button(R.string.qn_options).performClick()
    row(R.string.qlibrary_unpin).assertExists()
    button(R.string.qtools_panel_close).performScrollTo().performClick()
    action(R.string.qtools_undo)
    rule.runOnIdle { assertFalse(session.state.value.document.info.pinned) }
  }

  @Config(qualifiers = "en-w360dp-h610dp-mdpi")
  @Test fun smallScreenAtDoubleSizeCanEnterAndLeaveFocusModeThroughMore() {
    open(big = true)
    assertTrue(button(R.string.qn_title).getUnclippedBoundsInRoot().right > 64.dp)
    button(R.string.qn_options).performClick()
    row(R.string.qn_fullscreen).performScrollTo().performClick()
    button(R.string.qn_voice).assertIsDisplayed()
    button(R.string.qn_fullscreen_leave).assertIsDisplayed().performClick()
    button(R.string.qn_options).assertIsDisplayed()
    action(R.string.qtools_keyboard)
    button(R.string.qn_bold).performScrollTo().assertIsDisplayed()
    action(R.string.qn_use_pen)
    button(R.string.qtools_keyboard).assertIsDisplayed()
  }

  @Test fun readingSearchJumpsOnTheSameSheetWithoutReplacingTextOrRestoringTheKeyboard() {
    open()
    val content = PageText("Risonanza\n" + "Scala\n".repeat(90) + "Risonanza")
    rule.runOnIdle { session.edit(session.state.value.page.copy(text = content, height = 5600f)) }
    ready()
    action(R.string.qtools_keyboard)
    rule.runOnIdle { sheet().editor.setSelection(4) }
    button(R.string.qn_reading).performClick()
    button(R.string.qn_options).performClick()
    row(R.string.qn_find).performScrollTo().performClick()
    rule.onNode(hasSetTextAction()).performTextInput("Risonanza")
    rule.waitUntil(20_000) {
      rule.onAllNodesWithContentDescription(context.getString(R.string.qn_find_next)).fetchSemanticsNodes().isNotEmpty()
    }
    row(R.string.qn_find_replace).assertDoesNotExist()
    rule.onNodeWithText(context.getString(R.string.qn_find_replace_all, 2)).assertDoesNotExist()
    button(R.string.qn_find_next).performScrollTo().performClick()
    row(R.string.qn_find_show).performScrollTo().performClick()
    button(R.string.qn_reading_leave).assertIsDisplayed()
    button(R.string.qtools_keyboard).assertDoesNotExist()
    rule.runOnIdle {
      val shown = sheet()
      assertFalse(shown.editor.isFocused)
      assertTrue(shown.visibleCenter().y > 1400)
      assertEquals(content, shown.page.text)
      assertEquals(4, shown.editor.selectionStart)
    }
    button(R.string.qn_reading_leave).performClick()
    button(R.string.qn_bold).assertIsDisplayed()
  }

  @Test fun readingKeepsPlaybackButCannotStartOrDeleteARecording() {
    open(transcript = true)
    button(R.string.qn_reading).performClick()
    button(R.string.qn_voice).performClick()
    row(R.string.qn_record).assertDoesNotExist()
    row(R.string.qn_transcribe_all).assertDoesNotExist()
    row(R.string.qn_voice_options).assertDoesNotExist()
    row(R.string.qn_listening_lead).assertExists()
    rule.onNodeWithText("Esempio").performScrollTo().performClick()
    rule.waitUntil(20_000) { rule.onAllNodesWithText("Luce verde", substring = true).fetchSemanticsNodes().isNotEmpty() }
    row(R.string.qn_transcript_edit).assertDoesNotExist()
    row(R.string.qn_voice_remove).assertDoesNotExist()
  }

  @Test fun fullScreenDoesNotScrollBackToACaretThatTheWriterLeftOffscreen() {
    open()
    val body = PageText("Riga\n".repeat(160))
    rule.runOnIdle { session.edit(session.state.value.page.copy(text = body, height = 9_000f)) }
    ready()
    action(R.string.qtools_keyboard)
    rule.runOnIdle { sheet().editor.setSelection(0) }
    rule.waitForIdle()
    rule.runOnIdle { sheet().restore(SheetPoint(540.0, 4141.0), 2.5) }
    button(R.string.qn_fullscreen).performClick()
    rule.runOnIdle {
      assertEquals(4141.0, sheet().visibleCenter().y, .01)
      assertEquals(0, sheet().editor.selectionStart)
    }
    button(R.string.qn_fullscreen_leave).performClick()
    rule.runOnIdle { assertEquals(4141.0, sheet().visibleCenter().y, .01) }
  }
}
