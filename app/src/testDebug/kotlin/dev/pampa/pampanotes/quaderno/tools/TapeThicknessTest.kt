package dev.pampa.pampanotes.quaderno.tools

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.quaderno.ink.TapePalette
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TapeThicknessTest {
  private val context = ApplicationProvider.getApplicationContext<Application>()

  private fun saved(json: String): NotebookTools {
    context.getSharedPreferences("quaderno.ink", Context.MODE_PRIVATE).edit { putString("tools", json) }
    return ToolPreferences(context).load()
  }

  // Half a line, three quarters, a line and a bit of the standard ruled sheet (30 units).
  @Test fun theThreeThicknessesComeFromTheRuledLine() {
    assertEquals(listOf(15f, 22.5f, 36f), TapeThickness.entries.map { it.width })
    assertEquals(TapeThickness.THICK.width, NotebookTools().tape.width, 0f)
    assertEquals(TapeThickness.entries.map { it.width }, NotebookTools(EditorTool.TAPE).tipSizes)
  }

  // Older builds saved a free width and a fit mode: both become one of the three thicknesses,
  // and nothing else of the saved tools is lost.
  @Test fun olderPreferencesOpenAndSnapToTheNearestThickness() {
    val peach = 0xffffd6c2.toInt()
    fun old(width: Float, fit: String? = null, fitOn: Boolean = false) = saved(
      """{"guideStrength":74,"tape":{"brush":"TAPE","color":$peach,"width":$width}""" +
        (if (fit != null) ""","tapeFit":"$fit"""" else "") + (if (fitOn) ""","tapeFitText":true""" else "") + "}")
    for ((width, expected) in listOf(8f to TapeThickness.THIN, 23f to TapeThickness.MEDIUM,
      40f to TapeThickness.THICK, 144f to TapeThickness.THICK)) {
      val tools = old(width, fit = "FULL")
      assertEquals("$width", expected.width, tools.tape.width, 0f)
      assertEquals(74, tools.guideStrength)
      assertEquals(peach, tools.tape.color)
    }
    // With fitting on, the old mode said how much of the line to cover.
    assertEquals(TapeThickness.THIN.width, old(40f, "MIDDLE", fitOn = true).tape.width, 0f)
    assertEquals(TapeThickness.MEDIUM.width, old(40f, "TOP", fitOn = true).tape.width, 0f)
    assertEquals(TapeThickness.THICK.width, old(16f, "FULL", fitOn = true).tape.width, 0f)
    assertTrue(old(40f, "MIDDLE", fitOn = true).tapeFitText)
    assertEquals(TapeThickness.MEDIUM.width, old(22.5f, "BOGUS").tape.width, 0f)
  }

  // D61: the first tape is pastel yellow, first in the palette; a saved colour is kept.
  @Test fun theFirstTapeIsPastelYellowAndASavedColourStays() {
    val yellow = NotebookTools().tape.color
    assertEquals(TapePalette.colors.first(), yellow)
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(yellow, hsl)
    assertTrue("Hue ${hsl[0]}", hsl[0] in 40f..60f)
    assertTrue("Lightness ${hsl[2]}", hsl[2] > .78f)
    val lavender = 0xffdccff3.toInt()
    val tools = NotebookTools(EditorTool.TAPE, tape = NotebookTools().tape.copy(color = lavender))
    ToolPreferences(context).save(tools)
    assertEquals(lavender, ToolPreferences(context).load().tape.color)
  }

  // Review M4: FULL was the default, so old builds never wrote it. Fitting on with no mode is FULL.
  @Test fun theRealPayloadOfAFittedFullTapeBecomesThick() {
    val peach = 0xffffd6c2.toInt()
    val tools = saved("""{"tapeFitText":true,"tape":{"brush":"TAPE","color":$peach,"width":16.0}}""")
    assertEquals(TapeThickness.THICK.width, tools.tape.width, 0f)
    assertTrue(tools.tapeFitText)
    assertEquals(peach, tools.tape.color)
  }

  // The tape is always written, so a future change of the default never repaints a chosen tape.
  @Test fun theTapeIsSavedEvenWhenItIsTheDefault() {
    ToolPreferences(context).save(NotebookTools())
    val json = requireNotNull(context.getSharedPreferences("quaderno.ink", Context.MODE_PRIVATE).getString("tools", null))
    assertTrue(json, "\"tape\"" in json)
  }
}
