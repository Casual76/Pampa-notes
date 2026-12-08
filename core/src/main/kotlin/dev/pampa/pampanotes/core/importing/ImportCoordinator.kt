package dev.pampa.pampanotes.core.importing

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pampa.pampanotes.core.archive.ArchiveRepository
import dev.pampa.pampanotes.core.db.AudioPartDao
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.db.SourceStatus
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.files.Hashing
import dev.pampa.pampanotes.core.model.Dates
import dev.pampa.pampanotes.core.model.Ids
import dev.pampa.pampanotes.core.repo.NoteRepository
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Dove finisce quello che si importa. */
sealed interface ImportTarget {
  /** Una nota nuova dentro una cartella. Il titolo viene dal nome del file, se non lo si scrive. */
  data class NewNote(val folderId: String, val title: String) : ImportTarget

  /** Una nota che c'e' gia': il testo si aggiunge in fondo, i file si agganciano. */
  data class ExistingNote(val noteId: String) : ImportTarget

  /**
   * La stessa nota, con la versione nuova del suo file di Samsung Notes: il testo si sostituisce,
   * le registrazioni che c'erano restano con le loro trascrizioni, le nuove entrano, l'archivio
   * vecchio se ne va. Per tutto quello che non e' una nota Samsung vale [ExistingNote].
   */
  data class UpdateNote(val noteId: String) : ImportTarget
}

/** Com'e' andata, elemento per elemento. */
data class ImportOutcome(
  val noteId: String,
  val imported: List<ImportedItem>,
) {
  val failures: List<ImportedItem> get() = imported.filter { it.status == SourceStatus.FAILED }
  val partials: List<ImportedItem> get() = imported.filter { it.status == SourceStatus.PARTIAL }
}

data class ImportedItem(
  val candidateId: String,
  val displayName: String,
  val kind: SourceKind,
  val status: SourceStatus,
  val detail: String? = null,
  val charsAdded: Int = 0,
  /** L'id della fonte salvata; null quando l'import e' fallito prima di salvarla. */
  val sourceId: String? = null,
  /**
   * Com'e' andata, in una forma che la schermata sa dire nella sua lingua. [detail] resta per quello
   * che arriva da un lettore (le pagine saltate di un PDF) e per la riga della fonte nel database;
   * quando c'e' questo, la schermata usa questo.
   */
  val summary: ImportSummary? = null,
  /** Per gli import audio: id effettivo della sessione creata/aggiornata, della parte e del file archiviato. */
  val sessionId: String? = null,
  val partId: String? = null,
  val storedFileName: String? = null,
)

/** Gli esiti che il wizard dice con le sue parole. */
sealed interface ImportSummary {
  /** Il file copiato all'ispezione non c'e' piu'. */
  data object FileUnavailable : ImportSummary

  /** Un `.sdocx` che non si e' riusciti a leggere. */
  data object Unreadable : ImportSummary

  /** Un tipo che nessun lettore capisce: resta allegato. */
  data object Unsupported : ImportSummary

  /** Una nota Samsung senza testo, registrazioni ne' inchiostro. */
  data object SamsungEmpty : ImportSummary

  /** Una nota Samsung nuova con delle pagine scritte a mano. */
  data class SamsungPages(val pages: Int) : ImportSummary

  /** Una nota Samsung aggiornata: registrazioni nuove, gia' presenti, pagine a mano. */
  data class SamsungUpdated(val newRecordings: Int, val kept: Int, val pages: Int) : ImportSummary
}

/**
 * Il passaggio fra "l'utente ha scelto dei file" e "la nota adesso contiene qualcosa".
 *
 * Diviso in due fasi apposta. [inspect] guarda i file e li copia in un posto nostro **subito**,
 * perche' l'URI di una condivisione vale finche' l'Activity che l'ha ricevuto e' viva, e il wizard
 * fa domande dopo. [importAll] scrive nel database quando le risposte ci sono.
 */
