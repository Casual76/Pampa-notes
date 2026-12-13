package dev.pampa.pampanotes.quaderno.tools

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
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
}
