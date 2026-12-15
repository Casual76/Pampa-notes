package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LongNotePhotosTest {
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private fun photo(key: Char, y: Float) = PageImage(asset = Asset(key.toString().repeat(64), 100, "image/png"),
    left = 60f, top = y, width = 280f, height = 40f)

  private fun NotebookSheet.show(images: List<PageImage>) {
    bind(NotePage(width = 400f, height = 3000f, images = images), NotebookTools(), false, false)
    val size = MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY)
    measure(size, size)
    layout(0, 0, 400, 400)
  }

  @Test fun rapidABCScrollCancelsSuspendedLoadsAndReusesAOnReturn() = runBlocking {
    val a = photo('a', 30f)
    val alsoA = photo('d', 200f)
    val b = photo('b', 1400f)
    val c = photo('c', 2800f)
    val sheet = NotebookSheet(app)
    val started = mutableListOf<Asset>()
    val cancelled = mutableListOf<Asset>()
    val completed = mutableListOf<Asset>()
    val ready = CompletableDeferred<Unit>()
    val cache = SheetBitmaps("abc", NotebookMedia(app, NotebookStore(folder.newFolder())), this,
      loadPhoto = { asset, _ ->
        started += asset
        if (asset == b.asset || asset == alsoA.asset) {
          try { ready.await() } catch (e: CancellationException) { cancelled += asset; throw e }
        }
        completed += asset
        Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
      })
    fun read(photo: PageImage, allowLoad: Boolean = true) = cache.get(sheet, photo.asset, null, allowLoad)
    try {
      sheet.onVisiblePages = { pages, prefetch -> cache.bindVisible(pages, prefetch, sheet = sheet) }
      sheet.show(listOf(a, alsoA, b, c))
      assertNull(read(a, allowLoad = false))
      assertNull(read(c))
      assertEquals(0L, cache.photoRequests)
      read(a)
      read(alsoA)
      yield()
      val first = requireNotNull(read(a))
      sheet.restore(SheetPoint(200.0, 1500.0), 1.0)
      read(b)
      yield()
      sheet.restore(SheetPoint(200.0, 3000.0), 1.0)
      read(c)
      yield()
      assertNotNull(read(c))
      assertEquals(listOf(alsoA.asset, b.asset), cancelled)
      assertEquals(listOf(a.asset, alsoA.asset, b.asset, c.asset), started)
      assertEquals(2L, cache.photoCancellations)
      assertEquals(listOf(a.asset, c.asset), completed)
      sheet.restore(SheetPoint(200.0, 0.0), 1.0)
      assertSame(first, read(a))
      assertNull(read(alsoA))
      ready.complete(Unit)
      coroutineContext.job.children.toList().joinAll()
      assertNotNull(read(alsoA))
      assertEquals(1, started.count { it == a.asset })
      assertEquals(2, started.count { it == alsoA.asset })
    } finally { cache.dispose(); cache.pdf.dispose() }
  }

  @Test fun rotatedCroppedAndLiftedCopiesTrackTheirActualBand() {
    val original = photo('a', 450f)
    val rotated = original.copy(id = "rotated", rotation = 90f, crop = original.crop.copy(left = .3f))
    val other = photo('b', 700f)
    val sheet = NotebookSheet(app)
    var visible = emptySet<Asset>()
    sheet.onVisiblePages = { _, _ -> visible = sheet.visibleImageAssets }
    sheet.show(listOf(original, rotated, other))
    assertEquals(setOf(original.asset), visible)
    sheet.selection.select(setOf(rotated.id, other.id))
    sheet.selection.begin(Grip.MOVE, SheetPoint(200.0, 500.0))
    sheet.selection.drag(SheetPoint(200.0, 900.0))
    assertTrue(visible.isEmpty())
    sheet.selection.drag(SheetPoint(200.0, 175.0))
    assertEquals(setOf(original.asset, other.asset), visible)
    sheet.selection.cancel()
    assertEquals(setOf(original.asset), visible)
    sheet.restore(SheetPoint(200.0, 650.0), 1.0)
    assertEquals(setOf(original.asset, other.asset), visible)
  }
}
