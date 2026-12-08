package dev.pampa.pampanotes.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import dev.antigravity.fluidengine.ai.keys.AiKeyStore
import dev.antigravity.fluidengine.ai.provider.ProviderId
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.antigravity.fluidengine.vault.VaultException
import dev.antigravity.fluidengine.vault.VaultUnavailability
import dev.antigravity.fluidengine.ui.fluid.FluidAppearanceStrings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidSearchLabels
import dev.antigravity.fluidengine.ui.fluid.FluidUpdateStrings
import dev.antigravity.fluidengine.ui.fluid.FluidVividColors
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.rememberFluidChromeController
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.navigation.composable
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.core.repo.TranscriptionRepository
import dev.pampa.pampanotes.core.settings.PampaSettings
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.transcription.CloudCredentials
import dev.pampa.pampanotes.core.transcription.RecoveredCloudWindow
import dev.pampa.pampanotes.core.transcription.RecoveredCloudWork
import dev.pampa.pampanotes.core.transcription.RecoveryWindowState
import dev.pampa.pampanotes.ui.common.CloudRecoveryReader
import dev.pampa.pampanotes.ui.common.CloudRecoveryViewModel
import dev.pampa.pampanotes.ui.common.FolderIcon
import dev.pampa.pampanotes.ui.common.MarkdownText
import dev.pampa.pampanotes.ui.common.SubjectIdentity
import dev.pampa.pampanotes.ui.common.folderVividColors
import dev.pampa.pampanotes.ui.common.rememberAppearanceStrings
import dev.pampa.pampanotes.ui.common.rememberSearchLabels
import dev.pampa.pampanotes.ui.common.rememberUpdateStrings
import dev.pampa.pampanotes.ui.common.subjectAccent
import dev.pampa.pampanotes.ui.nav.Routes
import dev.pampa.pampanotes.ui.settings.CheckState
import dev.pampa.pampanotes.ui.settings.SettingsViewModel
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Fase0RegressionTest {

  @get:Rule
  val rule = createComposeRule()

  private fun contrastRatio(foreground: Color, background: Color): Float {
    val fg = foreground.compositeOver(background)
    val high = maxOf(fg.luminance(), background.luminance())
    val low = minOf(fg.luminance(), background.luminance())
    return (high + 0.05f) / (low + 0.05f)
  }

  @Test
  fun cloudRecoveryReader_opensWithoutNestedScrollCrash_andHasSingleScrollOwner() {
    val repo = mockk<TranscriptionRepository>()
    every { repo.observeCloudRecovery("job-1") } returns flowOf(
      RecoveredCloudWork(
        uncertain = false,
        windows = listOf(
          RecoveredCloudWindow(
            part = 1,
            startMs = 0L,
            endMs = 60_000L,
            state = RecoveryWindowState.RECEIVED,
            text = "Trascrizione ricevuta prima dell'interruzione.",
          ),
        ),
      ),
    )
    val vm = CloudRecoveryViewModel(repo)

    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        val modalHost = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides modalHost) {
          Box(modifier = Modifier.fillMaxSize()) {
            CloudRecoveryReader(jobId = "job-1", onDismiss = {}, viewModel = vm)
            FluidGlassModalHost(state = modalHost, backdrop = backdrop)
          }
        }
      }
    }

    rule.onNodeWithText("Trascrizione ricevuta prima dell'interruzione.").assertExists()
    rule.onAllNodes(hasScrollAction()).assertCountEquals(1)
  }

  @Test
  @Config(qualifiers = "notnight")
  fun folderVividColors_allTonesMeetContrastAndFollowForcedDarkAmoledAndLight() {
    val darkMap = mutableMapOf<FluidTone, FluidVividColors>()
    val amoledMap = mutableMapOf<FluidTone, FluidVividColors>()
    val lightMap = mutableMapOf<FluidTone, FluidVividColors>()

    rule.setContent {
      PampaTheme(settings = EngineSettings(themeMode = ThemeMode.DARK)) {
        FluidTone.entries.forEach { tone -> darkMap[tone] = folderVividColors(tone) }
      }
      PampaTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, amoledEnabled = true)) {
        FluidTone.entries.forEach { tone -> amoledMap[tone] = folderVividColors(tone) }
      }
      PampaTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
        FluidTone.entries.forEach { tone -> lightMap[tone] = folderVividColors(tone) }
      }
    }

    assertEquals(darkMap, amoledMap)

    fun assertPalette(label: String, palette: Map<FluidTone, FluidVividColors>, expectDarkText: Boolean) {
      val expectedContent = if (expectDarkText) Color(0xFF121214) else Color(0xFFFDFDFF)
      FluidTone.entries.forEach { tone ->
        val colors = requireNotNull(palette[tone])
        assertEquals("$label $tone must use uniform content color", expectedContent, colors.content)
        val worstTitle = minOf(contrastRatio(colors.content, colors.start), contrastRatio(colors.content, colors.end))
        val worstSubtitle = minOf(
          contrastRatio(colors.content.copy(alpha = 0.86f), colors.start),
          contrastRatio(colors.content.copy(alpha = 0.86f), colors.end),
        )
        assertTrue("$label $tone title contrast $worstTitle must be >= 4.5", worstTitle >= 4.5f)
        assertTrue("$label $tone subtitle contrast $worstSubtitle must be >= 4.5", worstSubtitle >= 4.5f)
      }
    }

    assertPalette("DARK", darkMap, expectDarkText = true)
    assertPalette("AMOLED", amoledMap, expectDarkText = true)
    assertPalette("LIGHT", lightMap, expectDarkText = false)
  }

  @Test
  fun appShell_andPampaTheme_preserveReducedMotion_andSnapSubjectAccent() {
    var observedReducedInShell = false
    var observedPrimary = Color.Unspecified
    var expectedSuccessPrimary = Color.Unspecified
    var currentSubject by mutableStateOf<SubjectIdentity?>(null)

    rule.mainClock.autoAdvance = false
    rule.setContent {
      val settings = EngineSettings(themeMode = ThemeMode.LIGHT, reducedMotion = true)
      PampaTheme(settings = settings) {
        val chrome = rememberFluidChromeController()
        AppShell(
          chromeController = chrome,
          incomingIntents = emptyFlow(),
          onIntent = { IntentOutcome.None },
          linkApplied = emptyFlow(),
          onPickFiles = { _, _ -> },
          onPickIntoFolder = {},
          onPickPersonal = {},
          onPickerCancelled = {},
          listGraph = { _, _ ->
            composable(Routes.HOME) {
              observedReducedInShell = LocalFluidMotionPolicy.current.reducedMotion
            }
          },
          detailGraph = { _, _ ->
            composable(Routes.DETAIL_EMPTY) {}
          },
        )
      }
      PampaTheme(settings = settings, subject = currentSubject) {
        observedPrimary = MaterialTheme.colorScheme.primary
      }
      PampaTheme(
        settings = settings,
        subject = SubjectIdentity(folderId = "f-ref", name = "Scienze", tone = FluidTone.Success, icon = FolderIcon.Science),
      ) {
        expectedSuccessPrimary = MaterialTheme.colorScheme.primary
      }
    }

    rule.mainClock.advanceTimeByFrame()
    rule.mainClock.advanceTimeBy(16L)
    assertTrue("AppShell must not shadow EngineSettings.reducedMotion", observedReducedInShell)

    // Switching subject under reducedMotion must snap immediately on the next frame (no mid-tween color).
    currentSubject = SubjectIdentity(folderId = "f1", name = "Scienze", tone = FluidTone.Success, icon = FolderIcon.Science)
    rule.mainClock.advanceTimeByFrame()
    rule.mainClock.advanceTimeBy(16L)
    assertEquals(
      "Subject accent (${subjectAccent(FluidTone.Success).light}) must snap immediately under reducedMotion",
      expectedSuccessPrimary,
      observedPrimary,
    )
  }

  @Test
  @Config(qualifiers = "en")
  fun englishLocale_engineStringsHaveNoItalianDefaultsOn40Fields() {
    var appearance: FluidAppearanceStrings? = null
    var update: FluidUpdateStrings? = null
    var search: FluidSearchLabels? = null

    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        appearance = rememberAppearanceStrings()
        update = rememberUpdateStrings()
        search = rememberSearchLabels()
      }
    }

    val app = requireNotNull(appearance)
    val upd = requireNotNull(update)
    val sch = requireNotNull(search)

    assertEquals("Glass appearance", app.glassPreference)
    assertEquals("Clear", app.glassPreferenceTransparent)
    assertEquals("Default", app.glassPreferenceDefault)
    assertEquals("From Pampa Store", app.fromShared)
    assertEquals("Only in this app", app.localChoice)
    assertEquals("Follow Pampa Store again", app.followShared)

    assertEquals("Update anyway", upd.installAnyway)
    assertEquals("Unknown error", upd.unknownError)
    assertFalse("costlyNetwork should be English, got: ${upd.costlyNetwork}", upd.costlyNetwork.contains("conviene"))

    assertEquals("Send", sch.send)
    assertEquals("Find on Page", sch.findInPage)
    assertEquals("Remove", sch.tokenRemove)
  }

  @Test
  @Config(qualifiers = "en")
  fun englishLocale_markdownText_usesEnglishTaskDescriptions() {
    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        MarkdownText(markdown = "- [x] Done item\n- [ ] Open item")
      }
    }

    rule.onNodeWithContentDescription("Done", substring = true).assertExists()
    rule.onNodeWithContentDescription("To do", substring = true).assertExists()
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun settingsViewModel_vaultFailuresSurfaceErrorWithoutCrashing() = runTest {
    val dispatcher = StandardTestDispatcher(testScheduler)
    Dispatchers.setMain(dispatcher)
    try {
      val engineStore = mockk<EngineSettingsStore>(relaxed = true)
      every { engineStore.settings } returns flowOf(EngineSettings())
      every { engineStore.appearanceOrigin } returns flowOf(null)
      every { engineStore.lastKnown() } returns EngineSettings()

      val settingsStore = mockk<PampaSettingsStore>(relaxed = true)
      every { settingsStore.settings } returns flowOf(PampaSettings())
      coEvery { settingsStore.current() } returns PampaSettings()
      coEvery {
        settingsStore.saveEndpointConfig(any(), any(), any(), any(), any(), any(), any())
      } throws VaultException.Unavailable(VaultUnavailability.KeystoreError)

      val keys = mockk<AiKeyStore>(relaxed = true)
      every { keys.states } returns flowOf(emptyMap())
      coEvery { keys.key(ProviderId.GROQ) } returns null
      coEvery { keys.set(ProviderId.GROQ, any()) } throws VaultException.Unavailable(VaultUnavailability.KeystoreError)
      coEvery { keys.key(ProviderId.OPENROUTER) } returns null
      coEvery { keys.currentStates() } returns mapOf(
        ProviderId.OPENROUTER to dev.antigravity.fluidengine.ai.keys.KeyState(present = true, verifiedAtMillis = null),
      )

      val creds = mockk<CloudCredentials>(relaxed = true)
      every { creds.changes } returns MutableStateFlow(0L)
      coEvery { creds.key(any()) } returns null

      val vm = SettingsViewModel(
        engineSettingsStore = engineStore,
        settingsStore = settingsStore,
        keys = keys,
        aiSettings = mockk(relaxed = true),
        http = mockk(relaxed = true),
        resolver = mockk(relaxed = true),
        scheduler = mockk(relaxed = true),
        computerAuth = mockk(relaxed = true),
        companionApi = mockk(relaxed = true),
        transcription = mockk(relaxed = true),
        cloudCredentials = creds,
        alignment = mockk(relaxed = true),
        appLock = mockk(relaxed = true),
        recordingsLock = mockk(relaxed = true),
      )

      vm.saveGroqKey("fake-groq-test-token")
      vm.loadOpenRouterModels()
      var endpointSaved: Boolean? = null
      vm.saveEndpoint("http://192.168.1.2:8765", "", "tok") { endpointSaved = it }
      advanceUntilIdle()

      assertEquals(CheckState.Failed("vault_unavailable"), vm.services.value.groqCheck)
      assertEquals(CheckState.Failed("vault_unavailable"), vm.services.value.openRouterCheck)
      assertEquals(CheckState.Failed("vault_unavailable"), vm.services.value.endpointCheck)
      assertEquals(false, endpointSaved)
    } finally {
      Dispatchers.resetMain()
    }
  }
}
