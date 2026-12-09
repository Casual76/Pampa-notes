package dev.pampa.pampanotes.core.transcription

import dev.pampa.pampanotes.core.audio.ChunkDecision
import dev.pampa.pampanotes.core.audio.ChunkEncoder
import dev.pampa.pampanotes.core.audio.ChunkPolicy
import dev.pampa.pampanotes.core.audio.ChunkPlan
import dev.pampa.pampanotes.core.audio.ChunkPlanner
import dev.pampa.pampanotes.core.audio.ChunkSpec
import dev.pampa.pampanotes.core.audio.PcmDecoder
import dev.pampa.pampanotes.core.db.AudioPartEntity
import dev.pampa.pampanotes.core.files.AppFiles
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * A che punto siamo, nelle parole che la notifica e la schermata Lavori mostrano.
 *
 * Gli indici sono da zero per le parti ([partIndex], come `forEachIndexed`) e da uno per i pezzi
 * ([chunkIndex], «pezzo 1 di 3»), come sono sempre stati. [overall] e' la barra dell'intera
 * sessione, gia' pesata ([ProgressScale]); null quando l'evento non la sposta.
 */
sealed interface TranscriptionProgress {
  val overall: Float?

  data class Preparing(
    val partIndex: Int,
    val partCount: Int,
    val fraction: Float,
    override val overall: Float? = null,
  ) : TranscriptionProgress

  data class Uploading(
    val chunkIndex: Int,
    val chunkCount: Int,
    val fraction: Float,
    val partIndex: Int = 0,
    val partCount: Int = 1,
    override val overall: Float? = null,
  ) : TranscriptionProgress

  /** Un pezzo finito: [chunkIndex] e' l'ultimo arrivato. */
  data class Transcribing(
    val chunkIndex: Int,
    val chunkCount: Int,
    val partIndex: Int = 0,
    val partCount: Int = 1,
    override val overall: Float? = null,
  ) : TranscriptionProgress

  /** Il computer di casa racconta cosa sta facendo col pezzo [chunkIndex] della parte [partIndex]. */
  data class Remote(
    val remote: RemoteProgress,
    val chunkIndex: Int,
    val chunkCount: Int,
    val partIndex: Int,
    val partCount: Int,
    override val overall: Float? = null,
  ) : TranscriptionProgress

  data class Waiting(val seconds: Int, val reason: String) : TranscriptionProgress {
    override val overall: Float? get() = null
  }

  data object Stitching : TranscriptionProgress {
    override val overall: Float get() = ProgressScale.MAX
  }
}

/**
 * La barra dell'intera sessione.
 *
 * Le parti pesano per durata: con una registrazione da un'ora e una da cinque minuti, finire la
 * seconda non e' «meta' fatto». Dentro una parte, se va tagliata, un decimo e' la decodifica e il
 * resto si divide fra i pezzi in parti uguali; dentro un pezzo una quota e' il caricamento
 * ([uploadShare]) e il resto il lavoro del servizio, che il computer di casa racconta in due
 * stadi: la trascrizione, che e' la parte lunga, e l'allineamento delle parole.
 *
 * Il massimo e' [MAX] e non 1: l'ultimo tratto e' salvare, e una barra piena con l'app che ancora
 * lavora e' una barra che mente.
 */
class ProgressScale(durationsMs: List<Long>, private val uploadShare: Float) {

  private val weights: List<Float> = run {
    val total = durationsMs.sumOf { it.coerceAtLeast(0) }
    if (durationsMs.isEmpty()) {
      emptyList()
    } else if (total <= 0) {
      // Durate sconosciute (righe arrivate dal sync senza metadati): tutte uguali.
      List(durationsMs.size) { 1f / durationsMs.size }
    } else {
      durationsMs.map { it.coerceAtLeast(0).toFloat() / total }
    }
  }

  /** La sessione intera, da una parte e da quanto di quella parte e' fatto. */
  fun overall(partIndex: Int, withinPart: Float): Float {
    if (weights.isEmpty()) return 0f
    val index = partIndex.coerceIn(0, weights.lastIndex)
    val before = weights.take(index).sum()
    return ((before + weights[index] * withinPart.coerceIn(0f, 1f)) * MAX).coerceIn(0f, MAX)
  }

  /** La decodifica di una parte che va tagliata. */
  fun preparing(fraction: Float): Float = PREPARE_SHARE * fraction.coerceIn(0f, 1f)

  /**
   * Un pezzo a meta': [chunkIndex] da uno, [withinChunk] quanto del pezzo e' fatto.
   * [chunked] dice se la parte e' stata tagliata, e quindi se c'e' la decodifica prima.
   */
  fun chunk(chunkIndex: Int, chunkCount: Int, withinChunk: Float, chunked: Boolean): Float {
    val count = chunkCount.coerceAtLeast(1)
    val done = (chunkIndex - 1).coerceIn(0, count)
    val share = (done + withinChunk.coerceIn(0f, 1f)) / count
    return if (chunked) PREPARE_SHARE + (1f - PREPARE_SHARE) * share else share
  }

  fun uploading(fraction: Float): Float = uploadShare * fraction.coerceIn(0f, 1f)

  /** Il lavoro del servizio, dopo il caricamento. */
  fun remote(progress: RemoteProgress): Float = uploadShare + (1f - uploadShare) * remoteFraction(progress)

  /**
   * Una parte che il computer di casa fa da se': i pezzi, se ce ne sono, li conta lui
   * ([RemoteProgress.chunk]); [byRef] toglie la quota del caricamento, che per un file preso
   * dall'archivio non c'e' — la barra parte dal lavoro del computer.
   */
  fun onComputer(progress: RemoteProgress, byRef: Boolean): Float {
    val upload = if (byRef) 0f else uploadShare
    val count = (progress.chunks ?: 1).coerceAtLeast(1)
    val done = ((progress.chunk ?: 1) - 1).coerceIn(0, count - 1)
    return upload + (1f - upload) * ((done + remoteFraction(progress)) / count)
  }

