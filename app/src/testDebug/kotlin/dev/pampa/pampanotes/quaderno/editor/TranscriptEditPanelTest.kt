package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import dev.pampa.pampanotes.core.quaderno.model.VoiceSpan
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w360dp-h720dp-mdpi")
class TranscriptEditPanelTest {
  @get:Rule val rule = createComposeRule()

  @Test @Config(sdk = [26, 34])
  fun replacementKeepsOnlyWholeChangedCharactersInBothVersions() {
    val prefix = "🇮🇹\r\nשלום "
    val suffix = " بحث\r\nFine"
    for ((before, after) in listOf(
      "👩🏽‍💻" to "👩🏻‍💻", "👨‍👧‍👦" to "👩‍👧‍👦", "🇮🇹" to "🇮🇪",
      "a\u0301" to "a\u0308", "a" to "a\u0301", "شَ" to "شُ", "\r\n" to "\n",
      "🧑🏽‍🚀" to "🧑🏽‍🔬", "🙂‍↔️" to "🙂‍↕️", "🙂" to "", "" to "🪶", "✈️" to "✈", "è" to "é",
    )) {
      val source = prefix + before + suffix
      val change = transcriptChange(source, "🇮🇹\r\n".length, source.length - "\r\nFine".length, "שלום " + after + " بحث")
      assertEquals(TranscriptChange(prefix.length, prefix.length + before.length, after), change)
    }
  }

  @Test fun unsafeCutsBlankNoOpsAndInvalidInputHaveNoCommand() {
    val text = "a\r\ne\u0301👨‍👧‍👦z"
    val invalid = listOf(text, "", " \n ", "a\uD800", "\u0000", "a\uDC00b",
      "\u200D", "\u202Eabc", "\u0301", "x".repeat(10_000))
    for (value in invalid) {
      assertNull(transcriptChange(text, 0, text.length, value))
    }
    assertNull(transcriptChange(text, 0, 2, "c"))
    assertNull(transcriptChange(text, 4, text.length, "c"))
    assertNull(transcriptChange(text, 5, 7, "👨🏻"))
    assertNull(transcriptChange("ab", 1, 2, "\u0301b"))
    assertNull(transcriptChange("a\uD800", 0, 2, "ab"))
    assertNull(transcriptChange("a\nb", 0, 1, "b\r"))
  }

  @Test fun repeatedWordsCannotInheritTheTimeOfAnArbitraryOccurrence() {
    val original = "no no"
    val change = requireNotNull(transcriptChange(original, 0, original.length, "no"))
    assertEquals(TranscriptChange(0, original.length, "no"), change)
    val raw = RecordingVersion(text = original, model = "pc", voices = listOf(
      VoiceSpan(0, 2, "p", "A"), VoiceSpan(3, 5, "p", "B")))
    val changed = dev.pampa.pampanotes.core.quaderno.voice.TranscriptCorrections.replace(
      raw, change.start, change.end, change.replacement)
    assertTrue(requireNotNull(changed).voices.isEmpty())
    assertEquals(TranscriptChange(3, 8, "no"), transcriptChange("Sì:no no!", 0, 9, "Sì:no!"))
  }

  @Test fun longParagraphsCanBeBrowsedAndSearchedAcrossAnArtificialBreak() {
    val group = "a\u0301👩🏽‍💻🇮🇹"
    val body = group.repeat(9_000)
    val chunks = transcriptPassages(body)
    assertTrue(chunks.size > 100)
    assertEquals(body, chunks.joinToString("") { body.substring(it.start, it.end) })
    for (chunk in chunks) {
      assertTrue(chunk.end - chunk.start in 1..1024)
      assertTrue(body.substring(chunk.start, chunk.end).matches(Regex("(?:a\u0301|👩🏽‍💻|🇮🇹)+")))
    }
    val start = transcriptPassages("x".repeat(2000)).first().end - 3
    val searched = "x".repeat(start) + "Importante" + body
    val result = transcriptPassages(searched, "importante").single()
    assertTrue(result.start <= start && result.end >= start + "Importante".length)
    assertTrue(result.end - result.start <= 1024)
    val huge = "a" + "\u0301".repeat(3000)
    val tail = "$huge\r\n\nDopo"
    val section = transcriptPassages(tail).single()
    assertEquals("Dopo", tail.substring(section.start, section.end))
  }

