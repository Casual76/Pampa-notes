package dev.pampa.pampanotes.core.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.pampa.pampanotes.core.db.AudioPartDao
import dev.pampa.pampanotes.core.db.FolderDao
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.DamagedDatabase
import dev.pampa.pampanotes.core.db.PampaDatabase
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.TranscriptDao
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.importing.HandwritingPages
import dev.pampa.pampanotes.core.repo.DatabaseTransactions
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class BackupResult(
  val uri: Uri,
  val displayName: String,
  val sizeBytes: Long,
  val manifest: BackupManifest,
)

/**
 * Il backup e il ripristino, su una cartella scelta dall'utente.
 *
 * Un backup e' il database piu' i file, non uno dei due: le righe senza gli audio sono una
 * trascrizione che non si puo' piu' ascoltare, gli audio senza le righe sono file con l'id per
 * nome. Le registrazioni si possono pero' **lasciare fuori**, perche' sono la parte che pesa
 * gigabyte, e chi tiene un backup su Drive spesso vuole solo il testo.
 *
 * Il ripristino **sostituisce**, non fonde. Fondere due archivi vorrebbe dire decidere, riga per
 * riga, quale delle due versioni di una nota vale: nessuna risposta automatica e' quella giusta, e
 * una sbagliata si scopre settimane dopo.
 */
