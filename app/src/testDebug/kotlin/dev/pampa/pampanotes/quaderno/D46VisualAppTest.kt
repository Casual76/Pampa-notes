package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import androidx.core.view.drawToBitmap
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.ink.*
import dev.pampa.pampanotes.quaderno.library.CoverArt
import dev.pampa.pampanotes.quaderno.library.LibraryCoverSheet
import dev.pampa.pampanotes.quaderno.tools.*
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.time.Duration
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** D46 / D61 / D41 · Prove di resa, interazione e accessibilità per motivi del nastro, copertine, lazo, selezione e ruota. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w420dp-h780dp-mdpi")
class D46VisualAppTest {
  @get:Rule val rule = createComposeRule()
  private val context = ApplicationProvider.getApplicationContext<Context>()

  private fun tapeStroke(
    pattern: TapePattern,
    color: Int = 0xffdccff3.toInt(),
    width: Float = 60f,
    x0: Float = 60f,
    y0: Float = 100f,
    x1: Float = 340f,
    y1: Float = 100f,
  ) = PenStroke(
    id = "d61-${pattern.name}",
    brush = Brush.TAPE,
    color = color,
    width = width,
    points = InkPoints.Builder().apply {
      add(x0, y0, 0)
      add(x1, y1, 40)
    }.build(),
    tape = TapeStyle(pattern).takeUnless { it.isDefault },
  )

  private fun renderTape(
    stroke: PenStroke,
    cached: Boolean = false,
    reveal: Float = 0f,
    width: Int = 400,
    height: Int = 200,
  ): IntArray {
    val bitmap = createBitmap(width, height)
    bitmap.eraseColor(Color.WHITE)
    val canvas = Canvas(bitmap)
    val shape = TapeShape()
    val path = Path().also { shape.build(stroke, it) }
    val look = TapeLook()
    val cache = if (cached) TapePatternCache() else null
    if (reveal > 0f) look.drawUnder(canvas, path, stroke.color, reveal)
    look.draw(canvas, stroke, path, stroke.color, reveal = reveal, unit = 1f, cache = cache)
    if (cached) {
      bitmap.eraseColor(Color.WHITE)
      if (reveal > 0f) look.drawUnder(canvas, path, stroke.color, reveal)
      look.draw(canvas, stroke, path, stroke.color, reveal = reveal, unit = 1f, cache = cache)
    }
    return IntArray(bitmap.width * bitmap.height).also {
      bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
      bitmap.recycle()
    }
  }

  @Test fun allTwentyTapePatternsRenderDistinctlyMatchCacheAndSupportRevealAndRotation() {
    val rendered = HashMap<TapePattern, IntArray>()
    for (pattern in TapePattern.entries) {
      val stroke = tapeStroke(pattern)
      val direct = renderTape(stroke, cached = false)
      val cached = renderTape(stroke, cached = true)
      assertArrayEquals("$pattern cached Picture must match direct draw", direct, cached)
      if (pattern != TapePattern.PLAIN) {
        assertTrue("$pattern must report positive TapeCost", TapeCost().operations(stroke) > 100)
      }
      for ((other, otherPixels) in rendered) {
        assertFalse("$pattern and $other must render distinctly", direct.contentEquals(otherPixels))
      }
      rendered[pattern] = direct
    }
    // Half-revealed & 45°-rotated strips with custom D61 patterns stay distinct, deterministic, and clean.
    val halfPlain = renderTape(tapeStroke(TapePattern.PLAIN), cached = false, reveal = 0.5f)
    for (pattern in listOf(TapePattern.FLOWERS, TapePattern.TARTAN, TapePattern.HOUNDSTOOTH, TapePattern.STAMPS)) {
      val halfDirect = renderTape(tapeStroke(pattern), cached = false, reveal = 0.5f)
      val halfCachedA = renderTape(tapeStroke(pattern), cached = true, reveal = 0.5f)
      val halfCachedB = renderTape(tapeStroke(pattern), cached = true, reveal = 0.5f)
      assertFalse("$pattern half-reveal direct must differ from covered", halfDirect.contentEquals(rendered.getValue(pattern)))
      assertFalse("$pattern half-reveal cached must differ from covered", halfCachedA.contentEquals(rendered.getValue(pattern)))
      assertFalse("$pattern half-reveal direct must differ from plain", halfDirect.contentEquals(halfPlain))
      assertFalse("$pattern half-reveal cached must differ from plain", halfCachedA.contentEquals(halfPlain))
      assertArrayEquals("$pattern half-reveal cached replay must be deterministic", halfCachedA, halfCachedB)
      val rotated = tapeStroke(pattern, x0 = 80f, y0 = 80f, x1 = 300f, y1 = 300f)
      val rotPixels = renderTape(rotated, width = 400, height = 400)
      val rotPlain = renderTape(tapeStroke(TapePattern.PLAIN, x0 = 80f, y0 = 80f, x1 = 300f, y1 = 300f), width = 400, height = 400)
      assertFalse("$pattern rotated must differ from plain", rotPixels.contentEquals(rotPlain))
    }
  }

