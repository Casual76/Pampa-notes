package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveTiming
import dev.pampa.pampanotes.core.quaderno.model.ConversionNotice
import dev.pampa.pampanotes.core.quaderno.model.ConversionPageIssue
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoDiagnosticsSheet
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics
import dev.pampa.pampanotes.quaderno.editor.SamsungConversionReportSheet
import dev.pampa.pampanotes.quaderno.output.ExportPreflight
import dev.pampa.pampanotes.quaderno.output.OversizedPolicy
import dev.pampa.pampanotes.quaderno.output.QuadernoExportSheet
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Lotto BG · Prove di regressione per i difetti emersi dall'audit visivo R39.1:
 * - schermo intero su nota a pagine nasconde il selettore superiore evitando il doppio indicatore;
 * - diagnostica N7 non duplica «Nessuna misura in questa sessione» quando esistono solo misure dello store;
 * - plurali italiani/inglesi corretti nel riepilogo esportazione e nel report di conversione Samsung.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1220dp-h780dp-land-mdpi")
class LottoBGVisualRefinementsTest {
  @get:Rule val rule = createComposeRule()
  private val app: Application get() = ApplicationProvider.getApplicationContext()

  @After fun tearDown() {
    QuadernoMetrics.reset()
  }

  @Composable
  private fun SheetHost(content: @Composable () -> Unit) {
    val backdrop = rememberGlassBackdrop()
    val modalHost = rememberFluidGlassModalHostState()
    PampaTheme(EngineSettings(themeMode = ThemeMode.LIGHT)) {
      CompositionLocalProvider(LocalFluidGlassModalHostState provides modalHost) {
        Box(Modifier.fillMaxSize()) {
          Box(Modifier.fillMaxSize().glassBackdropSource(backdrop))
          content()
          FluidGlassModalHost(state = modalHost, backdrop = backdrop)
        }
      }
    }
  }

