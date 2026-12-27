package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.ui.geometry.Rect
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageLinks
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageLink
import android.app.Application
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.viewer.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w360dp-h720dp-mdpi")
class NotebookPdfPanelTest {
  @get:Rule val folder = TemporaryFolder()
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private lateinit var reader: NotebookPdfReader
  private lateinit var note: NotebookDocument
  private var pageReads = 0
  private var jump: PdfJump? = null
  private val sample = "La luce attraversa il prisma"
  private val mock = object : NotebookPdf, FluidPageText, FluidPageOutline, FluidPageLinks {
    override suspend fun links(index: Int) = if (index != 2) emptyList() else listOf(
      FluidPageLink(Rect.Zero, uri = "https://www.unipi.it/ottica"), FluidPageLink(Rect.Zero, uri = "javascript:boh()"), FluidPageLink(Rect.Zero, uri = "https://www.unipi.it/ottica"),
    )
    override val count = 3
    override val locked = false
    override suspend fun size(index: Int) = IntSize(580, 820)
    override suspend fun render(index: Int, target: IntSize) = error("No raster for reading text")
    override fun close() = Unit
    override suspend fun outline() = listOf(
      FluidPageOutlineItem("Lenti", 2), FluidPageOutlineItem("Da escludere", 1),
    )
    override suspend fun pageText(index: Int): FluidPageTextLayout {
      pageReads++
      check(index != 1)
      val text = if (index == 0) sample else "Luce nel vuoto"
      return FluidPageTextLayout(text, FloatArray(text.length * 4))
    }
  }