  companion object {
    const val MAX = 0.98f
    const val PREPARE_SHARE = 0.1f

    /** Groq risponde in secondi: il caricamento e' meta' dell'attesa. */
    const val GROQ_UPLOAD_SHARE = 0.5f

    /** Il computer di casa lavora minuti: il caricamento in casa ne e' una frazione piccola. */
    const val COMPUTER_UPLOAD_SHARE = 0.15f

    /**
     * Quanto del lavoro del computer e' la trascrizione, e quanto l'allineamento. Sulla scheda con
     * large-v3 la trascrizione e' quasi tutto; sul processore con un modello piccolo le due cose si
     * avvicinano (un minuto di lezione: sette secondi contro cinque). Tre quarti sta in mezzo.
     */
    const val TRANSCRIBE_SHARE = 0.75f

    fun remoteFraction(progress: RemoteProgress): Float = when (progress.stage) {
      RemoteStage.RECEIVED, RemoteStage.QUEUED, RemoteStage.DECODING, RemoteStage.DOWNLOADING_MODEL,
      RemoteStage.LOADING_MODEL, RemoteStage.FAILED -> 0f
      RemoteStage.TRANSCRIBING -> TRANSCRIBE_SHARE * progress.fraction
      RemoteStage.ALIGNING -> TRANSCRIBE_SHARE + (1f - TRANSCRIBE_SHARE) * progress.fraction
      // Le voci vengono dopo tutti i pezzi, sull'audio intero: la parte e' trascritta, e il passo di
      // adesso ha la sua barra. Riportare indietro quella della lezione sembrerebbe un passo indietro.
      RemoteStage.DIARIZING, RemoteStage.DONE -> 1f
    }
  }
}

/** Una parte trascritta, con i suoi segmenti gia' collocati nel tempo della parte. */
data class PartTranscript(
  val part: AudioPartEntity,
  val text: String,
  val segments: List<StitchedSegment>,
  val language: String?,
  val cloudSource: CloudPartText? = null,
  /** Il modello che il computer dice di aver usato per questa parte (`model_used`); null se non lo dice. */
  val modelUsed: String? = null,
) {
  /** Niente parole: una parte muta, o tutti i suoi pezzi muti. */
  val isEmpty: Boolean get() = segments.isEmpty() && text.isBlank()
}

/** Il risultato di una sessione intera: le parti in fila, con i tempi assoluti gia' fatti. */
data class SessionTranscript(
  val text: String,
  val segments: List<SessionSegment>,
  val language: String?,
  val model: String,
  val provider: String,
  /**
   * Le parti con dell'audio tornate senza nessuna parola mentre le altre il testo ce l'hanno. Prima
   * passavano in silenzio: la lezione si salvava, e il buco si scopriva ascoltando. Il lavoro se le
   * segna ([dev.pampa.pampanotes.core.repo.TranscribeOptions.emptyParts]) e la sessione lo dice.
   */
  val emptyPartIds: List<String> = emptyList(),
  /** Immutable source input for the post-save alignment/provenance integration. No credentials. */
  val sourceParts: List<CloudPartText> = emptyList(),
)

@kotlinx.serialization.Serializable
data class CloudPartText(val partId: String, val text: String, val language: String?,
  val audioSha256: String? = null, val responses: List<CloudResponseText>? = null,
  val provider: String? = null, val model: String? = null,
  /** False for legacy segment reconstruction: [text] is then presentation, not an original. */
  val exactTextKnown: Boolean = false)

/** Exact reported response and original audio window; null text/language mean missing evidence. */
@kotlinx.serialization.Serializable
data class CloudResponseText(val index: Int, val startMs: Long, val endMs: Long, val text: String?,
  val language: String?, val audioSha256: String? = null, val provider: String? = null, val model: String? = null)

data class SessionSegment(
  val partId: String,
  val indexInPart: Int,
  val partStartMs: Long,
  val partEndMs: Long,
  val sessionStartMs: Long,
  val sessionEndMs: Long,
  val text: String,
  val noSpeechProb: Float?,
  val avgLogProb: Float?,
  /**
   * Le parole, con i tempi **relativi all'inizio del segmento dentro la parte**.
   *
   * Relativi perche' e' quello che non cambia mai: riordinare le parti sposta i tempi di sessione,
   * e una parola salvata con il tempo assoluto andrebbe riscritta a ogni riordino. Vedi
   * [WordTimings.encode].
   */
  val wordsEncoded: String? = null,
  /** Vero quando le parole sono una stima e non un allineamento. La schermata lo dice. */
  val wordsEstimated: Boolean = false,
  /** La voce che lo dice, quando il computer le ha separate («chi parla»). */
  val speaker: String? = null,
)

/**
 * Da un elenco di file audio a una trascrizione sola.
 *
 * Il pezzo di codice che tiene insieme tutto il resto. Fa, in ordine: guarda se il file ci sta
 * intero, altrimenti lo decodifica e lo taglia nei silenzi; manda ogni pezzo; ricuce; incolla le
 * parti una dopo l'altra con i tempi assoluti.
 *
 * **Riprende da dove era rimasto.** Il risultato di ogni pezzo finisce su disco appena arriva, in
 * `filesDir/jobs/<id>/`. Una lezione da un'ora sono sei richieste e qualche minuto: se il sistema
 * ferma il processo a meta', ricominciare da capo vuol dire rifare richieste gia' pagate e far
 * aspettare di nuovo. Al riavvio i pezzi gia' fatti si rileggono dal disco e si saltano — solo se
 * sono del piano di adesso ([StoredChunks]): un pezzo di un altro piano al posto giusto e' un buco.
 */
