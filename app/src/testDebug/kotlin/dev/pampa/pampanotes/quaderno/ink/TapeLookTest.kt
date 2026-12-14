package dev.pampa.pampanotes.quaderno.ink

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import androidx.core.graphics.createBitmap
import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class TapeLookTest {
  private val lavender = 0xffdccff3.toInt()
  private fun strip(id: String = "nastro", color: Int = lavender, pattern: TapePattern = TapePattern.PLAIN,
    width: Float = 60f, vararg xy: Float = floatArrayOf(60f, 100f, 340f, 100f)) =
    PenStroke(id, Brush.TAPE, color, width, InkPoints.Builder().apply {
      for (i in xy.indices step 2) add(xy[i], xy[i + 1], i * 10)
    }.build(), tape = TapeStyle(pattern).takeUnless { it.isDefault })
  private val glyph = PenStroke("ink", Brush.MONOLINE, Color.BLACK, 6f, InkPoints.Builder().apply {
    add(100f, 92f, 0)
    add(300f, 108f, 50)
  }.build())

  private fun render(strokes: List<PenStroke>, reveal: Float = 0f, width: Int = 400, height: Int = 200,
    scale: Float = 1f, dark: Boolean = false): Bitmap {
    val bitmap = createBitmap(width, height)
    bitmap.eraseColor(if (dark) Color.BLACK else Color.WHITE)
    val matrix = Matrix().apply { setScale(scale, scale) }
    // The sheet's two passes: wash and ink before the text, then the tapes above it.
    val ink = NotebookInkRenderer()
    val canvas = Canvas(bitmap)
    ink.drawSnapshot(canvas, strokes, matrix, dark, deferTape = true, uncovered = { reveal })
    ink.foreground(canvas, matrix, dark, { reveal }, 1f / scale)
    return bitmap
  }

  private fun Bitmap.pixels(): IntArray = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

  @Test fun aCoveredStripIsOpaqueWithRoundedEndsAndAntialiasedEdges() {
    val bitmap = render(listOf(glyph, strip()))
    assertEquals(lavender, bitmap.getPixel(200, 100))
    assertEquals(lavender, bitmap.getPixel(120, 92))
    // The geometry is 30..370 by 70..130. The drawn strip reaches a little beyond its sides, but
    // its corners are round: 3 units out along an edge is tape, 6 out past a corner is paper.
    assertNotEquals(Color.WHITE, bitmap.getPixel(200, 67))
    assertNotEquals(Color.WHITE, bitmap.getPixel(27, 100))
    assertEquals(Color.WHITE, bitmap.getPixel(24, 64))
    assertEquals(Color.WHITE, bitmap.getPixel(375, 135))
    // The middle of each end is solid tape.
    assertEquals(lavender, bitmap.getPixel(34, 100))
    assertEquals(lavender, bitmap.getPixel(366, 100))
    // The edge has intermediate shades, and a faint line slightly darker than the fill.
    val column = (55..90).map { bitmap.getPixel(200, it) }.distinct()
    assertTrue("Edge $column", column.size >= 4)
    assertTrue(column.any { Color.red(it) < Color.red(lavender) - 8 })
  }

  @Test fun theEdgeIsTheSameEveryTimeAndDiffersBetweenStrips() {
    val first = render(listOf(strip())).pixels()
    assertArrayEquals(first, render(listOf(strip())).pixels())
    assertFalse(first.contentEquals(render(listOf(strip(id = "altro"))).pixels()))
  }

  @Test fun everyPatternInksOnlyInsideTheStrip() {
    for (pattern in TapePattern.entries.filter { it != TapePattern.PLAIN }) {
      val bitmap = render(listOf(strip(pattern = pattern)))
      var ink = 0
      for (x in 100..300) for (y in 85..115) if (bitmap.getPixel(x, y) != lavender) ink++
      assertTrue("$pattern inks $ink pixels", ink > 300)
      for (x in 0 until 400) for (y in listOf(0, 50, 150, 199)) {
        assertEquals("$pattern outside at ($x, $y)", Color.WHITE, bitmap.getPixel(x, y))
      }
    }
  }

  @Test fun uncoveredLeavesTheInkItsOwnColourUnderALightWashAndASoftOutline() {
    val open = render(listOf(glyph, strip(pattern = TapePattern.DOTS)), reveal = 1f)
    assertEquals(Color.BLACK, open.getPixel(200, 100))
    val wash = open.getPixel(200, 82)
    assertNotEquals(Color.WHITE, wash)
    assertTrue("Wash ${Integer.toHexString(wash)}", Color.red(wash) > 240 && Color.green(wash) > 232 && Color.blue(wash) > 245)
    // A soft outline: a darker core with lighter shades on both sides, no hard step from paper.
    val edge = (60..80).map { open.getPixel(200, it) }
    val darkest = edge.minBy { Color.red(it) + Color.green(it) + Color.blue(it) }
    assertTrue(Color.red(darkest) < 225)
    assertTrue(edge.distinct().size >= 5)
    // Halfway the strip still hides most of the ink, and covered again it hides all of it.
    val half = render(listOf(glyph, strip()), reveal = .5f).getPixel(200, 100)
    assertTrue(Color.red(half) in 60..200)
    assertEquals(lavender, render(listOf(glyph, strip()), reveal = 0f).getPixel(200, 100))
  }

  @Test fun anOldOrSamsungTapeKeepsItsColourAndDarkPaperDoesNotChangeIt() {
    val legacy = strip(color = 0xff167676.toInt())
    assertEquals(0xff167676.toInt(), render(listOf(legacy)).getPixel(200, 100))
    assertEquals(0xff167676.toInt(), render(listOf(legacy), dark = true).getPixel(200, 100))
    val translucent = strip(color = 0x40c15e1a)
    assertEquals(0xffc15e1a.toInt(), render(listOf(translucent)).getPixel(200, 100))
  }

  // A hair-thin covered strip has no body for an outline: dense thin tapes stay their own colour.
  @Test fun thinStripsStackedTogetherKeepAPlainColour() {
    val blue = 0xff2040c0.toInt()
    val stack = List(20) { i -> strip("t$i", blue, TapePattern.PLAIN, 2f, 60f, 100f + i, 340f, 100f + i) }
    val bitmap = render(stack)
    // Antialiased edges of one colour over the same colour may round by one level, no more.
    for (y in 104..114) {
      val pixel = bitmap.getPixel(200, y)
      assertTrue("Row $y: ${Integer.toHexString(pixel)}", listOf(Color::red, Color::green, Color::blue).all {
        kotlin.math.abs(it(pixel) - it(blue)) <= 2
      })
    }
  }

  // L2: the strip under the pen is shaped once per change of its points, not at every frame.
  @Test fun theTapeBeingDrawnIsShapedOncePerChange() {
    val renderer = NotebookInkRenderer()
    val canvas = Canvas(createBitmap(400, 200))
    val live = strip(pattern = TapePattern.DOTS)
    renderer.drawLive(canvas, live, Matrix(), false)
    renderer.drawLive(canvas, live, Matrix(), false)
    assertEquals(1, renderer.tapeBuilds)
    renderer.drawLive(canvas, live.copy(points = live.points.translated(1f, 0f)), Matrix(), false)
    assertEquals(2, renderer.tapeBuilds)
  }

  @Test fun diagonalAndRightToLeftTapesKeepUprightSquaresAndUprightPatterns() {
    // Diagonal tape (100, 100) -> (220, 220), width = 40 (r = 20): upright corners at (80, 80) and (240, 240).
    val diagonal = strip(id = "diag", width = 40f, xy = floatArrayOf(100f, 100f, 220f, 220f))
    val diagBmp = render(listOf(diagonal), width = 320, height = 320)
    assertEquals(lavender, diagBmp.getPixel(82, 82))
    assertEquals(lavender, diagBmp.getPixel(238, 238))
    // Old rotated 45° cap would reach 100 - 20*1.16*sqrt(2) ≈ 67 along X at y=100; upright ends near x=76.
    assertEquals(Color.WHITE, diagBmp.getPixel(70, 100))
    assertEquals(Color.WHITE, diagBmp.getPixel(220, 250))

    // Right-to-left tape with asymmetric HEARTS pattern stays upright (same orientation as left-to-right, not flipped 180°).
    val ltr = strip(id = "hearts", pattern = TapePattern.HEARTS, width = 60f, xy = floatArrayOf(60f, 100f, 340f, 100f))
    val rtl = strip(id = "hearts", pattern = TapePattern.HEARTS, width = 60f, xy = floatArrayOf(340f, 100f, 60f, 100f))
    val ltrBmp = render(listOf(ltr))
    val rtlBmp = render(listOf(rtl))
    // Compare top-half vs bottom-half heart ink density: hearts are wider in the top lobe, pointy at the bottom.
    fun topBottomRatio(bmp: Bitmap): Pair<Int, Int> {
      var top = 0
      var bottom = 0
      for (x in 100..300) {
        for (y in 84..99) if (bmp.getPixel(x, y) != lavender) top++
        for (y in 101..116) if (bmp.getPixel(x, y) != lavender) bottom++
      }
      return top to bottom
    }
    val (ltrTop, ltrBottom) = topBottomRatio(ltrBmp)
    val (rtlTop, rtlBottom) = topBottomRatio(rtlBmp)
    assertTrue("LTR hearts wider on top ($ltrTop vs $ltrBottom)", ltrTop > ltrBottom)
    assertTrue("RTL hearts must stay upright, not flip upside down ($rtlTop vs $rtlBottom)", rtlTop > rtlBottom)

    // Live draw skips roughen() waves while still covering the full upright square.
    val liveBmp = createBitmap(320, 320).apply { eraseColor(Color.WHITE) }
    NotebookInkRenderer().drawLive(Canvas(liveBmp), diagonal, Matrix(), false)
    assertEquals(lavender, liveBmp.getPixel(82, 82))
    assertEquals(lavender, liveBmp.getPixel(238, 238))
    assertEquals(Color.WHITE, liveBmp.getPixel(70, 100))
  }

  // L4: covered means covered: the drawn strip contains the square-ended geometry used to hit
  // and fit it, corners included.
  @Test fun theDrawnStripCoversItsWholeSquareEndedGeometry() {
    for (width in listOf(12f, 40f, 60f, 144f)) {
      val bitmap = render(listOf(strip(width = width, xy = *floatArrayOf(160f, 300f, 400f, 300f))), width = 600, height = 600)
      val r = width / 2
      for (x in listOf(160 - r, 400 + r)) for (y in listOf(300 - r, 300 + r)) {
        val px = (x + if (x < 280) .5f else -.5f).toInt()
        val py = (y + if (y < 300) .5f else -.5f).toInt()
        assertNotEquals("Corner ($px, $py) of a $width strip", Color.WHITE, bitmap.getPixel(px, py))
      }
    }
  }

  // M3: the PDF budget counts what a strip really draws: curve segments and pattern primitives.
  @Test fun theCostOfAStripIsWhatItDraws() {
    // Every use of the strip's outline costs its curve segments, every pattern call one primitive,
    // and a wave or zigzag row one segment per half period (well over ten across this strip).
    class Counting(private val outline: android.graphics.Path) : Canvas(createBitmap(600, 200)) {
      var outlineUses = 0
      var primitives = 0
      var rows = 0
      override fun drawPath(path: android.graphics.Path, paint: android.graphics.Paint) {
        if (path === outline) outlineUses++ else rows++
      }
      override fun clipPath(path: android.graphics.Path): Boolean {
        if (path === outline) outlineUses++
        return true
      }
      override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: android.graphics.Paint) { primitives++ }
      override fun drawLine(startX: Float, startY: Float, stopX: Float, stopY: Float, paint: android.graphics.Paint) {
        primitives++
      }
      override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: android.graphics.Paint) {
        primitives++
      }
    }
    for (pattern in TapePattern.entries) {
      val tape = strip(pattern = pattern, width = 40f, xy = *floatArrayOf(40f, 100f, 560f, 100f))
      val shape = TapeShape()
      val path = android.graphics.Path().also { shape.build(tape, it) }
      assertTrue(shape.segments > 50)
      val counting = Counting(path)
      TapeLook().draw(counting, tape, path, tape.color)
      val drawn = counting.outlineUses.toLong() * shape.segments + counting.primitives
      val estimate = TapeCost().operations(tape)
      assertEquals(if (pattern == TapePattern.PLAIN) 2 else 3, counting.outlineUses)
      if (counting.rows == 0) assertEquals("$pattern", drawn, estimate)
      else assertTrue("$pattern: $drawn + ${counting.rows} rows, $estimate estimated", estimate >= drawn + counting.rows * 10)
      assertTrue("$pattern costs far more than its two points", estimate > 100)
    }
  }

  @Test fun gallery() {
    val out = generateSequence(File(System.getProperty("user.dir")!!).absoluteFile) { it.parentFile }
      .firstOrNull { File(it, "settings.gradle").exists() }?.let { File(it, "build/tape-work/renders") } ?: return
    out.mkdirs()
    fun save(name: String, bitmap: Bitmap) = File(out, "$name.png").outputStream().use {
      bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
    }
    val writing = (0 until 9).map { i ->
      val x = 70f + i * 34f
      PenStroke("w$i", Brush.FOUNTAIN, 0xff1b1b1f.toInt(), 3.2f, InkPoints.Builder().apply {
        add(x, 230f, 0, .5f); add(x + 10f, 196f, 20, .7f); add(x + 20f, 230f, 40, .6f); add(x + 6f, 216f, 60, .5f)
      }.build())
    }
    val scribble = strip("blocco", TapePalette.colors[1], TapePattern.PLAIN, 56f,
      560f, 180f, 760f, 186f, 560f, 230f, 756f, 238f, 566f, 270f, 750f, 268f)
    val answer = strip("risposta", lavender, TapePattern.PLAIN, 54f, 70f, 212f, 380f, 214f)
    val scene = writing + PenStroke("q", Brush.FOUNTAIN, Color.BLACK, 3f, InkPoints.Builder().apply {
      add(560f, 170f, 0); add(600f, 280f, 30)
    }.build()) + answer + scribble
    save("scena-coperta", render(scene, 0f, 840, 320))
    save("scena-scoperta", render(scene, 1f, 840, 320))
    save("scena-a-meta", render(scene, .5f, 840, 320))
    val rows = TapePalette.presets.mapIndexed { i, (pattern, color) ->
      strip("p$i", color, pattern, 44f, 40f, 40f + i * 58f, 400f, 40f + i * 58f)
    }
    val galleryHeight = (40 + TapePalette.presets.size * 58).coerceAtLeast(560)
    save("motivi", render(rows, 0f, 440, galleryHeight))
    save("motivi-scoperti", render(rows, 1f, 440, galleryHeight))
    val colors = TapePalette.colors.mapIndexed { i, color ->
      strip("c$i", color, TapePattern.PLAIN, 36f, 40f, 34f + i * 50f, 300f, 34f + i * 50f)
    }
    save("colori", render(colors, 0f, 340, 520))
    save("zoom-2x", render(listOf(glyph, strip(pattern = TapePattern.WAVES)), 0f, 800, 400, 2f))
    save("zoom-2x-scoperto", render(listOf(glyph, strip(pattern = TapePattern.WAVES)), 1f, 800, 400, 2f))
    save("scuro", render(scene, 0f, 840, 320, dark = true))
    save("scuro-scoperto", render(scene, 1f, 840, 320, dark = true))
  }
}