  @Test @Config(sdk = [26, 34])
  fun everyPossibleWrapInsideAnEmojiKeepsItTogetherAndEditable() {
    for (emoji in listOf("🧑🏽‍🚀", "🇮🇹", "🙂‍↔️", "👨‍👧‍👦")) {
      for (cut in 1 until emoji.length) {
        val left = "x".repeat(768 - cut)
        val text = left + emoji + "dopo"
        val passages = transcriptPassages(text)
        assertEquals(2, passages.size)
        assertEquals(left.length, passages.first().end)
        val next = passages.last()
        assertEquals(left.length, next.start)
        assertEquals(TranscriptChange(left.length, left.length + emoji.length, "A"), next.change(text, "Adopo"))
      }
    }
  }

  private lateinit var systemBack: OnBackPressedDispatcher
  private lateinit var savedState: SaveableStateRegistry
  private var busy by mutableStateOf(false)
  private var closeRequest by mutableIntStateOf(0)
  private var refused by mutableStateOf(false)
  private var exits = 0
  private val edits = mutableListOf<TranscriptChange>()
  private val names = mutableListOf<Triple<String, String, String>>()

  private fun show(version: RecordingVersion, withHostEvents: Boolean = false) {
    rule.setContent {
      systemBack = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
      val input = LocalInputModeManager.current
      SideEffect { input.requestInputMode(InputMode.Keyboard) }
      CompositionLocalProvider(LocalDensity provides Density(1f, 2f),
        LocalLayoutDirection provides LayoutDirection.Rtl) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              FluidGlassModalPortal(visible = true, onDismissRequest = { fail("Unexpected dismissal") },
                presentation = FluidGlassModalPresentation.Sheet) {
                savedState = requireNotNull(LocalSaveableStateRegistry.current)
                val replace = { from: Int, to: Int, text: String ->
                  edits.add(TranscriptChange(from, to, text))
                  busy = true
                }
                val rename: (String, String, String) -> Unit = { part, old, new -> names.add(Triple(part, old, new)) }
                if (withHostEvents) {
                  TranscriptEditPanel(version, busy, { exits++ }, replace, rename, closeRequest, refused)
                } else TranscriptEditPanel(version, busy, { exits++ }, replace, rename)
              }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
    }
  }

