package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.view.InputDevice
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
import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import dev.pampa.pampanotes.core.quaderno.ink.PrintedHighlight
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.PrintedWords
import dev.pampa.pampanotes.quaderno.editor.ThumbnailSources
import dev.pampa.pampanotes.quaderno.editor.renderPageThumbnail
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.quaderno.output.PrintBudget
import dev.pampa.pampanotes.quaderno.output.PrintGraphics
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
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

/** Lotto CD · A page scanned on its side is put right, with its words and with all that is written on it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoCDTurnTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store by lazy { NotebookStore(directory) }
  private lateinit var model: QuadernoViewModel

  @Before fun receivers() {
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  @After fun clean() {
    directory.deleteRecursively()
    for (name in listOf("quaderno.device", "quaderno.ink")) app.getSharedPreferences(name, Application.MODE_PRIVATE).edit().clear().commit()
  }

  /** A sheet of 620 by 876 which went into the scanner on its left side: in the file it is 876 by 620, and its lines go from the bottom to the top. */
  private object Scan : NotebookPdf, FluidPageText {
    val lines = listOf("La Rivoluzione", "Comincia nel 1789 con la presa della Bastiglia", "e la fine della monarchia")
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f }
    private fun base(line: Int) = 100f + line * 40f
    /** Where each letter is on the sheet held upright, in fractions of it. */
    val upright = ArrayList<FloatArray?>()
    val text = StringBuilder()
    init {
      lines.forEachIndexed { line, value ->
        var x = 60f
        for (letter in value) {
          val wide = ink.measureText(letter.toString())
          text.append(letter)
          upright += floatArrayOf(x / 620f, (base(line) - 18f) / 876f, (x + wide) / 620f, (base(line) + 5f) / 876f)
          x += wide
        }
        if (line < lines.lastIndex) { text.append("\n"); upright += null }
      }
    }
    override val count = 2
    override val locked = false
    override suspend fun size(index: Int) = IntSize(876, 620)
    override suspend fun render(index: Int, target: IntSize): ImageBitmap = Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).also {
      // Not white: where the page is missing it is seen.
      it.eraseColor(Color.rgb(190, 220, 255))
      val canvas = Canvas(it)
      canvas.scale(target.width / 876f, target.height / 620f)
      canvas.translate(0f, 620f)
      canvas.rotate(-90f)
      lines.forEachIndexed { line, value -> canvas.drawText(value, 60f, base(line), ink) }
      // A corner which is unlike the other three.
      canvas.drawRect(20f, 800f, 80f, 860f, Paint().apply { color = Color.RED })
    }.asImageBitmap()
    override suspend fun pageText(index: Int) = FluidPageTextLayout(text.toString(), FloatArray(text.length * 4).also { all ->
      upright.forEachIndexed { i, box -> if (box != null) floatArrayOf(box[1], 1 - box[2], box[3], 1 - box[0]).copyInto(all, i * 4) }
    })
    override fun close() = Unit
  }

  private fun text(id: Int, vararg values: Any) = app.getString(id, *values)
  private fun button(label: Int) = rule.onNodeWithContentDescription(text(label))
  private fun ready() {
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
  }
  private fun tap(label: String) {
    rule.onAllNodes((hasContentDescription(label) or hasText(label)) and hasClickAction()).onFirst().performClick()
    ready()
  }
  private val state get() = model.session!!.state.value
  private val page get() = state.page
  private fun line(id: String, brush: Brush, vararg at: Float) = PenStroke(id = id, brush = brush, width = 14f, points = InkPoints.Builder().apply {
    for (i in 0 until at.size / 2) add(at[i * 2], at[i * 2 + 1], i * 20, pressure = .3f + i * .1f, tilt = .4f, orientation = .5f)
  }.build())
  private fun asset(): Pair<Asset, File> {
    val file = File(app.cacheDir, "scansione.pdf").apply { writeText("%PDF-1.6\n%%EOF") }
    return Asset(NotebookArchive.sha256(file), file.length(), "application/pdf") to file
  }
  private fun open(pages: Int = 2, locked: Boolean = false, typed: Boolean = false) {
    val (asset, file) = asset()
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Dispensa", locked = locked), paginated = true, pages = List(pages) {
      NotePage(id = "p$it", width = 1526f, height = 1080f, pdf = PdfBackground(asset, it), text = PageText(if (typed && it == 1) "Scritto" else ""),
        strokes = listOf(line("s$it", Brush.MONOLINE, 300f, 200f, 380f, 900f)))
    } + NotePage(id = "carta")), mapOf(asset.sha256 to file))
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle(), openPdf = { _, _ -> Scan }) }
    rule.setContent { QuadernoApp(model) }
    ready()
    rule.runOnIdle { model.open("a", NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }) }
    ready()
    assertNull(model.message)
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
  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }
  /** Where this word is seen once the sheet is upright: left, top, right, bottom, in the units of the page. */
  private fun seen(word: String): FloatArray {
    val from = Scan.text.indexOf(word)
    val first = Scan.upright[from]!!
    val last = Scan.upright[from + word.length - 1]!!
    return floatArrayOf(first[0] * 1080f, first[1] * 1526f, last[2] * 1080f, last[3] * 1526f)
  }
  private var now = 10_000L
  private fun choose(word: String, upright: Boolean = true) {
    val box = seen(word).let { if (upright) it else floatArrayOf(it[1], 1080f - it[2], it[3], 1080f - it[0]) }
    val start = now
    fun send(action: Int) = rule.runOnUiThread {
      val sheet = sheet()
      val screen = checkNotNull(sheet.transform).toScreen(SheetPoint((box[0] + box[2]) / 2.0, (box[1] + box[3]) / 2.0))
      val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
      val coords = arrayOf(MotionEvent.PointerCoords().apply { x = screen.x.toFloat(); y = screen.y.toFloat(); pressure = 1f; size = .05f })
      val event = MotionEvent.obtain(start, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
      try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
      now += 16
    }
    send(MotionEvent.ACTION_DOWN)
    val time = ViewConfiguration.getLongPressTimeout() + 50L
    ShadowLooper.idleMainLooper(time, TimeUnit.MILLISECONDS)
    now += time
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); rule.runOnUiThread { sheet().printed.active } }
    send(MotionEvent.ACTION_UP)
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
    now += 1_000
  }
  private fun pages() = tap(text(R.string.qn_page, state.index + 1, state.document.pages.size))
  private fun turned(id: String) = state.document.pages.first { it.id == id }.let { Triple(it.width, it.height, it.pdfTurns) }

  @Test fun aScanIsPutRightWithItsWordsAndWhatIsWrittenOnIt() {
    open()
    // Also on its side, where its letters are one above the other.
    choose("Rivoluzione", upright = false)
    val sideways = rule.runOnUiThread { sheet().printed.chosen!! }
    assertEquals("Rivoluzione", sideways.text)
    val there = sideways.words.linesOn(page, sideways.range).single()
    assertTrue("only this word, along the line which goes up", there.vertical && there.height < 1080f * .45f && there.width < 1526f * .08f)
    shot("di-lato")
    tap(text(R.string.qn_options))
    tap(text(R.string.qlottoe_page_rotate))
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); page.pdfTurns == 1 }
    ready()
    assertEquals(Triple(1080f, 1526f, 1), turned("p0"))
    assertEquals("only this page", Triple(1526f, 1080f, 0), turned("p1"))
    val stroke = page.strokes.single().points
    assertEquals(listOf(880f, 300f, 180f, 380f), listOf(stroke.x(0), stroke.y(0), stroke.x(1), stroke.y(1)))
    shot("raddrizzata")
    // Its words are chosen where they are seen now.
    choose("Bastiglia")
    assertEquals("Bastiglia", rule.runOnUiThread { sheet().printed.chosen?.text })
    button(R.string.qlottoca_highlight).performClick()
    rule.waitForIdle()
    val mark = page.strokes.last()
    val box = seen("Bastiglia")
    assertEquals(Brush.HIGHLIGHTER, mark.brush)
    assertTrue(mark.points.x(0) in box[0]..box[2] && mark.points.x(1) in box[0]..box[2] && mark.points.y(0) in box[1]..box[3])
    assertEquals("the line of the words is flat", mark.points.y(0), mark.points.y(1), 0f)
    // Turned once more it is the same word which has it, and which gives it back.
    rule.runOnIdle { runBlocking { assertTrue(model.session!!.turnPdfPagesAsync(setOf("p0"))) } }
    ready()
    val down = rule.runOnUiThread { PrintedWords(page.pdf!!, runBlocking { Scan.pageText(0) }, page.width / page.height, page.pdfTurns) }
    val from = Scan.text.indexOf("Bastiglia")
    assertTrue(PrintedHighlight.covers(page, down.linesOn(page, from..from + 8)))
    assertFalse(PrintedHighlight.covers(page, down.linesOn(page, from - 6..from - 2)))
    assertEquals(1, PrintedHighlight.clear(page, down.linesOn(page, from..from + 8)).strokes.size)
    rule.runOnIdle { model.session!!.undo() }
    ready()
    // And looked for: the mark is on them.
    choose("fine")
    button(R.string.qlottoca_search).performClick()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); rule.mainClock.advanceTimeBy(100); rule.onAllNodesWithText(text(R.string.qn_find_show)).fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText(text(R.string.qn_find_show)).performScrollTo().performClick()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); rule.mainClock.advanceTimeBy(100); rule.runOnUiThread { sheet().pdfNavigation.hasMark } }
    val image = Bitmap.createBitmap(1080, 1526, Bitmap.Config.ARGB_8888)
    rule.runOnUiThread { sheet().pdfNavigation.draw(Canvas(image), Matrix()) }
    val pixels = IntArray(1080 * 1526).also { image.getPixels(it, 0, 1080, 0, 0, 1080, 1526) }
    val painted = pixels.indices.filter { Color.alpha(pixels[it]) > 0 }
    val found = seen("fine")
    assertEquals(found[0], painted.minOf { it % 1080 }.toFloat(), 4f)
    assertEquals(found[2], painted.maxOf { it % 1080 }.toFloat(), 4f)
    assertEquals(found[1], painted.min() / 1080f, 4f)
    assertEquals(found[3], painted.max() / 1080f, 4f)
    assertTrue(runBlocking { model.session!!.flush() })
    assertEquals("the note on the disk is the one which is seen", state.document.pages, store.load("a").pages)
    // Two steps back it is on its side again, and so are its words.
    rule.runOnIdle { model.session!!.undo(); model.session!!.undo() }
    ready()
    assertEquals(Triple(1526f, 1080f, 0), turned("p0"))
    choose("Bastiglia", upright = false)
    assertEquals("Bastiglia", rule.runOnUiThread { sheet().printed.chosen?.text })
  }

  @Test fun moreScansAreTurnedTogetherAndUndoneTogether() {
    open()
    pages()
    tap(text(R.string.qpage_select))
    rule.onAllNodes(hasClickAction() and hasContentDescription(text(R.string.qn_page, 2, 3), substring = true)).onLast().performClick()
    ready()
    tap(text(R.string.qlibrary_more))
    shot("ruota-scelte")
    tap(app.resources.getQuantityString(R.plurals.qlottocd_turn, 2, 2))
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); state.document.pages.count { it.pdfTurns == 1 } == 2 }
    ready()
    shot("scelte-ruotate")
    rule.runOnIdle { model.session!!.undo() }
    assertEquals("one step for all of them", listOf(0, 0, 0), state.document.pages.map { it.pdfTurns })
    assertFalse(state.canUndo)
    // With a page of paper among them there is nothing to turn.
    rule.onAllNodes(hasClickAction() and hasContentDescription(text(R.string.qn_page, 3, 3), substring = true)).onLast().performClick()
    ready()
    tap(text(R.string.qlibrary_more))
    rule.onNodeWithText(app.resources.getQuantityString(R.plurals.qlottocd_turn, 3, 3)).assertDoesNotExist()
  }

  /** D54 · Nothing leaves a protected note, but its pages can be put right as any other. */
  @Test fun alsoInAProtectedNoteAndNotWhereWordsAreTyped() {
    open(locked = true, typed = true)
    pages()
    tap(text(R.string.qpage_select))
    tap(text(R.string.qlibrary_more))
    tap(app.resources.getQuantityString(R.plurals.qlottocd_turn, 1, 1))
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); page.pdfTurns == 1 }
    ready()
    rule.onAllNodes(hasClickAction() and hasContentDescription(text(R.string.qn_page, 2, 3), substring = true)).onLast().performClick()
    ready()
    val before = state.document.pages
    tap(text(R.string.qlibrary_more))
    tap(app.resources.getQuantityString(R.plurals.qlottocd_turn, 2, 2))
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); rule.onAllNodesWithText(text(R.string.qlottocd_turn_refused)).fetchSemanticsNodes().isNotEmpty() }
    assertSame("all of them or none", before, state.document.pages)
  }

  /** The page turns while something is on it: nothing goes to the wrong place, and the next line is as always. */
  @Test fun aPenOrAnEraserOnThePageWhichTurnsLeavesItWhole() {
    open()
    var now = 90_000L
    var start = now
    fun pen(action: Int, x: Double, y: Double) = rule.runOnUiThread {
      val sheet = sheet()
      val screen = sheet.transform!!.toScreen(SheetPoint(x, y))
      if (action == MotionEvent.ACTION_DOWN) start = now
      val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
      val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = screen.x.toFloat(); this.y = screen.y.toFloat(); pressure = .6f })
      val event = MotionEvent.obtain(start, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
      try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
      now += 16
    }
    for (label in listOf(R.string.qtools_eraser, R.string.qtools_pen)) {
      tap(text(label))
      val before = page
      pen(MotionEvent.ACTION_DOWN, 300.0, 300.0)
      for (i in 1..8) pen(MotionEvent.ACTION_MOVE, 300.0 + i * 20, 300.0)
      rule.runOnIdle { assertTrue(model.session!!.turnPdfPages(setOf("p0"))) }
      ready()
      pen(MotionEvent.ACTION_UP, 460.0, 300.0)
      ready()
      assertEquals(before.turnedClockwise(), page)
      assertEquals(page, rule.runOnUiThread { sheet().page })
    }
    pen(MotionEvent.ACTION_DOWN, 300.0, 500.0)
    for (i in 1..8) pen(MotionEvent.ACTION_MOVE, 300.0 + i * 20, 500.0)
    pen(MotionEvent.ACTION_UP, 460.0, 500.0)
    ready()
    assertEquals(2, page.strokes.size)
    assertEquals(300f, page.strokes.last().points.x(0), 3f)
  }

  /** A line across, and a column of numbers which has more letters than all of the rest: the line is still a line. */
  @Test fun aColumnOfNumbersDoesNotTurnTheOtherLines() {
    val value = "ab cd\n123456789"
    val boxes = FloatArray(value.length * 4)
    fun put(i: Int, x: Float, y: Float) = floatArrayOf(x, y, x + .02f, y + .02f).copyInto(boxes, i * 4)
    for ((n, i) in listOf(0, 1, 3, 4).withIndex()) put(i, .1f + n * .02f + if (n > 1) .01f else 0f, .1f)
    for (n in 0 until 9) put(6 + n, .8f, .2f + n * .02f)
    val words = PrintedWords(asset().let { PdfBackground(it.first, 0) }, FluidPageTextLayout(value, boxes))
    val ab = words.lines(0..1).single()
    assertFalse(ab.vertical)
    assertEquals(.1f, ab.area.left, 1e-4f)
    assertEquals(.14f, ab.area.right, 1e-4f)
    assertEquals(0, words.near(.11f, .11f))
    val numbers = words.lines(6..8).single()
    assertTrue("read from the top to the bottom", numbers.vertical)
    assertEquals(.2f, numbers.area.top, 1e-4f)
    assertEquals(.26f, numbers.area.bottom, 1e-4f)
    assertEquals(8, words.near(.81f, .245f))

    // Letters alone have a way too, and so has each half of a divided word.
    fun first(value: String, vararg at: Pair<Float, Float>?): PrintedWords.Line {
      val all = FloatArray(value.length * 4)
      at.forEachIndexed { i, place -> if (place != null) floatArrayOf(place.first, place.second, place.first + .02f, place.second + .02f).copyInto(all, i * 4) }
      return PrintedWords(words.source, FluidPageTextLayout(value, all)).lines(0..0).single()
    }
    val down = Array(9) { .8f to .2f + it * .02f }
    val a = first("A B\n123456789", .1f to .1f, null, .125f to .1f, null, *down)
    assertEquals(.12f, a.area.right, 1e-4f)
    val halves = first("ab cd\u0002efghijkl", .1f to .1f, .12f to .1f, null, .145f to .1f, .165f to .1f, .185f to .1f, *down.copyOf(8).requireNoNulls())
    assertFalse(halves.vertical)
    assertEquals(.12f, halves.area.right, 1e-4f)
  }

  /** The same page of the file on two sheets which are not alike: what is a line on one can be two columns on the other. */
  @Test fun theWordsOfAPageAreReadForItsOwnShape() {
    val (asset, file) = asset()
    val one = NotePage(id = "p0", width = 1526f, height = 1080f, pdf = PdfBackground(asset, 0))
    val note = store.save(NotebookDocument(info = NoteInfo(id = "a"), paginated = true, pages = listOf(one, one.copy(id = "p1", height = 3000f))), mapOf(asset.sha256 to file))
    val reader = NotebookPdfReader("a", NotebookMedia(app, store) { _, _ -> Scan })
    try {
      val shapes = runBlocking { note.pages.map { reader.words(note, it.id)!!.aspect } }
      assertEquals(listOf(1526f / 1080f, 1526f / 3000f), shapes)
    } finally { runBlocking { reader.dispose() } }
  }

  private fun keep(name: String, image: Bitmap) = System.getenv("QUADERNO_SHOTS")?.let { folder ->
    File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  /** The worst square of two pictures, from 0 to 255: a band which is missing along an edge does not hide in the rest of the page. */
  private fun difference(a: Bitmap, b: Bitmap): Double {
    assertEquals(a.width to a.height, b.width to b.height)
    val one = IntArray(a.width * a.height).also { a.getPixels(it, 0, a.width, 0, 0, a.width, a.height) }
    val two = IntArray(a.width * a.height).also { b.getPixels(it, 0, a.width, 0, 0, a.width, a.height) }
    val squares = HashMap<Int, IntArray>()
    for (i in one.indices) {
      val square = squares.getOrPut(i / a.width / 12 * 10_000 + i % a.width / 12) { IntArray(2) }
      square[0] += abs(Color.red(one[i]) - Color.red(two[i])) + abs(Color.green(one[i]) - Color.green(two[i])) + abs(Color.blue(one[i]) - Color.blue(two[i]))
      square[1] += 3
    }
    return squares.values.filter { it[1] >= 3 * 36 }.maxOf { it[0].toDouble() / it[1] }
  }
  private fun Bitmap.turned(degrees: Float) = Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees) }, false)

  /** The same drawing, only turned: the PDF, a photo already askew, each kind of ink. In the small picture and on the paper of the printer. */
  @Test fun theTurnedPageIsThePictureOfTheOtherOneTurned() = runBlocking {
    val (asset, file) = asset()
    val photo = File(app.cacheDir, "foto.png").apply {
      val image = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
      Canvas(image).apply { drawColor(Color.BLUE); drawRect(0f, 0f, 30f, 20f, Paint().apply { color = Color.YELLOW }) }
      outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    val picture = Asset(NotebookArchive.sha256(photo), photo.length(), "image/png")
    val original = NotePage(id = "p", width = 1526f, height = 1080f, pdf = PdfBackground(asset, 0),
      images = listOf(PageImage("i", picture, 900f, 200f, 400f, 200f, rotation = 20f)),
      strokes = listOf(line("penna", Brush.MONOLINE, 700f, 200f, 850f, 900f), line("stilo", Brush.FOUNTAIN, 1000f, 600f, 1400f, 700f, 1050f, 950f),
        line("evidenzia", Brush.HIGHLIGHTER, 100f, 1000f, 500f, 1000f), line("nastro", Brush.TAPE, 100f, 40f, 500f, 40f)))
    val note = store.save(NotebookDocument(info = NoteInfo(id = "a"), paginated = true, pages = listOf(original)), mapOf(asset.sha256 to file, picture.sha256 to photo))
    val media = NotebookMedia(app, store) { _, _ -> Scan }
    val sources = ThumbnailSources("a", media)
    var before = note.pages.single()
    try {
      repeat(4) { step ->
        val after = checkNotNull(before.turnedClockwise())
        val small = renderPageThumbnail(app, before, emptySet(), sources, (before.width / 3).toInt())
        val next = renderPageThumbnail(app, after, emptySet(), sources, (after.width / 3).toInt())
        val expected = Bitmap.createScaledBitmap(small.turned(90f), next.width, next.height, true)
        val same = difference(expected, next)
        val other = difference(expected.turned(180f), next)
        keep("miniatura-$step-attesa", expected)
        keep("miniatura-$step", next)
        assertTrue("thumbnail, turn $step: $same against $other", same < 75 && other > 120)

        // A part of the page, as it is cut out: also the PDF under it is only that part.
        for (area in listOf(SheetArea(250.0, 150.0, before.width - 200.0, before.height - 120.0), SheetArea(0.0, 0.0, before.width.toDouble(), before.height.toDouble()))) {
        val there = SheetArea(before.height - area.bottom, area.left, before.height - area.top, area.right)
        var cut: Bitmap? = null
        PrintGraphics(media, "a", before, PrintBudget()).selection(area) { cut = it.copy(Bitmap.Config.ARGB_8888, false) }
        PrintGraphics(media, "a", after, PrintBudget()).selection(there) {
          // The page has a colour of its own to its last corner: a mask in the wrong place would leave white.
          for ((x, y) in listOf(1 to 1, it.width - 2 to 1, 1 to it.height - 2, it.width - 2 to it.height - 2)) {
            assertNotEquals("turn $step at $x, $y of $there", Color.WHITE, it.getPixel(x, y))
          }
          val print = difference(cut!!.turned(90f), it)
          val wrong = difference(cut!!.turned(270f), it)
          assertTrue("print, turn $step: $print against $wrong", print < 75 && wrong > 120)
        }
        }
        before = after
      }
    } finally { sources.close() }
  }
}
