package dev.pampa.pampanotes.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.antigravity.fluidengine.config.EngineRemoteConfig
import dev.pampa.pampanotes.Flags
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * B5 · I flag remoti che decidono cosa c'e' nell'indice delle impostazioni, senza tirarsi dietro il
 * [SettingsViewModel] (che all'apertura legge chiavi, servizi e computer).
 */
@HiltViewModel
class RemoteFlagsViewModel @Inject constructor(
  remoteConfig: EngineRemoteConfig,
) : ViewModel() {

  /** `Flags.Refinement`: spento, la sezione Raffinamento non si mostra. */
  val refinementAvailable: StateFlow<Boolean> = remoteConfig.flag(Flags.Refinement)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Flags.Refinement.default)
}
