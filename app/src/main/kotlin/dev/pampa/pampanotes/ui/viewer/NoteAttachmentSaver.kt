package dev.pampa.pampanotes.ui.viewer

import androidx.annotation.VisibleForTesting
import dev.antigravity.fluidengine.ink.FluidInkCodec
import dev.antigravity.fluidengine.ink.FluidInkStroke
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.db.SourceStatus
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.files.FilesInUse
import dev.pampa.pampanotes.core.files.Hashing
import dev.pampa.pampanotes.core.model.Ids
import dev.pampa.pampanotes.core.repo.DatabaseTransactions
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.work.WorkScheduler
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Codice di errore indipendente dalla lingua per i salvataggi di allegati in-app. */
enum class AttachmentSaveError {
  INVALID_NOTE,
  EMPTY_OUTPUT,
}

class AttachmentSaveException(val kind: AttachmentSaveError) : IOException(kind.name)

/**
 * Dati modificabili (`engine-ink`) da committare atomicamente insieme all'allegato prodotto:
 * `.base` porta `BLANK` per uno schizzo o `BASE:<sourceId>` per un'annotazione su una fonte base,
 * cosi' una scrittura parziale non puo' mai trasformare un'annotazione in uno schizzo bianco.
 */
data class InkSidecarPayload(
  val strokes: List<FluidInkStroke>,
  val baseSourceId: String?,
)

/** Specifica di un allegato da preparare e committare in blocco con [NoteAttachmentSaver.saveBatchAtomic]. */
data class PendingAttachmentSpec(
  val displayName: String,
  val mime: String,
  val kind: SourceKind,
  val detail: String? = null,
  val writeContent: suspend (OutputStream) -> Unit,
)

/**
 * Salva in modo atomico e protetto da [FilesInUse] uno o piu' nuovi file prodotti in-app
 * (annotazione `engine-ink`, schizzo a mano libera, documento scansionato `engine-scan`) fra le
 * fonti della nota.
 *
 * Non sovrascrive mai un originale esistente: genera sempre nuovi `SourceEntity` e nuovi file in
 * `filesDir/sources/` (e opzionalmente i sidecar `.ink`/`.base` prima del commit Room), pulendo
 * tutti gli artefatti temporanei in caso di errore.
 */
