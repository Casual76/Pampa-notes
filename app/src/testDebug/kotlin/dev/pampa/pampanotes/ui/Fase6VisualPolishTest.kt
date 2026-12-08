package dev.pampa.pampanotes.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidPaneRole
import dev.antigravity.fluidengine.ui.fluid.rememberFluidChromeController
import dev.antigravity.fluidengine.ui.navigation.composable
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.ui.common.ComputerOnlyControls
import dev.pampa.pampanotes.ui.common.FolderIcon
import dev.pampa.pampanotes.ui.common.LocalSubjectRegistry
import dev.pampa.pampanotes.ui.common.NavPreviewCache
import dev.pampa.pampanotes.ui.common.PullToSync
import dev.pampa.pampanotes.ui.common.SubjectIdentity
import dev.pampa.pampanotes.ui.common.SubjectRegistry
import dev.pampa.pampanotes.ui.nav.Routes
import dev.pampa.pampanotes.ui.note.NoteScreen
import dev.pampa.pampanotes.ui.note.NoteTab
import dev.pampa.pampanotes.ui.note.NoteUiState
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Fase6VisualPolishTest {

  @get:Rule
  val rule = createComposeRule()

  @After
  fun tearDown() {
    NavPreviewCache.clear()
  }

  @Test
  @Config(qualifiers = "it-w753dp-h1205dp")
  fun railAt200FontScale_keepsAltroLabelVisible() {
    rule.setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
        PampaTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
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
              composable(Routes.HOME) { Box(Modifier.fillMaxSize()) }
            },
            detailGraph = { _, _ ->
              composable(Routes.DETAIL_EMPTY) { Box(Modifier.fillMaxSize()) }
            },
          )
        }
      }
    }

    rule.waitForIdle()
    rule.onNodeWithText("Home").assertIsDisplayed()
    rule.onNodeWithText("Materie").assertIsDisplayed()
    val altroNode = rule.onNodeWithText("Altro").assertIsDisplayed().fetchSemanticsNode()
    val altroBounds = altroNode.boundsInRoot
    assertTrue("Altro item must have full touch/label height at 200% font scale: $altroBounds", altroBounds.height >= 60f)
    // Verifica anche che il nodo testo di "Altro" nell'albero non unito abbia bounds visibili dentro la cella.
    val altroTextBounds = rule.onAllNodesWithText("Altro", useUnmergedTree = true)
      .fetchSemanticsNodes()
      .first()
      .boundsInRoot
    assertTrue("Altro label text must not be clipped out: $altroTextBounds inside $altroBounds", altroTextBounds.height > 0f && altroTextBounds.bottom <= altroBounds.bottom + 1f)
  }

  @Test
  fun subjectRegistry_clearsImmediatelyWhenRouteDisallowsSubject() {
    val registry = SubjectRegistry()
    val storia = SubjectIdentity("f-storia", "Storia", FluidTone.Warning, FolderIcon.History)
    val key = Any()

    registry.register(key, FluidPaneRole.List, storia)
    assertEquals(storia, registry.current)

    // Tornando su Home, il colore materia sparisce al fotogramma 1 senza attendere onDispose.
    registry.routeAllowsSubject = false
    assertNull(registry.current)

    // Rientrando su una rotta materia torna immediatamente disponibile.
    registry.routeAllowsSubject = true
    assertEquals(storia, registry.current)
  }

  @Test
  fun navPreviewCache_hydratesSchoolItems_andRefusesPersonalItems() {
    val schoolFolder = FolderEntity(id = "f-storia", name = "Storia", tone = "amber", icon = "history", createdAt = 1L, updatedAt = 1L)
    val schoolNote = NoteEntity(id = "n-rev", folderId = "f-storia", title = "Rivoluzione francese", body = "# 1789", createdAt = 1L, updatedAt = 1L)
    val personalFolder = FolderEntity(id = "f-pers", name = "Diario privato", tone = null, icon = null, createdAt = 1L, updatedAt = 1L, kind = FolderEntity.KIND_PERSONAL)
    val personalNote = NoteEntity(id = "n-pers", folderId = "f-pers", title = "Segreto", body = "Privato", createdAt = 1L, updatedAt = 1L)

    NavPreviewCache.putFolder(schoolFolder, personal = false)
    NavPreviewCache.putNote(schoolNote, schoolFolder, personal = false)
    NavPreviewCache.putFolder(personalFolder, personal = true)
    NavPreviewCache.putNote(personalNote, personalFolder, personal = true)

    assertEquals("Storia", NavPreviewCache.folder("f-storia")?.name)
    assertEquals("amber", NavPreviewCache.folder("f-storia")?.tone)
    assertEquals("Rivoluzione francese", NavPreviewCache.note("n-rev")?.title)
    assertEquals("Storia", NavPreviewCache.note("n-rev")?.folder?.name)
    assertNull(NavPreviewCache.folder("f-pers"))
    assertNull(NavPreviewCache.note("n-pers"))

    NavPreviewCache.clear()
    assertNull(NavPreviewCache.folder("f-storia"))
    assertNull(NavPreviewCache.note("n-rev"))
  }

  @Test
  @Config(qualifiers = "it")
  fun noteScreen_whileLoading_neverFlashesEmptyPlaceholder() {
    val ariaSession = dev.pampa.pampanotes.ui.aria.AskAriaSession(
      client = mockk(relaxed = true),
      scope = CoroutineScope(Dispatchers.Unconfined),
    )
    val preview = NavPreviewCache.NotePreview(
      id = "n-1",
      title = "Rivoluzione francese",
      folder = NavPreviewCache.FolderPreview(id = "f-1", name = "Storia", tone = "amber", icon = "history"),
    )
    val subjects = SubjectRegistry()

    rule.setContent {
      CompositionLocalProvider(LocalSubjectRegistry provides subjects) {
        PampaTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT), subject = subjects.current) {
          NoteScreen(
            state = NoteUiState(loading = true, note = null),
            preview = preview,
            ariaSession = ariaSession,
            initialTab = NoteTab.TEXT,
            onBack = {},
            onEdit = {},
            onImport = {},
            onTogglePinned = {},
            onDelete = {},
            onTranscribe = {},
            onRetranscribe = { _, _ -> },
            onDeleteSessions = {},
            onCancelJob = {},
            onDismissJob = {},
            onOpenSession = {},
            onOpenSessionAt = { _, _ -> },
            onRelayTransfer = {},
            onOpenSource = {},
            onRederiveHandwriting = {},
            onRepairRecordings = {},
            computerOnlyOverride = mockk<ComputerOnlyControls>(relaxed = true),
            pullOverride = PullToSync(isRefreshing = false, onRefresh = null),
          )
        }
      }
    }

    rule.waitForIdle()
    assertTrue(rule.onAllNodesWithText("Rivoluzione francese").fetchSemanticsNodes().isNotEmpty())
    assertEquals(0, rule.onAllNodesWithText("Nota vuota").fetchSemanticsNodes().size)
    assertEquals(0, rule.onAllNodesWithText("Nota").fetchSemanticsNodes().size)
  }

  @Test
  @Config(qualifiers = "it")
  fun copyPluralization_andShortComputerOnlyLabel_it() {
    val res = ApplicationProvider.getApplicationContext<Context>().resources
    assertEquals(
      "whisper · 1 minuto di audio",
      res.getQuantityString(R.plurals.cloud_preflight_duration, 1, "whisper", 1),
    )
    assertEquals(
      "whisper · 3 minuti di audio",
      res.getQuantityString(R.plurals.cloud_preflight_duration, 3, "whisper", 3),
    )
    assertEquals(
      "Pronta da dare a un assistente come fonte.",
      res.getQuantityString(R.plurals.home_hero_description, 1),
    )
    assertEquals(
      "Pronte da dare a un assistente come fonti.",
      res.getQuantityString(R.plurals.home_hero_description, 2),
    )
    val computerOnly = res.getString(R.string.computer_only_unavailable)
    assertEquals("Solo sul PC (non collegato)", computerOnly)
    assertTrue("Popover label must stay concise (<= 30 chars): $computerOnly", computerOnly.length <= 30)
  }

  @Test
  @Config(qualifiers = "en")
  fun copyPluralization_andShortComputerOnlyLabel_en() {
    val res = ApplicationProvider.getApplicationContext<Context>().resources
    assertEquals(
      "whisper · 1 minute of audio",
      res.getQuantityString(R.plurals.cloud_preflight_duration, 1, "whisper", 1),
    )
    assertEquals(
      "whisper · 3 minutes of audio",
      res.getQuantityString(R.plurals.cloud_preflight_duration, 3, "whisper", 3),
    )
    assertEquals(
      "Ready to hand to an assistant as a source.",
      res.getQuantityString(R.plurals.home_hero_description, 1),
    )
    assertEquals(
      "Ready to hand to an assistant as sources.",
      res.getQuantityString(R.plurals.home_hero_description, 2),
    )
    val computerOnly = res.getString(R.string.computer_only_unavailable)
    assertEquals("Computer only (not linked)", computerOnly)
    assertTrue("Popover label must stay concise (<= 30 chars): $computerOnly", computerOnly.length <= 30)
  }
}
