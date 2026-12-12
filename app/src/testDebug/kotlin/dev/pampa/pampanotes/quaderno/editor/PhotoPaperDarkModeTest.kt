package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Canvas
import android.graphics.Color
import android.view.View.MeasureSpec
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Dark mode recolours the paper and the black or white ink on it, never a photo that is the page itself. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PhotoPaperDarkModeTest {
  private val photo = Asset("c".repeat(64), 1024, "image/png")
  private val black = PenStroke(brush = Brush.MONOLINE, color = Color.BLACK, width = 16f,
    points = InkPoints.Builder().apply {
      add(100f, 300f, 0)
      add(400f, 300f, 16)
    }.build())

  private fun pixel(page: NotePage, dark: Boolean): Int {
    val sheet = NotebookSheet(ApplicationProvider.getApplicationContext<Application>())
    sheet.bind(page, NotebookTools(), dark, paginated = true)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
    val screen = createBitmap(1080, 780)
    try {
      sheet.draw(Canvas(screen))
      val point = sheet.transform!!.toScreen(SheetPoint(250.0, 300.0))
      return screen.getPixel(point.x.toInt(), point.y.toInt())
    } finally {
      screen.recycle()
    }
  }

  private fun page(image: PageImage? = null) =
    NotePage(width = 595f, height = 842f, images = listOfNotNull(image), strokes = listOf(black))

  @Test fun inkOnAPhotoThatIsThePageKeepsItsColourInDarkMode() {
    val paper = PageImage(asset = photo, left = 0f, top = 0f, width = 595f, height = 842f, locked = true)
    assertEquals(Color.BLACK, pixel(page(paper), dark = true))
    assertEquals(Color.BLACK, pixel(page(paper), dark = false))
  }

  @Test fun plainPaperAndInlinePhotosStillFollowTheTheme() {
    assertEquals(Color.WHITE, pixel(page(), dark = true))
    assertEquals(Color.BLACK, pixel(page(), dark = false))
    // A photo the writer placed, even one as large as the page, stays a photo on themed paper.
    val inline = PageImage(asset = photo, left = 0f, top = 0f, width = 595f, height = 842f)
    assertEquals(Color.WHITE, pixel(page(inline), dark = true))
    val corner = PageImage(asset = photo, left = 50f, top = 50f, width = 300f, height = 200f, locked = true)
    assertEquals(Color.WHITE, pixel(page(corner), dark = true))
  }
}
