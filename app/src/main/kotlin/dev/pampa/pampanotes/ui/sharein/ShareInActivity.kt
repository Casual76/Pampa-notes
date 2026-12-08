package dev.pampa.pampanotes.ui.sharein

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.booleanResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.security.FluidAppLockHost
import dev.antigravity.fluidengine.security.FluidAppLockState
import dev.antigravity.fluidengine.security.FluidSecurityLabels
import dev.antigravity.fluidengine.security.LocalFluidSecurityLabels
import dev.antigravity.fluidengine.sharein.FluidShareInDestination
import dev.antigravity.fluidengine.sharein.FluidShareInFiles
import dev.antigravity.fluidengine.sharein.FluidShareInLabels
import dev.antigravity.fluidengine.sharein.FluidShareInSheet
import dev.antigravity.fluidengine.sharein.FluidShareInShortcuts
import dev.antigravity.fluidengine.sharein.FluidShareInWindow
import dev.antigravity.fluidengine.sharein.rememberFluidShareInState
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.antigravity.fluidengine.ui.fluid.FluidLabels
import dev.antigravity.fluidengine.ui.fluid.FluidSecureWindowHold
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLabels
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLanguage
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.pampa.pampanotes.MainActivity
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.security.RecordingsLockState
import dev.pampa.pampanotes.security.allowLeavingApp
import dev.pampa.pampanotes.security.cancelLeavingApp
import dev.pampa.pampanotes.ui.MainViewModel
import dev.pampa.pampanotes.ui.theme.PampaTheme
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Foglio di arrivo trasparente sopra l'app di partenza (`engine-share-in`, F8.10).
 *
 * Riceve `ACTION_SEND`, `ACTION_SEND_MULTIPLE` e `ACTION_PROCESS_TEXT`:
 * - copia i file subito in `filesDir/arrivals` (`copiesIn`, F8.88 E-55) prima che scada il permesso;
 * - consente di rinominare un file singolo (`editableName = true`, F8.97 E-71) e di riprovare eventuali
 *   file illeggibili (`showRetry = true`, F8.88 E-56);
 * - salva testo, link, PDF, immagini e documenti direttamente nella nota scelta;
 * - consegna `.pn`, `.sdocx` e audio al wizard completo in [MainActivity] dopo `FluidShareInFiles.release`.
 */
@AndroidEntryPoint
class ShareInActivity : ComponentActivity() {

  @Inject lateinit var engineSettingsStore: EngineSettingsStore
  @Inject lateinit var settingsStore: PampaSettingsStore
  @Inject lateinit var saver: ShareInSaver
  @Inject lateinit var appLock: FluidAppLock
  @Inject lateinit var recordingsLock: RecordingsLockState

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Va chiamato PRIMA di `setContent` (F8.10): imposta la finestra trasparente e la sfocatura dietro.
    FluidShareInWindow.install(this)

    val appContext = applicationContext
    val initialDest = FluidShareInShortcuts.destinationOf(intent)
    val initialSettings = engineSettingsStore.lastKnown() ?: EngineSettings()

