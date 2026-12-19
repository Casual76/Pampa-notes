package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.Crop
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class PhotoAlignmentTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()

  @Test fun markAndPhotoStayTogetherInThePreviewAndInTheFile() = runBlocking {
    photoAlignment(ApplicationProvider.getApplicationContext(), folder.root.resolve("alignment")) { it() }
  }

  @Test fun eachHandleMovesOnlyTheCorrespondingSourceEdges() {
    val crop = Crop(.127f, .1f, .921f, .823f)
    val raw = listOf(crop.left, crop.top, crop.right, crop.bottom)
    // In clockwise order, the edge affected by the visual left handle is left, bottom, right, top.
    for (q in 0..3) {
      val shown = cropToVisual(crop, q)
      assertEquals(crop, visualToCrop(shown, q, crop))
      listOf(shown.copy(left = shown.left + .05f), shown.copy(top = shown.top + .05f),
        shown.copy(right = shown.right - .05f), shown.copy(bottom = shown.bottom - .05f))
        .forEachIndexed { handle, visual ->
          val actual = visualToCrop(visual, q, crop)
          val result = listOf(actual.left, actual.top, actual.right, actual.bottom)
          val affected = (handle - q + 4) % 4
          for (edge in raw.indices) {
            if (edge != affected) assertEquals(raw[edge].toRawBits(), result[edge].toRawBits())
            else assertEquals(raw[edge] + if (edge < 2) .05f else -.05f, result[edge], 1e-6f)
          }
        }
    }
  }
}
