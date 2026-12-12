package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.ink.WetInkStatus
import dev.pampa.pampanotes.quaderno.ink.WetStroke
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.PenPreset
import java.lang.ref.WeakReference
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** D40 sulla JVM: SheetTouch e SheetWetInk con uno strato finto che trattiene i gettoni come graphics-core. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SheetWetInkTest {
  private val context = ApplicationProvider.getApplicationContext<Application>()
  private val sheet = NotebookSheet(context)
  private val edits = mutableListOf<NotePage>()
  private val pen = NotebookTools(pen = PenPreset(Brush.MONOLINE, Color.BLACK, 3f), writingGuide = false)
  private var time = 1000L
  private var down = 0L
  private lateinit var fake: FakeWetSurface
  // Attaccato a una finestra: post, postDelayed e postOnAnimation del foglio girano davvero.
  private val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()

  @org.junit.After fun close() {
    activity.pause().stop().destroy()
  }

  init {
    sheet.onChange = { edits.add(it) }
    WetInkStatus.state.value = WetInkStatus.State()
  }

  private fun open(page: NotePage = NotePage(), tools: NotebookTools = pen, pixels: Bitmap? = null) {
    sheet.wet.surfaceFactory = { _, scene -> FakeWetSurface(context, scene, pixels).also { fake = it } }
    activity.get().setContentView(android.widget.FrameLayout(activity.get()).apply {
      addView(sheet, android.widget.FrameLayout.LayoutParams(1080, 780))
    })
    idle(0)
    sheet.bind(page, tools, dark = false, paginated = false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
    sheet.wet.attach()
  }

  private fun send(action: Int, x: Float, y: Float, step: Long = 8) {
    time += step
    if (action == MotionEvent.ACTION_DOWN) down = time
    val props = MotionEvent.PointerProperties().apply {
      id = 3
      toolType = MotionEvent.TOOL_TYPE_STYLUS
    }
    val coords = MotionEvent.PointerCoords().apply {
      this.x = x
      this.y = y
      pressure = .5f
    }
    val event = MotionEvent.obtain(down, time, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
      InputDevice.SOURCE_STYLUS, 0)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }

  private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

  private fun stroke(y: Float, from: Float = 100f, to: Float = 400f, moves: Int = 6) {
    send(MotionEvent.ACTION_DOWN, from, y)
    for (i in 1..moves) send(MotionEvent.ACTION_MOVE, from + (to - from) * i / moves, y)
    send(MotionEvent.ACTION_UP, to, y)
  }

  // Revisione 1: ogni gettone resta in graphics-core finché lo strato non si svuota.
  @Test fun aLongStrokeKeepsOnlyLinearMemoryInTheRetainedParameters() {
    open()
    fake.drawNow = false
    send(MotionEvent.ACTION_DOWN, 50f, 100f)
    send(MotionEvent.ACTION_MOVE, 51f, 100f)
    val first = WeakReference(requireNotNull(sheet.wet.currentWet))
    val n = 3000
    for (i in 2..n) send(MotionEvent.ACTION_MOVE, 50f + (i % 900), 100f + i / 900 * 40f, step = 2)
    val retained = fake.retained.sumOf { it.stroke?.stroke?.points?.size ?: 0 }
    assertTrue("punti trattenuti: $retained", retained < 3 * n)
    repeat(5) {
      System.gc()
      if (first.get() != null) Thread.sleep(20)
    }
    assertNull("il primo tratto bagnato è ancora trattenuto", first.get())
    send(MotionEvent.ACTION_UP, 60f, 300f)
    assertTrue(fake.retained.sumOf { it.stroke?.stroke?.points?.size ?: 0 } < 3 * n)
  }

  // Revisione 2: una forma riconosciuta e poi lasciata (la penna si muove ancora) non lascia una riga dritta fantasma.
  @Test fun anAbandonedShapeLeavesNoStraightGhostOnTheLayer() {
    val layer = Bitmap.createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    open(pixels = layer)
    val ys = FloatArray(31) { 300f + if (it % 2 == 0) 4f else -4f }
    send(MotionEvent.ACTION_DOWN, 100f, ys[0])
    for (i in 1..30) send(MotionEvent.ACTION_MOVE, 100f + i * 20f, ys[i])
    idle(600)
    send(MotionEvent.ACTION_MOVE, 701f, ys[30])
    send(MotionEvent.ACTION_UP, 701f, ys[30])
    val committed = sheet.page.strokes.single()
    val reference = Bitmap.createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    NotebookInkRenderer().drawLive(Canvas(reference), committed, sheet.screenMatrix(), false)
    var differing = 0
    for (y in 250 until 350) for (x in 80 until 740) {
      if (kotlin.math.abs(Color.alpha(layer.getPixel(x, y)) - Color.alpha(reference.getPixel(x, y))) > 96) differing++
    }
    assertTrue("pixel diversi fra strato e tratto salvato: $differing", differing <= 8)
  }

  // Revisione 3: un passaggio al foglio a metà tratto non gonfia la misura del tratto dopo.
  @Test fun aHandoffMidStrokeDoesNotPenaliseTheNextStroke() {
    open()
    send(MotionEvent.ACTION_DOWN, 100f, 200f)
    for (i in 1..5) send(MotionEvent.ACTION_MOVE, 100f + i * 30f, 200f)
    sheet.wet.handoff()
    send(MotionEvent.ACTION_MOVE, 300f, 200f)
    send(MotionEvent.ACTION_UP, 300f, 200f)
    idle(300)
    Thread.sleep(90)
    fake.drawNow = false
    send(MotionEvent.ACTION_DOWN, 100f, 400f)
    send(MotionEvent.ACTION_UP, 100f, 400f)
    assertEquals(0, sheet.wet.guardStrikes)
  }

  // Revisione 3: spento dal ripiego, lo strato si stacca e la riga di diagnosi lo dice.
  @Test fun aLayerThatFallsBehindIsDetachedAndTheStatusSaysSo() {
    open()
    stroke(150f)
    assertEquals(WetInkStatus.Mode.ACTIVE, WetInkStatus.state.value.mode)
    fake.drawNow = false
    repeat(2) { row ->
      send(MotionEvent.ACTION_DOWN, 100f, 250f + row * 60f)
      send(MotionEvent.ACTION_MOVE, 200f, 250f + row * 60f)
      Thread.sleep(70)
      send(MotionEvent.ACTION_UP, 220f, 250f + row * 60f)
    }
    idle(500)
    assertFalse(sheet.wet.enabled)
    assertTrue(fake.released)
    assertNull(fake.view.parent)
    val status = WetInkStatus.state.value
    assertEquals(WetInkStatus.Mode.FELL_BACK, status.mode)
    assertTrue(status.lastMs >= 50)
    // Il foglio intanto disegna da sé, e nessun tratto è perso.
    assertEquals(3, sheet.page.strokes.size)
  }

  // Revisione 5: uno strato che smette di essere valido restituisce subito i tratti al foglio.
  @Test fun anInvalidLayerGivesBackItsStrokesWhenThePenComesDown() {
    open()
    stroke(150f)
    assertEquals(1, sheet.wet.pending.size)
    fake.isValid = false
    send(MotionEvent.ACTION_DOWN, 100f, 300f)
    assertTrue(sheet.wet.pending.isEmpty())
  }

  // Revisione 7: la superficie rifatta dal sistema restituisce i tratti al foglio.
  @Test fun aSurfaceResetGivesBackTheStrokes() {
    open()
    stroke(150f)
    assertEquals(1, sheet.wet.pending.size)
    fake.onReset?.invoke()
    assertTrue(sheet.wet.pending.isEmpty())
  }

  // Revisione 8: il foglio che smette di vedersi (una pagina sopra, una transizione) restituisce i tratti.
  @Test fun hidingTheSheetGivesBackTheStrokes() {
    open()
    stroke(150f)
    assertEquals(1, sheet.wet.pending.size)
    sheet.onVisibilityAggregated(false)
    assertTrue(sheet.wet.pending.isEmpty())
  }

  // Revisione 4: i pezzi della gomma non si ricostruiscono a ogni fotogramma.
  @Test fun erasedPiecesKeepTheirGeometryBetweenFrames() {
    val lines = List(30) { row ->
      PenStroke("l$row", Brush.MONOLINE, width = 3f, points = InkPoints.Builder().apply {
        for (i in 0..40) add(100f + i * 20f, 100f + row * 20f, i * 5, .5f)
      }.build())
    }
    open(NotePage(strokes = lines), NotebookTools(selected = EditorTool.ERASER, wholeStroke = false, eraserRadius = 8f))
    val frame = Bitmap.createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    send(MotionEvent.ACTION_DOWN, 500f, 80f)
    send(MotionEvent.ACTION_MOVE, 500f, 720f)
    sheet.draw(Canvas(frame))
    val afterFirst = sheet.inkGeometryBuilds
    sheet.draw(Canvas(frame))
    assertEquals(afterFirst, sheet.inkGeometryBuilds)
  }

  // Revisione 10: una pagina cambiata a metà di una gomma lunghissima conserva tutto quello che è sparito.
  @Test fun aPageChangeDuringAVeryLongEraserGestureKeepsWhatAlreadyDisappeared() {
    fun vertical(id: String, x: Float, from: Float = 100f, to: Float = 700f) = PenStroke(id, Brush.MONOLINE, width = 3f,
      points = InkPoints.Builder().apply { for (i in 0..30) add(x, from + (to - from) * i / 30, i * 5, .5f) }.build())
    val page = NotePage(strokes = listOf(vertical("early", 200f), vertical("middle", 800f)))
    open(page, NotebookTools(selected = EditorTool.ERASER, wholeStroke = true, eraserRadius = 10f))
    send(MotionEvent.ACTION_DOWN, 150f, 300f, step = 1)
    send(MotionEvent.ACTION_MOVE, 400f, 300f, step = 1)
    for (i in 0 until 8300) send(MotionEvent.ACTION_MOVE, if (i % 2 == 0) 401f else 400f, 300f, step = 1)
    send(MotionEvent.ACTION_MOVE, 850f, 300f, step = 1)
    send(MotionEvent.ACTION_MOVE, 600f, 300f, step = 1)
    assertTrue(sheet.displayedStrokes().isEmpty())
    val synced = page.copy(strokes = page.strokes + vertical("arrived", 500f, 750f, 770f))
    sheet.bind(synced, sheet.tools, dark = false, paginated = false)
    send(MotionEvent.ACTION_MOVE, 610f, 300f, step = 1)
    send(MotionEvent.ACTION_UP, 610f, 300f, step = 1)
    assertEquals(listOf("arrived"), sheet.page.strokes.map { it.id })
  }

  // Revisione 11: al 75% gomma e lazo partono anche dal grigio.
  @Test fun eraserAndLassoCanStartOnTheGreyMargin() {
    val line = PenStroke("line", Brush.MONOLINE, width = 3f, points = InkPoints.Builder().apply {
      for (i in 0..40) add(100f + i * 20f, 400f, i * 5, .5f)
    }.build())
    open(NotePage(strokes = listOf(line)), NotebookTools(selected = EditorTool.ERASER, wholeStroke = false))
    sheet.restore(SheetPoint(540.0, 400.0), zoom = 0.5)
    val view = requireNotNull(sheet.transform)
    val y = view.toScreen(SheetPoint(0.0, 400.0)).y.toFloat()
    send(MotionEvent.ACTION_DOWN, 40f, y)
    send(MotionEvent.ACTION_MOVE, 300f, y)
    send(MotionEvent.ACTION_UP, 300f, y)
    assertEquals(1, edits.size)
    assertNotEquals(listOf(line), sheet.page.strokes)
    sheet.bind(NotePage(id = sheet.page.id, strokes = listOf(line)), NotebookTools(selected = EditorTool.LASSO), false, false)
    send(MotionEvent.ACTION_DOWN, 40f, y - 60f)
    send(MotionEvent.ACTION_MOVE, 1060f, y - 60f)
    send(MotionEvent.ACTION_MOVE, 1060f, y + 60f)
    send(MotionEvent.ACTION_MOVE, 40f, y + 60f)
    send(MotionEvent.ACTION_UP, 40f, y + 60f)
    assertEquals(setOf("line"), sheet.selectedObjects()?.first)
  }
}