@Singleton
class TranscriptionRunner internal constructor(
  private val files: AppFiles,
  private val fetcher: dev.pampa.pampanotes.core.archive.ArchiveFetcher,
  private val storage: TranscriptionWorkStorage,
) {
  @Inject constructor(files: AppFiles, fetcher: dev.pampa.pampanotes.core.archive.ArchiveFetcher) :
    this(files, fetcher, TranscriptionWorkStorage())

  /**
   * @param jobId la cartella di lavoro, e la chiave con cui si riprende.
   * @param archiveUploads col computer di casa che lavora da se': una registrazione caricata per
   *   trascriverla resta anche nel suo archivio (l'archivio acceso nelle impostazioni). Cosi' non
   *   sale due volte, una per la trascrizione e una per l'archivio.
   * @param onArchived il computer ha tenuto la parte: chi chiama la segna archiviata.
   * @param onPartial «il testo che arriva a pezzi»: quello che il computer di casa ha gia' finito,
   *   nel tempo della sessione ([PartialCollector]). Provvisorio, non si salva: vedi [PartialTranscripts].
   * @param onProgress chiamato spesso: la UI ci disegna sopra una barra.
   */
  suspend fun transcribeSession(
    jobId: String,
    parts: List<AudioPartEntity>,
    provider: TranscriptionProvider,
    request: TranscribeRequest,
    chunkMinutes: Int,
    archiveUploads: Boolean = false,
    onArchived: suspend (partId: String, at: Long) -> Unit = { _, _ -> },
    onPartial: (SessionPartial) -> Unit = {},
    beforeCloudUpload: suspend () -> Unit = {},
    onProgress: (TranscriptionProgress) -> Unit = {},
  ): SessionTranscript {
    require(parts.isNotEmpty()) { "una sessione senza parti non si trascrive" }
    val request = if (provider is CloudTranscriptionGuard) provider.prepareRequest(request.copy(cloudSessionId = parts.first().sessionId, cloudPartId = parts.first().id)) else request
    // Changed plans retain paid data. A switch to the companion uses an isolated subdirectory.
    val planSignature = StoredChunks.signature(provider.id, provider.capabilities, chunkMinutes) +
      // Groq's existing cache signature stays compatible; its model is now pinned in the job.
      if (provider.id == OpenRouterTranscriptionProvider.ID || provider.id == MistralTranscriptionProvider.ID) "|${request.model}" else ""
    // Sul computer anche «pulito»/«fedele»: un lavoro ripreso dopo che l'utente ha cambiato la scelta
    // non mescola parti pulite e parti fedeli nella stessa sessione. Il cloud resta com'era.
    val signature = planSignature + StoredChunks.modeSuffix(provider.id == OpenAiCompatProvider.ID, request.transcriptMode)
    val workDir = storage.prepare(files.jobDir(jobId), signature, request, provider.id != OpenAiCompatProvider.ID)
    if (provider.id != OpenAiCompatProvider.ID) {
      CloudWorkRecovery.prepare(workDir, parts, storage)
      if (storage.hasUncertainUpload(workDir)) throw UncertainCloudRequest()
    }
    val transcripts = mutableListOf<PartTranscript>()
    val sorted = parts.sortedBy { it.position }
    val scale = ProgressScale(
      durationsMs = sorted.map { it.durationMs },
      uploadShare = if (provider.id != OpenAiCompatProvider.ID) ProgressScale.GROQ_UPLOAD_SHARE else ProgressScale.COMPUTER_UPLOAD_SHARE,
    )
    // Una domanda per lavoro: il computer sa lavorare da se'? Se si', il telefono non decodifica e
    // non taglia niente, e una registrazione che il computer ha gia' non la scarica ne' la rimanda.
    val features = companionFeatures(provider)
    val computer = computerMode(provider, archiveUploads, features)
    // «Chi parla» si chiede solo a un computer che dichiara di saperlo fare, e solo sulla strada in
    // cui la parte va intera: sulla strada di sempre (Groq, un companion vecchio, un ospite) il campo
    // non parte, e i pezzi tagliati qui avrebbero comunque voci che non si riconoscono fra loro.
    // Lo stesso per modello, memoria e lotto (`job_*`): sono richieste a un computer che li conosce.
    // Pulito o fedele invece vale su tutte e due le strade, ospite compreso: basta che il computer
    // conosca il campo (companion 1.2.0); a Groq e a un companion di prima non parte mai.
    val transcriptMode = request.transcriptMode.takeIf { CompanionFeatures.TRANSCRIPT_MODE in features }
    val plain = request.copy(diarize = false, computer = null, transcriptMode = transcriptMode, cloudJobId = jobId)
    val onComputer = request.copy(
      diarize = request.diarize && computer?.diarize == true,
      computer = request.computer?.takeIf { computer?.jobOptions == true && !it.isEmpty },
      transcriptMode = transcriptMode,
    )
    // Il testo provvisorio della sessione, parte per parte, nel tempo della sessione.
    val partials = PartialCollector(sorted.map { SessionAssembler.Part(it.id, it.durationMs) })

    sorted.forEachIndexed { index, part ->
      currentCoroutineContext().ensureActive()
      val partDir = File(workDir, "part-${part.id}").also {
        if (!it.isDirectory && !it.mkdirs()) throw java.io.IOException("Cannot create transcription part directory")
      }
      computer?.let { mode ->
        transcribeOnComputer(part, index, parts.size, partDir, signature, mode, onComputer, scale, onArchived, onProgress, partials, onPartial)
          ?.let {
            transcripts += it
            return@forEachIndexed
          }
      }
      transcripts += transcribePart(
        part = part,
        partIndex = index,
        partCount = parts.size,
        workDir = partDir,
        signature = signature,
        provider = provider,
        request = (if (provider.id == OpenRouterTranscriptionProvider.ID) plain.copy(prompt = null) else plain)
          .copy(cloudPartId = part.id, cloudSessionId = part.sessionId),
        chunkMinutes = chunkMinutes,
        scale = scale,
        beforeCloudUpload = beforeCloudUpload,
        onProgress = onProgress,
      )
    }

    // Una parte muta in mezzo a una lezione e' una registrazione partita per sbaglio, non una
    // lezione fallita: si salta. Muta tutta, invece, non c'e' niente da salvare, e lo si dice.
    if (transcripts.all { it.isEmpty }) throw TranscriptionError.NoSpeech("il servizio non ha riconosciuto parole")

    onProgress(TranscriptionProgress.Stitching)
    return SessionAssembler.assemble(transcripts, provider.id, modelOf(transcripts, request.model))
      .copy(emptyPartIds = emptyParts(transcripts),
        language = if (provider.id == OpenAiCompatProvider.ID) transcripts.firstNotNullOfOrNull { it.language }
          else dev.pampa.pampanotes.core.alignment.CloudSources.reportedLanguage(transcripts.map { it.language }),
        sourceParts = if (provider.id == OpenAiCompatProvider.ID) emptyList()
          else transcripts.map { requireNotNull(it.cloudSource) })
  }

  /** Il computer di casa che lavora da se', per un lavoro: con cosa, e fino a quando. */
  private class ComputerMode(
    val companion: CompanionTranscription,
    /** Il tetto dei pezzi, che il computer applica da se' (`customMaxMinutes`). */
    val maxMinutes: Int?,
    /** Tenere nell'archivio del computer quello che si carica. */
    val archive: Boolean,
    /** Il computer sa separare le voci ([CompanionFeatures.DIARIZE]). */
    val diarize: Boolean = false,
    /** Il computer accetta modello, memoria e lotto per una richiesta sola ([CompanionFeatures.JOB_OPTIONS]). */
    val jobOptions: Boolean = false,
  ) {
    /**
     * Il computer ha detto che chi chiede e' un ospite: da li' in poi, per questo lavoro, la strada
     * di sempre. Chiederlo a ogni parte vorrebbe dire caricare ogni registrazione due volte.
     */
    @Volatile var ownerOnly = false
  }

  /**
   * Le [CompanionFeatures] del computer di casa, una domanda per lavoro (il provider le ricorda).
   * Vuote per Groq e per i servizi nel cloud: li' non si chiede niente.
   */
  private suspend fun companionFeatures(provider: TranscriptionProvider): Set<String> {
    if (provider.id != OpenAiCompatProvider.ID) return emptySet()
    return (provider as? CompanionTranscription)?.features().orEmpty()
  }

  /**
   * Null quando il computer non sa lavorare da se' — un companion vecchio, un altro server
   * compatibile OpenAI, Groq — e allora si fa tutto come prima. Con un tetto ai pezzi serve anche
   * che il computer sappia dividere: se non lo sa, il tetto lo applica il telefono, come prima.
   */
  private suspend fun computerMode(provider: TranscriptionProvider, archiveUploads: Boolean, features: Set<String>): ComputerMode? {
    if (provider.id != OpenAiCompatProvider.ID) return null
    val companion = provider as? CompanionTranscription ?: return null
    if (CompanionFeatures.BY_REF !in features) return null
    val maxMinutes = provider.capabilities.maxChunkMinutes
    if (maxMinutes != null && CompanionFeatures.SERVER_CHUNKS !in features) return null
    return ComputerMode(
      companion, maxMinutes, archiveUploads && CompanionFeatures.ARCHIVE_UPLOAD in features,
      diarize = CompanionFeatures.DIARIZE in features,
      jobOptions = CompanionFeatures.JOB_OPTIONS in features,
    )
  }

  /**
   * Una parte fatta dal computer di casa da se': il telefono non decodifica e non taglia niente.
   *
   * 1. Se il computer ce l'ha gia' (`archivedAt > 0`) gli si dice quale, per impronta, e non si
   *    scarica niente: prima il telefono la prendeva dal PC per rimandargliela.
   * 2. Se non ce l'ha (o dice di non averla piu') e il file e' qui, si carica, e il computer la
   *    tiene nel suo archivio se l'archivio e' acceso: non salira' una seconda volta.
   * 3. Se non e' ne' qui ne' sul computer, non c'e' niente da trascrivere, e lo si dice.
   *
   * @return null quando la parte va per la strada di sempre: chi chiede e' un ospite, oppure non c'e'
   *   un'impronta con cui chiederla, oppure il file non e' qui e il computer non l'ha mai avuto —
   *   e allora l'errore lo da' la strada di sempre, con le sue parole.
   */
  private suspend fun transcribeOnComputer(
    part: AudioPartEntity,
    partIndex: Int,
    partCount: Int,
    workDir: File,
    signature: String,
    mode: ComputerMode,
    request: TranscribeRequest,
    scale: ProgressScale,
    onArchived: suspend (partId: String, at: Long) -> Unit,
    onProgress: (TranscriptionProgress) -> Unit,
    partials: PartialCollector,
    onPartial: (SessionPartial) -> Unit,
  ): PartTranscript? {
    if (mode.ownerOnly) return null
    val spec = ChunkSpec(0, 0, part.durationMs)
    val stored = computerFile(workDir)

    fun finished(chunks: Int) = onProgress(
      TranscriptionProgress.Transcribing(chunks, chunks, partIndex, partCount, scale.overall(partIndex, 1f)),
    )

    fun transcript(chunk: ChunkTranscript, language: String?, modelUsed: String? = null): PartTranscript {
      // Il computer ha gia' passato la lezione dal suo filtro, che l'audio lo sente: qui si tolgono
      // i giri e i titoli di coda, non le eco del vocabolario ([TranscriptStitcher.stitchFromComputer]).
      val stitched = TranscriptStitcher.stitchFromComputer(chunk)
      return PartTranscript(part, stitched.text, stitched.segments, language, modelUsed = modelUsed)
    }

    /**
     * La parte e' finita: il suo testo resta «in arrivo» finche' la sessione non si salva, se la
     * sessione ha ancora parti da fare o se di questa si vedevano gia' i pezzi. L'ultima parte di una
     * sessione che non aveva mostrato niente no: il salvataggio e' questione di un attimo, e il
     * blocco comparirebbe per sparire subito.
     */
    fun shown(transcript: PartTranscript): PartTranscript {
      if (partIndex < partCount - 1 || !partials.isEmpty) {
        runCatching { onPartial(partials.complete(part.id, partIndex, transcript.segments)) }
      }
      return transcript
    }

    // Il testo dei pezzi gia' finiti, se il computer lo sa dare: nel tempo della sessione.
    val pieces: (RemotePartial) -> Unit = { partial ->
      runCatching { onPartial(partials.offer(part.id, partIndex, partial)) }
    }

    // Gia' fatta in un giro precedente: si rilegge e si va avanti.
    readStored(stored, spec, signature)?.let {
      finished(1)
      // Il modello che il computer aveva detto, salvato col pezzo: una ripresa non lo perde.
      return shown(transcript(it, request.language, it.sourceModel))
    }

    // Il computer racconta i suoi pezzi da se': sono quelli che la frase deve dire.
    fun remote(byRef: Boolean): (RemoteProgress) -> Unit = { remote ->
      onProgress(
        TranscriptionProgress.Remote(
          remote, remote.chunk ?: 1, remote.chunks ?: 1, partIndex, partCount,
          scale.overall(partIndex, scale.onComputer(remote, byRef)),
        ),
      )
    }
    val uploading: (UploadProgress) -> Unit = { progress ->
      onProgress(
        TranscriptionProgress.Uploading(
          1, 1, progress.fraction, partIndex, partCount,
          scale.overall(partIndex, scale.uploading(progress.fraction)),
        ),
      )
    }

    val source = files.audioFile(part.fileName)
    val sha = part.sha256.trim().lowercase().takeIf { it.isNotEmpty() }
    val result = try {
      var answer: TranscriptResult? = null
      if (part.archivedAt > 0 && sha != null) {
        // Niente da caricare: la barra parte dal lavoro del computer, e la fase lo dice subito.
        onProgress(
          TranscriptionProgress.Remote(RemoteProgress(RemoteStage.RECEIVED), 1, 1, partIndex, partCount, scale.overall(partIndex, 0f)),
        )
        answer = try {
          withRetry(waitingReporter(onProgress)) {
            mode.companion.transcribeByRef(sha, request, mode.maxMinutes, onPartial = pieces, onRemote = remote(byRef = true))
          }
        } catch (missing: TranscriptionError.BlobMissing) {
          // La riga dice archiviata, il computer dice di no (un archivio rifatto, un altro PC): se il
          // file e' qui si carica; se non e' neanche qui, non e' da nessuna parte.
          if (!source.exists()) {
            throw TranscriptionError.Decode("«${part.originalName}» non e' su questo dispositivo, e il computer di casa non ce l'ha piu'")
          }
          null
        }
      }
      answer ?: run {
        if (!source.exists()) return null
        withRetry(waitingReporter(onProgress)) {
          mode.companion.transcribeUpload(
            file = source,
            mime = part.mime,
            request = request,
            upload = CompanionUpload(sha, part.originalName, mode.archive && sha != null, mode.maxMinutes),
            onProgress = uploading,
            onRemote = remote(byRef = false),
            onPartial = pieces,
          )
        }
      }
    } catch (guest: TranscriptionError.OwnerOnly) {
      mode.ownerOnly = true
      return null
    } catch (silent: TranscriptionError.NoSpeech) {
      // Come sulla strada di sempre: una parte muta e' una parte vuota, non una lezione fallita. Ma
      // non si mette da parte: un vuoto riletto al giro dopo non chiede piu' niente a nessuno, e se
      // il vuoto era un guasto del computer resterebbe per sempre.
      finished(1)
      return PartTranscript(part, "", emptyList(), null)
    }

    // Il computer l'ha tenuta: e' archiviata adesso, e l'archivio non la rimandera'. Un errore qui
    // non tocca la trascrizione, che e' gia' arrivata: al peggio l'archivio la manda un'altra volta,
    // e il computer risponde che ce l'ha gia'.
    if (result.archived && part.archivedAt <= 0) {
      try {
        onArchived(part.id, System.currentTimeMillis())
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (ignored: Exception) {
        Unit
      }
    }

    // Chi ha trascritto davvero (companion 1.2.0): Cohere, o Whisper come ripiego e perche'. Il
    // modello finisce nella trascrizione ([modelOf]); motore, ripiego e modo non hanno un posto nel
    // database, e restano nel registro.
    if (result.engineUsed != null || result.fallback != null) {
      android.util.Log.i(
        "TranscriptionRunner",
        "parte ${part.id}: motore ${result.engineUsed ?: "?"}, modello ${result.modelUsed ?: "?"}" +
          (result.fallback?.let { ", ripiego ($it)" } ?: "") + (result.transcriptMode?.let { ", testo $it" } ?: ""),
      )
    }

    val chunk = ChunkTranscript(spec, result.segments, sourceModel = result.modelUsed)
    // Senza segmenti non c'e' niente che valga la pena rileggere (il testo nudo non si salva).
    if (chunk.segments.isNotEmpty()) writeStored(stored, chunk, signature)
    finished(result.serverChunks ?: 1)
    // Un server che risponde col solo testo, senza segmenti: mezzo risultato vale piu' di niente.
    // Solo senza segmenti, pero': se c'erano e le difese li hanno tolti tutti, il testo del server
    // e' quello stesso «Grazie.» inventato, e rimetterlo vorrebbe dire rimettere l'allucinazione.
    return shown(
      transcript(chunk, result.language, result.modelUsed).let {
        if (it.text.isBlank() && result.segments.isEmpty()) it.copy(text = result.text.trim()) else it
      },
    )
  }

  private suspend fun transcribePart(
    part: AudioPartEntity,
    partIndex: Int,
    partCount: Int,
    workDir: File,
    signature: String,
    provider: TranscriptionProvider,
    request: TranscribeRequest,
    chunkMinutes: Int,
    scale: ProgressScale,
    beforeCloudUpload: suspend () -> Unit,
    onProgress: (TranscriptionProgress) -> Unit,
  ): PartTranscript {
    val source = files.audioFile(part.fileName)
    val cloud = provider.id != OpenAiCompatProvider.ID
    val savedInput = if (cloud) storage.identity(workDir) else null
    if (savedInput != null && (savedInput.partId != part.id || savedInput.durationMs != part.durationMs))
      throw RetainedCloudWorkChanged("Transcription input placement changed; paid results retained")
    val existing = workDir.listFiles() ?: throw java.io.IOException("Cannot inspect saved transcription part")
    val hasPaidData = existing.any { it.name.startsWith("whole.json") || it.name.startsWith("chunk-") || it.name == "plan.json" || it.name == "audio.pcm" || it.name.endsWith(".pending") || it.name.endsWith(".tmp") }
    // Legacy paid results remain usable, but cannot acquire evidence from a retry's input.
    var input = savedInput
    fun checkedInput(): String? {
      if (!cloud) return null
      if (input == null && hasPaidData) throw RetainedCloudWorkChanged("Unknown cached audio identity; paid results retained, no automatic retranscription")
      val hash = dev.pampa.pampanotes.core.alignment.AlignmentProtocol.sha256(source)
      if (dev.pampa.pampanotes.core.alignment.AlignmentProtocol.validHash(part.sha256) && part.sha256 != hash)
        throw RetainedCloudWorkChanged("Transcription audio does not match its saved hash")
      if (input != null && input!!.sha256 != hash)
        throw RetainedCloudWorkChanged("Original transcription audio changed; paid results retained")
      if (input == null) {
        input = TranscriptionWorkStorage.Input(part.id, hash, part.durationMs)
        storage.recordInput(workDir, input!!)
      }
      return hash
    }
    fun assembled(stitched: StitchedTranscript, chunks: List<ChunkTranscript>): PartTranscript {
      val language = if (cloud) dev.pampa.pampanotes.core.alignment.CloudSources.reportedLanguage(
        chunks.map { chunk -> chunk.language.takeIf { chunk.reportedLanguageKnown } }) else chunks.firstNotNullOfOrNull { it.language } ?: request.language
      val hash = chunks.map { it.audioSha256 }.distinct().singleOrNull()
      val evidence = if (!cloud) null else CloudPartText(part.id, stitched.text, language, hash,
        chunks.sortedBy { it.spec.index }.map { chunk -> CloudResponseText(chunk.spec.index, chunk.spec.startMs, chunk.spec.endMs,
          chunk.sourceText, chunk.language.takeIf { chunk.reportedLanguageKnown }, chunk.audioSha256, chunk.sourceProvider, chunk.sourceModel) },
        provider = chunks.map { it.sourceProvider }.distinct().singleOrNull(),
        model = chunks.map { it.sourceModel }.distinct().singleOrNull(),
        exactTextKnown = chunks.all { it.sourceText != null })
      // Sul computer (strada di sempre, o un ospite) il modello e' quello che il computer ha detto di aver
      // usato: con Cohere di serie e Whisper di ripiego non e' detto che sia quello chiesto.
      val used = if (cloud) null else chunks.mapNotNull { it.sourceModel }.distinct().joinToString(", ").ifEmpty { null }
      return PartTranscript(part, stitched.text, stitched.segments, language, evidence, modelUsed = used)
    }
    if (!source.exists()) {
      // Relay first, then any durable companion copy. A temporary transfer never sets archivedAt.
      onProgress(TranscriptionProgress.Preparing(partIndex, partCount, 0f, scale.overall(partIndex, 0f)))
      runCatching { fetcher.fetchPart(part) }.getOrElse {
        if (it is kotlinx.coroutines.CancellationException) throw it
        throw TranscriptionError.Decode("Non riesco a recuperare «${part.originalName}» su questo dispositivo: ${it.message}")
      }
    }

    val decision = chunkDecision(provider.capabilities, source.name, source.length(), part.durationMs, chunkMinutes)
    val chunked = decision != ChunkDecision.Whole

    // Gli eventi di un pezzo, con la barra della sessione gia' fatta: il pezzo sa solo quanto di se'
    // e' fatto, la scala sa quanto pesa lui dentro la parte e la parte dentro la sessione.
    fun overall(chunkIndex: Int, chunkCount: Int, withinChunk: Float) =
      scale.overall(partIndex, scale.chunk(chunkIndex, chunkCount, withinChunk, chunked))

    fun uploading(chunkIndex: Int, chunkCount: Int): (UploadProgress) -> Unit = { progress ->
      onProgress(
        TranscriptionProgress.Uploading(
          chunkIndex, chunkCount, progress.fraction, partIndex, partCount,
          overall(chunkIndex, chunkCount, scale.uploading(progress.fraction)),
        ),
      )
    }

    fun remote(chunkIndex: Int, chunkCount: Int): (RemoteProgress) -> Unit = { remote ->
      onProgress(
        TranscriptionProgress.Remote(
          remote, chunkIndex, chunkCount, partIndex, partCount,
          overall(chunkIndex, chunkCount, scale.remote(remote)),
        ),
      )
    }

    fun finished(chunkIndex: Int, chunkCount: Int) = onProgress(
      TranscriptionProgress.Transcribing(chunkIndex, chunkCount, partIndex, partCount, overall(chunkIndex, chunkCount, 1f)),
    )

    // La via breve: il file ci sta intero. Niente decodifica, niente ricodifica, niente cuciture —
    // ed e' anche l'unica che conserva la qualita' originale dell'audio.
    if (!chunked) {
      val spec = ChunkSpec(0, 0, part.durationMs)
      val cached = File(workDir, "whole.json")
      val chunk = readStored(cached, spec, signature) ?: run {
        val hash = checkedInput()
        upload(cached, provider, beforeCloudUpload, persist = { result ->
          ChunkTranscript(spec, result.segments, result.text.takeIf { result.segments.isEmpty() }.orEmpty(),
            sourceText = result.text.takeIf { cloud }, language = result.language,
            audioSha256 = hash?.takeIf { runCatching { dev.pampa.pampanotes.core.alignment.AlignmentProtocol.sha256(source) }.getOrNull() == it }, reportedLanguageKnown = cloud,
            sourceProvider = provider.id.takeIf { cloud }, sourceModel = if (cloud) request.model else result.modelUsed)
            .also { writeStored(cached, it, signature); if (cloud) storage.finishUpload(cached) }
        }) {
            sendWithRetry(provider, source, part.mime, request.copy(cloudDurationMs = part.durationMs), waitingReporter(onProgress), remote(1, 1), uploading(1, 1))
        }
      }
      finished(1, 1)
      val stitched = if (provider.id == OpenAiCompatProvider.ID) TranscriptStitcher.stitch(listOf(chunk), request.prompt)
        else TranscriptStitcher.stitchCloud(listOf(chunk))
      return assembled(stitched, listOf(chunk))
    }

    val pcm = File(workDir, "audio.pcm")
    // I pezzi si ricontano sulla durata vera, quella del PCM decodificato: la durata della riga puo'
    // mancare (0) o essere quella stimata dal contenitore, e un conto sbagliato qui e' un pezzo che
    // sfora il limite di Groq.
    val savedPlan = File(workDir, "plan.json").takeIf { it.exists() }?.let {
      StoredChunks.decodePlan(it.readText()) ?: throw java.io.IOException("Invalid transcription chunk plan; paid results retained")
    }
    if (cloud && savedPlan == null && existing.any { it.name.startsWith("chunk-") && it.name.endsWith(".json") })
      throw java.io.IOException("Missing paid transcription chunk plan; cached results retained")
    // A complete cache needs neither current bytes nor PCM, and keeps its original identity.
    if (savedPlan != null) {
      val cached = savedPlan.map { readStoredChunk(workDir, it, signature) }
      if (cached.all { it != null }) {
        val chunks = cached.filterNotNull()
        val stitched = if (cloud) TranscriptStitcher.stitchCloud(chunks) else TranscriptStitcher.stitch(chunks, request.prompt)
        return assembled(stitched, chunks)
      }
    }
    val hash = checkedInput()
    val plan = preparePlan(source, pcm, workDir, { totalMs -> piecesFor(provider.capabilities, totalMs, chunkMinutes) },
      cloud = provider.id != OpenAiCompatProvider.ID) { fraction ->
      onProgress(
        TranscriptionProgress.Preparing(partIndex, partCount, fraction, scale.overall(partIndex, scale.preparing(fraction))),
      )
    }

    val chunkTranscripts = mutableListOf<ChunkTranscript>()
    val chunkCount = plan.chunks.size
    plan.chunks.forEach { spec ->
      currentCoroutineContext().ensureActive()
      val chunkIndex = spec.index + 1

      // Gia' fatto in un giro precedente: si rilegge e si va avanti.
      readStoredChunk(workDir, spec, signature)?.let {
        chunkTranscripts += it
        finished(chunkIndex, chunkCount)
        return@forEach
      }

      val encoded = ChunkEncoder.encode(pcm, PcmDecoder.TARGET_SAMPLE_RATE, spec, workDir)
      try {
        if (cloud) {
          checkedInput()
        }
        val chunk = upload(chunkFile(workDir, spec.index), provider, beforeCloudUpload, persist = { result ->
          ChunkTranscript(spec, result.segments, result.text.takeIf { result.segments.isEmpty() }.orEmpty(),
            sourceText = result.text.takeIf { cloud }, language = result.language,
            audioSha256 = hash, reportedLanguageKnown = cloud,
            sourceProvider = provider.id.takeIf { cloud }, sourceModel = if (cloud) request.model else result.modelUsed)
            .also { writeStoredChunk(workDir, it, signature); if (cloud) storage.finishUpload(chunkFile(workDir, spec.index)) }
        }) {
            sendWithRetry(
              provider, encoded.file, encoded.mime, request.copy(cloudDurationMs = spec.endMs - spec.startMs), waitingReporter(onProgress),
              remote(chunkIndex, chunkCount), uploading(chunkIndex, chunkCount),
            )
        }
        finished(chunkIndex, chunkCount)
        chunkTranscripts += chunk
      } finally {
        encoded.file.delete()
      }
    }

    // Il PCM non serve piu': su un'ora sono centoquindici megabyte che non hanno motivo di restare.
    pcm.delete()

    val stitched = if (provider.id == OpenAiCompatProvider.ID) TranscriptStitcher.stitch(chunkTranscripts, request.prompt)
      else TranscriptStitcher.stitchCloud(chunkTranscripts)
    return assembled(stitched, chunkTranscripts)
  }

  private suspend fun <T : Any> upload(resultFile: File, provider: TranscriptionProvider,
    beforeCloudUpload: suspend () -> Unit, persist: (TranscriptResult) -> T, send: suspend () -> TranscriptResult): T {
    suspend fun response() = try { send() } catch (_: TranscriptionError.NoSpeech) {
      TranscriptResult("", emptyList(), null, null)
    }
    if (provider.id == OpenAiCompatProvider.ID) return persist(response())
    var saved: T? = null
    val context = CloudUploadContext(storage.beginUpload(resultFile), provider.id, beforeCloudUpload,
      persistBody = { storage.write(File(resultFile.path + ".received"), it.toString()) }) { saved = persist(it) }
    try {
      kotlinx.coroutines.withContext(context) { context.received(response()) }
      return checkNotNull(saved)
    } catch (error: Throwable) {
      context.refusedBeforeDispatch(error)
      if (error !is kotlinx.coroutines.CancellationException && storage.hasUncertainUploadFor(resultFile))
        throw UncertainCloudRequest(error)
      throw error
    }
  }

  /** Decodifica e pianifica, oppure rilegge il piano di un tentativo precedente. */
  private fun preparePlan(
    source: File,
    pcm: File,
    workDir: File,
    piecesFor: (totalMs: Long) -> Int,
    cloud: Boolean = false,
    onProgress: (Float) -> Unit,
  ): ChunkPlan {
    val planFile = File(workDir, "plan.json")
    val stored = if (planFile.exists()) StoredChunks.decodePlan(planFile.readText())
      ?: throw java.io.IOException("Invalid saved transcription plan; paid results retained") else null
    // Cloud partial resumes regenerate derived PCM from the verified original, never trust
    // unbound scratch bytes. Completed paid response files are still reused unchanged.
    if (!cloud && pcm.exists() && pcm.length() > 0 && stored != null) {
        onProgress(1f)
        return ChunkPlan(chunks = stored, overlapMs = ChunkPlanner.DEFAULT_OVERLAP_MS, totalDurationMs = stored.last().endMs)
    }

    val decoded = PcmDecoder.decodeToPcm(source, pcm, onProgress)
    val totalMs = decoded.frameEnergies.size * decoded.frameMs
    if (stored != null) {
      if (stored.last().endMs != totalMs) throw java.io.IOException("Decoded audio no longer matches saved transcription plan")
      return ChunkPlan(chunks = stored, overlapMs = ChunkPlanner.DEFAULT_OVERLAP_MS, totalDurationMs = totalMs)
    }
    val plan = ChunkPlanner.planEqual(
      frameEnergies = decoded.frameEnergies,
      frameMs = decoded.frameMs,
      pieces = piecesFor(totalMs),
      overlapMs = if (cloud) 0 else ChunkPlanner.DEFAULT_OVERLAP_MS,
    )
    storage.write(planFile, StoredChunks.encodePlan(plan.chunks))
    return plan
  }

  /** Cloud calls run once: 429 yields to the durable queue; uncertain paid calls never loop.
   * Companion transient failures retain their existing bounded retry behavior. */
  private suspend fun sendWithRetry(
    provider: TranscriptionProvider,
    file: File,
    mime: String,
    request: TranscribeRequest,
    onWaiting: (seconds: Int) -> Unit,
    onRemote: (RemoteProgress) -> Unit,
    onProgress: (UploadProgress) -> Unit,
  ): TranscriptResult = if (provider.id != OpenAiCompatProvider.ID) provider.transcribe(file, mime, request, onProgress, onRemote)
    else withRetry(onWaiting) { provider.transcribe(file, mime, request, onProgress, onRemote) }

  private suspend fun withRetry(onWaiting: (seconds: Int) -> Unit, yieldRateLimit: Boolean = false, send: suspend () -> TranscriptResult): TranscriptResult {
    var attempt = 0
    while (true) {
      currentCoroutineContext().ensureActive()
      try {
        return send()
      } catch (error: Throwable) {
        // Una cancellazione resta una cancellazione: tradotta in un errore, il worker la scambiava
        // per un guasto e segnava fallito un lavoro che l'utente — o il sistema — aveva fermato.
        if (error is kotlinx.coroutines.CancellationException) throw error
        val mapped = TranscriptionError.from(error)
        if (yieldRateLimit && mapped is TranscriptionError.RateLimited) throw mapped
        attempt++
        if (!mapped.retryable || attempt > MAX_ATTEMPTS) throw mapped
        // Un limite che chiede ore non si aspetta qui dentro, con il worker in primo piano e la
        // notifica accesa: esce, e la coda rimette il lavoro in fila per quell'ora.
        if (mapped is TranscriptionError.RateLimited && exceedsWaitCap(mapped)) throw mapped
        val wait = backoffMillis(mapped, attempt)
        if (mapped is TranscriptionError.RateLimited) onWaiting(((wait + 999) / 1000).toInt())
        delay(wait)
      }
    }
  }

  private fun waitingReporter(onProgress: (TranscriptionProgress) -> Unit): (Int) -> Unit = { seconds ->
    onProgress(TranscriptionProgress.Waiting(seconds, "rate_limit"))
  }

  /** Quanto aspettare prima del tentativo numero [attempt]. */
  fun backoffMillis(error: TranscriptionError, attempt: Int): Long {
    if (error is TranscriptionError.RateLimited) {
      val asked = error.retryAfterSec?.times(1000)?.toLong()
      // Quando il server dice quanto aspettare si obbedisce, ma con un tetto: certi limiti
      // giornalieri rispondono "riprova fra sei ore", e un lavoro che dorme sei ore e' un lavoro
      // che l'utente crede rotto.
      if (asked != null) return asked.coerceIn(1_000L, MAX_RATE_LIMIT_WAIT_MS)
    }
    return (BASE_BACKOFF_MS shl (attempt - 1)).coerceAtMost(MAX_BACKOFF_MS)
  }

  private fun chunkFile(workDir: File, index: Int) = File(workDir, "chunk-$index.json")

  /**
   * Il risultato di una parte fatta dal computer da se'. Un nome suo e non `chunk-0.json`: un
   * tentativo precedente sulla strada di sempre puo' aver lasciato li' il primo pezzo, che non e'
   * la parte intera.
   */
  private fun computerFile(workDir: File) = File(workDir, "computer.json")

  /** Il pezzo gia' fatto in un giro precedente, se e' proprio questo pezzo di questo piano. */
  private fun readStoredChunk(workDir: File, spec: ChunkSpec, signature: String): ChunkTranscript? =
    readStored(chunkFile(workDir, spec.index), spec, signature)

  private fun readStored(file: File, spec: ChunkSpec, signature: String): ChunkTranscript? {
    if (!file.exists()) return null
    val text = file.readText()
    return StoredChunks.decode(text, spec, signature)
      ?: throw java.io.IOException("Invalid or incompatible paid transcription cache; original retained")
  }

  private fun writeStoredChunk(workDir: File, chunk: ChunkTranscript, signature: String) =
    writeStored(chunkFile(workDir, chunk.spec.index), chunk, signature)

  private fun writeStored(file: File, chunk: ChunkTranscript, signature: String) {
    // A successful paid chunk must be durable before another chunk can be billed.
    storage.write(file, StoredChunks.encode(chunk, signature))
  }

  /** Retain paid responses and uncertain intents on every interruption, including cancellation. */
  fun cleanUp(jobId: String) = cleanUp(jobId, completed = false)

  fun cleanUp(jobId: String, completed: Boolean) {
    runCatching {
      val directory = File(files.jobs, jobId)
      if (completed) directory.deleteRecursively() else storage.cleanUp(directory)
    }
  }

  companion object {
    const val MAX_ATTEMPTS = 5

    /**
     * Sotto questa durata una registrazione tornata muta e' partita per sbaglio (una tasca, un
     * «registra» toccato due volte): non vale un avviso. Sopra, in mezzo a parti che parlano, e' un
     * buco da dire.
     */
    const val EMPTY_PART_NOTICE_MS = 30_000L

    /**
     * Le parti con dell'audio che sono tornate senza parole, quando le altre ne hanno. Una durata
     * sconosciuta (0: una riga arrivata dal sync senza metadati) conta: meglio un avviso di troppo.
     */
    fun emptyParts(transcripts: List<PartTranscript>): List<String> {
      if (transcripts.all { it.isEmpty }) return emptyList()
      return transcripts
        .filter { it.isEmpty && (it.part.durationMs <= 0 || it.part.durationMs >= EMPTY_PART_NOTICE_MS) }
        .map { it.part.id }
    }

    /**
     * Il modello da scrivere nella trascrizione: quello che il computer dice di aver usato
     * (`model_used`) — con Cohere di serie e Whisper di ripiego non e' detto che sia quello chiesto —,
     * e se le parti ne hanno usati di diversi tutti, nell'ordine, separati da una virgola. Senza
     * nessuna risposta che lo dica, quello della richiesta, come prima.
     */
    fun modelOf(transcripts: List<PartTranscript>, requested: String): String =
      transcripts.mapNotNull { it.modelUsed }.distinct().joinToString(", ").ifEmpty { requested }

    const val BASE_BACKOFF_MS = 2_000L
    const val MAX_BACKOFF_MS = 32_000L

    /** Un'attesa piu' lunga di questa non si fa qui: il lavoro torna in coda per l'ora giusta. */
    const val MAX_RATE_LIMIT_WAIT_MS = 90_000L

    /** Il limite chiede di aspettare piu' di quanto si aspetti dentro un lavoro. */
    fun exceedsWaitCap(error: TranscriptionError.RateLimited): Boolean =
      (error.retryAfterSec ?: 0.0) * 1000 > MAX_RATE_LIMIT_WAIT_MS

    /**
     * Intero, o in quanti pezzi uguali: la regola sta in [ChunkPolicy], qui si sceglie coi numeri
     * di quale servizio.
     *
     * Intero sempre quando il servizio non vuole pezzi (il computer di casa senza tetto). Il tetto
     * lo dice il servizio se ne ha uno suo ([TranscriptionCapabilities.maxChunkMinutes], il computer
     * di casa con un tetto: tolleranza di dieci minuti, perche' li' sforare costa solo tempo),
     * altrimenti le impostazioni di Groq ([groqChunkMinutes], tolleranza di due e il limite di byte).
     */
    fun chunkDecision(
      capabilities: TranscriptionCapabilities,
      fileName: String,
      sizeBytes: Long,
      durationMs: Long,
      groqChunkMinutes: Int,
    ): ChunkDecision {
      if (!capabilities.needsChunking) return ChunkDecision.Whole
      val computer = capabilities.maxChunkMinutes != null
      val capMs = (capabilities.maxChunkMinutes ?: groqChunkMinutes).coerceAtLeast(1) * 60_000L
      return ChunkPolicy.decide(
        durationMs = durationMs,
        sizeBytes = sizeBytes,
        capMs = capMs,
        toleranceMs = capabilities.chunkToleranceMs ?: if (computer) ChunkPolicy.COMPUTER_TOLERANCE_MS else ChunkPolicy.GROQ_TOLERANCE_MS,
        maxUploadBytes = capabilities.maxUploadBytes,
        acceptedAsIs = capabilities.acceptsAsIs(fileName),
      )
    }

    /**
     * In quanti pezzi va un audio gia' decodificato, lungo [totalMs]. E' sempre una ricodifica: il
     * peso che conta e' quello dei pezzi ricodificati, che [ChunkPolicy] stima dalla durata.
     */
    fun piecesFor(capabilities: TranscriptionCapabilities, totalMs: Long, groqChunkMinutes: Int): Int {
      val computer = capabilities.maxChunkMinutes != null
      val capMs = (capabilities.maxChunkMinutes ?: groqChunkMinutes).coerceAtLeast(1) * 60_000L
      val decision = ChunkPolicy.decide(
        durationMs = totalMs,
        sizeBytes = 0,
        capMs = capMs,
        toleranceMs = capabilities.chunkToleranceMs ?: if (computer) ChunkPolicy.COMPUTER_TOLERANCE_MS else ChunkPolicy.GROQ_TOLERANCE_MS,
        maxUploadBytes = capabilities.maxUploadBytes,
        acceptedAsIs = false,
      )
      return (decision as? ChunkDecision.Split)?.pieces ?: 1
    }
  }
}
