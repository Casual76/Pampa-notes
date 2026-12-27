package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageText
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.quaderno.media.PdfFindProgress
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Lotto DL · Long PDF search reports current page and incremental results while keeping cancellation intact. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w390dp-h780dp-mdpi")
class LottoDLPdfPagePanelFindTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()

  private fun label(id: Int, vararg args: Any) = app.getString(id, *args)

  private fun layout(value: String): FluidPageTextLayout {
    val boxes = FloatArray(value.length * 4)
    for (i in value.indices) if (!value[i].isWhitespace()) {
      boxes[4 * i] = .01f * i
      boxes[4 * i + 1] = .4f
      boxes[4 * i + 2] = .01f * i + .008f
      boxes[4 * i + 3] = .42f
    }
    return FluidPageTextLayout(value, boxes)
  }

  private fun pdfBook(
    pageCount: Int,
    supply: suspend (Int) -> FluidPageTextLayout,
  ): Triple<NotebookDocument, NotebookPdfReader, () -> Pair<List<Boolean>, List<File>>> {
    val file = folder.newFile().apply { writeText("%PDF-1.7\n%%EOF\n") }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "application/pdf")
    val store = NotebookStore(folder.newFolder())
    val pages = List(pageCount) { i -> NotePage(pdf = PdfBackground(asset, i)) }
    val note = store.save(NotebookDocument(paginated = true, pages = pages), mapOf(asset.sha256 to file))
    val closedFlags = CopyOnWriteArrayList<Boolean>()
    val temps = CopyOnWriteArrayList<File>()
    val media = NotebookMedia(app, store) { _, temp ->
      temps.add(temp)
      val slot = closedFlags.size
      closedFlags.add(false)
      object : NotebookPdf, FluidPageText {
        override val count = pageCount
        override val locked = false
        override suspend fun size(index: Int) = IntSize(500, 700)
        override suspend fun render(index: Int, target: IntSize) = error("unused")
        override suspend fun pageText(index: Int): FluidPageTextLayout = supply(index)
        override fun close() { closedFlags[slot] = true }
      }
    }
    return Triple(note, NotebookPdfReader(note.info.id, media)) { closedFlags.toList() to temps.toList() }
  }

  @Test fun pdfReaderFindReportsProgressAndIncrementalHitsBeforeFinishing() = runBlocking {
    val reachedGate = CompletableDeferred<Unit>()
    val releaseGate = CompletableDeferred<Unit>()
    val (note, reader, _) = pdfBook(80) { index ->
      if (index == 10) {
        reachedGate.complete(Unit)
        releaseGate.await()
      }
      when (index) {
        3 -> layout("Primo risultato rifrazione")
        60 -> layout("Secondo risultato rifrazione")
        else -> layout("Pagina ordinaria $index")
      }
    }
    val updates = CopyOnWriteArrayList<PdfFindProgress>()
    try {
      val search = async {
        reader.find(note, "rifrazione") { updates.add(it) }
      }
      withTimeout(10_000) { reachedGate.await() }
      val mid = updates.filter { !it.finished && it.result.matches.isNotEmpty() }
      assertTrue("Must emit incremental hit before reaching page 10", mid.isNotEmpty())
      assertTrue(mid.first().scanned in 4..10)
      assertEquals(80, mid.first().total)
      assertEquals(1, mid.first().result.matches.size)
      assertEquals(3, mid.first().result.matches.single().page.index)

      releaseGate.complete(Unit)
      val final = search.await()
      assertEquals(listOf(3, 60), final.matches.map { it.page.index })
      val last = updates.last()
      assertTrue(last.finished)
      assertEquals(80, last.scanned)
      assertEquals(80, last.total)
      assertEquals(2, last.result.matches.size)
    } finally {
      releaseGate.complete(Unit)
      reader.dispose()
    }
  }

  @Test fun cancellingLongPdfFindMidProgressStillClosesThePrivateCopy() = runBlocking {
    val reachedGate = CompletableDeferred<Unit>()
    val (note, reader, inspect) = pdfBook(40) { index ->
      if (index == 6) {
        reachedGate.complete(Unit)
        awaitCancellation()
      }
      if (index == 2) layout("Rifrazione parziale") else layout("Pagina $index")
    }
    val updates = CopyOnWriteArrayList<PdfFindProgress>()
    val search = launch {
      reader.find(note, "rifrazione") { updates.add(it) }
      fail("must cancel")
    }
    try {
      withTimeout(10_000) { reachedGate.await() }
      assertTrue("Hit on page 2 must already be emitted before cancellation", updates.any { it.result.matches.size == 1 })
      search.cancelAndJoin()
      assertTrue(search.isCancelled)
      assertTrue("Cancelled search must never emit finished=true", updates.none { it.finished })
      val (closed, temps) = inspect()
      assertEquals(listOf(true), closed)
      assertTrue(temps.none { it.exists() })
    } finally {
      reader.dispose()
    }
  }

  @Test fun pdfResultsShowsPageProgressAndIncrementalHitsAndAllowsImmediateJump() {
    val reachedGate = CompletableDeferred<Unit>()
    val releaseGate = CompletableDeferred<Unit>()
    val (note, reader, _) = pdfBook(20) { index ->
      if (index == 5) {
        reachedGate.complete(Unit)
        releaseGate.await()
      }
      when (index) {
        1 -> layout("Rifrazione alla seconda pagina")
        15 -> layout("Rifrazione lontana")
        else -> layout("Contenuto pagina $index")
      }
    }
    val session = NotebookSession(note) { doc, _ -> doc }
    var visited: PdfJump? = null
    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              NotebookFindPanel(note, session, true, {}, reader, { visited = it }, initialPdf = true) { fail() }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      rule.onNode(hasSetTextAction()).performTextInput("rifrazione")
      rule.waitUntil(15_000) { reachedGate.isCompleted }
      val progressText = label(R.string.qlottodl_pdf_progress, 5, 20)
      rule.waitUntil(15_000) {
        rule.onAllNodesWithText(progressText).fetchSemanticsNodes().isNotEmpty() &&
          rule.onAllNodesWithText("Rifrazione alla seconda pagina", substring = true).fetchSemanticsNodes().isNotEmpty()
      }
      rule.onNodeWithText(progressText).assertExists()
      // TalkBack would read it again at every page.
      val live = androidx.compose.ui.semantics.SemanticsProperties.LiveRegion
      rule.onNodeWithText(label(R.string.qn_find_count, 1, 1, 2)).assertExists().assert(androidx.compose.ui.test.SemanticsMatcher.keyNotDefined(live))
      rule.onNodeWithText(label(R.string.qn_find_show)).assertIsEnabled().performScrollTo().performClick()
      rule.runOnIdle { assertEquals(note.pages[1].id, visited?.page?.id) }

      releaseGate.complete(Unit)
      rule.waitUntil(15_000) {
        rule.onAllNodesWithText(label(R.string.qn_find_count, 1, 2, 2)).fetchSemanticsNodes().isNotEmpty()
      }
      rule.onNodeWithText(label(R.string.qn_find_count, 1, 2, 2)).assert(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(live))
      rule.onNodeWithText(progressText).assertDoesNotExist()
    } finally {
      releaseGate.complete(Unit)
      runBlocking { reader.dispose(); session.flush(); session.finishIfSaved(session.state.value.document.revision) }
    }
  }

  @Test fun pdfResultsKeepsPreviousHitDuringDebounceAndGuardsStaleJump() {
    val (note, reader, _) = pdfBook(3) { index ->
      if (index == 0) layout("Onde e luce") else layout("Specchio piano")
    }
    val session = NotebookSession(note) { doc, _ -> doc }
    var visits = 0
    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              NotebookFindPanel(note, session, true, {}, reader, { visits++ }, initialPdf = true, initialQuery = "luce") { fail() }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      rule.waitUntil(15_000) {
        rule.onAllNodesWithText("Onde e luce", substring = true).fetchSemanticsNodes().isNotEmpty()
      }
      rule.mainClock.autoAdvance = false
      val field = rule.onNode(hasSetTextAction())
      field.performTextReplacement("specchio")
      rule.mainClock.advanceTimeBy(50)
      rule.waitForIdle()
      // Stale result stays on screen without flashing "In corso…", but jump is disabled.
      rule.onNodeWithText(label(R.string.qn_working)).assertDoesNotExist()
      rule.onNodeWithText("Onde e luce", substring = true).assertExists()
      rule.onNodeWithText(label(R.string.qn_find_show)).assertIsNotEnabled()
      rule.onNodeWithText(label(R.string.qn_find_show)).performScrollTo().performClick()
      rule.waitForIdle()
      assertEquals("Stale PDF hit must not jump during debounce", 0, visits)

      field.performScrollTo().performTextReplacement("")
      rule.mainClock.advanceTimeBy(50)
      rule.waitForIdle()
      rule.onNodeWithText(label(R.string.qn_pdf_find_hint)).assertExists()
    } finally {
      rule.mainClock.autoAdvance = true
      runBlocking { reader.dispose(); session.flush(); session.finishIfSaved(session.state.value.document.revision) }
    }
  }
}
