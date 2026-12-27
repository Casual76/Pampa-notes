package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w360dp-h720dp-mdpi")
class VoiceSearchMarkTest {
  @get:Rule val rule = createComposeRule()
  private val edits = VoiceEditing()
  private val played = mutableListOf<AudioAnchor>()
  private val part = RecordingPart("voice", Asset("a".repeat(64), 100, "audio/wav"), 18_000)
  private val first = Recording(title = "Prima", parts = listOf(part.copy(id = "intro")),
    bookmarks = List(12) { Bookmark(label = "Inizio $it", audio = AudioAnchor("intro", it * 100L)) })
  private val voice = Recording(title = "Seconda", parts = listOf(part))

  private fun show(
    recording: Recording, mark: VoiceSearchMark, reading: Boolean = false, missing: Set<String> = emptySet(),
  ): NotebookSession {
    val note = NotebookDocument(recordings = listOf(first, recording), missingMedia = missing)
    note.validate()
    val session = NotebookSession(note) { _, _ -> error("save") }
    val player = mockk<NotebookPlayer> { every { state } returns MutableStateFlow(Playback()) }
    edits.searchMark = mark
    edits.expandedTranscriptId = mark.recordingId.takeIf { mark.versionId != null }
    edits.visible = true
    rule.setContent {
      val state by session.state.collectAsState()
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            VoicePanel(state.document, session, player, visible = edits.visible, onDismiss = edits::close,
              onRecord = { fail("record") }, play = { played.add(it) }, onTranscribe = null,
              correction = edits, readingOnly = reading)
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    assertTrue(played.isEmpty())
    assertEquals(note, session.state.value.document)
    return session
  }

  private fun section(label: String) {
    rule.waitUntil(10_000) {
      rule.onAllNodesWithContentDescription("Brano precedente").fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNodeWithText(label).assertExists()
    rule.waitForIdle()
  }

  private fun layout(text: String): TextLayoutResult {
    val results = mutableListOf<TextLayoutResult>()
    rule.onNodeWithText(text, useUnmergedTree = true)
      .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
    return results.single()
  }

  private fun AnnotatedString.backgrounds() =
    spanStyles.filter { it.item.background != Color.Unspecified }.map { it.start until it.end }

  private fun checkMark(text: String, start: Int, end: Int, visible: Boolean = true): AnnotatedString {
    val result = layout(text)
    // The node can span many screens. Check the actual line against the clipped bounds.
    if (visible) {
      val node = rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
      val word = result.getBoundingBox(start).translate(node.positionInRoot)
      val clip = node.boundsInRoot
      assertTrue("word $word, clip $clip", word.top >= clip.top - 1 && word.bottom <= clip.bottom + 1)
    }
    assertEquals(listOf(start until end), result.layoutInput.text.backgrounds())
    val app = ApplicationProvider.getApplicationContext<Application>()
    val ime = requireNotNull(app.getSystemService(InputMethodManager::class.java))
    assertFalse(org.robolectric.Shadows.shadowOf(ime).isSoftInputVisible)
    assertTrue(played.isEmpty())
    return result.layoutInput.text
  }

  @Test fun section201AndItsLastLineAreVisibleWithoutTouchOrAudio() {
    val prefix = "onda\n".repeat(16_000)
    val page = "🌒\n".repeat(74) + "caffe\u0300 lunare"
    val start = page.indexOf("caffe")
    val version = RecordingVersion(text = prefix + page, model = "Locale")
    val recording = voice.copy(versions = listOf(version), currentVersion = version.id)
    show(recording, VoiceSearchMark(voice.id, version.id, null, prefix.length + start, version.text.length),
      reading = true)
    section("Parte 201 di 201")
    checkMark(page, start, page.length)
    rule.onNodeWithText("Registra lezione").assertDoesNotExist()
  }

  @Test fun identicalTimesInDifferentPartsUseTheBookmarkId() {
    val second = part.copy(id = "other")
    val one = Bookmark(label = "Prima pausa", audio = AudioAnchor(part.id, 1000))
    val two = Bookmark(label = "Altra pausa", audio = AudioAnchor(second.id, 1000))
    show(voice.copy(parts = listOf(part, second), bookmarks = listOf(one, two)),
      VoiceSearchMark(voice.id, null, two.id, 6, 11))
    checkMark(two.label, 6, 11)
    assertTrue(layout(one.label).layoutInput.text.backgrounds().isEmpty())
    rule.onNodeWithText(two.label).performClick()
    assertEquals(listOf(two.audio), played)
    assertNull(edits.searchMark)
  }

  @Test fun titleWithoutAudioDoesNotOpenEqualTranscript() {
    val version = RecordingVersion(text = voice.title, model = "Locale")
    show(voice.copy(parts = emptyList(), versions = listOf(version), currentVersion = version.id),
      VoiceSearchMark(voice.id, null, null, 2, 6))
    checkMark(voice.title, 2, 6)
    rule.runOnIdle { edits.clearSensitiveDrafts() }
    assertNull(edits.searchMark)
    assertNull(edits.expandedTranscriptId)
    assertTrue(layout(voice.title).layoutInput.text.backgrounds().isEmpty())
  }

  @Test fun missingAudioKeepsTheMatchButNoLink() {
    val page = "appunti\n".repeat(55) + "ultimo"
    val start = page.length - 6
    val version = RecordingVersion(text = page, model = "Locale",
      anchors = listOf(TextAnchor(start, page.length, AudioAnchor(part.id, 500))))
    show(voice.copy(versions = listOf(version), currentVersion = version.id),
      VoiceSearchMark(voice.id, version.id, null, start, page.length), missing = setOf(part.asset.sha256))
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(page, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    val text = checkMark(page, start, page.length)
    assertTrue(text.getLinkAnnotations(0, text.length).isEmpty())
    rule.onNodeWithText("Punti di ascolto del brano").assertDoesNotExist()
  }

  @Test fun sixtyFifthLinkStartsItsOwnSectionAndKeepsSelectionAndPlayback() {
    val prefix = "onda ".repeat(64)
    val page = "onda"
    val anchors = List(65) { TextAnchor(5 * it, 5 * it + 4, AudioAnchor(part.id, it * 100L)) }
    val version = RecordingVersion(text = prefix + page, model = "Locale", anchors = anchors)
    show(voice.copy(versions = listOf(version), currentVersion = version.id),
      VoiceSearchMark(voice.id, version.id, null, prefix.length, version.text.length))
    section("Parte 2 di 2")
    val text = checkMark(page, 0, page.length)
    val link = text.getLinkAnnotations(0, text.length).single()
    assertEquals(0, link.start)
    assertEquals(page.length, link.end)
    rule.onNodeWithText("Seleziona testo").performScrollTo().performClick()
    rule.onNodeWithText(version.text, useUnmergedTree = true).assertExists()
    rule.onNodeWithText("Torna al riascolto").performScrollTo().performClick()
    assertTrue(played.isEmpty())
    rule.onNodeWithText(page, useUnmergedTree = true).performScrollTo().performTouchInput { click(center) }
    rule.waitUntil(5_000) { played.isNotEmpty() }
    assertEquals(listOf(anchors.last().audio), played)
  }

  @Test fun phraseAcrossSectionsIsClippedWithoutPullingTheReaderBack() {
    val before = "prima\n".repeat(79) + "fine\n"
    val after = "inizio e oltre"
    val version = RecordingVersion(text = before + after, model = "Locale")
    val start = before.length - 5
    val recording = voice.copy(versions = listOf(version), currentVersion = version.id)
    val session = show(recording, VoiceSearchMark(voice.id, version.id, null, start, before.length + 6))
    section("Parte 1 di 2")
    checkMark(before, start, before.length)
    rule.onNodeWithContentDescription("Brano successivo").performScrollTo().performClick()
    section("Parte 2 di 2")
    checkMark(after, 0, 6, visible = false)
    rule.onNodeWithContentDescription("Brano precedente").performScrollTo().performClick()
    section("Parte 1 di 2")
    checkMark(before, start, before.length, visible = false)
    rule.onNodeWithContentDescription("Brano successivo").assertIsDisplayed()
    assertEquals(recording, session.state.value.document.recordings.last())
  }

  @Test fun changingVersionRetiresTheHitEvenForIdenticalText() {
    val version = RecordingVersion(text = "prima\n".repeat(80) + "fine", model = "Locale")
    val next = version.copy(id = "new")
    val recording = voice.copy(versions = listOf(version, next), currentVersion = version.id)
    val session = show(recording, VoiceSearchMark(voice.id, version.id, null, version.text.length - 4, version.text.length))
    section("Parte 2 di 2")
    checkMark("fine", 0, 4)
    rule.runOnIdle { session.selectTranscript(voice.id, next.id) }
    rule.waitForIdle()
    assertNull(edits.searchMark)
  }

  @Test fun changedLabelOfSameLengthIsNeverHighlighted() {
    val bookmark = Bookmark(label = "pausa", audio = AudioAnchor(part.id, 1000))
    val session = show(voice.copy(bookmarks = listOf(bookmark)), VoiceSearchMark(voice.id, null, bookmark.id, 0, 5))
    checkMark(bookmark.label, 0, 5)
    rule.runOnIdle { assertTrue(session.renameBookmark(voice.id, bookmark.id, "altra")) }
    assertTrue(layout("altra").layoutInput.text.backgrounds().isEmpty())
    assertNull(edits.searchMark)
    assertTrue(played.isEmpty())
  }

  @Test fun tallRecordingTitleScrollsToTheLastWordAndReleasesOnClose() {
    val title = "parte\n".repeat(60) + "finale"
    val mark = VoiceSearchMark(voice.id, null, null, title.length - 6, title.length)
    show(voice.copy(title = title), mark, reading = true, missing = setOf(part.asset.sha256))
    checkMark(title, mark.start, mark.end)
    rule.onNodeWithText(title).assertHasNoClickAction()
    rule.runOnIdle { edits.close() }
    assertNull(edits.searchMark)
    assertNull(edits.expandedTranscriptId)
    assertFalse(edits.visible)
  }

  @Test fun missingIdsAndInvalidOffsetsCannotTargetAnotherRow() {
    val old = RecordingVersion(text = "passato", model = "Locale")
    val version = old.copy(id = "now", text = "🌒e\u0300")
    val bookmark = Bookmark(label = "pausa", audio = AudioAnchor(part.id, 1000))
    val recording = voice.copy(versions = listOf(old, version), currentVersion = version.id, bookmarks = listOf(bookmark))
    val note = NotebookDocument(recordings = listOf(recording))
    listOf(
      VoiceSearchMark("gone", null, null, 0, 1),
      VoiceSearchMark(voice.id, old.id, null, 0, 1),
      VoiceSearchMark(voice.id, version.id, bookmark.id, 0, 2),
      VoiceSearchMark(voice.id, null, "gone", 0, 1),
      VoiceSearchMark(voice.id, null, null, -1, 0),
      VoiceSearchMark(voice.id, null, null, 1, 1),
      VoiceSearchMark(voice.id, null, bookmark.id, 0, 6),
      VoiceSearchMark(voice.id, version.id, null, 1, 2),
      VoiceSearchMark(voice.id, version.id, null, 2, 3),
    ).forEach { assertNull(it.textIn(note)) }
    val hit = VoiceSearchMark(voice.id, version.id, null, 2, 4)
    assertEquals(version.text, hit.textIn(note))
    assertNull(hit.textIn(note.copy(info = note.info.copy(locked = true))))
    assertNull(hit.textIn(note.copy(info = note.info.copy(trashedAt = 123))))
  }

  @Test fun secondRequestForSameWordScrollsAgainOnlyOnExplicitRequest() {
    val initial = VoiceSearchMark(voice.id, null, null, 0, 4)
    show(voice, initial)
    checkMark(voice.title, 0, 4)
    rule.onNodeWithText(first.title).performScrollTo()
    rule.onNodeWithText(voice.title).assertIsNotDisplayed()
    rule.runOnIdle { edits.searchMark = VoiceSearchMark(voice.id, null, null, 0, 4) }
    checkMark(voice.title, 0, 4)
  }

  @Test fun aSecondMarkInTheSameTranscriptMovesToTheNewSection() {
    val before = "prima\n".repeat(80)
    val last = "ultimo"
    val version = RecordingVersion(text = before + last, model = "Locale")
    val recording = voice.copy(versions = listOf(version), currentVersion = version.id)
    show(recording, VoiceSearchMark(voice.id, version.id, null, 0, 5))
    section("Parte 1 di 2")
    checkMark(before, 0, 5)
    repeat(2) { visit ->
      if (visit != 0) {
        rule.onNodeWithContentDescription("Brano precedente").performScrollTo().performClick()
        section("Parte 1 di 2")
      }
      rule.runOnIdle { edits.searchMark = VoiceSearchMark(voice.id, version.id, null, before.length, version.text.length) }
      rule.waitForIdle()
      section("Parte 2 di 2")
      checkMark(last, 0, last.length)
    }
  }

  @Test fun revealThroughTheEndOfAMultilineMatchIfItFits() {
    val first = "onda\n".repeat(75)
    val version = RecordingVersion(text = first + "uno\ndue\ntre", model = "Locale")
    val recording = voice.copy(versions = listOf(version), currentVersion = version.id)
    show(recording, VoiceSearchMark(voice.id, version.id, null, first.length, version.text.length))
    checkMark(version.text, first.length, version.text.length)
    val result = layout(version.text)
    val node = rule.onNodeWithText(version.text, useUnmergedTree = true).fetchSemanticsNode()
    val end = result.getBoundingBox(version.text.lastIndex).translate(node.positionInRoot)
    assertTrue(end.bottom <= node.boundsInRoot.bottom + 1)
  }

  @Test fun voiceAndIndexAgreeOnTheBoundaryAfterAJoinerInOrdinaryText() {
    val version = RecordingVersion(text = "x\u200Dcasa", model = "Locale")
    val recording = voice.copy(versions = listOf(version), currentVersion = version.id)
    val doc = NotebookDocument(recordings = listOf(recording), revision = 1)
    val expected = dev.pampa.pampanotes.core.quaderno.search.SearchText.isGraphemeBoundary(version.text, 2)
    assertEquals(expected, VoiceSearchMark(recording.id, version.id, null, 2, 6).textIn(doc) != null)
  }
}
