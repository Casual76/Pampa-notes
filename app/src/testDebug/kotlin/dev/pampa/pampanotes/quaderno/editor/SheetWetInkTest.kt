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
import dev.pampa.pampanotes.quaderno.ink.WetGuard
import dev.pampa.pampanotes.quaderno.ink.WetInkStatus
import dev.pampa.pampanotes.quaderno.ink.WetToken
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

  @Test fun publishedSamplesRemainImmutableAcrossGrowthAndTheFinalStrokeIsCompact() {
    open(tools = pen.copy(shapes = false))
    send(MotionEvent.ACTION_DOWN, 40f, 150f)
    send(MotionEvent.ACTION_MOVE, 45f, 154f)
    val early = requireNotNull(sheet.wet.currentWet).committed().points
    assertNotSame(early, early.compacted())
    val frozen = early.compacted()
    for (i in 1..70) send(MotionEvent.ACTION_MOVE, 45f + i, 154f + i % 5)
    send(MotionEvent.ACTION_UP, 119f, 153f)
    val stroke = edits.single().strokes.single()
    assertEquals(73, stroke.points.size)
    assertSame(stroke.points, stroke.points.compacted())
    assertEquals(frozen, early)
    assertThrows(IndexOutOfBoundsException::class.java) { early.x(2) }
    assertEquals(119f, stroke.points.x(72), .01f)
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

  @Test fun aShapeAbandonedOnlyInTheLastSampleRedrawsTheEntireOriginal() {
    val layer = Bitmap.createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    val reference = Bitmap.createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    try {
      open(tools = pen.copy(shapes = true), pixels = layer)
      // First point, midpoint and the beginning of the usual damage rectangle agree by chance.
      for (i in 0..30) {
        val y = if (i == 0 || i == 11 || i == 22 || i == 30) 300f else 306f
        send(if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE, 100f + 20 * i, y)
      }
      idle(560)
      val aligned = requireNotNull(sheet.wet.currentWet)
      assertEquals(300f, aligned.committed().points.y(5), .01f)
      send(MotionEvent.ACTION_UP, 710f, 340f)
      val raw = sheet.page.strokes.single()
      assertEquals(306f, raw.points.y(5), .01f)
      assertTrue(requireNotNull(fake.retained.last().stroke).generation > aligned.generation)
      NotebookInkRenderer().drawLive(Canvas(reference), raw, sheet.screenMatrix(), false)
      var mismatched = 0
      for (x in 140..475) for (y in 290..315) {
        if (kotlin.math.abs(Color.alpha(reference.getPixel(x, y)) - Color.alpha(layer.getPixel(x, y))) > 96) mismatched++
      }
      assertTrue("Unexpected straight pixels: $mismatched", mismatched < 10)
    } finally { layer.recycle(); reference.recycle() }
  }

  @Test fun theLastUncompactedFrameIsReleasedWhenHandingOffBeforeTheLift() {
    open(tools = pen.copy(shapes = false))
    for (i in 0..32) {
      send(if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE, 100f + i * 16, 200f + i % 2 * 18)
    }
    val last = WeakReference(requireNotNull(sheet.wet.currentWet).committed().points)
    sheet.wet.handoff()
    send(MotionEvent.ACTION_UP, 612f, 200f)
    idle(630)
    val saved = sheet.page.strokes.single().points
    assertEquals(33, saved.size)
    assertSame(saved, saved.compacted())
    awaitRelease(last)
  }

  @Test fun theTapePreviewIsReleasedAfterDrawingEvenWhenTheLastPositionRepeats() {
    open(tools = pen.copy(selected = EditorTool.TAPE, tapeStraight = false, tapeFitText = false))
    for (i in 0..32) {
      send(if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE, 100f + i * 16, 200f + i % 2 * 18)
    }
    val last = WeakReference(requireNotNull(sheet.liveStroke).points)
    val frame = Bitmap.createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    try { sheet.draw(Canvas(frame)) } finally { frame.recycle() }
    send(MotionEvent.ACTION_UP, 612f, 200f)
    val saved = sheet.page.strokes.single().points
    assertEquals(33, saved.size)
    assertSame(saved, saved.compacted())
    awaitRelease(last)
  }

  private fun awaitRelease(reference: WeakReference<InkPoints>) {
    repeat(5) {
      System.gc()
      if (reference.get() == null) return
      Thread.sleep(25)
    }
    assertNull("The renderer retained the untrimmed preview", reference.get())
  }

  @Test fun cancellationsWithoutACompletedStrokeDoNotLeaveTheQueueAllocatedForever() {
    open(tools = pen.copy(shapes = false))
    repeat(8) {
      send(MotionEvent.ACTION_DOWN, 100f, 200f)
      repeat(4) { i -> send(MotionEvent.ACTION_MOVE, 120f + 12 * i, 205f) }
      send(MotionEvent.ACTION_CANCEL, 160f, 205f)
    }
    assertTrue(sheet.page.strokes.isEmpty())
    assertTrue(sheet.wet.pending.isEmpty())
    assertTrue(fake.retained.isNotEmpty())
    idle(660)
    assertTrue("Retained tokens: ${fake.retained.size}", fake.retained.isEmpty())
    assertTrue(fake.clears > 0)
    stroke(280f)
    assertEquals(1, sheet.page.strokes.size)
    assertEquals(1, sheet.wet.pending.size)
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

  @Test fun atomicHandoffHidesWithoutShiftingSurfaceOrCancellingMidNextStroke() {
    open()
    fake.supportsAtomicHandoff = true
    fake.completeClearImmediately = false
    stroke(150f)
    assertEquals(1, sheet.wet.pending.size)

    // Fase 1: handoff atomico API 33+ usa commitTransactionOnDraw, mai translationX fuori schermo né clear anticipato.
    sheet.wet.handoff()
    assertEquals(1, fake.atomicHides)
    assertEquals(0f, fake.view.translationX, 0f)
    assertEquals(0f, fake.view.translationY, 0f)
    assertTrue(sheet.wet.pending.isEmpty())
    assertEquals("clear() non deve partire prima del commit HWUI SurfaceFlinger", 0, fake.clears)

    // Finché HWUI non conferma onCommitted, un tratto nuovo passa dal foglio (mai corsa con applyTransactionOnDraw).
    stroke(190f)
    assertTrue("Durante atomicHandoffEpoch i nuovi tratti devono passare dal foglio", sheet.wet.pending.isEmpty())
    assertEquals(2, sheet.page.strokes.size)

    // Fase 2: SurfaceFlinger conferma il commit HWUI -> avvia clear() GPU e attende fine ClearRequest.
    fake.commitAtomicHandoff()
    assertEquals(1, fake.clears)
    stroke(230f)
    assertTrue("Durante atomicClearingEpoch i nuovi tratti devono passare dal foglio (mai flash syncFence=null)", sheet.wet.pending.isEmpty())
    assertEquals(3, sheet.page.strokes.size)

    // Fine GPU ClearRequest -> lo strato è di nuovo pulito e pronto subito.
    fake.completeAtomicClear()
    idle(0)
    stroke(270f)
    assertEquals(1, sheet.wet.pending.size)
    assertEquals(0f, fake.view.translationX, 0f)

    // Paracadute ATOMIC_TIMEOUT_MS: se commitTransactionOnDraw non richiama mai onCommitted, lo strato si sblocca da solo.
    sheet.wet.handoff()
    assertEquals(2, fake.atomicHides)
    idle(300)
    assertEquals(2, fake.clears)
    stroke(310f)
    assertEquals(1, sheet.wet.pending.size)
  }

  @Test fun handoffMidStrokeFallsBackToSheetInvalidateAndNeverLosesCommittedStroke() {
    var invalidates = 0
    val tracked = object : NotebookSheet(context) {
      override fun invalidate() {
        invalidates++
        super.invalidate()
      }
    }
    tracked.wet.surfaceFactory = { _, scene -> FakeWetSurface(context, scene, null).also { fake = it } }
    activity.get().setContentView(android.widget.FrameLayout(activity.get()).apply {
      addView(tracked, android.widget.FrameLayout.LayoutParams(1080, 780))
    })
    idle(0)
    tracked.bind(NotePage(), pen, dark = false, paginated = false)
    tracked.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    tracked.layout(0, 0, 1080, 780)
    tracked.wet.attach()

    fun sendToTracked(action: Int, x: Float, y: Float) {
      time += 8
      if (action == MotionEvent.ACTION_DOWN) down = time
      val props = MotionEvent.PointerProperties().apply { id = 3; toolType = MotionEvent.TOOL_TYPE_STYLUS }
      val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .5f }
      val ev = MotionEvent.obtain(down, time, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
        InputDevice.SOURCE_STYLUS, 0)
      try { tracked.dispatchTouchEvent(ev) } finally { ev.recycle() }
    }

    sendToTracked(MotionEvent.ACTION_DOWN, 120f, 200f)
    sendToTracked(MotionEvent.ACTION_MOVE, 180f, 200f)
    assertTrue(tracked.wet.drawing)
    // Handoff forzato a metà tratto (es. rotazione/resize/surfaceReset): SheetTouch deve riallineare wet=false.
    tracked.wet.handoff()
    assertFalse(tracked.wet.drawing)
    invalidates = 0
    sendToTracked(MotionEvent.ACTION_MOVE, 260f, 200f)
    assertTrue("Dopo handoff a metà tratto MOVE deve invalidare il foglio", invalidates >= 1)
    val beforeUp = invalidates
    sendToTracked(MotionEvent.ACTION_UP, 300f, 200f)
    assertTrue("Dopo handoff a metà tratto UP deve invalidare il foglio", invalidates > beforeUp)
    assertEquals(1, tracked.page.strokes.size)
    assertTrue(tracked.wet.pending.isEmpty())
  }

  @Test fun immediateHandoffOnGuardFallbackDoesNotPostDeadFinishTokenAndInvalidatesSheet() {
    var invalidates = 0
    val tracked = object : NotebookSheet(context) {
      override fun invalidate() {
        invalidates++
        super.invalidate()
      }
    }
    tracked.wet.surfaceFactory = { _, scene -> FakeWetSurface(context, scene, null).also { fake = it } }
    activity.get().setContentView(android.widget.FrameLayout(activity.get()).apply {
      addView(tracked, android.widget.FrameLayout.LayoutParams(1080, 780))
    })
    idle(0)
    tracked.bind(NotePage(), pen, dark = false, paginated = false)
    tracked.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    tracked.layout(0, 0, 1080, 780)
    tracked.wet.attach()

    fun sendToTracked(action: Int, x: Float, y: Float) {
      time += 8
      if (action == MotionEvent.ACTION_DOWN) down = time
      val props = MotionEvent.PointerProperties().apply { id = 3; toolType = MotionEvent.TOOL_TYPE_STYLUS }
      val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .5f }
      val ev = MotionEvent.obtain(down, time, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
        InputDevice.SOURCE_STYLUS, 0)
      try { tracked.dispatchTouchEvent(ev) } finally { ev.recycle() }
    }

    fake.drawNow = false
    // Primo strike (sotto soglia 2): resta trattenuto con WetToken.FINISH.
    sendToTracked(MotionEvent.ACTION_DOWN, 100f, 200f)
    sendToTracked(MotionEvent.ACTION_MOVE, 200f, 200f)
    Thread.sleep(70)
    sendToTracked(MotionEvent.ACTION_UP, 220f, 200f)
    assertEquals(1, tracked.wet.guardStrikes)

    // Secondo strike -> WetGuard scatta FELL_BACK -> handoff immediato senza postare un WetToken.FINISH morto e con sheet.invalidate().
    val finishCountBefore = fake.retained.count { it.kind == dev.pampa.pampanotes.quaderno.ink.WetToken.FINISH }
    sendToTracked(MotionEvent.ACTION_DOWN, 100f, 280f)
    sendToTracked(MotionEvent.ACTION_MOVE, 200f, 280f)
    Thread.sleep(70)
    invalidates = 0
    sendToTracked(MotionEvent.ACTION_UP, 220f, 280f)
    assertEquals("Su immediateHandoff non va postato un WetToken.FINISH morto", finishCountBefore,
      fake.retained.count { it.kind == dev.pampa.pampanotes.quaderno.ink.WetToken.FINISH })
    assertTrue("Su immediateHandoff il foglio deve invalidarsi subito al sollevamento", invalidates >= 1)
    assertEquals(2, tracked.page.strokes.size)
    assertTrue(tracked.wet.pending.isEmpty())
  }

  @Test fun writingGuideWithNaNBaselineDoesNotInvalidateSheetOnEveryWetMove() {
    var invalidates = 0
    val tracked = object : NotebookSheet(context) {
      override fun invalidate() {
        invalidates++
        super.invalidate()
      }
    }
    tracked.wet.surfaceFactory = { _, scene -> FakeWetSurface(context, scene, null).also { fake = it } }
    activity.get().setContentView(android.widget.FrameLayout(activity.get()).apply {
      addView(tracked, android.widget.FrameLayout.LayoutParams(1080, 780))
    })
    idle(0)
    val penWithGuide = NotebookTools(pen = PenPreset(Brush.MONOLINE, Color.BLACK, 3f), writingGuide = true)
    tracked.bind(NotePage(), penWithGuide, dark = false, paginated = false)
    tracked.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    tracked.layout(0, 0, 1080, 780)
    tracked.wet.attach()

    fun sendToTracked(action: Int, x: Float, y: Float) {
      time += 8
      if (action == MotionEvent.ACTION_DOWN) down = time
      val props = MotionEvent.PointerProperties().apply { id = 3; toolType = MotionEvent.TOOL_TYPE_STYLUS }
      val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .5f }
      val ev = MotionEvent.obtain(down, time, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
        InputDevice.SOURCE_STYLUS, 0)
      try { tracked.dispatchTouchEvent(ev) } finally { ev.recycle() }
    }

    invalidates = 0
    // Punto / tratto corto che non forma una riga (toY resta NaN): zero invalidazioni inutili del foglio!
    sendToTracked(MotionEvent.ACTION_DOWN, 200f, 200f)
    for (i in 1..8) sendToTracked(MotionEvent.ACTION_MOVE, 200f + i * 2f, 200f)
    sendToTracked(MotionEvent.ACTION_UP, 218f, 200f)
    assertEquals("Con writingGuide attivo e toY==NaN i tratti wet non devono invalidare il foglio a ogni MOVE", 0, invalidates)
  }

  @Test fun wetStrokeCommitAndSaveBindAvoidSpuriousLayoutInvalidateAndPrematureHandoff() {
    var layouts = 0
    var invalidates = 0
    val tracked = object : NotebookSheet(context) {
      override fun requestLayout() {
        layouts++
        super.requestLayout()
      }
      override fun invalidate() {
        invalidates++
        super.invalidate()
      }
    }
    tracked.wet.surfaceFactory = { _, scene -> FakeWetSurface(context, scene, null).also { fake = it } }
    activity.get().setContentView(android.widget.FrameLayout(activity.get()).apply {
      addView(tracked, android.widget.FrameLayout.LayoutParams(1080, 780))
    })
    idle(0)
    tracked.bind(NotePage(), pen, dark = false, paginated = false)
    tracked.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    tracked.layout(0, 0, 1080, 780)
    tracked.wet.attach()

    fun sendToTracked(action: Int, x: Float, y: Float) {
      time += 8
      if (action == MotionEvent.ACTION_DOWN) down = time
      val props = MotionEvent.PointerProperties().apply {
        id = 3
        toolType = MotionEvent.TOOL_TYPE_STYLUS
      }
      val coords = MotionEvent.PointerCoords().apply {
        this.x = x; this.y = y; pressure = .5f
      }
      val event = MotionEvent.obtain(down, time, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
        InputDevice.SOURCE_STYLUS, 0)
      try { tracked.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    layouts = 0
    invalidates = 0
    sendToTracked(MotionEvent.ACTION_DOWN, 100f, 180f)
    for (i in 1..10) sendToTracked(MotionEvent.ACTION_MOVE, 100f + i * 20f, 180f)
    sendToTracked(MotionEvent.ACTION_UP, 320f, 180f)

    assertEquals("Un tratto wet non deve chiedere requestLayout()", 0, layouts)
    assertEquals("Un tratto wet senza guida non deve invalidare il foglio durante scrittura e rilascio", 0, invalidates)
    assertEquals(1, tracked.wet.pending.size)

    // Simula i due bind Compose provocati da SaveState.SAVING e SaveState.SAVED con una nuova List contenente lo stesso NotePage.
    val committedPage = tracked.page
    tracked.bind(listOf(committedPage), 0, pen, dark = false, paginated = false)
    tracked.bind(listOf(committedPage), 0, pen, dark = false, paginated = false)
    assertEquals("I bind di salvataggio con stessa istanza NotePage non devono chiedere layout", 0, layouts)
    assertEquals("I bind di salvataggio con stessa istanza NotePage non devono invalidare il foglio", 0, invalidates)
    assertEquals("I bind di salvataggio non devono provocare handoff prematuro", 1, tracked.wet.pending.size)
  }

  @Test fun externalWetHostAndHoverOverlayIsolateSurfaceViewAndAvoidSheetRedrawsOnHover() {
    var sheetInvalidates = 0
    var hoverInvalidates = 0
    val externalHost = android.widget.FrameLayout(context)
    val tracked = object : NotebookSheet(context) {
      override fun invalidate() {
        sheetInvalidates++
        super.invalidate()
      }
    }
    tracked.setWetHost(externalHost)
    tracked.onHoverInvalidate = { hoverInvalidates++ }
    tracked.wet.surfaceFactory = { _, scene -> FakeWetSurface(context, scene, null).also { fake = it } }
    activity.get().setContentView(android.widget.FrameLayout(activity.get()).apply {
      addView(externalHost, android.widget.FrameLayout.LayoutParams(1080, 780))
      addView(tracked, android.widget.FrameLayout.LayoutParams(1080, 780))
    })
    idle(0)
    tracked.bind(NotePage(), pen, dark = false, paginated = false)
    tracked.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    tracked.layout(0, 0, 1080, 780)
    tracked.wet.attach()

    assertSame("La SurfaceView bagnata deve stare nel contenitore esterno fuori dal backdrop vetro", externalHost, fake.view.parent)

    sheetInvalidates = 0
    hoverInvalidates = 0
    fun hover(action: Int, x: Float, y: Float) {
      time += 4
      val props = MotionEvent.PointerProperties().apply {
        id = 7
        toolType = MotionEvent.TOOL_TYPE_STYLUS
      }
      val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y }
      val ev = MotionEvent.obtain(time, time, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
        InputDevice.SOURCE_STYLUS, 0)
      try { tracked.dispatchGenericMotionEvent(ev) } finally { ev.recycle() }
    }
    hover(MotionEvent.ACTION_HOVER_ENTER, 200f, 200f)
    // Micro-tremolio sub-pixel (< 0.75 dp): non deve nemmeno invalidare l'overlay hover.
    repeat(10) { hover(MotionEvent.ACTION_HOVER_MOVE, 200.2f, 200.1f) }
    assertEquals(1, hoverInvalidates)
    // Movimento reale S Pen: invalida solo l'overlay hover, mai NotebookSheet!
    for (i in 1..10) hover(MotionEvent.ACTION_HOVER_MOVE, 200f + i * 10f, 200f)
    hover(MotionEvent.ACTION_HOVER_EXIT, 300f, 200f)
    assertEquals("L'hover S Pen non deve mai invalidare NotebookSheet", 0, sheetInvalidates)
    assertTrue("L'overlay hover leggero deve essere stato invalidato", hoverInvalidates >= 12)
  }

  @Test fun interactingCallbackTurnsTrueDuringGesturesAndAlwaysReleasesOnCompletion() {
    open()
    val transitions = mutableListOf<Boolean>()
    sheet.onInteractingChange = { transitions += it }

    // Tratto penna puro sul front buffer: ZERO commutazioni di backdrop (evita ri-registrazioni a ogni sollevamento!).
    stroke(150f)
    assertEquals("Un tratto penna wet puro non deve commutare onInteractingChange", emptyList<Boolean>(), transitions)

    // Tratto evidenziatore (disegnato sul foglio, non wet): true su DOWN, false su UP.
    transitions.clear()
    sheet.bind(sheet.page, NotebookTools(selected = EditorTool.HIGHLIGHTER, writingGuide = false), dark = false, paginated = false)
    stroke(220f)
    assertEquals(listOf(true, false), transitions)
    sheet.bind(sheet.page, pen, dark = false, paginated = false)

    // Pinch a 2 dita + rilascio di 1 dito in pan + rilascio finale: resta true per tutto il gesto, poi false.
    transitions.clear()
    fun sendFingers(action: Int, pts: List<Pair<Int, Pair<Float, Float>>>) {
      time += 8
      if (action == MotionEvent.ACTION_DOWN) down = time
      val props = Array(pts.size) { i ->
        MotionEvent.PointerProperties().apply { id = pts[i].first; toolType = MotionEvent.TOOL_TYPE_FINGER }
      }
      val coords = Array(pts.size) { i ->
        MotionEvent.PointerCoords().apply { x = pts[i].second.first; y = pts[i].second.second; pressure = 1f }
      }
      val ev = MotionEvent.obtain(down, time, action, pts.size, props, coords, 0, 0, 1f, 1f, 0, 0,
        InputDevice.SOURCE_TOUCHSCREEN, 0)
      try { sheet.dispatchTouchEvent(ev) } finally { ev.recycle() }
    }
    sendFingers(MotionEvent.ACTION_DOWN, listOf(0 to (300f to 300f)))
    sendFingers(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
      listOf(0 to (300f to 300f), 1 to (500f to 300f)))
    sendFingers(MotionEvent.ACTION_MOVE, listOf(0 to (260f to 300f), 1 to (540f to 300f)))
    sendFingers(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
      listOf(0 to (260f to 300f), 1 to (540f to 300f)))
    sendFingers(MotionEvent.ACTION_MOVE, listOf(0 to (280f to 320f)))
    sendFingers(MotionEvent.ACTION_UP, listOf(0 to (280f to 320f)))
    assertEquals("Pinch 2 dita + pan post-pinch deve tenere frozen=true e rilasciarlo su UP", listOf(true, false), transitions)

    // Contagocce normale e interrotto dall'esterno (eyedropperActive = false a metà tocco).
    transitions.clear()
    sheet.eyedropperActive = true
    send(MotionEvent.ACTION_DOWN, 200f, 200f)
    send(MotionEvent.ACTION_UP, 200f, 200f)
    assertEquals(listOf(true, false), transitions)
    transitions.clear()
    send(MotionEvent.ACTION_DOWN, 200f, 200f)
    sheet.eyedropperActive = false
    assertEquals("Disattivare eyedropperActive a metà tocco deve rilasciare subito onInteractingChange", listOf(true, false), transitions)

    // Righello: true su drag, false su UP.
    transitions.clear()
    sheet.rulerVisible = true
    val r = requireNotNull(sheet.effectiveRuler)
    send(MotionEvent.ACTION_DOWN, r.cx.toFloat(), r.cy.toFloat())
    send(MotionEvent.ACTION_MOVE, r.cx.toFloat() + 30f, r.cy.toFloat())
    send(MotionEvent.ACTION_UP, r.cx.toFloat() + 30f, r.cy.toFloat())
    assertEquals(listOf(true, false), transitions)
  }

  @Test fun midStrokePauseBeforeFinalMicroMoveMeasuresOnlyInFlightLatency() {
    open()
    dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics.reset()
    send(MotionEvent.ACTION_DOWN, 100f, 200f)
    send(MotionEvent.ACTION_MOVE, 180f, 200f)
    val completed = fake.lastDrawnAt - fake.lastDrawnReceived
    assertEquals(fake.retained.last().receivedNanos, fake.lastDrawnReceived)
    Thread.sleep(45)
    // The test runner can stall even after this last MOVE. Compare the exact
    // interval on the surface, excluding the previous pause on an empty queue.
    fake.drawNow = false
    val index = fake.retained.size
    send(MotionEvent.ACTION_MOVE, 181f, 200f)
    send(MotionEvent.ACTION_UP, 181f, 200f)
    val first = fake.retained[index]
    val last = fake.retained.last()
    assertEquals(WetToken.DRAW, first.kind)
    assertEquals(WetToken.FINISH, last.kind)
    assertTrue(first.receivedNanos > fake.lastDrawnAt)
    val expected = maxOf(completed, last.receivedNanos - first.receivedNanos)
    val wetSummary = dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics.snapshot().wetInk
    assertEquals(1L, wetSummary.count)
    assertEquals(expected / 1_000_000.0, wetSummary.lastMs, 0.0)
    assertEquals(if (expected > WetGuard.LIMIT_NANOS) 1 else 0, sheet.wet.guardStrikes)
  }

  @Test fun slowMultiFrameGpuStallStillReportsFullBacklogAndTriggersWetGuard() {
    open()
    dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics.reset()

    // Variante A (stallo su token 1 + coda successiva + MOVE finale + UP):
    // Token 1 disegna subito (`drawNow=true`) ma resta bloccato prima di `presented()` (`presentNow=false`) mentre
    // token 2 e 3 entrano in coda (`drawNow=false`). Dopo 70 ms token 1 presenta davvero (`lastDrawnReceived != 0`)!
    fake.drawNow = true
    fake.presentNow = false
    send(MotionEvent.ACTION_DOWN, 100f, 200f)
    fake.drawNow = false
    send(MotionEvent.ACTION_MOVE, 150f, 200f)
    send(MotionEvent.ACTION_MOVE, 200f, 200f)
    Thread.sleep(70)
    fake.present()
    val presentedA = fake.lastDrawnReceived
    assertTrue("Token 1 deve aver aggiornato davvero scene.lastDrawn", presentedA != 0L)
    send(MotionEvent.ACTION_MOVE, 240f, 200f)
    send(MotionEvent.ACTION_UP, 240f, 200f)
    val afterA = dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics.snapshot().wetInk
    assertTrue("Variante A deve rilevare lo stallo GPU >= 55 ms (letto ${afterA.lastMs} ms)", afterA.lastMs >= 55.0)
    assertEquals(1, sheet.wet.guardStrikes)

    // Pulisce la coda in attesa prima del secondo tratto e resetta gli strike con 1 tratto veloce.
    fake.presentNow = true
    fake.drawNow = true
    fake.flush()
    stroke(250f)
    assertEquals(0, sheet.wet.guardStrikes)

    // Variante B (token 1 veloce, poi stallo di 70 ms su token 2+ in coda -> verifica `inFlight` via `nextPendingPosted`
    // indipendentemente da `completed`!):
    // Token 1 disegna ma presenta dopo 2 ms (veloce!), mentre token 2+3 sono già accodati e si bloccano per 70 ms.
    fake.drawNow = true
    fake.presentNow = false
    send(MotionEvent.ACTION_DOWN, 100f, 320f)
    fake.drawNow = false
    send(MotionEvent.ACTION_MOVE, 150f, 320f)
    send(MotionEvent.ACTION_MOVE, 200f, 320f)
    val beforeB = fake.lastDrawnReceived
    fake.present()
    val presentedB = fake.lastDrawnReceived
    assertNotEquals("Token 1 del secondo tratto deve aver aggiornato scene.lastDrawn", beforeB, presentedB)
    Thread.sleep(70)
    send(MotionEvent.ACTION_MOVE, 240f, 320f)
    send(MotionEvent.ACTION_UP, 240f, 320f)
    val afterB = dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics.snapshot().wetInk
    assertTrue("Variante B deve rilevare lo stallo inFlight via nextPendingPosted >= 55 ms (letto ${afterB.lastMs} ms)",
      afterB.lastMs >= 55.0)
    assertEquals(1, sheet.wet.guardStrikes)

    // Variante C (token 1 veloce + stallo di 70 ms su token 2 + UP diretto senza ulteriore MOVE -> secondo strike -> FELL_BACK):
    fake.presentNow = true
    fake.drawNow = true
    fake.flush()
    fake.presentNow = false
    send(MotionEvent.ACTION_DOWN, 100f, 400f)
    fake.drawNow = false
    send(MotionEvent.ACTION_MOVE, 150f, 400f)
    fake.present()
    Thread.sleep(70)
    send(MotionEvent.ACTION_UP, 150f, 400f)
    idle(500)
    val afterC = dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics.snapshot().wetInk
    assertTrue("Variante C deve rilevare lo stallo inFlight al sollevamento >= 55 ms (letto ${afterC.lastMs} ms)",
      afterC.lastMs >= 55.0)
    assertEquals(WetInkStatus.Mode.FELL_BACK, WetInkStatus.state.value.mode)
    assertFalse(sheet.wet.enabled)
  }
}
