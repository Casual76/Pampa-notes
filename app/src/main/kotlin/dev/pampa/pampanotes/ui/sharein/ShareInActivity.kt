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
import dev.antigravity.fluidengine.sharein.FluidShareInDestination
import dev.antigravity.fluidengine.sharein.FluidShareInFiles
import dev.antigravity.fluidengine.sharein.FluidShareInLabels
import dev.antigravity.fluidengine.sharein.FluidShareInSheet
import dev.antigravity.fluidengine.sharein.FluidShareInShortcuts
import dev.antigravity.fluidengine.sharein.FluidShareInWindow
import dev.antigravity.fluidengine.sharein.rememberFluidShareInState
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.antigravity.fluidengine.ui.fluid.FluidLabels
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLabels
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLanguage
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.pampa.pampanotes.MainActivity
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.MainViewModel
import dev.pampa.pampanotes.ui.theme.PampaTheme
import javax.inject.Inject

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
  @Inject lateinit var saver: ShareInSaver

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
        ) {
          val appTitle = stringResource(R.string.app_name)
          val newNoteInFolder = stringResource(R.string.share_in_new_note_in_folder)
          val defaultFolderName = stringResource(R.string.import_folder)
          val untitledNote = stringResource(R.string.note_untitled)
          val arrivalsRoot = remember { ShareInSaver.arrivalsDir(appContext) }

          var destinations by remember { mutableStateOf<List<FluidShareInDestination>>(emptyList()) }
          LaunchedEffect(newNoteInFolder, defaultFolderName) {
            destinations = saver.loadDestinations(
              newNoteInFolderLabel = newNoteInFolder,
              defaultFolderLabel = defaultFolderName,
            )
          }

          val state = rememberFluidShareInState(
            intent = intent,
            policy = ShareInSaver.Policy,
            copiesIn = arrivalsRoot,
            onSessionClosed = { folder, saved ->
              if (!saved) FluidShareInFiles.dropNow(folder)
            },
          )

          FluidShareInSheet(
            state = state,
            destinations = destinations,
            initialDestination = initialDest,
            title = appTitle,
            labels = FluidShareInLabels.of(fluidLanguage()),
            editableName = true,
            showRetry = true,
            onSave = { destination, content ->
              val result = saver.save(
                destination = destination,
                content = content,
                sessionFolder = state.folder,
                untitledNote = untitledNote,
                defaultFolderName = defaultFolderName,
              )
              runCatching {
                FluidShareInShortcuts.publish(
                  context = appContext,
                  destination = destination,
                  activity = ShareInActivity::class.java,
                  category = ShareInSaver.SHARE_TARGET_CATEGORY,
                )
              }
              if (result is ShareInSaveResult.OpenWizard) {
                val openWizard = Intent(appContext, MainActivity::class.java).apply {
                  action = MainViewModel.ACTION_OPEN_PENDING_IMPORT
                  addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                appContext.startActivity(openWizard)
              }
            },
            onClose = { finish() },
          )
        }
      }
    }
  }
}
