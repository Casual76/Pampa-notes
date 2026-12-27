package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.TextMatch
import dev.pampa.pampanotes.core.quaderno.editing.findTyped
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Lotto DL · Typed find debounces, keeps previous results without flashing, and never uses stale hits. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w390dp-h780dp-mdpi")
class LottoDLFindPanelTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()

  private fun label(id: Int, vararg args: Any) = app.getString(id, *args)

  private fun awaitText(text: String) = rule.waitUntil(20_000) {
    rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
  }

  @Test fun typingFastDebouncesKeepsPreviousResultsAndEmptiesImmediately() {
    val note = NotebookDocument(pages = listOf(NotePage(text = PageText("costa e costituzione"))))
    val session = NotebookSession(note) { doc, _ -> doc }
    val reader = NotebookPdfReader(note.info.id, NotebookMedia(app, NotebookStore(folder.newFolder())))
    val calls = AtomicInteger(0)
    val working = label(R.string.qn_working)
    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              NotebookFindPanel(
                note, session, true, {}, reader, { fail() },
                findTyped = { doc, term, check ->
                  calls.incrementAndGet()
                  doc.findTyped(term, checkCancelled = check)
                },
              ) {}
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      rule.waitForIdle()
      val field = rule.onAllNodes(hasSetTextAction()).onFirst()
      rule.mainClock.autoAdvance = false
      for (prefix in listOf("c", "co", "cos", "cost")) {
        field.performTextReplacement(prefix)
        rule.mainClock.advanceTimeBy(50)
        rule.waitForIdle()
      }
      assertEquals("Rapid typing must not run findTyped on every letter", 0, calls.get())
      rule.mainClock.autoAdvance = true
      awaitText(label(R.string.qn_find_count, 1, 2, 1))
      assertEquals(1, calls.get())

      // Typing further must keep previous hits visible without flashing "In corso…".
      rule.mainClock.autoAdvance = false
      for (prefix in listOf("costi", "costit", "costitu")) {
        field.performTextReplacement(prefix)
        rule.mainClock.advanceTimeBy(50)
        rule.waitForIdle()
        rule.onNodeWithText(working).assertDoesNotExist()
        rule.onNodeWithText(label(R.string.qn_find_count, 1, 2, 1)).assertExists()
      }
      assertEquals("Further rapid typing must still debounce", 1, calls.get())
      rule.mainClock.autoAdvance = true
      awaitText(label(R.string.qn_find_count, 1, 1, 1))
      assertEquals(2, calls.get())

      // Clearing the query clears results immediately without waiting for debounce.
      rule.mainClock.autoAdvance = false
      field.performTextReplacement("")
      rule.mainClock.advanceTimeByFrame()
      rule.waitForIdle()
      rule.onNodeWithText(label(R.string.qn_find_count, 1, 1, 1)).assertDoesNotExist()
      rule.onNodeWithText(label(R.string.qn_find_show)).assertDoesNotExist()
      rule.onNodeWithText(working).assertDoesNotExist()
    } finally {
      rule.mainClock.autoAdvance = true
      runBlocking { reader.dispose(); session.flush(); session.finishIfSaved(session.state.value.document.revision) }
    }
  }

  @Test fun staleTypedResultsCannotReplaceOrJumpWhileNewQueryIsPending() {
    val note = NotebookDocument(pages = listOf(NotePage(text = PageText("sole e luna"))))
    val session = NotebookSession(note) { doc, _ -> doc }
    val reader = NotebookPdfReader(note.info.id, NotebookMedia(app, NotebookStore(folder.newFolder())))
    val blockLuna = AtomicBoolean(false)
    val lunaStarted = CountDownLatch(1)
    val releaseLuna = CountDownLatch(1)
    val jumps = mutableListOf<TextMatch>()
    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              NotebookFindPanel(
                note, session, true, {}, reader, { fail() },
                initialQuery = "sole",
                findTyped = { doc, term, check ->
                  if (term == "luna" && blockLuna.get()) {
                    lunaStarted.countDown()
                    assertTrue(releaseLuna.await(15, TimeUnit.SECONDS))
                    check()
                  }
                  doc.findTyped(term, checkCancelled = check)
                },
              ) { jumps += it }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      awaitText(label(R.string.qn_find_count, 1, 1, 1))
      rule.onAllNodes(hasSetTextAction()).onLast().performScrollTo().performTextReplacement("stella")
      rule.onNodeWithText(label(R.string.qn_find_replace)).assertIsEnabled()
      rule.onNodeWithText(label(R.string.qn_find_show)).assertIsEnabled()

      blockLuna.set(true)
      rule.onAllNodes(hasSetTextAction()).onFirst().performScrollTo().performTextReplacement("luna")
      rule.waitUntil(15_000) { lunaStarted.count == 0L }
      rule.waitForIdle()
      // The old result stays visible, its actions are disabled, and a search which takes long says so.
      awaitText(label(R.string.qn_working))
      rule.onNodeWithText(label(R.string.qn_find_show)).assertIsNotEnabled()
      rule.onNodeWithText(label(R.string.qn_find_replace)).assertIsNotEnabled()
      rule.onNodeWithText(label(R.string.qn_find_show)).performScrollTo().performClick()
      rule.onNodeWithText(label(R.string.qn_find_replace)).performScrollTo().performClick()
      rule.waitForIdle()
      assertTrue("Stale result must not jump", jumps.isEmpty())
      assertEquals("Stale result must not replace", "sole e luna", session.state.value.page.text.value)

      releaseLuna.countDown()
      rule.waitUntil(15_000) {
        rule.onAllNodesWithText(label(R.string.qn_find_replace)).fetchSemanticsNodes().singleOrNull()
          ?.config?.let { androidx.compose.ui.semantics.SemanticsProperties.Disabled !in it } == true
      }
      rule.onNodeWithText(label(R.string.qn_find_replace)).performScrollTo().performClick()
      rule.waitUntil(15_000) { session.state.value.page.text.value == "sole e stella" }
      assertEquals("sole e stella", session.state.value.page.text.value)
    } finally {
      releaseLuna.countDown()
      runBlocking { reader.dispose(); session.flush(); session.finishIfSaved(session.state.value.document.revision) }
    }
  }

  /** A key and a touch can arrive together, before what is on the screen is drawn again. */
  @Test fun aTouchRightAfterALetterDoesNotActOnTheResultOfBefore() {
    val note = NotebookDocument(pages = listOf(NotePage(text = PageText("sole e luna"))))
    val session = NotebookSession(note) { doc, _ -> doc }
    val reader = NotebookPdfReader(note.info.id, NotebookMedia(app, NotebookStore(folder.newFolder())))
    val jumps = mutableListOf<TextMatch>()
    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              NotebookFindPanel(note, session, true, {}, reader, { fail() }, initialQuery = "sole") { jumps += it }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      awaitText(label(R.string.qn_find_count, 1, 1, 1))
      rule.onAllNodes(hasSetTextAction()).onLast().performScrollTo().performTextReplacement("stella")
      rule.onNodeWithText(label(R.string.qn_find_replace)).assertIsEnabled()
      fun press(text: Int) = checkNotNull(rule.onNodeWithText(label(text)).fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.action)
      val replace = press(R.string.qn_find_replace)
      val show = press(R.string.qn_find_show)
      val write = checkNotNull(rule.onAllNodes(hasSetTextAction()).onFirst().fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.SetText)?.action)
      rule.runOnUiThread {
        write(androidx.compose.ui.text.AnnotatedString("luna"))
        show(); replace()
      }
      rule.waitForIdle()
      assertTrue(jumps.isEmpty())
      assertEquals("sole e luna", session.state.value.page.text.value)
    } finally {
      runBlocking { reader.dispose(); session.flush(); session.finishIfSaved(session.state.value.document.revision) }
    }
  }

  @Test fun switchingNoteOrTabMidSearchCancelsAndNeverMixesResults() {
    val version = RecordingVersion("v1", "parola nella voce", "m")
    val rec = Recording("r1", parts = emptyList(), versions = listOf(version), currentVersion = "v1")
    val noteA = NotebookDocument(info = NoteInfo(id = "noteA"), pages = listOf(NotePage(text = PageText("alfa comune"))), recordings = listOf(rec))
    val noteB = NotebookDocument(info = NoteInfo(id = "noteB"), pages = listOf(NotePage(text = PageText("beta diversa"))))
    val sessionA = NotebookSession(noteA) { doc, _ -> doc }
    val sessionB = NotebookSession(noteB) { doc, _ -> doc }
    val store = NotebookStore(folder.newFolder())
    val readerA = NotebookPdfReader(noteA.info.id, NotebookMedia(app, store))
    val readerB = NotebookPdfReader(noteB.info.id, NotebookMedia(app, store))
    var currentNote by mutableStateOf(noteA)
    var currentSession by mutableStateOf(sessionA)
    var currentReader by mutableStateOf(readerA)
    val inNoteA = CountDownLatch(1)
    val releaseNoteA = CountDownLatch(1)
    val cancelledA = AtomicInteger(0)
    val cancelledADone = CountDownLatch(1)
    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              NotebookFindPanel(
                currentNote, currentSession, true, {}, currentReader, { fail() },
                initialQuery = "alfa",
                listen = {},
                findTyped = { doc, term, check ->
                  if (doc.info.id == "noteA") {
                    inNoteA.countDown()
                    releaseNoteA.await(15, TimeUnit.SECONDS)
                    try { check() } catch (c: CancellationException) {
                      cancelledA.incrementAndGet()
                      cancelledADone.countDown()
                      throw c
                    }
                  }
                  doc.findTyped(term, checkCancelled = check)
                },
              ) {}
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      rule.waitUntil(15_000) { inNoteA.count == 0L }
      // Switch to noteB mid-search.
      rule.runOnIdle {
        currentNote = noteB
        currentSession = sessionB
        currentReader = readerB
      }
      rule.waitForIdle()
      releaseNoteA.countDown()
      awaitText(label(R.string.qn_find_empty))
      assertTrue(cancelledADone.await(15, TimeUnit.SECONDS))
      assertEquals(1, cancelledA.get())
      rule.onNodeWithText("alfa comune", substring = true).assertDoesNotExist()
      rule.onNode(hasSetTextAction()).performTextReplacement("beta")
      awaitText(label(R.string.qn_find_count, 1, 1, 1))
    } finally {
      releaseNoteA.countDown()
      runBlocking {
        readerA.dispose(); readerB.dispose()
        sessionA.flush(); sessionA.finishIfSaved(sessionA.state.value.document.revision)
        sessionB.flush(); sessionB.finishIfSaved(sessionB.state.value.document.revision)
      }
    }
  }

  @Test fun switchingTabMidSearchCancelsInFlightTypedSearch() {
    val version = RecordingVersion("v1", "parola nella voce", "m")
    val part = RecordingPart("p1", Asset("a".repeat(64), 10, "audio/mp4"), 10_000)
    val rec = Recording("r1", parts = listOf(part), versions = listOf(version), currentVersion = "v1")
    val note = NotebookDocument(pages = listOf(NotePage(text = PageText("parola nel testo"))), recordings = listOf(rec))
    val session = NotebookSession(note) { doc, _ -> doc }
    val reader = NotebookPdfReader(note.info.id, NotebookMedia(app, NotebookStore(folder.newFolder())))
    val typedStarted = CountDownLatch(1)
    val releaseTyped = CountDownLatch(1)
    val typedCancelled = AtomicInteger(0)
    val typedCancelledDone = CountDownLatch(1)
    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              NotebookFindPanel(
                note, session, true, {}, reader, { fail() },
                initialQuery = "parola",
                listen = {},
                findTyped = { doc, term, check ->
                  typedStarted.countDown()
                  releaseTyped.await(15, TimeUnit.SECONDS)
                  try { check() } catch (c: CancellationException) {
                    typedCancelled.incrementAndGet()
                    typedCancelledDone.countDown()
                    throw c
                  }
                  doc.findTyped(term, checkCancelled = check)
                },
              ) {}
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      rule.waitUntil(15_000) { typedStarted.count == 0L }
      rule.onNodeWithText(label(R.string.qlottocs_find_in)).performClick()
      rule.waitForIdle()
      releaseTyped.countDown()
      awaitText(label(R.string.qlottocs_find_count, 1, 1))
      assertTrue(typedCancelledDone.await(15, TimeUnit.SECONDS))
      assertEquals("Switching tab mid-search must cancel the in-flight typed search", 1, typedCancelled.get())
    } finally {
      releaseTyped.countDown()
      runBlocking { reader.dispose(); session.flush(); session.finishIfSaved(session.state.value.document.revision) }
    }
  }

  @Test fun protectedNoteClearsResultsOnCloseAndReopenRecomputes() {
    val note = NotebookDocument(info = NoteInfo(id = "lockedNote", locked = true),
      pages = listOf(NotePage(text = PageText("parola riservata"))))
    val session = NotebookSession(note) { doc, _ -> doc }
    val reader = NotebookPdfReader(note.info.id, NotebookMedia(app, NotebookStore(folder.newFolder())))
    var visible by mutableStateOf(true)
    val calls = AtomicInteger(0)
    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              NotebookFindPanel(
                note, session, visible, { visible = false }, reader, { fail() },
                initialQuery = "riservata",
                findTyped = { doc, term, check ->
                  calls.incrementAndGet()
                  doc.findTyped(term, checkCancelled = check)
                },
              ) {}
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      awaitText(label(R.string.qn_find_count, 1, 1, 1))
      assertEquals(1, calls.get())
      rule.runOnIdle { visible = false }
      rule.waitForIdle()
      rule.onNodeWithText("parola riservata", substring = true).assertDoesNotExist()
      rule.runOnIdle { visible = true }
      awaitText(label(R.string.qn_find_count, 1, 1, 1))
      assertEquals("Reopening a protected note must search again instead of retaining results while closed", 2, calls.get())
    } finally {
      runBlocking { reader.dispose(); session.flush(); session.finishIfSaved(session.state.value.document.revision) }
    }
  }
}
