package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import android.graphics.Color
import android.text.TextPaint
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassNamespace
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.quaderno.tools.DockCapsule
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.aria.LocalGrammarChecker
import dev.pampa.pampanotes.core.quaderno.aria.NoteRevision
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.TextFormatting
import dev.pampa.pampanotes.quaderno.aria.AriaAction
import dev.pampa.pampanotes.quaderno.aria.AriaReview
import dev.pampa.pampanotes.quaderno.aria.NotebookAriaPanel
import dev.pampa.pampanotes.quaderno.editor.formattingDock
import dev.pampa.pampanotes.quaderno.editor.NoteHeader
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.PageFormatDialog
import dev.pampa.pampanotes.quaderno.editor.selectionDock
import dev.pampa.pampanotes.quaderno.editor.SelectionWork
import dev.pampa.pampanotes.quaderno.library.LibraryPlaces
import dev.pampa.pampanotes.quaderno.library.LibraryView
import dev.pampa.pampanotes.quaderno.library.libraryPlaces
import dev.pampa.pampanotes.quaderno.text.RunSpan
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.ui.theme.PampaTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Lotto D · Suite Compose/UI di accettazione per `PROVE.md` (`T01`, `T14`, `T16`) e verifica automatica
 * dei fix D46: contrasto evidenziatore in scuro, 360dp @ 200%, RTL, TalkBack e bersagli >= 48 dp.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w360dp-h640dp-port-hdpi")
class LottoDAcceptanceAppTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val context: Context get() = app

  @Test fun t14DarkModeHighlightGuaranteesWcagContrastWhileKeepingLightUnchanged() {
    // In vista scura (testo base bianco su giallo #FFFF00) deve garantire contrasto >= 4.5:1 (passando a testo nero).
    val darkSpan = RunSpan(TextStyle(highlight = Color.YELLOW), android.graphics.Typeface.DEFAULT_BOLD, dark = true)
    val darkPaint = TextPaint().apply { color = Color.WHITE }
    darkSpan.updateDrawState(darkPaint)
    val darkContrast = ColorUtils.calculateContrast(darkPaint.color or 0xFF000000.toInt(), darkPaint.bgColor or 0xFF000000.toInt())
    assertTrue("T14/D46 · Il testo evidenziato in scuro deve avere contrasto >= 4.5:1 (era $darkContrast)", darkContrast >= 4.5)
    assertEquals(Color.BLACK, darkPaint.color)

    // In vista chiara (esportazione/stampa) i colori espliciti dell'utente (es. rosso su giallo) restano invariati (T14).
    val lightRedSpan = RunSpan(TextStyle(color = Color.RED, highlight = Color.YELLOW), android.graphics.Typeface.DEFAULT_BOLD, dark = false)
    val lightRedPaint = TextPaint().apply { color = Color.BLACK }
    lightRedSpan.updateDrawState(lightRedPaint)
    assertEquals("T14 · In vista chiara il rosso su giallo non deve mai essere alterato", Color.RED, lightRedPaint.color)
    assertEquals(Color.YELLOW, lightRedPaint.bgColor)

    // In vista scura un evidenziatore traslucido (25% giallo su nero -> oliva scuro) compone su nero e mantiene testo bianco!
    val translucentSpan = RunSpan(TextStyle(highlight = 0x40FFFF00), android.graphics.Typeface.DEFAULT_BOLD, dark = true)
    val translucentPaint = TextPaint().apply { color = Color.WHITE }
    translucentSpan.updateDrawState(translucentPaint)
    assertEquals("Evidenziatore traslucido su carta nera deve mantenere testo bianco leggibile", Color.WHITE, translucentPaint.color)

    // Sfondo evidenziazione scuro (blu notte) in modalità scura mantiene testo bianco leggibile.
    val navySpan = RunSpan(TextStyle(highlight = 0xFF1E3A8A.toInt()), android.graphics.Typeface.DEFAULT_BOLD, dark = true)
    val navyPaint = TextPaint().apply { color = Color.WHITE }
    navySpan.updateDrawState(navyPaint)
    assertEquals(Color.WHITE, navyPaint.color)
  }

  @Test fun t16PageFormatSheetAt360dp200Pct() {
    var picked: PageSize? = null
    var dismissed = false
    val page = NotePage(width = 1080f, height = 1528f)
    rule.setContent {
      val base = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2.0f)) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              PageFormatDialog(
                visible = true,
                current = page,
                onPick = { picked = it },
                onDismiss = { dismissed = true },
                notePages = listOf(page),
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    // Anche a 200% su 360dp, l'ultima opzione ("Quadrata") è scorribile e cliccabile e "Annulla" è visibile.
    rule.onNodeWithText(context.getString(R.string.qn_cancel)).assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.qpage_square)).performScrollTo().performClick()
    rule.waitForIdle()
    assertNotNull("La scelta Quadrata deve essere selezionabile anche a 200% su 360dp", picked)
    assertFalse(dismissed)
  }

  @Test fun t16SelectionDock360dpKeepsClosePinnedAndDeleteScrollable() {
    var closed = false
    var deleted = false
    val stroke = PenStroke(
      id = "s1", brush = Brush.FOUNTAIN, color = Color.BLACK, width = 4f,
      points = InkPoints.Builder().apply { add(20f, 20f, 0); add(120f, 80f, 10) }.build(),
    )
    val page = NotePage(width = 1080f, height = 1528f, strokes = listOf(stroke))
    val doc = NotebookDocument(paginated = true, pages = listOf(page, NotePage(width = 1080f, height = 1528f)))
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = ThemeMode.DARK)) {
        Box(Modifier.fillMaxSize()) {
          DockCapsule(Modifier.align(Alignment.BottomCenter)) {
            selectionDock(
              note = doc,
              page = page,
              selected = setOf(stroke.id),
              frame = android.graphics.RectF(20f, 20f, 120f, 80f),
              bitmap = { _, _ -> null },
              dark = true,
              work = SelectionWork(),
              onChange = { _, next -> if (next.strokes.isEmpty()) deleted = true },
              onFailure = {},
              dismiss = { closed = true },
              onCopy = {},
              onShare = {},
              onTransfer = { _, _, _ -> },
            )
          }
        }
      }
    }
    // Chiudi selezione è fisso in trailing -> subito visibile senza scorrere anche su 360dp!
    rule.onNodeWithContentDescription(context.getString(R.string.qn_clear_selection)).assertIsDisplayed().performClick()
    assertTrue(closed)
    // Elimina è raggiungibile scorrendo la capsula orizzontalmente!
    rule.onNodeWithContentDescription(context.getString(R.string.qn_delete)).performScrollTo().performClick()
    assertTrue(deleted)
  }

  @Test fun t16TalkBackReadingHeaderFormattingStrikeAnd48dpFolderToggle() {
    val prefs = LibraryPreferences(
      folders = mapOf(
        "f-root" to LibraryFolder("Fisica", NoteInfo.ROOT),
        "f-sub" to LibraryFolder("Meccanica", "f-root"),
      ),
    )
    val places = LibraryPlaces(
      view = LibraryView.Folder,
      current = NoteInfo.ROOT,
      filtered = false,
      library = prefs,
      names = mapOf(NoteInfo.ROOT to "Note", "f-root" to "Fisica", "f-sub" to "Meccanica"),
      counts = mapOf(NoteInfo.ROOT to 0, "f-root" to 1, "f-sub" to 1),
      all = 1,
      favorites = 0,
      recordings = 0,
      trash = 0,
      canEditFolders = true,
    )
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val ns = rememberFluidGlassNamespace()
        androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
          NoteHeader(
            info = NoteInfo(title = "Fisica Quantistica"),
            namespace = ns,
            wide = false,
            reading = true,
            back = {},
            rename = {},
            review = {},
            aria = {},
            voice = {},
            toggleReading = {},
            fullScreen = {},
            menu = {},
          )
          DockCapsule {
            formattingDock(
              editor = null,
              formatting = TextFormatting(style = TextStyle(strike = true)),
              dark = false,
              pen = {},
              undo = {},
              redo = {},
              canUndo = false,
              canRedo = false,
            )
          }
          LazyColumn {
            libraryPlaces(
              places = places,
              go = { it() },
              onView = {},
              onFolder = {},
              onCommand = { _, _ -> },
              onNewFolder = null,
              onImport = null,
              onToggleCollapse = {},
            )
          }
        }
      }
    }
    // 1. In modalità lettura, TalkBack legge il titolo reale con semantica heading() (non "Titolo").
    rule.onNodeWithText("Fisica Quantistica")
      .assertIsDisplayed()
      .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    // 2. Il pulsante Barrato espone lo stato Selected = true.
    rule.onNodeWithContentDescription(context.getString(R.string.qn_strike))
      .performScrollTo()
      .assertIsSelected()
    // 3. Il pulsante di chiusura sottocartella ha bersaglio >= 48×48 dp.
    val toggleDesc = context.getString(R.string.qnav_folder_collapse, "Fisica")
    val bounds = rule.onNodeWithContentDescription(toggleDesc).getUnclippedBoundsInRoot()
    assertTrue("Larghezza toggle cartella >= 48dp (era ${bounds.right - bounds.left})", bounds.right - bounds.left >= 48.dp)
    assertTrue("Altezza toggle cartella >= 48dp (era ${bounds.bottom - bounds.top})", bounds.bottom - bounds.top >= 48.dp)
  }

  @Test fun t16AriaGrammarMirrorsArrowInRtl() {
    val raw = "Testo con  spazi doppi"
    val proposal = LocalGrammarChecker.analyze(NoteRevision("n1", 1L), NotePage(id = "p1", text = PageText(raw)))
    val state = AriaReview(
      action = AriaAction.GRAMMAR,
      notes = 1,
      grammarProposal = proposal,
      canApplyGrammar = true,
    )
    rule.setContent {
      CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              NotebookAriaPanel(
                state = state,
                select = {},
                search = {},
                open = {},
                toggleImage = {},
                dismiss = {},
                onAcceptGrammar = {},
                onIgnoreGrammar = {},
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNode(hasScrollAction()).performScrollToNode(hasText("←", substring = true))
    rule.onNodeWithText("←", substring = true).assertIsDisplayed()
  }

  @Test fun t16LocalBackupPassphraseErrorAnnouncesWithPoliteLiveRegion() {
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            LocalBackupSheet(
              visible = true,
              lastVerifiedLabel = null,
              busy = false,
              onRunAction = { _, _ -> },
              onDismiss = {},
            )
          }
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }
    rule.onNodeWithTag("qbackup:create").performScrollTo().performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qlottob_backup_passphrase_short))
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
  }

  @Test fun t01FiftyLineInsertionFontSwitchAndViewportResizeKeepSheetInkInvariant() = runBlocking {
    val store = NotebookStore(temp.newFolder("t01-store"))
    val formulaStroke = PenStroke(
      id = "formula-1",
      brush = Brush.FOUNTAIN,
      color = Color.BLACK,
      width = 4.5f,
      points = InkPoints.Builder().apply {
        add(120f, 640f, 0, 0.7f)
        add(340f, 645f, 20, 0.8f)
      }.build(),
    )
    val saved = store.save(
      NotebookDocument(
        info = NoteInfo(title = "T01 Geometria"),
        paginated = false,
        pages = listOf(
          NotePage(
            width = 1080f,
            height = 1528f,
            text = PageText("Formula:\nE = mc^2"),
            strokes = listOf(formulaStroke),
          ),
        ),
      ),
    )
    val session = NotebookSession(saved, { p, _ -> p }, store::save)
    try {
      val sheet = NotebookSheet(context).apply {
        wet.enabled = false
        bind(session.state.value.page, NotebookTools(selected = EditorTool.TEXT), dark = false, paginated = false)
        onChange = { next -> session.edit(next) }
      }
      // 1. Misura/layout a larghezza tablet (1080px), inserisce 50 righe prima della formula e cambia font via NotebookTextView!
      sheet.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1528, View.MeasureSpec.EXACTLY))
      sheet.layout(0, 0, 1080, 1528)
      val prefix = (1..50).joinToString("") { "Riga introduttiva $it\n" }
      sheet.editor.text.insert(0, prefix)
      sheet.editor.setSelection(0, sheet.editor.text.length)
      sheet.editor.setFont(TextFont.SERIF)
      sheet.editor.setFont(TextFont.MONOSPACE)
      sheet.bind(session.state.value.page, NotebookTools(selected = EditorTool.TEXT), dark = false, paginated = false)

      // 2. Cambio viewport a larghezza telefono stretto (420px) e ritorno a tablet (1080px) senza alcun drift della penna!
      sheet.measure(View.MeasureSpec.makeMeasureSpec(420, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
      sheet.layout(0, 0, 420, 800)
      sheet.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1528, View.MeasureSpec.EXACTLY))
      sheet.layout(0, 0, 1080, 1528)

      assertTrue("Persistenza sessione deve riuscire", session.flush())
      val reloaded = store.load(saved.info.id)
      val persistedPage = reloaded.pages.single()
      assertTrue("Il testo persistito contiene tutte le 50 righe e la formula", persistedPage.text.value.startsWith("Riga introduttiva 1\n") && persistedPage.text.value.endsWith("E = mc^2"))
      assertEquals(1, persistedPage.strokes.size)
      val s = persistedPage.strokes.single()
      assertEquals(4.5f, s.width, 0.0001f)
      assertEquals(120f, s.points.x(0), 0.0001f)
      assertEquals(640f, s.points.y(0), 0.0001f)
      assertEquals(340f, s.points.x(1), 0.0001f)
      assertEquals(645f, s.points.y(1), 0.0001f)
      assertEquals(persistedPage.strokes, sheet.page.strokes)
    } finally {
      session.flush()
      session.finishIfSaved(session.state.value.document.revision)
    }
  }
}
