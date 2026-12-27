package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.findHeard
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.timeline.SpokenMoments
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

/** Lotto DL · HeardFind and TranscriptEditPanel debounce, keep previous results, guard stale actions, and cache preparation. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w800dp-h1200dp-mdpi")
class LottoDLHeardAndTranscriptEditTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()

  private fun label(id: Int, vararg args: Any) = app.getString(id, *args)
  private fun awaitText(text: String) = rule.waitUntil(20_000) {
    rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
  }

  private fun voiceNote(versionId: String, body: String): NotebookDocument {
    val part = RecordingPart("a", Asset("a".repeat(64), 10, "audio/mp4"), 300_000)
    val anchors = buildList {
      var pos = 0
      var ms = 1_000L
      for (word in body.split(' ')) {
        if (word.isNotEmpty()) add(TextAnchor(pos, pos + word.length, AudioAnchor("a", ms, ms + 500)))
        pos += word.length + 1
        ms += 1_000L
      }
    }
    val version = RecordingVersion(versionId, body, "m", anchors)
    val rec = Recording("r", title = "Ottica", parts = listOf(part), versions = listOf(version), currentVersion = versionId)
    return NotebookDocument(info = NoteInfo(id = "voice-note"), pages = listOf(NotePage()), recordings = listOf(rec))
  }

  @Test fun heardFindDebouncesBuildsMomentsOncePerVersionAndGuardsStaleListen() {
    var note by mutableStateOf(voiceNote("v1", "rifrazione della luce e ottica geometrica"))
    val session = NotebookSession(note) { doc, _ -> doc }
    val reader = NotebookPdfReader(note.info.id, NotebookMedia(app, NotebookStore(folder.newFolder())))
    val searchCalls = AtomicInteger(0)
    val momentBuilds = AtomicInteger(0)
    val blockOttica = AtomicBoolean(false)
    val otticaStarted = CountDownLatch(1)
    val releaseOttica = CountDownLatch(1)
    val listened = mutableListOf<AudioAnchor>()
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
                initialHeard = true,
                listen = { listened += it },
                findHeard = { doc, term, lookup, check ->
                  searchCalls.incrementAndGet()
                  if (term == "ottica" && blockOttica.get()) {
                    otticaStarted.countDown()
                    assertTrue(releaseOttica.await(15, TimeUnit.SECONDS))
                    check()
                  }
                  doc.findHeard(term, momentsOf = lookup, checkCancelled = check)
                },
                buildMoments = { v ->
                  momentBuilds.incrementAndGet()
                  SpokenMoments(v)
                },
              ) { fail() }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      rule.waitForIdle()
      val field = rule.onNode(hasSetTextAction())
      rule.mainClock.autoAdvance = false
      for (prefix in listOf("r", "ri", "rif", "rifr", "rifra")) {
        field.performTextReplacement(prefix)
        rule.mainClock.advanceTimeBy(50)
        rule.waitForIdle()
      }
      assertEquals("Rapid typing in HeardFind must debounce", 0, searchCalls.get())
      rule.mainClock.autoAdvance = true
      awaitText(label(R.string.qlottocs_listen_from, "00:01"))
      assertEquals(1, searchCalls.get())
      assertEquals(1, momentBuilds.get())

      // Search a second word: previous result stays visible, listen is disabled while in-flight, and moments are reused.
      blockOttica.set(true)
      field.performTextReplacement("ottica")
      rule.waitUntil(15_000) { otticaStarted.count == 0L }
      awaitText(working)
      rule.onNodeWithTag("qfind:listen").assertIsNotEnabled()
      rule.onNodeWithTag("qfind:listen").performScrollTo().performClick()
      rule.waitForIdle()
      assertTrue("Stale heard hit must not trigger listen", listened.isEmpty())

      releaseOttica.countDown()
      awaitText(label(R.string.qlottocs_listen_from, "00:05"))
      assertEquals(2, searchCalls.get())
      assertEquals("SpokenMoments must be built only once per transcript version", 1, momentBuilds.get())
      rule.onNodeWithTag("qfind:listen").assertIsEnabled().performScrollTo().performClick()
      rule.runOnIdle { assertEquals(listOf(AudioAnchor("a", 5_000, 5_500)), listened) }

      // Empty query clears immediately without waiting for debounce.
      rule.mainClock.autoAdvance = false
      field.performTextReplacement("")
      rule.mainClock.advanceTimeByFrame()
      rule.waitForIdle()
      rule.onNodeWithText(label(R.string.qlottocs_find_hint)).assertExists()
      rule.onNodeWithTag("qfind:listen").assertDoesNotExist()

      // A new transcript version triggers a fresh SpokenMoments build.
      rule.mainClock.autoAdvance = true
      rule.runOnIdle { note = voiceNote("v2", "prisma ottico nuovo") }
      field.performTextReplacement("prisma")
      awaitText(label(R.string.qlottocs_listen_from, "00:01"))
      assertEquals(2, momentBuilds.get())
    } finally {
      releaseOttica.countDown()
      rule.mainClock.autoAdvance = true
      runBlocking { reader.dispose(); session.flush(); session.finishIfSaved(session.state.value.document.revision) }
    }
  }

  /** D54 · Emptied while a long lesson was still being read: it does not come back in after. */
  @Test fun whatIsEmptiedStaysEmpty() {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    val builds = AtomicInteger(0)
    val cache = SpokenMomentCache { version ->
      if (builds.incrementAndGet() == 1) { started.countDown(); release.await(15, TimeUnit.SECONDS) }
      SpokenMoments(version)
    }
    val version = voiceNote("v1", "rifrazione della luce").recordings.single().versions.single()
    val late = kotlin.concurrent.thread { cache.of(version) }
    assertTrue(started.await(15, TimeUnit.SECONDS))
    cache.clear()
    release.countDown()
    late.join()
    cache.of(version)
    assertEquals("it was not kept", 2, builds.get())
    cache.of(version)
    assertEquals(2, builds.get())
  }

  @Test fun transcriptEditPanelDebouncesPreparesOnceGuardsStaleAndCancelsMidSearch() {
    val body = "prima riga con caffè\nCittà di Roma antica\nCittà di Fano nuova\nultima riga"
    val version = RecordingVersion("v1", body, "test")
    val prepareCalls = AtomicInteger(0)
    val filterCalls = AtomicInteger(0)
    val blockFano = AtomicBoolean(false)
    val fanoStarted = CountDownLatch(1)
    val releaseFano = CountDownLatch(1)
    val cancelledFano = AtomicInteger(0)
    val cancelledFanoDone = CountDownLatch(1)
    val working = label(R.string.qn_working)
    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              FluidGlassModalPortal(visible = true, onDismissRequest = {}, presentation = FluidGlassModalPresentation.Sheet) {
                TranscriptEditPanel(
                  version = version,
                  busy = false,
                  back = {},
                  replace = { _, _, _ -> },
                  rename = { _, _, _ -> },
                  preparePassages = { text, check ->
                    prepareCalls.incrementAndGet()
                    TranscriptPassages.build(text, check)
                  },
                  filterPassages = { index, term, check ->
                    filterCalls.incrementAndGet()
                    if (term == "fano" && blockFano.get()) {
                      fanoStarted.countDown()
                      releaseFano.await(15, TimeUnit.SECONDS)
                      try { check() } catch (c: CancellationException) {
                        cancelledFano.incrementAndGet()
                        cancelledFanoDone.countDown()
                        throw c
                      }
                    }
                    index.filter(term, check)
                  },
                )
              }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      awaitText("prima riga con caffè")
      assertEquals(1, prepareCalls.get())
      assertEquals(0, filterCalls.get())

      // Type "roma" rapidly: debounced to 1 filter call, still 1 preparation, no "In corso…" flash.
      rule.mainClock.autoAdvance = false
      val searchField = rule.onNode(hasSetTextAction())
      for (prefix in listOf("r", "ro", "rom", "roma")) {
        searchField.performTextReplacement(prefix)
        rule.mainClock.advanceTimeBy(50)
        rule.waitForIdle()
        rule.onNodeWithText(working).assertDoesNotExist()
      }
      assertEquals("Rapid typing in TranscriptEditPanel must debounce", 0, filterCalls.get())
      rule.mainClock.autoAdvance = true
      awaitText("Città di Roma antica")
      assertEquals(1, filterCalls.get())
      assertEquals("Passages and character boundaries must be prepared once per version", 1, prepareCalls.get())

      // Block "fano" in-flight: stale "Città di Roma antica" stays visible without flicker and cannot open draft.
      blockFano.set(true)
      searchField.performTextReplacement("fano")
      rule.waitUntil(15_000) { fanoStarted.count == 0L }
      awaitText(working)
      rule.onNodeWithText("Città di Roma antica").assertExists().performClick()
      rule.waitForIdle()
      rule.onNodeWithText(label(R.string.qn_transcript_save)).assertDoesNotExist()

      // Change query mid-search to cancel "fano" and run "ultima".
      searchField.performTextReplacement("ultima")
      rule.waitForIdle()
      releaseFano.countDown()
      awaitText("ultima riga")
      assertTrue(cancelledFanoDone.await(15, TimeUnit.SECONDS))
      assertEquals(1, cancelledFano.get())
      assertEquals("Preparation must remain 1 across all queries on the same version", 1, prepareCalls.get())

      // Clearing query back to empty restores all passages immediately without flashing empty or working.
      rule.mainClock.autoAdvance = false
      searchField.performTextReplacement("")
      rule.mainClock.advanceTimeByFrame()
      rule.waitForIdle()
      rule.onNodeWithText(working).assertDoesNotExist()
      rule.onNodeWithText(label(R.string.qn_transcript_empty)).assertDoesNotExist()
      rule.onNodeWithText("prima riga con caffè").assertExists()
    } finally {
      releaseFano.countDown()
      rule.mainClock.autoAdvance = true
    }
  }
}
