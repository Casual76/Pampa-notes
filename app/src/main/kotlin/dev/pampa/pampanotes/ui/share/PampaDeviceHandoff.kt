package dev.pampa.pampanotes.ui.share

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import dev.antigravity.fluidengine.account.PampaPeople
import dev.antigravity.fluidengine.account.PeopleRowEntry
import dev.antigravity.fluidengine.account.PeopleRowKind
import dev.antigravity.fluidengine.account.ShareKind
import dev.antigravity.fluidengine.account.ShareResult
import dev.antigravity.fluidengine.account.ui.rememberPampaPeopleRow
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.common.LocalAppCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * Wave C · Gli indirizzi F8.12 di Pampa Notes, gli stessi che leggono `MainViewModel.entityDeepLinkOutcome`, «Cerca in
 * Pampa» (`PampaSearchEngine.sessionLink`) e Aria (`AiAssistPage.address`). Un posto solo, cosi' la nota mandata
 * all'altro dispositivo, la pagina che vede Aria e il paragrafo di `leggi_trascrizione` aprono la stessa cosa.
 *
 * Un id con caratteri fuori dall'insieme sicuro di un segmento d'indirizzo si codifica in `%XX` (UTF-8): gli id
 * dell'app sono UUID o sigle ASCII e restano uguali, `Uri.pathSegments` li decodifica dall'altra parte.
 */
object PampaLinks {
  const val SCHEME = "pampanotes"

  /** `pampanotes://note/<id>`: la nota nativa, sull'altro dispositivo senza passare dal browser. */
  fun note(noteId: String): String = "$SCHEME://note/${segment(noteId)}"

  /** `pampanotes://session/<id>?at=<ms>` se [atMs] e' oltre l'inizio, altrimenti la sessione dall'inizio. */
  fun session(sessionId: String, atMs: Long? = null): String {
    val base = "$SCHEME://session/${segment(sessionId)}"
    return if (atMs != null && atMs > 0L) "$base?at=$atMs" else base
  }

  internal fun segment(id: String): String {
    val bytes = id.toByteArray(Charsets.UTF_8)
    if (bytes.all { (it.toInt() and 0xFF) < 0x80 && it.toInt().toChar().isUnreserved() }) return id
    return buildString(bytes.size * 3) {
      for (byte in bytes) {
        val value = byte.toInt() and 0xFF
        val char = value.toChar()
        if (value < 0x80 && char.isUnreserved()) {
          append(char)
        } else {
          append('%')
          append(HEX[value shr 4])
          append(HEX[value and 0x0F])
        }
      }
    }
  }

  private fun Char.isUnreserved(): Boolean = this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9' || this == '-' || this == '_' || this == '.' || this == '~'

  private const val HEX = "0123456789ABCDEF"
}

/**
 * Wave C · L'esito di un invio a Pampa Store (`PampaPeople.send`, `sendToMyDevices`), gia' deciso per l'interfaccia: la
 * frase (IT/EN dalle risorse) e il tono della `FluidNotification`. Copre **tutti** i casi di [ShareResult], piu' l'errore
 * che non arriva dallo Store (un'eccezione del provider): nessun esito resta senza parole.
 */
enum class PeopleSendOutcome(
  @StringRes val devicesMessage: Int,
  @StringRes val personMessage: Int,
  val tone: FluidNotificationTone,
  val delivered: Boolean,
) {
  QUEUED(R.string.people_send_devices_queued, R.string.people_send_person_queued, FluidNotificationTone.Success, true),
  NOT_ALLOWED(R.string.people_send_not_allowed, R.string.people_send_not_allowed, FluidNotificationTone.Warning, false),
  NO_PEOPLE(R.string.people_send_no_people, R.string.people_send_no_people, FluidNotificationTone.Warning, false),
  SIGNED_OUT(R.string.people_send_signed_out, R.string.people_send_signed_out, FluidNotificationTone.Warning, false),
  UNKNOWN_PERSON(R.string.people_send_unknown_person, R.string.people_send_unknown_person, FluidNotificationTone.Error, false),
  FAILED(R.string.people_send_failed, R.string.people_send_failed, FluidNotificationTone.Error, false),
  ;

  companion object {
    /** L'esito di [result]; null (un'eccezione, niente risposta) e' [FAILED]. */
    fun of(result: ShareResult?): PeopleSendOutcome = when (result) {
      is ShareResult.Queued -> QUEUED
      ShareResult.NotAllowed -> NOT_ALLOWED
      ShareResult.NoPeople -> NO_PEOPLE
      ShareResult.SignedOut -> SIGNED_OUT
      ShareResult.UnknownPerson -> UNKNOWN_PERSON
      null -> FAILED
    }
  }
}

/** Dove va una voce scelta nella fila delle persone: decisione pura, provata in JVM. */
sealed interface PeopleShareTarget {
  val title: String

  /** «I tuoi dispositivi»: l'indirizzo F8.12 ([PampaPeople.sendToMyDevices]). */
  data class MyDevices(val address: String, override val title: String) : PeopleShareTarget

  /** Una persona o un gruppo: il link pubblico come [ShareKind.LINK] ([PampaPeople.send]). */
  data class Person(val to: String, val name: String, override val title: String, val url: String) : PeopleShareTarget
}

/** Le due chiamate allo Store, sostituibili nelle prove. */
interface PeopleSender {
  suspend fun toMyDevices(context: Context, address: String, title: String): ShareResult
  suspend fun toPerson(context: Context, to: String, kind: ShareKind, title: String, payload: String): ShareResult