@Singleton
class NoteAttachmentSaver private constructor(
  private val files: AppFiles,
  private val sources: SourceDao,
  private val notes: NoteRepository,
  private val inUse: FilesInUse,
  private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
  private val onCommitted: suspend () -> Unit,
) {
  @Inject
  constructor(
    files: AppFiles,
    sources: SourceDao,
    notes: NoteRepository,
    inUse: FilesInUse,
    transactions: DatabaseTransactions,
    settingsStore: PampaSettingsStore,
    scheduler: WorkScheduler,
  ) : this(
    files = files,
    sources = sources,
    notes = notes,
    inUse = inUse,
    runInTransaction = { block -> transactions.run(block) },
    onCommitted = {
      val settings = settingsStore.current()
      // `archiveSoon`/`syncSoon` accodano un giro successivo se uno e' gia' in corsa (evitando
      // che `KEEP` perda il file appena salvato mentre un worker ha gia' letto il proprio snapshot).
      if (settings.archiveEnabled) scheduler.archiveSoon(settings.archiveOnlyUnmetered)
      if (settings.syncEnabled) scheduler.syncSoon()
    },
  )

  @VisibleForTesting
  internal constructor(
    files: AppFiles,
    sources: SourceDao,
    notes: NoteRepository,
    inUse: FilesInUse,
  ) : this(
    files = files,
    sources = sources,
    notes = notes,
    inUse = inUse,
    runInTransaction = { block -> block() },
    onCommitted = {},
  )

  /**
   * Scrive i byte tramite [writeContent] su un file temporaneo, lo sposta nella cartella `sources`
   * tenendolo protetto in [FilesInUse], scrive l'eventuale [inkSidecar] prima del commit e registra
   * la riga in Room. Se un qualunque passo prima del commit fallisce, tutto viene ripulito.
   */
  suspend fun saveNewSource(
    noteId: String,
    displayName: String,
    mime: String,
    kind: SourceKind,
    detail: String? = null,
    inkSidecar: InkSidecarPayload? = null,
    writeContent: suspend (OutputStream) -> Unit,
  ): SourceEntity = withContext(Dispatchers.IO) {
    if (noteId.isBlank()) throw AttachmentSaveException(AttachmentSaveError.INVALID_NOTE)
    val sourceId = Ids.newId()
    val cleanName = displayName.trim().ifEmpty { "documento" }
    val storedName = files.newSourceName(sourceId, cleanName, mime)
    val temp = files.tempFile(prefix = "attach", suffix = ".tmp")
    val dest = files.sourceFile(storedName)
    val inkFile = files.inkFile(sourceId)
    val metaFile = files.inkMetaFile(sourceId)
    val holdKey = setOf(FilesInUse.source(storedName))
    val owner = Any()
    var committed = false
    inUse.hold(holdKey, HOLD_MS, owner = owner)
    try {
      writeAtomically(temp, dest, writeContent)
      if (inkSidecar != null) {
        writeSidecarAtomically(sourceId, inkSidecar)
      }
      val sha = dest.inputStream().buffered().use(Hashing::sha256)
      val size = dest.length()
      val now = System.currentTimeMillis()
      val entity = SourceEntity(
        id = sourceId,
        noteId = noteId,
        kind = kind,
        originalName = cleanName,
        mime = mime,
        sizeBytes = size,
        sha256 = sha,
        storedFileName = storedName,
        extractedChars = 0,
        status = SourceStatus.OK,
        detail = detail,
        importedAt = now,
      )
      withContext(NonCancellable) {
        sources.upsert(entity)
        committed = true
        runCatching { notes.touch(noteId) }
        runCatching { onCommitted() }
      }
      entity
    } catch (error: Throwable) {
      runCatching { temp.delete() }
      if (!committed) {
        runCatching { dest.delete() }
        if (inkSidecar != null) {
          runCatching { inkFile.delete() }
          runCatching { metaFile.delete() }
        }
      }
      throw error
    } finally {
      inUse.release(holdKey, owner = owner)
    }
  }

  /**
   * Commit a due fasi per scansioni (singolo PDF o piu' immagini JPEG, anche con creazione di una
   * nuova nota):
   * 1. prepara e verifica TUTTI i file su disco (calcolando SHA-256 e dimensione) PRIMA di creare
   *    note o inserire righe nel DB;
   * 2. dentro una sola transazione SQLite risolve/crea la nota ([resolveNoteId]) e inserisce tutte
   *    le righe `SourceEntity`. Se un passaggio fallisce, nessun file orfano ne' nota vuota resta.
   */
  suspend fun saveBatchAtomic(
    specs: List<PendingAttachmentSpec>,
    resolveNoteId: suspend () -> String,
  ): Pair<String, List<SourceEntity>> = withContext(Dispatchers.IO) {
    require(specs.isNotEmpty()) { "specs must not be empty" }
    data class Staged(
      val sourceId: String,
      val cleanName: String,
      val storedName: String,
      val dest: File,
      val mime: String,
      val kind: SourceKind,
      val detail: String?,
      val sha: String,
      val size: Long,
    )

    val staged = ArrayList<Staged>(specs.size)
    val holdKeys = HashSet<String>(specs.size)
    val owner = Any()
    var committed = false
    try {
      for (spec in specs) {
        val sourceId = Ids.newId()
        val cleanName = spec.displayName.trim().ifEmpty { "documento" }
        val storedName = files.newSourceName(sourceId, cleanName, spec.mime)
        val dest = files.sourceFile(storedName)
        val key = FilesInUse.source(storedName)
        holdKeys += key
        inUse.hold(setOf(key), HOLD_MS, owner = owner)
        val temp = files.tempFile(prefix = "attach", suffix = ".tmp")
        val sha: String
        val size: Long
        try {
          writeAtomically(temp, dest, spec.writeContent)
          sha = dest.inputStream().buffered().use(Hashing::sha256)
          size = dest.length()
        } catch (e: Throwable) {
          runCatching { temp.delete() }
          runCatching { dest.delete() }
          throw e
        }
        staged += Staged(
          sourceId = sourceId,
          cleanName = cleanName,
          storedName = storedName,
          dest = dest,
          mime = spec.mime,
          kind = spec.kind,
          detail = spec.detail,
          sha = sha,
          size = size,
        )
      }

      var resolvedNoteId = ""
      var entities: List<SourceEntity> = emptyList()
      withContext(NonCancellable) {
        runInTransaction {
          val noteId = resolveNoteId()
          if (noteId.isBlank()) throw AttachmentSaveException(AttachmentSaveError.INVALID_NOTE)
          val now = System.currentTimeMillis()
          val built = staged.mapIndexed { idx, item ->
            SourceEntity(
              id = item.sourceId,
              noteId = noteId,
              kind = item.kind,
              originalName = item.cleanName,
              mime = item.mime,
              sizeBytes = item.size,
              sha256 = item.sha,
              storedFileName = item.storedName,
              extractedChars = 0,
              status = SourceStatus.OK,
              detail = item.detail,
              importedAt = now + idx,
            )
          }
          for (entity in built) {
            sources.upsert(entity)
          }
          resolvedNoteId = noteId
          entities = built
        }
        committed = true
        runCatching { notes.touch(resolvedNoteId) }
        runCatching { onCommitted() }
      }
      resolvedNoteId to entities
    } catch (error: Throwable) {
      if (!committed) {
        staged.forEach { runCatching { it.dest.delete() } }
      }
      throw error
    } finally {
      if (holdKeys.isNotEmpty()) inUse.release(holdKeys, owner = owner)
    }
  }

  /**
   * Scrive i file `.base` e `.ink` in modo atomico (lanciando su errore, senza mai inghiottire
   * fallimenti). Usato sia internamente prima del commit Room sia nei test diretti.
   */
  suspend fun saveInkSidecar(
    sourceId: String,
    strokes: List<FluidInkStroke>,
    baseSourceId: String? = null,
  ) = withContext(Dispatchers.IO) {
    writeSidecarAtomically(sourceId, InkSidecarPayload(strokes, baseSourceId))
  }

  private suspend fun writeAtomically(
    temp: File,
    dest: File,
    writeContent: suspend (OutputStream) -> Unit,
  ) {
    temp.parentFile?.mkdirs()
    temp.outputStream().buffered().use { out ->
      writeContent(out)
      out.flush()
    }
    if (!temp.exists() || temp.length() <= 0L) {
      throw AttachmentSaveException(AttachmentSaveError.EMPTY_OUTPUT)
    }
    dest.parentFile?.mkdirs()
    if (!temp.renameTo(dest)) {
      temp.copyTo(dest, overwrite = true)
      temp.delete()
    }
  }

  private fun writeSidecarAtomically(sourceId: String, payload: InkSidecarPayload) {
    val inkFile = files.inkFile(sourceId)
    val metaFile = files.inkMetaFile(sourceId)
    inkFile.parentFile?.mkdirs()
    val metaTemp = File(metaFile.parentFile, "${metaFile.name}.${UUID.randomUUID()}.tmp")
    val inkTemp = File(inkFile.parentFile, "${inkFile.name}.${UUID.randomUUID()}.tmp")
    val metaMarker = payload.baseSourceId?.trim()?.takeIf { it.isNotBlank() }?.let { "$BASE_PREFIX$it" } ?: BLANK_MARKER
    try {
      metaTemp.writeText(metaMarker)
      if (!metaTemp.renameTo(metaFile)) {
        metaTemp.copyTo(metaFile, overwrite = true)
        metaTemp.delete()
      }
      inkTemp.outputStream().buffered().use { out ->
        FluidInkCodec.write(payload.strokes, out)
        out.flush()
      }
      if (!inkTemp.renameTo(inkFile)) {
        inkTemp.copyTo(inkFile, overwrite = true)
        inkTemp.delete()
      }
    } catch (error: Throwable) {
      runCatching { metaTemp.delete() }
      runCatching { inkTemp.delete() }
      runCatching { metaFile.delete() }
      runCatching { inkFile.delete() }
      throw error
    }
  }

  /** Copia un file gia' scritto su disco (es. PDF o JPEG prodotti da `engine-scan`) come nuova fonte. */
  suspend fun saveExistingFile(
    noteId: String,
    sourceFile: File,
    displayName: String,
    mime: String,
    kind: SourceKind,
    detail: String? = null,
  ): SourceEntity = saveNewSource(
    noteId = noteId,
    displayName = displayName,
    mime = mime,
    kind = kind,
    detail = detail,
  ) { out ->
    sourceFile.inputStream().buffered().use { input -> input.copyTo(out) }
  }

  companion object {
    private const val HOLD_MS = 10 * 60 * 1000L
    internal const val BLANK_MARKER = "BLANK"
    internal const val BASE_PREFIX = "BASE:"

    /** Nome leggibile per la copia annotata senza sovrascrivere l'originale. */
    fun annotatedDisplayName(originalName: String, suffixLabel: String, extension: String): String {
      val cleanExt = extension.trimStart('.').lowercase()
      val base = originalName.trim().substringBeforeLast('.', originalName.trim()).ifEmpty { "documento" }
      val tagged = if (base.endsWith(" ($suffixLabel)")) base else "$base ($suffixLabel)"
      return "$tagged.$cleanExt"
    }
  }
}