@Singleton
class BackupService @Inject constructor(
  @ApplicationContext private val context: Context,
  private val database: PampaDatabase,
  private val folders: FolderDao,
  private val notes: NoteDao,
  private val sessions: SessionDao,
  private val parts: AudioPartDao,
  private val transcripts: TranscriptDao,
  private val sources: SourceDao,
  private val files: AppFiles,
  private val settings: PampaSettingsStore,
  private val transactions: DatabaseTransactions,
  private val damaged: DamagedDatabase = DamagedDatabase(files.root),
) {

  private val io = Dispatchers.IO

  /** Cosa ci sarebbe dentro un backup fatto adesso: la schermata lo dice prima di scrivere niente. */
  suspend fun preview(app: String, includeAudio: Boolean, includeSources: Boolean): BackupManifest = withContext(io) {
    manifest(
      app, includeAudio, includeSources,
      databaseBytes = liveDatabase().length(),
      audioBytes = if (includeAudio) files.sizeOf(files.audio) else 0,
      sourceBytes = if (includeSources) files.sizeOf(files.sources) else 0,
    )
  }

  /**
   * Vero finche' il database e' aperto. Un ripristino fallito prima di chiuderlo lascia l'app com'era
   * (e chi chiama rimette in moto quello che aveva fermato); uno fallito dopo vuole un riavvio.
   */
  val databaseOpen: Boolean get() = database.isOpen

  /** Scrive il backup nella cartella scelta e torna dove l'ha messo. */
  suspend fun write(
    tree: Uri,
    app: String,
    includeAudio: Boolean,
    includeSources: Boolean,
    onProgress: (Float) -> Unit = {},
  ): BackupResult = withContext(io) {
    val folder = DocumentFile.fromTreeUri(context, tree)
      ?: throw BackupFailure(BackupFailure.Reason.FOLDER_GONE)
    if (!folder.canWrite()) throw BackupFailure(BackupFailure.Reason.NOT_WRITABLE)

    val operation = currentCoroutineContext()
    val snapshot = files.tempFile("backup-db", ".sqlite")
    try {
      val snapshotInfo = BackupDatabaseSnapshot(database, transactions).capture(snapshot)
      operation.ensureActive()
      val audio = if (includeAudio) filesIn(files.audio) else emptyList()
      val sourceFiles = if (includeSources) filesIn(files.sources) else emptyList()
      // I pesi dal file che si scriveranno, non dalla cartella: e' quello che si confronta dopo.
      val card = manifest(app, includeAudio, includeSources, snapshot.length(), audio.sumOf { it.length() }, sourceFiles.sumOf { it.length() }, snapshotInfo)
      val done = BackupWriter(ChosenFolder(folder)).write(backupFileName(card.createdAt), onProgress) { out, progress ->
        BackupArchive.write(out, card, snapshot, audio, sourceFiles, progress)
      }
      val finished = (done.file as ChosenFile).document
      val trailer = done.trailer

      settings.setLastBackupAt(card.createdAt)
      // Quello che e' entrato davvero: un file tolto a meta' backup non c'e', e la schermata non lo
      // conta.
      BackupResult(finished.uri, finished.name.orEmpty().ifBlank { done.name }, finished.length(), card.copy(audioBytes = trailer.audioBytes, sourceBytes = trailer.sourceBytes, sealed = true))
    } finally {
      BackupDatabaseSnapshot.delete(snapshot)
    }
  }

  private inner class ChosenFolder(private val folder: DocumentFile) : BackupFolder {
    /** Una domanda sola per tutta la cartella: `findFile` ne fa una per file, e su un errore la dice vuota. Null se non risponde. */
    private val children: List<Pair<String, Uri>>? by lazy {
      runCatching {
        val all = DocumentsContract.buildChildDocumentsUriUsingTree(folder.uri, DocumentsContract.getDocumentId(folder.uri))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        context.contentResolver.query(all, columns, null, null, null)?.use { rows ->
          // Per nome: qualcuno risponde con le colonne sue.
          val id = rows.getColumnIndexOrThrow(columns[0])
          val name = rows.getColumnIndexOrThrow(columns[1])
          buildList {
            while (rows.moveToNext()) {
              val called = rows.getString(name) ?: continue
              add(called to DocumentsContract.buildDocumentUriUsingTree(folder.uri, rows.getString(id) ?: continue))
            }
          }
        }
      }.getOrNull()
    }
    override fun names() = children?.map { it.first }
    override fun create(mime: String, name: String) = folder.createFile(mime, name)?.let { ChosenFile(it) }
    override fun remove(name: String) {
      children.orEmpty().filter { it.first == name }.forEach { DocumentsContract.deleteDocument(context.contentResolver, it.second) }
    }
  }

  private inner class ChosenFile(val document: DocumentFile) : BackupFile {
    override fun output() = context.contentResolver.openOutputStream(document.uri)
    override fun input() = context.contentResolver.openInputStream(document.uri)
    override fun rename(name: String) = document.renameTo(name)
    override fun delete() { document.delete() }
  }

  /** Cosa c'e' dentro quel file, senza aprirlo davvero: il manifesto e' la prima voce. */
  suspend fun inspect(uri: Uri): BackupManifest = withContext(io) {
    val stream = context.contentResolver.openInputStream(uri)
      ?: throw BackupFailure(BackupFailure.Reason.OPEN)
    stream.use { BackupArchive.readManifest(it) }
  }

  /**
   * Ripristina, e da qui in poi l'app va riavviata.
   *
   * L'ordine e' tutto: si estrae in una cartella di lavoro, **poi** si chiude il database, e solo
   * alla fine si spostano i file al loro posto. Fino al penultimo passo un errore lascia l'archivio
   * dell'utente esattamente com'era; dopo, il processo non ha piu' un database aperto e chi
   * chiama lo deve far ripartire.
   */
  suspend fun restore(uri: Uri, onProgress: (Float) -> Unit = {}): BackupManifest = withContext(io) {
    val staging = File(files.root, "restore")
    val operation = currentCoroutineContext()
    val report: (Float) -> Unit = { progress -> operation.ensureActive(); onProgress(progress) }
    // La versione si controlla sul manifesto, prima di estrarre: un backup piu' nuovo si rifiuta
    // senza aver scritto un byte.
    val current = database.openHelper.readableDatabase.version
    val staged = try {
      val stream = context.contentResolver.openInputStream(uri)
        ?: throw BackupFailure(BackupFailure.Reason.OPEN)
      stream.use { BackupArchive.extract(it, staging, report, maxDatabaseVersion = current) }
    } catch (failure: Throwable) {
      staging.deleteRecursively()
      throw failure
    }

    try {
      // Legacy backups included queued jobs and device/account journals. Rebuild every restore
      // in staging too, after the archive's exact byte/trailer checks and before touching live DB.
      val contentDatabase = File(staging, "content-only.sqlite")
      BackupDatabaseSnapshot(database, transactions).prepareRestore(staged.database, contentDatabase)
      operation.ensureActive()
      // Il database di adesso si e' appena scoperto rovinato: va da parte alla prossima apertura, e prima non gli si mette niente al posto.
      if (damaged.isPending) throw BackupFailure(BackupFailure.Reason.INTERRUPTED)
      database.close()
      // O proprio in questo momento, da chi lo stava ancora leggendo.
      if (damaged.isPending) throw BackupFailure(BackupFailure.Reason.INTERRUPTED)
      val live = liveDatabase()
      // Il giornale di scrittura appartiene al database di prima: lasciarlo accanto a quello nuovo
      // vorrebbe dire rigiocarci sopra transazioni di un altro archivio. Si mette da parte, non si
      // cancella, finche' quello nuovo non e' al suo posto: uno spostamento fallito a meta' (disco
      // pieno) lasciava l'app senza nessuno dei due.
      val current = listOf(live, File(live.path + "-wal"), File(live.path + "-shm"), File(live.path + "-journal"))
      val aside = current.map { File(it.path + ASIDE) }
      aside.forEach { it.delete() }
      current.zip(aside).forEach { (from, to) -> if (from.exists() && !from.renameTo(to)) throw BackupFailure(BackupFailure.Reason.INTERRUPTED) }
      try {
        move(contentDatabase, live)
      } catch (e: Throwable) {
        live.delete()
        // Il principale per ultimo: se l'app muore qui, finche' manca si sa che c'e' da finire (`DamagedDatabase.beforeOpening`).
        aside.zip(current).asReversed().forEach { (from, to) -> if (from.exists()) from.renameTo(to) }
        throw e
      }
      aside.forEach { it.delete() }

      if (staged.manifest.includesAudio) replaceDir(staged.audio, files.audio)
      if (staged.manifest.includesSources) replaceDir(staged.sources, files.sources)
      // I lavori a meta' parlavano di righe che non ci sono piu'.
      files.jobs.deleteRecursively()
      files.jobs.mkdirs()

      staged.manifest.settings?.let { restoreSettings(it) }
      settings.setOnboardingDone(true)
      // I giri unici dell'avvio ricominciano: il database ripristinato puo' essere di prima delle
      // date vere e delle pagine a mano, e i segni di «fatto» parlavano di quello di prima.
      settings.resetBackfills()
      File(files.root, HandwritingPages.TRIED_DIR).deleteRecursively()
      // Il database ha journal vuoti e nessun cursore/owner importato. Il primo sync crea uno
      // stato nuovo e semina il contenuto attraverso ensureIdentity, mai la vecchia coda.
      settings.forgetSyncDevice()
      settings.setSyncOrphanAttempts(emptyMap())
      settings.clearSyncReviveRoots(settings.syncReviveRoots())
      staged.manifest
    } finally {
      staging.deleteRecursively()
    }
  }

  // -----------------------------------------------------------------------------------------------

  private suspend fun manifest(
    app: String,
    includeAudio: Boolean,
    includeSources: Boolean,
    databaseBytes: Long,
    audioBytes: Long,
    sourceBytes: Long,
    snapshot: BackupDatabaseInfo? = null,
  ): BackupManifest = BackupManifest(
    createdAt = System.currentTimeMillis(),
    app = app,
    databaseVersion = snapshot?.version ?: database.openHelper.readableDatabase.version,
    includesAudio = includeAudio,
    includesSources = includeSources,
    audioBytes = audioBytes,
    sourceBytes = sourceBytes,
    databaseBytes = databaseBytes,
    counts = snapshot?.counts ?: BackupCounts(
      folders = folders.count(),
      notes = notes.count(),
      sessions = sessions.count(),
      parts = parts.all().size,
      transcripts = transcripts.count(),
      sources = sources.all().size,
    ),
    settings = settings.current().toBackup(),
  )

  private fun liveDatabase(): File = context.getDatabasePath(PampaDatabase.NAME)

  private fun filesIn(dir: File): List<File> =
    dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()

  /** Sposta, e se il rinomina non passa copia: due cartelle diverse possono stare su due volumi. */
  private fun move(from: File, to: File) {
    to.parentFile?.mkdirs()
    if (from.renameTo(to)) return
    // Prende il suo nome a copia finita: a meta', alla riapertura sembrerebbe quello buono.
    val arriving = File(to.path + ".arriving")
    try {
      from.copyTo(arriving, overwrite = true)
      if (!arriving.renameTo(to)) throw java.io.IOException("Non si sposta: ${to.name}")
    } catch (failure: Throwable) {
      arriving.delete()
      throw failure
    }
    from.delete()
  }

  private fun replaceDir(from: File, to: File) {
    if (damaged.isKept) {
      // Dopo un database rovinato il backup e' di prima: le registrazioni fatte da allora non sono in nessun altro posto. Restano accanto, e di una
      // che c'e' da tutte e due le parti resta quella intera: il nome e' suo soltanto, e la piu' corta e' una copia a meta'.
      to.mkdirs()
      from.listFiles()?.forEach { file -> File(to, file.name).let { if (it.length() < file.length()) move(file, it) } }
      return
    }
    // Le cartelle si scambiano: svuotare quella di adesso e poi riempirla lasciava, a chi chiudeva l'app nel mezzo, un database
    // ripristinato senza le sue registrazioni.
    val before = File(to.path + AppFiles.BEFORE_RESTORE)
    before.deleteRecursively()
    if (to.exists() && !to.renameTo(before)) throw BackupFailure(BackupFailure.Reason.INTERRUPTED)
    if (!from.renameTo(to)) try {
      to.mkdirs()
      from.listFiles()?.forEach { file -> move(file, File(to, file.name)) }
    } catch (failure: Throwable) {
      // Meglio quelle di prima, che queste a meta'.
      to.deleteRecursively()
      before.renameTo(to)
      throw failure
    }
    before.deleteRecursively()
  }

  private suspend fun restoreSettings(saved: BackupSettings) {
    settings.setLanguage(saved.language)
    settings.setVocabulary(saved.vocabulary)
    settings.setChunkMinutes(saved.chunkMinutes)
    settings.setGroqMaxUploadMb(saved.groqMaxUploadMb)
    settings.setOpenRouterTranscriptionModel(saved.openRouterTranscriptionModel)
    settings.setGroqTranscriptionModel(saved.groqTranscriptionModel)
    settings.setMistralTranscriptionModel(saved.mistralTranscriptionModel)
    settings.setCustomMaxMinutes(saved.customMaxMinutes)
    settings.setPreferredProvider(saved.providerId())
    settings.setCustomOnly(saved.customOnly)
    settings.setAutoTranscribeOnImport(saved.autoTranscribeOnImport)
    settings.setSpeakerSeparation(saved.separation())
    settings.setTranscriptMode(saved.mode())
    settings.setEndpoint(saved.endpointUrl, saved.endpointName, saved.endpointModel, touch = false)
    settings.setEndpointTimeoutMinutes(saved.endpointTimeoutMinutes)
    settings.setRefinementEnabled(saved.refinementEnabled)
    settings.setRefinementModel(saved.refinementModel)
    settings.setRefinementPreset(saved.preset())
    settings.setRefinementCustomPrompt(saved.refinementCustomPrompt)
    settings.setExportDefaultsJson(saved.exportDefaultsJson)
  }

  companion object {
    const val MIME = BackupWriter.MIME
    private const val ASIDE = AppFiles.BEFORE_RESTORE
  }
}
