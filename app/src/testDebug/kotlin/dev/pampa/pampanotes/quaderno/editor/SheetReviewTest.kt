package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.PenPreset
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowClipboardManager

/** N1 · I punti della revisione indipendente, sul foglio vero attaccato a una finestra. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SheetReviewTest {
  private val context = ApplicationProvider.getApplicationContext<Application>()
  private val sheet = NotebookSheet(context)
  private val edits = mutableListOf<NotePage>()
  private val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup()
  private var time = 1000L
  private var down = 0L
  private val lasso = NotebookTools(selected = EditorTool.LASSO, lassoPartial = false, writingGuide = false)
  private val clipboard = context.getSystemService(ClipboardManager::class.java)

  init {
    sheet.onChange = { edits.add(it) }
  }

  @Before fun setupClipboard() {
    resetFileProviderCache()
  }

  @After fun close() {
    activity.pause().stop().destroy()
    InkClipboard.clear(context)
    val deadline = System.currentTimeMillis() + 5_000
    while (!InkClipboard.idle && System.currentTimeMillis() < deadline) Thread.sleep(5)
    resetFileProviderCache()
  }

  private fun resetFileProviderCache() {
    // Robolectric crea un nuovo cacheDir per ogni test, ma FileProvider.sCache resta statico nel sandbox.
    runCatching {
      val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
      cache.isAccessible = true
      (cache.get(null) as? MutableMap<*, *>)?.clear()
    }
  }

  private fun open(page: NotePage, tools: NotebookTools = lasso) {
    sheet.wet.surfaceFactory = { _, _ -> null }
    activity.get().setContentView(android.widget.FrameLayout(activity.get()).apply {
      addView(sheet, android.widget.FrameLayout.LayoutParams(1080, 780))
    })
    idle(0)
    sheet.bind(page, tools, dark = false, paginated = false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
  }

  private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

  /** Il lavoro in sottofondo (appunti, foto) arriva al thread principale. */
  private fun waitFor(what: String, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + 10_000
    while (!condition()) {
      assertTrue("in attesa: $what", System.currentTimeMillis() < deadline)
      Thread.sleep(5)
      idle(5)
    }
  }

  private class Touch(val id: Int, val x: Float, val y: Float, val stylus: Boolean, val major: Float = 8f,
    val tool: Int = if (stylus) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER)

  private fun event(action: Int, vararg touches: Touch, step: Long = 8, flags: Int = 0): MotionEvent {
    time += step
    if (action == MotionEvent.ACTION_DOWN) down = time
    val props = touches.map { touch ->
      MotionEvent.PointerProperties().apply {
        id = touch.id
        toolType = touch.tool
      }
    }.toTypedArray()
    val coords = touches.map { touch ->
      MotionEvent.PointerCoords().apply {
        x = touch.x
        y = touch.y
        pressure = .5f
        touchMajor = touch.major
        touchMinor = touch.major
      }
    }.toTypedArray()
    val source = if (touches.first().tool == MotionEvent.TOOL_TYPE_MOUSE) InputDevice.SOURCE_MOUSE
      else if (touches.any { it.stylus }) InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN
      else InputDevice.SOURCE_TOUCHSCREEN
    return MotionEvent.obtain(down, time, action, touches.size, props, coords, 0, 0, 1f, 1f, 0, 0, source, flags)
  }

  private fun dispatch(action: Int, vararg touches: Touch, step: Long = 8, flags: Int = 0) {
    val event = event(action, *touches, step = step, flags = flags)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }

  private fun send(action: Int, x: Float, y: Float, finger: Boolean = false, major: Float = 8f, step: Long = 8) =
    dispatch(action, Touch(2, x, y, !finger, major), step = step)

  private fun drag(from: ScreenPoint, to: ScreenPoint, steps: Int = 10, finger: Boolean = false, draw: Canvas? = null) {
    send(MotionEvent.ACTION_DOWN, from.x.toFloat(), from.y.toFloat(), finger = finger)
    for (i in 1..steps) {
      send(MotionEvent.ACTION_MOVE, (from.x + (to.x - from.x) * i / steps).toFloat(),
        (from.y + (to.y - from.y) * i / steps).toFloat(), finger = finger)
      draw?.let { sheet.draw(it) }
    }
    send(MotionEvent.ACTION_UP, to.x.toFloat(), to.y.toFloat(), finger = finger)
  }

  private fun line(id: String, x0: Float, y0: Float, x1: Float, y1: Float, width: Float = 4f, brush: Brush = Brush.MONOLINE,
    color: Int = Color.BLACK) = PenStroke(id, brush, color, width, InkPoints.Builder().apply {
      add(x0, y0, 0, .5f)
      add(x1, y1, 20, .5f)
    }.build())

  private fun select(left: Float, top: Float, right: Float, bottom: Float) {
    send(MotionEvent.ACTION_DOWN, left, top)
    send(MotionEvent.ACTION_MOVE, right, top)
    send(MotionEvent.ACTION_MOVE, right, bottom)
    send(MotionEvent.ACTION_MOVE, left, bottom)
    send(MotionEvent.ACTION_UP, left, bottom)
  }

  private fun center(): ScreenPoint {
    val outline = requireNotNull(sheet.selectionOutline())
    return ScreenPoint(outline.centerX().toDouble(), outline.centerY().toDouble())
  }

  private val photo = PageImage("photo", Asset("c".repeat(64), 1000, "image/png"), 600f, 150f, 120f, 80f)

  // H1 · Una foto che non si può copiare: il taglio la lascia dov'è, i tratti arrivano nell'altra nota, e il messaggio è
  // definitivo (mai «riprova»).
  @Test fun cuttingAPhotoThatCannotBeCopiedKeepsItAndThePasteBringsTheStrokes() {
    val note = NotebookDocument(pages = listOf(NotePage(strokes = listOf(line("a", 200f, 200f, 300f, 220f)),
      images = listOf(photo))))
    val first = NotebookSession(note) { saved, _ -> saved }
    sheet.commitPage = { before, edited -> first.editFrom(before, edited) }
    open(first.state.value.page)
    sheet.noteId = note.info.id
    sheet.onCopied = { entry -> InkClipboard.fill(context, entry) { _, _ -> throw IOException("non è su questo dispositivo") } }
    select(150f, 120f, 760f, 260f)
    assertEquals(setOf("a", "photo"), sheet.selectedObjects()?.first)
    assertTrue(sheet.copySelection(cut = true))
    val entry = requireNotNull(InkClipboard.entry)
    // The copy completes on a worker before the main thread applies the cut.
    waitFor("taglio applicato dopo la copia") { entry.settled && first.state.value.page.strokes.isEmpty() }
    // Il taglio toglie i tratti; la foto che non è partita resta nella nota di partenza.
    assertTrue(first.state.value.page.strokes.isEmpty())
    assertEquals(listOf("photo"), first.state.value.page.images.map { it.id })
    val second = NotebookSession(NotebookDocument(pages = listOf(NotePage()))) { saved, _ -> saved }
    val target = second.state.value.page
    val outcome = runBlocking {
      InkPaster(context.cacheDir).paste(InkClipboard.entry, second, target.id, SheetPoint(540.0, 700.0))
    }
    assertTrue("$outcome", outcome is InkPaster.Outcome.Pasted)
    outcome as InkPaster.Outcome.Pasted
    assertEquals(1, outcome.missingPhotos)
    assertEquals(1, second.state.value.page.strokes.size)
    assertTrue(second.state.value.page.images.isEmpty())
  }

  // Lotto J · Un taglio con foto finisce quando le foto sono copiate. Se nel frattempo gli appunti hanno altro, il taglio
  // non deve togliere i tratti: non sono più da nessuna parte.
  private fun cutWithSlowPhoto(meanwhile: (NotebookSession) -> Unit): NotebookSession {
    val note = NotebookDocument(pages = listOf(NotePage(strokes = listOf(line("a", 200f, 200f, 300f, 220f),
      line("b", 200f, 600f, 300f, 620f)), images = listOf(photo))))
    val session = NotebookSession(note) { saved, _ -> saved }
    sheet.commitPage = { before, edited -> session.editFrom(before, edited) }
    open(session.state.value.page)
    sheet.noteId = note.info.id
    val release = CountDownLatch(1)
    sheet.onCopied = { entry ->
      InkClipboard.fill(context, entry) { _, file ->
        release.await(5, TimeUnit.SECONDS)
        file.writeBytes(ByteArray(1000))
      }
    }
    select(150f, 120f, 760f, 260f)
    assertEquals(setOf("a", "photo"), sheet.selectedObjects()?.first)
    assertTrue(sheet.copySelection(cut = true))
    val cut = requireNotNull(InkClipboard.entry)
    meanwhile(session)
    release.countDown()
    // Completion becomes visible before its handlers have posted finishCut
    // to the main looper. Finish the transfer, then drain those callbacks.
    waitFor("taglio chiuso") { cut.settled && InkClipboard.idle }
    idle(0)
    return session
  }

  @Test fun aCutSupersededByANewCopyKeepsItsStrokes() {
    val session = cutWithSlowPhoto { s ->
      val other = requireNotNull(InkClip.capture(s.state.value.page, setOf("b")))
      InkClipboard.copy(context, s.noteId, other, null)
    }
    assertEquals(setOf("a", "b"), session.state.value.page.strokes.map { it.id }.toSet())
  }

  @Test fun aCutRevokedByTheLockKeepsItsStrokes() {
    val session = cutWithSlowPhoto { InkClipboard.clearAsync(context) }
    assertNull(InkClipboard.entry)
    assertEquals(setOf("a", "b"), session.state.value.page.strokes.map { it.id }.toSet())
  }

  // Lotto J · La PNG per le altre app non deve uscire senza una foto che il foglio non ha ancora decodificato.
  @Test fun theSystemImageNeverDropsAPhoto() {
    open(NotePage(strokes = listOf(line("a", 200f, 200f, 300f, 220f)), images = listOf(photo)))
    sheet.bitmap = { _, _ -> null } // foto non ancora in memoria (fuori vista, LRU, nota lunga)
    select(150f, 120f, 760f, 260f)
    assertEquals(setOf("a", "photo"), sheet.selectedObjects()?.first)
    clipboard.setPrimaryClip(ClipData.newPlainText("altro", "prima"))
    assertTrue(sheet.copySelection(cut = false))
    waitFor("appunti sistemati") { InkClipboard.idle }
    assertNotEquals("PNG senza la foto", "image/png", clipboard.primaryClip?.description?.getMimeType(0))
  }

  @Test fun changingTheTextClipboardPreventsBothTheCutAndALatePng() {
    val session = cutWithSlowPhoto {
      clipboard.setPrimaryClip(ClipData.newPlainText("prova", "nuovo"))
    }
    waitFor("completamento del PNG") { InkClipboard.idle }
    assertEquals("nuovo", clipboard.primaryClip?.getItemAt(0)?.text)
    assertFalse(InkClipboard.preferred(context))
    assertEquals(listOf("a", "b"), session.state.value.page.strokes.map { it.id })
    assertEquals(listOf(photo), session.state.value.page.images)
  }

  @Test fun aNewSelectionWithTheSameIdsDoesNotAuthorizeTheOldCut() {
    cutWithSlowPhoto {
      val old = sheet.selection.ids
      sheet.clearSelection()
      sheet.selection.select(old)
    }
    assertTrue(edits.isEmpty())
    assertEquals(setOf("a", photo.id), sheet.selection.ids)
  }

  @Test fun aPageWithTheSameIdButDifferentPhotosInvalidatesTheCut() {
    val moved = photo.copy(left = 450f)
    cutWithSlowPhoto { sheet.bind(sheet.page.copy(images = listOf(moved)), lasso, false, false) }
    assertEquals(listOf(moved), sheet.page.images)
    assertTrue(edits.isEmpty())
  }

  @Test fun aDifferentDocumentCannotCompleteACutOfTheSamePage() {
    cutWithSlowPhoto { sheet.noteId = "altra" }
    assertTrue(edits.isEmpty())
  }

  @Test fun aPhotoRevokedDuringTheCopyInvalidatesTheCut() {
    cutWithSlowPhoto { sheet.missingMedia = setOf(photo.asset.sha256) }
    assertTrue(edits.isEmpty())
  }

  @Test fun anExternalCopyDuringPngEncodingIsNeverOverwrittenOrCleared() {
    val content = requireNotNull(InkClip.capture(NotePage(images = listOf(photo)), setOf(photo.id)))
    val started = CountDownLatch(1)
    val resume = CountDownLatch(1)
    InkClipboard.copy(context, "n", content, {
      started.countDown()
      check(resume.await(5, TimeUnit.SECONDS))
      Bitmap.createBitmap(12, 8, Bitmap.Config.ARGB_8888)
    })
    try {
      assertTrue(started.await(5, TimeUnit.SECONDS))
      clipboard.setPrimaryClip(ClipData.newPlainText("prova", "ultima"))
    } finally { resume.countDown() }
    waitFor("PNG superato") { InkClipboard.idle }
    assertEquals("ultima", clipboard.primaryClip?.getItemAt(0)?.text)
    assertTrue(InkClipboard.directory(context).listFiles().isNullOrEmpty())
  }

  @Test fun shareNeverSilentlyOmitsThePhotoOrUsesAPlaceholder() {
    open(NotePage(strokes = listOf(line("a", 200f, 200f, 300f, 220f)), images = listOf(photo)))
    sheet.selection.select(setOf("a", photo.id))
    val render = sheet.captureSelectionBitmap()
    assertNull(runBlocking(Dispatchers.IO) { render?.invoke() })
    sheet.missingMedia = setOf(photo.asset.sha256)
    assertNull(sheet.captureSelectionBitmap())
    sheet.offersPicture = false
    assertNull(sheet.captureSelectionBitmap())
  }

  @Implements(ClipboardManager::class)
  class HiddenClipboard : ShadowClipboardManager() {
    var hidden = false
    var ignorePng = false
    var hideAfterPng = false
    var attempts = 0

    @Implementation override fun setPrimaryClip(clip: ClipData?) {
      if (clip?.description?.hasMimeType("image/png") == true) {
        attempts++
        if (ignorePng) return
        if (hideAfterPng) hidden = true
      }
      super.setPrimaryClip(clip)
    }

    @Implementation override fun getPrimaryClipDescription(): ClipDescription? =
      if (hidden) null else super.getPrimaryClipDescription()
  }

  @Test @Config(sdk = [34], shadows = [HiddenClipboard::class])
  fun silentlyIgnoredPngKeepsTheReservationAndWarnsThatTheCopyIsInternal() {
    val manager = Shadow.extract<HiddenClipboard>(clipboard)
    manager.ignorePng = true
    val notices = mutableListOf<Int>()
    sheet.onPictureNotice = { notices += it }
    open(NotePage(strokes = listOf(line("a", 200f, 200f, 300f, 220f))))
    sheet.selection.select(setOf("a"))
    assertTrue(sheet.copySelection(cut = false))
    waitFor("tentativo di pubblicazione") { InkClipboard.idle }
    assertEquals(1, manager.attempts)
    assertEquals("text/plain", clipboard.primaryClipDescription?.getMimeType(0))
    assertTrue(InkClipboard.preferred(context))
    assertEquals(listOf(R.string.qn_selection_internal_only), notices)
    assertTrue(InkClipboard.directory(context).listFiles().isNullOrEmpty())
    InkClipboard.clear(context)
    assertFalse(clipboard.hasPrimaryClip())
  }

  @Test @Config(sdk = [34], shadows = [HiddenClipboard::class])
  fun unconfirmedPngIsDeletedAndRevokedEvenIfTheDescriptionWasHiddenAfterWriting() {
    val manager = Shadow.extract<HiddenClipboard>(clipboard)
    manager.hideAfterPng = true
    val notices = mutableListOf<Int>()
    sheet.onPictureNotice = { notices += it }
    open(NotePage(strokes = listOf(line("a", 200f, 200f, 300f, 220f))))
    sheet.selection.select(setOf("a"))
    assertTrue(sheet.copySelection(cut = false))
    waitFor("esito non confermato") { InkClipboard.idle }
    assertEquals(1, manager.attempts)
    assertEquals(listOf(R.string.qn_selection_internal_only), notices)
    assertTrue(InkClipboard.directory(context).listFiles().isNullOrEmpty())
    InkClipboard.clearAsync(context)
    manager.hidden = false
    InkClipboard.retry(context)
    assertFalse(clipboard.hasPrimaryClip())
  }

  @Test @Config(sdk = [34], shadows = [HiddenClipboard::class])
  fun anUnreadableClipboardNeverAuthorizesACutAndRetryOnlyClearsOurOwnMarker() {
    val manager = Shadow.extract<HiddenClipboard>(clipboard)
    cutWithSlowPhoto { manager.hidden = true }
    waitFor("fine del taglio") { InkClipboard.idle }
    assertTrue(edits.isEmpty())
    assertFalse(InkClipboard.preferred(context))
    val original = requireNotNull(InkClipboard.entry).files.values.single()
    InkClipboard.clearAsync(context)
    waitFor("revoca senza focus") { InkClipboard.idle }
    assertFalse(original.exists())
    assertTrue(clipboard.hasPrimaryClip())
    manager.hidden = false
    InkClipboard.retry(context)
    assertFalse(clipboard.hasPrimaryClip())

    assertTrue(sheet.copySelection(cut = false))
    manager.hidden = true
    InkClipboard.clearAsync(context)
    clipboard.setPrimaryClip(ClipData.newPlainText("Quaderno", "altro"))
    manager.hidden = false
    InkClipboard.retry(context)
    assertEquals("altro", clipboard.primaryClip!!.getItemAt(0).text)
  }

  @Test fun revocationInOnCopiedPreventsEvenAnImmediateStrokeCut() {
    open(NotePage(strokes = listOf(line("a", 200f, 200f, 300f, 220f))))
    sheet.selection.select(setOf("a"))
    sheet.onCopied = { InkClipboard.clearAsync(context) }
    assertTrue(sheet.copySelection(cut = true))
    assertTrue(edits.isEmpty())
    assertNull(InkClipboard.entry)
    assertEquals(setOf("a"), sheet.selection.ids)
  }

  @Test fun detachingDuringCutWarnsAndLeavesACopyButNeverDeletes() {
    val notices = mutableListOf<Int>()
    sheet.onPictureNotice = { notices += it }
    val session = cutWithSlowPhoto {
      activity.get().setContentView(View(context))
    }
    waitFor("fine della copia interna") { InkClipboard.idle }
    assertEquals(listOf(R.string.qn_cut_copy_only), notices)
    assertTrue(requireNotNull(InkClipboard.entry).ready)
    assertEquals(listOf("a", "b"), session.state.value.page.strokes.map { it.id })
    assertTrue(edits.isEmpty())
  }

  @Test fun losingAndRegainingFocusDoesNotRestoreAPendingCut() {
    cutWithSlowPhoto {
      sheet.onWindowFocusChanged(false)
      sheet.onWindowFocusChanged(true)
    }
    assertTrue(edits.isEmpty())
  }

  @Test fun aTextCommandRevokesTheEntryEvenIfItsSystemCopyIsCleared() {
    lateinit var stale: InkClipboard.Entry
    cutWithSlowPhoto {
      stale = requireNotNull(InkClipboard.entry)
      clipboard.setPrimaryClip(ClipData.newPlainText("", "testo"))
      InkClipboard.copiedText()
      clipboard.clearPrimaryClip()
    }
    assertFalse(stale.isCurrent)
    assertTrue(stale.files.isEmpty())
    assertNull(InkClipboard.entry)
    assertTrue(edits.isEmpty())
  }

  @Test fun sessionRefusalDoesNotFallBackToARegularEdit() {
    val notices = mutableListOf<Int>()
    sheet.onPictureNotice = { notices += it }
    sheet.commitCut = { _, _ -> null }
    cutWithSlowPhoto {}
    assertTrue(edits.isEmpty())
    assertTrue(R.string.qn_cut_copy_only in notices)
  }

  @Test fun protectedEntriesCannotRenderOrShareAndAreUnusableAfterRevocation() {
    val page = NotePage(strokes = listOf(line("a", 200f, 200f, 300f, 220f)))
    open(page)
    sheet.selection.select(setOf("a"))
    sheet.offersPicture = false
    assertTrue(sheet.copySelection(cut = false))
    val entry = requireNotNull(InkClipboard.entry)
    assertTrue(entry.protectedNote)
    assertNull(sheet.captureSelectionBitmap())
    InkClipboard.publish(entry, { true }, { fail() }) { error("Non deve disegnare la selezione") }
    waitFor("copia protetta") { InkClipboard.idle }
    assertNotEquals("image/png", clipboard.primaryClipDescription?.getMimeType(0))
    InkClipboard.clearAsync(context)
    assertFalse(entry.isCurrent)
    assertFalse(InkClipboard.cutIfCurrent(entry) { fail(); false })
    assertTrue(InkClipboard.directory(context).listFiles().isNullOrEmpty())
  }

  private fun stripedPng(): ByteArray {
    val bitmap = Bitmap.createBitmap(12, 8, Bitmap.Config.ARGB_8888)
    try {
      bitmap.eraseColor(Color.RED)
      for (y in 0 until 8) for (x in 3 until 9) bitmap.setPixel(x, y, if (x < 6) Color.CYAN else Color.BLUE)
      return ByteArrayOutputStream().use {
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        it.toByteArray()
      }
    } finally { bitmap.recycle() }
  }

  @Config(sdk = [34]) // Robolectric rende disponibile il collegamento ImageDecoder per i file su API 34.
  @Test fun privatePhotosRenderEachCropWithoutCacheOrExcludedPixelsForBothCommands() {
    val bytes = stripedPng()
    val asset = photo.asset.copy(bytes = bytes.size.toLong())
    val first = photo.copy(asset = asset, left = 20f, crop = Crop(left = .25f, right = .5f))
    val second = first.copy(id = "altro", left = 160f, crop = Crop(left = .5f, right = .75f), rotation = 180f)
    open(NotePage(images = listOf(first, second)))
    sheet.selection.select(setOf(first.id, second.id))
    sheet.bitmap = { _, _ -> error("La LRU non serve alla resa") }
    val sources = mutableListOf<File>()
    sheet.copySelectionAsset = { _, _, file ->
      assertNotSame(Looper.getMainLooper(), Looper.myLooper())
      sources += file
      file.writeBytes(bytes)
    }
    fun verify(bitmap: Bitmap) {
      try {
        assertTrue(maxOf(bitmap.width, bitmap.height) <= 2048)
        assertEquals(Color.CYAN, bitmap.getPixel(bitmap.width / 4, bitmap.height / 2))
        assertEquals(Color.BLUE, bitmap.getPixel(bitmap.width * 3 / 4, bitmap.height / 2))
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
          bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
          assertFalse("Pixel esclusi nel PNG", row.any { Color.red(it) > Color.blue(it) })
        }
      } finally { bitmap.recycle() }
    }
    val render = requireNotNull(sheet.captureSelectionBitmap())
    verify(requireNotNull(runBlocking(Dispatchers.IO) { render() }))
    assertTrue(sources.none { it.exists() })
    assertTrue(sheet.copySelection(cut = false))
    waitFor("PNG pronto") { InkClipboard.idle }
    assertEquals("image/png", clipboard.primaryClipDescription?.getMimeType(0))
    val file = requireNotNull(InkClipboard.directory(context).listFiles()).single()
    val original = requireNotNull(InkClipboard.entry).files.values.single()
    assertFalse(original.startsWith(InkClipboard.directory(context)))
    verify(requireNotNull(BitmapFactory.decodeFile(file.path)))
    InkClipboard.clearAsync(context)
    waitFor("eliminazione dei file revocati") { InkClipboard.idle }
    assertFalse(original.exists())
    assertFalse(file.exists())
    assertNull(runBlocking(Dispatchers.IO) { render() })
  }

  @Test @Config(sdk = [34]) fun thePortionBeyondThePageNeverReappearsInTheSelection() {
    val bytes = stripedPng()
    val image = photo.copy(asset = photo.asset.copy(bytes = bytes.size.toLong()), left = -60f)
    open(NotePage(images = listOf(image)))
    sheet.selection.select(setOf(image.id))
    sheet.copySelectionAsset = { _, _, file -> file.writeBytes(bytes) }
    val render = requireNotNull(sheet.captureSelectionBitmap())
    val result = requireNotNull(runBlocking(Dispatchers.IO) { render() })
    try {
      assertEquals(Color.WHITE, result.getPixel(result.width / 3, result.height / 2))
      assertEquals(Color.BLUE, result.getPixel(result.width * 2 / 3, result.height / 2))
    } finally { result.recycle() }
  }

  @Config(sdk = [34])
  @Test fun oneEmptyCropRejectsTheEntirePngButKeepsTheOriginalAndCutsOnce() {
    val bytes = stripedPng()
    val full = photo.copy(asset = photo.asset.copy(bytes = bytes.size.toLong()))
    val empty = full.copy(id = "seconda", left = 100f, crop = Crop(left = .499f, right = .501f))
    open(NotePage(images = listOf(full, empty)))
    sheet.selection.select(setOf(full.id, empty.id))
    sheet.copySelectionAsset = { _, _, file -> file.writeBytes(bytes) }
    val render = requireNotNull(sheet.captureSelectionBitmap())
    assertNull(runBlocking(Dispatchers.IO) { render() })
    assertTrue(sheet.copySelection(cut = true))
    waitFor("taglio senza PNG") { InkClipboard.idle && edits.size == 1 }
    assertTrue(sheet.page.images.isEmpty())
    assertTrue(requireNotNull(InkClipboard.entry).ready)
    assertNotEquals("image/png", clipboard.primaryClipDescription?.getMimeType(0))
  }

  // L5 · Nella stessa nota le foto ci sono già: niente copie; un file degli appunti sparito è una foto mancante, detta.
  @Test fun pastingIntoTheSameNoteCopiesNothingAndALostFileIsAMissingPhoto() {
    val note = NotebookDocument(pages = listOf(NotePage(strokes = listOf(line("a", 200f, 200f, 300f, 220f)),
      images = listOf(photo))))
    val session = NotebookSession(note) { saved, _ -> saved }
    val content = requireNotNull(InkClip.capture(session.state.value.page, setOf("a", "photo")))
    val entry = InkClipboard.copy(context, note.info.id, content, null)
    InkClipboard.fill(context, entry) { _, file -> file.writeBytes(ByteArray(1000)) }
    waitFor("foto copiate") { entry.settled }
    val folder = File(context.cacheDir, "clipboard-paste")
    folder.deleteRecursively()
    val page = session.state.value.page
    val same = runBlocking { InkPaster(context.cacheDir).paste(entry, session, page.id, SheetPoint(540.0, 900.0)) }
    assertEquals(0, (same as InkPaster.Outcome.Pasted).missingPhotos)
    assertEquals(2, session.state.value.page.images.size)
    assertTrue(folder.listFiles().isNullOrEmpty())
    // Il sistema toglie la copia dalla cache: nell'altra nota la foto manca e lo si dice.
    entry.files.values.forEach { it.delete() }
    val other = NotebookSession(NotebookDocument(pages = listOf(NotePage()))) { saved, _ -> saved }
    val elsewhere = runBlocking {
      InkPaster(context.cacheDir).paste(entry, other, other.state.value.page.id, SheetPoint(540.0, 700.0))
    }
    assertEquals(1, (elsewhere as InkPaster.Outcome.Pasted).missingPhotos)
    assertEquals(1, other.state.value.page.strokes.size)
    assertTrue(folder.listFiles().isNullOrEmpty())
  }

  // L7 · Due copie ravvicinate della stessa foto: la seconda è pronta.
  @Test fun twoCopiesOfTheSamePhotoDoNotStealEachOthersFiles() {
    val page = NotePage(images = listOf(photo))
    val content = requireNotNull(InkClip.capture(page, setOf("photo")))
    val started = CountDownLatch(2)
    val firstGo = CountDownLatch(1)
    val secondGo = CountDownLatch(1)
    val firstDone = CountDownLatch(1)
    var calls = 0
    val copy: suspend (Asset, File) -> Unit = { _, file ->
      val call = synchronized(this) { ++calls }
      file.outputStream().use { output ->
        output.write(ByteArray(500))
        started.countDown()
        (if (call == 1) firstGo else secondGo).await(5, TimeUnit.SECONDS)
        output.write(ByteArray(500))
      }
    }
    val first = InkClipboard.copy(context, "n", content, null)
    InkClipboard.fill(context, first) { asset, file ->
      try { copy(asset, file) } finally { firstDone.countDown() }
    }
    waitFor("la prima copia è partita") { started.count == 1L }
    val second = InkClipboard.copy(context, "n", content, null)
    InkClipboard.fill(context, second, copy)
    assertTrue(started.await(5, TimeUnit.SECONDS))
    firstGo.countDown()
    assertTrue(firstDone.await(5, TimeUnit.SECONDS))
    secondGo.countDown()
    waitFor("seconda copia") { second.settled }
    assertTrue(second.ready)
    assertEquals(1000L, second.files.values.single().length())
  }

  // M1 · Una sottolineatura lunga e sottile e una selezione piccola si spostano prendendole dentro.
  @Test fun thinAndSmallSelectionsMoveFromTheInside() {
    open(NotePage(strokes = listOf(line("thin", 200f, 300f, 500f, 300f, width = 6f), line("small", 700f, 300f, 726f, 326f))))
    select(180f, 280f, 520f, 320f)
    assertEquals(setOf("thin"), sheet.selectedObjects()?.first)
    assertEquals(Grip.MOVE, sheet.gripAt(center()))
    assertNull(sheet.gripCenter(Grip.TOP))
    assertNull(sheet.gripCenter(Grip.BOTTOM))
    select(690f, 290f, 740f, 340f)
    assertEquals(setOf("small"), sheet.selectedObjects()?.first)
    assertEquals(Grip.MOVE, sheet.gripAt(center()))
    // Gli angoli si prendono da fuori.
    val corner = requireNotNull(sheet.gripCenter(Grip.BOTTOM_RIGHT))
    assertEquals(Grip.BOTTOM_RIGHT, sheet.gripAt(ScreenPoint(corner.x + 10, corner.y + 10)))
  }

  // M2 · Ruotata in cima al foglio, una riga lunga resta sulla carta, già durante il gesto.
  @Test fun theRotateHandleKeepsTheSelectionOnTheSheet() {
    open(NotePage(strokes = listOf(line("long", 100f, 30f, 700f, 30f))))
    select(80f, 10f, 720f, 50f)
    assertEquals(setOf("long"), sheet.selectedObjects()?.first)
    val rotate = requireNotNull(sheet.gripCenter(Grip.ROTATE))
    val (_, area) = requireNotNull(sheet.selectedObjects())
    val pivot = requireNotNull(sheet.transform).toScreen(SheetPoint(area.centerX().toDouble(), area.centerY().toDouble()))
    val radius = kotlin.math.hypot(rotate.x - pivot.x, rotate.y - pivot.y)
    // Un quarto di giro in senso orario: dalla maniglia sotto il centro verso sinistra.
    send(MotionEvent.ACTION_DOWN, rotate.x.toFloat(), rotate.y.toFloat())
    for (i in 1..10) {
      val angle = Math.PI / 2 + Math.PI / 2 * i / 10
      send(MotionEvent.ACTION_MOVE, (pivot.x + radius * kotlin.math.cos(angle)).toFloat(),
        (pivot.y + radius * kotlin.math.sin(angle)).toFloat())
    }
    val outline = requireNotNull(sheet.selectionOutline())
    assertTrue("durante il gesto: $outline", outline.top >= -.5f)
    send(MotionEvent.ACTION_UP, (pivot.x - radius).toFloat(), pivot.y.toFloat())
    assertEquals(1, edits.size)
    val turned = sheet.page.strokes.single()
    for (i in 0 until turned.points.size) {
      assertTrue(turned.points.y(i) - turned.width / 2 >= -1e-3f)
      assertEquals(400f, turned.points.x(i), 1f)
    }
    assertEquals(outline.top, requireNotNull(sheet.selectionOutline()).top, 1.5f)
  }

  // M3 · Un tocco fermo (col tremolio della penna) dentro o su un angolo non modifica niente.
  @Test fun aStillTapOnTheSelectionChangesNothing() {
    open(NotePage(strokes = listOf(line("d", 200f, 200f, 400f, 400f))))
    select(150f, 150f, 450f, 450f)
    val before = sheet.page
    val inside = center()
    send(MotionEvent.ACTION_DOWN, inside.x.toFloat(), inside.y.toFloat())
    send(MotionEvent.ACTION_MOVE, inside.x.toFloat() + .3f, inside.y.toFloat() + .2f)
    send(MotionEvent.ACTION_UP, inside.x.toFloat() + .3f, inside.y.toFloat() + .2f)
    val corner = requireNotNull(sheet.gripCenter(Grip.BOTTOM_RIGHT))
    send(MotionEvent.ACTION_DOWN, corner.x.toFloat(), corner.y.toFloat())
    send(MotionEvent.ACTION_MOVE, corner.x.toFloat() + 1f, corner.y.toFloat() + 2f)
    send(MotionEvent.ACTION_UP, corner.x.toFloat() + 1f, corner.y.toFloat() + 2f)
    assertSame(before, sheet.page)
    assertTrue(edits.isEmpty())
    assertNotNull(sheet.selectedObjects())
  }

  // M4 · La barra segue solo il dito che l'ha presa: una penna che arriva scrive, e la nota non si muove.
  @Test fun thePenWritesWhileAFingerRestsOnTheScrollbar() {
    open(NotePage(height = 780f * 20), NotebookTools(writingGuide = false, pen = PenPreset(Brush.MONOLINE, Color.BLACK, 3f)))
    sheet.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN))
    val thumb = requireNotNull(sheet.scroll.thumb())
    val origin = requireNotNull(sheet.transform).origin
    val palm = Touch(0, thumb.centerX(), thumb.centerY(), stylus = false)
    dispatch(MotionEvent.ACTION_DOWN, palm)
    dispatch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), palm,
      Touch(1, 300f, 300f, stylus = true))
    dispatch(MotionEvent.ACTION_POINTER_UP, palm, Touch(1, 300f, 300f, stylus = true))
    for (i in 1..10) dispatch(MotionEvent.ACTION_MOVE, Touch(1, 300f + i * 20f, 300f + i * 4f, stylus = true))
    dispatch(MotionEvent.ACTION_UP, Touch(1, 500f, 340f, stylus = true))
    assertEquals(origin, requireNotNull(sheet.transform).origin)
    assertEquals(1, sheet.page.strokes.size)
  }

  private fun dragBar(tool: Int = MotionEvent.TOOL_TYPE_FINGER): Touch {
    val thumb = requireNotNull(sheet.scroll.thumb())
    val x = thumb.centerX()
    val y = thumb.centerY()
    val moved = Touch(3, x, y + 40f, false, 18f, tool)
    dispatch(MotionEvent.ACTION_DOWN, Touch(3, x, y, false, 18f, tool))
    dispatch(MotionEvent.ACTION_MOVE, moved)
    assertTrue(sheet.scroll.dragging)
    return moved
  }

  private fun eraseAfterDrag(growsBefore: Boolean, width: Float) {
    // Con 20 schermate, 40 px di barra spostano la carta di circa 810 px.
    open(NotePage(height = 780f * 20, strokes = listOf(
      line("here", 250f, 1002f, 350f, 1002f), line("there", 250f, 1812f, 350f, 1812f),
    )), NotebookTools(writingGuide = false, wholeStroke = true))
    assertTrue(sheet.scroll.page(true))
    val origin = sheet.transform!!.origin
    val moved = dragBar()
    assertEquals(1812.0, sheet.transform!!.toSheet(ScreenPoint(300.0, 300.0)).y, 1.0)
    val hand = Touch(moved.id, moved.x, moved.y, false, width)
    if (growsBefore) dispatch(MotionEvent.ACTION_MOVE, hand)
    val pen = Touch(7, 300f, 300f, true, tool = MotionEvent.TOOL_TYPE_ERASER)
    val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
    dispatch(MotionEvent.ACTION_POINTER_DOWN or second, hand, pen)
    dispatch(MotionEvent.ACTION_POINTER_UP or second, hand, pen)
    dispatch(MotionEvent.ACTION_UP, hand)
    assertEquals(listOf("there"), sheet.page.strokes.map { it.id })
    assertEquals(origin, sheet.transform!!.origin)
  }

  @Test fun thePalmGrowsOnTheBarBeforeTheEraserArrives() = eraseAfterDrag(true, 100f)

  @Test fun thePalmGrowsOnTheBarAsTheEraserArrives() = eraseAfterDrag(false, 100f)

  @Test fun theEraserArrivesBeforeTheHandOnTheBarHasWidened() = eraseAfterDrag(false, 18f)

  /** La sinistra tiene la barra sulla pagina che voleva, la destra comincia a scrivere: la carta resta quella che si vede. */
  @Test fun aFingerWhichHoldsTheBarDoesNotMoveThePaperUnderThePen() {
    open(NotePage(height = 780f * 20))
    assertTrue(sheet.scroll.page(true))
    val finger = dragBar()
    val there = sheet.transform!!.origin
    dispatch(MotionEvent.ACTION_MOVE, finger, step = 500)
    val pen = Touch(7, 300f, 300f, true)
    dispatch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), finger, pen)
    assertEquals(there, sheet.transform!!.origin)
  }

  @Test fun onlyARejectedFingerCanTakeBackItsOwnBarMovement() {
    open(NotePage(height = 780f * 20))
    assertTrue(sheet.scroll.page(true))
    val start = sheet.transform
    val hand = dragBar()
    assertNotSame(start, sheet.transform)
    dispatch(MotionEvent.ACTION_UP, hand, flags = MotionEvent.FLAG_CANCELED)
    assertSame(start, sheet.transform)

    sheet.scroll.shown()
    val real = dragBar()
    val moved = sheet.transform!!.origin
    dispatch(MotionEvent.ACTION_UP, real)
    assertEquals(moved, sheet.transform!!.origin)
    val mouse = dragBar(MotionEvent.TOOL_TYPE_MOUSE)
    val byMouse = sheet.transform
    dispatch(MotionEvent.ACTION_CANCEL, mouse, flags = MotionEvent.FLAG_CANCELED)
    assertSame(byMouse, sheet.transform)

    sheet.scroll.shown()
    val old = dragBar()
    assertTrue(sheet.scroll.page(true))
    val jumped = sheet.transform
    dispatch(MotionEvent.ACTION_UP, old, flags = MotionEvent.FLAG_CANCELED)
    assertSame(jumped, sheet.transform)
  }

  // M5 · Un lato tirato con 200 tratti non ricostruisce geometrie durante il gesto.
  @Test fun aSideHandleStretchesWithoutRebuildingGeometry() {
    val strokes = List(200) { line("s$it", 100f + (it % 20) * 20f, 100f + (it / 20) * 20f, 112f + (it % 20) * 20f, 100f + (it / 20) * 20f) }
    open(NotePage(strokes = strokes))
    select(80f, 80f, 520f, 320f)
    val before = sheet.page
    val (ids, area) = requireNotNull(sheet.selectedObjects())
    val frame = Bitmap.createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(frame)
    sheet.draw(canvas)
    val builds = sheet.inkGeometryBuilds
    val right = requireNotNull(sheet.gripCenter(Grip.RIGHT))
    send(MotionEvent.ACTION_DOWN, right.x.toFloat(), right.y.toFloat())
    for (i in 1..10) {
      send(MotionEvent.ACTION_MOVE, right.x.toFloat() + i * 20f, right.y.toFloat())
      sheet.draw(canvas)
      assertEquals("passo $i", builds, sheet.inkGeometryBuilds)
    }
    send(MotionEvent.ACTION_UP, right.x.toFloat() + 200f, right.y.toFloat())
    assertEquals(1, edits.size)
    val sx = (area.width() + 200f) / area.width()
    val expected = requireNotNull(dev.pampa.pampanotes.core.quaderno.ink.SelectionEdits.stretch(before, ids, sx, 1f,
      area.left.toDouble(), area.centerY().toDouble()))
    assertEquals(expected.strokes.last().points.x(1), sheet.page.strokes.last().points.x(1), .5f)
  }

  // M6 · Negli appunti di sistema la PNG è sensibile; una nota che non la offre non la mette; uscire li svuota.
  @Test fun theClipboardImageIsSensitiveOptionalAndCleared() {
    open(NotePage(strokes = listOf(line("a", 200f, 200f, 300f, 220f))))
    select(150f, 150f, 350f, 250f)
    assertTrue(sheet.copySelection(cut = false))
    waitFor("immagine negli appunti") { clipboard.primaryClip?.description?.getMimeType(0) == "image/png" }
    assertTrue(clipboard.primaryClip!!.description.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
    clipboard.setPrimaryClip(ClipData.newPlainText("altro", "testo di un'altra app"))
    sheet.offersPicture = false
    assertTrue(sheet.copySelection(cut = false))
    waitFor("appunti di sistema senza l'immagine") { InkClipboard.idle }
    assertNotEquals("image/png", clipboard.primaryClip?.description?.getMimeType(0))
    assertNotEquals("testo di un'altra app", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    assertTrue(InkClipboard.preferred(context))
    InkClipboard.clear(context)
    assertNull(InkClipboard.entry)
    assertFalse(InkClipboard.preferred(context))
    assertTrue(InkClipboard.directory(context).listFiles().isNullOrEmpty())
  }

  // L3 · Se l'immagine non parte, Ctrl+V incolla lo stesso i tratti appena copiati, non gli appunti di prima.
  @Test fun withoutAnImageTheJustCopiedInkStillWins() {
    clipboard.setPrimaryClip(ClipData.newPlainText("vecchio", "testo copiato ieri"))
    val content = requireNotNull(InkClip.capture(NotePage(strokes = listOf(line("a", 1f, 1f, 9f, 9f))), setOf("a")))
    InkClipboard.copy(context, "n", content, null)
    assertTrue(InkClipboard.preferred(context))
    waitFor("appunti sistemati") { InkClipboard.idle }
    assertTrue(InkClipboard.preferred(context))
  }

  // L1 · Il tocco che ferma un lancio, e un palmo, non spuntano la casella.
  @Test fun theTapThatStopsAFlingAndAPalmDoNotTick() {
    val style = ParagraphStyle(list = ParagraphList.CHECKLIST)
    val text = PageText("Latte\nPane", paragraphs = listOf(ParagraphSpan(0, style), ParagraphSpan(6, style)))
    open(NotePage(height = 780f * 20, text = text), NotebookTools(writingGuide = false))
    val layout = requireNotNull(sheet.editor.layout)
    val x = dev.pampa.pampanotes.quaderno.text.NotebookTextView.MARGIN + layout.getPrimaryHorizontal(0) - 21
    val y = dev.pampa.pampanotes.quaderno.text.NotebookTextView.MARGIN + layout.getLineBaseline(0).toFloat()
    fun checked() = sheet.page.text.paragraphs.first().style.checked
    sheet.scroll.fling(0f, -4000f)
    assertTrue(sheet.scroll.moving)
    send(MotionEvent.ACTION_DOWN, x, y, finger = true)
    send(MotionEvent.ACTION_UP, x, y, finger = true)
    assertFalse(sheet.scroll.moving)
    assertFalse(checked())
    send(MotionEvent.ACTION_DOWN, x, y, finger = true, major = 400f)
    send(MotionEvent.ACTION_UP, x, y, finger = true, major = 400f)
    assertFalse(checked())
    // Un dito normale, a carta ferma, la spunta.
    send(MotionEvent.ACTION_DOWN, x, y, finger = true)
    send(MotionEvent.ACTION_UP, x, y, finger = true)
    assertTrue(checked())
  }

  // L2 · Senza «disegna col dito», un dito dentro la selezione scorre la nota e non la sposta; sulle maniglie le prende.
  @Test fun aFingerInsideTheSelectionScrollsUnlessFingerDrawingIsOn() {
    open(NotePage(height = 780f * 4, strokes = listOf(line("d", 200f, 200f, 400f, 400f))))
    select(150f, 150f, 450f, 450f)
    val before = sheet.page
    val origin = requireNotNull(sheet.transform).origin
    val inside = center()
    drag(inside, ScreenPoint(inside.x, inside.y - 200), finger = true)
    assertSame(before, sheet.page)
    assertTrue(requireNotNull(sheet.transform).origin.y < origin.y)
    // Un palmo (contatto largo) non prende nemmeno le maniglie.
    val corner = requireNotNull(sheet.gripCenter(Grip.BOTTOM_RIGHT))
    send(MotionEvent.ACTION_DOWN, corner.x.toFloat(), corner.y.toFloat(), finger = true, major = 400f)
    send(MotionEvent.ACTION_MOVE, corner.x.toFloat() + 60f, corner.y.toFloat() + 60f, finger = true, major = 400f)
    send(MotionEvent.ACTION_UP, corner.x.toFloat() + 60f, corner.y.toFloat() + 60f, finger = true, major = 400f)
    assertSame(before, sheet.page)
  }

  // L9 · Un evidenziatore spostato sopra un tratto resta sotto l'inchiostro anche durante il gesto.
  @Test fun aMovingHighlighterStaysUnderTheInk() {
    val pen = line("pen", 100f, 300f, 500f, 300f, width = 6f)
    val marker = line("marker", 150f, 200f, 450f, 200f, width = 30f, brush = Brush.HIGHLIGHTER, color = 0x80ffda27.toInt())
    open(NotePage(strokes = listOf(pen, marker)))
    select(120f, 170f, 480f, 235f)
    assertEquals(setOf("marker"), sheet.selectedObjects()?.first)
    val frame = Bitmap.createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(frame)
    send(MotionEvent.ACTION_DOWN, 300f, 200f)
    for (i in 1..10) send(MotionEvent.ACTION_MOVE, 300f, 200f + i * 10f)
    sheet.draw(canvas)
    assertTrue("rosso ${Color.red(frame.getPixel(250, 300))}", Color.red(frame.getPixel(250, 300)) < 40)
    send(MotionEvent.ACTION_UP, 300f, 300f)
    frame.eraseColor(0)
    sheet.draw(canvas)
    assertTrue(Color.red(frame.getPixel(250, 300)) < 40)
  }

  // Una modifica da un altro dispositivo arrivata durante il trascinamento resta dopo il sollevamento.
  @Test fun aRemoteChangeDuringADragIsKept() {
    open(NotePage(strokes = listOf(line("d", 200f, 200f, 400f, 400f))))
    select(150f, 150f, 450f, 450f)
    val inside = center()
    send(MotionEvent.ACTION_DOWN, inside.x.toFloat(), inside.y.toFloat())
    for (i in 1..5) send(MotionEvent.ACTION_MOVE, inside.x.toFloat() + i * 20f, inside.y.toFloat())
    val remote = line("remote", 700f, 600f, 800f, 650f)
    sheet.bind(sheet.page.copy(strokes = sheet.page.strokes + remote), lasso, dark = false, paginated = false)
    for (i in 6..10) send(MotionEvent.ACTION_MOVE, inside.x.toFloat() + i * 20f, inside.y.toFloat())
    send(MotionEvent.ACTION_UP, inside.x.toFloat() + 200f, inside.y.toFloat())
    assertEquals(listOf("d", "remote"), sheet.page.strokes.map { it.id })
    assertEquals(400f, sheet.page.strokes.first().points.x(0), .5f)
    assertSame(remote, sheet.page.strokes.last())
  }

  // TalkBack: lo scorrimento si annuncia, e ogni casella si spunta da un'azione del foglio.
  @Test fun talkBackHearsTheScrollAndCanTickTheChecklist() {
    val style = ParagraphStyle(list = ParagraphList.CHECKLIST)
    val text = PageText("Latte\nPane", paragraphs = listOf(ParagraphSpan(0, style), ParagraphSpan(6, style)))
    open(NotePage(height = 780f * 4, text = text), NotebookTools(writingGuide = false))
    shadowOf(context.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
    val events = mutableListOf<Int>()
    sheet.accessibilityDelegate = object : View.AccessibilityDelegate() {
      override fun sendAccessibilityEventUnchecked(host: View, event: AccessibilityEvent) {
        events += event.eventType
      }
    }
    sheet.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN))
    idle(300)
    assertTrue(AccessibilityEvent.TYPE_VIEW_SCROLLED in events)
    sheet.accessibilityDelegate = null
    val info = AccessibilityNodeInfo.obtain()
    sheet.onInitializeAccessibilityNodeInfo(info)
    val tick = info.actionList.single { it.label?.toString() == context.getString(dev.pampa.pampanotes.R.string.qn_check_item, "Latte") }
    assertTrue(sheet.performAccessibilityAction(tick.id, null))
    assertTrue(sheet.page.text.paragraphs.first().style.checked)
    val after = AccessibilityNodeInfo.obtain()
    sheet.onInitializeAccessibilityNodeInfo(after)
    assertTrue(after.actionList.any { it.label?.toString() == context.getString(dev.pampa.pampanotes.R.string.qn_uncheck_item, "Latte") })
  }

  @Test fun aTickedItemIsReadWithoutTheLinesBelowIt() {
    val text = PageText("Latte\nPane\nAppunti di storia\n\nAltro", paragraphs = listOf(
      ParagraphSpan(0, ParagraphStyle(list = ParagraphList.CHECKLIST)), ParagraphSpan(6, ParagraphStyle(list = ParagraphList.CHECKLIST))))
    open(NotePage(text = text), NotebookTools(writingGuide = false))
    val info = AccessibilityNodeInfo.obtain()
    sheet.onInitializeAccessibilityNodeInfo(info)
    val labels = info.actionList.mapNotNull { it.label?.toString() }
    for (item in listOf("Latte", "Pane")) assertTrue("$labels", context.getString(dev.pampa.pampanotes.R.string.qn_check_item, item) in labels)
  }

  @Test fun theDeleteKeyRemovesWhatTheLassoHoldsAndLeavesALockedPhoto() {
    val stroke = line("d", 200f, 200f, 300f, 300f)
    val other = line("fuori", 900f, 900f, 950f, 950f)
    val locked = photo.copy(id = "ferma", left = 320f, top = 200f, width = 60f, height = 60f, locked = true)
    val page = NotePage(strokes = listOf(stroke, other), images = listOf(locked))
    open(page, lasso)
    for (key in listOf(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL)) {
      sheet.bind(page, lasso, dark = false, paginated = false)
      select(150f, 150f, 450f, 450f)
      assertTrue("d" in sheet.selection.ids)
      assertTrue(sheet.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)))
      assertEquals(listOf("fuori"), sheet.page.strokes.map { it.id })
      assertEquals(listOf("ferma"), sheet.page.images.map { it.id })
    }
  }
}
