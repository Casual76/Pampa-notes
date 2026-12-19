package dev.pampa.pampanotes.quaderno.output

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.NotebookFormat
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.ui.theme.PampaTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1040dp-h800dp-xhdpi")
class PageBreakCommandsTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val media by lazy { NotebookMedia(app, NotebookStore(temp.newFolder())) }
  private val margin = PenStroke(brush = Brush.MONOLINE, width = 4f, points = InkPoints.Builder().apply {
    add(40f, 90f, 0)
    add(40f, 4490f, 1000)
  }.build())
  private val sheet = NotePage(id = "sheet", height = 5600f, strokes = listOf(margin))
  private val key = breakKey("lesson", sheet.id)
  private fun estimate(page: NotePage = sheet, cuts: Map<String, List<Float>> = emptyMap()) = runBlocking {
    val doc = NotebookDocument(info = NoteInfo(id = "lesson", title = "Lezione"), pages = listOf(page), paginated = false)
    ExportPreflightAnalyzer.analyzeDocuments(app, media, listOf(doc), NotebookFormat.PDF, cuts, OversizedPolicy.FIT_PAGE)
  }

  private fun show(content: @Composable () -> Unit) {
    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        val backdrop = rememberGlassBackdrop()
        val modal = rememberFluidGlassModalHostState()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides modal) {
          Box(Modifier.fillMaxSize()) {
            content()
            FluidGlassModalHost(state = modal, backdrop = backdrop)
          }
        }
      }
    }
  }

  @Test fun aMarginLineDoesNotOfferAnIneffectiveScaleControl() {
    val simple = estimate()
    val both = estimate(sheet.copy(images = listOf(
      PageImage(asset = Asset("a".repeat(64), 100, "image/png"), width = 480f, height = 1800f, left = 300f, top = 120f),
    )))
    val state = mutableStateOf(simple)
    show {
      QuadernoExportSheet(ids = listOf("lesson"), format = NotebookFormat.PDF, separate = false,
        preflight = state.value, loading = false, oversizedPolicy = OversizedPolicy.FIT_PAGE, onSelectFormat = {},
        onSelectSeparate = {}, onSelectOversizedPolicy = {}, onOpenOrder = {}, onOpenPaginationPreview = {},
        onConfirm = {}, onDismiss = {})
    }
    val fit = app.getString(R.string.qlottob_export_oversized_fit)
    rule.onNodeWithText(fit).assertDoesNotExist()
    rule.onNodeWithTag("qexport:pagination").assertIsEnabled()
    rule.onNodeWithTag("qexport:confirm").assertIsEnabled()
    rule.runOnIdle { state.value = both }
    rule.onNodeWithText(fit).assertExists()
    rule.onNodeWithText(app.getString(R.string.qlottob_export_oversized_notice, 2)).assertDoesNotExist()
  }

  @Test fun aManualMoveWaitsForTheRealCutsAndAutomaticRestoresTheOriginalOnes() {
    val original = estimate().continuousSheets.single()
    val displayed = mutableStateOf(original)
    val requests = mutableStateOf(emptyMap<String, List<Float>>())
    show {
      PdfPaginationPreviewSheet(listOf(displayed.value), requests.value,
        onUpdateBreaks = { k, v -> requests.value = requests.value + (k to v) },
        onResetBreaks = { requests.value = requests.value - it }, onDone = {})
    }
    fun row(n: Int, slice: PrintSlice) = app.getString(R.string.qlottob_pagination_page_row, n,
      slice.top.roundToInt(), slice.bottom.roundToInt())
    val start = row(1, original.slices.first())
    rule.onNodeWithText(start).assertExists()
    val label = app.getString(R.string.qlottob_pagination_break_label, 1,
      (100f * original.autoBreaks.first() / original.pageHeight).roundToInt())
    val down = app.getString(R.string.qlottob_pagination_move_down) + " · " + label
    rule.onNodeWithContentDescription(down).performClick()
    rule.onNodeWithText(start).assertDoesNotExist()
    rule.onNodeWithText(app.getString(R.string.qlottob_export_checking)).assertExists()
    val updated = estimate(cuts = requests.value).continuousSheets.single()
    assertTrue(updated.slices.any { it.bottom == requests.value.getValue(key).first() })
    rule.runOnIdle { displayed.value = updated }
    updated.slices.forEachIndexed { i, part -> rule.onNodeWithText(row(i + 1, part)).assertExists() }
    rule.onNodeWithText(app.getString(R.string.qlottob_pagination_auto)).performClick()
    rule.runOnIdle {
      assertTrue(requests.value.isEmpty())
      displayed.value = original
    }
    rule.onNodeWithText(start).assertExists()
  }

  @Test fun anAddedBreakIsInsideAPageInThePreview() {
    val page = NotePage(height = 7900f, text = PageText("Una riga"))
    val original = estimate(page).continuousSheets.single()
    val shown = original.slices.single()
    var cuts = emptyList<Float>()
    show {
      PdfPaginationPreviewSheet(listOf(original), emptyMap(), onUpdateBreaks = { _, value -> cuts = value },
        onResetBreaks = {}, onDone = {})
    }
    rule.onNodeWithText(app.getString(R.string.qlottob_pagination_add)).performClick()
    rule.runOnIdle {
      val added = cuts.single()
      assertTrue(added > shown.top && added < shown.bottom)
    }
    val edited = estimate(page, mapOf(original.key to cuts)).continuousSheets.single()
    assertEquals(2, edited.slices.size)
    assertEquals(cuts.first(), edited.slices.last().top, 0f)
  }
}
