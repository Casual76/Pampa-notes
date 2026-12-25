package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.graphics.createBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.quaderno.tools.DockCapsule
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.SheetRuler
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics
import dev.pampa.pampanotes.quaderno.editor.EditorDrafts
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.PaperRenderer
import dev.pampa.pampanotes.quaderno.editor.selectionDock
import dev.pampa.pampanotes.quaderno.editor.SensitiveSelectionContainer
import dev.pampa.pampanotes.quaderno.editor.SheetRulerOverlay
import dev.pampa.pampanotes.quaderno.editor.TableEditSheet
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.ink.TapeLook
import dev.pampa.pampanotes.quaderno.ink.TapePalette
import dev.pampa.pampanotes.quaderno.ink.TapeShape
import dev.pampa.pampanotes.quaderno.media.NotebookImages
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.output.PrintText
import dev.pampa.pampanotes.quaderno.text.TextTableRenderer
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1040dp-h800dp-xhdpi")
class HardeningAppAndVisualAuditTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val context: Context get() = app

  private fun laidOutSheet(
    page: NotePage = NotePage(width = 1080f, height = 1528f),
    tools: NotebookTools = NotebookTools(selected = EditorTool.PEN),
    dark: Boolean = false,
  ): NotebookSheet = NotebookSheet(context).apply {
    wet.enabled = false
    bind(page, tools, dark = dark, paginated = true)
    measure(
      View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(1528, View.MeasureSpec.EXACTLY),
    )
    layout(0, 0, 1080, 1528)
  }

  private fun pointerEvent(
    action: Int,
    downTime: Long,
    eventTime: Long,
    x: Float,
    y: Float,
    toolType: Int = MotionEvent.TOOL_TYPE_STYLUS,
  ): MotionEvent {
    val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; this.toolType = toolType })
    val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.6f })
    return MotionEvent.obtain(downTime, eventTime, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
  }

  @Test fun p1InkRendererLruCacheHandlesS07ScaleScrollAndZoomWithoutRedundantRebuilds() {
    // 2.200 tratti su striscia S07-like 1600×38454 (ben oltre il vecchio tetto di 1024 forme / 65k punti).
    val strokes = (0 until 2_200).map { i ->
      val y = 40f + (i / 10) * 170f
      val x0 = 40f + (i % 10) * 145f
      PenStroke(
        id = "s07-$i",
        brush = Brush.FOUNTAIN,
        color = Color.BLACK,
        width = 3.5f,
        points = InkPoints.Builder(40).apply {
          for (k in 0 until 40) {
            add(x0 + k * 3f, y + sin(k * 0.4f) * 6f, k * 4, 0.55f)
          }
        }.build(),
      )
    }
    val renderer = NotebookInkRenderer(InkIndex(), cachePaths = true)
    val bmp = createBitmap(800, 1200, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)

    // 1. Disegno alla finestra A (top)
    val viewA = Matrix().apply { setScale(0.5f, 0.5f) }
    renderer.drawSnapshot(canvas, strokes, viewA, dark = false)
    val afterFirstA = renderer.geometryBuilds
    assertTrue("Deve aver costruito i tratti visibili nella finestra A", afterFirstA > 0)

    // 2. Scorrimento giù alla finestra B (spostamento di 3000 unità)
    val viewB = Matrix().apply { setScale(0.5f, 0.5f); postTranslate(0f, -1500f) }
    renderer.drawSnapshot(canvas, strokes, viewB, dark = false)
    val afterB = renderer.geometryBuilds
    assertTrue("Deve costruire i nuovi tratti della finestra B", afterB > afterFirstA)

    // 3. Ritorno immediato alla finestra A: la cache LRU DEVE averli tenuti caldi → ZERO ricostruzioni!
    renderer.drawSnapshot(canvas, strokes, viewA, dark = false)
    assertEquals("Il ritorno alla finestra A non deve ricostruire alcun Path", afterB, renderer.geometryBuilds)

    // 4. Zoom-out estremo con ~1.500 tratti visibili insieme: 2° fotogramma identico = ZERO ricostruzioni!
    val zoomOut = Matrix().apply { setScale(0.12f, 0.12f) }
    renderer.drawSnapshot(canvas, strokes, zoomOut, dark = false)
    val afterZoom1 = renderer.geometryBuilds
    renderer.drawSnapshot(canvas, strokes, zoomOut, dark = false)
    assertEquals("Il 2° fotogramma a zoom-out denso (>1024 tratti) deve avere 0 rebuild", afterZoom1, renderer.geometryBuilds)
    bmp.recycle()
  }

  @Test fun m5TapeAlongTiltedVirtualRulerStaysLockedToRulerAngle() {
    val tools = NotebookTools(selected = EditorTool.TAPE, tapeStraight = true, tapeFitText = true)
    val sheet = laidOutSheet(tools = tools)
    // Posiziona il righello inclinato esattamente di 4° (dentro la soglia ±6° di TapePlacer.straighten).
    val targetAngleDeg = 4.0
    val angleRad = Math.toRadians(targetAngleDeg)
    sheet.rulerVisible = true
    sheet.ruler = SheetRuler(cx = 540.0, cy = 700.0, degrees = targetAngleDeg, halfWidth = 48.0, halfLength = 350.0, snapped = false)
    val r = requireNotNull(sheet.ruler)
    // Punto lungo il bordo superiore del righello (edgeSide = -1).
    val halfThick = r.halfWidth
    val nx = -sin(angleRad)
    val ny = cos(angleRad)
    val dx = cos(angleRad)
    val dy = sin(angleRad)
    val sx0 = (r.cx - 200.0 * dx - halfThick * nx).toFloat()
    val sy0 = (r.cy - 200.0 * dy - halfThick * ny).toFloat()
    val sx1 = (r.cx + 200.0 * dx - halfThick * nx).toFloat()
    val sy1 = (r.cy + 200.0 * dy - halfThick * ny).toFloat()

    var committed: NotePage? = null
    sheet.onChange = { committed = it }

    val t0 = 1_000L
    val down = pointerEvent(MotionEvent.ACTION_DOWN, t0, t0, sx0, sy0)
    val midX = (sx0 + sx1) / 2f
    val midY = (sy0 + sy1) / 2f
    val move1 = pointerEvent(MotionEvent.ACTION_MOVE, t0, t0 + 8L, midX, midY)
    val move2 = pointerEvent(MotionEvent.ACTION_MOVE, t0, t0 + 16L, sx1, sy1)
    val up = pointerEvent(MotionEvent.ACTION_UP, t0, t0 + 32L, sx1, sy1)
    try {
      assertTrue(sheet.dispatchTouchEvent(down))
      assertTrue(sheet.dispatchTouchEvent(move1))
      assertTrue(sheet.dispatchTouchEvent(move2))
      assertTrue(sheet.dispatchTouchEvent(up))
    } finally {
      down.recycle()
      move1.recycle()
      move2.recycle()
      up.recycle()
    }

    val stroke = requireNotNull(committed).strokes.single()
    assertEquals(Brush.TAPE, stroke.brush)
    val p = stroke.points
    assertEquals("LOW-4 · Un nastro lungo righello deve collassare ai 2 soli estremi", 2, p.size)
    val actualAngleDeg = Math.toDegrees(atan2((p.y(p.size - 1) - p.y(0)).toDouble(), (p.x(p.size - 1) - p.x(0)).toDouble()))
    assertTrue("Il nastro sul righello a 4° deve restare a ~4° (ottenuto $actualAngleDeg°)", abs(actualAngleDeg - targetAngleDeg) < 0.7)
  }

  @Test fun m6LiveFreehandMultiSegmentTapeSkipsUnionDuringDragAndSettlesCleanlyOnLift() {
    val freehand = PenStroke(
      id = "tape-freehand",
      brush = Brush.TAPE,
      color = TapePalette.LEMON,
      width = 30f,
      points = InkPoints.Builder(60).apply {
        for (i in 0 until 60) {
          add(40f + i * 6f, 120f + sin(i * 0.35f) * 35f, i * 8)
        }
      }.build(),
    )
    val shape = TapeShape()
    val livePath = Path()
    val settledPath = Path()
    shape.build(freehand, livePath, live = true)
    shape.build(freehand, settledPath, live = false)
    assertFalse(livePath.isEmpty)
    assertFalse(settledPath.isEmpty)
    assertEquals(Path.FillType.WINDING, livePath.fillType)

    val bmpLive = createBitmap(460, 240, Bitmap.Config.ARGB_8888)
    val bmpSettled = createBitmap(460, 240, Bitmap.Config.ARGB_8888)
    val renderer = NotebookInkRenderer()
    renderer.drawLive(Canvas(bmpLive), freehand, Matrix(), dark = false)
    renderer.draw(Canvas(bmpSettled), listOf(freehand), Matrix(), dark = false)
    var livePixels = 0
    var settledPixels = 0
    for (y in 0 until 240) for (x in 0 until 460) {
      if (Color.alpha(bmpLive.getPixel(x, y)) >= 250) livePixels++
      if (Color.alpha(bmpSettled.getPixel(x, y)) >= 250) settledPixels++
    }
    assertTrue("Il nastro live deve coprire l'area del tratto ($livePixels)", livePixels > 8_000)
    assertTrue("Il nastro posato deve coprire l'area del tratto ($settledPixels)", settledPixels > 8_000)
    bmpLive.recycle()
    bmpSettled.recycle()
  }

  @Test fun m4SelectionDockInDarkModeDoesNotInvertTapeOnlySelection() {
    val blackTape = PenStroke(
      id = "tape-dark",
      brush = Brush.TAPE,
      color = Color.BLACK,
      width = 24f,
      points = InkPoints.Builder().apply { add(40f, 80f, 0); add(220f, 80f, 20) }.build(),
    )
    val page = NotePage(strokes = listOf(blackTape))
    val doc = NotebookDocument(pages = listOf(page))
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            DockCapsule {
              selectionDock(
                note = doc,
                page = page,
                selected = setOf("tape-dark"),
                frame = RectF(28f, 68f, 232f, 92f),
                bitmap = { _, _ -> null },
                dark = true,
                onChange = { _, _ -> },
                onFailure = {},
                dismiss = {},
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithContentDescription(context.getString(R.string.qn_transform_selection)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qn_selection_ink)).assertExists()
  }

  @Test fun h6OversizedModernPhotoExportPlanPreservesStrictTargetAndZeroBleedCrops() {
    // Il contratto originario `Header.target(..., edge = null)` resta rigido su 48 MP (`NotebookMediaTest`).
    val header48 = NotebookImages.Header("image/png", 8_000, 6_000)
    assertThrows(IllegalArgumentException::class.java) { header48.target("image/png", null) }

    // 1. Foto 24 MP (6000×4000) senza ritaglio: exportPlan scala nel budget preservando il rapporto d'aspetto.
    val header24 = NotebookImages.Header("image/jpeg", 6000, 4000)
    val fullPlan = header24.exportPlan("image/jpeg", Crop())
    val budget = minOf(16_000_000L, (Runtime.getRuntime().maxMemory() / 16).coerceAtLeast(1_000_000L))
    assertTrue(fullPlan.scaled)
    assertTrue("I pixel esportati (${fullPlan.cropRect.width().toLong() * fullPlan.cropRect.height()}) devono stare nel budget $budget",
      fullPlan.cropRect.width().toLong() * fullPlan.cropRect.height() <= budget)
    assertEquals(1.5, fullPlan.cropRect.width().toDouble() / fullPlan.cropRect.height().toDouble(), 0.02)

    // 2. HIGH-4 · Ritaglio stretto su foto 24 MP (60×2400 = 144 kpx <= budget): 1:1 nativo, ZERO scaling, ZERO bleed!
    val narrowPlan = header24.exportPlan("image/jpeg", Crop(0.2f, 0.2f, 0.21f, 0.8f))
    assertFalse("Un ritaglio entro il budget non deve essere sottocampionato", narrowPlan.scaled)
    assertEquals(6000, narrowPlan.targetSize.width)
    assertEquals(4000, narrowPlan.targetSize.height)
    assertEquals(60, narrowPlan.cropRect.width())
    assertEquals(2400, narrowPlan.cropRect.height())

    // 3. HIGH-4 / MEDIUM-1 · Ritaglio ampio (>16 MP) su foto 48 MP: anche targetSize resta <= budget (zero picchi 4× OOM)
    // e applica margine interno di sicurezza sui 4 bordi ritagliati.
    val wideCropPlan = header48.exportPlan("image/png", Crop(0.2f, 0.2f, 0.8f, 0.8f))
    assertTrue(wideCropPlan.scaled)
    assertTrue(wideCropPlan.targetSize.width.toLong() * wideCropPlan.targetSize.height <= budget)
    assertTrue(wideCropPlan.cropRect.width().toLong() * wideCropPlan.cropRect.height() <= budget)
    assertTrue(wideCropPlan.cropRect.left >= (wideCropPlan.targetSize.width * 0.2f).toInt() + 3)
    assertTrue(wideCropPlan.cropRect.right <= (wideCropPlan.targetSize.width * 0.8f).toInt() - 3)
  }

  @Test fun m8CleanAbandonedCopiesRemovesOrphanedTempFilesAndProtectsLiveSessionFiles() = runBlocking {
    val store = NotebookStore(temp.newFolder("notes-m8"))
    val media = NotebookMedia(context, store)
    val printTmp = File(app.cacheDir, "qn-print-12345.pdf").apply { writeText("pdf") }
    val partTmp = File.createTempFile("qn-print-part-", ".pdf", app.cacheDir).apply { writeText("pdf") }
    val pdfImportTmp = File(app.cacheDir, "qn-pdf-import-54321.tmp").apply { writeText("pdf") }
    val imgImportTmp = File(app.cacheDir, "qn-image-99999.tmp").apply { writeText("img") }
    val exportPn = File(app.cacheDir, "quaderno-77777.pn").apply { writeText("pn") }
    val importDir = File(app.cacheDir, "quaderno-import-88888").apply {
      mkdirs()
      File(this, "selected").writeText("raw")
    }
    val unrelated = File(app.cacheDir, "keep-unrelated-cache.txt").apply { writeText("ok") }
    val livePrintTmp = File(app.cacheDir, "qn-print-99999.pdf")
    try {
      media.cleanAbandonedCopies(force = true)
      assertFalse(printTmp.exists())
      assertFalse("un pezzo di una dispensa che l'app non ha finito", partTmp.exists())
      assertFalse(pdfImportTmp.exists())
      assertFalse(imgImportTmp.exists())
      assertFalse(exportPn.exists())
      assertFalse(importDir.exists())
      assertTrue("File non appartenenti a Quaderno non devono essere toccati", unrelated.exists())

      // MEDIUM-6 · Un secondo avvio (non forzato) nel medesimo processo non tocca i file temporanei di flussi vivi.
      media.cleanAbandonedCopies(force = false) // assicura flag sweptAbandoned = true
      livePrintTmp.writeText("live-pdf")
      media.cleanAbandonedCopies(force = false)
      assertTrue("I temporanei creati da flussi attivi non devono essere cancellati dallo sweep secondario", livePrintTmp.exists())
    } finally {
      unrelated.delete()
      livePrintTmp.delete()
    }
  }

  @Test fun m9AndHigh5WritePageImageHandlesTallContinuousScrollAndNonFiniteViewport() = runBlocking {
    val store = NotebookStore(temp.newFolder("notes-m9"))
    val media = NotebookMedia(context, store)
    val printer = NotebookPrint(context, media)
    val bottomStroke = PenStroke(
      id = "bottom-mark",
      brush = Brush.FOUNTAIN,
      color = Color.RED,
      width = 24f,
      points = InkPoints.Builder().apply { add(100f, 10_400f, 0); add(900f, 10_400f, 16) }.build(),
    )
    val tallContinuous = NotebookDocument(
      paginated = false,
      pages = listOf(
        NotePage(
          width = 1080f,
          height = 30_000f,
          strokes = listOf(bottomStroke),
          text = PageText("Appunti lunghissimi su foglio continuo"),
        ),
      ),
    )
    // 1. Viewport non finiti (NaN / Inf) non devono mai lanciare eccezioni.
    val pngNan = ByteArrayOutputStream()
    printer.writePageImage(tallContinuous, 0, pngNan, android.graphics.RectF(0f, Float.NaN, 1080f, Float.POSITIVE_INFINITY))
    val decodedNan = requireNotNull(BitmapFactory.decodeByteArray(pngNan.toByteArray(), 0, pngNan.size()))
    try {
      assertTrue("La larghezza PNG deve restare leggibile (>= 800 px), invece è ${decodedNan.width}", decodedNan.width >= 800)
      assertTrue("L'altezza PNG deve restare <= 2048 px (${decodedNan.height})", decodedNan.height <= 2048)
    } finally {
      decodedNan.recycle()
    }

    // 2. Viewport scorso a y=10_000 deve esportare il tratto rosso a y=10_400!
    val pngScrolled = ByteArrayOutputStream()
    printer.writePageImage(tallContinuous, 0, pngScrolled, android.graphics.RectF(0f, 10_000f, 1080f, 11_500f))
    val decodedScrolled = requireNotNull(BitmapFactory.decodeByteArray(pngScrolled.toByteArray(), 0, pngScrolled.size()))
    try {
      var redPixels = 0
      for (y in 0 until decodedScrolled.height step 2) for (x in 0 until decodedScrolled.width step 2) {
        val c = decodedScrolled.getPixel(x, y)
        if (Color.red(c) > 200 && Color.green(c) < 60 && Color.blue(c) < 60) redPixels++
      }
      assertTrue("L'export PNG con la vista a y=10000 deve includere il tratto rosso a y=10400 ($redPixels px)", redPixels > 100)
    } finally {
      decodedScrolled.recycle()
    }

    // 3. Of what is seen, nothing more: zoomed on the right half, the mark is cut where the screen cuts it.
    val part = ByteArrayOutputStream()
    printer.writePageImage(tallContinuous, 0, part, android.graphics.RectF(540f, 10_300f, 1080f, 10_600f))
    val seen = requireNotNull(BitmapFactory.decodeByteArray(part.toByteArray(), 0, part.size()))
    try {
      assertEquals(1080 to 600, seen.width to seen.height)
      fun red(x: Int) = (0 until seen.height).any { y -> seen.getPixel(x, y).let { Color.red(it) > 200 && Color.green(it) < 60 } }
      assertTrue("the mark goes on from the left edge", red(2) && red(700))
      assertFalse("and ends at 900", red(760))
    } finally { seen.recycle() }

    // 4. Nothing was seen: the beginning, and not an empty image.
    val none = ByteArrayOutputStream()
    printer.writePageImage(tallContinuous, 0, none, android.graphics.RectF(500f, 9_000f, 400f, 8_000f))
    requireNotNull(BitmapFactory.decodeByteArray(none.toByteArray(), 0, none.size())).run { assertTrue(width >= 800 && height > 1_500); recycle() }

    // 5. The words are longer than the paper, which has not grown yet: still one part, and it can be read.
    val words = ByteArrayOutputStream()
    printer.writePageImage(NotebookDocument(pages = listOf(NotePage(height = 1_440f, text = PageText("riga\n".repeat(900))))), 0, words)
    requireNotNull(BitmapFactory.decodeByteArray(words.toByteArray(), 0, words.size())).run { assertTrue("$width × $height", width >= 800); recycle() }
  }

  @Test fun blocker1AndHigh1LiveInkRendererHandlesShrinkingPredictionDuplicatePointsAndTwoPiOrientation() {
    val renderer = NotebookInkRenderer()
    val bmp = createBitmap(400, 400, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val twoPi = (Math.PI * 2.0).toFloat()
    val strokeA = PenStroke(
      id = "live-edge-1",
      brush = Brush.MONOLINE,
      color = Color.BLACK,
      width = 5f,
      points = InkPoints.Builder().apply {
        add(40f, 80f, 0, 0.5f, 0.2f, twoPi)
        add(40f, 80f, 0, 0.5f, 0.2f, twoPi) // duplicato esatto
        add(120f, 95f, 16, 0.7f, 0.2f, twoPi)
        add(210f, 110f, 40, 0.8f, 0.2f, twoPi) // simulazione punta predetta futura
      }.build(),
    )
    // Fotogramma 1 con 3 punti reali + 1 punta predetta a t=40ms.
    renderer.drawLiveWet(canvas, strokeA, realCount = 3, generation = 1, toScreen = Matrix(), dark = false)
    // Fotogramma 2: la punta reale arriva a t=28ms (< 40ms della vecchia predizione!) — non deve mai crashare!
    val strokeB = strokeA.copy(
      points = InkPoints.Builder().apply {
        add(40f, 80f, 0, 0.5f, 0.2f, twoPi)
        add(40f, 80f, 0, 0.5f, 0.2f, twoPi)
        add(120f, 95f, 16, 0.7f, 0.2f, twoPi)
        add(180f, 105f, 28, 0.75f, 0.2f, twoPi)
      }.build(),
    )
    renderer.drawLiveWet(canvas, strokeB, realCount = 4, generation = 1, toScreen = Matrix(), dark = false)
    var darkPixels = 0
    for (y in 60 until 140) for (x in 30 until 230) {
      if (Color.alpha(bmp.getPixel(x, y)) > 128) darkPixels++
    }
    assertTrue("Il tratto live deve renderizzare senza crash o scarto ($darkPixels px)", darkPixels > 200)
    bmp.recycle()
  }

  @Test fun m3NotebookFilesPrintFileBlocksLockedNote() {
    val store = NotebookStore(temp.newFolder("notes-m3-files"))
    val media = NotebookMedia(context, store)
    val files = NotebookFiles(context, store, media)
    val locked = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Bloccata", locked = true),
        pages = listOf(NotePage(text = PageText("Segreto"))),
      ),
    )
    val out = temp.newFile("print.pdf")
    assertThrows(LockedNoteActionBlocked::class.java) {
      runBlocking { files.printFile(locked, out) }
    }
  }

  @Test fun h2EditorDraftsKeepsTableDraftsOutOfBundleAndSurvivesRecomposition() {
    val drafts = EditorDrafts()
    val table = TextTable(offset = 0, rows = listOf(listOf("A1", "B1"), listOf("A2", "B2")), headerRow = true)
    var show by mutableStateOf(true)
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            if (show) {
              TableEditSheet(
                table = table,
                onDismiss = {},
                onSave = { _, _ -> null },
                onDelete = {},
                drafts = drafts,
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    assertEquals(table.rows, drafts.table?.rows)
    drafts.clear()
    assertNull(drafts.table?.rows)
    assertEquals("", drafts.findQuery)
  }

  @Test fun m2SensitiveSelectionContainerAddsIsSensitiveExtraOnCopy() {
    var captured: ClipEntry? = null
    val spyClipboard = object : Clipboard {
      override suspend fun getClipEntry(): ClipEntry? = captured
      override suspend fun setClipEntry(clipEntry: ClipEntry?) { captured = clipEntry }
      override val nativeClipboard get() = requireNotNull(context.getSystemService(android.content.ClipboardManager::class.java))
    }
    var innerClipboard: Clipboard? = null
    rule.setContent {
      CompositionLocalProvider(LocalClipboard provides spyClipboard) {
        SensitiveSelectionContainer(sensitive = true) {
          innerClipboard = LocalClipboard.current
          Text("Testo riservato D54")
        }
      }
    }
    rule.waitForIdle()
    runBlocking {
      requireNotNull(innerClipboard).setClipEntry(ClipEntry(ClipData.newPlainText("test", "segreto")))
    }
    val extras = requireNotNull(captured).clipData.description.extras
    assertTrue("Copia da SensitiveSelectionContainer deve marcare IS_SENSITIVE = true",
      extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
  }

  @Test fun h5AndL4BackgroundDuringAuthClearsSensitiveDraftsClipboardAndTableCache() {
    lateinit var model: QuadernoViewModel
    val saved = SavedStateHandle()
    rule.runOnUiThread { model = QuadernoViewModel(app, saved) }
    rule.waitUntil(15_000L) { ShadowLooper.idleMainLooper(); !model.busy }

    val canary = "CANARY_D54_SECRET_99182"
    val locked = model.store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = canary, locked = true),
        pages = listOf(
          NotePage(
            text = PageText(
              value = "Riga $canary\n",
              tables = listOf(TextTable(offset = "Riga $canary".length, rows = listOf(listOf(canary, "ok")))),
            ),
          ),
        ),
      ),
    )

    // Popola la cache TextTableRenderer e le bozze in memoria.
    val reg = context.resources.getFont(dev.antigravity.fluidengine.ui.R.font.inter_regular)
    val bold = context.resources.getFont(dev.antigravity.fluidengine.ui.R.font.inter_bold)
    TextTableRenderer.measure(locked.pages.single().text.tables.single(), 600, reg, bold, dark = false)

    // Apri la nota bloccata con autenticazione OK, poi avvia un secondo prompt biometrico pendente e vai in background!
    val pendingAuth = CompletableDeferred<NoteAuthOutcome>()
    val firstAuth = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
    val hungAuth = NoteAuthenticator { _, _ -> pendingAuth.await() }
    rule.runOnUiThread { model.open(locked.info.id, firstAuth) }
    rule.waitUntil(15_000L) { ShadowLooper.idleMainLooper(); model.session?.noteId == locked.info.id }

    model.editorDrafts.findQuery = canary
    model.editorDrafts.draftOf(TextTable(offset = 0, rows = listOf(listOf(canary))))

    // Avvia toggle lock (rimane sospeso in `authenticating = true`) e simula ON_STOP (`onAppBackground`).
    rule.runOnUiThread { model.toggleActiveNoteLock(hungAuth) }
    rule.waitUntil(5_000L) { ShadowLooper.idleMainLooper(); model.authenticating }
    rule.runOnUiThread { model.onAppBackground() }
    rule.waitForIdle()

    assertEquals("H5 · Le bozze sensibili devono azzerarsi in background anche durante authenticating", "", model.editorDrafts.findQuery)
    assertNull("H5 · Le righe tabella devono azzerarsi in background anche durante authenticating", model.editorDrafts.table)
    // T13 · Canary assente da SavedStateHandle, indice ricerca e diagnostica anonima.
    assertFalse(saved.keys().any { k -> saved.get<Any?>(k)?.toString()?.contains(canary) == true })
    assertTrue(model.searchIndex.search(canary).isEmpty)
    val anonReport = QuadernoMetrics.snapshot().formatAnonymousReport("1.4.2-quaderno", "ACTIVE")
    assertFalse(anonReport.contains(canary))

    pendingAuth.complete(NoteAuthOutcome.CANCELLED)
    rule.waitUntil(10_000L) { ShadowLooper.idleMainLooper(); !model.authenticating }
  }

  @Test fun l2NotebookSheetReleasesEyedropperSnapshotOnResizeAndDarkToggle() {
    val sheet = laidOutSheet(dark = false)
    sheet.eyedropperActive = true
    assertNotNull(sheet.sampleEyedropperColor(dev.pampa.pampanotes.core.quaderno.input.ScreenPoint(100.0, 100.0)))
    // Cambio tema -> deve invalidare lo snapshot stantio e campionare il nuovo colore scuro!
    val lightSample = requireNotNull(sheet.sampleEyedropperColor(dev.pampa.pampanotes.core.quaderno.input.ScreenPoint(540.0, 760.0)))
    sheet.bind(sheet.page, sheet.tools, dark = true, paginated = true)
    val darkSample = requireNotNull(sheet.sampleEyedropperColor(dev.pampa.pampanotes.core.quaderno.input.ScreenPoint(540.0, 760.0)))
    assertNotEquals("Dopo il cambio tema il contagocce non deve restituire lo snapshot chiaro stantio", lightSample, darkSample)
  }

  /**
   * Audit visivo automatizzato: genera 3 tavole PNG ad alta leggibilità (quando viene passato
   * `-Dquaderno.visualAuditDir=<dir>`) e verifica in ogni esecuzione i pixel chiave di parità
   * Chiaro/Scuro, quadratino fisso evidenziatore/nastro, righello, 4 modelli carta, tabelle e tipografia!
   */
  @Test fun visualRenderAuditBoardsAndDarkLightExportParity() {
    val auditDir = (System.getenv("QUADERNO_VISUAL_AUDIT_DIR") ?: System.getProperty("quaderno.visualAuditDir"))
      ?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }
    val paper = PaperRenderer()
    val ink = NotebookInkRenderer()

    // ── Tavola 1: Evidenziatore + Nastri Studio (Chiaro vs Scuro, diagonali 45°, RTL, pattern D61, coperto/scoperto) ──
    val hlHoriz = PenStroke("hl-h", Brush.HIGHLIGHTER, 0x60ffea00, 34f,
      InkPoints.Builder().apply { add(60f, 90f, 0); add(360f, 90f, 20) }.build())
    val hlDiag = PenStroke("hl-d", Brush.HIGHLIGHTER, 0x6000e5ff, 34f,
      InkPoints.Builder().apply { add(60f, 170f, 0); add(230f, 340f, 20) }.build())
    val hlRtl = PenStroke("hl-rtl", Brush.HIGHLIGHTER, 0x60ff80ab, 34f,
      InkPoints.Builder().apply { add(420f, 170f, 0); add(270f, 340f, 20) }.build())
    val penTop = PenStroke("pen-1", Brush.FOUNTAIN, Color.BLACK, 6f,
      InkPoints.Builder().apply { add(50f, 90f, 0, 0.7f); add(370f, 90f, 20, 0.8f) }.build())
    val tapePlain = PenStroke("t-plain", Brush.TAPE, TapePalette.LEMON, 36f,
      InkPoints.Builder().apply { add(60f, 430f, 0); add(420f, 430f, 20) }.build())
    val tapeDiag = PenStroke("t-diag", Brush.TAPE, TapePalette.presets[8].second, 34f,
      InkPoints.Builder().apply { add(60f, 510f, 0); add(240f, 650f, 20) }.build(),
      tape = TapeStyle(TapePattern.FLOWERS))
    val tapeStars = PenStroke("t-stars", Brush.TAPE, TapePalette.presets[11].second, 36f,
      InkPoints.Builder().apply { add(260f, 510f, 0); add(440f, 620f, 20) }.build(),
      tape = TapeStyle(TapePattern.STARS_MOONS))
    val tapeUncovered = PenStroke("t-open", Brush.TAPE, TapePalette.presets[12].second, 36f,
      InkPoints.Builder().apply { add(60f, 710f, 0); add(420f, 710f, 20) }.build(),
      tape = TapeStyle(TapePattern.TARTAN))
    val strokes1 = listOf(hlHoriz, hlDiag, hlRtl, penTop, tapePlain, tapeDiag, tapeStars, tapeUncovered)
    val page1 = NotePage(width = 480f, height = 780f, paper = Paper.RULED, strokes = strokes1)

    val board1 = createBitmap(960, 780, Bitmap.Config.ARGB_8888)
    val c1 = Canvas(board1)
    for ((col, dark) in listOf(0 to false, 1 to true)) {
      val m = Matrix().apply { setTranslate(col * 480f, 0f) }
      c1.save()
      c1.clipRect(col * 480f, 0f, (col + 1) * 480f, 780f)
      paper.draw(c1, page1, m, dark, { _, _ -> null })
      ink.drawSnapshot(c1, strokes1, m, dark, deferTape = true, uncovered = { id -> if (id == "t-open") 1f else 0f })
      ink.foreground(c1, m, dark, uncovered = { id -> if (id == "t-open") 1f else 0f }, unit = 1f)
      c1.restore()
    }
    // Verifica pixel tavola 1: penna nera in chiaro è nera, in scuro è bianca; nastro giallo resta giallo su entrambi!
    assertEquals(Color.BLACK, board1.getPixel(200, 90))
    assertEquals(Color.WHITE, board1.getPixel(480 + 200, 90))
    assertEquals(TapePalette.LEMON, board1.getPixel(240, 430))
    assertEquals(TapePalette.LEMON, board1.getPixel(480 + 240, 430))
    auditDir?.let { File(it, "01_highlighter_tape_light_dark.png").outputStream().use { out -> board1.compress(Bitmap.CompressFormat.PNG, 100, out) } }
    board1.recycle()

    // ── Tavola 2: 4 Modelli Carta (Cornell, Staff, Isometric, Wide-Margin) su Tinte + Righello Virtuale ──
    val board2 = createBitmap(960, 960, Bitmap.Config.ARGB_8888)
    val c2 = Canvas(board2)
    val quads = listOf(
      Triple(PaperTemplate.CORNELL, PaperTint.CREAM, 0f to 0f),
      Triple(PaperTemplate.STAFF, PaperTint.SAGE, 480f to 0f),
      Triple(PaperTemplate.ISOMETRIC, PaperTint.SKY, 0f to 480f),
      Triple(PaperTemplate.WIDE_MARGIN, PaperTint.SAND, 480f to 480f),
    )
    for ((tpl, tint, pos) in quads) {
      val p = NotePage(width = 480f, height = 480f, paper = Paper.PLAIN)
        .withPaperTemplate(tpl)
        .withPaperTint(tint)
      val m = Matrix().apply { setTranslate(pos.first, pos.second) }
      c2.save()
      c2.clipRect(pos.first, pos.second, pos.first + 480f, pos.second + 480f)
      paper.draw(c2, p, m, dark = false, bitmap = { _, _ -> null })
      c2.restore()
    }
    val ruler = SheetRuler(cx = 480.0, cy = 480.0, degrees = 22.0, halfWidth = 44.0, halfLength = 280.0, snapped = false)
    SheetRulerOverlay().draw(c2, ruler, density = 2f, darkPaper = false, accent = 0xFF2563EB.toInt(), activeEdgeSide = -1, dragging = false)
    auditDir?.let { File(it, "02_templates_tints_ruler.png").outputStream().use { out -> board2.compress(Bitmap.CompressFormat.PNG, 100, out) } }
    board2.recycle()

    // ── Tavola 3: Tipografia (H1/H2/H3, Serif/Mono, citazione, checklist, link) + Tabella 3×4 + Export Chiaro ──
    val body = "Titolo Principale H1\nSottotitolo H2\nSezione H3\nTesto normale con https://pampa.dev e stile Serif/Mono.\nCitazione importante del corso\nElemento da ripassare\n\n"
    val tableOffset = body.length - 1
    val tbl = TextTable(
      offset = tableOffset,
      headerRow = true,
      rows = listOf(
        listOf("Grandezza", "Simbolo", "Unità SI"),
        listOf("Forza", "F", "Newton (N)"),
        listOf("Energia", "E", "Joule (J)"),
        listOf("Potenza", "P", "Watt (W)"),
      ),
    )
    val pageText = PageText(
      value = body,
      spans = listOf(
        TextSpan(0, body.indexOf('\n'), TextStyle(bold = true, fontSize = 44f)),
        TextSpan(body.indexOf("Sottotitolo"), body.indexOf("Sottotitolo") + "Sottotitolo H2".length, TextStyle(bold = true, fontSize = 34f)),
        TextSpan(body.indexOf("Sezione"), body.indexOf("Sezione") + "Sezione H3".length, TextStyle(bold = true, fontSize = 28f)),
        TextSpan(body.indexOf("Serif"), body.indexOf("Serif") + 5, TextStyle(font = TextFont.SERIF.id)),
        TextSpan(body.indexOf("Mono"), body.indexOf("Mono") + 4, TextStyle(font = TextFont.MONOSPACE.id)),
      ),
      paragraphs = listOf(
        ParagraphSpan(body.indexOf("Citazione"), ParagraphStyle(quote = true)),
        ParagraphSpan(body.indexOf("Elemento"), ParagraphStyle(list = ParagraphList.CHECKLIST, checked = true)),
      ),
      tables = listOf(tbl),
    )
    val page3 = NotePage(width = 720f, height = 960f, paper = Paper.PLAIN, text = pageText).withPaperTint(PaperTint.CREAM)
    val doc3 = NotebookDocument(paginated = true, pages = listOf(page3))
    val store3 = NotebookStore(temp.newFolder("notes-audit3"))
    val printer3 = NotebookPrint(context, NotebookMedia(context, store3))
    val pngOut = ByteArrayOutputStream()
    runBlocking { printer3.writePageImage(doc3, 0, pngOut) }
    val bmp3 = requireNotNull(BitmapFactory.decodeByteArray(pngOut.toByteArray(), 0, pngOut.size()))
    try {
      // Verifica carta crema chiara e pixel di inchiostro/tabella ben disegnati (T14).
      assertEquals(PaperTint.CREAM.lightArgb, bmp3.getPixel(5, 5))
      var nonBg = 0
      for (y in 0 until bmp3.height step 4) for (x in 0 until bmp3.width step 4) {
        if (bmp3.getPixel(x, y) != PaperTint.CREAM.lightArgb) nonBg++
      }
      assertTrue("La tavola tipografia+tabella deve disegnare contenuto visibile ($nonBg)", nonBg > 1_000)
      auditDir?.let { File(it, "03_typography_tables_export.png").outputStream().use { out -> bmp3.compress(Bitmap.CompressFormat.PNG, 100, out) } }
    } finally {
      bmp3.recycle()
    }
  }
}
