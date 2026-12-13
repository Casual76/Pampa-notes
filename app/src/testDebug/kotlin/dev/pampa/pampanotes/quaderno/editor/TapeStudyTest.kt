package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Canvas
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
class TapeStudyTest {
  private val sheet = NotebookSheet(ApplicationProvider.getApplicationContext<Application>())
  private val settings = NotebookTools(selected = EditorTool.TAPE)
  private val bitmap = createBitmap(1080, 780)
  private val canvas = Canvas(bitmap)
  private val first = PenStroke(id = "a", brush = Brush.TAPE, color = 0x003068be, width = 64f,
    points = InkPoints.Builder().apply { add(76f, 85f, 0); add(290f, 85f, 88) }.build())
  private val second = first.copy(id = "b", color = 0xffc15e1a.toInt(), points = first.points.translated(0f, 166f))
  private val original = NotePage(text = PageText("Onde sonore"), strokes = listOf(first, second))
  private var changes = 0
  private var time = 0L
  private var start = 0L

  init {
    sheet.onChange = { changes++ }
    bind()
  }

  private fun bind(page: NotePage = original, tools: NotebookTools = settings) {
    sheet.bind(page, tools, false, false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
  }

  private fun send(action: Int, x: Float, y: Float, pen: Boolean = false, button: Boolean = false) {
    val props = MotionEvent.PointerProperties().apply {
      id = 4
      toolType = if (pen) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER
    }
    val screen = sheet.transform!!.toScreen(SheetPoint(x.toDouble(), y.toDouble()))
    val coords = MotionEvent.PointerCoords().apply {
      this.x = screen.x.toFloat()
      this.y = screen.y.toFloat()
      pressure = .62f
    }
    time += 12
    if (action == MotionEvent.ACTION_DOWN) start = time
    val event = MotionEvent.obtain(start, time, action, 1, arrayOf(props), arrayOf(coords), 0,
      if (button) MotionEvent.BUTTON_STYLUS_PRIMARY else 0, 1f, 1f, 0, 0,
      if (pen) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }

  private fun tap(x: Float = 140f, y: Float = 85f, pen: Boolean = false, button: Boolean = false) {
    send(MotionEvent.ACTION_DOWN, x, y, pen, button)
    send(MotionEvent.ACTION_UP, x, y, pen, button)
  }

  // «Durata animazione» in the developer options; zero is what reduced motion looks like here.
  private fun animatorScale(value: Float) {
    android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
      .invoke(null, value)
  }

  // Covering and uncovering cross-fade: count once the strips have settled.
  private fun countTextPixels(): Int {
    ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    sheet.draw(canvas)
    var count = 0
    for (x in 69..255) for (y in 65..108) if (Color.red(bitmap.getPixel(x, y)) < 26) count++
    return count
  }

  @Test fun anImportedTapeCoversTypedTextAndTappingItIsNotAnEdit() {
    assertEquals(0, countTextPixels())
    assertEquals(0xff3068be.toInt(), bitmap.getPixel(110, 75))
    tap()
    assertTrue(sheet.study.isRevealed("a"))
    assertFalse(sheet.study.isRevealed("b"))
    assertTrue(countTextPixels() > 80)
    tap(pen = true)
    assertFalse(sheet.study.isRevealed("a"))
    assertEquals(0, countTextPixels())
    assertEquals(0, changes)
    assertSame(original, sheet.page)
  }

  @Test fun releaseBeyondSlopOrCancellationCannotRevealATape() {
    send(MotionEvent.ACTION_DOWN, 120f, 85f)
    send(MotionEvent.ACTION_MOVE, 190f, 85f)
    send(MotionEvent.ACTION_UP, 120f, 85f)
    send(MotionEvent.ACTION_DOWN, 120f, 85f, true)
    send(MotionEvent.ACTION_CANCEL, 120f, 85f, true)
    assertEquals(0, countTextPixels())
    assertEquals(0, changes)
  }

  @Test fun aTapWhileListeningRevealsOnlyTheAnswerAndNeverStartsAnotherTrack() {
    val linked = first.copy(audio = AudioAnchor("part", 80))
    val part = RecordingPart("part", Asset("b".repeat(64), 100, "audio/wav"), 5000)
    val note = NotebookDocument(pages = listOf(original.copy(strokes = listOf(linked))),
      recordings = listOf(Recording(parts = listOf(part))))
    bind(note.pages.single(), NotebookTools())
    sheet.listening.index = ListeningIndex(note)
    sheet.listening.onJump = { fail("Unexpected jump") }
    tap()
    assertTrue(sheet.study.isRevealed(first.id))
    assertEquals(0, changes)
  }

  @Test fun reviewResetsOnPageReplacementButSurvivesZoomAndColorChanges() {
    sheet.study.revealAll()
    assertTrue(sheet.study.isRevealed(first.id))
    assertTrue(sheet.study.isRevealed(second.id))
    sheet.restore(SheetPoint(265.0, 170.0), 2.0)
    tap(y = 251f)
    assertFalse(sheet.study.isRevealed(second.id))
    sheet.bind(sheet.page, settings.copy(tape = settings.tape.copy(width = 44f)), true, false)
    assertTrue(sheet.study.isRevealed(first.id))
    sheet.study.coverAll()
    assertFalse(sheet.study.isRevealed(first.id))
    sheet.study.revealAll()
    bind(original.copy(id = "other", strokes = listOf(first)))
    assertFalse(sheet.study.isRevealed(first.id))
    assertEquals(0, changes)
  }

  @Test fun tapeDrawsWithItsOwnColorAndWidthAndEraserOnlyTouchesTape() {
    val basis = first.copy(brush = Brush.MONOLINE, color = Color.BLACK, width = 3f)
    val page = original.copy(strokes = listOf(basis))
    val tools = settings.copy(tape = settings.tape.copy(color = 0xff309878.toInt(), width = 48f),
      eraseTapeOnly = true, tapeStraight = true)
    bind(page, tools)
    send(MotionEvent.ACTION_DOWN, 80f, 86f, true)
    send(MotionEvent.ACTION_MOVE, 127f, 103f, true)
    send(MotionEvent.ACTION_UP, 254f, 86f, true)
    val strip = sheet.page.strokes.last()
    assertEquals(Brush.TAPE, strip.brush)
    assertEquals(48f, strip.width, 0f)
    assertEquals(tools.tape.color, strip.color)
    assertEquals(86f, strip.points.y(1), 0f)
    assertEquals(1, changes)
    tap(pen = true, button = true)
    assertEquals(listOf(basis), sheet.page.strokes)
    assertEquals(2, changes)
    assertEquals(tools.pen, sheet.tools.pen)
    assertEquals(tools.marker, sheet.tools.marker)
  }

  @Test fun freeTapePreservesThePathAndAStylusDotOnBlankPaperIsARealMark() {
    bind(NotePage(), settings.copy(tapeStraight = false))
    send(MotionEvent.ACTION_DOWN, 80f, 86f, true)
    send(MotionEvent.ACTION_MOVE, 127f, 112f, true)
    send(MotionEvent.ACTION_UP, 254f, 86f, true)
    assertEquals(112f, sheet.page.strokes.single().points.y(1), 0f)
    tap(y = 207f, pen = true)
    assertEquals(1, sheet.page.strokes.last().points.size)
    assertEquals(2, changes)
  }

  @Test fun anOverlappingAnswerCanBeUncoveredAndCoveredAgainInOrder() {
    val overlay = second.copy(points = first.points)
    bind(original.copy(strokes = listOf(first, overlay)))
    tap()
    assertTrue(sheet.study.isRevealed(overlay.id))
    assertFalse(sheet.study.isRevealed(first.id))
    assertEquals(0, countTextPixels())
    tap()
    assertTrue(sheet.study.isRevealed(first.id))
    assertTrue(countTextPixels() > 80)
    tap()
    assertFalse(sheet.study.isRevealed(overlay.id))
    assertEquals(0, countTextPixels())
    assertEquals(0, changes)
  }

  @Test fun anIncidentalFingerBeforeOrDuringAReviewTapDoesNotCreateInk() {
    val index1 = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
    for (penFirst in listOf(true, false)) {
      sheet.study.coverAll()
      fun touch(action: Int, vararg pens: Boolean) {
        val props = Array(pens.size) { i -> MotionEvent.PointerProperties().apply {
          id = if (pens[i]) 3 else 6
          toolType = if (pens[i]) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER
        } }
        val coords = Array(pens.size) { i -> MotionEvent.PointerCoords().apply {
          x = if (pens[i]) 152f else 705f
          y = if (pens[i]) 86f else 375f
          pressure = .68f
        } }
        val event = MotionEvent.obtain(100L, 141L, action, props.size, props, coords, 0,
          0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
      }
      touch(MotionEvent.ACTION_DOWN, penFirst)
      touch(MotionEvent.ACTION_POINTER_DOWN or index1, penFirst, !penFirst)
      touch(MotionEvent.ACTION_MOVE, penFirst, !penFirst)
      touch(MotionEvent.ACTION_POINTER_UP or index1, penFirst, !penFirst)
      touch(MotionEvent.ACTION_UP, penFirst)
      assertEquals(0, changes)
      assertTrue(sheet.study.isRevealed("a"))
      assertSame(original, sheet.page)
    }
  }

  @Test fun aButtonArmedInHoverKeepsTemporaryErasePriorityWhenItsBitIsGoneAtContact() {
    fun hover(pressed: Boolean) {
      val props = MotionEvent.PointerProperties().apply {
        id = 4
        toolType = MotionEvent.TOOL_TYPE_STYLUS
      }
      val coords = MotionEvent.PointerCoords().apply { x = 140f; y = 85f }
      val e = MotionEvent.obtain(0, 1, MotionEvent.ACTION_HOVER_MOVE, 1, arrayOf(props), arrayOf(coords), 0,
        if (pressed) MotionEvent.BUTTON_STYLUS_PRIMARY else 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
      try { sheet.dispatchGenericMotionEvent(e) } finally { e.recycle() }
    }
    bind(tools = settings.copy(eraseTapeOnly = true))
    hover(false)
    hover(true)
    tap(pen = true)
    assertTrue(sheet.study.revealed.isEmpty())
    assertEquals(1, changes)
    assertEquals(listOf(second), sheet.page.strokes)
  }

  @Test fun reviewingWithAStylusDoesNotPauseFollowingOrChangePlaybackTime() {
    val part = RecordingPart("part", Asset("b".repeat(64), 100, "audio/wav"), 5000)
    val note = NotebookDocument(pages = listOf(original),
      recordings = listOf(Recording(parts = listOf(part))))
    var paused = 0
    sheet.listening.index = ListeningIndex(note)
    sheet.listening.onJump = { fail("Unexpected jump") }
    sheet.listening.onPan = { paused++ }
    tap(pen = true)
    bind(tools = settings.copy(drawWithFinger = true))
    tap()
    assertEquals(0, paused)
    assertEquals(0, changes)
    send(MotionEvent.ACTION_DOWN, 102f, 88f, true)
    send(MotionEvent.ACTION_MOVE, 441f, 88f, true)
    send(MotionEvent.ACTION_UP, 481f, 88f, true)
    assertTrue(paused > 0)
    assertEquals(1, changes)
  }

  @Test fun nextAnswerActuallyShowsAnOffCenterCurvedStripAtHighZoom() {
    val bend = first.copy(points = InkPoints.Builder().apply {
      add(100f, 100f, 0)
      add(900f, 100f, 100)
      add(900f, 900f, 200)
      add(900f, 920f, 300)
    }.build())
    bind(original.copy(strokes = listOf(bend)))
    sheet.restore(SheetPoint(300.0, 700.0), 8.0)
    sheet.study.next()
    val shown = sheet.visibleCenter()
    assertEquals(8.0, sheet.transform!!.zoom, 0.0)
    assertEquals(first.id, dev.pampa.pampanotes.core.quaderno.ink.StudyTape.hit(listOf(bend), shown))
    assertEquals(0, changes)
  }

  @Test fun uncoveringCrossFadesWithFluidMotionAndIsImmediateWithReducedMotion() {
    fun textPixelsNow(): Int {
      sheet.draw(canvas)
      var count = 0
      for (x in 69..255) for (y in 65..108) if (Color.red(bitmap.getPixel(x, y)) < 26) count++
      return count
    }
    val fully = run {
      tap()
      countTextPixels().also { tap(); countTextPixels() }
    }
    assertTrue(fully > 80)
    tap()
    assertTrue(sheet.study.isRevealed("a"))
    assertEquals(0, textPixelsNow())
    assertTrue(sheet.study.animating)
    ShadowSystemClock.advanceBy(Duration.ofMillis(90))
    val halfway = sheet.study.reveal("a")
    assertTrue("Halfway $halfway", halfway > .05f && halfway < .95f)
    ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    assertEquals(fully, textPixelsNow())
    assertFalse(sheet.study.animating)
    animatorScale(0f)
    try {
      tap()
      assertEquals(0f, sheet.study.reveal("a"), 0f)
      assertEquals(0, textPixelsNow())
      tap()
      assertEquals(fully, textPixelsNow())
    } finally { animatorScale(1f) }
    assertEquals(0, changes)
  }

  @Test fun fittingToTheTextCoversTheTypedLineOrTheHandwritingUnderTheStrip() {
    // The band of a typed line is its font's box, measured from the baseline.
    val layout = requireNotNull(sheet.editor.layout)
    val baseline = sheet.editor.totalPaddingTop + layout.getLineBaseline(0).toFloat()
    val font = sheet.editor.paint.fontMetricsInt
    val top = baseline + font.ascent
    val bottom = baseline + font.descent
    val fit = settings.copy(tapeFitText = true, tapePattern = TapePattern.DOTS)
    bind(original.copy(strokes = emptyList()), fit)
    val middle = (top + bottom) / 2
    send(MotionEvent.ACTION_DOWN, 30f, middle + 3f, true)
    send(MotionEvent.ACTION_MOVE, 120f, middle + 6f, true)
    send(MotionEvent.ACTION_UP, 200f, middle + 4f, true)
    val typed = sheet.page.strokes.single()
    assertEquals(TapeStyle(TapePattern.DOTS), typed.tape)
    assertEquals((bottom - top) * 1.24f, typed.width, .5f)
    assertEquals(middle, typed.points.y(0), .5f)
    assertEquals(typed.points.y(0), typed.points.y(1), 0f)
    // Handwriting on blank paper, covered in the middle only.
    val letters = List(4) { i ->
      PenStroke(id = "l$i", brush = Brush.FOUNTAIN, width = 4f, points = InkPoints.Builder().apply {
        add(400f + i * 30f, 402f, 0); add(412f + i * 30f, 438f, 20)
      }.build())
    }
    bind(NotePage(strokes = letters), fit.copy(tapeFit = TapeFit.MIDDLE, tapePattern = TapePattern.PLAIN))
    send(MotionEvent.ACTION_DOWN, 390f, 431f, true)
    send(MotionEvent.ACTION_UP, 520f, 433f, true)
    val written = sheet.page.strokes.last()
    assertNull(written.tape)
    assertEquals(420f, written.points.y(0), .5f)
    assertEquals(40f * .56f, written.width, .5f)
    // Away from any text the strip keeps the chosen width and place.
    send(MotionEvent.ACTION_DOWN, 600f, 650f, true)
    send(MotionEvent.ACTION_UP, 800f, 650f, true)
    val free = sheet.page.strokes.last()
    assertEquals(settings.tape.width, free.width, 0f)
    assertEquals(650f, free.points.y(0), 0f)
    assertNull(free.tape)
  }

  // H1: a strip out of view never reaches reveal(): its fade must still end, and the sheet stop redrawing.
  @Test fun revealingStripsOutsideTheViewSettlesAndStopsRedrawing() {
    val far = second.copy(id = "far", points = first.points.translated(0f, 1300f))
    bind(original.copy(strokes = listOf(first, far)))
    sheet.study.revealAll()
    ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    sheet.draw(canvas)
    sheet.draw(canvas)
    assertFalse(sheet.study.animating)
    sheet.study.coverAll()
    ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    sheet.draw(canvas)
    assertFalse(sheet.study.animating)
    assertEquals(0, changes)
  }

  // M2: the band is the font's, not the line box with its extra spacing or the photo under it.
  @Test fun fittingMeasuresTheGlyphsNotTheLineSpacingOrAPhotoBelow() {
    val value = "Prima riga\nSeconda riga\nTerza"
    val photoAt = value.indexOf('\n', 11)
    val page = NotePage(text = PageText(value, paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(lineSpacing = 150))),
      figures = listOf(TextFigure(photoAt, 300))))
    bind(page, settings.copy(tapeFitText = true))
    val layout = requireNotNull(sheet.editor.layout)
    val font = sheet.editor.paint.fontMetricsInt
    for (line in 0..1) {
      val baseline = sheet.editor.totalPaddingTop + layout.getLineBaseline(line).toFloat()
      val middle = baseline + (font.ascent + font.descent) / 2f
      send(MotionEvent.ACTION_DOWN, 30f, middle + 2f, true)
      send(MotionEvent.ACTION_UP, 160f, middle + 2f, true)
      val strip = sheet.page.strokes.last()
      assertEquals("Line $line", middle, strip.points.y(0), 1f)
      assertEquals("Line $line", (font.descent - font.ascent) * 1.24f, strip.width, 1f)
    }
  }
}
