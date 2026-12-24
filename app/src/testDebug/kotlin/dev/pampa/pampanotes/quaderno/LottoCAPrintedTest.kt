package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageText
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.capture.FakePcm
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.capture.notebookRecorder
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.PRINTED_ALPHA
import dev.pampa.pampanotes.quaderno.editor.PRINTED_HIGHLIGHTS
import dev.pampa.pampanotes.quaderno.editor.PrintedWords
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto CA · The words of a handout, chosen where they are printed. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoCAPrintedTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store by lazy { NotebookStore(directory) }
  private lateinit var model: QuadernoViewModel
  private val handout = Handout()

  @Before fun receivers() {
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  @After fun clean() {
    directory.deleteRecursively()
    app.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE).edit().clear().commit()
  }

  /** Two columns would not fit in the head of who reads the test: a title, a paragraph with a word divided, a word on the margin. */
  private class Handout : NotebookPdf, FluidPageText {
    val lines = listOf("La Rivoluzione", "Comincia nel 1789 con la presa della Bastiglia e la fine della monar\u0002", "chia assoluta.", "ace", "rosso\uD835\uDC65")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f }
    private fun top(line: Int) = 90f + line * 24f
    val layout = run {
      val text = StringBuilder()
      val boxes = ArrayList<Float>()
      lines.forEachIndexed { line, value ->
        var x = 60f
        for (i in value.indices) {
          val bounds = Rect().also { paint.getTextBounds(value, i, i + 1, it) }
          val advance = paint.measureText(value, i, i + 1).coerceAtLeast(3f)
          text.append(value[i])
          // As the PDF gives them: every letter with its own height.
          val high = if (bounds.isEmpty) -4f else bounds.top.toFloat()
          boxes += listOf(x / WIDTH, (top(line) + high) / HEIGHT, (x + advance) / WIDTH, (top(line) + bounds.bottom.coerceAtLeast(0)) / HEIGHT)
          x += advance
        }
        if (line < lines.lastIndex) { text.append("\r\n"); repeat(8) { boxes += 0f } }
      }
      FluidPageTextLayout(text.toString(), boxes.toFloatArray())
    }
    var gate: CompletableDeferred<Unit>? = null
    var scanned = false
    var reads = 0
    override val count = 2
    override val locked = false
    override suspend fun size(index: Int) = IntSize(WIDTH.toInt(), HEIGHT.toInt())
    override suspend fun render(index: Int, target: IntSize): ImageBitmap = Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).also {
      it.eraseColor(Color.WHITE)
      val canvas = Canvas(it)
      canvas.scale(target.width / WIDTH, target.height / HEIGHT)
      lines.forEachIndexed { line, value -> canvas.drawText(value.replace('\u0002', '-'), 60f, top(line), paint) }
    }.asImageBitmap()
    override suspend fun pageText(index: Int): FluidPageTextLayout {
      reads++
      gate?.await()
      return if (scanned) FluidPageTextLayout.Empty else layout
    }
    override fun close() = Unit
    companion object { const val WIDTH = 620f; const val HEIGHT = 876f }
  }

  private fun text(id: Int) = app.getString(id)
  private fun button(label: Int) = rule.onNodeWithContentDescription(text(label))
  private fun ready() {
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
  }
  private val page get() = model.session!!.state.value.page
  private fun open(pages: Int = 1, locked: Boolean = false, strokes: List<PenStroke> = emptyList(), prepare: () -> Unit = {}) {
    val file = File(app.cacheDir, "dispensa.pdf").apply { writeText("%PDF-1.6\n%%EOF") }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "application/pdf")
    val note = NotebookDocument(info = NoteInfo(id = "a", title = "Dispensa", locked = locked), paginated = true,
      pages = List(pages) { NotePage(id = "p$it", width = 1080f, height = 1526f, pdf = PdfBackground(asset, it), strokes = if (it == 0) strokes else emptyList()) })
    store.save(note, mapOf(asset.sha256 to file))
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle(), openPdf = { _, _ -> handout }); prepare() }
    rule.setContent { QuadernoApp(model) }
    ready()
    rule.runOnIdle { model.open("a", NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }) }
    ready()
    assertNull(model.message)
    handout.reads = 0
  }
  private fun shot(name: String) {
    val folder = System.getenv("QUADERNO_SHOTS") ?: return
    File(folder).mkdirs()
    rule.runOnUiThread {
      val view = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView
      val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
      view.draw(Canvas(image))
      File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
  }
  /** On the side when there are two. */
  private var beside = false
  private fun sheet(): NotebookSheet {
    val all = mutableListOf<NotebookSheet>()
    fun find(view: View) {
      if (view is NotebookSheet) all += view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))
    }
    find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView)
    return if (beside) all.single { it.readingOnly } else all.first { !it.readingOnly || all.size == 1 }
  }

  /** The middle of a word of the handout, on the page of the note. */
  private fun at(word: String): Pair<Float, Float> {
    val index = handout.layout.text.indexOf(word).also { assertTrue(it >= 0) } + word.length / 2
    val box = checkNotNull(handout.layout.box(index))
    return box.center.x * 1080f to box.center.y * 1526f
  }

  private var now = 10_000L
  private var start = 0L
  private fun send(action: Int, point: Pair<Float, Float>, tool: Int = MotionEvent.TOOL_TYPE_FINGER, dy: Float = 0f) {
    rule.runOnUiThread {
      val sheet = sheet()
      val screen = checkNotNull(sheet.transform).toScreen(SheetPoint(point.first.toDouble(), point.second.toDouble()))
      if (action == MotionEvent.ACTION_DOWN) start = now
      val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
      val coords = arrayOf(MotionEvent.PointerCoords().apply { x = screen.x.toFloat(); y = screen.y.toFloat() + dy; pressure = 1f; size = .05f })
      val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
      val event = MotionEvent.obtain(start, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, source, 0)
      try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
      now += 16
    }
    rule.waitForIdle()
  }
  private fun hover() = rule.runOnUiThread {
    val props = arrayOf(MotionEvent.PointerProperties().apply { id = 3; toolType = MotionEvent.TOOL_TYPE_STYLUS })
    val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 400f; y = 400f })
    val near = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_ENTER, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
    try { sheet().dispatchGenericMotionEvent(near) } finally { near.recycle() }
    now += 16
  }
  private fun hold() {
    val time = ViewConfiguration.getLongPressTimeout() + 50L
    ShadowLooper.idleMainLooper(time, TimeUnit.MILLISECONDS)
    now += time
    rule.waitForIdle()
  }
  private val active get() = rule.runOnUiThread { sheet().printed.active }
  private val chosen get() = rule.runOnUiThread { sheet().printed.chosen?.text }
  private fun press(word: String, tool: Int = MotionEvent.TOOL_TYPE_FINGER) {
    val before = rule.runOnUiThread { sheet().printed.chosen }
    send(MotionEvent.ACTION_DOWN, at(word), tool)
    hold()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); active && (before == null || rule.runOnUiThread { sheet().printed.chosen } !== before) }
  }
  private fun choose(word: String, tool: Int = MotionEvent.TOOL_TYPE_FINGER) {
    press(word, tool)
    send(MotionEvent.ACTION_UP, at(word), tool)
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
  }
  private fun tap(point: Pair<Float, Float>, tool: Int = MotionEvent.TOOL_TYPE_FINGER) {
    send(MotionEvent.ACTION_DOWN, point, tool)
    send(MotionEvent.ACTION_UP, point, tool)
    ShadowLooper.idleMainLooper(ViewConfiguration.getDoubleTapTimeout() + 50L, TimeUnit.MILLISECONDS)
    now += 1_000
    rule.waitForIdle()
  }

  @Test fun aWordIsTakenHighlightedAndGivenBack() {
    open()
    choose("Bastiglia")
    assertEquals("Bastiglia", chosen)
    assertTrue("nothing has been written yet", page.strokes.isEmpty())
    shot("parola")
    button(R.string.qlottoca_highlight).performClick()
    rule.waitForIdle()
    val drawn = page.strokes.single()
    assertEquals(Brush.HIGHLIGHTER, drawn.brush)
    assertEquals(PRINTED_HIGHLIGHTS.first().first and 0xffffff or PRINTED_ALPHA, drawn.color)
    val box = at("Bastiglia")
    assertEquals(box.second, drawn.points.y(0), 6f)
    assertTrue(drawn.points.x(0) < box.first && drawn.points.x(1) > box.first)
    assertFalse("the words are let go, to see the colour", active)
    shot("evidenziata")
    // The same button takes it away, in one step.
    choose("Bastiglia")
    button(R.string.qlottoca_unhighlight).performClick()
    rule.waitForIdle()
    assertTrue(page.strokes.isEmpty())
    rule.runOnIdle { model.session!!.undo() }
    assertEquals(listOf(drawn), page.strokes)
    assertEquals("the page is read once", 1, handout.reads)
  }

  @Test fun theFingerGoesOnAndTakesTheWordsAfter() {
    open()
    press("presa")
    assertNull("the capsule waits for the lift", chosen)
    send(MotionEvent.ACTION_MOVE, at("della B"))
    send(MotionEvent.ACTION_MOVE, at("Bastiglia"))
    send(MotionEvent.ACTION_UP, at("Bastiglia"))
    assertEquals("presa della Bastiglia", chosen)
    choose("fine")
    assertEquals("another word takes its place", "fine", chosen)
    press("fine")
    send(MotionEvent.ACTION_MOVE, at("1789"))
    send(MotionEvent.ACTION_UP, at("1789"))
    assertEquals("backwards too", "1789 con la presa della Bastiglia e la fine", chosen)
  }

  @Test fun theEndsCarryTheChoiceAndPassOneAnother() {
    open()
    choose("Bastiglia")
    fun edge(range: IntRange, start: Boolean): Pair<Float, Float> {
      val line = PrintedWords(page.pdf!!, handout.layout).lines(range).let { if (start) it.first() else it.last() }.area
      return (if (start) line.left else line.right) * 1080f to line.bottom * 1526f
    }
    fun range(words: String) = handout.layout.text.indexOf(words).let { it until it + words.length }
    // The drop hangs below the line: the finger takes it from there, and the words it passes over stay in sight.
    fun carry(from: Pair<Float, Float>, to: String) {
      val target = at(to)
      send(MotionEvent.ACTION_DOWN, from, dy = 10f)
      send(MotionEvent.ACTION_MOVE, target, dy = 14f)
      send(MotionEvent.ACTION_UP, target, dy = 14f)
    }
    val zoom = rule.runOnUiThread { sheet().transform!!.origin }
    carry(edge(range("Bastiglia"), start = false), "della monar")
    val longer = chosen!!
    assertTrue(longer, longer.startsWith("Bastiglia e la fine d"))
    assertEquals("the sheet stays where it is", zoom, rule.runOnUiThread { sheet().transform!!.origin })
    val last = rule.runOnUiThread { sheet().printed.chosen!!.range }
    carry(edge(last, start = false), "1789")
    assertTrue("past the beginning, it is the beginning", chosen!!.endsWith("con la presa della B"))
    assertTrue(page.strokes.isEmpty())
  }

  @Test fun aWordDividedBetweenTwoLinesIsOne() {
    open()
    choose("chia")
    assertEquals("monarchia", chosen)
    button(R.string.qlottoca_highlight).performClick()
    rule.waitForIdle()
    assertEquals("a stroke for each line", 2, page.strokes.size)
    choose("monar")
    assertEquals("monarchia", chosen)
    button(R.string.qlottoca_unhighlight).performClick()
    rule.waitForIdle()
    assertTrue(page.strokes.isEmpty())
  }

  @Test fun aDividedWordIsOneWhateverTheSignAndFromEveryLetter() {
    fun words(text: String) = PrintedWords(PdfBackground(Asset("a".repeat(64), 1, "application/pdf"), 0), FluidPageTextLayout(text, FloatArray(text.length * 4)))
    for (text in listOf("la defini-\r\nzione di", "la defini\u0002\r\nzione di", "la defini\u0002zione di", "la defini\u00AD\nzione di")) {
      val all = words(text)
      val whole = 3..text.indexOf(" di") - 1
      for (i in whole) if (!text[i].isWhitespace()) assertEquals("$text at $i", whole, all.word(i))
      assertEquals("definizione", all.copy(whole))
      assertEquals("la", all.copy(all.word(0)))
    }
    val accent = "caffe\u0300\u0002\r\nlatte"
    assertEquals("caffe\u0300latte", words(accent).let { it.copy(it.word(0)) })
    assertEquals("caffe\u0300latte", words(accent).let { it.copy(it.word(accent.lastIndex)) })
    // An empty line ends what is written before it.
    assertEquals("fine", words("fine-\n\nparte").let { it.copy(it.word(0)) })
    assertEquals("definizione", words("defini- \r\nzione").let { it.copy(it.word(0)) })
    assertEquals("the sign can have a space after it", "definizione", words("defini\u0002 zione").let { it.copy(it.word(0)) })
    // What follows a picture says how to draw it, and is not its accent.
    assertEquals("sole", words("\u2600\uFE0Fsole").let { it.copy(it.word(4)) })
    // Three lines, and a sign which divides nothing.
    val long = words("pre\u0002\r\ncipite\u0002\r\nvolissimevolmente anglo-\r\nAmericana 12-\r\n14 -")
    assertEquals("precipitevolissimevolmente", long.copy(long.word(8)))
    assertEquals("anglo", long.copy(long.word(long.text.indexOf("anglo"))))
    assertEquals("Americana", long.copy(long.word(long.text.indexOf("Americana"))))
    assertEquals("12", long.copy(long.word(long.text.indexOf("12"))))
    assertEquals("-", long.copy(long.word(long.text.lastIndex)))
  }

  @Test fun aCommaDoesNotBreakTheLineAndArabicIsALineToo() {
    val asset = PdfBackground(Asset("a".repeat(64), 1, "application/pdf"), 0)
    /** Each letter: from where, how high above the line, how far below it. */
    fun words(text: String, vararg boxes: FloatArray?) = PrintedWords(asset, FluidPageTextLayout(text, FloatArray(text.length * 4).also { all ->
      boxes.forEachIndexed { i, box -> box?.copyInto(all, i * 4) }
    }))
    fun box(x: Int, up: Int, down: Int, line: Int = 0) = floatArrayOf(.1f + x * .01f, .1f + line * .02f - up * .001f, .11f + x * .01f, .1f + line * .02f + down * .001f)
    // «ace, a_l», and «no» on the next line: every sign with its own height, as PDFium gives them.
    val low = words("ace, a_l\r\nno", box(0, 8, 0), box(1, 8, 0), box(2, 8, 0), box(3, 1, 3), box(4, 0, 0), box(5, 8, 0), box(6, -2, 3), box(7, 12, 0),
      null, null, box(0, 8, 0, line = 1), box(1, 8, 0, line = 1))
    val lines = low.lines(0..11).map { it.area }
    assertEquals(2, lines.size)
    assertEquals(.1f, lines[0].left, .001f)
    assertEquals(.18f, lines[0].right, .001f)
    assertEquals("as tall over «ace» as over «l»", lines[0].top, low.lines(0..2).single().area.top, 0f)
    assertTrue(lines[0].bottom < lines[1].top)
    // A line of two letters under one of two: they are near, and are two lines.
    assertEquals(2, words("a\r\nb", box(0, 8, 0), null, null, box(0, 12, 0, line = 1)).lines(0..3).size)
    // From the right to the left.
    val arabic = words("\u0645\u0631\u062D\u0628\u0627", box(4, 8, 3), box(3, 6, 4), box(2, 8, 4), box(1, 8, 3), box(0, 12, 0)).lines(0..4)
    assertEquals(1, arabic.size)
    assertTrue("its first letter is at the right", arabic[0].fromRight && !low.lines(0..2).single().fromRight)
    assertEquals(.1f, arabic[0].area.left, .001f)
    assertEquals(.15f, arabic[0].area.right, .001f)
    // Two columns at the same height: the white between them is of nobody.
    for (end in listOf("\r\n", "\n", "\r")) {
      val gap = arrayOfNulls<FloatArray>(end.length)
      val columns = words("si" + end + "no", box(0, 8, 0), box(1, 8, 0), *gap, box(4, 8, 0), box(5, 8, 0)).lines(0..3 + end.length).map { it.area }
      assertEquals(listOf(.1f to .12f, .14f to .16f), columns.map { Math.round(it.left * 100) / 100f to Math.round(it.right * 100) / 100f })
    }
    // A word in Arabic in the middle of a line which is not: its drops are its own.
    val mixed = words("a \u0628\u0627 b", box(0, 8, 0), box(1, 0, 0), box(3, 8, 0), box(2, 8, 0), box(4, 0, 0), box(5, 8, 0))
    assertTrue(mixed.lines(2..3).single().fromRight)
    assertFalse(mixed.lines(0..5).single().fromRight)
    // On a tall page the fractions are not alike: a gap of three letters across is not three letters high.
    fun pair(aspect: Float) = PrintedWords(asset, FluidPageTextLayout("ab", floatArrayOf(.1f, .1f, .11f, .11f) + floatArrayOf(.15f, .1f, .16f, .11f)), aspect).lines(0..1).size
    assertEquals(1, pair(.7f))
    assertEquals(2, pair(1.4f))
  }

  @Test fun aLetterOfTwoUnitsIsNeverCutInHalf() {
    val words = PrintedWords(PdfBackground(Asset("a".repeat(64), 1, "application/pdf"), 0), handout.layout)
    val x = handout.layout.text.indexOf('\uD835')
    assertEquals(x..x + 1, words.word(x))
    assertEquals(x..x + 1, words.word(x + 1))
    val accent = "caffe\u0300 nero"
    val apart = PrintedWords(words.source, FluidPageTextLayout(accent, FloatArray(accent.length * 4)))
    assertEquals("the accent goes with its letter", "caffe\u0300", apart.copy(apart.between(0, 4)))
    assertEquals("e\u0300 nero", apart.copy(apart.between(5, accent.lastIndex)))
    for (i in 0..5) assertEquals(0..5, apart.word(i))
    val inside = "l'e\u0301cole"
    assertEquals(0..inside.lastIndex, PrintedWords(words.source, FluidPageTextLayout(inside, FloatArray(inside.length * 4))).word(5))
    assertEquals(0..x + 1, words.between(x, 0))
    val low = words.lines(words.word(handout.layout.text.indexOf("ace"))).single().area
    val tall = words.lines(handout.layout.text.indexOf("con la").let { it..it + 2 }).single().area
    assertTrue("a line is as tall over «con» as over all of it", tall.height > low.height * 1.2f)
    assertNull("the margin is not a word", words.wordAt(.01f, .5f, .02f, .01f))
  }

  @Test fun copyingGivesTheSentenceAndLetsItGo() {
    open()
    choose("1789")
    button(R.string.qlottoca_all).performClick()
    rule.waitForIdle()
    button(R.string.qlottoca_all).assertIsNotEnabled()
    shot("tutta")
    button(R.string.qlottoca_copy).performClick()
    rule.waitForIdle()
    assertTrue(clip, clip.startsWith("La Rivoluzione\nComincia nel 1789 con la presa della Bastiglia e la fine della monarchia assoluta."))
    assertFalse(active)
  }

  private val clip get() = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()

  @Test fun aHandoutOnTheSideGivesItsWordsToTheNote() {
    open()
    store.save(NotebookDocument(info = NoteInfo(id = "b", title = "Appunti")))
    rule.runOnIdle { model.close() }
    ready()
    rule.runOnIdle { model.open("b") }
    ready()
    assertEquals("b", model.session?.noteId)
    rule.runOnIdle { model.openReference("a") }
    ready()
    assertEquals("a", model.referenceDoc?.info?.id)
    beside = true
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); runCatching { rule.runOnUiThread { sheet().transform } }.getOrNull() != null }
    choose("Bastiglia")
    assertEquals("Bastiglia", chosen)
    shot("affiancata")
    button(R.string.qlottoca_highlight).assertDoesNotExist()
    button(R.string.qlottoca_copy).performClick()
    rule.waitForIdle()
    assertEquals("Bastiglia", clip)
    assertFalse(active)
    // The keys arrive where one writes, and Back closes one thing at a time.
    choose("fine")
    beside = false
    rule.runOnUiThread { sheet().requestFocus() }
    key(KeyEvent.KEYCODE_C, ctrl = true)
    assertEquals("fine", clip)
    beside = true
    assertFalse(active)
    rule.runOnUiThread { model.dismissMessage() }
    rule.waitForIdle()
    choose("presa")
    beside = false
    rule.runOnUiThread { sheet().requestFocus() }
    key(KeyEvent.KEYCODE_A, ctrl = true)
    beside = true
    assertTrue("and all of its page", chosen!!.startsWith("La Rivoluzione"))
    beside = false
    key(KeyEvent.KEYCODE_ESCAPE)
    beside = true
    assertFalse(active)
    choose("presa")
    rule.runOnUiThread { sheet().requestFocus() }
    key(KeyEvent.KEYCODE_ESCAPE)
    assertFalse("also when the keys are on its own side", active)
    choose("presa")
    rule.runOnUiThread { (ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single() as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed() }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
    assertFalse(active)
    assertEquals("the note is still open", "b", model.session?.noteId)
    assertTrue("the handout is only looked at", store.load("a").pages.single().strokes.isEmpty())
  }

  @Test fun aWordIsLookedForInTheWholeHandout() {
    open(pages = 2)
    choose("Bastiglia")
    button(R.string.qlottoca_search).performClick()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); rule.mainClock.advanceTimeBy(100); rule.onAllNodesWithText(app.getString(R.string.qn_find_count, 1, 2, 1)).fetchSemanticsNodes().isNotEmpty() }
    rule.onNode(hasSetTextAction() and hasText("Bastiglia")).assertExists()
    shot("cerca")
    rule.onNodeWithText(text(R.string.qn_close)).performScrollTo().performClick()
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
    // Divided at the end of its line, it is looked for whole and is found there.
    choose("monar")
    button(R.string.qlottoca_search).performClick()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); rule.mainClock.advanceTimeBy(100)
      rule.onAllNodes(hasSetTextAction() and hasText("monarchia")).fetchSemanticsNodes().isNotEmpty() &&
        rule.onAllNodesWithText(app.getString(R.string.qn_find_count, 1, 2, 1)).fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText(text(R.string.qn_close)).performScrollTo().performClick()
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
    // A whole paragraph is nowhere else.
    choose("Bastiglia")
    button(R.string.qlottoca_all).performClick()
    rule.waitForIdle()
    button(R.string.qlottoca_search).assertIsNotEnabled()
  }

  @Test fun aScrollATapAndThePenDoNotChooseWords() {
    open()
    tap(at("Bastiglia"))
    assertFalse(active)
    // It moves before the time of a long touch: it scrolls.
    send(MotionEvent.ACTION_DOWN, at("Bastiglia"))
    send(MotionEvent.ACTION_MOVE, at("Bastiglia"), dy = -60f)
    hold()
    send(MotionEvent.ACTION_UP, at("Bastiglia"), dy = -60f)
    assertFalse(active)
    // The pen stops on a word to think: it writes, as always.
    send(MotionEvent.ACTION_DOWN, at("fine"), MotionEvent.TOOL_TYPE_STYLUS)
    hold()
    send(MotionEvent.ACTION_UP, at("fine"), MotionEvent.TOOL_TYPE_STYLUS)
    assertFalse(active)
    assertEquals(1, page.strokes.size)
    assertEquals(0, handout.reads)
  }

  /** Where the finger draws, the words are asked for when it lands. If it lifts before they are here, it has made a dot, as always. */
  @Test fun whereTheFingerDrawsTheWordsAreReadyAndLiftingIsADot() {
    open(prepare = { model.device.chooseDrawWithFinger(true) })
    handout.gate = CompletableDeferred()
    send(MotionEvent.ACTION_DOWN, at("Bastiglia"))
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); handout.reads == 1 }
    hold()
    send(MotionEvent.ACTION_UP, at("Bastiglia"))
    assertEquals("the dot is in the note at once", 1, page.strokes.size)
    handout.gate!!.complete(Unit)
    repeat(20) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
    assertFalse("and the word does not come after it", active)
    assertEquals(1, page.strokes.size)
    now += 1_000
    choose("fine")
    assertEquals("fine", chosen)
    assertEquals("the page is read once", 1, handout.reads)
  }

  @Test fun whereTheFingerDrawsAStillOneTakesTheWord() {
    open(prepare = { model.device.chooseDrawWithFinger(true) })
    choose("Bastiglia")
    assertEquals("Bastiglia", chosen)
    assertTrue("not even a dot", page.strokes.isEmpty())
    button(R.string.qlottoca_highlight).performClick()
    rule.waitForIdle()
    assertEquals(Brush.HIGHLIGHTER, page.strokes.single().brush)
    // Moving, or lifting at once, it draws as before.
    send(MotionEvent.ACTION_DOWN, at("ace"))
    send(MotionEvent.ACTION_MOVE, at("Bastiglia"))
    send(MotionEvent.ACTION_UP, at("Bastiglia"))
    assertEquals(2, page.strokes.size)
    // Still where there are no words, it is a dot.
    send(MotionEvent.ACTION_DOWN, 700f to 1_000f)
    hold()
    send(MotionEvent.ACTION_UP, 700f to 1_000f)
    assertEquals(3, page.strokes.size)
    assertFalse(active)
  }

  @Test fun aTouchElsewhereOrThePenLetsTheWordsGo() {
    open()
    choose("Bastiglia")
    tap(700f to 1_000f)
    assertFalse(active)
    button(R.string.qlottoca_copy).assertDoesNotExist()
    choose("Bastiglia")
    // Just where the finger would carry the end of the choice.
    val word = rule.runOnUiThread { sheet().printed.chosen!! }.let { it.words.lines(it.range).last().area }
    val near = word.right * 1080f + 10f to word.bottom * 1526f + 10f
    assertNotNull(rule.runOnUiThread { sheet().printed.endAt(sheet().transform!!.toScreen(SheetPoint(near.first.toDouble(), near.second.toDouble()))) })
    send(MotionEvent.ACTION_DOWN, near, MotionEvent.TOOL_TYPE_STYLUS)
    send(MotionEvent.ACTION_MOVE, 420f to 720f, MotionEvent.TOOL_TYPE_STYLUS)
    send(MotionEvent.ACTION_UP, 420f to 720f, MotionEvent.TOOL_TYPE_STYLUS)
    assertFalse(active)
    assertEquals("and writes in the same movement", 1, page.strokes.size)
  }

  @Test fun aHandRestingNextToThePenChoosesNothing() {
    open()
    send(MotionEvent.ACTION_DOWN, 300f to 700f, MotionEvent.TOOL_TYPE_STYLUS)
    send(MotionEvent.ACTION_MOVE, 420f to 720f, MotionEvent.TOOL_TYPE_STYLUS)
    send(MotionEvent.ACTION_UP, 420f to 720f, MotionEvent.TOOL_TYPE_STYLUS)
    send(MotionEvent.ACTION_DOWN, at("Bastiglia"))
    hold()
    send(MotionEvent.ACTION_UP, at("Bastiglia"))
    // The time for the words to arrive, if they had been asked for: the next touch would withdraw the question.
    repeat(20) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
    assertFalse(active)
    assertEquals(0, handout.reads)
    now += 2_000
    // It lands first, and the pen comes down over it.
    send(MotionEvent.ACTION_DOWN, at("Bastiglia"))
    hover()
    hold()
    send(MotionEvent.ACTION_UP, at("Bastiglia"))
    repeat(10) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
    assertFalse(active)
    assertEquals(0, handout.reads)
    assertEquals("only what the pen wrote", 1, page.strokes.size)
  }

  /** The words arrive when the pen is already there, or Android says that the finger was a hand. */
  @Test fun aHandRecognisedLateGivesEverythingBack() {
    open()
    handout.gate = CompletableDeferred()
    send(MotionEvent.ACTION_DOWN, at("fine"))
    hold()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); handout.reads == 1 }
    hover()
    handout.gate!!.complete(Unit)
    repeat(10) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
    assertFalse(active)
    send(MotionEvent.ACTION_UP, at("fine"))
    now += 2_000
    press("fine")
    send(MotionEvent.ACTION_CANCEL, at("fine"))
    assertFalse("it was a hand", active)
    choose("Bastiglia")
    val before = rule.runOnUiThread { sheet().printed.chosen }
    val line = PrintedWords(page.pdf!!, handout.layout).lines(before!!.range).last().area
    val end = line.right * 1080f to line.bottom * 1526f
    send(MotionEvent.ACTION_DOWN, end, dy = 10f)
    send(MotionEvent.ACTION_MOVE, at("della monar"), dy = 14f)
    send(MotionEvent.ACTION_CANCEL, at("della monar"), dy = 14f)
    assertSame("nor did it move this end", before, rule.runOnUiThread { sheet().printed.chosen })
    // Android can say it later, when another finger is already there and the choice was over.
    fun two(action: Int, flags: Int = 0) = rule.runOnUiThread {
      val props = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
      val near = checkNotNull(sheet().transform).toScreen(at("della monar").let { SheetPoint(it.first.toDouble(), it.second.toDouble()) })
      val coords = Array(2) { i -> MotionEvent.PointerCoords().apply { x = near.x.toFloat() + i * 200; y = near.y.toFloat() + 14 + i * 150; pressure = 1f; size = .05f } }
      val event = MotionEvent.obtain(start, now, action, 2, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, flags)
      try { sheet().dispatchTouchEvent(event) } finally { event.recycle() }
      now += 16
    }
    send(MotionEvent.ACTION_DOWN, end, dy = 10f)
    send(MotionEvent.ACTION_MOVE, at("della monar"), dy = 14f)
    two(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
    assertNotEquals("Bastiglia", chosen)
    two(MotionEvent.ACTION_POINTER_UP, MotionEvent.FLAG_CANCELED)
    assertEquals("Bastiglia", chosen)
    send(MotionEvent.ACTION_CANCEL, at("della monar"))
    assertEquals("Bastiglia", chosen)
    button(R.string.qlottoca_copy).performClick()
    assertEquals("Bastiglia", clip)
  }

  @Test fun twoFingersAtRestChooseNothing() {
    open(prepare = { model.device.chooseDrawWithFinger(true) })
    send(MotionEvent.ACTION_DOWN, at("Bastiglia"))
    send(MotionEvent.ACTION_MOVE, at("Bastiglia"), dy = 3f)
    rule.runOnUiThread {
      val props = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
      val first = checkNotNull(sheet().transform).toScreen(at("Bastiglia").let { SheetPoint(it.first.toDouble(), it.second.toDouble()) })
      val coords = Array(2) { i -> MotionEvent.PointerCoords().apply { x = first.x.toFloat() + i * 300; y = first.y.toFloat() + 3 + i * 80; pressure = 1f; size = .05f } }
      for (action in listOf(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), MotionEvent.ACTION_MOVE)) {
        val event = MotionEvent.obtain(start, now, action, 2, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { sheet().dispatchTouchEvent(event) } finally { event.recycle() }
        now += 16
      }
    }
    hold()
    repeat(10) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
    assertFalse(active)
  }

  @Test fun theWordsOfASlowPageArriveAfterTheLift() {
    open()
    handout.gate = CompletableDeferred()
    send(MotionEvent.ACTION_DOWN, at("fine"))
    hold()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); handout.reads == 1 }
    send(MotionEvent.ACTION_UP, at("fine"))
    assertFalse(active)
    handout.gate!!.complete(Unit)
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); chosen == "fine" }
  }

  /** Who has gone to write the title does not get the keyboard taken away, nor Ctrl+C. */
  @Test fun theWordsWhichArriveLateAreNotForWhoWritesTheTitle() {
    open()
    handout.gate = CompletableDeferred()
    send(MotionEvent.ACTION_DOWN, at("fine"))
    hold()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); handout.reads == 1 }
    send(MotionEvent.ACTION_UP, at("fine"))
    val title = rule.onNode(hasSetTextAction() and hasText("Dispensa"))
    title.performClick()
    rule.waitForIdle()
    title.assertIsFocused()
    handout.gate!!.complete(Unit)
    repeat(20) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
    assertFalse(active)
    title.assertIsFocused()
  }

  /** With a keyboard on the table, a letter begins to write without choosing the tool. */
  @Test fun norForWhoHasBegunToWriteOnThePage() {
    open()
    handout.gate = CompletableDeferred()
    send(MotionEvent.ACTION_DOWN, at("fine"))
    hold()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); handout.reads == 1 }
    send(MotionEvent.ACTION_UP, at("fine"))
    rule.runOnUiThread { sheet().editor.focusForTyping(false) }
    rule.waitForIdle()
    assertTrue(rule.runOnUiThread { sheet().editor.isFocused })
    handout.gate!!.complete(Unit)
    repeat(20) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
    assertFalse(active)
    assertTrue(rule.runOnUiThread { sheet().editor.isFocused })
  }

  @Test fun aFingerWhichLeavesBeforeTheWordsArriveChoosesNothing() {
    open()
    handout.gate = CompletableDeferred()
    send(MotionEvent.ACTION_DOWN, at("fine"))
    hold()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); handout.reads == 1 }
    send(MotionEvent.ACTION_MOVE, at("fine"), dy = -80f)
    handout.gate!!.complete(Unit)
    repeat(20) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
    send(MotionEvent.ACTION_UP, at("fine"), dy = -80f)
    assertFalse(active)
  }

  @Test fun aScanHasNoWordsAndNothingHappens() {
    open()
    handout.scanned = true
    send(MotionEvent.ACTION_DOWN, at("fine"))
    hold()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); handout.reads == 1 }
    repeat(10) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
    send(MotionEvent.ACTION_UP, at("fine"))
    assertFalse(active)
    assertNull(model.message)
  }

  @Test fun inReadingTheyAreOnlyCopiedAndAlsoWithThePen() {
    open()
    button(R.string.qn_reading).performClick()
    rule.waitForIdle()
    send(MotionEvent.ACTION_DOWN, at("fine"))
    hover()
    hold()
    send(MotionEvent.ACTION_UP, at("fine"))
    repeat(10) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) }
    assertFalse("the hand of who points with the pen", active)
    now += 2_000
    choose("Bastiglia", MotionEvent.TOOL_TYPE_STYLUS)
    assertEquals("Bastiglia", chosen)
    button(R.string.qlottoca_highlight).assertDoesNotExist()
    button(R.string.qlottoca_copy).assertIsDisplayed()
    shot("lettura")
    rule.runOnUiThread { sheet().clearSelection() }
    assertTrue(page.strokes.isEmpty())
  }

  /** During a lesson the highlighted words are tied to what was being said, as the handwriting. */
  @Test fun theHighlighterRemembersTheVoice() {
    open()
    assertTrue(model.session!!.reserveRecording(CaptureDraft(partId = "voce", title = "Lezione")))
    val mic = FakePcm()
    val wave = File(File(app.filesDir, "voice-drafts").apply { mkdirs() }, "voce.wav")
    val started = CoroutineScope(Dispatchers.IO).async { notebookRecorder.start("voce", wave, app.filesDir, { true }, { it.confirm {} }) { mic } }
    try {
      rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); NotebookCapture.state.value.phase == MicPhase.RECORDING }
      repeat(10) { mic.send(ShortArray(320)) }
      rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); started.isCompleted && NotebookCapture.elapsedMs() >= 200L }
      choose("Bastiglia")
      button(R.string.qlottoca_highlight).performClick()
      rule.waitForIdle()
      assertEquals(AudioAnchor("voce", 200), page.strokes.single().audio)
    } finally {
      NotebookCapture.finish("voce")
      rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); NotebookCapture.state.value.let { it.terminal || it.phase == MicPhase.IDLE } }
      NotebookCapture.release("voce")
    }
  }

  @Test fun anotherColourIsRemembered() {
    open()
    choose("Bastiglia")
    button(R.string.qlottoca_highlight).performTouchInput { longClick() }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
    shot("colori")
    rule.onNodeWithContentDescription(text(R.string.qlottobw_green)).performClick()
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
    val green = PRINTED_HIGHLIGHTS.single { it.second == R.string.qlottobw_green }.first
    assertEquals(green and 0xffffff, page.strokes.single().color and 0xffffff)
    assertEquals(green, model.device.printedHighlight)
    choose("fine")
    button(R.string.qlottoca_highlight).performClick()
    rule.waitForIdle()
    assertEquals(2, page.strokes.size)
    assertTrue(page.strokes.all { it.color and 0xffffff == green and 0xffffff })
  }

  @Test fun oneChoiceAtATimeAndTheTextToolKeepsItsTouches() {
    val stroke = PenStroke(points = InkPoints.Builder().apply { add(300f, 700f, 0); add(500f, 720f, 10) }.snapshot())
    open(strokes = listOf(stroke))
    rule.runOnUiThread { sheet().selection.select(setOf(stroke.id)) }
    choose("Bastiglia")
    assertTrue(rule.runOnUiThread { sheet().selection.ids.isEmpty() })
    assertEquals("Bastiglia", chosen)
    button(R.string.qn_clear_selection).performClick()
    // The lasso of a finger goes around the words, also when it begins slowly.
    model.device.chooseDrawWithFinger(true)
    rule.waitForIdle()
    button(R.string.qtools_lasso).performClick()
    rule.waitForIdle()
    assertEquals(EditorTool.LASSO, rule.runOnUiThread { sheet().tools.selected })
    send(MotionEvent.ACTION_DOWN, 280f to 690f)
    hold()
    for (corner in listOf(520f to 690f, 520f to 740f, 280f to 740f, 280f to 690f)) send(MotionEvent.ACTION_MOVE, corner)
    send(MotionEvent.ACTION_UP, 280f to 690f)
    assertFalse(active)
    assertEquals(setOf(stroke.id), rule.runOnUiThread { sheet().selection.ids.toSet() })
    rule.runOnUiThread { sheet().clearSelection() }
    rule.waitForIdle()
    button(R.string.qtools_keyboard).performClick()
    rule.waitForIdle()
    assertEquals(EditorTool.TEXT, rule.runOnUiThread { sheet().tools.selected })
    send(MotionEvent.ACTION_DOWN, at("Bastiglia"))
    hold()
    send(MotionEvent.ACTION_UP, at("Bastiglia"))
    assertEquals("a long touch is for the text", 0, handout.reads - 1)
    assertFalse(active)
  }

  private fun key(code: Int, ctrl: Boolean = false) {
    rule.runOnUiThread {
      val meta = if (ctrl) KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON else 0
      val window = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView
      for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) window.dispatchKeyEvent(KeyEvent(now, now, action, code, 0, meta))
    }
    rule.waitForIdle()
  }

  @Test fun theKeysActOnTheWordsAndLeaveTheTitleItsOwn() {
    open()
    choose("fine")
    key(KeyEvent.KEYCODE_A, ctrl = true)
    assertTrue(chosen!!.startsWith("La Rivoluzione"))
    key(KeyEvent.KEYCODE_ESCAPE)
    assertFalse(active)
    assertNotNull("only the choice", model.session)
    choose("fine")
    val title = rule.onNode(hasSetTextAction() and hasText("Dispensa"))
    title.performClick()
    rule.waitForIdle()
    title.assertIsFocused()
    key(KeyEvent.KEYCODE_A, ctrl = true)
    assertEquals("it is the title which is written now", "fine", chosen)
    key(KeyEvent.KEYCODE_C, ctrl = true)
    assertEquals("fine", chosen)
    choose("Bastiglia")
    key(KeyEvent.KEYCODE_C, ctrl = true)
    assertEquals("Bastiglia", clip)
    assertFalse(active)
  }
}
