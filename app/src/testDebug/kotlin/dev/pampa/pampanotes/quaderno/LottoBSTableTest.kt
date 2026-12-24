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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.EditorDrafts
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import dev.pampa.pampanotes.quaderno.editor.TableEditSheet
import dev.pampa.pampanotes.quaderno.editor.writeTable
import dev.pampa.pampanotes.quaderno.output.PrintText
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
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

  private fun edit(drafts: EditorDrafts, table: () -> TextTable? = { fruit }) = rule.setContent {
    PampaTheme(EngineSettings()) {
      val host = rememberFluidGlassModalHostState()
      val backdrop = rememberGlassBackdrop()
      CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
        Box(Modifier.fillMaxSize()) {
          TableEditSheet(table(), {}, { _, _ -> null }, {}, drafts)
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
    fun first() = drafts.table!!.rows.map { it[0] }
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
    assertEquals(listOf("rossa", "mela"), drafts.table!!.rows.first())
    menu(text(R.string.qlottobs_column_actions, 1), R.string.qlottobs_column_after)
    assertEquals(listOf("rossa", "", "mela"), drafts.table!!.rows.first())
  }

  @Test fun whatDoesNotFitInACellIsSaid() {
    val drafts = EditorDrafts()
    edit(drafts)
    cell("mela").performScrollTo().performTextReplacement("a".repeat(TextTable.MAX_CELL_CHARS + 1))
    rule.waitForIdle()
    rule.onNodeWithText(text(R.string.qlottobs_cell_full)).assertExists()
    assertEquals("mela", drafts.table!!.rows[0][0])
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
    // The menus are still about the row where one was writing, and not about the last one.
    rule.onNodeWithContentDescription(text(R.string.qlottobs_row_actions, 2)).assertExists()
    rule.onNodeWithContentDescription(text(R.string.qlottobs_column_actions, 1)).assertExists()
    rule.onNodeWithText(text(R.string.qn_apply)).performClick(); settle()
    assertEquals("pesca", rule.runOnIdle { model.session!!.state.value.page.text.tables.single().rows[1][0] })
    cell("pesca").assertDoesNotExist()
    recreate(); settle()
    cell("pesca").assertDoesNotExist()
  }

  private fun session(note: NotebookDocument) = NotebookSession(note) { value, _ -> value.copy(revision = value.revision + 1) }
  private fun problem(page: NotePage, paginated: Boolean = true) = TextTableRenderer.problem(app, page, page.text.tables, paginated)
  private fun prints(page: NotePage) = runCatching { PrintText(app, page).forPrint(page, paginated = true) }.isSuccess
  private val title = TextStyle(bold = true, fontSize = 48f)

  /** What the page accepts is also what it prints, down to the last row, whatever the line it hangs from: and nothing else is refused. */
  @Test fun aTableIsAcceptedExactlyWhenThePageHoldsIt() {
    var refused = 0
    var accepted = 0
    for (style in listOf(null, title)) for (rows in 16..26) for (lines in 0..12) {
      // The lines of the last cell move the height a little at a time, between one row and the next.
      val table = TextTable(offset = 0, rows = List(rows) { listOf(if (it == 0) "a\n".repeat(lines) + "a" else "") })
      val words = PageText("\n", spans = listOfNotNull(style?.let { TextSpan(0, 1, it) }), tables = listOf(table))
      val page = NotePage(width = 1_080f, height = 1_528f, text = words)
      val fits = problem(page) == null
      if (fits) accepted++ else refused++
      assertEquals("$rows rows, $lines lines, ${style?.fontSize}", prints(page), fits)
    }
    assertTrue("$accepted accepted, $refused refused", accepted > 20 && refused > 20)
  }

  @Test fun toThePixelAlsoAfterOtherLines() {
    val table = TextTable(id = "t", offset = 0, rows = listOf(listOf("A", "due"), listOf("tre", "")))
    fun page(words: String, height: Int) = NotePage(width = 1_080f, height = height.toFloat(),
      text = PageText(words, spans = listOf(TextSpan(words.length - 2, words.length, title)), tables = listOf(table.copy(offset = words.length - 1))))
    // The least height on which it prints with only the line which it hangs from.
    val least = (200..600).first { prints(page("A\n", it)) }
    for (height in least - 12..least + 12) {
      assertEquals("$height", height >= least, problem(page("A\n", height)) == null)
      // With other lines above, that line can go to the next page: there it is the first one, and it needs the same room.
      assertEquals("$height after others", height >= least, problem(page("uno\ndue\nA\n", height)) == null)
    }
    // A table which is already there is not refused when it does not grow, not even on a page which never held it.
    val session = session(NotebookDocument(info = NoteInfo(title = "t"), paginated = true, pages = listOf(page("A\n", least - 4))))
    val ids = session.state.value.page.id to "t"
    assertNull(session.writeTable(app, ids, listOf(listOf("B", "due"), listOf("tre", "")), true))
    assertEquals("B", session.state.value.page.text.tables.single().rows[0][0])
    assertEquals(R.string.qn_table_too_tall, session.writeTable(app, ids, List(3) { listOf("B", "due") }, true))
  }

  @Test fun aSheetAsNarrowAsItsMarginsRefusesATableAndStaysOpen() {
    val table = TextTable(offset = 0, rows = listOf(listOf("", ""), listOf("", "")))
    val words = PageText("\n", tables = listOf(table))
    for (paginated in listOf(true, false)) {
      assertEquals(R.string.qlottobs_table_no_room, problem(NotePage(width = 128f, height = 1_528f, text = words), paginated))
      assertNull(problem(NotePage(width = 129f, height = 1_528f, text = words), paginated))
    }
    // One which is already there can still be corrected, or made shorter.
    val kept = session(NotebookDocument(pages = listOf(NotePage(width = 128f, height = 1_528f, text = words.copy(tables = listOf(table.copy(id = "t")))))))
    assertNull(kept.writeTable(app, kept.state.value.page.id to "t", listOf(listOf("B", "")), true))
    val said = mutableListOf<Int>()
    val narrow = paste(words, NotePage(width = 128f, height = 1_528f, text = PageText("solo")), said)
    assertEquals(PageText("solo"), narrow)
    assertEquals(listOf(R.string.qlottobs_table_no_room), said)
    assertEquals(1, paste(words, NotePage(width = 129f, height = 1_528f), said).tables.size)
  }

  /** Through the clipboard of the system, after the last word of [page]. */
  private fun paste(words: PageText, page: NotePage, said: MutableList<Int>, paginated: Boolean = true): PageText {
    copy(words)
    val to = NotebookSheet(app)
    to.wet.surfaceFactory = { _, _ -> null }
    to.bind(page, NotebookTools(), false, paginated)
    to.editor.tableTooTall = { said += it }
    to.editor.setSelection(to.editor.length())
    val before = to.editor.pageText
    assertTrue(to.editor.onTextContextMenuItem(android.R.id.paste))
    if (said.isNotEmpty() && to.editor.pageText == before) assertEquals(to.editor.length(), to.editor.selectionStart)
    return to.editor.pageText
  }

  private fun copy(words: PageText) {
    val from = NotebookTextView(app)
    from.bind(words, false)
    from.setSelection(0, from.length())
    assertTrue(from.onTextContextMenuItem(android.R.id.copy))
  }

  @Test fun aPasteIsTriedWithTheWordsWhichAreThere() {
    val table = TextTable(offset = 0, rows = listOf(listOf("uno", "due"), listOf("tre", "quattro")))
    val words = PageText("\n", tables = listOf(table))
    val least = (200..600).first { prints(NotePage(width = 1_080f, height = it.toFloat(), text = words)) }
    val large = PageText("A", spans = listOf(TextSpan(0, 1, TextStyle(fontSize = 144f))))
    val said = mutableListOf<Int>()
    fun page(height: Int) = NotePage(width = 1_080f, height = height.toFloat(), text = large)
    assertEquals(large, paste(words, page(least + 40), said))
    assertEquals(listOf(R.string.qn_table_too_tall), said)
    val held = paste(words, page(least + 200), said)
    assertEquals(1, held.tables.size)
    assertTrue(prints(page(least + 200).copy(text = held)))
    assertEquals(1, said.size)
    // The place is the one of the paste, also where the page has a break of two characters.
    val after = NotebookTextView(app)
    after.bind(PageText("\n"), false)
    after.setSelection(0)
    val offered = mutableListOf<Pair<Int, PageText>>()
    after.tableProblem = { next, tables -> offered += tables.single().offset to next; null }
    copy(PageText("A\r", spans = listOf(TextSpan(0, 1, TextStyle(fontSize = 144f)))))
    assertTrue(after.onTextContextMenuItem(android.R.id.paste))
    copy(words)
    assertTrue(after.onTextContextMenuItem(android.R.id.paste))
    val (offset, tried) = offered.single()
    assertEquals(after.pageText.tables.single().offset, offset)
    assertEquals(after.pageText.value, tried.value)
    assertEquals(after.pageText.spans, tried.spans)
    // The words can also come together with the table.
    val together = PageText("A\n", spans = large.spans, tables = listOf(table.copy(offset = 1)))
    assertTrue(paste(together, page(least + 40).copy(text = PageText()), said).tables.isEmpty())
    assertEquals(2, said.size)
  }

  @Test fun aTableWhichNoSheetCanShowIsRefusedAlsoWithoutPages() {
    val endless = TextTable(id = "t", offset = 0, rows = List(TextTable.MAX_ROWS) { listOf("W".repeat(1_000)) + List(TextTable.MAX_COLS - 1) { "" } })
    val page = NotePage(width = 1_080f, text = PageText("\n", tables = listOf(endless)))
    assertEquals(R.string.qlottobs_table_too_long, problem(page, paginated = false))
    val session = session(NotebookDocument(info = NoteInfo(title = "t"), pages = listOf(page.copy(text = PageText("\n",
      tables = listOf(endless.copy(rows = endless.rows.take(2))))))))
    val ids = session.state.value.page.id to "t"
    assertEquals(R.string.qlottobs_table_too_long, session.writeTable(app, ids, endless.rows, true))
    // One of an earlier note can be made shorter a little at a time.
    val old = session(NotebookDocument(info = NoteInfo(title = "t"), pages = listOf(page)))
    assertNull(old.writeTable(app, old.state.value.page.id to "t", endless.rows.drop(1), true))
  }

  @Test fun theDraftFollowsItsTableAlongThePage() {
    val drafts = EditorDrafts()
    var live by mutableStateOf(fruit)
    edit(drafts) { live }
    cell("pera").performScrollTo().performTextReplacement("pesca")
    // A photo which was being read arrives above: the table is one place further on.
    rule.runOnIdle { live = fruit.copy(offset = 1) }
    rule.waitForIdle()
    cell("pesca").assertExists()
    assertEquals("pesca", drafts.table!!.rows[1][0])
    rule.onNodeWithText(text(R.string.qlottobs_table_changed)).assertDoesNotExist()
    // The cells of the note change too: the draft stays, and it is said.
    rule.runOnIdle { live = fruit.copy(offset = 1, rows = fruit.rows.dropLast(1)) }
    rule.waitForIdle()
    cell("pesca").assertExists()
    rule.onNodeWithText(text(R.string.qlottobs_table_changed)).assertExists()
    rule.runOnIdle { live = fruit }
    rule.waitForIdle()
    rule.onNodeWithText(text(R.string.qlottobs_table_changed)).assertDoesNotExist()
    // Written back as it was while the note is another one, it still takes the place of what is there.
    rule.runOnIdle { live = fruit.copy(rows = fruit.rows.dropLast(1)) }
    rule.waitForIdle()
    cell("pesca").performTextReplacement("pera")
    rule.waitForIdle()
    cell("uva").assertExists()
    rule.onNodeWithText(text(R.string.qlottobs_table_changed)).assertExists()
    // Also when the sheet is made again, as after a rotation.
    rule.runOnIdle { drafts.table!!.follow(live) }
    rule.waitForIdle()
    cell("uva").assertExists()
    rule.runOnIdle { live = fruit }
    rule.waitForIdle()
    // Nobody touched the cells of this one: it shows what the note has, and the menus stay on a cell which is there.
    rule.runOnIdle { live = fruit.copy(rows = listOf(listOf("fico"))) }
    rule.waitForIdle()
    cell("fico").assertExists()
    cell("pera").assertDoesNotExist()
    assertEquals(listOf(listOf("fico")), drafts.table?.rows)
    rule.onNodeWithText(text(R.string.qlottobs_table_changed)).assertDoesNotExist()
    rule.onNodeWithText(text(R.string.qn6_table_add_row)).performScrollTo().performClick()
    rule.waitForIdle()
    rule.onNodeWithContentDescription(text(R.string.qlottobs_row_actions, 1)).assertExists()
  }

  @Test fun whatWasLetGoDoesNotComeBack() {
    val drafts = EditorDrafts()
    var live by mutableStateOf<TextTable?>(fruit)
    edit(drafts) { live }
    cell("pera").performScrollTo().performTextReplacement("segreta")
    rule.waitForIdle()
    // The note is covered: the sheet is still going away, and somebody touches another cell.
    rule.runOnIdle { drafts.clear(); live = null }
    if (rule.onAllNodes(hasSetTextAction() and hasText("mela")).fetchSemanticsNodes().isNotEmpty()) cell("mela").performClick()
    rule.waitForIdle()
    assertNull(drafts.table)
    // The same table opened again is the one of the note.
    rule.runOnIdle { live = fruit }
    rule.waitForIdle()
    cell("pera").assertExists()
    cell("segreta").assertDoesNotExist()
  }

  @Test fun aTableWhichChangedSinceItWasSeenIsNotWrittenOver() {
    val page = NotePage(text = PageText("\n", tables = listOf(fruit)))
    val session = session(NotebookDocument(pages = listOf(page)))
    val ids = page.id to "t"
    val seen = session.state.value.page.text.tables.single()
    assertNull(session.writeTable(app, ids, listOf(listOf("fico")), false, seen))
    assertEquals(R.string.qlottobs_table_changed, session.writeTable(app, ids, listOf(listOf("pesca")), false, seen))
    assertEquals("fico", session.state.value.page.text.tables.single().rows[0][0])
    assertNull(session.writeTable(app, ids, listOf(listOf("pesca")), false, session.state.value.page.text.tables.single()))
  }

  @Test fun afterARowMovedNoLetterGoesInTheOneWhichTookItsPlace() {
    val drafts = EditorDrafts()
    edit(drafts)
    cell("pera").performScrollTo().performClick()
    rule.waitForIdle()
    menu(text(R.string.qlottobs_row_actions, 2), R.string.qlottobs_row_up)
    // The menu took the hands away from the cell: the next letter waits for another touch.
    rule.onAllNodes(isFocused() and hasSetTextAction()).assertCountEquals(0)
    assertEquals(0 to 0, drafts.table?.cell)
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

  @Test fun talkBackReachesEveryTableAndSaysWholeCharacters() {
    val most = TextTable.MAX_TABLES_PER_PAGE
    val many = sheet(words = PageText("\n".repeat(most), tables = List(most) { TextTable("t$it", it, listOf(listOf("a".repeat(39) + "😊"))) }))
    val asked = mutableListOf<String>()
    many.onEditTable = { _, id -> asked += id }
    val actions = AccessibilityNodeInfo.obtain().also(many::onInitializeAccessibilityNodeInfo).actionList
      .filter { "a".repeat(39) in it.label?.toString().orEmpty() }
    assertEquals(most, actions.map { it.id }.distinct().size)
    assertTrue(actions.none { action -> action.label.any { it.isSurrogate() } })
    assertTrue(many.performAccessibilityAction(actions[20].id, null))
    assertTrue(many.performAccessibilityAction(actions.last().id, null))
    assertEquals(listOf("t20", "t${most - 1}"), asked)
  }

  @Test fun aTitleErasedOnAPageIsNotWrittenOnTheNextOne() {
    fun write(leave: Boolean): PageText {
      val sheet = NotebookSheet(app)
      sheet.wet.surfaceFactory = { _, _ -> null }
      val tools = NotebookTools(selected = EditorTool.TEXT)
      sheet.bind(listOf(NotePage(id = "a", text = PageText("Ottica", spans = listOf(TextSpan(0, 6, title)))), NotePage(id = "b")), 0, tools, false, true)
      sheet.editor.setSelection(6)
      sheet.editor.editableText.delete(0, 6)
      ShadowLooper.idleMainLooper()
      assertEquals(PageText(), sheet.editor.pageText)
      sheet.bind(listOf(NotePage(id = "a"), NotePage(id = "b")), if (leave) 1 else 0, tools, false, true)
      sheet.editor.editableText.insert(0, "luce")
      ShadowLooper.idleMainLooper()
      return sheet.editor.pageText
    }
    assertEquals(PageText("luce", spans = listOf(TextSpan(0, 4, title))), write(leave = false))
    assertEquals(PageText("luce"), write(leave = true))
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
