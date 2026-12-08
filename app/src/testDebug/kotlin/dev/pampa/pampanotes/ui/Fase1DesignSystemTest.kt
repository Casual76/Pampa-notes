package dev.pampa.pampanotes.ui

import android.content.ClipDescription
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroup
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroupItem
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidLabels
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidSelectHost
import dev.antigravity.fluidengine.ui.fluid.FluidSweepHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLabels
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLanguage
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidSweepController
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.share.FluidOpenWith
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareIntents
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareItem
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.export.ExportOptions
import dev.pampa.pampanotes.core.export.ExportTarget
import dev.pampa.pampanotes.core.export.TranscriptChoice
import dev.pampa.pampanotes.core.settings.RefinementPreset
import dev.pampa.pampanotes.player.PlaybackState
import dev.pampa.pampanotes.ui.cloudrelay.CloudRelayActions
import dev.pampa.pampanotes.ui.cloudrelay.CloudRelayPanel
import dev.pampa.pampanotes.ui.cloudrelay.CloudRelayUiState
import dev.pampa.pampanotes.ui.common.FolderEditorSheet
import dev.pampa.pampanotes.ui.common.FolderIcon
import dev.pampa.pampanotes.ui.common.SelectionState
import dev.pampa.pampanotes.ui.common.rememberOnceOpened
import dev.pampa.pampanotes.ui.common.rememberSelection
import dev.pampa.pampanotes.ui.export.ExportChoices
import dev.pampa.pampanotes.ui.session.PlayerBar
import dev.pampa.pampanotes.ui.session.RefineSheet
import dev.pampa.pampanotes.ui.session.SessionRenameSheet
import dev.pampa.pampanotes.ui.session.VoiceLabel
import dev.pampa.pampanotes.ui.session.VoiceRenameSheet
import dev.pampa.pampanotes.ui.settings.COMPANION_RELEASES_URL
import dev.pampa.pampanotes.ui.settings.companionShareItem
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xhdpi")
class Fase1DesignSystemTest {

  @get:Rule
  val rule = createComposeRule()

  @Test
  fun selectionState_tracksSelectAllSnapshot_excludesHiddenAndNewlySyncedRows() {
    lateinit var selection: SelectionState
    rule.setContent {
      selection = rememberSelection()
    }
    val displayed = listOf("a", "b")
    val withHiddenAndSynced = listOf("a", "b", "hidden", "synced-later")

    rule.runOnIdle {
      assertFalse(selection.active)
      selection.start("a")
      assertTrue(selection.active)
      assertEquals(setOf("a"), selection.idsIn(displayed))
      assertEquals(1, selection.countIn(displayed.size))

      // Select all snapshots only currently displayed IDs.
      selection.selectAll(displayed)
      assertEquals(setOf("a", "b"), selection.idsIn(displayed))
      assertEquals(setOf("a", "b"), selection.idsIn(withHiddenAndSynced))
      assertFalse("hidden" in selection)
      assertFalse("synced-later" in selection)
      assertEquals(2, selection.countIn(withHiddenAndSynced.size))

      // Deselecting one displayed row removes it; tapping a newly synced row adds only that row.
      selection.toggle("b")
      assertEquals(setOf("a"), selection.idsIn(withHiddenAndSynced))
      selection.toggle("synced-later")
      assertEquals(setOf("a", "synced-later"), selection.idsIn(withHiddenAndSynced))
      assertFalse("hidden" in selection)

      selection.exit()
      assertFalse(selection.active)
      assertTrue(selection.idsIn(withHiddenAndSynced).isEmpty())
    }
  }

  @Test
  fun refineSheet_mountedModal_opensConfirmsAndExitsCleanly() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    var visible by mutableStateOf(true)
    var confirmed: Pair<RefinementPreset, String>? = null

