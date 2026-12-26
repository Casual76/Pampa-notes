package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.SheetRuler
import dev.pampa.pampanotes.core.quaderno.library.FolderColor
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.eyedropperDock
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.PaperRenderer
import dev.pampa.pampanotes.quaderno.editor.SheetRulerOverlay
import dev.pampa.pampanotes.quaderno.library.LibraryFolderSheet
import dev.pampa.pampanotes.quaderno.library.LibrarySheet
import dev.pampa.pampanotes.quaderno.library.resolvedTone
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.output.PrintBudget
import dev.pampa.pampanotes.quaderno.output.PrintSlice
import dev.pampa.pampanotes.quaderno.tools.DockCapsule
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.PenPreset
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1040dp-h800dp-xhdpi")
class Lotto4StudioAppTest {
  @get:Rule val rule = createComposeRule()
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
    pointerId: Int = 0,
  ): MotionEvent {
    val props = arrayOf(MotionEvent.PointerProperties().apply {
      id = pointerId
      this.toolType = toolType
    })
    val coords = arrayOf(MotionEvent.PointerCoords().apply {
      this.x = x
      this.y = y
      pressure = 0.6f
      size = 0.1f
    })
    return MotionEvent.obtain(downTime, eventTime, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
  }

  private fun twoFingerEvent(
    action: Int,
    downTime: Long,
    eventTime: Long,
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
  ): MotionEvent {
    val props = arrayOf(
      MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER },
      MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER },
    )
    val coords = arrayOf(
      MotionEvent.PointerCoords().apply { x = x0; y = y0; pressure = 0.5f; size = 0.1f },
      MotionEvent.PointerCoords().apply { x = x1; y = y1; pressure = 0.5f; size = 0.1f },
    )
    return MotionEvent.obtain(downTime, eventTime, action, 2, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
  }

  private fun pixels(bitmap: Bitmap): IntArray = IntArray(bitmap.width * bitmap.height).also {
    bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
  }

  @Test fun paperTemplatesRenderVisuallyDistinctInLightAndDarkAndEnforcePrintHeightGuard() {
    val renderer = PaperRenderer()
    val renderedLight = mutableMapOf<PaperTemplate, IntArray>()
    val renderedDark = mutableMapOf<PaperTemplate, IntArray>()
    val base = NotePage(width = 600f, height = 840f, paper = Paper.PLAIN)
    val matrix = Matrix().apply { setScale(0.5f, 0.5f) }

    for (template in PaperTemplate.entries) {
      val page = base.withPaperTemplate(template)
      val bmpLight = createBitmap(300, 420)
      val bmpDark = createBitmap(300, 420)
      try {
        renderer.draw(Canvas(bmpLight), page, matrix, dark = false) { _, _ -> null }
        renderer.draw(Canvas(bmpDark), page, matrix, dark = true) { _, _ -> null }
        renderedLight[template] = pixels(bmpLight)
        renderedDark[template] = pixels(bmpDark)
      } finally {
        bmpLight.recycle()
        bmpDark.recycle()
      }
    }

    // Every special template must differ from plain STANDARD and from every other template, in both light and dark modes.
    for (a in PaperTemplate.entries) {
      for (b in PaperTemplate.entries) {
        if (a.ordinal < b.ordinal) {
          assertFalse("$a and $b must differ in light mode", renderedLight[a].contentEquals(renderedLight[b]))
          assertFalse("$a and $b must differ in dark mode", renderedDark[a].contentEquals(renderedDark[b]))
        }
      }
    }

    // Print height guard must apply to special templates even when page.paper == Paper.PLAIN.
    val media = NotebookMedia(context, NotebookStore(File(app.cacheDir, "lotto4-print-guard")))
    val printer = NotebookPrint(context, media)
    val hugeTemplateDoc = NotebookDocument(
      pages = listOf(NotePage(width = 100f, height = 8000f, paper = Paper.PLAIN).withPaperTemplate(PaperTemplate.ISOMETRIC)),
      paginated = true,
    )
    try {
      assertThrows(IllegalArgumentException::class.java) {
        runBlocking { printer.writePageImage(hugeTemplateDoc, 0, ByteArrayOutputStream()) }
      }
    } finally {
      File(app.cacheDir, "lotto4-print-guard").deleteRecursively()
    }
  }

  @Test fun talkBackMovesAndTurnsOnlyTheVisibleRulerWithoutEditingThePaper() {
    val sheet = laidOutSheet()
    val view = sheet.transform
    val page = sheet.page
    sheet.onChange = { fail("Unexpected edit") }
    sheet.onUndoGesture = { fail("Unexpected undo") }
    val snaps = mutableListOf<Int>()
    sheet.onRulerSnap = { snaps += it }
    val actions = listOf(R.string.qlottodf_ruler_up, R.string.qlottodf_ruler_down, R.string.qlottodf_ruler_left,
      R.string.qlottodf_ruler_right, R.string.qlottodf_ruler_turn_left, R.string.qlottodf_ruler_turn_right)
    fun offered() = AccessibilityNodeInfo.obtain().also(sheet::onInitializeAccessibilityNodeInfo).actionList.filter { it.id in actions }
    fun hidden() {
      assertTrue(offered().isEmpty())
      for (action in actions) assertFalse(sheet.performAccessibilityAction(action, null))
    }
    hidden()
    sheet.rulerVisible = true
    val start = checkNotNull(sheet.ruler)
    assertEquals(actions.toSet(), offered().map { it.id }.toSet())
    for (action in offered()) assertEquals(app.getString(action.id), action.label)
    fun use(action: Int) = assertTrue(sheet.performAccessibilityAction(action, null))
    use(R.string.qlottodf_ruler_down)
    assertTrue(sheet.ruler!!.cy > start.cy)
    use(R.string.qlottodf_ruler_up)
    use(R.string.qlottodf_ruler_right)
    assertTrue(sheet.ruler!!.cx > start.cx)
    use(R.string.qlottodf_ruler_left)
    assertEquals(start, sheet.ruler)
    repeat(9) { use(R.string.qlottodf_ruler_turn_right) }
    assertEquals(45, sheet.ruler!!.displayDegrees)
    assertEquals(listOf(30, 45), snaps)
    use(R.string.qlottodf_ruler_turn_left)
    assertEquals(40, sheet.ruler!!.displayDegrees)
    repeat(150) { sheet.performAccessibilityAction(R.string.qlottodf_ruler_left, null) }
    assertEquals(start.halfWidth, sheet.ruler!!.cx, .001)
    assertSame(view, sheet.transform)
    assertSame(page, sheet.page)
    sheet.eyedropperActive = true
    hidden()
    sheet.eyedropperActive = false
    sheet.rulerVisible = false
    hidden()
  }

  @Test fun virtualRulerDragTwoFingerRotateWithoutUndoAndEdgeLockedStraightStroke() {
    val sheet = laidOutSheet(tools = NotebookTools(selected = EditorTool.PEN, shapes = true))
    var undoCount = 0
    sheet.onUndoGesture = { undoCount++ }
    sheet.rulerVisible = true
    val initial = requireNotNull(sheet.ruler)
    assertEquals(0, initial.displayDegrees)

    // 1. Finger drag on ruler body moves ruler without panning the page or leaving strokes.
    val beforeTransform = sheet.transform
    val t0 = 1000L
    val downBody = pointerEvent(MotionEvent.ACTION_DOWN, t0, t0, initial.cx.toFloat(), initial.cy.toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    val moveBody = pointerEvent(MotionEvent.ACTION_MOVE, t0, t0 + 30, (initial.cx + 80.0).toFloat(), (initial.cy + 40.0).toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    val upBody = pointerEvent(MotionEvent.ACTION_UP, t0, t0 + 60, (initial.cx + 80.0).toFloat(), (initial.cy + 40.0).toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    sheet.dispatchTouchEvent(downBody); downBody.recycle()
    sheet.dispatchTouchEvent(moveBody); moveBody.recycle()
    sheet.dispatchTouchEvent(upBody); upBody.recycle()
    val moved = requireNotNull(sheet.ruler)
    assertEquals(initial.cx + 80.0, moved.cx, 1.0)
    assertEquals(initial.cy + 40.0, moved.cy, 1.0)
    assertEquals(beforeTransform, sheet.transform)
    assertEquals(0, sheet.page.strokes.size)

    // 2. Two-finger rotate on ruler rotates it smoothly to 45° snap and NEVER fires 2-finger Undo.
    val t1 = 2000L
    val f0Down = pointerEvent(MotionEvent.ACTION_DOWN, t1, t1, (moved.cx - 80.0).toFloat(), moved.cy.toFloat(), MotionEvent.TOOL_TYPE_FINGER, 0)
    val f1Down = twoFingerEvent(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t1, t1 + 10,
      (moved.cx - 80.0).toFloat(), moved.cy.toFloat(), (moved.cx + 80.0).toFloat(), moved.cy.toFloat())
    val rotMove = twoFingerEvent(MotionEvent.ACTION_MOVE, t1, t1 + 40,
      (moved.cx - 56.0).toFloat(), (moved.cy - 56.0).toFloat(), (moved.cx + 56.0).toFloat(), (moved.cy + 56.0).toFloat())
    val f1Up = twoFingerEvent(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t1, t1 + 70,
      (moved.cx - 56.0).toFloat(), (moved.cy - 56.0).toFloat(), (moved.cx + 56.0).toFloat(), (moved.cy + 56.0).toFloat())
    val f0Up = pointerEvent(MotionEvent.ACTION_UP, t1, t1 + 90, (moved.cx - 56.0).toFloat(), (moved.cy - 56.0).toFloat(), MotionEvent.TOOL_TYPE_FINGER, 0)
    sheet.dispatchTouchEvent(f0Down); f0Down.recycle()
    sheet.dispatchTouchEvent(f1Down); f1Down.recycle()
    sheet.dispatchTouchEvent(rotMove); rotMove.recycle()
    sheet.dispatchTouchEvent(f1Up); f1Up.recycle()
    sheet.dispatchTouchEvent(f0Up); f0Up.recycle()
    val rotated = requireNotNull(sheet.ruler)
    assertEquals(45, rotated.displayDegrees)
    assertTrue(rotated.snapped)
    assertEquals("Two-finger ruler rotation must not trigger 2-finger Undo", 0, undoCount)

    // 3. Stylus stroke starting near bottom edge of horizontal ruler snaps strictly collinear despite noisy Y wobble.
    sheet.ruler = SheetRuler.centeredIn(1080.0, 1528.0, sheet.resources.displayMetrics.density.toDouble())
    val horiz = requireNotNull(sheet.ruler)
    val edgeY = (horiz.cy + horiz.halfWidth + 4.0).toFloat()
    val t2 = 3000L
    val sDown = pointerEvent(MotionEvent.ACTION_DOWN, t2, t2, 240f, edgeY, MotionEvent.TOOL_TYPE_STYLUS)
    val sMove1 = pointerEvent(MotionEvent.ACTION_MOVE, t2, t2 + 20, 460f, edgeY + 25f, MotionEvent.TOOL_TYPE_STYLUS)
    val sMove2 = pointerEvent(MotionEvent.ACTION_MOVE, t2, t2 + 40, 720f, edgeY - 18f, MotionEvent.TOOL_TYPE_STYLUS)
    val sUp = pointerEvent(MotionEvent.ACTION_UP, t2, t2 + 60, 820f, edgeY + 12f, MotionEvent.TOOL_TYPE_STYLUS)
    sheet.dispatchTouchEvent(sDown); sDown.recycle()
    sheet.dispatchTouchEvent(sMove1); sMove1.recycle()
    sheet.dispatchTouchEvent(sMove2); sMove2.recycle()
    sheet.dispatchTouchEvent(sUp); sUp.recycle()

    assertEquals(1, sheet.page.strokes.size)
    val pts = sheet.page.strokes.single().points
    assertTrue("Expected at least 3 samples on ruler stroke", pts.size >= 3)
    val y0 = pts.y(0)
    for (i in 1 until pts.size) {
      assertEquals("Every ruler-locked sample must share identical Y along 0° edge", y0, pts.y(i), 0.5f)
    }

    // 4. Overlay draws cleanly and hides in readingOnly mode.
    val bmp = createBitmap(1080, 1528)
    try {
      sheet.draw(Canvas(bmp))
      sheet.readingOnly = true
      assertNull(sheet.effectiveRuler)
    } finally {
      bmp.recycle()
    }
  }

  @Test fun eyedropperSamplesCleanSceneWithoutOverlaysAndCancelsCleanly() {
    // Draw a solid crimson stroke across the center of a white page.
    val crimson = 0xFFD92638.toInt()
    val stroke = PenStroke(
      id = "crimson-bar",
      brush = Brush.MONOLINE,
      color = crimson,
      width = 140f,
      points = InkPoints.Builder(2).apply {
        add(200f, 700f, 0)
        add(880f, 700f, 20)
      }.build(),
    )
    val sheet = laidOutSheet(page = NotePage(width = 1080f, height = 1528f, strokes = listOf(stroke)))
    // Enable ruler right on top of the crimson stroke to verify eyedropper ignores temporary overlays!
    sheet.rulerVisible = true
    sheet.ruler = SheetRuler.centeredIn(1080.0, 1528.0, sheet.resources.displayMetrics.density.toDouble())
    var picked: Int? = null
    sheet.onColorPicked = { picked = it }
    sheet.eyedropperActive = true

    val samplePt = sheet.pageToScreen(dev.pampa.pampanotes.core.quaderno.input.SheetPoint(540.0, 700.0))
    val t = 4000L
    val down = pointerEvent(MotionEvent.ACTION_DOWN, t, t, samplePt.x.toFloat(), samplePt.y.toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    val move = pointerEvent(MotionEvent.ACTION_MOVE, t, t + 16, samplePt.x.toFloat(), samplePt.y.toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    val up = pointerEvent(MotionEvent.ACTION_UP, t, t + 32, samplePt.x.toFloat(), samplePt.y.toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    sheet.dispatchTouchEvent(down); down.recycle()
    sheet.dispatchTouchEvent(move); move.recycle()
    // Draw while eyedropping to exercise loupe overlay rendering.
    val bmp = createBitmap(1080, 1528)
    try { sheet.draw(Canvas(bmp)) } finally { bmp.recycle() }
    sheet.dispatchTouchEvent(up); up.recycle()

    val sampled = requireNotNull(picked)
    assertTrue("Expected crimson red channel, got #${Integer.toHexString(sampled)}", abs(Color.red(sampled) - Color.red(crimson)) <= 8)
    assertTrue("Expected crimson green channel, got #${Integer.toHexString(sampled)}", abs(Color.green(sampled) - Color.green(crimson)) <= 8)
    assertTrue("Expected crimson blue channel, got #${Integer.toHexString(sampled)}", abs(Color.blue(sampled) - Color.blue(crimson)) <= 8)
    assertEquals("Sampled color must always be opaque", 255, Color.alpha(sampled))

    // Cancel must not fire onColorPicked.
    picked = null
    val down2 = pointerEvent(MotionEvent.ACTION_DOWN, t + 100, t + 100, samplePt.x.toFloat(), samplePt.y.toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    val cancel = pointerEvent(MotionEvent.ACTION_CANCEL, t + 100, t + 120, samplePt.x.toFloat(), samplePt.y.toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    sheet.dispatchTouchEvent(down2); down2.recycle()
    sheet.dispatchTouchEvent(cancel); cancel.recycle()
    assertNull(picked)
  }

  @Test fun manualFolderColorOverridesIconDefaultAndPersistsInFolderSheet() {
    val autoFolder = LibraryFolder("Storia")
    assertEquals(FluidTone.Warning, autoFolder.resolvedTone("Storia"))
    val manualFolder = LibraryFolder("Storia", color = FolderColor.INFO)
    assertEquals(FluidTone.Info, manualFolder.resolvedTone("Storia"))
    val futureFolder = LibraryFolder("Storia", color = "unknown_v99")
    assertEquals(FluidTone.Warning, futureFolder.resolvedTone("Storia"))

    var saved: LibraryFolder? = null
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop)) {
              LibraryFolderSheet(
                sheet = LibrarySheet.Create,
                library = LibraryPreferences(),
                names = mapOf(NoteInfo.ROOT to "Note"),
                onDismiss = {},
                onPaper = {},
                onFolder = { saved = it },
                selectedFolders = emptySet(),
                onMoveNotes = {},
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    rule.onNode(hasSetTextAction()).performTextInput("Chimica")
    rule.onNodeWithContentDescription(context.getString(R.string.qlotto4_folder_color_danger)).performClick()
    rule.onNodeWithText(context.getString(R.string.qlibrary_save)).performClick()
    rule.waitForIdle()
    assertEquals("Chimica", saved?.name)
    assertEquals(FolderColor.DANGER, saved?.color)
  }

  @Test fun settingsPanesAdaptBetweenSinglePanePhoneAndTwoPaneTabletPreservingSelection() {
    var paneWidth by mutableStateOf(400.dp)
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.width(paneWidth).fillMaxHeight()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop)) {
              QuadernoSettingsPage(
                previewTypes = false,
                onPreviewTypes = {},
                onClose = {},
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    // Below 840 dp -> single-pane section list (detail rows not shown yet).
    rule.onNodeWithTag("qsettings:section:Library").assertIsDisplayed()
    assertTrue(rule.onAllNodesWithText(context.getString(R.string.qnav_settings_clear_recents)).fetchSemanticsNodes().isEmpty())

    // Tap Library -> opens detail pane on phone.
    rule.onNodeWithTag("qsettings:section:Library").performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qnav_settings_clear_recents)).assertIsDisplayed()

    // Rotate / expand to tablet (>= 840 dp) -> two panes side-by-side preserving Library selection!
    rule.runOnIdle { paneWidth = 960.dp }
    rule.waitForIdle()
    rule.onNodeWithTag(FluidSettingsPanesTags.ListPane).assertIsDisplayed()
    rule.onNodeWithTag(FluidSettingsPanesTags.DetailPane).assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.qnav_settings_clear_recents)).assertIsDisplayed()
  }

  @Test fun eyedropperHandlesPalmPlusStylusAndNarrowViewportLoupeAndHidesRuler() {
    // H2 · Eyedropper hides ruler while active without losing its geometry, and restores it afterward.
    val teal = 0xFF0E9F6E.toInt()
    val stroke = PenStroke(
      id = "teal-bar",
      brush = Brush.MONOLINE,
      color = teal,
      width = 160f,
      points = InkPoints.Builder(2).apply {
        add(150f, 600f, 0)
        add(900f, 600f, 20)
      }.build(),
    )
    val sheet = laidOutSheet(page = NotePage(width = 1080f, height = 1528f, strokes = listOf(stroke)))
    sheet.rulerVisible = true
    assertNotNull(sheet.effectiveRuler)
    var picked: Int? = null
    sheet.onColorPicked = { picked = it }
    sheet.eyedropperActive = true
    assertNull("Ruler must be hidden while eyedropper is active (H2)", sheet.effectiveRuler)

    // H1 · Palm down first (touchMajor >= 160 dp) + S Pen ACTION_POINTER_DOWN + S Pen ACTION_POINTER_UP commits color!
    val d = sheet.resources.displayMetrics.density
    val samplePt = sheet.pageToScreen(dev.pampa.pampanotes.core.quaderno.input.SheetPoint(540.0, 600.0))
    val t = 5000L
    val palmProps = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
    val palmCoords = arrayOf(MotionEvent.PointerCoords().apply { x = 100f; y = 900f; touchMajor = 200f * d })
    val palmDown = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 1, palmProps, palmCoords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val bothProps = arrayOf(
      MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER },
      MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_STYLUS },
    )
    val bothCoords = arrayOf(
      MotionEvent.PointerCoords().apply { x = 100f; y = 900f; touchMajor = 200f * d },
      MotionEvent.PointerCoords().apply { x = samplePt.x.toFloat(); y = samplePt.y.toFloat(); pressure = 0.6f },
    )
    val stylusDown = MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, bothProps, bothCoords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val stylusUp = MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, bothProps, bothCoords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val palmUp = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, 1, palmProps, palmCoords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    sheet.dispatchTouchEvent(palmDown); palmDown.recycle()
    sheet.dispatchTouchEvent(stylusDown); stylusDown.recycle()
    sheet.dispatchTouchEvent(stylusUp); stylusUp.recycle()
    sheet.dispatchTouchEvent(palmUp); palmUp.recycle()

    val sampled = requireNotNull(picked)
    assertTrue(abs(Color.red(sampled) - Color.red(teal)) <= 8)
    assertTrue(abs(Color.green(sampled) - Color.green(teal)) <= 8)
    assertTrue(abs(Color.blue(sampled) - Color.blue(teal)) <= 8)

    // Deactivating eyedropper restores ruler immediately.
    sheet.eyedropperActive = false
    assertNotNull(sheet.effectiveRuler)

    // B2 · Narrow viewport (< 72 dp) + dragging outside sheet bounds must never throw during loupe draw.
    val narrow = NotebookSheet(context).apply {
      wet.enabled = false
      bind(NotePage(width = 600f, height = 840f), NotebookTools(), dark = false, paginated = true)
      measure(View.MeasureSpec.makeMeasureSpec(60, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY))
      layout(0, 0, 60, 80)
      eyedropperActive = true
    }
    val dOut = pointerEvent(MotionEvent.ACTION_DOWN, t + 100, t + 100, 30f, 40f, MotionEvent.TOOL_TYPE_FINGER)
    val mOut = pointerEvent(MotionEvent.ACTION_MOVE, t + 100, t + 120, -20f, 200f, MotionEvent.TOOL_TYPE_FINGER)
    narrow.dispatchTouchEvent(dOut); dOut.recycle()
    narrow.dispatchTouchEvent(mOut); mOut.recycle()
    val tinyBmp = createBitmap(60, 80)
    try { narrow.draw(Canvas(tinyBmp)) } finally { tinyBmp.recycle() }
  }

  @Test fun rulerGuardsPalmAndThirdFingerAndWideUndoAndOffSheetAndStylusButtonReset() {
    val sheet = laidOutSheet(tools = NotebookTools(selected = EditorTool.PEN))
    var undoCount = 0
    var wheelOpened = 0
    sheet.onUndoGesture = { undoCount++ }
    sheet.onWheel = { if (it != null) wheelOpened++ }
    sheet.rulerVisible = true
    val r = requireNotNull(sheet.ruler)
    val d = sheet.resources.displayMetrics.density

    // H6 · Palm as 2nd pointer while dragging ruler must NOT rotate ruler AND must NOT pinch/pan the sheet,
    // while finger 0 keeps translating the ruler cleanly.
    val transformBeforePalm = sheet.transform
    val t0 = 6000L
    val props = arrayOf(
      MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER },
      MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER },
    )
    val coordsStart = arrayOf(
      MotionEvent.PointerCoords().apply { x = r.cx.toFloat(); y = r.cy.toFloat(); touchMajor = 10f },
      MotionEvent.PointerCoords().apply { x = (r.cx + 120).toFloat(); y = r.cy.toFloat(); touchMajor = 200f * d },
    )
    val coordsMove = arrayOf(
      MotionEvent.PointerCoords().apply { x = (r.cx + 30).toFloat(); y = (r.cy + 20).toFloat(); touchMajor = 10f },
      MotionEvent.PointerCoords().apply { x = (r.cx + 220).toFloat(); y = (r.cy + 180).toFloat(); touchMajor = 200f * d },
    )
    val d0 = pointerEvent(MotionEvent.ACTION_DOWN, t0, t0, r.cx.toFloat(), r.cy.toFloat(), MotionEvent.TOOL_TYPE_FINGER, 0)
    val p1Down = MotionEvent.obtain(t0, t0 + 10, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, props, coordsStart, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val pMove = MotionEvent.obtain(t0, t0 + 30, MotionEvent.ACTION_MOVE, 2, props, coordsMove, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val p1Up = MotionEvent.obtain(t0, t0 + 50, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, props, coordsMove, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val u0 = pointerEvent(MotionEvent.ACTION_UP, t0, t0 + 60, (r.cx + 30).toFloat(), (r.cy + 20).toFloat(), MotionEvent.TOOL_TYPE_FINGER, 0)
    sheet.dispatchTouchEvent(d0); d0.recycle()
    sheet.dispatchTouchEvent(p1Down); p1Down.recycle()
    sheet.dispatchTouchEvent(pMove); pMove.recycle()
    sheet.dispatchTouchEvent(p1Up); p1Up.recycle()
    sheet.dispatchTouchEvent(u0); u0.recycle()
    val rAfterPalm = requireNotNull(sheet.ruler)
    assertEquals("Palm 2nd pointer must not rotate ruler", 0, rAfterPalm.displayDegrees)
    assertEquals("Ruler must continue following finger 0 horizontally during palm", r.cx + 30.0, rAfterPalm.cx, 1.0)
    assertEquals("Ruler must continue following finger 0 vertically during palm", r.cy + 20.0, rAfterPalm.cy, 1.0)
    assertEquals("Palm 2nd pointer during ruler drag must not pan/zoom sheet", transformBeforePalm, sheet.transform)

    // H6 · 3rd finger landing during TWO_FINGER ruler rotation is ignored and spreading pointers 0+1 does not pinch sheet.
    val t3rd = 6500L
    val r2 = requireNotNull(sheet.ruler)
    val threeProps = arrayOf(
      MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER },
      MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER },
      MotionEvent.PointerProperties().apply { id = 2; toolType = MotionEvent.TOOL_TYPE_FINGER },
    )
    val threeCoords = arrayOf(
      MotionEvent.PointerCoords().apply { x = (r2.cx - 80).toFloat(); y = r2.cy.toFloat() },
      MotionEvent.PointerCoords().apply { x = (r2.cx + 80).toFloat(); y = r2.cy.toFloat() },
      MotionEvent.PointerCoords().apply { x = 100f; y = 100f },
    )
    val threeCoordsSpread = arrayOf(
      MotionEvent.PointerCoords().apply { x = (r2.cx - 160).toFloat(); y = r2.cy.toFloat() },
      MotionEvent.PointerCoords().apply { x = (r2.cx + 160).toFloat(); y = r2.cy.toFloat() },
      MotionEvent.PointerCoords().apply { x = 100f; y = 100f },
    )
    val f0d = pointerEvent(MotionEvent.ACTION_DOWN, t3rd, t3rd, (r2.cx - 80).toFloat(), r2.cy.toFloat(), MotionEvent.TOOL_TYPE_FINGER, 0)
    val f1d = twoFingerEvent(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t3rd, t3rd + 10,
      (r2.cx - 80).toFloat(), r2.cy.toFloat(), (r2.cx + 80).toFloat(), r2.cy.toFloat())
    val f2d = MotionEvent.obtain(t3rd, t3rd + 20, MotionEvent.ACTION_POINTER_DOWN or (2 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 3, threeProps, threeCoords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val f2m = MotionEvent.obtain(t3rd, t3rd + 25, MotionEvent.ACTION_MOVE, 3, threeProps, threeCoordsSpread, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val f2u = MotionEvent.obtain(t3rd, t3rd + 30, MotionEvent.ACTION_POINTER_UP or (2 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 3, threeProps, threeCoordsSpread, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val f1u = twoFingerEvent(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t3rd, t3rd + 40,
      (r2.cx - 160).toFloat(), r2.cy.toFloat(), (r2.cx + 160).toFloat(), r2.cy.toFloat())
    val f0u = pointerEvent(MotionEvent.ACTION_UP, t3rd, t3rd + 50, (r2.cx - 160).toFloat(), r2.cy.toFloat(), MotionEvent.TOOL_TYPE_FINGER, 0)
    sheet.dispatchTouchEvent(f0d); f0d.recycle()
    sheet.dispatchTouchEvent(f1d); f1d.recycle()
    sheet.dispatchTouchEvent(f2d); f2d.recycle()
    sheet.dispatchTouchEvent(f2m); f2m.recycle()
    sheet.dispatchTouchEvent(f2u); f2u.recycle()
    sheet.dispatchTouchEvent(f1u); f1u.recycle()
    sheet.dispatchTouchEvent(f0u); f0u.recycle()
    assertEquals("3rd finger during ruler rotation must not pinch/pan sheet", transformBeforePalm, sheet.transform)

    // H6 · If one pointer lifts from TWO_FINGER leaving a palm survivor, ruler cancels instead of dragging with palm.
    val tSurv = 6650L
    val r3 = requireNotNull(sheet.ruler)
    val survProps = arrayOf(
      MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER },
      MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER },
    )
    val survDownCoords = arrayOf(
      MotionEvent.PointerCoords().apply { x = (r3.cx - 60).toFloat(); y = r3.cy.toFloat(); touchMajor = 10f },
      MotionEvent.PointerCoords().apply { x = (r3.cx + 60).toFloat(); y = r3.cy.toFloat(); touchMajor = 10f },
    )
    val survPalmUpCoords = arrayOf(
      MotionEvent.PointerCoords().apply { x = (r3.cx - 60).toFloat(); y = r3.cy.toFloat(); touchMajor = 200f * d },
      MotionEvent.PointerCoords().apply { x = (r3.cx + 60).toFloat(); y = r3.cy.toFloat(); touchMajor = 10f },
    )
    val survSingleProp = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
    val survPalmMoveCoords = arrayOf(
      MotionEvent.PointerCoords().apply { x = (r3.cx + 90).toFloat(); y = (r3.cy + 100).toFloat(); touchMajor = 200f * d },
    )
    val s0d = pointerEvent(MotionEvent.ACTION_DOWN, tSurv, tSurv, (r3.cx - 60).toFloat(), r3.cy.toFloat(), MotionEvent.TOOL_TYPE_FINGER, 0)
    val s1d = MotionEvent.obtain(tSurv, tSurv + 10, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, survProps, survDownCoords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val s1u = MotionEvent.obtain(tSurv, tSurv + 20, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, survProps, survPalmUpCoords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val s0m = MotionEvent.obtain(tSurv, tSurv + 35, MotionEvent.ACTION_MOVE, 1, survSingleProp, survPalmMoveCoords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val s0u = MotionEvent.obtain(tSurv, tSurv + 45, MotionEvent.ACTION_UP, 1, survSingleProp, survPalmMoveCoords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    sheet.dispatchTouchEvent(s0d); s0d.recycle()
    sheet.dispatchTouchEvent(s1d); s1d.recycle()
    sheet.dispatchTouchEvent(s1u); s1u.recycle()
    sheet.dispatchTouchEvent(s0m); s0m.recycle()
    sheet.dispatchTouchEvent(s0u); s0u.recycle()
    val r3After = requireNotNull(sheet.ruler)
    assertEquals("Palm survivor from TWO_FINGER must not move ruler X", r3.cx, r3After.cx, 0.5)
    assertEquals("Palm survivor from TWO_FINGER must not move ruler Y", r3.cy, r3After.cy, 0.5)
    assertEquals("Palm survivor from TWO_FINGER must not rotate ruler", r3.displayDegrees, r3After.displayDegrees)
    assertEquals("Palm survivor from TWO_FINGER must not pan/zoom sheet", transformBeforePalm, sheet.transform)

    // H3 · Starting stylus stroke along ruler edge in off-sheet grey margin (75% zoom) suppresses stroke cleanly.
    val zoomedOut = requireNotNull(sheet.transform).zoomBy(0.75, dev.pampa.pampanotes.core.quaderno.input.ScreenPoint(540.0, 764.0))
    sheet.display(zoomedOut)
    val pageLeftScreen = sheet.pageScreenRect().left
    assertTrue("Expected grey surround on left at 75% zoom", pageLeftScreen > 40f)
    val rOff = requireNotNull(sheet.ruler)
    val offDown = pointerEvent(MotionEvent.ACTION_DOWN, 6800L, 6800L, (pageLeftScreen - 20f).coerceAtLeast(4f), (rOff.cy + rOff.halfWidth + 2.0).toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    val offMove = pointerEvent(MotionEvent.ACTION_MOVE, 6800L, 6820L, pageLeftScreen + 120f, (rOff.cy + rOff.halfWidth + 2.0).toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    val offUp = pointerEvent(MotionEvent.ACTION_UP, 6800L, 6840L, pageLeftScreen + 120f, (rOff.cy + rOff.halfWidth + 2.0).toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    sheet.dispatchTouchEvent(offDown); offDown.recycle()
    sheet.dispatchTouchEvent(offMove); offMove.recycle()
    sheet.dispatchTouchEvent(offUp); offUp.recycle()
    assertEquals("Off-sheet stylus touch along ruler edge must not draw on border (H3)", 0, sheet.page.strokes.size)

    // M6 · Cancelling eyedropper and synchronously invoking showWheel() opens wheel on the very first call.
    sheet.eyedropperActive = true
    sheet.showWheel()
    assertEquals("showWheel must stay blocked while eyedropperActive is true", 0, wheelOpened)
    sheet.eyedropperActive = false
    sheet.showWheel()
    assertEquals("Syncing eyedropperActive=false before showWheel must open wheel on 1st tap (M6)", 1, wheelOpened)
    wheelOpened = 0

    // L3 · Wide 2-finger tap well above/below centered ruler still fires 2-finger Undo.
    val rNow = requireNotNull(sheet.ruler)
    val t1 = 7000L
    val wDown0 = pointerEvent(MotionEvent.ACTION_DOWN, t1, t1, rNow.cx.toFloat(), (rNow.cy - 250).toFloat(), MotionEvent.TOOL_TYPE_FINGER, 0)
    val wDown1 = twoFingerEvent(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t1, t1 + 10,
      rNow.cx.toFloat(), (rNow.cy - 250).toFloat(), rNow.cx.toFloat(), (rNow.cy + 250).toFloat())
    val wUp1 = twoFingerEvent(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t1, t1 + 40,
      rNow.cx.toFloat(), (rNow.cy - 250).toFloat(), rNow.cx.toFloat(), (rNow.cy + 250).toFloat())
    val wUp0 = pointerEvent(MotionEvent.ACTION_UP, t1, t1 + 50, rNow.cx.toFloat(), (rNow.cy - 250).toFloat(), MotionEvent.TOOL_TYPE_FINGER, 0)
    sheet.dispatchTouchEvent(wDown0); wDown0.recycle()
    sheet.dispatchTouchEvent(wDown1); wDown1.recycle()
    sheet.dispatchTouchEvent(wUp1); wUp1.recycle()
    sheet.dispatchTouchEvent(wUp0); wUp0.recycle()
    assertEquals("Wide 2-finger tap straddling ruler must still trigger Undo", 1, undoCount)

    // M1 · Stylus dragging ruler body cleanly resets StylusButton so hover side-button release still opens wheel.
    val t2 = 8000L
    val stDown = pointerEvent(MotionEvent.ACTION_DOWN, t2, t2, rNow.cx.toFloat(), rNow.cy.toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    val stUp = pointerEvent(MotionEvent.ACTION_UP, t2, t2 + 30, (rNow.cx + 20).toFloat(), rNow.cy.toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    sheet.dispatchTouchEvent(stDown); stDown.recycle()
    sheet.dispatchTouchEvent(stUp); stUp.recycle()
    val sProp = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
    val sCoord = arrayOf(MotionEvent.PointerCoords().apply { x = 400f; y = 400f })
    val hIdle = MotionEvent.obtain(t2 + 90, t2 + 90, MotionEvent.ACTION_HOVER_MOVE, 1, sProp, sCoord, 0, 0, 1f, 1f, 0, 0, 0, 0)
    val hPress = MotionEvent.obtain(t2 + 100, t2 + 100, MotionEvent.ACTION_HOVER_MOVE, 1, sProp, sCoord, 0, MotionEvent.BUTTON_STYLUS_PRIMARY, 1f, 1f, 0, 0, 0, 0)
    val hRelease = MotionEvent.obtain(t2 + 100, t2 + 140, MotionEvent.ACTION_HOVER_MOVE, 1, sProp, sCoord, 0, 0, 1f, 1f, 0, 0, 0, 0)
    sheet.dispatchGenericMotionEvent(hIdle); hIdle.recycle()
    sheet.dispatchGenericMotionEvent(hPress); hPress.recycle()
    sheet.dispatchGenericMotionEvent(hRelease); hRelease.recycle()
    assertEquals("Stylus hover button release after ruler drag must still open wheel (M1)", 1, wheelOpened)
  }

  @Test fun printBudgetAccountsForSpecialTemplatesOnPlainPaperAndEditSheetPreservesFutureFolderColor() {
    // H4 · PrintBudget must account vector cost for all 4 special templates even when page.paper == Paper.PLAIN.
    for (template in listOf(PaperTemplate.CORNELL, PaperTemplate.STAFF, PaperTemplate.ISOMETRIC, PaperTemplate.WIDE_MARGIN)) {
      val page = NotePage(width = 600f, height = 840f, paper = Paper.PLAIN).withPaperTemplate(template)
      val budget = PrintBudget()
      val layers = runBlocking { budget.plan(page, listOf(PrintSlice(0f, 840f, 600, 840)), text = null) }
      assertTrue("PrintBudget must count vector cost for $template", layers.single().vectorCost > 0L)
    }

    // H7 + L4 · the eyedropper dock keeps its Close button visible at 2.0x font scale on 320dp phone,
    // AND LibraryFolderSheet Edit preserves reconstructed/trashedAt/unknown future color on rename.
    var edited: LibraryFolder? = null
    val futureFolder = LibraryFolder("Storia", parentId = NoteInfo.ROOT, icon = "history", reconstructed = false, color = "aurora_v99")
    val prefs = LibraryPreferences().put("f1", futureFolder).visit("f1")
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalDensity provides Density(LocalDensity.current.density, fontScale = 2.0f),
        ) {
          Box(Modifier.width(320.dp).fillMaxHeight()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop)) {
              DockCapsule(Modifier.align(Alignment.BottomCenter)) { eyedropperDock {} }
              LibraryFolderSheet(
                sheet = LibrarySheet.Edit,
                library = prefs,
                names = mapOf(NoteInfo.ROOT to "Note", "f1" to "Storia"),
                onDismiss = {},
                onPaper = {},
                onFolder = { edited = it },
                selectedFolders = emptySet(),
                onMoveNotes = {},
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    val closeBtn = rule.onNodeWithContentDescription(context.getString(R.string.qlotto4_eyedropper_cancel))
    closeBtn.assertIsDisplayed()
    assertTrue("Close button must not be crushed to 0 width at 200% font scale (H7)", closeBtn.fetchSemanticsNode().boundsInRoot.width >= 32f)

    // Save in Edit mode without touching color -> preserves unknown future color "aurora_v99"!
    rule.onNodeWithText(context.getString(R.string.qlibrary_save)).performClick()
    rule.waitForIdle()
    assertEquals("aurora_v99", edited?.color)
    assertEquals(NoteInfo.ROOT, edited?.parentId)
  }
}
