package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.TextMatch
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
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
@Config(sdk = [35], application = Application::class, qualifiers = "it-w390dp-h780dp-mdpi")
class NotebookFindBlocksTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()

  @Test fun resultCanBeVisitedButOnlyTheOtherOccurrenceCanBeReplaced() {
    val directory = folder.newFolder()
    val store = NotebookStore(directory)
    val table = TextTable("t", 4, listOf(listOf("570", "nm")))
    val blocked = NotePage(text = PageText("sole\nluce", tables = listOf(table)))
    val plain = NotePage(text = PageText("sole  luce"))
    val note = store.save(NotebookDocument(pages = listOf(blocked, plain), paginated = true))
    val session = NotebookSession(note, store::save)
    val reader = NotebookPdfReader(note.info.id, NotebookMedia(app, store))
    var shown: TextMatch? = null
    val current = app.getString(R.string.qn_find_block)
    val another = app.getString(R.string.qn_find_block_all)
    val replace = app.getString(R.string.qn_find_replace)
    val replaceAll = app.getString(R.string.qn_find_replace_all, 2)
    fun await(label: String) = rule.waitUntil(20_000) {
      rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              NotebookFindPanel(note, session, true, {}, reader, { fail() }, initialQuery = "sole luce") { shown = it }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      await(current)
      rule.onNodeWithText(replaceAll).assertIsNotEnabled()
      rule.onNodeWithText(replace).assertIsNotEnabled()
      rule.onNodeWithText(app.getString(R.string.qn_find_show)).performScrollTo().performClick()
      rule.runOnIdle { assertEquals(blocked.id, shown?.pageId) }
      rule.onNodeWithContentDescription(app.getString(R.string.qn_find_next)).performScrollTo().performClick()
      await(another)
      rule.onNodeWithText(replace).assertIsEnabled()
      rule.onNodeWithText(replaceAll).assertIsNotEnabled()
      rule.onAllNodes(hasSetTextAction()).onLast().performScrollTo().performTextReplacement("stella")
      rule.onNodeWithText(replace).performScrollTo().performClick()
      rule.waitUntil(20_000) { session.state.value.document.pages.last().text.value == "stella" }
      runBlocking {
        assertTrue(session.flush())
        assertTrue(session.finishIfSaved(session.state.value.document.revision))
      }
      val saved = NotebookStore(directory).load(note.info.id)
      assertEquals(blocked, saved.pages.first())
      assertEquals("stella", saved.pages.last().text.value)
    } finally { runBlocking { reader.dispose() } }
  }

  @Test fun closeWithdrawsTheCommandEvenWhileTheSheetIsStillOnScreen() {
    val pause = java.util.concurrent.atomic.AtomicBoolean()
    val preparing = java.util.concurrent.CountDownLatch(1)
    val resume = java.util.concurrent.CountDownLatch(1)
    val owner = Thread.currentThread()
    val styles = object : AbstractList<TextSpan>() {
      override val size = 1
      override fun get(index: Int): TextSpan {
        require(index == 0)
        if (Thread.currentThread() !== owner && pause.compareAndSet(true, false)) {
          preparing.countDown()
          check(resume.await(20, java.util.concurrent.TimeUnit.SECONDS))
        }
        return TextSpan(0, 4, TextStyle(bold = true))
      }
    }
    val page = NotePage(text = PageText("luce luce", spans = styles))
    val note = NotebookDocument(pages = listOf(page))
    val session = NotebookSession(note) { item, _ -> item }
    val store = NotebookStore(folder.newFolder())
    val reader = NotebookPdfReader(note.info.id, NotebookMedia(app, store))
    var dismissed = 0
    val replaceAll = app.getString(R.string.qn_find_replace_all, 2)
    val working = app.getString(R.string.qn_working)
    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              // The host can keep the content composed through the exit animation.
              NotebookFindPanel(note, session, true, { dismissed++ }, reader, { fail() },
                initialQuery = "luce") { fail() }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      rule.waitUntil(20_000) { rule.onAllNodesWithText(replaceAll).fetchSemanticsNodes().isNotEmpty() }
      rule.onAllNodes(hasSetTextAction()).onLast().performScrollTo().performTextReplacement("stella")
      pause.set(true)
      rule.onNodeWithText(replaceAll).performScrollTo().performClick()
      rule.waitUntil(20_000) { preparing.count == 0L }
      rule.onNodeWithText(working).assertExists()
      rule.onNodeWithText(app.getString(R.string.qn_close)).performScrollTo().performClick()
      rule.runOnIdle { assertEquals(1, dismissed) }
      resume.countDown()
      rule.waitUntil(20_000) { rule.onAllNodesWithText(working).fetchSemanticsNodes().isEmpty() }
      rule.runOnIdle {
        assertEquals("luce luce", session.state.value.page.text.value)
        assertFalse(session.state.value.canUndo)
        assertEquals(1, dismissed)
      }
    } finally {
      resume.countDown()
      runBlocking {
        reader.dispose()
        session.flush()
        session.finishIfSaved(session.state.value.document.revision)
      }
    }
  }
}
