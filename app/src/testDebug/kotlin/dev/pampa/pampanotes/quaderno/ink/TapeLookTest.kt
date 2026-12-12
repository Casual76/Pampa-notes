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
  private val lavender = TapePalette.colors[0]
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
    // The square corner of the old tape is now paper.
    assertEquals(Color.WHITE, bitmap.getPixel(32, 72))
    assertEquals(Color.WHITE, bitmap.getPixel(367, 128))
    // The middle of each end is still covered.
    assertEquals(lavender, bitmap.getPixel(38, 100))
    assertEquals(lavender, bitmap.getPixel(362, 100))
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
    for (y in 104..114) assertEquals("Row $y", blue, bitmap.getPixel(200, y))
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
    save("motivi", render(rows, 0f, 440, 560))
    save("motivi-scoperti", render(rows, 1f, 440, 560))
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
