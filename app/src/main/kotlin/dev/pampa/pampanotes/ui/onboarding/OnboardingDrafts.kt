package dev.pampa.pampanotes.ui.onboarding

import dev.pampa.pampanotes.core.settings.TranscriptionProviderId

/** Wave B · I servizi cloud di «Chi trascrive», nell'ordine del selettore. Il computer di casa non e' fra loro. */
val CloudTranscribers: List<TranscriptionProviderId> = listOf(
  TranscriptionProviderId.GROQ,
  TranscriptionProviderId.OPENROUTER,
  TranscriptionProviderId.MISTRAL,
)

/** Gli indirizzi e il token del computer di casa scritti nel primo avvio. */
data class EndpointDraft(val url: String, val remoteUrl: String, val token: String) {
  // Il token e' un segreto: non finisce in un log o in un messaggio di un test che fallisce.
  override fun toString(): String = "EndpointDraft(url=$url, remoteUrl=$remoteUrl, token=${if (token.isBlank()) "" else "***"})"
}

/** La chiave scritta per **un** servizio cloud: il servizio viaggia con la chiave, mai dedotto dopo. */
data class CloudKeyDraft(val provider: TranscriptionProviderId, val key: String) {
  override fun toString(): String = "CloudKeyDraft(provider=$provider, key=***)"
}

/** Wave B · Quello che il primo avvio deve ancora salvare dei campi di «Chi trascrive». */
data class OnboardingDrafts(val endpoint: EndpointDraft? = null, val cloudKey: CloudKeyDraft? = null) {
  val isEmpty: Boolean get() = endpoint == null && cloudKey == null
}

/**
 * Wave B · Che cosa salvare lasciando «Chi trascrive», secondo la scelta **mostrata** ([choice]):
 *
 * - **il computer**, solo con «Computer di casa», se non e' gia' collegato (riga con «Cambia») e se qualcosa e' cambiato
 *   rispetto a quello salvato (un token scritto conta sempre: quello salvato non si legge);
 * - **una chiave**, solo con «Servizio cloud», e solo quella del servizio scelto ([cloudProvider]), presa dalla sua bozza
 *   ([cloudKeys]): una chiave scritta per OpenRouter e poi lasciata li' passando a Groq non diventa mai la chiave di Groq,
 *   e con «Computer» o «Dopo» nessuna chiave si salva.
 *
 * Pura.
 */
fun onboardingDrafts(
  choice: TranscriberChoice,
  endpointLinked: Boolean,
  endpointUrl: String,
  endpointRemoteUrl: String,
  endpointToken: String,
  savedEndpointUrl: String,
  savedEndpointRemoteUrl: String,
  cloudProvider: TranscriptionProviderId,
  cloudKeys: Map<TranscriptionProviderId, String>,
): OnboardingDrafts {
  val endpoint = if (
    choice == TranscriberChoice.COMPUTER && !endpointLinked &&
    (endpointUrl != savedEndpointUrl || endpointRemoteUrl != savedEndpointRemoteUrl || endpointToken.isNotBlank())
  ) {
    EndpointDraft(endpointUrl, endpointRemoteUrl, endpointToken)
  } else {
    null
  }
  val key = cloudKeys[cloudProvider]
  val cloudKey = if (choice == TranscriberChoice.CLOUD && cloudProvider in CloudTranscribers && !key.isNullOrBlank()) {
    CloudKeyDraft(cloudProvider, key)
  } else {
    null
  }
  return OnboardingDrafts(endpoint, cloudKey)
}

/**
 * Wave B · Il servizio da scrivere nelle preferenze quando si tocca una scelta di «Chi trascrive», o `null` se va bene
 * quello che c'e' ([current]):
 *
 * - **Computer di casa**: il computer.
 * - **Servizio cloud**: venendo dal computer, il servizio cloud di prima ([beforeComputer]) o Groq; altrimenti resta.
 * - **Dopo**: se il computer era stato scelto qui ma non c'e' un indirizzo ([hasEndpoint] falso), si torna al servizio
 *   di prima — una preferenza «computer» senza nessun computer manderebbe ogni import ad aspettare un PC che non esiste,
 *   e alla prossima apertura il benvenuto mostrerebbe «Computer» come scelta fatta. Con un computer collegato resta.
 *
 * Pura.
 */
fun providerForChoice(
  choice: TranscriberChoice,
  current: TranscriptionProviderId,
  hasEndpoint: Boolean,
  beforeComputer: TranscriptionProviderId?,
): TranscriptionProviderId? {
  val fallback = beforeComputer?.takeIf { it in CloudTranscribers } ?: TranscriptionProviderId.GROQ
  return when (choice) {
    TranscriberChoice.COMPUTER -> TranscriptionProviderId.CUSTOM.takeIf { current != TranscriptionProviderId.CUSTOM }
    TranscriberChoice.CLOUD -> fallback.takeIf { current == TranscriptionProviderId.CUSTOM }
    TranscriberChoice.LATER -> fallback.takeIf { current == TranscriptionProviderId.CUSTOM && !hasEndpoint }
  }
}
