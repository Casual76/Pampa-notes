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
  enum class Answer { LINKED, SILENT, REFUSED, WRONG_ADDRESS }

  private val preferences = context.getSharedPreferences("quaderno.computer", Context.MODE_PRIVATE)

  /** An app which cannot go on the net does not offer it. */
  val possible = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
    .requestedPermissions.orEmpty().contains(Manifest.permission.INTERNET)

  var linked by mutableStateOf(read())
    private set
  /** The same for the threads which do not draw. */
  @Volatile private var now = linked
  @Volatile private var opened: HomeComputer? = null
  val isLinked get() = now != null

  private fun read(): Linked? = preferences.getString(ADDRESS, null)?.takeIf { possible }?.let {
    Linked(it, preferences.getString(OUTSIDE, "").orEmpty(), preferences.getBoolean(VOICES, false), preferences.getBoolean(TELLS_VOICES, false))
  }

  /** With its code. Never on the main thread: the key is asked to the system. */
  fun computer(): HomeComputer? {
    val at = now ?: return null
    opened?.let { return it }
    // A code which cannot be read any more is as a wrong one: the computer refuses, and it is asked for again.
    val code = preferences.getString(CODE, null)?.let { runCatching { cipher.decrypt(it) }.getOrNull() }.orEmpty()
    return HomeComputer(at.address, at.outside, code, at.voices).also { if (now == at) opened = it }
  }

  /** It is kept only if it answers, from here or from outside. An empty [code] is the one of before, when the address is the same. */
  suspend fun link(address: String, outside: String, code: String): Answer {
    val home = addressOf(address)
    val away = if (outside.isBlank()) "" else addressOf(outside)
    if (home == null || away == null) return Answer.WRONG_ADDRESS
    val secret = withContext(Dispatchers.IO) { code.trim().ifEmpty { if (now?.address == home) computer()?.code.orEmpty() else "" } }
    val able = try {
      check(home, secret) ?: (if (away.isEmpty()) null else check(away, secret)) ?: return Answer.SILENT
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (failure: Exception) {
      return if (TranscriptionError.from(failure) is TranscriptionError.Unauthorized) Answer.REFUSED else Answer.SILENT
    }
    val closed = withContext(Dispatchers.IO) { if (secret.isEmpty()) null else cipher.encrypt(secret) }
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
    opened = null
    now = read()
    linked = now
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
      val text = typed.trim().let { if ("://" in it) it else "http://$it" }
      val uri = runCatching { URI(text) }.getOrNull() ?: return null
      if (uri.scheme !in listOf("http", "https") || uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
      return text.trimEnd('/').removeSuffix("/v1")
    }
  }
}