  /** Pampa Store sul telefono, dal provider firmato (`engine-account`). */
  object Store : PeopleSender {
    override suspend fun toMyDevices(context: Context, address: String, title: String): ShareResult =
      PampaPeople.sendToMyDevices(context, address = address, title = title)

    override suspend fun toPerson(context: Context, to: String, kind: ShareKind, title: String, payload: String): ShareResult =
      PampaPeople.send(context, to, kind, title, payload)
  }
}

/**
 * Wave C · «Continua sull'altro dispositivo» e la fila delle persone del foglio di condivisione.
 *
 * - **I tuoi dispositivi** ricevono l'indirizzo F8.12 nativo (`pampanotes://note/<id>`, `pampanotes://session/<id>?at=<ms>`):
 *   sull'altro telefono o tablet si apre la nota, o la lezione al minuto in cui la si stava ascoltando, senza browser.
 *   Solo senza una nota (nessun id) si manda il link pubblico.
 * - **Una persona o un gruppo** ricevono il link pubblico della condivisione (`ShareKind.LINK`).
 * - **Registrazioni bloccata**: niente handoff ([allowed]); una nota di Registrazioni a una persona si manda solo dopo una
 *   conferma esplicita ([needsPersonalConfirm]).
 */
object PampaDeviceHandoff {

  /** Lo Store espone «I tuoi dispositivi»: solo allora si offre «Continua su un altro dispositivo» (niente rumore senza Store). */
  fun hasDevices(row: List<PeopleRowEntry>): Boolean = row.any { it.kind == PeopleRowKind.DEVICES }

  /** Si puo' mandare il contenuto altrove? Mai una nota o una sessione di Registrazioni mentre la sezione e' bloccata. */
  fun allowed(personal: Boolean, recordingsLocked: Boolean): Boolean = !(personal && recordingsLocked)

  /** Una nota di Registrazioni verso una persona o un gruppo chiede prima un si' esplicito. */
  fun needsPersonalConfirm(target: PeopleShareTarget, personal: Boolean): Boolean = personal && target is PeopleShareTarget.Person

  /**
   * La voce [entry] della fila per il link pubblico [linkUrl] della nota [noteId]: i propri dispositivi ricevono
   * l'indirizzo nativo, le persone il link pubblico.
   */
  fun targetFor(entry: PeopleRowEntry, noteId: String?, linkUrl: String, title: String): PeopleShareTarget = when (entry.kind) {
    PeopleRowKind.DEVICES -> PeopleShareTarget.MyDevices(
      address = noteId?.takeIf { it.isNotBlank() }?.let(PampaLinks::note) ?: linkUrl,
      title = title,
    )
    PeopleRowKind.PERSON, PeopleRowKind.GROUP -> PeopleShareTarget.Person(to = entry.id, name = entry.name, title = title, url = linkUrl)
  }

  /** Manda [target] dallo Store e traduce la risposta; un'eccezione del provider e' [PeopleSendOutcome.FAILED]. */
  suspend fun send(context: Context, target: PeopleShareTarget, sender: PeopleSender = PeopleSender.Store): PeopleSendOutcome {
    val result = try {
      when (target) {
        is PeopleShareTarget.MyDevices -> sender.toMyDevices(context, target.address, target.title)
        is PeopleShareTarget.Person -> sender.toPerson(context, target.to, ShareKind.LINK, target.title, target.url)
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Throwable) {
      null
    }
    return PeopleSendOutcome.of(result)
  }

  /** La frase da mostrare per [outcome] dopo un invio a [target], nella lingua delle risorse di [context]. */
  fun message(context: Context, target: PeopleShareTarget, outcome: PeopleSendOutcome): String = when (target) {
    is PeopleShareTarget.MyDevices -> context.getString(outcome.devicesMessage)
    is PeopleShareTarget.Person ->
      if (outcome == PeopleSendOutcome.QUEUED) context.getString(outcome.personMessage, target.name) else context.getString(outcome.personMessage)
  }
}

/**
 * «Continua su un altro dispositivo» di una pagina: [available] solo quando Pampa Store ha la voce «I tuoi dispositivi»
 * ([rememberPampaPeopleRow]), e [send] manda l'indirizzo e dice com'e' andata con una `FluidNotification`.
 */
@Stable
class PampaHandoffLauncher internal constructor(
  val available: Boolean,
  private val launch: (address: String, title: String) -> Unit,
) {
  fun send(address: String, title: String) {
    if (available) launch(address, title)
  }
}

@Composable
fun rememberPampaHandoff(sender: PeopleSender = PeopleSender.Store): PampaHandoffLauncher {
  val context = LocalContext.current
  val notifications = LocalFluidNotificationHostState.current
  val localScope = rememberCoroutineScope()
  val scope = LocalAppCoroutineScope.current ?: localScope
  val row = rememberPampaPeopleRow()
  val latestSender by rememberUpdatedState(sender)
  val available = PampaDeviceHandoff.hasDevices(row)
  return remember(available, context, notifications, scope) {
    PampaHandoffLauncher(available) { address, title ->
      val target = PeopleShareTarget.MyDevices(address = address, title = title)
      scope.launch(start = CoroutineStart.UNDISPATCHED) {
        val outcome = PampaDeviceHandoff.send(context, target, latestSender)
        notifications?.show(
          FluidNotification(
            id = "pampa-handoff-${java.util.UUID.randomUUID()}",
            title = "",
            message = PampaDeviceHandoff.message(context, target, outcome),
            tone = outcome.tone,
            replaceGroup = "pampa-handoff",
          ),
        )
      }
    }
  }
}
