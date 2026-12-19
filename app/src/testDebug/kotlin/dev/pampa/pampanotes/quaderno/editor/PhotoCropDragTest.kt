package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.Crop
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w480dp-h800dp-mdpi")
class PhotoCropDragTest {
  @get:Rule val rule = createComposeRule()

  @Test fun verticalMotionLeavesTheOriginalPixelRowsAtNinetyDegrees() {
    val source = Crop(0f, .1f, .5f, 1f)
    val next = drag(source, 90f)
    assertTrue(next.toString(), next.left > .08f)
    assertEquals(source, next.copy(left = 0f))
  }

  @Test fun aVeryNarrowCropDoesNotGrowAlongTheUntouchedAxis() {
    val source = Crop(.45f, .1f, .47f, .9f)
    val next = drag(source, 0f)
    assertTrue(next.toString(), next.top > .18f)
    assertEquals(source, next.copy(top = .1f))
  }

  @Test fun theFirstContactChoosesTheHandleBeforeCrossingTheCentre() {
    val crop = mutableStateOf(Crop(.4f, .1f, .5f, .9f))
    val name = ApplicationProvider.getApplicationContext<Application>().getString(R.string.qn_crop)
    val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
    rule.setContent { CropArea(bitmap, crop.value, 90f, true) { crop.value = it } }
    val canvas = rule.onNodeWithContentDescription(name)
    canvas.performTouchInput {
      down(Offset(width * .1f, height * .4f))
      moveBy(Offset(0f, height * .06f))
      moveBy(Offset(0f, height * .015f))
      up()
    }
    val next = rule.runOnIdle { crop.value }
    assertTrue(next.toString(), next.left > .4f)
    assertEquals(.5f, next.right, 0f)
  }

  private fun drag(source: Crop, rotation: Float): Crop {
    val name = ApplicationProvider.getApplicationContext<Application>().getString(R.string.qn_crop)
    val crop = mutableStateOf(source)
    val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
    rule.setContent { CropArea(bitmap, crop.value, rotation, true) { crop.value = it } }
    val canvas = rule.onNodeWithContentDescription(name)
    val x = if (rotation == 0f) .47f else .89f
    canvas.performTouchInput { down(Offset(width * x, height * .11f)) }
    repeat(6) { canvas.performTouchInput { moveBy(Offset(0f, height * .05f)) } }
    canvas.performTouchInput { up() }
    return rule.runOnIdle { crop.value }
  }
}