@Singleton
class ImportCoordinator @Inject constructor(
  @ApplicationContext private val context: Context,
  private val files: AppFiles,
  private val notes: NoteRepository,
  private val noteDao: NoteDao,
  private val sources: SourceDao,
  private val sourceIdentity: SdocxSourceIdentity,
  private val audioParts: AudioPartDao,
  private val sessions: SessionDao,
  private val extractors: TextExtractorRegistry,
  private val audioImporter: AudioImporter,
  private val archive: ArchiveRepository,
  private val handwriting: HandwritingPages,
  // Un Provider: la riparazione legge le sessioni e il computer, e non deve entrare nel grafo di
  // chi importa se non quando serve.
  private val repairer: javax.inject.Provider<SdocxRepairer>,
) {

  @Inject lateinit var bundleImporter: dagger.Lazy<PampaBundleImporter>

  /**
   * Copia, riconosce e cerca i doppioni. Non tocca il database delle note.
   *
   * Ogni URI resta visibile: un errore blocca la selezione anziche' importarne solo una parte.
   */
  suspend fun inspect(uris: List<Uri>): List<ImportCandidate> {
    val inspected = mutableListOf<ImportCandidate>()
    try {
      return withContext(Dispatchers.IO) {
        uris.forEach { uri ->
          inspected += try { inspectOne(uri) } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            android.util.Log.w("PampaNotes", "Import inspection failed", error)
            ImportCandidate(Ids.newId(), uri, null, displayNameOf(uri), SourceKind.OTHER,
              "application/octet-stream", 0, "", inspectionError = ImportFailure.of(error).name,
              inspectionDiagnostic = ImportDiagnostics.code(error, ImportDiagnosticStage.INSPECT))
          }
        }
        inspected
      }
    } catch (error: Exception) {
      inspected.forEach { it.file?.delete() }
      throw error
    }
  }

  /** Il testo incollato o condiviso come testo: niente file, niente copia. */
  suspend fun inspectText(text: String, name: String): ImportCandidate = withContext(Dispatchers.Default) {
    val normalized = PlainTextExtractor.normalizeNewlines(text)
    val sha = Hashing.sha256(normalized)
    val duplicate = sources.findBySha(sha)
    ImportCandidate(
      id = Ids.newId(),
      uri = null,
      file = null,
      displayName = name,
      kind = SourceKind.CLIPBOARD,
      mime = "text/plain",
      sizeBytes = normalized.toByteArray().size.toLong(),
      sha256 = sha,
      inlineText = normalized,
      duplicateOfNoteId = duplicate?.noteId,
      duplicateOfNoteTitle = duplicate?.let { noteDao.get(it.noteId)?.title },
    )
  }

  private suspend fun inspectOne(uri: Uri): ImportCandidate {
    val ctx = currentCoroutineContext()
    val checkpoint = { ctx.ensureActive() }
    checkpoint()
    val displayName = displayNameOf(uri)
    // Provider metadata is a hint. Some providers allow reading bytes but reject getType/query.
    val declaredMime = try { context.contentResolver.getType(uri) } catch (error: Exception) {
      if (error is kotlinx.coroutines.CancellationException) throw error
      null
    }

    val temp = files.tempFile(prefix = "import", suffix = ".part")
    try {
      val (sha, size) = context.contentResolver.openInputStream(uri)?.use { input ->
        ImportFileCopy.copy(input, temp, checkpoint = checkpoint)
      } ?: throw ImportFailureException(ImportFailure.UNAVAILABLE)
      if (size == 0L) throw ImportFailureException(ImportFailure.EMPTY)

      val head = temp.inputStream().use { input ->
        val buffer = ByteArray(512)
        val read = input.read(buffer)
        if (read <= 0) ByteArray(0) else buffer.copyOf(read)
      }
      var kind = MimeSniffer.sniff(displayName, declaredMime, head)
      checkpoint()
      val isBundle = PampaBundleArchive.isBundle(temp)
      val bundle = if (isBundle) bundleImporter.get().inspect(temp) else null
      if (bundle != null) kind = SourceKind.OTHER
      else if (kind == SourceKind.SDOCX || MimeSniffer.isZip(head)) {
        kind = runCatching { ArchiveSniffer.classify(zipEntryNames(temp)) }.getOrDefault(SourceKind.OTHER)
      }

      if (kind == SourceKind.OTHER && bundle == null && MimeSniffer.isPampa(displayName, declaredMime)) throw ImportFailureException(ImportFailure.CORRUPT)
      if (kind == SourceKind.OTHER && bundle == null &&
        (displayName.endsWith(".zip", true) || declaredMime?.substringBefore(';')?.trim()?.lowercase() in setOf("application/zip", "application/x-zip-compressed") || MimeSniffer.isZip(head))) {
        throw ImportFailureException(ImportFailure.UNSUPPORTED_ARCHIVE)
      }

      // Un doppione: un documento gia' importato, oppure — per l'audio, che non ha una fonte — una
      // parte con lo stesso contenuto, da cui si risale alla nota passando per la sua sessione.
      val duplicateNoteId = sources.findBySha(sha)?.noteId
        ?: audioParts.findBySha(sha)?.let { part -> sessions.get(part.sessionId)?.noteId }

      val sdocx = if (kind == SourceKind.SDOCX) runCatching { SdocxParser.parse(temp) }.getOrNull() else null
      val match = sdocx?.let { matchingSource(sources.byKind(SourceKind.SDOCX), it, displayName) }
      val updateOfSource = match
      val updateOf = match?.let { noteDao.get(it.noteId) }

      // Per l'audio, durata e giorno della registrazione in una lettura sola. La data di modifica si
      // chiede adesso al provider: dopo, l'unico file che resta e' la copia nostra, che e' di oggi.
      val probe = if (kind == SourceKind.AUDIO) audioImporter.probe(temp) else null
      val lastModified = if (probe != null) queryLastModified(uri) else null
      val recordedOn = probe?.let { RecordingDate.resolve(it.metadataDate, displayName, lastModified, durationMs = it.durationMs) }
      val recordedAt = recordedOn?.let { RecordingDate.momentOf(it, probe?.metadataDate, lastModified) }

      return ImportCandidate(
        id = Ids.newId(),
        uri = uri,
        file = temp,
        displayName = displayName,
        kind = kind,
        mime = MimeSniffer.mimeFor(kind, declaredMime),
        sizeBytes = size,
        sha256 = sha,
        duplicateOfNoteId = duplicateNoteId,
        duplicateOfNoteTitle = duplicateNoteId?.let { noteDao.get(it)?.title },
        durationMs = probe?.durationMs ?: 0,
        // Si legge subito, all'ispezione: un file che non si capisce resta un allegato, e uno che si
        // capisce diventa una nota con un titolo, prima ancora di premere niente.
        sdocx = sdocx,
        bundle = bundle,
        updateOfNoteId = updateOf?.id,
        updateOfNoteTitle = updateOf?.title,
        updateOfSourceId = updateOf?.let { updateOfSource?.id },
        recordedOn = recordedOn,
        recordedAtMillis = recordedAt,
        recordingOrigin = recordedOn?.let { RecordingOrigin.resolve(it, probe?.metadataDate, displayName) },
      )
    } catch (error: Exception) {
      temp.delete()
      throw error
    }
  }

  /**
   * Il `.sdocx` fra [noteSources] di cui [doc] e' la versione nuova ([SdocxUpdate.pick]), o null
   * se non se ne riconosce uno. Il titolo si rilegge dal file quando e' qui; quando sta solo sul
   * computer resta il nome del file.
   */
  private suspend fun matchingSource(noteSources: List<SourceEntity>, doc: SdocxDocument, name: String): SourceEntity? {
    val title = doc.title?.takeIf { it.isNotBlank() } ?: SdocxUpdate.titleFromName(name)
    val ranked = sourceIdentity.refresh(noteSources.filter { it.kind == SourceKind.SDOCX }).map { source ->
      val local = source.storedFileName?.let { files.sourceFile(it) }?.takeIf { it.exists() }
      val oldTitle = local?.let { SdocxParser.readText(it)?.first }?.takeIf { it.isNotBlank() }
        ?: SdocxUpdate.titleFromName(source.originalName)
      val oldCreated = source.sdocxCreatedAtMillis
      source to SdocxUpdate.matchScore(title, doc.dates?.createdAtMillis, oldTitle, oldCreated)
    }
    val best = ranked.maxOfOrNull { it.second } ?: return null
    return ranked.filter { it.second == best && best > 0 }.singleOrNull()?.first
  }

  /** Titolo e testo di un `.sdocx` gia' importato, se il file e' su questo dispositivo. */
  private fun textOf(source: SourceEntity): Pair<String?, String>? =
    source.storedFileName?.let { files.sourceFile(it) }?.takeIf { it.exists() }?.let { SdocxParser.readText(it) }

  /**
   * Scrive davvero.
   *
   * @param audioPlacement dove vanno gli audio: nella sessione che c'e' gia' o in una nuova.
   */
  suspend fun importAll(
    candidates: List<ImportCandidate>,
    target: ImportTarget,
    audioPlacement: AudioPlacement = AudioPlacement.NewSession(),
    onItemPersisted: suspend (noteId: String, item: ImportedItem) -> Unit = { _, _ -> },
    onProgress: (done: Int, total: Int, label: String) -> Unit = { _, _, _ -> },
  ): ImportOutcome = withContext(Dispatchers.IO) {
    require(candidates.none { it.bundle != null || it.inspectionError != null }) { "Use the native bundle import route" }
    val noteId = when (target) {
      is ImportTarget.ExistingNote -> target.noteId
      is ImportTarget.UpdateNote -> target.noteId
      is ImportTarget.NewNote -> notes.create(folderId = target.folderId, title = target.title).id
    }

    val results = mutableListOf<ImportedItem>()
    val audio = candidates.filter { it.isAudio }
    val samsung = candidates.filter { it.isSamsungNote }
    val documents = candidates.filterNot { it.isAudio || it.isSamsungNote }

    documents.forEachIndexed { index, candidate ->
      onProgress(index, candidates.size, candidate.displayName)
      val item = importDocument(candidate, noteId)
      results += item
      onItemPersisted(noteId, item)
    }

    // Una nota di Samsung Notes non e' un documento: e' testo *e* registrazioni insieme, e le
    // registrazioni vanno in una sessione loro, datata dal giorno in cui sono state fatte.
    samsung.forEachIndexed { index, candidate ->
      onProgress(documents.size + index, candidates.size, candidate.displayName)
      results += importSamsungNote(candidate, noteId, audioPlacement, replace = target is ImportTarget.UpdateNote)
    }

    if (audio.isNotEmpty()) {
      onProgress(documents.size + samsung.size, candidates.size, audio.first().displayName)
      results += audioImporter.importAll(audio, noteId, audioPlacement)
    }

    onProgress(candidates.size, candidates.size, "")
    // Un aggiornamento rimette a posto anche quello che c'era gia': le registrazioni importate prima
    // del 28/09 potevano avere il nome di un'altra, o stare nella sessione del giorno sbagliato.
    // Prima delle date della nota, che leggono i giorni delle sessioni.
    if (target is ImportTarget.UpdateNote) {
      runCatching { repairer.get().repairNote(noteId, allowRefined = false) }
        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else android.util.Log.w("PampaNotes", "riparazione dopo l'aggiornamento", it) }
    }
    applyDates(noteId, target, candidates, audioPlacement)
    ImportOutcome(noteId = noteId, imported = results)
  }

  /**
   * Le date della nota a import finito: quelle di dove e' stata scritta, non l'ora dell'import.
   *
   * Una nota nuova, o aggiornata da un `.sdocx` piu' nuovo, prende la nascita del `.sdocx` e come
   * ultima modifica la piu' recente fra la sua e l'ultima registrazione ([NoteDates.choose]); una
   * nota fatta solo di audio, i momenti delle registrazioni. Una nota che c'era gia' e riceve
   * qualcosa invece e' una nota cambiata adesso, e un PDF o un testo non portano una data di cui
   * fidarsi: in quei casi resta «adesso», come prima.
   */
  private suspend fun applyDates(noteId: String, target: ImportTarget, candidates: List<ImportCandidate>, placement: AudioPlacement) {
    val note = noteDao.get(noteId) ?: return
    val datable = target !is ImportTarget.ExistingNote && candidates.isNotEmpty() && candidates.all { it.isAudio || it.isSamsungNote }
    if (!datable) {
      notes.touch(noteId)
      return
    }
    val now = System.currentTimeMillis()
    val samsung = candidates.mapNotNull { candidate -> candidate.sdocx?.takeIf { candidate.isSamsungNote } }
    // Un giorno scelto a mano nel wizard vale anche qui: chi l'ha scelto ha corretto la registrazione.
    val chosenDay = (placement as? AudioPlacement.NewSession)?.date?.let { Dates.parseOrNull(it) }
    val recordings = samsung.flatMap { doc -> doc.recordings.mapNotNull { it.createdAtMillis } } +
      candidates.filter { it.isAudio }.mapNotNull { audio -> chosenDay?.let { RecordingDate.noonOf(it) } ?: audio.recordedAtMillis }
    val choice = NoteDates.choose(
      created = samsung.mapNotNull { it.dates?.createdAtMillis }.minOrNull(),
      modified = samsung.mapNotNull { it.dates?.modifiedAtMillis }.maxOrNull(),
      recordings = recordings,
      fallbackCreated = note.createdAt,
      fallbackUpdated = now,
      now = now,
    )
    noteDao.setDates(noteId, choice.createdAt, choice.updatedAt)
  }

  private suspend fun importDocument(candidate: ImportCandidate, noteId: String): ImportedItem {
    val sourceId = Ids.newId()

    // Il testo incollato non ha un file da conservare: e' gia' tutto nel corpo della nota.
    if (candidate.inlineText != null) {
      notes.appendBody(noteId, candidate.inlineText)
      val source = SourceEntity(
        id = sourceId,
        noteId = noteId,
        kind = candidate.kind,
        originalName = candidate.displayName,
        mime = candidate.mime,
        sizeBytes = candidate.sizeBytes,
        sha256 = candidate.sha256,
        storedFileName = null,
        extractedChars = candidate.inlineText.length,
        status = SourceStatus.OK,
        importedAt = System.currentTimeMillis(),
      )
      sources.upsert(source)
      return ImportedItem(candidate.id, candidate.displayName, candidate.kind, SourceStatus.OK, charsAdded = candidate.inlineText.length, sourceId = sourceId)
    }

    val temp = candidate.file ?: return ImportedItem(candidate.id, candidate.displayName, candidate.kind, SourceStatus.FAILED, summary = ImportSummary.FileUnavailable)

    // L'originale si conserva: per riestrarlo dopo, e per metterlo nel bundle di export.
    val storedName = files.newSourceName(sourceId, candidate.displayName, candidate.mime)
    val stored = files.sourceFile(storedName)
    temp.copyTo(stored, overwrite = true)
    temp.delete()

    val extracted = extractors.forKind(candidate.kind)?.extract(stored, candidate.displayName)
    val text = extracted?.text.orEmpty()
    if (text.isNotBlank()) {
      notes.appendBody(noteId, formatForNote(candidate, text))
    }

    val status = extracted?.status ?: SourceStatus.PARTIAL
    // Il `detail` resta scritto nella riga, che viaggia col sync: e' un testo breve, e per chi lo
    // legge nell'elenco delle fonti. Il wizard invece dice l'esito con le sue parole ([summary]).
    val detail = extracted?.detail ?: if (extracted == null) "Tipo non ancora supportato: il file resta allegato" else null
    val summary = if (extracted == null) ImportSummary.Unsupported else null

    sources.upsert(
      SourceEntity(
        id = sourceId,
        noteId = noteId,
        kind = candidate.kind,
        originalName = candidate.displayName,
        mime = candidate.mime,
        sizeBytes = candidate.sizeBytes,
        sha256 = candidate.sha256,
        storedFileName = storedName,
        extractedChars = text.length,
        status = status,
        detail = detail,
        importedAt = System.currentTimeMillis(),
      ),
    )
    return ImportedItem(candidate.id, candidate.displayName, candidate.kind, status, detail, text.length, sourceId, summary)
  }

  /**
   * Una nota di Samsung Notes: il testo nel corpo, le registrazioni in una sessione, l'archivio
   * conservato come fonte.
   *
   * Il testo entra senza l'intestazione con il nome del file: in una nota nuova *e'* la nota, e un
   * titolo «File samsung notes di test.sdocx» sopra gli appunti di Fichte e' rumore. L'intestazione
   * torna solo quando la nota aveva gia' un corpo, dove serve a dire dove finisce l'uno e comincia
   * l'altro.
   *
   * Le registrazioni si tirano fuori dallo ZIP una alla volta in un file temporaneo e passano per
   * [AudioImporter] come qualsiasi altro audio, con il nome che Samsung Notes gli dava — «Voce
   * 001» — e nell'ordine in cui sono state fatte. Una sessione per giorno di registrazione, datata
   * col giorno della lezione e non con quello dell'import.
   */
  private suspend fun importSamsungNote(
    candidate: ImportCandidate,
    noteId: String,
    placement: AudioPlacement,
    replace: Boolean = false,
  ): List<ImportedItem> {
    val doc = candidate.sdocx ?: return listOf(ImportedItem(candidate.id, candidate.displayName, candidate.kind, SourceStatus.FAILED, summary = ImportSummary.Unreadable))
    val temp = candidate.file ?: return listOf(ImportedItem(candidate.id, candidate.displayName, candidate.kind, SourceStatus.FAILED, summary = ImportSummary.FileUnavailable))
    val results = mutableListOf<ImportedItem>()

    // 1. L'archivio originale, per sempre. La riga si scrive **subito**, prima di tutto il resto:
    //    le pagine a mano la citano, e se l'import muore a meta' la nota ha comunque il suo
    //    originale da cui rifarle, invece di un file su disco che nessuna riga cita e che la
    //    pulizia porterebbe via. Lo stato vero si scrive alla fine.
    val sourceId = Ids.newId()
    val storedName = files.newSourceName(sourceId, candidate.displayName, candidate.mime)
    val stored = files.sourceFile(storedName)
    temp.copyTo(stored, overwrite = true)
    temp.delete()
    // In un aggiornamento se ne va **un** `.sdocx`: quello riconosciuto all'ispezione, o — se nel
    // frattempo non c'e' piu' — quello con lo stesso titolo. Gli altri della nota, arrivati con
    // «Importa qui», restano con le loro pagine e il loro testo; se non se ne riconosce nessuno non
    // se ne va niente, e il testo nuovo si aggiunge. Si guarda prima di scrivere la riga nuova, che
    // sarebbe altrimenti la piu' recente fra le candidate.
    val noteSources = if (replace) sources.byNote(noteId) else emptyList()
    val old: SourceEntity? = if (replace) {
      noteSources.firstOrNull { it.id == candidate.updateOfSourceId && it.kind == SourceKind.SDOCX }
        ?: matchingSource(noteSources, doc, candidate.displayName)
    } else {
      null
    }
    val oldText = old?.let { textOf(it) }
    val body = doc.body.trim()
    val entity = SourceEntity(
      id = sourceId,
      noteId = noteId,
      kind = SourceKind.SDOCX,
      originalName = candidate.displayName,
      mime = candidate.mime,
      sizeBytes = candidate.sizeBytes,
      sha256 = candidate.sha256,
      storedFileName = storedName,
      extractedChars = body.length,
      status = SourceStatus.PARTIAL,
      sdocxCreatedAtMillis = doc.dates?.createdAtMillis,
      importedAt = System.currentTimeMillis(),
    )
    sources.upsert(entity)

    // 2. Il testo. In un aggiornamento si sostituisce, non si accoda: gli appunti si prendono in
    //    Samsung Notes, e la versione nuova del file *e'* la nota — tutta, se quel `.sdocx` era
    //    l'unico a darle del testo; altrimenti solo il pezzo che aveva portato ([SdocxUpdate.mergeBody]).
    if (replace) {
      val current = noteDao.get(noteId)?.body.orEmpty()
      val onlySource = old != null && SdocxUpdate.onlyTextSource(noteSources, old.id)
      SdocxUpdate.mergeBody(current, oldText?.second, oldText?.first ?: doc.title, body, onlySource)
        ?.let { notes.setBody(noteId, it) }
    } else if (body.isNotEmpty()) {
      val hadBody = !noteDao.get(noteId)?.body.isNullOrBlank()
      notes.appendBody(noteId, if (hadBody) "## ${doc.title ?: candidate.displayName}\n\n$body" else body)
    }

    // 3. Le registrazioni. In un aggiornamento quelle che c'erano gia' — stessa impronta — restano
    //    con le loro trascrizioni; entrano solo le nuove, una sessione per giorno di registrazione.
    //    Due passate: prima si estraggono e si misurano tutte, poi si danno i nomi, perche' il nome
    //    giusto di una registrazione lo dice la sua durata ([SdocxPairing.assign]) e non il posto in
    //    cui Samsung Notes l'ha elencata.
    val existingParts = if (replace) sessions.byNote(noteId).flatMap { it.parts } else emptyList()
    val known: Set<String> = existingParts.map { it.sha256 }.toSet()
    var alreadyThere = 0
    val extracted = mutableListOf<ImportCandidate>()
    data class Unpacked(val recording: SdocxRecording, val file: java.io.File, val sha: String, val size: Long, val probed: Long)
    val unpacked = mutableListOf<Unpacked>()
    java.util.zip.ZipFile(stored).use { zip ->
      doc.recordings.forEach { recording ->
        val entry = zip.getEntry(recording.entryName) ?: return@forEach
        val extension = recording.entryName.substringAfterLast('.', "m4a")
        val audioTemp = files.tempFile(prefix = "sdocx", suffix = ".$extension")
        val (sha, size) = zip.getInputStream(entry).use { input -> Hashing.copyHashing(input, audioTemp) }
        unpacked += Unpacked(recording, audioTemp, sha, size, audioImporter.probeDuration(audioTemp))
      }
    }
    val voiceOf = SdocxPairing.assign(doc.voices.map { it.durationMs }, unpacked.map { it.probed.takeIf { d -> d > 0 } })
    // Una parte che c'era gia' vale per una registrazione sola: due lezioni della stessa durata al
    // secondo sono rare, ma una parte presa due volte ne lascerebbe fuori una.
    val claimed = mutableSetOf<String>()
    unpacked.forEachIndexed { index, item ->
      val extension = item.recording.entryName.substringAfterLast('.', "m4a")
      val voice = voiceOf.getOrNull(index)?.let { doc.voices.getOrNull(it) }
      // Un nome che ordina come Samsung Notes: «Voce 001» viene prima di «Voce 002». Senza un nome
      // di cui essere sicuri, il posto nella fila delle registrazioni.
      val name = voice?.title?.takeIf { it.isNotBlank() } ?: "Registrazione ${"%02d".format(index + 1)}"
      val probed = item.probed.takeIf { it > 0 } ?: voice?.durationMs ?: 0L
      // La stessa impronta, o la stessa registrazione con l'intestazione riscritta da Samsung Notes
      // ([SdocxUpdate.sameRecording]): resta quella che c'e', con la sua trascrizione.
      val same = if (item.sha in known) existingParts.firstOrNull { it.sha256 == item.sha } else if (replace) SdocxUpdate.sameRecording(existingParts, probed, item.size, claimed) else null
      if (same != null) {
        claimed += same.id
        item.file.delete()
        alreadyThere++
        return@forEachIndexed
      }
      extracted += ImportCandidate(
        id = Ids.newId(),
        uri = null,
        file = item.file,
        displayName = "$name.$extension",
        kind = SourceKind.AUDIO,
        mime = MimeSniffer.mimeFor(SourceKind.AUDIO, null),
        sizeBytes = item.size,
        sha256 = item.sha,
        durationMs = probed,
        // Il giorno in cui e' stata fatta, dall'ora nel nome della voce: e' quello che divide le
        // registrazioni in lezioni ([RecordingDate.groupByDay]).
        recordedOn = item.recording.createdAtMillis
          ?.let { Dates.parseOrNull(Dates.fromMillis(it)) }
          ?.let { RecordedOn(it, RecordingDateSource.METADATA) },
        recordedAtMillis = item.recording.createdAtMillis,
        recordingOrigin = RecordingOrigin.fromSamsungEntry(item.recording.entryName),
        sequence = index,
      )
    }

    if (extracted.isNotEmpty() && replace) {
      // Le lezioni nuove, una per giorno: e' cosi' che si leggono in Samsung Notes. Un giorno che
      // la nota ha gia' e' la stessa lezione, ripresa dopo l'ultima condivisione: la registrazione
      // va in coda a quella sessione, non in una seconda con la stessa data.
      val existing = sessions.byNote(noteId).map { it.session }
      RecordingDate.groupByDay(extracted, { it.recordedOn?.knownDate }).forEach { (day, group) ->
        val sameDay = existing.filter { it.date == day.toString() }.maxByOrNull { it.position }
        val where = sameDay?.let { AudioPlacement.Append(it.id) } ?: AudioPlacement.NewSession(date = day.toString())
        results += audioImporter.importAll(group, noteId, where)
      }
    } else if (extracted.isNotEmpty()) {
      // Una nota nuova: senza un giorno scelto a mano, una sessione per giorno di registrazione
      // (e' [AudioImporter] a dividerle, dai [ImportCandidate.recordedOn] scritti qui sopra). Prima
      // finivano tutte nel giorno della prima, e le lezioni di una settimana erano una lezione sola.
      // Un giorno scelto nel wizard vale per tutte, come per qualunque audio.
      results += audioImporter.importAll(extracted, noteId, placement)
    }

    // 4. L'inchiostro: le pagine scritte a mano diventano immagini attaccate alla nota. Prima di
    //    togliere le vecchie: se questo passo si ferma, la nota ha ancora le pagine di prima.
    val pages = handwriting.derive(entity, stored, doc.title ?: candidate.displayName.substringBeforeLast('.'))

    // 5. La fonte vecchia, in un aggiornamento, se ne va: la riga, il file qui, e il blob sul
    //    computer di casa se nessun'altra fonte lo cita. Il sync porta il tombstone agli altri
    //    dispositivi, che mettono il loro file in quarantena. Le richieste al computer si fanno
    //    tutte alla fine, quando le righe sono gia' a posto: sono rete, e possono non rispondere.
    val forgetOnComputer = mutableListOf<String>()
    old?.takeIf { it.id != sourceId }?.let { old ->
      // Le pagine scritte a mano del file vecchio se ne vanno con lui: quelle del nuovo le
      // contengono gia', e magari piu' lunghe. Quelle degli altri `.sdocx` della nota restano.
      forgetOnComputer += handwriting.forgetPages(old.id)
      old.storedFileName?.let { files.sourceFile(it).delete() }
      sources.delete(old.id)
      forgetOnComputer += old.sha256
    }
    handwriting.forgetRemotely(forgetOnComputer)

    val status = if (body.isEmpty() && extracted.isEmpty() && alreadyThere == 0 && pages == 0) SourceStatus.PARTIAL else SourceStatus.OK
    val detail = when {
      status == SourceStatus.PARTIAL -> "Nella nota non c'era testo battuto, ne' registrazioni, ne' inchiostro da disegnare"
      replace -> "Aggiornata: ${extracted.size} registrazioni nuove, $alreadyThere gia' presenti" + if (pages > 0) ", ${pagesLabel(pages)}" else ""
      pages == 1 -> "1 pagina scritta a mano, attaccata alla nota come immagine"
      pages > 1 -> "$pages pagine scritte a mano, attaccate alla nota come immagini"
      else -> null
    }
    val summary = when {
      status == SourceStatus.PARTIAL -> ImportSummary.SamsungEmpty
      replace -> ImportSummary.SamsungUpdated(extracted.size, alreadyThere, pages)
      pages > 0 -> ImportSummary.SamsungPages(pages)
      else -> null
    }
    sources.upsert(entity.copy(status = status, detail = detail))
    results.add(0, ImportedItem(candidate.id, doc.title ?: candidate.displayName, SourceKind.SDOCX, status, detail, body.length, sourceId, summary))
    return results
  }

  private fun pagesLabel(pages: Int): String = if (pages == 1) "1 pagina scritta a mano" else "$pages pagine scritte a mano"

  /**
   * Il testo estratto, con sopra da dove viene.
   *
   * Un intestazione invece di niente perche' una nota che mette insieme tre PDF senza dire dove
   * finisce l'uno e comincia l'altro e' esattamente il pasticcio che l'app dovrebbe evitare.
   */
  private fun formatForNote(candidate: ImportCandidate, text: String): String =
    "## ${candidate.displayName}\n\n${text.trim()}"

  private fun displayNameOf(uri: Uri): String =
    queryDisplayName(uri)?.takeIf { it.isNotBlank() }
      ?: fallbackDisplayName(uri.lastPathSegment)

  private fun queryDisplayName(uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
      if (cursor.moveToFirst()) cursor.getString(0) else null
    }
  }.getOrNull()

  /**
   * Quando il file e' stato modificato l'ultima volta, secondo chi lo condivide.
   *
   * Non c'e' una colonna che tutti i provider abbiano: i documenti (SAF) hanno `last_modified` in
   * millisecondi, MediaStore `date_modified` in secondi, un file aperto per percorso ha il file.
   * Si prova in quest'ordine, e una colonna che il provider non conosce e' un'eccezione da
   * inghiottire, non un import fallito.
   */
  private fun queryLastModified(uri: Uri): Long? {
    if (uri.scheme == "file") return uri.path?.let { File(it).lastModified() }?.takeIf { it > 0 }
    val columns = listOf(
      android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED to 1L,
      android.provider.MediaStore.MediaColumns.DATE_MODIFIED to 1000L,
    )
    columns.forEach { (column, toMillis) ->
      runCatching {
        context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
          if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it > 0 }?.times(toMillis) else null
        }
      }.getOrNull()?.let { return it }
    }
    return null
  }

  private fun zipEntryNames(file: File): List<String> =
    java.util.zip.ZipFile(file).use { zip -> zip.entries().toList().map { it.name } }
}

/** I lettori disponibili, per tipo. */
@Singleton
class TextExtractorRegistry @Inject constructor(
  plain: PlainTextExtractor,
  pdf: PdfTextExtractor,
  docx: DocxTextExtractor,
) {
  private val byKind: Map<SourceKind, TextExtractor> = mapOf(
    SourceKind.TEXT to plain,
    SourceKind.MARKDOWN to plain,
    SourceKind.CLIPBOARD to plain,
    SourceKind.SHARE to plain,
    SourceKind.PDF to pdf,
    SourceKind.DOCX to docx,
  )

  fun forKind(kind: SourceKind): TextExtractor? = byKind[kind]
}

/** Nome visibile di ripiego da `Uri.lastPathSegment` quando il provider rifiuta la lettura (es. `file://` EACCES). */
internal fun fallbackDisplayName(lastPathSegment: String?): String =
  lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "import"