  private fun show(typed: Boolean = false, content: @Composable (NotebookSession) -> Unit) {
    val file = folder.newFile().apply { writeText("%PDF-1.6\n%%EOF") }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "application/pdf")
    val store = NotebookStore(folder.newFolder())
    val first = NotePage(text = PageText(if (typed) "Formula digitata" else ""), pdf = PdfBackground(asset, 0))
    val other = NotePage(pdf = PdfBackground(asset, 2))
    note = store.save(NotebookDocument(paginated = true, pages = listOf(first, NotePage(), other)),
      mapOf(asset.sha256 to file))
    reader = NotebookPdfReader(note.info.id, NotebookMedia(app, store) { _, _ -> mock })
    val session = NotebookSession(note) { _, _ -> error("A PDF result is read-only") }
    rule.setContent {
      CompositionLocalProvider(LocalDensity provides Density(1f, 2f), LocalLayoutDirection provides LayoutDirection.Rtl) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              content(session)
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
    }
  }

  private fun await(text: String) {
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }
  }

  @Test fun pdfSearchNavigatesUsingNotebookPagesAndDoesNotOfferReplacement() {
    show { session ->
      NotebookFindPanel(note, session, true, {}, reader, { jump = it }) { fail() }
    }
    try {
      rule.onNode(hasSetTextAction()).assertIsFocused().performTextInput("luce")
      await(sample)
      rule.onNodeWithText(app.getString(R.string.qn_find_replace)).assertDoesNotExist()
      rule.onNodeWithContentDescription(app.getString(R.string.qn_find_next)).performScrollTo().performClick()
      await("Luce nel vuoto")
      rule.onNodeWithText(app.getString(R.string.qn_find_show)).performScrollTo().performClick()
      rule.runOnIdle { assertEquals(note.pages.last().id, jump!!.page.id) }
      assertEquals(2, pageReads)
    } finally { runBlocking { reader.dispose() } }
  }

  @Test fun escapeClosesTheReadingPaneBeforeTheFirstTab() {
    var closed = false
    show { PdfPagePanel(note, note.pages.first(), reader, true, { closed = true }, {}) }
    try {
      await(sample)
      rule.onNodeWithText(sample).performKeyInput { pressKey(Key.Escape) }
      rule.runOnIdle { assertTrue(closed) }
    } finally { runBlocking { reader.dispose() } }
  }

  @Test fun aTypedQueryOnMixedPaperAvoidsThePdfUntilItsTabIsChosen() {
    show(typed = true) { session ->
      NotebookFindPanel(note, session, true, {}, reader, { jump = it }) { fail() }
    }
    try {
      rule.onNode(hasSetTextAction()).performTextInput("Formula")
      await("Formula digitata")
      assertEquals(0, pageReads)
      rule.onNodeWithText(app.getString(R.string.qn_pdf_label)).performScrollTo().performClick()
      await(app.getString(R.string.qn_pdf_find_empty))
      assertEquals(2, pageReads)
    } finally { runBlocking { reader.dispose() } }
  }

  @Test fun pageTextIsCopiedOnlyOnRequestAndRemovedDestinationsAreNotOffered() {
    val clipboard = requireNotNull(app.getSystemService(ClipboardManager::class.java))
    val before = clipboard.primaryClip
    show { PdfPagePanel(note, note.pages.first(), reader, true, {}, { jump = it }) }
    try {
      await(sample)
      assertEquals(before, clipboard.primaryClip)
      rule.onNodeWithText(app.getString(R.string.qn_pdf_copy_page)).performScrollTo().performClick()
      rule.runOnIdle { assertEquals(sample, clipboard.primaryClip!!.getItemAt(0).text.toString()) }
      rule.onNodeWithText(app.getString(R.string.qn_pdf_outline)).assertIsDisplayed().performClick()
      await("Lenti")
      rule.onNodeWithText("Da escludere").assertDoesNotExist()
      rule.onNodeWithText("Lenti").performScrollTo().performClick()
      rule.runOnIdle { assertEquals(note.pages[2].id, jump!!.page.id) }
    } finally { runBlocking { reader.dispose() } }
  }

  /** Lotto CM · From a page of exercises between two slides, the outline of the handout is one touch away. */
  @Test fun theOutlineOfAHandoutOpensOnItsNames() {
    val asked = mutableListOf<String>()
    show { OutlineSheet(visible = true, note = remember { note.copy(pages = listOf(NotePage(id = "bianca")) + note.pages) }, onJump = {}, onDismiss = {}, from = 0, onHandout = { asked += it }) }
    try {
      rule.onNodeWithText(app.getString(R.string.qlottocm_handout)).assertIsDisplayed().performClick()
      rule.runOnIdle { assertEquals(listOf(note.pages.first().id), asked) }
    } finally { runBlocking { reader.dispose() } }
  }

  /** Who does not touch the page finds here what the page leads to. */
  @Test fun theAddressesOfAPageOpenFromHereToo() {
    val opened = mutableListOf<String>()
    show { PdfPagePanel(note, note.pages.last(), reader, true, {}, { jump = it }, open = { opened += it }) }
    try {
      await("Luce nel vuoto")
      rule.onNodeWithText(app.getString(R.string.qn_pdf_links)).performClick()
      await("www.unipi.it/ottica")
      rule.onNodeWithText("javascript", substring = true).assertDoesNotExist()
      rule.onNodeWithText("www.unipi.it/ottica").performClick()
      rule.runOnIdle { assertEquals(listOf("https://www.unipi.it/ottica"), opened) }
    } finally { runBlocking { reader.dispose() } }
  }

  @Test fun askedForTheOutlineItIsThereAtOnce() {
    show { PdfPagePanel(note, note.pages.first(), reader, true, {}, { jump = it }, outline = true) }
    try {
      await("Lenti")
      rule.onNodeWithText(app.getString(R.string.qlottocm_no_outline)).assertDoesNotExist()
    } finally { runBlocking { reader.dispose() } }
  }

  @Test fun theNextPageStartsFromItsOwnFirstSection() {
    var text by mutableStateOf("Prima pagina. " + "riga\n".repeat(700))
    show { SelectablePdfText("nota", text, false) }
    try {
      await("Prima pagina.")
      rule.onNodeWithContentDescription(app.getString(R.string.qn_pdf_next_section)).performClick()
      rule.onNodeWithText("Prima pagina.", substring = true).assertDoesNotExist()
      // The text changes while the same panel stays on screen: no gap in which the sections could be forgotten.
      rule.runOnIdle { text = "Seconda pagina. " + "riga\n".repeat(700) }
      await("Seconda pagina.")
    } finally { runBlocking { reader.dispose() } }
  }

  @Test fun longSelectablePagesKeepEveryCharacterAcrossTextSections() {
    val original = "a".repeat(3071) + "😀" + "testo\n".repeat(650)
    val chunks = pdfTextChunks(original)
    assertTrue(chunks.size > 2)
    assertTrue(chunks.all { it.isNotEmpty() && !it.first().isLowSurrogate() && !it.last().isHighSurrogate() })
    assertEquals(original, chunks.joinToString(""))
    for (symbol in listOf("e\u0301", "👩🏽‍🎓", "🇮🇹")) {
      val pages = pdfTextChunks("a".repeat(3071) + symbol + "testo")
      assertTrue(pages.any { it.contains(symbol) })
    }
  }
}
