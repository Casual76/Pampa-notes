package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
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

  @Test fun marginRejectsRendererRequestForPhoto35ButKeepsItsPendingLoad() = runBlocking {
    val image = photo('a', 70f + 696f * 35).copy(left = 668f, width = 800f, height = 504f, rotation = 12f)
    val page = NotePage(width = S07.WIDTH, height = S07.HEIGHT, images = listOf(image))
    val sheet = NotebookSheet(app)
    val release = CompletableDeferred<Unit>()
    val cache = SheetBitmaps("margin", NotebookMedia(app, NotebookStore(folder.newFolder())), this,
      loadPhoto = { _, _, locked ->
        release.await()
        locked()
        Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
      })
    val target = Bitmap.createBitmap(400, 600, Bitmap.Config.ARGB_8888)
    try {
      sheet.onVisiblePages = { pages, prefetch -> cache.bindVisible(pages, prefetch, sheet = sheet) }
      sheet.bind(page, NotebookTools(), false, false)
      sheet.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY))
      sheet.layout(0, 0, 400, 600)
      val third = SheetPoint(800.0, S07.HEIGHT.toDouble() * 3 / 5)
      sheet.restore(third, 1.0)
      assertTrue(image.asset in sheet.wantedImageAssets)
      assertFalse(image.asset in sheet.visibleImageAssets)
      var requests = 0
      PaperRenderer().draw(Canvas(target), page, sheet.pageMatrix(), false) { asset, index ->
        requests++
        cache.get(sheet, asset, index, true)
      }
      assertEquals(1, requests)
      assertEquals(0L, cache.photoRequests)
      sheet.restore(SheetPoint(800.0, 24_500.0), 1.0)
      cache.get(sheet, image.asset, null, true)
      yield()
      assertEquals(1L, cache.photoRequests)
      sheet.restore(third, 1.0)
      assertEquals(0L, cache.photoCancellations)
      release.complete(Unit)
      coroutineContext.job.children.toList().joinAll()
      assertNotNull(cache.get(sheet, image.asset, null, false))
    } finally { target.recycle(); cache.dispose(); cache.pdf.dispose() }
  }

  @Test fun emptyCornerOfRotatedPhotoDoesNotCountAsVisible() {
    val image = photo('a', 325f).copy(left = 275f, width = 120f, height = 20f, rotation = -45f)
    val sheet = NotebookSheet(app)
    sheet.show(listOf(image))
    sheet.restore(SheetPoint(200.0, 200.0), 2.0)
    assertTrue(image.asset in sheet.wantedImageAssets)
    assertFalse(image.asset in sheet.loadableImageAssets)
    sheet.selection.select(setOf(image.id))
    assertTrue(image.asset in sheet.loadableImageAssets)
  }

  @Test fun failedPhotoRetriesOnceWhenReturningToItsPage() = runBlocking {
    val image = photo('a', 100f)
    val page = NotePage(images = listOf(image))
    val sheet = NotebookSheet(app)
    sheet.show(listOf(image))
    var attempts = 0
    val cache = SheetBitmaps("retry", NotebookMedia(app, NotebookStore(folder.newFolder())), this,
      loadPhoto = { _, _, locked ->
        locked()
        if (++attempts == 1) error("lettura interrotta")
        Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
      })
    var failures = 0
    cache.onFailure = { failures++ }
    try {
      cache.bind(page)
      cache.get(sheet, image.asset, null, true)
      coroutineContext.job.children.toList().joinAll()
      assertEquals(1, failures)
      repeat(3) {
        cache.bind(page)
        assertNull(cache.get(sheet, image.asset, null, true))
      }
      assertEquals(1L, cache.photoRequests)
      cache.bind(NotePage())
      cache.bind(page)
      cache.get(sheet, image.asset, null, true)
      coroutineContext.job.children.toList().joinAll()
      assertNotNull(cache.get(sheet, image.asset, null, false))
      assertEquals(1, failures)
      assertEquals(2L, cache.photoRequests)
      assertEquals(2, attempts)
    } finally { cache.dispose(); cache.pdf.dispose() }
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
      loadPhoto = { asset, _, locked ->
        started += asset
        if (asset == b.asset || asset == alsoA.asset) {
          try { ready.await() } catch (e: CancellationException) { cancelled += asset; throw e }
        }
        locked()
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

  @Test fun releasePublishesOnlyFinalGeometryAndKeepsSuspendedPhotoWhileSaving() = runBlocking {
    for (accept in listOf(true, false)) {
      val image = photo('a', 900f)
      val sheet = NotebookSheet(app)
      val resume = CompletableDeferred<Unit>()
      val cache = SheetBitmaps("release", NotebookMedia(app, NotebookStore(folder.newFolder())), this,
        loadPhoto = { _, _, locked ->
          resume.await()
          locked()
          Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        })
      val events = mutableListOf<String>()
      try {
        sheet.onVisiblePages = { pages, prefetch ->
          events += if (image.asset in sheet.visibleImageAssets) "visible" else "outside"
          cache.bindVisible(pages, prefetch, sheet = sheet)
        }
        sheet.show(listOf(image))
        sheet.commitPage = { _, next -> events += "commit"; if (accept) next else null }
        sheet.selection.select(setOf(image.id))
        sheet.selection.begin(Grip.MOVE, SheetPoint(200.0, 920.0))
        sheet.selection.drag(SheetPoint(200.0, 120.0))
        assertTrue(image.asset in sheet.visibleImageAssets)
        assertNull(cache.get(sheet, image.asset, null, allowLoad = true))
        yield()
        events.clear()
        sheet.selection.finish()
        assertEquals(listOf("commit", if (accept) "visible" else "outside"), events)
        assertEquals(accept, image.asset in sheet.visibleImageAssets)
        assertEquals(0L, cache.photoCancellations)
        resume.complete(Unit)
        coroutineContext.job.children.toList().joinAll()
        assertNotNull(cache.get(sheet, image.asset, null, allowLoad = false))
        assertEquals(1L, cache.photoRequests)
      } finally { cache.dispose(); cache.pdf.dispose() }
    }
  }

  @Test fun selectionKeepsOffscreenPhotoAvailableForPreviewUntilCleared() = runBlocking {
    val image = photo('a', 30f)
    val sheet = NotebookSheet(app)
    val cache = SheetBitmaps("selection", NotebookMedia(app, NotebookStore(folder.newFolder())), this,
      loadPhoto = { _, _, locked -> locked(); Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888) })
    try {
      sheet.onVisiblePages = { pages, prefetch -> cache.bindVisible(pages, prefetch, sheet = sheet) }
      sheet.show(listOf(image))
      sheet.selection.select(setOf(image.id))
      sheet.restore(SheetPoint(200.0, 2000.0), 1.0)
      assertTrue(sheet.visibleImageAssets.isEmpty())
      cache.get(sheet, image.asset, null, true)
      coroutineContext.job.children.toList().joinAll()
      assertNotNull(cache.get(sheet, image.asset, null, false))
      sheet.clearSelection()
      assertTrue(sheet.wantedImageAssets.isEmpty())
    } finally { cache.dispose(); cache.pdf.dispose() }
  }

  @Test fun twoThreeTwoPhotosSharePendingRequestsAndNativeResolution() = runBlocking {
    val a = photo('a', 240f)
    val b = photo('b', 160f)
    val c = photo('c', 410f)
    val sheet = NotebookSheet(app)
    val resume = CompletableDeferred<Unit>()
    val starts = mutableListOf<Pair<Asset, Int>>()
    val cache = SheetBitmaps("edges", NotebookMedia(app, NotebookStore(folder.newFolder())), this,
      maxBytes = 40 shl 20, loadPhoto = { asset, edge, locked ->
        starts += asset to edge
        resume.await()
        locked()
        Bitmap.createBitmap(800, 504, Bitmap.Config.ARGB_8888)
      })
    fun draw(y: Double, vararg photos: PageImage) {
      sheet.restore(SheetPoint(200.0, y), 1.0)
      assertEquals(photos.map { it.asset }.toSet(), sheet.visibleImageAssets)
      for (image in photos) cache.get(sheet, image.asset, null, true)
    }
    try {
      sheet.onVisiblePages = { pages, prefetch -> cache.bindVisible(pages, prefetch, sheet = sheet) }
      sheet.show(listOf(a, b, c))
      draw(200.0, a, b)
      yield()
      draw(220.0, a, b, c)
      yield()
      draw(410.0, a, c)
      yield()
      resume.complete(Unit)
      coroutineContext.job.children.toList().joinAll()
      draw(220.0, a, b, c)
      draw(410.0, a, c)
      coroutineContext.job.children.toList().joinAll()
      assertEquals(listOf(a.asset to 1280, b.asset to 1280, c.asset to 1024), starts)
      assertEquals(3L, cache.photoRequests)
      assertEquals(0L, cache.photoCancellations)
    } finally { cache.dispose(); cache.pdf.dispose() }
  }

  @Test fun oscillatingPinchRetainsQueuedPhotoAtViewportEdge() = runBlocking {
    val image = photo('a', 400f)
    val sheet = NotebookSheet(app)
    var starts = 0
    val resume = CompletableDeferred<Unit>()
    val cache = SheetBitmaps("pinch", NotebookMedia(app, NotebookStore(folder.newFolder())), this,
      loadPhoto = { _, _, locked ->
        starts++
        resume.await()
        locked()
        Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
      })
    try {
      sheet.onVisiblePages = { pages, prefetch -> cache.bindVisible(pages, prefetch, sheet = sheet) }
      sheet.show(listOf(image))
      val wanted = sheet.wantedImageAssets
      repeat(12) { i ->
        val inside = i % 2 == 0
        sheet.restore(SheetPoint(200.0, 200.0), if (inside) .99 else 1.01)
        assertEquals(inside, image.asset in sheet.visibleImageAssets)
        assertSame(wanted, sheet.wantedImageAssets)
        if (inside) cache.get(sheet, image.asset, null, true)
        yield()
      }
      resume.complete(Unit)
      coroutineContext.job.children.toList().joinAll()
      assertNotNull(cache.get(sheet, image.asset, null, false))
      assertEquals(1, starts)
      assertEquals(0L, cache.photoCancellations)
    } finally { cache.dispose(); cache.pdf.dispose() }
  }

  @Test fun decodePastMediaLockCompletesIntoCacheEvenAfterLongScroll() = runBlocking {
    val image = photo('a', 30f)
    val sheet = NotebookSheet(app)
    val resume = CompletableDeferred<Unit>()
    val cache = SheetBitmaps("locked", NotebookMedia(app, NotebookStore(folder.newFolder())), this,
      loadPhoto = { _, _, locked ->
        locked()
        resume.await()
        Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
      })
    try {
      sheet.onVisiblePages = { pages, prefetch -> cache.bindVisible(pages, prefetch, sheet = sheet) }
      sheet.show(listOf(image))
      cache.get(sheet, image.asset, null, true)
      yield()
      sheet.restore(SheetPoint(200.0, 2000.0), 1.0)
      assertTrue(sheet.wantedImageAssets.isEmpty())
      resume.complete(Unit)
      coroutineContext.job.children.toList().joinAll()
      sheet.restore(SheetPoint(200.0, 0.0), 1.0)
      assertNotNull(cache.get(sheet, image.asset, null, false))
      assertEquals(0L, cache.photoCancellations)
      assertEquals(1L, cache.photoRequests)
    } finally { cache.dispose(); cache.pdf.dispose() }
  }

  @Test fun cancellationAfterIoDecodeRecyclesUndeliveredBitmap() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val source = folder.newFile().apply { writeBytes(ByteArray(100)) }
    val asset = Asset(NotebookArchive.sha256(source), source.length(), "image/png")
    val page = NotePage(images = listOf(photo('a', 30f).copy(asset = asset)))
    val note = store.save(NotebookDocument(pages = listOf(page)), mapOf(asset.sha256 to source))
    val media = NotebookMedia(app, store)
    val produced = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
    val request = launch {
      val owner = coroutineContext.job
      media.photoBitmap(note.info.id, asset, 1280, onLocked = {}) { _, _, _ ->
        owner.cancel()
        produced
      }
      fail("La bitmap annullata non deve essere consegnata")
    }
    request.join()
    assertTrue(request.isCancelled)
    assertTrue(produced.isRecycled)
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
