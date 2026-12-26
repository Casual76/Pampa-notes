package dev.pampa.pampanotes.quaderno.computer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.antigravity.fluidengine.ai.keys.KeystoreCipher
import dev.antigravity.fluidengine.ai.keys.SecretCipher
import dev.pampa.pampanotes.core.quaderno.transcription.ComputerTranscriber
import dev.pampa.pampanotes.core.quaderno.transcription.HomeComputer
import dev.pampa.pampanotes.core.settings.EndpointLink
import dev.pampa.pampanotes.core.transcription.CompanionFeatures
import dev.pampa.pampanotes.core.transcription.TranscriptionError
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The computer at home, for this device only. Its code is closed with a key which never leaves the device, and is not shown again. */
internal class ComputerLink(
  context: Context,
  private val cipher: SecretCipher = KeystoreCipher("pampa.quaderno.computer"),
  private val check: suspend (address: String, code: String) -> Set<String>? = { address, code -> ComputerTranscriber.check(address, code) },
) {
  data class Linked(val address: String, val outside: String, val voices: Boolean, val tellsVoices: Boolean)
  enum class Answer { LINKED, SILENT, REFUSED, WRONG_ADDRESS, NOT_KEPT }
  /** What is on the disk, read together: a code never goes with the address of another computer. */
  private class Kept(val linked: Linked, val code: String?)

  private val preferences = context.getSharedPreferences("quaderno.computer", Context.MODE_PRIVATE)

  /** An app which cannot go on the net does not offer it. */
  val possible = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
    .requestedPermissions.orEmpty().contains(Manifest.permission.INTERNET)

  @Volatile private var now = read()
  private var opened: Pair<Kept, HomeComputer>? = null
  var linked by mutableStateOf(now?.linked)
    private set
  /** For the threads which do not draw. */
  val isLinked get() = now != null

  private fun read(): Kept? = preferences.getString(ADDRESS, null)?.takeIf { possible }?.let {
    Kept(Linked(it, preferences.getString(OUTSIDE, "").orEmpty(), preferences.getBoolean(VOICES, false), preferences.getBoolean(TELLS_VOICES, false)),
      preferences.getString(CODE, null))
  }

  /** With its code. Never on the main thread: the key is asked to the system. */
  @Synchronized fun computer(): HomeComputer? {
    val at = now ?: return null
    opened?.let { (kept, computer) -> if (kept === at) return computer }
    // A code which cannot be read any more is as a wrong one: the computer refuses, and it is asked for again. But the key of the device can also not
    // be ready for a moment: that answer is not kept.
    val code = at.code?.let { runCatching { cipher.decrypt(it) }.getOrNull() }
    return HomeComputer(at.linked.address, at.linked.outside, code.orEmpty(), at.linked.voices).also { if (code != null || at.code == null) opened = at to it }
  }

  /**
   * It is kept only if it answers, from here or from outside. An empty [code] is the one of before, but only for the addresses which had it:
   * a link can come from anybody, and must not carry it somewhere else.
   */
  suspend fun link(address: String, outside: String, code: String): Answer {
    val home = addressOf(address)
    val away = if (outside.isBlank()) "" else addressOf(outside)
    if (home == null || away == null) return Answer.WRONG_ADDRESS
    val secret = withContext(Dispatchers.IO) {
      code.trim().ifEmpty { computer()?.takeIf { it.address == home && (away.isEmpty() || it.outside == away) }?.code.orEmpty() }
    }
    val able = try {
      check(home, secret) ?: (if (away.isEmpty()) null else check(away, secret)) ?: return Answer.SILENT
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (failure: Exception) {
      return if (TranscriptionError.from(failure) is TranscriptionError.Unauthorized) Answer.REFUSED else Answer.SILENT
    }
    val closed = try {
      withContext(Dispatchers.IO) { if (secret.isEmpty()) null else cipher.encrypt(secret) }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // The key of the device is not available. Never as it is.
      return Answer.NOT_KEPT
    }
    val tells = CompanionFeatures.DIARIZE in able
    preferences.edit {
      putString(ADDRESS, home)
      putString(OUTSIDE, away)
      if (closed == null) remove(CODE) else putString(CODE, closed)
      putBoolean(TELLS_VOICES, tells)
    }
    show()
    return Answer.LINKED
  }

  fun unlink() {
    preferences.edit { clear() }
    show()
  }

  fun chooseVoices(enabled: Boolean) {
    preferences.edit { putBoolean(VOICES, enabled) }
    show()
  }

  private fun show() {
    val kept = read()
    now = kept
    linked = kept?.linked
  }

  companion object {
    private const val ADDRESS = "address"
    private const val OUTSIDE = "outside"
    private const val CODE = "code"
    private const val VOICES = "voices"
    private const val TELLS_VOICES = "tells_voices"

    /** What the companion shows under its picture, when it is that which has been pasted. */
    fun pasted(text: String): EndpointLink? = EndpointLink.parse(text)

    /** «192.168.1.20:8765» is enough. Null when it is not an address. */
    fun addressOf(typed: String): String? {
      val uri = runCatching { URI(typed.trim().let { if ("://" in it) it else "http://$it" }) }.getOrNull() ?: return null
      val scheme = uri.scheme?.lowercase()
      if (scheme != "http" && scheme != "https" || uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
      if (uri.port != -1 && uri.port !in 1..65_535 || uri.rawPath.orEmpty().trimEnd('/') !in listOf("", "/v1")) return null
      return "$scheme://${uri.host.lowercase()}" + if (uri.port == -1) "" else ":${uri.port}"
    }
  }
}