  private fun text(label: String) = rule.onNodeWithText(label)
  private fun field() = rule.onNode(hasSetTextAction())
  private fun escape() = rule.onRoot().performKeyInput { pressKey(Key.Escape) }
  private fun await(label: String) {
    rule.waitUntil(10_000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
  }

  @Test fun searchEditsOnlyALatePassageAndKeepsTheDraftIfTheHostRefuses() {
    val before = "prima riga\r\n".repeat(10_000)
    val passage = "Città di Roma"
    show(RecordingVersion(text = before + passage + "\nDopo", model = "test"))
    field().performTextReplacement("roma")
    await(passage)
    text("Brano 10001").assertExists()
    text(passage).requestFocus().performKeyInput { pressKey(Key.Enter) }
    field().assertTextEquals(passage)
    text("Crea versione").assertIsNotEnabled()
    field().performTextReplacement("   ")
    text("Crea versione").assertIsNotEnabled()
    field().performTextReplacement("Città di Fano")
    text("Crea versione").performScrollTo().assertIsEnabled().performClick()
    text("Crea versione").assertIsNotEnabled()
    escape()
    rule.runOnIdle { busy = false }
    field().assertTextEquals("Città di Fano")
    text("Crea versione").assertIsEnabled()
    assertEquals(listOf(TranscriptChange(before.length + 9, before.length + 13, "Fano")), edits)
    assertEquals(0, exits)
    assertTrue(names.isEmpty())
  }

  @Test fun escapeAsksBeforeDroppingTheDraftAndNeverSaves() {
    show(RecordingVersion(text = "Ciao", model = "test"))
    await("Ciao")
    text("Ciao").performClick()
    field().performTextReplacement("Ciao a tutti")
    escape()
    text("Scarta bozza").assertExists()
    escape()
    field().assertTextEquals("Ciao a tutti")
    text("Indietro").performScrollTo().performClick()
    text("Scarta bozza").performScrollTo().performClick()
    await("Ciao")
    escape()
    rule.waitForIdle()
    assertEquals(1, exits)
    assertTrue(edits.isEmpty() && names.isEmpty())
  }

  @Test @Config(qualifiers = "en-w360dp-h720dp-mdpi")
  fun renameTargetsAnExactLabelInOnePartAndNeedsExplicitConfirmation() {
    val voices = listOf("Ada", "ada", "Ada", "Adam").mapIndexed { index, label ->
      VoiceSpan(index, index + 1, "p$index", label)
    }
    show(RecordingVersion(text = "Talk", model = "test", voices = voices))
    await("Rename speaker")
    text("Rename speaker").performClick()
    await("Ada")
    text("Part 1 · 1 turn").assertExists()
    text("Part 3 · 1 turn").performClick()
    text("Create version").assertIsNotEnabled()
    field().performTextReplacement(" Ada ")
    text("Create version").assertIsNotEnabled()
    field().performTextReplacement("Na\nme")
    text("Create version").assertIsNotEnabled()
    field().performTextReplacement("Mira")
    assertTrue(names.isEmpty())
    text("Create version").performScrollTo().performClick()
    rule.waitForIdle()
    assertEquals(listOf(Triple("p2", "Ada", "Mira")), names)
    assertTrue(edits.isEmpty())
    assertEquals(0, exits)
  }

  @Test fun anExistingLabelWithPaddingIsNotAnImplicitRename() {
    show(RecordingVersion(text = "Ciao", model = "test", voices = listOf(VoiceSpan(0, 4, "p", " Eva "))))
    await("Rinomina voce")
    text("Rinomina voce").performClick()
    await(" Eva ")
    text(" Eva ").performClick()
    text("Crea versione").assertIsNotEnabled()
    field().performTextReplacement("Vera")
    escape()
    text("Scarta bozza").performScrollTo().performClick()
    await(" Eva ")
    assertTrue(names.isEmpty() && edits.isEmpty())
  }

  @Test fun keyboardCanReachTheLastParagraphAndReturnWithoutLosingItsPosition() {
    show(RecordingVersion(text = "A capo\n".repeat(500) + "Ultimo brano", model = "test"))
    await("A capo")
    rule.onNode(hasScrollToIndexAction()).assertIsFocused().performKeyInput { pressKey(Key.MoveEnd) }
    text("Ultimo brano").assertIsDisplayed().performClick()
    field().assertTextEquals("Ultimo brano")
    escape()
    await("Ultimo brano")
    text("Ultimo brano").assertIsDisplayed()
    assertTrue(names.isEmpty() && edits.isEmpty())
    assertEquals(0, exits)
  }

  @Test fun anOutsideDismissalAfterRejectionAsksBeforeLosingTheDraft() {
    closeRequest = 4
    show(RecordingVersion(text = "Uno", model = "test"), withHostEvents = true)
    await("Uno")
    text("Uno").performClick()
    field().performTextReplacement("Due")
    text("Crea versione").performScrollTo().performClick()
    rule.runOnIdle {
      refused = true
      busy = false
    }
    rule.onNodeWithText("La modifica è ancora qui.", substring = true).assertExists()
    rule.runOnIdle { closeRequest++ }
    text("Continua a modificare").performScrollTo().performClick()
    field().assertTextEquals("Due")
    rule.runOnIdle { closeRequest++ }
    text("Scarta bozza").performScrollTo().performClick()
    await("Uno")
    assertEquals(0, exits)
    rule.runOnIdle { closeRequest++ }
    rule.waitForIdle()
    assertEquals(1, exits)
    assertEquals(listOf(TranscriptChange(0, 3, "Due")), edits)
  }

  @Test fun privateTextIsAbsentFromTheSavedStateAndThePreviewIsShort() {
    val phrase = "Riservato " + "parlato ".repeat(120)
    show(RecordingVersion(text = phrase, model = "test"))
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText("Riservato", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    val row = rule.onNodeWithText("Riservato", substring = true)
    val preview = row.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text
    assertTrue(preview.length < 150)
    row.performClick()
    field().performTextReplacement("Bozza da conservare solo in memoria")
    rule.runOnIdle {
      val saved = savedState.performSave().toString()
      assertFalse(saved.contains("Riservato"))
      assertFalse(saved.contains("Bozza da conservare"))
    }
  }

  @Test fun systemBackAndEscapeShareTheDiscardConfirmation() {
    show(RecordingVersion(text = "Uno", model = "test"))
    await("Uno")
    text("Uno").performClick()
    field().performTextReplacement("Due")
    rule.runOnIdle { systemBack.onBackPressed() }
    text("Scarta bozza").assertExists()
    escape()
    field().assertTextEquals("Due")
    assertTrue(names.isEmpty() && edits.isEmpty())
    assertEquals(0, exits)
  }

  /** A correction which begins while the page is being drawn: the page goes on with the draft it knows. */
  @Test fun aNewDraftNeverReachesAPageWhichIsAlreadyBeingDrawn() {
    val voice = VoiceEditing()
    voice.memory.query = "prima"
    val page = Snapshot.takeSnapshot()
    try {
      voice.start(RecordingVersion(text = "Uno", model = "test"))
      assertEquals("prima", page.enter { voice.memory.query })
    } finally {
      page.dispose()
    }
    assertEquals("", voice.memory.query)
  }
}
