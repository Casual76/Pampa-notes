package dev.pampa.pampanotes.quaderno

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.pampa.pampanotes.core.quaderno.library.OpenedNotes
import dev.pampa.pampanotes.core.quaderno.library.TrashClock

/**
 * Quello che questo dispositivo ricorda della biblioteca e non entra nelle note: quando è stata aperta ogni nota
 * («Tutte le note» e le recenti, D55) e le anteprime accese dalle Impostazioni. Tenuto dal thread principale.
 */
internal class DevicePreferences(private val preferences: SharedPreferences) {
  var opened by mutableStateOf(OpenedNotes.decode(preferences.getString(OPENED, null)))
    private set

  /** M1 · Il tempo del cestino su questo dispositivo: da qui si contano i trenta giorni, non dall'orologio della nota. */
  var trashClock by mutableStateOf(TrashClock.decode(preferences.getString(TRASH_CLOCK, null)))
    private set

  fun updateTrash(clock: TrashClock) {
    if (clock == trashClock) return
    trashClock = clock
    preferences.edit { putString(TRASH_CLOCK, clock.encode()) }
  }

  /** Mostra la pillola dei tipi con fogli e presentazioni vuoti (Impostazioni → Anteprima). */
  var previewTypes by mutableStateOf(preferences.getBoolean(PREVIEW_TYPES, false))
    private set

  fun open(id: String, now: Long = System.currentTimeMillis()) {
    opened = opened.record(id, now)
    preferences.edit { putString(OPENED, opened.encode()) }
  }

  /** Dimentica le note che non ci sono più (eliminate per sempre, arrivate e poi tolte). */
  fun keepOnly(ids: Set<String>) {
    val kept = opened.retain(ids)
    if (kept == opened) return
    opened = kept
    preferences.edit { putString(OPENED, opened.encode()) }
  }

  fun showPreviewTypes(enabled: Boolean) {
    previewTypes = enabled
    preferences.edit { putBoolean(PREVIEW_TYPES, enabled) }
  }

  private companion object {
    const val OPENED = "opened"
    const val PREVIEW_TYPES = "preview_types"
    const val TRASH_CLOCK = "trash_clock"
  }
}