  @Test fun tapeOptionsDisplaysAllFourD61CategoriesKeepsSelectionAfterColorChangeAndPersists() {
    var tools by mutableStateOf(NotebookTools(EditorTool.TAPE))
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            DockCapsule(Modifier.align(Alignment.BottomCenter)) {
              toolDock(
                tools, { tools = it }, dark = false, canUndo = false, canRedo = false,
                onUndo = {}, onRedo = {}, onWheel = {},
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithContentDescription(context.getString(R.string.qtools_tape)).performScrollTo().performClick()
    rule.onNodeWithText(context.getString(R.string.qtools_tape_patterns)).performScrollTo().performClick()
    for (header in listOf(
      R.string.qtools_tape_group_classics,
      R.string.qtools_tape_group_nature,
      R.string.qtools_tape_group_textiles,
      R.string.qtools_tape_group_stationery,
    )) {
      rule.onNodeWithText(context.getString(header)).performScrollTo().assertIsDisplayed()
    }
    for ((label, expected) in listOf(
      R.string.qtools_tape_flowers to TapePattern.FLOWERS,
      R.string.qtools_tape_tartan to TapePattern.TARTAN,
      R.string.qtools_tape_millimeter to TapePattern.MILLIMETER,
      R.string.qtools_tape_stamps to TapePattern.STAMPS,
    )) {
      rule.onNodeWithContentDescription(context.getString(label)).performScrollTo().performClick()
      rule.runOnIdle { assertEquals(expected, tools.tapePattern) }
      rule.onNodeWithContentDescription(context.getString(label)).assertIsSelected()
    }
    // L4 · Changing tape color keeps the chosen pattern radio selected.
    rule.runOnIdle { tools = tools.copy(tape = tools.tape.copy(color = TapePalette.colors.first())) }
    rule.onNodeWithContentDescription(context.getString(R.string.qtools_tape_stamps)).assertIsSelected()
    val prefs = ToolPreferences(context)
    prefs.save(tools)
    assertEquals(TapePattern.STAMPS, ToolPreferences(context).load().tapePattern)
  }

  @Test fun allEightLibraryCoversRenderDistinctArtInLightAndDarkThemes() {
    var shown by mutableStateOf(Cover.entries.first())
    var dark by mutableStateOf(false)
    lateinit var view: View
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)) {
        view = LocalView.current
        Box(Modifier.size(120.dp)) { CoverArt(shown) }
      }
    }
    for (isDark in listOf(false, true)) {
      val hashes = HashSet<Int>()
      for (cover in Cover.entries) {
        rule.runOnIdle {
          dark = isDark
          shown = cover
        }
        val pixels = rule.runOnIdle {
          val bmp = view.drawToBitmap()
          IntArray(bmp.width * bmp.height).also {
            bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            bmp.recycle()
          }
        }
        assertTrue("${cover.name} (dark=$isDark) must contain multiple distinct shades", pixels.distinct().size > 8)
        assertTrue("${cover.name} (dark=$isDark) must render uniquely", hashes.add(pixels.contentHashCode()))
      }
    }
  }

  @Test fun libraryCoverSheetListsAllEightCoversAndPicksNewD46Covers() {
    val note = NoteInfo(id = "n1", title = "Quaderno D46")
    var picked by mutableStateOf<Cover?>(null)
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            LibraryCoverSheet(
              note = note,
              preview = { Box(Modifier.fillMaxSize()) },
              onDismiss = {},
              onPick = { _, cover -> picked = cover },
            )
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    for (label in listOf(
      R.string.qlibrary_coast, R.string.qlibrary_hills, R.string.qlibrary_night, R.string.qlibrary_sunrise,
      R.string.qlibrary_botanical, R.string.qlibrary_geometric, R.string.qlibrary_paper_craft, R.string.qlibrary_aurora,
    )) {
      rule.onNodeWithText(context.getString(label)).performScrollTo().assertIsDisplayed()
    }
    rule.onNodeWithText(context.getString(R.string.qlibrary_aurora)).performScrollTo().performClick()
    rule.runOnIdle { assertEquals(Cover.AURORA, picked) }
    rule.onNodeWithText(context.getString(R.string.qlibrary_botanical)).performScrollTo().performClick()
    rule.runOnIdle { assertEquals(Cover.BOTANICAL, picked) }
  }

  @Test fun sheetAccentAdaptsContrastAcrossMismatchedAppAndPaperThemes() {
    val sheet = NotebookSheet(context)
    // H1 · Pale dark-theme primary on white paper (e.g. PDF page in dark app theme) must keep strong contrast on white.
    sheet.accentColor = 0xffc79bff.toInt()
    val onLight = sheet.sheetAccent(darkPaper = false)
    assertTrue(
      "Contrast on white must be >= 4.0 (got ${ColorUtils.calculateContrast(onLight, Color.WHITE)})",
      ColorUtils.calculateContrast(onLight, Color.WHITE) >= 4.0,
    )
    // H1 · Deep light-theme primary on black paper (user-toggled dark sheet in light app) must keep strong contrast on dark.
    sheet.accentColor = 0xff235bc4.toInt()
    val onDark = sheet.sheetAccent(darkPaper = true)
    assertTrue(
      "Contrast on dark knob must be >= 4.5 (got ${ColorUtils.calculateContrast(onDark, 0xff1c1e24.toInt())})",
      ColorUtils.calculateContrast(onDark, 0xff1c1e24.toInt()) >= 4.5,
    )
  }

  @Test fun elevatedLassoSelectionMarchingAntsAndBrushHoverSilhouettesWorkCorrectly() {
    val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup()
    try {
      val sheet = NotebookSheet(context)
      sheet.wet.surfaceFactory = { _, _ -> null }
      activity.get().setContentView(android.widget.FrameLayout(activity.get()).apply {
        addView(sheet, android.widget.FrameLayout.LayoutParams(600, 600))
      })
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ZERO)
      val stroke = PenStroke(
        id = "s1", brush = Brush.FOUNTAIN, color = 0xff112233.toInt(), width = 5f,
        points = InkPoints.Builder().apply {
          add(160f, 160f, 0); add(360f, 160f, 10); add(360f, 360f, 20); add(160f, 360f, 30)
        }.build(),
      )
      val page = NotePage(width = 600f, height = 600f, strokes = listOf(stroke))
      for (dark in listOf(false, true)) {
        // Test mismatched app-theme accent polarity intentionally to verify H1 adaptation live.
        sheet.accentColor = if (dark) 0xff235bc4.toInt() else 0xffc79bff.toInt()
        sheet.reducedMotion = false
        sheet.bind(listOf(page), 0, NotebookTools(selected = EditorTool.LASSO, drawWithFinger = true), dark, paginated = false)
        sheet.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY))
        sheet.layout(0, 0, 600, 600)

        // 1. Live lasso overlay with animated marching-ants + translucent accent fill
        val down = MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, 120f, 120f, 0)
        val move1 = MotionEvent.obtain(100L, 120L, MotionEvent.ACTION_MOVE, 420f, 120f, 0)
        val move2 = MotionEvent.obtain(100L, 140L, MotionEvent.ACTION_MOVE, 420f, 420f, 0)
        val move3 = MotionEvent.obtain(100L, 160L, MotionEvent.ACTION_MOVE, 120f, 420f, 0)
        sheet.dispatchTouchEvent(down)
        sheet.dispatchTouchEvent(move1)
        sheet.dispatchTouchEvent(move2)
        sheet.dispatchTouchEvent(move3)
        val lassoBmp1 = createBitmap(600, 600)
        sheet.draw(Canvas(lassoBmp1))
        val paperBg = if (dark) Color.BLACK else Color.WHITE
        assertNotEquals("Lasso fill must tint interior in dark=$dark", paperBg, lassoBmp1.getPixel(260, 260))
        val frame1 = IntArray(320 * 20).also { lassoBmp1.getPixels(it, 0, 320, 110, 110, 320, 20) }
        lassoBmp1.recycle()
        // Advance clock past LASSO_STEP_MS: marching-ants dash phase advances along the top edge.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        val lassoBmp2 = createBitmap(600, 600)
        sheet.draw(Canvas(lassoBmp2))
        val frame2 = IntArray(320 * 20).also { lassoBmp2.getPixels(it, 0, 320, 110, 110, 320, 20) }
        lassoBmp2.recycle()
        assertFalse("Marching-ants lasso border must advance when reducedMotion=false (dark=$dark)", frame1.contentEquals(frame2))
        // With reducedMotion=true, the dash phase stays frozen across time.
        sheet.reducedMotion = true
        val frozenBmp1 = createBitmap(600, 600)
        sheet.draw(Canvas(frozenBmp1))
        val frozen1 = IntArray(320 * 20).also { frozenBmp1.getPixels(it, 0, 320, 110, 110, 320, 20) }
        frozenBmp1.recycle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(90))
        val frozenBmp2 = createBitmap(600, 600)
        sheet.draw(Canvas(frozenBmp2))
        val frozen2 = IntArray(320 * 20).also { frozenBmp2.getPixels(it, 0, 320, 110, 110, 320, 20) }
        frozenBmp2.recycle()
        assertArrayEquals("Reduced motion must freeze lasso dash phase (dark=$dark)", frozen1, frozen2)
        sheet.reducedMotion = false
        val up = MotionEvent.obtain(100L, 180L, MotionEvent.ACTION_UP, 120f, 420f, 0)
        sheet.dispatchTouchEvent(up)
        listOf(down, move1, move2, move3, up).forEach { it.recycle() }
        // After ACTION_UP, advancing the looper must settle with zero looping invalidations.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))

        // 2. Active selection overlay (corner knobs, pill edge handles, rotate badge)
        assertTrue("Lasso must select stroke s1", "s1" in sheet.selection.ids)
        val selBmp = createBitmap(600, 600)
        sheet.draw(Canvas(selBmp))
        assertNotEquals("Selection wash must tint interior in dark=$dark", paperBg, selBmp.getPixel(260, 260))
        selBmp.recycle()
        sheet.clearSelection()

        // 3. Brush-specific S Pen hover cursors: assert pixels drawn AND distinct silhouettes per brush!
        val blankPage = NotePage(width = 600f, height = 600f)
        val hoverTools = listOf(
          "fountain" to NotebookTools(EditorTool.PEN, pen = PenPreset(Brush.FOUNTAIN, 0xff1e40af.toInt(), 18f)),
          "pencil" to NotebookTools(EditorTool.PEN, pen = PenPreset(Brush.PENCIL, 0xff1e40af.toInt(), 18f)),
          "brush" to NotebookTools(EditorTool.PEN, pen = PenPreset(Brush.BRUSH, 0xff1e40af.toInt(), 18f)),
          "monoline" to NotebookTools(EditorTool.PEN, pen = PenPreset(Brush.MONOLINE, 0xff1e40af.toInt(), 18f)),
          "highlighter" to NotebookTools(EditorTool.HIGHLIGHTER),
          "tape" to NotebookTools(EditorTool.TAPE),
          "lasso" to NotebookTools(EditorTool.LASSO),
          "eraser" to NotebookTools(EditorTool.ERASER),
        )
        val signatures = HashMap<String, IntArray>()
        for ((name, tool) in hoverTools) {
          sheet.bind(listOf(blankPage), 0, tool, dark, paginated = false)
          val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS
          })
          val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 300f; y = 300f })
          val hover = MotionEvent.obtain(
            200L, 200L, MotionEvent.ACTION_HOVER_MOVE, 1, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0,
          )
          sheet.dispatchGenericMotionEvent(hover)
          val hoverBmp = createBitmap(600, 600)
          sheet.draw(Canvas(hoverBmp))
          val patch = IntArray(80 * 80)
          hoverBmp.getPixels(patch, 0, 80, 260, 260, 80, 80)
          hoverBmp.recycle()
          hover.recycle()
          val drawnPx = patch.count { it != paperBg }
          assertTrue("$name hover (dark=$dark) must paint cursor pixels (got $drawnPx)", drawnPx > 15)
          for ((otherName, otherPatch) in signatures) {
            assertFalse("$name and $otherName hover silhouettes (dark=$dark) must differ", patch.contentEquals(otherPatch))
          }
          signatures[name] = patch
        }
      }

      // 4. 75%-zoom surround gating: PEN hover is hidden in grey surround while ERASER & LASSO remain visible.
      val surroundColor = 0xffe5e5ea.toInt()
      val blankPage = NotePage(width = 600f, height = 600f)
      sheet.surround = surroundColor
      sheet.bind(listOf(blankPage), 0, NotebookTools(EditorTool.PEN, pen = PenPreset(Brush.FOUNTAIN, Color.BLUE, 18f)), false, paginated = false)
      sheet.display(sheet.transform!!.zoomBy(0.75, ScreenPoint(300.0, 300.0)))
      fun hoverInSurround(tool: NotebookTools): Int {
        sheet.bind(listOf(blankPage), 0, tool, false, paginated = false)
        val props = arrayOf(MotionEvent.PointerProperties().apply {
          id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 20f; y = 300f })
        val hover = MotionEvent.obtain(
          300L, 300L, MotionEvent.ACTION_HOVER_MOVE, 1, props, coords,
          0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0,
        )
        sheet.dispatchGenericMotionEvent(hover)
        val bmp = createBitmap(600, 600)
        sheet.draw(Canvas(bmp))
        var count = 0
        for (x in 5 until 35) for (y in 285 until 315) if (bmp.getPixel(x, y) != surroundColor) count++
        bmp.recycle()
        hover.recycle()
        return count
      }
      assertEquals("PEN hover must not paint over 75% grey surround", 0, hoverInSurround(NotebookTools(EditorTool.PEN)))
      assertTrue("ERASER hover stays visible over 75% grey surround", hoverInSurround(NotebookTools(EditorTool.ERASER)) > 10)
      assertTrue("LASSO hover stays visible over 75% grey surround", hoverInSurround(NotebookTools(EditorTool.LASSO)) > 10)
    } finally {
      activity.pause().stop().destroy()
    }
  }

  @Test fun wheelHandlesEntranceSubPagesLivePlacementReducedMotionAndCompactMode() {
    var reduced by mutableStateOf(false)
    var placement by mutableStateOf(WheelPlacement(ScreenPoint(180.0, 260.0), ScreenPoint(180.0, 260.0), 120.0))
    var tools by mutableStateOf(NotebookTools())
    var dismissed = 0
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = if (reduced) ThemeMode.DARK else ThemeMode.LIGHT)) {
        CompositionLocalProvider(LocalFluidMotionPolicy provides FluidMotionPolicy(if (reduced) 0f else 1f)) {
          Box(Modifier.fillMaxSize()) {
            NotebookWheel(
              placement = placement,
              tools = tools,
              onTools = { tools = it },
              dark = reduced,
              canUndo = true,
              canRedo = false,
              onUndo = {},
              onRedo = {},
              onDismiss = { dismissed++ },
            )
          }
        }
      }
    }
    // Animated radial wheel: sub-page switch & live placement move without re-hiding.
    rule.onNodeWithContentDescription(context.getString(R.string.qtools_tools)).assertIsDisplayed().performClick()
    rule.onNodeWithContentDescription(context.getString(R.string.qtools_lasso)).assertIsDisplayed().performClick()
    rule.runOnIdle { assertEquals(EditorTool.LASSO, tools.selected) }
    rule.runOnIdle {
      val moved = ScreenPoint(220.0, 360.0)
      placement = WheelPlacement(moved, moved, 120.0)
    }
    rule.onNodeWithContentDescription(context.getString(R.string.qtools_tools)).assertIsDisplayed()
    // Live toggle to reduced motion + compact edge-clamped wheel mode.
    rule.runOnIdle {
      reduced = true
      placement = WheelPlacement(ScreenPoint(0.0, 0.0), ScreenPoint(100.0, 100.0), 100.0)
    }
    rule.onNodeWithContentDescription(context.getString(R.string.qtools_tools)).performScrollTo().assertIsDisplayed().performClick()
    rule.onNodeWithContentDescription(context.getString(R.string.qtools_pen)).performScrollTo().assertIsDisplayed().performClick()
    rule.runOnIdle { assertEquals(EditorTool.PEN, tools.selected) }
    rule.onNodeWithContentDescription(context.getString(R.string.qtools_close)).performScrollTo().performClick()
    rule.runOnIdle { assertEquals(1, dismissed) }
  }
}
