package dev.pampa.pampanotes.quaderno.playback

import android.content.Context
import androidx.core.content.edit
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor

internal class ListeningLead(context: Context) {
  private val preferences = context.applicationContext.getSharedPreferences("quaderno.listening", Context.MODE_PRIVATE)

  // The panel and the editor have separate lifetimes. Read the current choice on every jump.
  var seconds: Int
    get() = try {
      preferences.getInt(KEY, DEFAULT_SECONDS).coerceIn(0, MAX_SECONDS)
    } catch (_: ClassCastException) {
      DEFAULT_SECONDS
    }
    set(value) {
      preferences.edit { putInt(KEY, value.coerceIn(0, MAX_SECONDS)) }
    }

  /** Whether the long silences of a lesson are passed over. */
  var passSilences: Boolean
    get() = try { preferences.getBoolean(PASS, false) } catch (_: ClassCastException) { false }
    set(value) { preferences.edit { putBoolean(PASS, value) } }

  /** Whoever studies at one and a half does it every evening, also after the app has been closed. */
  var speed: Float
    get() = try { preferences.getFloat(SPEED, 1f).takeIf { it in NotebookPlayer.SPEEDS } ?: 1f } catch (_: ClassCastException) { 1f }
    set(value) { preferences.edit { putFloat(SPEED, value) } }

  fun startMs(anchor: AudioAnchor): Long = startMs(anchor.startMs, seconds)

  companion object {
    fun startMs(timeMs: Long, seconds: Int): Long =
      (timeMs.coerceAtLeast(0L) - seconds.coerceIn(0, MAX_SECONDS) * 1_000L).coerceAtLeast(0L)

    const val MAX_SECONDS = 10
    private const val DEFAULT_SECONDS = 2
    private const val KEY = "leadSeconds"
    private const val PASS = "passSilences"
    private const val SPEED = "speed"
  }
}