  @Test fun fullScreenOnPaginatedNoteHidesPageStepperAndRestoresItOnExit() {
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy
    }
    rule.waitForIdle()
    val saved = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Fisica II"),
        paginated = true,
        pages = listOf(NotePage(id = "p1")),
      ),
    )
    rule.runOnIdle { model.open(saved.info.id) }
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy
    }
    rule.waitForIdle()
    assertNull(model.message)

    rule.onNodeWithContentDescription(app.getString(R.string.qn_prev)).assertIsDisplayed()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_next)).assertIsDisplayed()

    rule.onNodeWithContentDescription(app.getString(R.string.qn_fullscreen)).performClick()
    rule.waitForIdle()

    rule.onNodeWithContentDescription(app.getString(R.string.qn_fullscreen_leave)).assertIsDisplayed()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_prev)).assertDoesNotExist()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_next)).assertDoesNotExist()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_page, 1, 1)).assertExists()

    rule.onNodeWithContentDescription(app.getString(R.string.qn_fullscreen_leave)).performClick()
    rule.waitForIdle()

    rule.onNodeWithContentDescription(app.getString(R.string.qn_prev)).assertIsDisplayed()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_next)).assertIsDisplayed()
  }

  @Test fun fullScreenOnMultiPageContinuousHidesStepperWhileHorizontalBookKeepsNavigation() {
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy
    }
    rule.waitForIdle()
    val saved = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Analisi II"),
        paginated = true,
        pages = listOf(NotePage(id = "p1"), NotePage(id = "p2")),
      ),
    )
    rule.runOnIdle {
      model.device.choosePageScrollMode(PageScrollMode.CONTINUOUS)
      model.open(saved.info.id)
    }
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy
    }
    rule.waitForIdle()
    assertNull(model.message)

    // In scorrimento continuo (D49), schermo intero nasconde il selettore superiore (le pagine scorrono in verticale).
    rule.onNodeWithContentDescription(app.getString(R.string.qn_fullscreen)).performClick()
    rule.waitForIdle()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_prev)).assertDoesNotExist()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_next)).assertDoesNotExist()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_page, 1, 2)).assertExists()

    // In modalità sfoglio orizzontale a libro, il selettore resta accessibile anche a schermo intero (TalkBack/tastiera/mouse).
    rule.runOnIdle { model.device.choosePageScrollMode(PageScrollMode.HORIZONTAL) }
    rule.waitForIdle()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_prev)).assertIsDisplayed()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_next)).assertIsDisplayed().performClick()
    rule.waitForIdle()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_page, 2, 2)).assertExists()

    rule.runOnIdle { model.device.choosePageScrollMode(PageScrollMode.CONTINUOUS) }
  }

  @Test fun diagnosticsSheetDoesNotDuplicateNoDataWhenOnlyStoreSavesExist() {
    QuadernoMetrics.reset()
    QuadernoMetrics.recordSave(52_000_000L)
    rule.setContent {
      SheetHost {
        QuadernoDiagnosticsSheet(visible = true, onDismiss = {})
      }
    }
    rule.waitForIdle()
    val node = rule.onNodeWithTag("qdiag:save").fetchSemanticsNode()
    val combined = node.config[SemanticsProperties.Text].joinToString("\n") { it.text }
    assertTrue("Expected store duration in: $combined", combined.contains(app.getString(R.string.qlotto6_diagnostics_save)))
    assertFalse("Did not expect duplicated/unlabelled no-data line in: $combined",
      combined.contains(app.getString(R.string.qlotto6_diagnostics_no_data)))
  }

  @Test fun diagnosticsSheetShowsPreparedConsolidatedAndStoreWhenRecorded() {
    QuadernoMetrics.reset()
    QuadernoMetrics.recordAttempt(
      SaveTiming(
        sequence = 1L,
        firstCommandNs = 0L,
        lastCommandNs = 1_000_000L,
        startedNs = 2_000_000L,
        preparedNs = 10_000_000L,
        savedNs = 40_000_000L,
      ),
    )
    rule.setContent {
      SheetHost {
        QuadernoDiagnosticsSheet(visible = true, onDismiss = {})
      }
    }
    rule.waitForIdle()
    val node = rule.onNodeWithTag("qdiag:save").fetchSemanticsNode()
    val combined = node.config[SemanticsProperties.Text].joinToString("\n") { it.text }
    assertTrue(combined.contains("PN preparato"))
    assertTrue(combined.contains("Salvato"))
    assertTrue(combined.contains(app.getString(R.string.qlotto6_diagnostics_save)))
    assertFalse(combined.contains(app.getString(R.string.qlotto6_diagnostics_no_data)))
  }

  @Test fun exportSheetUsesSingularItalianFormsForSingleItems() {
    val single = ExportPreflight(
      ids = listOf("n1"),
      format = NotebookFormat.PDF,
      noteCount = 1,
      pageCount = 1,
      estimatedOutputPages = 1,
      imageCount = 1,
      pdfPageCount = 1,
      recordingCount = 1,
      willRasterizePdf = false,
      willRasterizeDenseInk = false,
      missingRequiredMediaCount = 0,
      missingOptionalAudioCount = 1,
      figureOutsidePageNotes = emptyList(),
      hasUnverifiedConversion = false,
      continuousSheets = emptyList(),
      oversizedElements = emptyList(),
    )
    rule.setContent {
      SheetHost {
        QuadernoExportSheet(
          ids = listOf("n1"),
          format = NotebookFormat.PDF,
          separate = true,
          preflight = single,
          loading = false,
          oversizedPolicy = OversizedPolicy.SPLIT,
          onSelectFormat = {},
          onSelectSeparate = {},
          onSelectOversizedPolicy = {},
          onOpenOrder = {},
          onOpenPaginationPreview = {},
          onConfirm = {},
          onDismiss = {},
        )
      }
    }
    rule.waitForIdle()
    rule.onNodeWithText("1 nota · 1 pagina · ~1 pagina in uscita").assertExists()
    rule.onNodeWithText("Materiali: 1 immagine · 1 pagina PDF · 1 registrazione").assertExists()
    rule.onNodeWithText("1 registrazione ha audio non ancora disponibile: l’esportazione può comunque procedere senza l’audio.")
      .assertExists()
  }

  @Test fun exportSheetUsesPluralItalianFormsForMultipleItems() {
    val plural = ExportPreflight(
      ids = listOf("n1", "n2"),
      format = NotebookFormat.PDF,
      noteCount = 2,
      pageCount = 5,
      estimatedOutputPages = 8,
      imageCount = 4,
      pdfPageCount = 2,
      recordingCount = 2,
      willRasterizePdf = false,
      willRasterizeDenseInk = false,
      missingRequiredMediaCount = 0,
      missingOptionalAudioCount = 2,
      figureOutsidePageNotes = emptyList(),
      hasUnverifiedConversion = false,
      continuousSheets = emptyList(),
      oversizedElements = emptyList(),
    )
    rule.setContent {
      SheetHost {
        QuadernoExportSheet(
          ids = listOf("n1", "n2"),
          format = NotebookFormat.PDF,
          separate = true,
          preflight = plural,
          loading = false,
          oversizedPolicy = OversizedPolicy.SPLIT,
          onSelectFormat = {},
          onSelectSeparate = {},
          onSelectOversizedPolicy = {},
          onOpenOrder = {},
          onOpenPaginationPreview = {},
          onConfirm = {},
          onDismiss = {},
        )
      }
    }
    rule.waitForIdle()
    rule.onNodeWithText("2 note · 5 pagine · ~8 pagine in uscita").assertExists()
    rule.onNodeWithText("Materiali: 4 immagini · 2 pagine PDF · 2 registrazioni").assertExists()
    rule.onNodeWithText("2 registrazioni hanno audio non ancora disponibile: l’esportazione può comunque procedere senza l’audio.")
      .assertExists()
  }

  @Test fun samsungReportUsesSingularAndPluralFormsPerPage() {
    val notice = ConversionNotice(
      missingImages = 3,
      skippedObjects = 1,
      pages = listOf(
        ConversionPageIssue(pageIndex = 0, missingImages = 1, skippedObjects = 1),
        ConversionPageIssue(pageIndex = 1, missingImages = 2, skippedObjects = 0),
      ),
    )
    rule.setContent {
      SheetHost {
        SamsungConversionReportSheet(
          visible = true,
          notice = notice,
          hasSource = true,
          readingOnly = false,
          locked = false,
          placeOf = { page -> page.takeIf { it < 2 } },
          onGoToPage = {},
          onDismiss = {},
        )
      }
    }
    rule.waitForIdle()
    rule.onNodeWithText("1 immagine mancante · 1 elemento saltato").assertExists()
    rule.onNodeWithText("2 immagini mancanti · 0 elementi saltati").assertExists()
  }

  @Test
  @Config(sdk = [35], application = Application::class, qualifiers = "en-w1220dp-h780dp-land-mdpi")
  fun exportSheetUsesEnglishSingularZeroAndPluralForms() {
    val single = ExportPreflight(
      ids = listOf("n1"),
      format = NotebookFormat.PDF,
      noteCount = 1,
      pageCount = 1,
      estimatedOutputPages = 1,
      imageCount = 0,
      pdfPageCount = 1,
      recordingCount = 1,
      willRasterizePdf = false,
      willRasterizeDenseInk = false,
      missingRequiredMediaCount = 0,
      missingOptionalAudioCount = 1,
      figureOutsidePageNotes = emptyList(),
      hasUnverifiedConversion = false,
      continuousSheets = emptyList(),
      oversizedElements = emptyList(),
    )
    rule.setContent {
      SheetHost {
        QuadernoExportSheet(
          ids = listOf("n1"),
          format = NotebookFormat.PDF,
          separate = true,
          preflight = single,
          loading = false,
          oversizedPolicy = OversizedPolicy.SPLIT,
          onSelectFormat = {},
          onSelectSeparate = {},
          onSelectOversizedPolicy = {},
          onOpenOrder = {},
          onOpenPaginationPreview = {},
          onConfirm = {},
          onDismiss = {},
        )
      }
    }
    rule.waitForIdle()
    rule.onNodeWithText("1 note · 1 page · ~1 output page").assertExists()
    rule.onNodeWithText("Materials: 0 images · 1 PDF page · 1 recording").assertExists()
    rule.onNodeWithText("1 recording has audio not yet available: export can still proceed without audio.")
      .assertExists()
  }

  @Test
  @Config(sdk = [35], application = Application::class, qualifiers = "en-w1220dp-h780dp-land-mdpi")
  fun exportSheetUsesEnglishPluralFormsForMultipleItems() {
    val plural = ExportPreflight(
      ids = listOf("n1", "n2"),
      format = NotebookFormat.PDF,
      noteCount = 2,
      pageCount = 5,
      estimatedOutputPages = 8,
      imageCount = 4,
      pdfPageCount = 2,
      recordingCount = 0,
      willRasterizePdf = false,
      willRasterizeDenseInk = false,
      missingRequiredMediaCount = 0,
      missingOptionalAudioCount = 2,
      figureOutsidePageNotes = emptyList(),
      hasUnverifiedConversion = false,
      continuousSheets = emptyList(),
      oversizedElements = emptyList(),
    )
    rule.setContent {
      SheetHost {
        QuadernoExportSheet(
          ids = listOf("n1", "n2"),
          format = NotebookFormat.PDF,
          separate = true,
          preflight = plural,
          loading = false,
          oversizedPolicy = OversizedPolicy.SPLIT,
          onSelectFormat = {},
          onSelectSeparate = {},
          onSelectOversizedPolicy = {},
          onOpenOrder = {},
          onOpenPaginationPreview = {},
          onConfirm = {},
          onDismiss = {},
        )
      }
    }
    rule.waitForIdle()
    rule.onNodeWithText("2 notes · 5 pages · ~8 output pages").assertExists()
    rule.onNodeWithText("Materials: 4 images · 2 PDF pages · 0 recordings").assertExists()
    rule.onNodeWithText("2 recordings have audio not yet available: export can still proceed without audio.")
      .assertExists()
  }

  @Test
  @Config(sdk = [35], application = Application::class, qualifiers = "en-w1220dp-h780dp-land-mdpi")
  fun samsungReportUsesEnglishSingularZeroAndPluralForms() {
    val notice = ConversionNotice(
      missingImages = 3,
      skippedObjects = 1,
      pages = listOf(
        ConversionPageIssue(pageIndex = 0, missingImages = 1, skippedObjects = 1),
        ConversionPageIssue(pageIndex = 1, missingImages = 2, skippedObjects = 0),
      ),
    )
    rule.setContent {
      SheetHost {
        SamsungConversionReportSheet(
          visible = true,
          notice = notice,
          hasSource = true,
          readingOnly = false,
          locked = false,
          placeOf = { page -> page.takeIf { it < 2 } },
          onGoToPage = {},
          onDismiss = {},
        )
      }
    }
    rule.waitForIdle()
    rule.onNodeWithText("1 missing image · 1 skipped item").assertExists()
    rule.onNodeWithText("2 missing images · 0 skipped items").assertExists()
  }
}