    setContent {
      val engineSettings by engineSettingsStore.settings.collectAsStateWithLifecycle(initialValue = initialSettings)
      val english = booleanResource(R.bool.fluid_labels_english)

      PampaTheme(settings = engineSettings) {
        CompositionLocalProvider(
          LocalFluidLanguage provides if (english) FluidLanguage.English else FluidLanguage.Italian,
          LocalFluidLabels provides if (english) FluidLabels.english() else FluidLabels(),
          LocalFluidSecurityLabels provides if (english) FluidSecurityLabels.English else FluidSecurityLabels(),
        ) {
          val appTitle = stringResource(R.string.app_name)
          val lockState by appLock.state.collectAsStateWithLifecycle()
          val lockRecordings by remember(settingsStore) {
            settingsStore.settings.map { it.lockRecordingsSection }.distinctUntilChanged()
          }.collectAsStateWithLifecycle(initialValue = true)
          val recordingsUnlocked by recordingsLock.unlocked.collectAsStateWithLifecycle()
          val hidePersonal = lockRecordings && !recordingsUnlocked
          FluidSecureWindowHold(active = lockRecordings, blockScreenshots = false)

          FluidAppLockHost(
            lock = appLock,
            appName = appTitle,
          ) {
            val newNoteInFolder = stringResource(R.string.share_in_new_note_in_folder)
            val defaultFolderName = stringResource(R.string.import_folder)
            val untitledNote = stringResource(R.string.note_untitled)
            val arrivalsRoot = remember { ShareInSaver.arrivalsDir(appContext) }

            val state = rememberFluidShareInState(
              intent = intent,
              policy = ShareInSaver.Policy,
              copiesIn = arrivalsRoot,
              onSessionClosed = { folder, saved ->
                if (!saved) FluidShareInFiles.dropNow(folder)
              },
            )
            // B1 · `.sdocx`, `.pn` e audio vanno al wizard completo: in testa la voce «Automatico», che
            // lascia al wizard materia e «Aggiorna» invece di imporgli una nota o una cartella.
            val needsWizard = state.content?.let { ShareInSaver.needsFullWizard(it) } == true
            val autoTitle = stringResource(R.string.share_in_auto_title)
            val autoSubtitle = stringResource(R.string.share_in_auto_subtitle)

            var destinations by remember { mutableStateOf<List<FluidShareInDestination>>(emptyList()) }
            var safeInitialDest by remember(initialDest) { mutableStateOf<String?>(null) }
            LaunchedEffect(lockState, hidePersonal, newNoteInFolder, defaultFolderName, initialDest, needsWizard) {
              // Carica note/cartelle recenti solo quando l'app e' sbloccata e filtra le destinazioni
              // personali se Registrazioni e' protetta e non ancora sbloccata.
              if (lockState == FluidAppLockState.Unlocked) {
                // La scorciatoia Direct Share scelta da chi condivide vince (filtrata per Registrazioni);
                // senza, per i file del wizard si parte da «Automatico». B1 · Si cerca per id: c'e' nella lista
                // anche quando non sta fra le ultime note o le prime cartelle.
                val shortcutDest = initialDest?.takeUnless { hidePersonal && saver.isPersonalDestination(it) }
                val loaded = saver.loadDestinations(
                  newNoteInFolderLabel = newNoteInFolder,
                  defaultFolderLabel = defaultFolderName,
                  excludePersonal = hidePersonal,
                  autoLabel = autoTitle.takeIf { needsWizard },
                  autoSubtitle = autoSubtitle,
                  pinnedDestinationId = shortcutDest,
                )
                destinations = loaded
                // Una scorciatoia a una nota o una cartella che non c'e' piu' non si preseleziona.
                safeInitialDest = ShareInSaver.initialDestinationFor(shortcutDest?.takeIf { id -> loaded.any { it.id == id } }, needsWizard)
              } else {
                destinations = emptyList()
                safeInitialDest = null
              }
            }

            FluidShareInSheet(
              state = state,
              destinations = destinations,
              initialDestination = safeInitialDest,
              title = appTitle,
              labels = FluidShareInLabels.of(fluidLanguage()),
              editableName = true,
              showRetry = true,
              onSave = { destination, content ->
                if (appLock.state.value != FluidAppLockState.Unlocked) {
                  throw SecurityException("L'app è bloccata.")
                }
                val excludePersonalNow = settingsStore.current().lockRecordingsSection && !recordingsLock.isEffectivelyUnlocked()
                val result = saver.save(
                  destination = destination,
                  content = content,
                  sessionFolder = state.folder,
                  untitledNote = untitledNote,
                  defaultFolderName = defaultFolderName,
                  excludePersonal = excludePersonalNow,
                )
                // Non pubblicare scorciatoie Direct Share quando il blocco globale e' attivo o per
                // destinazioni personali (evita leak di titoli nel foglio di sistema Android).
                // «Automatico» (B1) non e' un posto: non diventa mai una scorciatoia.
                val canPublishShortcut = !appLock.settings.value.enabled &&
                  ShareInSaver.isPublishableShortcut(destination.id) &&
                  !saver.isPersonalDestination(destination.id)
                if (canPublishShortcut) {
                  runCatching {
                    FluidShareInShortcuts.publish(
                      context = appContext,
                      destination = destination,
                      activity = ShareInActivity::class.java,
                      category = ShareInSaver.SHARE_TARGET_CATEGORY,
                    )
                  }
                }
                if (result is ShareInSaveResult.OpenWizard) {
                  allowLeavingApp(appLock, recordingsLock, within = 10.seconds)
                  val openWizard = Intent(appContext, MainActivity::class.java).apply {
                    action = MainViewModel.ACTION_OPEN_PENDING_IMPORT
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                  }
                  try {
                    appContext.startActivity(openWizard)
                  } catch (t: Throwable) {
                    cancelLeavingApp(appLock, recordingsLock)
                    throw t
                  }
                }
              },
              onClose = { finish() },
            )
          }
        }
      }
    }
  }
}
