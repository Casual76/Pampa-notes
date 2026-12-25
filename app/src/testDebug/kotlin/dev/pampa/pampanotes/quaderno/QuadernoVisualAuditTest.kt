package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.view.drawToBitmap
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.aria.LightRegion
import dev.pampa.pampanotes.core.quaderno.aria.LocalGrammarChecker
import dev.pampa.pampanotes.core.quaderno.aria.NoteRevision
import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import dev.pampa.pampanotes.core.quaderno.aria.TranscriptCandidate
import dev.pampa.pampanotes.core.quaderno.aria.TranscriptWindow
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.aria.AriaAction
import dev.pampa.pampanotes.quaderno.aria.AriaPageImage
import dev.pampa.pampanotes.quaderno.aria.AriaReview
import dev.pampa.pampanotes.quaderno.aria.AriaSearchResult
import dev.pampa.pampanotes.quaderno.aria.NotebookAriaPanel
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoDiagnosticsSheet
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics
import dev.pampa.pampanotes.quaderno.editor.NotebookEditor
import dev.pampa.pampanotes.quaderno.editor.PageFormatDialog
import dev.pampa.pampanotes.quaderno.editor.SamsungConversionReportSheet
import dev.pampa.pampanotes.quaderno.editor.SelectionWork
import dev.pampa.pampanotes.quaderno.editor.TableEditSheet
import dev.pampa.pampanotes.quaderno.editor.VoiceEditing
import dev.pampa.pampanotes.quaderno.editor.VoicePanel
import dev.pampa.pampanotes.quaderno.editor.selectionDock
import dev.pampa.pampanotes.quaderno.library.CoverArt
import dev.pampa.pampanotes.quaderno.library.LibraryCoverSheet
import dev.pampa.pampanotes.quaderno.library.LibraryExtras
import dev.pampa.pampanotes.quaderno.library.NoteTemplateSheet
import dev.pampa.pampanotes.quaderno.library.NotebookLibrary
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.ContinuousSheetInfo
import dev.pampa.pampanotes.quaderno.output.ExportPreflight
import dev.pampa.pampanotes.quaderno.output.OversizedElement
import dev.pampa.pampanotes.quaderno.output.OversizedKind
import dev.pampa.pampanotes.quaderno.output.OversizedPolicy
import dev.pampa.pampanotes.quaderno.output.PdfPaginationPreviewSheet
import dev.pampa.pampanotes.quaderno.output.QuadernoExportSheet
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.tools.DockCapsule
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.NotebookWheel
import dev.pampa.pampanotes.quaderno.tools.toolDock
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Lotto D · Audit visivo automatizzato multi-configurazione (D46 / T16):
 * verifica il rendering reale di tutte le schermate e i fogli principali di Quaderno su
 * Tablet 1280×800dp, Telefono 390×844dp, Chiaro/Scuro, RTL e Font Scale 200%, salvando
 * screenshot PNG ispezionabili quando è impostata `QUADERNO_VISUAL_AUDIT_DIR`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class QuadernoVisualAuditTest {
  // DataStore may resume on IO during layout. Queue the next test frame on the test dispatcher.
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val context: Context get() = app

  @Before fun grantReceiverPermissionOnSdk32() {
    shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }

  private fun auditDir(): File? =
    (System.getenv("QUADERNO_VISUAL_AUDIT_DIR") ?: System.getProperty("quaderno.visualAuditDir"))
      ?.takeIf { it.isNotBlank() }
      ?.let { File(it).apply { mkdirs() } }

  private fun captureView(view: View, fileName: String) {
    val bmp = rule.runOnIdle { view.drawToBitmap() }
    try {
      assertTrue("Bitmap $fileName deve avere dimensioni > 0", bmp.width > 0 && bmp.height > 0)
      var distinct = 0
      val first = bmp.getPixel(0, 0)
      var y = 0
      while (y < bmp.height && distinct < 4) {
        var x = 0
        while (x < bmp.width && distinct < 4) {
          if (bmp.getPixel(x, y) != first) distinct++
          x += 19
        }
        y += 19
      }
      assertTrue("La schermata $fileName non deve essere vuota/monocromatica", distinct >= 4)
      auditDir()?.let { dir ->
        File(dir, fileName).outputStream().use { out ->
          bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
      }
    } finally {
      bmp.recycle()
    }
  }

  private fun renderHost(
    dark: Boolean = false,
    fontScale: Float = 1f,
    rtl: Boolean = false,
    content: @Composable () -> Unit,
  ): View {
    lateinit var rootView: View
    rule.setContent {
      val baseDensity = LocalDensity.current
      val customDensity = Density(baseDensity.density, fontScale = fontScale)
      val layoutDir = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
      CompositionLocalProvider(
        LocalDensity provides customDensity,
        LocalLayoutDirection provides layoutDir,
      ) {
        PampaTheme(EngineSettings(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)) {
          rootView = LocalView.current
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          // Il colore del testo nell'app lo dà `FluidPageHost`.
          CompositionLocalProvider(
            LocalFluidGlassModalHostState provides host,
            LocalContentColor provides MaterialTheme.colorScheme.onBackground,
          ) {
            Box(
              Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .glassBackdropSource(backdrop),
            ) {
              content()
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    return rootView
  }

  private fun sampleCatalog(): NotebookCatalog {
    val now = 1_765_760_000_000L
    val notes = listOf(
      NoteInfo(
        id = "n-physics",
        title = "Fisica II · Elettromagnetismo e legge di Maxwell",
        createdAt = now - 86_400_000L * 3,
        updatedAt = now - 3_600_000L,
        pinned = true,
        cover = Cover.AURORA,
      ),
      NoteInfo(
        id = "n-calc",
        title = "Analisi Matematica · Serie di Fourier",
        createdAt = now - 86_400_000L * 5,
        updatedAt = now - 7_200_000L,
        cover = Cover.GEOMETRIC,
        conversion = ConversionNotice(missingImages = 1, skippedObjects = 2),
      ),
      NoteInfo(
        id = "n-bio",
        title = "Biologia cellulare · Appunti laboratorio con titolo molto lungo per prova troncamento",
        createdAt = now - 86_400_000L * 7,
        updatedAt = now - 14_400_000L,
        cover = Cover.BOTANICAL,
      ),
      NoteInfo(
        id = "n-locked",
        title = "Diario personale protetto",
        createdAt = now - 86_400_000L * 2,
        updatedAt = now - 1_800_000L,
        cover = Cover.NIGHT,
        locked = true,
      ),
      NoteInfo(
        id = "n-audio",
        title = "Lezione Storia Contemporanea 14/12",
        createdAt = now - 86_400_000L,
        updatedAt = now - 900_000L,
        cover = Cover.PAPER_CRAFT,
      ),
      NoteInfo(
        id = "n-coastal",
        title = "Progetto architettura · Schizzi rapidi",
        createdAt = now - 86_400_000L * 10,
        updatedAt = now - 28_800_000L,
        cover = Cover.COAST,
      ),
    )
    return NotebookCatalog(
      notes = notes,
      unreadable = 0,
      durations = mapOf("n-audio" to 2_845_000L, "n-physics" to 920_000L),
    )
  }

  private fun sampleDocument(store: NotebookStore): NotebookDocument {
    val body = "Elettromagnetismo · Lezione 12\n\nEquazioni di Maxwell nel vuoto e flusso del campo elettrico attraverso una superficie chiusa.\n- Legge di Gauss per E\n- Legge di Faraday-Neumann\n\n"
    val strokes = listOf(
      PenStroke(
        id = "s-hl",
        brush = Brush.HIGHLIGHTER,
        color = 0x60FFEA00,
        width = 34f,
        points = InkPoints.Builder().apply { add(80f, 320f, 0); add(520f, 320f, 20) }.build(),
      ),
      PenStroke(
        id = "s-pen",
        brush = Brush.FOUNTAIN,
        color = Color.BLACK,
        width = 5f,
        points = InkPoints.Builder().apply {
          add(90f, 320f, 0, 0.6f)
          add(180f, 295f, 12, 0.8f)
          add(280f, 330f, 24, 0.7f)
          add(420f, 305f, 36, 0.75f)
        }.build(),
      ),
      PenStroke(
        id = "s-tape",
        brush = Brush.TAPE,
        color = 0xFFF3E29A.toInt(),
        width = 36f,
        points = InkPoints.Builder().apply { add(80f, 410f, 0); add(460f, 410f, 20) }.build(),
        tape = TapeStyle(TapePattern.FLOWERS),
      ),
    )
    val page = NotePage(
      width = 1080f,
      height = 1528f,
      paper = Paper.RULED,
      text = PageText(
        value = body,
        spans = listOf(
          TextSpan(0, body.indexOf('\n'), TextStyle(bold = true, fontSize = 42f)),
        ),
      ),
      strokes = strokes,
    ).withPaperTint(PaperTint.CREAM)
    return store.save(
      NotebookDocument(
        info = NoteInfo(title = "Fisica II · Elettromagnetismo"),
        paginated = true,
        pages = listOf(page),
      ),
    )
  }

  // ── 1. Library · Tablet Landscape Light & Dark ───────────────────────────────────────────────────────────────

  @Test fun audit01LibraryTabletLight() {
    val catalog = sampleCatalog()
    val view = renderHost(dark = false) {
      NotebookLibrary(
        catalog = catalog,
        onNew = { _, _ -> },
        onOpen = {},
        onImport = {},
        onExport = {},
        onCover = { _, _ -> },
        preview = { id ->
          val cov = catalog.notes.firstOrNull { it.id == id }?.cover ?: Cover.COAST
          CoverArt(cov)
        },
        extras = LibraryExtras(
          recordings = setOf("n-audio"),
          layout = LibraryLayout.GRID,
          onLayout = {},
          onSettings = {},
          onNewTemplate = {},
          onRecord = {},
          onScan = {},
        ),
      )
    }
    rule.waitUntil(5_000L) {
      rule.onAllNodesWithText("Fisica II", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    captureView(view, "01_library_tablet_light.png")
  }

  @Test fun audit02LibraryTabletDarkList() {
    val catalog = sampleCatalog()
    val view = renderHost(dark = true) {
      NotebookLibrary(
        catalog = catalog,
        onNew = { _, _ -> },
        onOpen = {},
        onImport = {},
        onExport = {},
        onCover = { _, _ -> },
        preview = { id ->
          val cov = catalog.notes.firstOrNull { it.id == id }?.cover ?: Cover.NIGHT
          CoverArt(cov)
        },
        extras = LibraryExtras(
          recordings = setOf("n-audio"),
          layout = LibraryLayout.LIST,
          onLayout = {},
          onSettings = {},
          onNewTemplate = {},
          onRecord = {},
          onScan = {},
        ),
      )
    }
    rule.waitUntil(5_000L) {
      rule.onAllNodesWithText("Fisica II", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    captureView(view, "02_library_tablet_dark_list.png")
  }

  // ── 2. Library · Phone Portrait Light, 200% Font Scale, RTL ─────────────────────────────────────────────────

  @Test
  @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit03LibraryPhoneLight() {
    val catalog = sampleCatalog()
    val view = renderHost(dark = false) {
      NotebookLibrary(
        catalog = catalog,
        onNew = { _, _ -> },
        onOpen = {},
        onImport = {},
        onExport = {},
        onCover = { _, _ -> },
        preview = { id ->
          val cov = catalog.notes.firstOrNull { it.id == id }?.cover ?: Cover.COAST
          CoverArt(cov)
        },
        extras = LibraryExtras(
          recordings = setOf("n-audio"),
          layout = LibraryLayout.GRID,
          onLayout = {},
          onSettings = {},
          onNewTemplate = {},
          onRecord = {},
        ),
      )
    }
    rule.waitUntil(5_000L) {
      rule.onAllNodesWithText("Fisica II", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    captureView(view, "03_library_phone_light.png")
  }

  @Test
  @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit04LibraryPhone200Pct() {
    val catalog = sampleCatalog()
    val view = renderHost(dark = false, fontScale = 2.0f) {
      NotebookLibrary(
        catalog = catalog,
        onNew = { _, _ -> },
        onOpen = {},
        onImport = {},
        onExport = {},
        onCover = { _, _ -> },
        preview = { id ->
          val cov = catalog.notes.firstOrNull { it.id == id }?.cover ?: Cover.COAST
          CoverArt(cov)
        },
        extras = LibraryExtras(
          recordings = setOf("n-audio"),
          layout = LibraryLayout.LIST,
          onLayout = {},
          onSettings = {},
          onNewTemplate = {},
          onRecord = {},
        ),
      )
    }
    rule.waitUntil(5_000L) {
      rule.onAllNodesWithText("Fisica II", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    captureView(view, "04_library_phone_200pct.png")
  }

  @Test
  @Config(qualifiers = "ar-rEG-ldrtl-w390dp-h844dp-port-hdpi")
  fun audit05LibraryPhoneRtl() {
    val catalog = sampleCatalog()
    val view = renderHost(dark = true, rtl = true) {
      NotebookLibrary(
        catalog = catalog,
        onNew = { _, _ -> },
        onOpen = {},
        onImport = {},
        onExport = {},
        onCover = { _, _ -> },
        preview = { id ->
          val cov = catalog.notes.firstOrNull { it.id == id }?.cover ?: Cover.NIGHT
          CoverArt(cov)
        },
        extras = LibraryExtras(
          recordings = setOf("n-audio"),
          layout = LibraryLayout.LIST,
          onLayout = {},
          onSettings = {},
          onNewTemplate = {},
          onRecord = {},
        ),
      )
    }
    rule.waitUntil(5_000L) {
      rule.onAllNodesWithText("Fisica II", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    captureView(view, "05_library_phone_rtl_dark.png")
  }

  // ── 3. Editor · Tablet Light, Tablet Dark + Wheel, Phone Light ──────────────────────────────────────────────

  @Test fun audit06EditorTabletLight() {
    val store = NotebookStore(temp.newFolder("ed-audit"))
    val doc = sampleDocument(store)
    val session = NotebookSession(doc, { p, _ -> p }, store::save)
    val media = NotebookMedia(context, store)
    val player = NotebookPlayer(app, store)
    val reading = ReadingPositions(context.getSharedPreferences("audit-reading-1", Context.MODE_PRIVATE))
    val voiceEdits = VoiceEditing()
    try {
      val viewLight = renderHost(dark = false) {
        NotebookEditor(
          session = session,
          reading = reading,
          media = media,
          player = player,
          voiceEdits = voiceEdits,
          onRecord = {},
          onRecover = {},
          onKeepLocal = {},
          onBack = {},
          onPaper = {},
          onEditorInput = {},
          onAddPdf = {},
          onImage = {},
          onIncomingPhoto = { _, _, _ -> false },
          onNotice = {},
          onExport = {},
          onPrint = {},
          onAria = {},
          ariaVisible = false,
          onTranscribe = null,
          initialDark = false,
          splitAvailable = true,
          onOpenReference = {},
        )
      }
      captureView(viewLight, "06_editor_tablet_light.png")
    } finally {
      session.finishIfSaved(session.state.value.document.revision)
      player.close()
    }
  }

  @Test fun audit07EditorToolDockAndWheelDark() {
    val view = renderHost(dark = true) {
      val tools = NotebookTools(selected = EditorTool.PEN)
      Box(Modifier.fillMaxSize()) {
        DockCapsule(Modifier.align(Alignment.BottomCenter)) {
          toolDock(
            tools = tools,
            onTools = {},
            dark = true,
            canUndo = true,
            canRedo = true,
            onUndo = {},
            onRedo = {},
            onWheel = {},
            rulerVisible = true,
            onToggleRuler = {},
            onEyedropper = {},
          )
        }
        NotebookWheel(
          placement = WheelPlacement(
            anchor = ScreenPoint(640.0, 380.0),
            center = ScreenPoint(640.0, 380.0),
            radiusPx = 140.0,
          ),
          tools = tools,
          onTools = {},
          dark = true,
          canUndo = true,
          canRedo = true,
          onUndo = {},
          onRedo = {},
          onDismiss = {},
        )
      }
    }
    captureView(view, "07_editor_dock_wheel_dark.png")
  }

  @Test
  @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit08EditorPhoneLight() {
    val store = NotebookStore(temp.newFolder("ed-phone"))
    val doc = sampleDocument(store)
    val session = NotebookSession(doc, { p, _ -> p }, store::save)
    val media = NotebookMedia(context, store)
    val player = NotebookPlayer(app, store)
    val reading = ReadingPositions(context.getSharedPreferences("audit-reading-1", Context.MODE_PRIVATE))
    val voiceEdits = VoiceEditing()
    try {
      val view = renderHost(dark = false) {
        NotebookEditor(
          session = session,
          reading = reading,
          media = media,
          player = player,
          voiceEdits = voiceEdits,
          onRecord = {},
          onRecover = {},
          onKeepLocal = {},
          onBack = {},
          onPaper = {},
          onEditorInput = {},
          onAddPdf = {},
          onImage = {},
          onIncomingPhoto = { _, _, _ -> false },
          onNotice = {},
          onExport = {},
          onPrint = {},
          onAria = {},
          ariaVisible = false,
          onTranscribe = null,
          initialDark = false,
        )
      }
      captureView(view, "08_editor_phone_light.png")
    } finally {
      session.finishIfSaved(session.state.value.document.revision)
      player.close()
    }
  }

  /** Le barre dell'editor in tutti i loro stati: la stessa pagina che passa dall'uno all'altro, non schermate separate. */
  private fun editorStates(prefix: String, fontScale: Float = 1f, rtl: Boolean = false, dark: Boolean = false) {
    val store = NotebookStore(temp.newFolder("ed-$prefix"))
    val session = NotebookSession(sampleDocument(store), { p, _ -> p }, store::save)
    val player = NotebookPlayer(app, store)
    val reading = ReadingPositions(context.getSharedPreferences("audit-$prefix", Context.MODE_PRIVATE))
    fun tap(id: Int) {
      rule.onNodeWithContentDescription(app.getString(id)).performClick()
      rule.waitForIdle()
    }
    try {
      val view = renderHost(dark = dark, fontScale = fontScale, rtl = rtl) {
        NotebookEditor(
          session = session, reading = reading, media = NotebookMedia(context, store), player = player,
          voiceEdits = remember { VoiceEditing() }, onRecord = {}, onRecover = {}, onKeepLocal = {}, onBack = {}, onPaper = {},
          onEditorInput = {}, onAddPdf = {}, onImage = {}, onIncomingPhoto = { _, _, _ -> false }, onNotice = {}, onExport = {},
          onPrint = {}, onAria = {}, ariaVisible = false, onTranscribe = null, initialDark = dark,
        )
      }
      captureView(view, "24_${prefix}_1_penna.png")
      tap(R.string.qtools_keyboard)
      captureView(view, "24_${prefix}_2_testo.png")
      rule.onAllNodesWithContentDescription(app.getString(R.string.qtools_pen)).let { pens ->
        if (pens.fetchSemanticsNodes().isNotEmpty()) pens[0].performClick()
      }
      rule.waitForIdle()
      val wide = rule.onAllNodesWithContentDescription(app.getString(R.string.qn_reading)).fetchSemanticsNodes().isNotEmpty()
      if (wide) {
        tap(R.string.qn_reading)
        captureView(view, "24_${prefix}_3_lettura.png")
        tap(R.string.qn_reading_leave)
        tap(R.string.qn_fullscreen)
        captureView(view, "24_${prefix}_4_intero.png")
      }
    } finally {
      session.finishIfSaved(session.state.value.document.revision)
      player.close()
    }
  }

  @Test fun audit24EditorStatesTablet() = editorStates("tablet")

  @Test @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit24EditorStatesPhone() = editorStates("telefono")

  @Test @Config(qualifiers = "it-w360dp-h640dp-port-hdpi")
  fun audit24EditorStatesSmallPhone200PctRtlDark() = editorStates("piccolo", fontScale = 2f, rtl = true, dark = true)

  // ── 4. Export Sheet & PDF Pagination Preview (Tablet Light, Phone 200% Dark) ───────────────────────────────

  private fun samplePreflight(): ExportPreflight = ExportPreflight(
    ids = listOf("n-physics", "n-calc"),
    format = NotebookFormat.PDF,
    noteCount = 2,
    pageCount = 5,
    estimatedOutputPages = 8,
    imageCount = 4,
    pdfPageCount = 2,
    recordingCount = 1,
    willRasterizePdf = true,
    willRasterizeDenseInk = false,
    missingRequiredMediaCount = 0,
    missingOptionalAudioCount = 1,
    figureOutsidePageNotes = emptyList(),
    hasUnverifiedConversion = true,
    continuousSheets = listOf(
      ContinuousSheetInfo(
        noteId = "n-physics",
        noteTitle = "Fisica II · Elettromagnetismo",
        pageId = "p1",
        pageWidth = 1080f,
        pageHeight = 3600f,
        a4Capacity = 1528f,
        autoBreaks = listOf(1480f, 2920f),
      ),
    ),
    oversizedElements = listOf(OversizedElement(noteId = "n-physics", pageId = "p1", kind = OversizedKind.IMAGE, top = 200f, bottom = 1950f)),
  )

  @Test fun audit09ExportSheetTabletLight() {
    val pre = samplePreflight()
    val view = renderHost(dark = false) {
      QuadernoExportSheet(
        ids = pre.ids,
        format = NotebookFormat.PDF,
        separate = false,
        preflight = pre,
        loading = false,
        oversizedPolicy = OversizedPolicy.FIT_PAGE,
        onSelectFormat = {},
        onSelectSeparate = {},
        onSelectOversizedPolicy = {},
        onOpenOrder = {},
        onOpenPaginationPreview = {},
        onConfirm = {},
        onDismiss = {},
      )
    }
    captureView(view, "09_export_sheet_tablet_light.png")
  }

  @Test
  @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit10PaginationSheetPhone200PctDark() {
    val sheetInfo = samplePreflight().continuousSheets
    val view = renderHost(dark = true, fontScale = 2.0f) {
      PdfPaginationPreviewSheet(
        sheets = sheetInfo,
        manualBreaks = emptyMap(),
        onUpdateBreaks = { _, _ -> },
        onResetBreaks = {},
        onDone = {},
      )
    }
    captureView(view, "10_pagination_phone_200pct_dark.png")
  }

  // ── 5. VoicePanel Details + Bookmarks + Transcript Diff ────────────────────────────────────────────────────

  @Test fun audit11VoiceDetailsAndDiffDark() = runBlocking {
    val store = NotebookStore(temp.newFolder("voice-audit"))
    val wav = temp.newFile("a.m4a").apply { writeBytes(ByteArray(32) { 3 }) }
    val asset = Asset(NotebookArchive.sha256(wav), wav.length(), "audio/mp4")
    val v1 = RecordingVersion(id = "v1", model = "Whisper locale", text = "La forza di Lorentz agisce su una carica in moto")
    val v2 = RecordingVersion(id = "v2", model = "Whisper PC", text = "La forza magnetica di Lorentz agisce su ogni carica elettrica in moto")
    val rec = Recording(
      id = "rec-1",
      title = "Lezione Elettromagnetismo #12",
      parts = listOf(
        RecordingPart(id = "p1", asset = asset, durationMs = 1_240_000L),
        RecordingPart(id = "p2", asset = asset, durationMs = 620_000L),
      ),
      bookmarks = listOf(
        Bookmark(id = "b1", label = "Definizione flusso magnetico", audio = AudioAnchor(partId = "p1", startMs = 185_000L)),
        Bookmark(id = "b2", label = "Esercizio esame 2025", audio = AudioAnchor(partId = "p1", startMs = 842_000L)),
      ),
      versions = listOf(v1, v2),
      currentVersion = v1.id,
    )
    val doc = store.save(NotebookDocument(info = NoteInfo(title = "Fisica II"), recordings = listOf(rec)), mapOf(asset.sha256 to wav))
    val session = NotebookSession(doc, { p, _ -> p }, store::save)
    val player = NotebookPlayer(app, store)
    val edits = VoiceEditing().apply {
      visible = true
      recordingId = rec.id
    }
    try {
      val view = renderHost(dark = true) {
        val st by session.state.collectAsState()
        VoicePanel(
          note = st.document,
          session = session,
          player = player,
          visible = true,
          onDismiss = {},
          onRecord = {},
          play = {},
          onTranscribe = null,
          correction = edits,
          onAppendPart = {},
          onMoveRecording = { _, _ -> },
          moveCandidates = listOf(NoteInfo(id = "t1", title = "Analisi II")),
        )
      }
      rule.onNodeWithText("Whisper PC").performScrollTo().performClick()
      rule.waitForIdle()
      rule.onNodeWithTag("qvoice:diff-toggle").performScrollTo().performClick()
      rule.waitForIdle()
      captureView(view, "11_voice_details_diff_dark.png")
    } finally {
      session.finishIfSaved(session.state.value.document.revision)
      player.close()
    }
  }

  // ── 6. Samsung Conversion Report Sheet ─────────────────────────────────────────────────────────────────────

  @Test
  @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit12SamsungReportPhoneLight() {
    val notice = ConversionNotice(
      missingImages = 2,
      skippedObjects = 1,
      uncertainTiming = true,
      pages = listOf(
        ConversionPageIssue(pageIndex = 0, missingImages = 1, skippedObjects = 0),
        ConversionPageIssue(pageIndex = 2, missingImages = 1, skippedObjects = 1),
        ConversionPageIssue(pageIndex = 4, missingImages = 0, skippedObjects = 0),
      ),
    )
    val view = renderHost(dark = false) {
      SamsungConversionReportSheet(
        visible = true,
        notice = notice,
        hasSource = true,
        readingOnly = false,
        locked = false,
        placeOf = { page -> page.takeIf { it < 6 } },
        onGoToPage = {},
        onRetryConversion = {},
        onAttachImage = {},
        onAttachPdf = {},
        onDismiss = {},
      )
    }
    captureView(view, "12_samsung_report_phone_light.png")
  }

  // ── 7. Local Backup Sheet & Conflict Resolution Sheet ──────────────────────────────────────────────────────

  @Test
  @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit13aLocalBackupPhone() {
    val view = renderHost(dark = false, fontScale = 1.5f) {
      LocalBackupSheet(
        visible = true,
        lastVerifiedLabel = "15/12/2026 04:30",
        busy = false,
        onRunAction = { _, _ -> },
        onDismiss = {},
      )
    }
    captureView(view, "13a_local_backup_phone_150pct.png")
  }

  @Test
  @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit13bConflictResolutionDark() {
    val view = renderHost(dark = true) {
      ConflictResolutionSheet(
        visible = true,
        noteTitle = "Fisica II · Elettromagnetismo",
        onKeepLocal = {},
        onKeepBoth = {},
        onUseDisk = {},
        onDismiss = {},
      )
    }
    captureView(view, "13b_conflict_resolution_dark.png")
  }

  // ── 8. Aria Panel (Tablet Side Panel Light + Phone Sheet Dark) ─────────────────────────────────────────────

  private fun sampleAriaState(): AriaReview {
    val raw = "La legge di Gauss  e la la formula del flusso ."
    val rev = NoteRevision("n-physics", 4L)
    val proposal = LocalGrammarChecker.analyze(rev, NotePage(id = "p1", text = PageText(raw)))
    return AriaReview(
      action = AriaAction.GRAMMAR,
      notes = 1,
      selectedText = false,
      visibleArea = true,
      query = "Gauss",
      results = listOf(
        AriaSearchResult("n-physics", "Fisica II · Elettromagnetismo"),
        AriaSearchResult("n-calc", "Analisi Matematica · Serie di Fourier"),
      ),
      characters = 1_840,
      excerpt = raw,
      images = listOf(
        AriaPageImage(
          area = LightRegion(NoteRevision("n-physics", 4L), "p1", SheetArea(0.0, 0.0, 1080.0, 900.0)),
          title = "Fisica II",
          pageNumber = 1,
          included = true,
        ),
      ),
      turnCount = 2,
      newZoneCount = 1,
      reusedZoneCount = 1,
      transcriptCalls = 0,
      hasStaleTurns = false,
      transcriptCandidates = listOf(
        TranscriptCandidate(
          recordingTitle = "Lezione Elettromagnetismo #12",
          window = TranscriptWindow(
            note = NoteRevision("n-physics", 4L),
            recordingId = "rec-1",
            versionId = "v1",
            interval = AudioAnchor(partId = "p1", startMs = 60_000L, endMs = 90_000L),
          ),
        ),
      ),
      grammarProposal = proposal,
      canApplyGrammar = true,
    )
  }

  @Test fun audit14AriaPanelTabletLight() {
    val state = sampleAriaState()
    val view = renderHost(dark = false) {
      NotebookAriaPanel(
        state = state,
        select = {},
        search = {},
        open = {},
        toggleImage = {},
        dismiss = {},
        onRefreshContext = {},
        onRecordTurn = {},
        onReadTranscript = {},
        onAcceptGrammar = {},
        onIgnoreGrammar = {},
        onAcceptAllGrammar = {},
      )
    }
    captureView(view, "14a_aria_panel_tablet_light.png")
  }

  @Test
  @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit14bAriaPanelPhoneDark() {
    val state = sampleAriaState()
    val view = renderHost(dark = true) {
      NotebookAriaPanel(
        state = state,
        select = {},
        search = {},
        open = {},
        toggleImage = {},
        dismiss = {},
        onRefreshContext = {},
        onRecordTurn = {},
        onReadTranscript = {},
        onAcceptGrammar = {},
        onIgnoreGrammar = {},
        onAcceptAllGrammar = {},
      )
    }
    captureView(view, "14b_aria_panel_phone_dark.png")
  }

  // ── 9. Settings (Tablet 2-Pane Light + Phone Dark) & Diagnostics Sheet ─────────────────────────────────────

  @Test fun audit15SettingsTablet2PaneLight() {
    val view = renderHost(dark = false) {
      QuadernoSettingsPage(
        previewTypes = true,
        onPreviewTypes = {},
        onClose = {},
        reducedMotion = true,
        onReducedMotion = {},
        lastBackupLabel = "15/12/2026 04:30",
        onOpenBackupFolder = {},
      )
    }
    captureView(view, "15a_settings_tablet_light.png")
  }

  @Test
  @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit15bDiagnosticsSheetPhoneDark() {
    QuadernoMetrics.reset()
    try {
      QuadernoMetrics.beginOpen("audit", 0L)
      QuadernoMetrics.completeOpen("audit", 485_000_000L)
      QuadernoMetrics.recordSave(52_000_000L)
      QuadernoMetrics.recordWetInk(4_200_000L)
      QuadernoMetrics.recordFrame(6_100_000L, 120f)
      QuadernoMetrics.recordFrame(14_800_000L, 120f)
      val view = renderHost(dark = true) {
        QuadernoDiagnosticsSheet(visible = true, onDismiss = {})
      }
      captureView(view, "15b_diagnostics_phone_dark.png")
    } finally {
      QuadernoMetrics.reset()
    }
  }

  // ── 10. Templates, Covers & Table Editor ───────────────────────────────────────────────────────────────────

  @Test
  @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit16aTemplatesPhoneLight() {
    val viewTpl = renderHost(dark = false) {
      NoteTemplateSheet(visible = true, onPick = {}, onDismiss = {})
    }
    captureView(viewTpl, "16a_templates_phone_light.png")
  }

  @Test
  @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit16bCoverSheetDark() {
    val note = NoteInfo(id = "n1", title = "Fisica II", cover = Cover.AURORA)
    val view = renderHost(dark = true) {
      LibraryCoverSheet(
        note = note,
        preview = { CoverArt(Cover.COAST) },
        onDismiss = {},
        onPick = { _, _ -> },
      )
    }
    captureView(view, "16b_covers_phone_dark.png")
  }

  @Test
  @Config(qualifiers = "it-w390dp-h844dp-port-hdpi")
  fun audit16cTableEditSheetLight() {
    val table = TextTable(
      offset = 0,
      headerRow = true,
      rows = listOf(
        listOf("Grandezza", "Simbolo", "Unità"),
        listOf("Forza", "F", "N"),
        listOf("Energia", "E", "J"),
      ),
    )
    val view = renderHost(dark = false) {
      TableEditSheet(
        table = table,
        onDismiss = {},
        onSave = { _, _ -> null },
        onDelete = {},
      )
    }
    captureView(view, "16c_table_edit_phone_light.png")
  }

  // ── 11. D46 / T16 Post-Fix Visual Proofs (Scrollable PageFormatDialog & SelectionDock on 360dp @ 200%) ─────

  @Test
  @Config(qualifiers = "it-w360dp-h640dp-port-hdpi")
  fun audit17PageFormatSheet360dp200Pct() {
    val current = NotePage(width = 1080f, height = 1528f)
    val view = renderHost(dark = false, fontScale = 2.0f) {
      PageFormatDialog(
        visible = true,
        current = current,
        onPick = {},
        onDismiss = {},
        notePages = listOf(current),
      )
    }
    captureView(view, "17_page_format_360dp_200pct.png")
  }

  @Test
  @Config(qualifiers = "it-w360dp-h640dp-port-hdpi")
  fun audit18SelectionDock360dpDark() {
    val stroke = PenStroke(
      id = "s1",
      brush = Brush.FOUNTAIN,
      color = Color.BLACK,
      width = 4f,
      points = InkPoints.Builder().apply { add(40f, 40f, 0); add(220f, 90f, 20) }.build(),
    )
    val page = NotePage(width = 1080f, height = 1528f, strokes = listOf(stroke))
    val doc = NotebookDocument(paginated = true, pages = listOf(page, NotePage(width = 1080f, height = 1528f)))
    val view = renderHost(dark = true) {
      Box(Modifier.fillMaxSize()) {
        DockCapsule(Modifier.align(Alignment.BottomCenter)) {
          selectionDock(
            note = doc,
            page = page,
            selected = setOf(stroke.id),
            frame = android.graphics.RectF(40f, 40f, 220f, 90f),
            bitmap = { _, _ -> null },
            dark = true,
            work = SelectionWork(),
            onChange = { _, _ -> },
            onFailure = {},
            dismiss = {},
            onCopy = {},
            onShare = {},
            onTransfer = { _, _, _ -> },
          )
        }
      }
    }
    captureView(view, "18_selection_dock_360dp_dark.png")
  }
}
