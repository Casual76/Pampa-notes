package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.EditorDrafts
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import dev.pampa.pampanotes.quaderno.editor.TableEditSheet
import dev.pampa.pampanotes.quaderno.text.TextTableRenderer
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto BS · A table is changed where it is needed, survives a rotation, is on its page whole, and TalkBack can open it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class LottoBSTableTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val desk by lazy { SideBySide(rule, app, { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) }) }
  private fun text(id: Int, vararg values: Any) = app.getString(id, *values)

  private val fruit = TextTable(id = "t", offset = 0, headerRow = false,
    rows = listOf(listOf("mela", "rossa"), listOf("pera", "gialla"), listOf("uva", "nera")))

  private fun edit(drafts: EditorDrafts, table: TextTable = fruit) = rule.setContent {
    PampaTheme(EngineSettings()) {
      val host = rememberFluidGlassModalHostState()
      val backdrop = rememberGlassBackdrop()
      CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
        Box(Modifier.fillMaxSize()) {
          TableEditSheet(table, {}, { _, _ -> null }, {}, drafts)
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }
  }
  private fun cell(words: String) = rule.onNode(hasSetTextAction() and hasText(words))
  private fun menu(button: String, action: Int) {
    rule.onNodeWithContentDescription(button).performScrollTo().performClick()
    rule.waitForIdle()
    rule.onNodeWithText(text(action)).performClick()
    rule.waitForIdle()
  }

  @Test fun rowsAndColumnsAreAddedMovedAndTakenAwayAroundTheCell() {
    val drafts = EditorDrafts()
    edit(drafts)
    fun first() = drafts.tableRows!!.map { it[0] }
    cell("pera").performScrollTo().performClick()
    rule.waitForIdle()
    menu(text(R.string.qlottobs_row_actions, 2), R.string.qlottobs_row_above)
    assertEquals(listOf("mela", "", "pera", "uva"), first())
    cell("uva").performScrollTo().performClick()
    rule.waitForIdle()
    menu(text(R.string.qlottobs_row_actions, 4), R.string.qlottobs_row_up)
    assertEquals(listOf("mela", "", "uva", "pera"), first())
    menu(text(R.string.qlottobs_row_actions, 3), R.string.qlottobs_row_remove)
    assertEquals(listOf("mela", "", "pera"), first())
    cell("rossa").performScrollTo().performClick()
    rule.waitForIdle()
    menu(text(R.string.qlottobs_column_actions, 2), R.string.qlottobs_column_back)
    assertEquals(listOf("rossa", "mela"), drafts.tableRows!!.first())
    menu(text(R.string.qlottobs_column_actions, 1), R.string.qlottobs_column_after)
    assertEquals(listOf("rossa", "", "mela"), drafts.tableRows!!.first())
  }

  @Test fun whatDoesNotFitInACellIsSaid() {
    val drafts = EditorDrafts()
    edit(drafts)
    cell("mela").performScrollTo().performTextReplacement("a".repeat(TextTable.MAX_CELL_CHARS + 1))
    rule.waitForIdle()
    rule.onNodeWithText(text(R.string.qlottobs_cell_full)).assertExists()
    assertEquals("mela", drafts.tableRows!![0][0])
    cell("mela").performTextReplacement("melagrana")
    rule.waitForIdle()
    rule.onNodeWithText(text(R.string.qlottobs_cell_full)).assertDoesNotExist()
  }

  @Test fun theTableUnderTheHandsComesBackAfterARotation() = desk.run {
    openBoth(); tapPane(R.string.qlotto6_split_close)
    val page = rule.runOnIdle { model.session!!.state.value.page }
    val text = page.text.value + "\n"
    rule.runOnIdle {
      model.session!!.editFrom(page, page.copy(text = PageText(text, tables = listOf(fruit.copy(offset = text.length - 1)))))
      Unit
    }
    settle()
    rule.runOnIdle { editor().onEditTable(page.id, "t") }; settle()
    cell("pera").performScrollTo().performTextReplacement("pesca"); settle()
    recreate(); settle()
    cell("pesca").assertExists()
    rule.onNodeWithText(text(R.string.qn_apply)).performClick(); settle()
    assertEquals("pesca", rule.runOnIdle { model.session!!.state.value.page.text.tables.single().rows[1][0] })
    cell("pesca").assertDoesNotExist()
    recreate(); settle()
    cell("pesca").assertDoesNotExist()
  }

  /** What the page accepts is also what it shows and prints, down to the last row: whatever the line it hangs from. */
  @Test fun aTableIsOnlyAcceptedWithTheLineItHangsFrom() {
    val sheet = NotebookSheet(app)
    var overflow: Int? = null
    sheet.onOverflow = { overflow = it }
    fun fits(rows: Int, lines: Int, style: TextStyle?): Boolean {
      // The lines of the last cell move the height a little at a time, between one row and the next.
      val table = TextTable(offset = 0, rows = List(rows) { listOf(if (it == 0) "a\n".repeat(lines) + "a" else "") })
      val words = PageText("\n", spans = listOfNotNull(style?.let { TextSpan(0, 1, it) }), tables = listOf(table))
      val page = NotePage(width = 1_080f, height = 1_528f, text = words)
      val accepted = TextTableRenderer.fits(app, page, table)
      if (accepted) {
        sheet.bind(listOf(page), 0, NotebookTools(), dark = false, paginated = true)
        sheet.measure(MeasureSpec.makeMeasureSpec(1_080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1_600, MeasureSpec.EXACTLY))
        sheet.layout(0, 0, 1_080, 1_600)
        ShadowLooper.idleMainLooper()
        assertNull("$rows rows, $lines lines, ${style?.fontSize}", overflow)
      }
      return accepted
    }
    val body = (1..32).flatMap { rows -> (0..3).map { lines -> Triple(rows, lines, fits(rows, lines, null)) } }
    val title = (1..32).flatMap { rows -> (0..3).map { lines -> Triple(rows, lines, fits(rows, lines, TextStyle(bold = true, fontSize = 48f))) } }
    assertTrue("many still enter: ${body.count { it.third }}", body.count { it.third } > 80)
    assertTrue("a title takes more room", title.count { it.third } < body.count { it.third })
  }

  private fun sheet(readingOnly: Boolean = false, tool: EditorTool = EditorTool.PEN, words: PageText) = NotebookSheet(app).apply {
    this.readingOnly = readingOnly
    bind(listOf(NotePage(text = words)), 0, NotebookTools(selected = tool), dark = false, paginated = false)
    measure(MeasureSpec.makeMeasureSpec(1_080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    layout(0, 0, 1_080, 780)
  }

  @Test fun talkBackOpensATableAndHearsItInReading() {
    val words = PageText("Frutta\n", tables = listOf(fruit.copy(offset = 6)))
    val asked = mutableListOf<String>()
    val writing = sheet(words = words)
    writing.onEditTable = { _, id -> asked += id }
    fun tables(sheet: NotebookSheet) = AccessibilityNodeInfo.obtain().also(sheet::onInitializeAccessibilityNodeInfo).actionList
      .filter { "mela, rossa" in it.label?.toString().orEmpty() }
    val open = tables(writing).single()
    assertEquals(text(R.string.qlottobs_open_table, 1, 3, 2, "mela, rossa"), open.label.toString())
    assertTrue(writing.performAccessibilityAction(open.id, null))
    assertEquals(listOf("t"), asked)

    val reading = sheet(readingOnly = true, words = words)
    reading.onEditTable = { _, id -> asked += id }
    val read = tables(reading).single()
    assertEquals(text(R.string.qlottobs_read_table, 1, 3, 2, "mela, rossa"), read.label.toString())
    assertTrue(reading.performAccessibilityAction(read.id, null))
    assertEquals("a note which is read does not open for writing", listOf("t"), asked)
    assertTrue(tables(sheet(words = PageText("Frutta"))).isEmpty())
  }

  @Test fun aFingerScrollsTheTextAndAMouseLeavesItToTheSelection() {
    fun drag(tool: Int): Double {
      val sheet = sheet(tool = EditorTool.TEXT, words = PageText("La luce va dritta e poi torna. ".repeat(200)))
      rule.runOnUiThread { rule.activity.setContentView(sheet) }
      rule.waitForIdle()
      fun send(action: Int, x: Float, y: Float, at: Long) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f })
        val mouse = tool == MotionEvent.TOOL_TYPE_MOUSE
        val event = MotionEvent.obtain(1_000, at, action, 1, props, coords, 0, if (mouse) MotionEvent.BUTTON_PRIMARY else 0, 1f, 1f, 0, 0,
          if (mouse) InputDevice.SOURCE_MOUSE else InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
      }
      val before = rule.runOnIdle { sheet.transform!!.origin.y }
      rule.runOnUiThread {
        send(MotionEvent.ACTION_DOWN, 300f, 500f, 1_000)
        for (step in 1..6) send(MotionEvent.ACTION_MOVE, 300f + step * 30f, 500f - step * 40f, 1_000L + step * 16)
        send(MotionEvent.ACTION_UP, 480f, 260f, 1_120)
      }
      return rule.runOnIdle { sheet.transform!!.origin.y } - before
    }
    // The selection itself is of Android, and needs a real mouse: here it is enough that the sheet does not take it away.
    val finger = drag(MotionEvent.TOOL_TYPE_FINGER)
    assertTrue("$finger", finger < -100)
    assertEquals(0.0, drag(MotionEvent.TOOL_TYPE_MOUSE), .01)
  }
}