    rule.setContent {
      PampaTheme(settings = EngineSettings(themeMode = ThemeMode.DARK)) {
        val modalHost = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        val sweep = rememberFluidSweepController()
        CompositionLocalProvider(
          LocalFluidLanguage provides FluidLanguage.Italian,
          LocalFluidLabels provides FluidLabels(),
          LocalFluidGlassModalHostState provides modalHost,
        ) {
          FluidSweepHost(controller = sweep, modifier = Modifier.fillMaxSize()) {
            FluidSelectHost(modifier = Modifier.fillMaxSize()) {
              Box(modifier = Modifier.fillMaxSize()) {
                RefineSheet(
                  initialPreset = RefinementPreset.CLEAN,
                  initialCustomPrompt = "",
                  hasKey = true,
                  visible = visible,
                  onDismiss = { visible = false },
                  onConfirm = { preset, custom ->
                    confirmed = preset to custom
                    visible = false
                  },
                )
                FluidGlassModalHost(state = modalHost, backdrop = backdrop)
              }
            }
          }
        }
      }
    }

    val actionLabel = context.getString(R.string.refine_action)
    rule.onNodeWithText(actionLabel).assertIsDisplayed().performClick()
    rule.waitForIdle()
    assertEquals(RefinementPreset.CLEAN to "", confirmed)
    assertFalse(visible)
  }

  @Test
  fun sessionRenameSheet_validatesDate_andExitsCleanlyWhenHidden() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    var visible by mutableStateOf(true)
    var saved: Pair<String, String>? = null

    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        val modalHost = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides modalHost) {
          Box(modifier = Modifier.fillMaxSize()) {
            SessionRenameSheet(
              title = "Lezione 1",
              date = "2026-12-07",
              visible = visible,
              onDismiss = { visible = false },
              onConfirm = { title, date ->
                saved = title to date
                visible = false
              },
            )
            FluidGlassModalHost(state = modalHost, backdrop = backdrop)
          }
        }
      }
    }

    val saveLabel = context.getString(R.string.action_save)
    rule.onNodeWithText(saveLabel).assertIsEnabled()

    // Invalid date disables save and surfaces error state without crashing.
    rule.onNodeWithText("2026-12-07").performTextReplacement("not-a-date")
    rule.onNodeWithText(saveLabel).assertIsNotEnabled()

    // Restoring valid ISO date re-enables save and confirms.
    rule.onNodeWithText("not-a-date").performTextReplacement("2026-11-20")
    rule.onNodeWithText(saveLabel).assertIsEnabled().performClick()
    rule.waitForIdle()
    assertEquals("Lezione 1" to "2026-11-20", saved)
    assertFalse(visible)
  }

  @Test
  fun exportChoices_rendersFluidSelectAt200FontScaleAndRtl() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    var options by mutableStateOf(ExportTarget.CHAT.defaults())

    rule.setContent {
      val baseDensity = LocalDensity.current
      PampaTheme(settings = EngineSettings(themeMode = ThemeMode.DARK)) {
        CompositionLocalProvider(
          LocalDensity provides Density(baseDensity.density, fontScale = 2f),
          LocalLayoutDirection provides LayoutDirection.Rtl,
          LocalFluidLanguage provides FluidLanguage.Italian,
          LocalFluidLabels provides FluidLabels(),
        ) {
          FluidSelectHost(modifier = Modifier.width(360.dp)) {
            ExportChoices(
              options = options,
              onOptions = { options = it },
              audioDurationMs = 600_000L,
            )
          }
        }
      }
    }

    rule.onNodeWithText(context.getString(R.string.export_customize)).performClick()
    rule.waitForIdle()
    val bestLabel = context.getString(R.string.export_transcript_best)
    val rawLabel = context.getString(R.string.export_transcript_raw)
    rule.onNodeWithText(bestLabel).assertIsDisplayed().performClick()
    rule.waitForIdle()
    rule.onAllNodesWithText(rawLabel).onLast().assertIsDisplayed().performClick()
    rule.waitForIdle()
    assertEquals(TranscriptChoice.RAW, options.transcript)
  }

  @Test
  fun playerBar_rendersAtCompact360dpAnd200FontScale_andHandlesActions() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    var played = 0
    var speedClicks = 0

    rule.setContent {
      val baseDensity = LocalDensity.current
      PampaTheme(settings = EngineSettings(themeMode = ThemeMode.DARK)) {
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalDensity provides Density(baseDensity.density, fontScale = 2f),
        ) {
          Box(modifier = Modifier.width(360.dp)) {
            PlayerBar(
              state = PlaybackState(positionMs = 65_000L, durationMs = 600_000L, playing = false, speed = 1.25f),
              backdrop = backdrop,
              onPlayPause = { played++ },
              onSkip = {},
              onSeek = {},
              onCycleSpeed = { speedClicks++ },
              skippingSilence = true,
            )
          }
        }
      }
    }

    rule.onNodeWithContentDescription(context.getString(R.string.player_play)).performClick()
    rule.onNodeWithText("1,25×", substring = false).let { node ->
      // Fallback-safe for dot decimal locales as well
      runCatching { node.performClick() }.onFailure {
        rule.onNodeWithText("1.25×", substring = false).performClick()
      }
    }
    rule.waitForIdle()
    assertEquals(1, played)
    assertEquals(1, speedClicks)
  }

  @Test
  fun folderEditorSheet_selectsIconAndConfirms_withMountedExit() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    var visible by mutableStateOf(true)
    var saved: Triple<String, String?, String?>? = null

    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        val modalHost = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides modalHost) {
          Box(modifier = Modifier.fillMaxSize()) {
            FolderEditorSheet(
              title = context.getString(R.string.home_new_folder),
              initialName = "Fisica",
              initialTone = "SKY",
              initialIcon = FolderIcon.Science.key,
              visible = visible,
              onDismiss = { visible = false },
              onConfirm = { name, tone, icon ->
                saved = Triple(name, tone, icon)
                visible = false
              },
            )
            FluidGlassModalHost(state = modalHost, backdrop = backdrop)
          }
        }
      }
    }

    rule.onNodeWithText(context.getString(R.string.action_save)).assertIsEnabled().performClick()
    rule.waitForIdle()
    assertEquals("Fisica", saved?.first)
    assertEquals(FolderIcon.Science.key, saved?.third)
    assertFalse(visible)
  }

  @Test
  fun glassTabsAndGlassButtonGroup_switchAndFireInEnglishRtlAt200FontScale() {
    var selectedTab by mutableStateOf("Write")
    val tapped = mutableListOf<String>()

    rule.setContent {
      val baseDensity = LocalDensity.current
      PampaTheme(settings = EngineSettings()) {
        CompositionLocalProvider(
          LocalDensity provides Density(baseDensity.density, fontScale = 2f),
          LocalLayoutDirection provides LayoutDirection.Rtl,
          LocalFluidLanguage provides FluidLanguage.English,
          LocalFluidLabels provides FluidLabels.english(),
        ) {
          Column(
            modifier = Modifier.width(360.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            FluidGlassTabs(
              options = listOf("Write", "Preview"),
              selected = selectedTab,
              onSelect = { selectedTab = it },
              label = { it },
            )
            FluidGlassButtonGroup {
              listOf("##", "**", "`").forEach { symbol ->
                FluidGlassButtonGroupItem(
                  text = symbol,
                  onClick = { tapped += symbol },
                  grip = FluidPressGrip.YieldsToScroll,
                )
              }
            }
          }
        }
      }
    }

    rule.onNodeWithText("Preview").performClick()
    rule.onNodeWithText("**").performClick()
    rule.waitForIdle()
    assertEquals("Preview", selectedTab)
    assertEquals(listOf("**"), tapped)
  }

  @Test
  fun companionShareItem_andFluidOpenWithIntent_preserveUrlAndReadPermission() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    val item = companionShareItem(context)
    assertTrue(item.text.orEmpty().contains(COMPANION_RELEASES_URL))
    assertEquals("text/plain", item.mimeType)

    val uri = Uri.parse("content://dev.pampa.pampanotes.debug.fileprovider/sources/test.pdf")
    val intent = FluidOpenWith.viewIntent(uri, "application/pdf", "test.pdf")
    assertTrue((intent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
    assertEquals("application/pdf", intent.type)
  }

  @Test
  fun rememberOnceOpened_staysFalseUntilFirstOpen_thenStaysTrueForExitAnimation() {
    var open by mutableStateOf(false)
    var mounted = false
    rule.setContent {
      mounted = rememberOnceOpened(open)
    }
    rule.waitForIdle()
    assertFalse(mounted)

    open = true
    rule.waitForIdle()
    assertTrue(mounted)

    open = false
    rule.waitForIdle()
    assertTrue(mounted)
  }

  @Test
  fun voiceRenameSheet_preservesTypedTextAndSuggestionsDuringExit_andIgnoresSecondSaveTap() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    val voice = VoiceLabel(key = "SPEAKER_00", number = 1, name = "Prof")
    var activeVoice by mutableStateOf<VoiceLabel?>(voice)
    val confirmed = mutableListOf<Pair<String, String?>>()

    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        val modalHost = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides modalHost) {
          Box(modifier = Modifier.fillMaxSize()) {
            VoiceRenameSheet(
              voice = activeVoice,
              // Mirror SessionScreen: caller clears suggestions as soon as activeVoice becomes null.
              suggestions = if (activeVoice != null) listOf("Marco", "Anna") else emptyList(),
              onDismiss = { activeVoice = null },
              onConfirm = { label, name ->
                confirmed += label.key to name
                activeVoice = null
              },
            )
            FluidGlassModalHost(state = modalHost, backdrop = backdrop)
          }
        }
      }
    }

    rule.onNodeWithText("Prof").performTextReplacement("Prof. Rossi")
    rule.waitForIdle()

    // Pause clock before clicking Save so we inspect the real mid-exit frame.
    rule.mainClock.autoAdvance = false
    val saveLabel = context.getString(R.string.action_save)
    rule.onNodeWithText(saveLabel).performClick()
    rule.mainClock.advanceTimeByFrame()
    rule.mainClock.advanceTimeBy(32L)

    assertEquals(listOf("SPEAKER_00" to "Prof. Rossi"), confirmed)
    // Typed text and suggestions stay mounted during the exit animation (no shrink/revert flash),
    // and suggestion chips as well as Save are disabled so exit taps cannot fire actions.
    rule.onNodeWithText("Prof. Rossi").assertIsDisplayed().assertIsNotEnabled()
    rule.onNodeWithText("Marco").assertIsDisplayed().assertIsNotEnabled()
    rule.onNodeWithText(saveLabel).assertIsNotEnabled()
    rule.onNodeWithText(saveLabel).performClick()
    rule.mainClock.advanceTimeByFrame()
    assertEquals(1, confirmed.size)

    // Finish exit animation, then reopen: draft must synchronously reset to original name.
    rule.mainClock.autoAdvance = true
    rule.waitForIdle()
    activeVoice = voice
    rule.waitForIdle()
    rule.onNodeWithText("Prof").assertIsDisplayed()
  }

  @Test
  fun cloudRelayPanel_disablesActionsDuringExitAnimation() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    var visible by mutableStateOf(true)
    var sends = 0

    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        val modalHost = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides modalHost) {
          Box(modifier = Modifier.fillMaxSize()) {
            CloudRelayPanel(
              state = CloudRelayUiState(configured = true),
              actions = CloudRelayActions(
                send = { sends++ },
                receive = {},
                setAutomaticReceive = {},
                resume = {},
                cancel = {},
                resend = {},
              ),
              onDismiss = { visible = false },
              visible = visible,
            )
            FluidGlassModalHost(state = modalHost, backdrop = backdrop)
          }
        }
      }
    }

    val sendLabel = context.getString(R.string.relay_send_note)
    rule.onNodeWithText(sendLabel).assertIsEnabled()

    rule.mainClock.autoAdvance = false
    androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { visible = false }
    rule.mainClock.advanceTimeByFrame()
    rule.mainClock.advanceTimeBy(32L)

    rule.onNodeWithText(sendLabel).assertIsNotEnabled()
    rule.onNodeWithText(sendLabel).performClick()
    rule.mainClock.advanceTimeByFrame()
    assertEquals(0, sends)

    rule.mainClock.autoAdvance = true
    rule.waitForIdle()
  }

  @Test
  fun guestInviteSensitiveClip_marksExtraIsSensitiveOnAndroid13Plus() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    val item = FluidShareItem.text(
      text = "pampanotes://endpoint?url=https://pc.example&token=secret-token",
      title = context.getString(R.string.settings_section_guests),
    ).copy(sensitive = true)
    val clip = FluidShareIntents.clip(context, item)
    assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
  }
}
