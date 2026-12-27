package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.*
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.playback.*
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto DN · Listen, follow, resume, and copy with timestamp. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// Without shaders (API 32) the glass sheet can be captured cleanly into screenshots.
@Config(sdk = [32], application = Application::class, qualifiers = "it-w360dp-h720dp-mdpi")
class LottoDNListeningTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val readingPrefs = app.getSharedPreferences("quaderno.reading", Context.MODE_PRIVATE)
  private val listeningPrefs = app.getSharedPreferences("quaderno.listening", Context.MODE_PRIVATE)
  private val sound by lazy { File(app.cacheDir, "dn-voce.m4a").apply { writeText("voce-dn") } }
  private val asset by lazy { Asset(NotebookArchive.sha256(sound), sound.length(), "audio/mp4") }

  @Before fun setup() {
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    clean()
  }

  @After fun clean() {
    directory.deleteRecursively()
    readingPrefs.edit().clear().commit()
    listeningPrefs.edit().clear().commit()
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
  }

  private fun shot(name: String) {
    val folder = System.getenv("QUADERNO_SHOTS") ?: return
    rule.runOnUiThread {
      val view = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView
      val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
      view.draw(Canvas(picture))
      File(folder).apply { mkdirs() }.resolve("$name.png").outputStream().use {
        picture.compress(Bitmap.CompressFormat.PNG, 100, it)
      }
    }
  }

  private fun mockPlayer(flow: MutableStateFlow<Playback>): NotebookPlayer = mockk(relaxed = true) {
    every { state } returns flow
  }

  private val transcriptObserver = TranscriptObserver()

  private fun activeRangeOf(text: String): IntRange? = transcriptObserver.activeRanges[text]

  private fun textLayoutOf(text: String): TextLayoutResult {
    val out = mutableListOf<TextLayoutResult>()
    rule.onNodeWithText(text, useUnmergedTree = true)
      .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(out) }
    return out.single()
  }

  private fun assertOffsetVisible(text: String, offset: Int) {
    val layout = textLayoutOf(text)
    val node = rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
    val box = layout.getBoundingBox(offset).translate(node.positionInRoot)
    val clip = node.boundsInRoot
    assertTrue("offset $offset box $box outside clip $clip", box.top >= clip.top - 2f && box.bottom <= clip.bottom + 2f)
  }

  private fun assertHeightAtLeast48dp(matcher: SemanticsNodeInteraction) {
    val node = matcher.fetchSemanticsNode()
    val heightDp = node.boundsInRoot.height / node.layoutInfo.density.density
    assertTrue("touch target height $heightDp dp < 48 dp", heightDp >= 47.5f)
  }

  private fun assertNotEllipsized(label: String) {
    val out = mutableListOf<TextLayoutResult>()
    rule.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
      .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(out) }
    val layout = out.single()
    for (line in 0 until layout.lineCount) {
      assertFalse("$label ellipsized on line $line", layout.isLineEllipsized(line))
    }
    assertEquals(label.length, layout.getLineEnd(layout.lineCount - 1))
  }

  @Test fun liveTranscriptFollowsWordsPhrasesAndSectionsWithoutClosingOrRecomposingOnTicks() {
    val lines = List(55) { i -> "Riga $i della lezione di ottica" }
    val pageTwo = "Seconda sezione finale della lezione"
    val part = RecordingPart("p1", asset, 120_000)
    // Phrase-only on line 0, 62 word-level anchors + target word on section 1, phrase-only on section 2.
    val line0End = lines[0].length
    val extraFiller = "parola ".repeat(62)
    val denseText = lines.take(45).joinToString("\n") + "\n" + extraFiller + "bersaglio\n" + pageTwo
    val denseAnchors = buildList {
      add(TextAnchor(0, line0End, AudioAnchor(part.id, 1_000, 4_000)))
      val base = denseText.indexOf(extraFiller)
      for (i in 0 until 62) {
        val s = base + i * 7
        add(TextAnchor(s, s + 6, AudioAnchor(part.id, 5_000L + i * 200L, 5_000L + (i + 1) * 200L)))
      }
      val targetStart = denseText.indexOf("bersaglio")
      add(TextAnchor(targetStart, targetStart + 9, AudioAnchor(part.id, 30_000, 32_000)))
      val p2Start = denseText.indexOf(pageTwo)
      add(TextAnchor(p2Start, p2Start + pageTwo.length, AudioAnchor(part.id, 50_000, 55_000)))
    }
    val version = RecordingVersion("v1", denseText, "Locale", denseAnchors)
    val rec = Recording("r1", "Ottica", listOf(part), listOf(version), version.id)
    val note = NotebookDocument(NoteInfo("n1", "Appunti"), recordings = listOf(rec))
    val session = NotebookSession(note) { d, _ -> d }
    val playback = MutableStateFlow(Playback())
    val player = mockPlayer(playback)
    val played = mutableListOf<AudioAnchor>()
    var dismissed = 0

    rule.setContent {
      val state by session.state.collectAsState()
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalTranscriptObserver provides transcriptObserver,
        ) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(
              note = state.document,
              session = session,
              player = player,
              visible = true,
              onDismiss = { dismissed++ },
              onRecord = {},
              play = {},
              onTranscribe = null,
              playLinked = { played.add(it) },
            )
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(lines[0], substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()

    // Tap a word: starts playback WITHOUT dismissing the transcript.
    val firstSectionNode = rule.onNodeWithText(lines[0], substring = true, useUnmergedTree = true)
    val firstSectionText = firstSectionNode.fetchSemanticsNode().config[SemanticsProperties.Text].single().text
    val layout0 = textLayoutOf(firstSectionText)
    // Bring the top of the transcript into view so the first line is inside the sheet viewport.
    rule.onNodeWithText("Seleziona testo").performScrollTo()
    rule.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.45f) }
    rule.waitForIdle()
    assertOffsetVisible(firstSectionText, 2)
    firstSectionNode.performTouchInput { click(layout0.getBoundingBox(2).center) }
    rule.waitUntil(5_000) { played.isNotEmpty() }
    assertEquals(0, dismissed)
    assertEquals(AudioAnchor(part.id, 1_000, 4_000), played.single())

    // Start playing on phrase 0, then tick many times inside the phrase and across words in section 1.
    playback.value = Playback(part.id, 1_500, 120_000, playing = true, wanted = true, trimEndMs = 120_000, noteId = note.info.id)
    rule.waitForIdle()
    assertEquals(0 until line0End, activeRangeOf(firstSectionText))
    val compositionsBeforeTicks = transcriptObserver.sectionCompositions
    assertTrue("the counter is where the words are", compositionsBeforeTicks > 0)
    val layoutBeforeTicks = textLayoutOf(firstSectionText)

    // 15 player ticks across the same phrase AND across multiple words in section 1: zero recompositions or remeasures.
    for (tick in 1..10) {
      playback.value = playback.value.copy(positionMs = 1_500L + tick * 150L)
      rule.waitForIdle()
    }
    for (wordIdx in 0..4) {
      playback.value = playback.value.copy(positionMs = 5_100L + wordIdx * 200L)
      rule.waitForIdle()
    }
    assertEquals("the words must not recompose on playback ticks", compositionsBeforeTicks, transcriptObserver.sectionCompositions)
    assertSame("transcript paragraph must not be re-laid-out on playback ticks", layoutBeforeTicks.multiParagraph, textLayoutOf(firstSectionText).multiParagraph)

    // Move to the last word of section 1 ("bersaglio" is at link 64, well below the initial viewport) -> auto-scrolls into view!
    val targetLocal = firstSectionText.indexOf("bersaglio")
    assertTrue("target word in section 1", targetLocal >= 0)
    playback.value = playback.value.copy(positionMs = 31_000)
    rule.waitForIdle()
    assertEquals(targetLocal until targetLocal + 9, activeRangeOf(firstSectionText))
    assertOffsetVisible(firstSectionText, targetLocal)

    // Move to phrase in section 2 -> auto-switches to section 2 of 2 and highlights it!
    playback.value = playback.value.copy(positionMs = 52_000)
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(pageTwo, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()
    assertEquals(0 until pageTwo.length, activeRangeOf(pageTwo))
    assertOffsetVisible(pageTwo, 0)
  }

  @Test fun manualScrollPausesFollowingAndFollowVoiceReturnsToActiveWord() {
    val lines = List(70) { i -> "Frase numero $i della lezione registrata" }
    val text = lines.joinToString("\n")
    val part = RecordingPart("p1", asset, 120_000)
    val anchors = lines.indices.map { i ->
      val start = text.indexOf(lines[i])
      TextAnchor(start, start + lines[i].length, AudioAnchor(part.id, i * 1_000L + 100L, i * 1_000L + 900L))
    }
    val version = RecordingVersion("v1", text, "Locale", anchors)
    val rec = Recording("r1", "Fisica", listOf(part), listOf(version), version.id)
    val note = NotebookDocument(NoteInfo("n1", "Fisica"), recordings = listOf(rec))
    val session = NotebookSession(note) { d, _ -> d }
    val playback = MutableStateFlow(Playback(part.id, 55_500, 120_000, playing = true, wanted = true, trimEndMs = 120_000, noteId = note.info.id))
    val player = mockPlayer(playback)

    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalTranscriptObserver provides transcriptObserver,
        ) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {}, play = {}, onTranscribe = null)
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(lines[0], substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()
    // Should auto-scroll to line 55.
    val sectionText = rule.onNodeWithText(lines[0], substring = true, useUnmergedTree = true)
      .fetchSemanticsNode().config[SemanticsProperties.Text].single().text
    val line55 = sectionText.indexOf(lines[55])
    assertOffsetVisible(sectionText, line55)
    rule.onNodeWithTag("qvoice:follow-voice").assertDoesNotExist()

    // User manually scrolls back to the top ("Frase numero 0") -> stops following and shows «Segui la voce».
    rule.onNodeWithText(app.getString(R.string.qn_transcript_hear)).performScrollTo()
    rule.waitForIdle()
    val followButton = rule.onNodeWithTag("qvoice:follow-voice")
    followButton.assertIsDisplayed()
    rule.onNodeWithText(app.getString(R.string.qlottodn_follow_voice)).assertIsDisplayed()
    assertHeightAtLeast48dp(followButton)
    shot("dn-follow-voice")

    // Advancing playback while paused must NOT yank the viewport back down.
    val topBefore = rule.onNodeWithText(app.getString(R.string.qn_transcript_hear)).fetchSemanticsNode().boundsInRoot.top
    playback.value = playback.value.copy(positionMs = 58_500)
    rule.waitForIdle()
    val topAfter = rule.onNodeWithText(app.getString(R.string.qn_transcript_hear)).fetchSemanticsNode().boundsInRoot.top
    assertEquals("manual scroll must not be overridden", topBefore, topAfter, 2f)
    followButton.assertIsDisplayed()

    // Tapping «Segui la voce» returns to line 58 and hides the button.
    followButton.performClick()
    rule.waitForIdle()
    val line58 = sectionText.indexOf(lines[58])
    assertOffsetVisible(sectionText, line58)
    rule.onNodeWithTag("qvoice:follow-voice").assertDoesNotExist()
    shot("dn-active-highlight")
  }

  @Test fun selectionModeKeepsSelectingAndCopiesWithMinute() {
    // Part 1: 600s trimmed by 60s -> 540s (9:00); Part 2: 600s trimmed by 30s, anchor at 362s -> 332s (5:32); total = 14:32!
    val p1 = RecordingPart("p1", asset, 600_000, trimStartMs = 60_000)
    val p2 = RecordingPart("p2", asset, 600_000, trimStartMs = 30_000)
    val text = "Equazione di Maxwell nel vuoto."
    val version = RecordingVersion("v1", text, "Locale", listOf(
      TextAnchor(0, 9, AudioAnchor(p2.id, 362_000, 365_000)),
      TextAnchor(13, 20, AudioAnchor(p2.id, 366_000, 369_000)),
    ))
    val otherVersion = RecordingVersion("v2", "Altro testo", "Locale")
    val rec = Recording("r1", "Elettromagnetismo", listOf(p1, p2), listOf(version, otherVersion), version.id)
    val note = NotebookDocument(NoteInfo("n1", "Fisica", locked = true), recordings = listOf(rec))
    val session = NotebookSession(note) { d, _ -> d }
    val playback = MutableStateFlow(Playback(p2.id, 363_000, 600_000, playing = true, wanted = true, trimStartMs = 30_000, trimEndMs = 600_000, noteId = note.info.id))
    val player = mockPlayer(playback)
    val played = mutableListOf<AudioAnchor>()

    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalTranscriptObserver provides transcriptObserver,
        ) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {},
              play = {}, onTranscribe = null, playLinked = { played.add(it) })
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) { rule.onAllNodesWithText("Seleziona testo").fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText("Seleziona testo").performScrollTo().performClick()
    rule.waitForIdle()

    // In selection mode: tapping text does not trigger playback.
    rule.onNodeWithText(text, useUnmergedTree = true).performTouchInput { click(center) }
    rule.waitForIdle()
    assertTrue("selection mode must not start playback on tap", played.isEmpty())

    // Copy with timestamp produces `[14:32] Equazione di Maxwell nel vuoto.` with sensitive flag.
    val copyTimed = rule.onNodeWithTag("qvoice:copy-timed").performScrollTo()
    assertHeightAtLeast48dp(copyTimed)
    copyTimed.performClick()
    rule.waitForIdle()
    val clipboard = app.getSystemService(ClipboardManager::class.java)
    val clip = requireNotNull(clipboard.primaryClip)
    assertEquals("[14:32] $text", clip.getItemAt(0).text.toString())
    assertTrue("D54 sensitive extra", clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
    rule.onNodeWithText(app.getString(R.string.qlottodn_copied_with_time)).assertExists()

    // If the version changed underneath before the tap, copying refuses cleanly without overwriting the clipboard.
    rule.runOnIdle { session.selectTranscript(rec.id, otherVersion.id) }
    rule.waitForIdle()
    copyTimed.performClick()
    rule.waitForIdle()
    rule.onNodeWithText(app.getString(R.string.qn_clipboard_failed)).assertExists()
    NoteTextClipboard.revoke(app, note.info.id)
  }

  @Test fun twoRecordingsPauseEndCorrectionAndOtherVersionAllBehaveCleanly() {
    val p1 = RecordingPart("p1", asset, 30_000)
    val p2 = RecordingPart("p2", asset, 30_000)
    val v1Old = RecordingVersion("v1-old", "Versione precedente", "Vecchio", listOf(
      TextAnchor(0, 8, AudioAnchor(p1.id, 1_000, 3_000)),
    ))
    val v1 = RecordingVersion("v1", "Alfa beta gamma", "Locale", listOf(
      TextAnchor(0, 4, AudioAnchor(p1.id, 1_000, 3_000)),
      TextAnchor(5, 9, AudioAnchor(p1.id, 3_000, 5_000)),
      TextAnchor(10, 15, AudioAnchor(p1.id, 9_000, 11_000)),
    ))
    val v2 = RecordingVersion("v2", "Delta epsilon", "Locale", listOf(
      TextAnchor(0, 5, AudioAnchor(p2.id, 1_000, 3_000)),
    ))
    val rec1 = Recording("r1", "Prima", listOf(p1), listOf(v1Old, v1), v1.id)
    val rec2 = Recording("r2", "Seconda", listOf(p2), listOf(v2), v2.id)
    val note = NotebookDocument(NoteInfo("n1", "Lezioni"), recordings = listOf(rec1, rec2))
    val session = NotebookSession(note) { d, _ -> d.copy(revision = d.revision + 1) }
    val playback = MutableStateFlow(Playback(p2.id, 1_500, 30_000, playing = true, wanted = true, trimEndMs = 30_000, noteId = note.info.id))
    val player = mockPlayer(playback)
    val edits = VoiceEditing().apply { visible = true }

    rule.setContent {
      val state by session.state.collectAsState()
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalTranscriptObserver provides transcriptObserver,
        ) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(state.document, session, player, visible = true, onDismiss = {}, onRecord = {},
              play = {}, onTranscribe = null, correction = edits)
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    // Open transcript of Recording 1 while Recording 2 is playing -> NO highlight on Recording 1!
    rule.onAllNodesWithText("Trascrizione").onFirst().performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText("Alfa beta gamma", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()
    assertNull("other recording playing must not highlight rec1", activeRangeOf("Alfa beta gamma"))

    // Switch playback to Recording 1 -> highlights "Alfa".
    playback.value = Playback(p1.id, 1_500, 30_000, playing = true, wanted = true, trimEndMs = 30_000, noteId = note.info.id)
    rule.waitForIdle()
    assertEquals(0..3, activeRangeOf("Alfa beta gamma"))

    // Pause in the middle -> keeps highlight on "Alfa".
    playback.value = playback.value.copy(playing = false, wanted = false)
    rule.waitForIdle()
    assertEquals("pause keeps current word highlighted", 0..3, activeRangeOf("Alfa beta gamma"))

    // Silence gap > 1s between "beta" (ends 5_000) and "gamma" (starts 9_000) -> clears highlight, then resumes on "gamma".
    playback.value = playback.value.copy(playing = true, wanted = true, positionMs = 7_000)
    rule.waitForIdle()
    assertNull("long silence clears highlight", activeRangeOf("Alfa beta gamma"))
    playback.value = playback.value.copy(positionMs = 9_500)
    rule.waitForIdle()
    assertEquals(10..14, activeRangeOf("Alfa beta gamma"))

    // Correct the transcript while listening -> new version rebuilds and continues highlighting "gamma".
    assertTrue(runBlocking { session.correctWords(rec1.id, v1, 0, 4, "Alpha") })
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText("Alpha beta gamma", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()
    assertEquals(11..15, activeRangeOf("Alpha beta gamma"))

    // Recording finishes naturally at durationMs -> highlight clears.
    playback.value = Playback(p1.id, 30_000, 30_000, playing = false, wanted = false, trimEndMs = 30_000, noteId = note.info.id)
    rule.waitForIdle()
    assertNull("finished recording clears highlight", activeRangeOf("Alpha beta gamma"))

    // Open VoiceDetails and inspect the older (non-current) version while playing -> no highlight on non-current version.
    playback.value = Playback(p1.id, 1_500, 30_000, playing = true, wanted = true, trimEndMs = 30_000, noteId = note.info.id)
    rule.runOnIdle { edits.recordingId = rec1.id }
    rule.waitForIdle()
    rule.onNodeWithText("Vecchio").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText("Versione precedente", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()
    assertNull("non-current version must not highlight", activeRangeOf("Versione precedente"))
  }

  @Test fun doubleFontScaleKeepsFollowVoiceAndTimedCopyUsableAndCapturesShots() {
    val lines = List(45) { i -> "Passo $i del discorso di storia" }
    val text = lines.joinToString("\n")
    val part = RecordingPart("p1", asset, 120_000)
    val anchors = lines.indices.map { i ->
      val s = text.indexOf(lines[i])
      TextAnchor(s, s + lines[i].length, AudioAnchor(part.id, i * 1_000L + 1_000L, i * 1_000L + 1_800L))
    }
    val version = RecordingVersion("v1", text, "Locale", anchors)
    val rec = Recording("r1", "Storia", listOf(part), listOf(version), version.id)
    val note = NotebookDocument(NoteInfo("n1", "Storia"), recordings = listOf(rec))
    val session = NotebookSession(note) { d, _ -> d }
    val playback = MutableStateFlow(Playback(part.id, 36_400, 120_000, playing = true, wanted = true, trimEndMs = 120_000, noteId = note.info.id))
    val player = mockPlayer(playback)

    rule.setContent {
      CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalTranscriptObserver provides transcriptObserver,
        ) {
            Box(Modifier.fillMaxSize()) {
              VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {}, play = {}, onTranscribe = null)
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
    }
    rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(lines[0], substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()

    // Scroll manually up to trigger «Segui la voce» at 200% font scale.
    rule.onNodeWithText(app.getString(R.string.qn_transcript_hear)).performScrollTo()
    rule.waitForIdle()
    val follow = rule.onNodeWithTag("qvoice:follow-voice")
    follow.assertIsDisplayed()
    assertHeightAtLeast48dp(follow)
    assertNotEllipsized(app.getString(R.string.qlottodn_follow_voice))
    shot("dn-live-200")

    // Enter selection mode at 200% font scale and verify «Copia con il minuto» fits cleanly.
    rule.onNodeWithText("Seleziona testo").performScrollTo().performClick()
    rule.waitForIdle()
    val timed = rule.onNodeWithTag("qvoice:copy-timed").performScrollTo()
    timed.assertIsDisplayed()
    assertHeightAtLeast48dp(timed)
    assertNotEllipsized(app.getString(R.string.qlottodn_copy_with_time))
    shot("dn-copy-timed-200")
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun folderShowsResumeOnlyForLessonInsideThatFolderAndRespectsD54() {
    val store = NotebookStore(directory)
    val files = mapOf(asset.sha256 to sound)
    fun voiceNote(id: String, title: String, folderId: String, locked: Boolean = false) =
      NotebookDocument(
        NoteInfo(id, title, folderId = folderId, locked = locked),
        pages = listOf(NotePage(text = PageText("Appunti $title"))),
        recordings = listOf(Recording("r-$id", title, listOf(RecordingPart("p-$id", asset, 900_000)))),
      )

    val a = store.save(voiceNote("a", "Lezione Fisica", "fis"), files)
    val sub = store.save(voiceNote("sub", "Esercizi Ottica", "ott"), files)
    store.save(voiceNote("b", "Lezione Storia", "sto"), files)
    val secret = store.save(voiceNote("sec", "Nota Privata", "fis", locked = true), files)

    runBlocking {
      app.libraryPreferences.updateData {
        LibraryPreferences()
          .put("fis", LibraryFolder("Fisica"))
          .put("ott", LibraryFolder("Ottica", parentId = "fis"))
          .put("sto", LibraryFolder("Storia"))
          .visit("fis")
      }
    }
    var clock = System.currentTimeMillis() - 60_000L
    val places = ListeningPlaces(readingPrefs) { clock }
    places.follow(a, Playback("p-a", 660_000, 900_000, playing = true, wanted = true, trimEndMs = 900_000))
    clock += 1_000L
    places.follow(sub, Playback("p-sub", 300_000, 900_000, playing = true, wanted = true, trimEndMs = 900_000))
    clock += 1_000L
    places.follow(secret, Playback("p-sec", 420_000, 900_000, playing = true, wanted = true, trimEndMs = 900_000))
    places.flush()

    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.waitForIdle()

    // Inside "Fisica": offers ONLY "Lezione Fisica" (11:00), NOT subfolder's "Esercizi Ottica" (05:00) and NOT locked "Nota Privata".
    rule.onNodeWithTag("qlib:resume").assertExists()
    rule.onNodeWithText(app.getString(R.string.qlottocw_resume_listening, "11:00")).assertExists()
    rule.onNodeWithText(app.getString(R.string.qlottocw_resume_listening, "05:00")).assertDoesNotExist()
    rule.onNodeWithText(app.getString(R.string.qlottocw_resume_listening, "07:00")).assertDoesNotExist()

    // Open "Storia" (empty of left-off lessons): NO resume row from another folder!
    rule.onAllNodesWithText("Storia").onFirst().performClick()
    rule.waitUntil(10_000L) {
      ShadowLooper.idleMainLooper()
      rule.onAllNodesWithText("Lezione Storia").fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()
    rule.onNodeWithTag("qlib:resume").assertDoesNotExist()

    // Open "Ottica" (subfolder): offers "Esercizi Ottica" (05:00).
    rule.onAllNodesWithText("Ottica").onFirst().performClick()
    rule.waitUntil(10_000L) {
      ShadowLooper.idleMainLooper()
      rule.onAllNodesWithText("Esercizi Ottica").fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()
    rule.onNodeWithTag("qlib:resume").assertExists()
    rule.onNodeWithText(app.getString(R.string.qlottocw_resume_listening, "05:00")).assertExists()
  }

  @Test fun resumeAfterThirtySecondsRewindsInLibraryAndVoicePanelWithinLeadAndTrim() {
    val store = NotebookStore(directory)
    val files = mapOf(asset.sha256 to sound)
    val p1 = RecordingPart("p1", asset, 200_000)
    val p2 = RecordingPart("p2", asset, 200_000, trimStartMs = 30_000, trimEndMs = 150_000)
    val rec = Recording("r1", "Analisi", listOf(p1, p2))
    val note = store.save(
      NotebookDocument(NoteInfo("n1", "Analisi"), pages = listOf(NotePage(text = PageText("Appunti"))), recordings = listOf(rec)),
      files,
    )

    // 1) VoicePanel «Riprendi da…» after 45s pause with lead = 5 -> backs up 3s (capped at 3s).
    val lead = ListeningLead(app)
    lead.seconds = 5
    val oldTime = System.currentTimeMillis() - 45_000L
    val oldPlace = ListeningPlace(note.info.id, rec.id, p1.id, positionMs = 60_000, heardMs = 60_000, at = oldTime)
    val played = mutableListOf<AudioAnchor>()
    val session = NotebookSession(note) { d, _ -> d }
    val player = mockPlayer(MutableStateFlow(Playback()))
    var placeState by mutableStateOf(oldPlace)

    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalTranscriptObserver provides transcriptObserver,
        ) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(
              note = note, session = session, player = player, visible = true,
              onDismiss = {}, onRecord = {}, play = { played.add(it) }, onTranscribe = null,
              leftAt = { placeState },
            )
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithTag("qvoice:resume").performScrollTo().performClick()
    rule.waitForIdle()
    assertEquals(57_000L, played.last().startMs)

    // 2) With lead = 0 -> zero rewind.
    lead.seconds = 0
    rule.onNodeWithTag("qvoice:resume").performScrollTo().performClick()
    rule.waitForIdle()
    assertEquals(60_000L, played.last().startMs)

    // 3) Near trim start on p2 (position 31_200, trimStart 30_000, lead 5) -> clamped to trimStart 30_000!
    lead.seconds = 5
    placeState = ListeningPlace(note.info.id, rec.id, p2.id, positionMs = 31_200, heardMs = 201_200, at = oldTime)
    rule.waitForIdle()
    rule.onNodeWithTag("qvoice:resume").performScrollTo().performClick()
    rule.waitForIdle()
    assertEquals(30_000L, played.last().startMs)

    // 4) Library QuadernoViewModel.resumeListening after 45s pause with lead = 2 -> starts at 58_000.
    lead.seconds = 2
    ListeningPlaces(readingPrefs) { oldTime }.follow(note, Playback(p1.id, 60_000, 200_000, playing = true, wanted = true, trimEndMs = 200_000))
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.waitUntil(30_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.runOnUiThread { model.resumeListening(model.listeningPlaces.newest().single()) }
    rule.waitUntil(30_000L) { ShadowLooper.idleMainLooper(); !model.busy && model.player.state.value.partId == p1.id }
    assertEquals(58_000L, model.player.state.value.positionMs)
    rule.runOnUiThread { model.player.stop() }
  }

  @Test @Config(qualifiers = "it-w1220dp-h780dp-land-mdpi")
  fun followOnSheetPersistsAcrossNotesAndRestartWhileManualPanOnlyPauses() {
    val store = NotebookStore(temp.newFolder())
    val audio = temp.newFile("a").apply { writeText("audio") }
    val audioAsset = Asset(NotebookArchive.sha256(audio), audio.length(), "audio/wav")
    val part = RecordingPart("a", audioAsset, 120_000)
    val rec = Recording(parts = listOf(part))
    val stroke = PenStroke(id = "s1", audio = AudioAnchor("a", 5_000, 6_000), points = InkPoints.Builder().apply {
      add(200f, 200f, 0); add(220f, 200f, 50)
    }.build())
    val note1 = store.save(NotebookDocument(NoteInfo("n1", "Prima"), pages = listOf(NotePage(strokes = listOf(stroke))), recordings = listOf(rec)), mapOf(audioAsset.sha256 to audio))
    val note2 = store.save(NotebookDocument(NoteInfo("n2", "Seconda"), pages = listOf(NotePage(strokes = listOf(stroke))), recordings = listOf(rec)), mapOf(audioAsset.sha256 to audio))

    val clock = TestCoroutineScheduler()
    val route = object : ListeningRoute {
      override fun acquire(listener: ListeningRoute.Listener) = ListeningRoute.Turn.NOW
      override fun release() = Unit
    }
    class TestTrack : LocalTrack {
      override var positionMs = 0L
      override val durationMs = 120_000L
      override var speed = 1f
      private lateinit var events: LocalTrack.Listener
      override fun prepare(fd: FileDescriptor, listener: LocalTrack.Listener) {
        events = listener
        FileInputStream(fd).readBytes()
        listener.prepared()
      }
      override fun seek(positionMs: Long) { this.positionMs = positionMs; events.sought() }
      override fun start() = Unit
      override fun pause() = Unit
      override fun close() = Unit
    }
    val player = NotebookPlayer(store, { temp.root }, { StandardTestDispatcher(clock) }, StandardTestDispatcher(clock),
      { TestTrack() }, {}, route)
    val reading = ReadingPositions(app.getSharedPreferences("dn-reading", 0))
    val media = NotebookMedia(app, store)
    var currentSession by mutableStateOf(NotebookSession(note1) { d, _ -> d })
    val voice = VoiceEditing()

    fun findSheet(): NotebookSheet {
      fun walk(v: View): NotebookSheet? {
        if (v is NotebookSheet) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
        return null
      }
      val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single()
      return requireNotNull(walk(activity.window.decorView))
    }

    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalTranscriptObserver provides transcriptObserver,
        ) {
            key(currentSession) {
              NotebookEditor(
                session = currentSession, reading = reading, media = media, player = player, voiceEdits = voice,
                onRecord = {}, onRecover = {}, onKeepLocal = {}, onBack = {}, onPaper = {}, onEditorInput = {},
                onAddPdf = {}, onImage = {}, onIncomingPhoto = { _, _, _ -> false }, onNotice = {},
                onExport = {}, onPrint = {}, onAria = {}, ariaVisible = false, onTranscribe = null,
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }

      // Start playback on Note 1: default follow is OFF.
      rule.runOnUiThread { player.play(note1, "a", 5_000) }
      clock.runCurrent()
      rule.waitForIdle()
      val followDesc = app.getString(R.string.qn_listen_follow)
      val freeDesc = app.getString(R.string.qn_listen_free)
      rule.onNodeWithContentDescription(followDesc).assertExists().performClick()
      rule.waitForIdle()
      rule.onNodeWithContentDescription(freeDesc).assertExists()
      assertTrue("saved in ListeningLead", ListeningLead(app).followSheet)

      // Manual pan pauses follow ONLY for this playback, without forgetting the saved choice!
      rule.runOnUiThread { findSheet().listening.onPan() }
      rule.waitForIdle()
      rule.onNodeWithContentDescription(followDesc).assertExists()
      assertTrue("manual pan must keep saved preference", ListeningLead(app).followSheet)

      // Stop and switch to Note 2 (simulating another note / app restart): follow starts ON automatically!
      rule.runOnUiThread {
        player.stop()
        clock.runCurrent()
        currentSession = NotebookSession(note2) { d, _ -> d }
      }
      rule.waitForIdle()
      rule.runOnUiThread { player.play(note2, "a", 5_000) }
      clock.runCurrent()
      rule.waitForIdle()
      rule.onNodeWithContentDescription(freeDesc).assertExists()

      // Explicitly turning follow OFF clears the saved preference so the next playback stays OFF.
      rule.onNodeWithContentDescription(freeDesc).performClick()
      rule.waitForIdle()
      assertFalse(ListeningLead(app).followSheet)
      rule.runOnUiThread { player.stop(); clock.runCurrent(); player.play(note2, "a", 5_000); clock.runCurrent() }
      rule.waitForIdle()
      rule.onNodeWithContentDescription(followDesc).assertExists()
    } finally {
      player.close()
      clock.runCurrent()
    }
  }

  @Test fun playbackBarExposesOnePointSeventyFiveAndTwoPointFiveSpeeds() {
    val flow = MutableStateFlow(Playback("p1", 10_000, 60_000, playing = true, wanted = true, speed = 1.5f, trimEndMs = 60_000))
    val chosen = mutableListOf<Float>()
    val player = mockk<NotebookPlayer>(relaxed = true) {
      every { state } returns flow
      every { setSpeed(any()) } answers {
        val next = firstArg<Float>()
        chosen += next
        flow.value = flow.value.copy(speed = next)
      }
    }
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalTranscriptObserver provides transcriptObserver,
        ) {
          Box(Modifier.fillMaxSize()) {
            val status by player.state.collectAsState()
            PlaybackBar(player = player, status = status, follow = false, onFollow = {})
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithContentDescription(app.getString(R.string.qn_listen_speed, "1,5×")).performClick()
    rule.waitForIdle()
    rule.onNodeWithText("1,75×").assertExists().performClick()
    rule.waitForIdle()
    assertEquals(listOf(1.75f), chosen)
    rule.onNodeWithContentDescription(app.getString(R.string.qn_listen_speed, "1,75×")).performClick()
    rule.waitForIdle()
    rule.onNodeWithText("2,5×").assertExists().performClick()
    rule.waitForIdle()
    assertEquals(listOf(1.75f, 2.5f), chosen)
  }
}
