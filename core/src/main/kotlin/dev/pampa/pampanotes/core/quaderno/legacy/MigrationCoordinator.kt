package dev.pampa.pampanotes.core.quaderno.legacy

import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.newId
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class MigrationPhase { PREPARING, SNAPSHOT, CONVERTING, VERIFYING, COMPLETED, ROLLED_BACK }

enum class MigrationItemStatus { PENDING, CONVERTED, VERIFIED, FAILED }

@Serializable
data class MigrationItemRecord(
  val sourceKey: String,
  val relativePath: String,
  val sha256: String,
  val locked: Boolean = false,
  val status: MigrationItemStatus = MigrationItemStatus.PENDING,
  val noteIds: List<String> = emptyList(),
  val error: String? = null,
)

@Serializable
data class MigrationJournal(
  val version: Int = 1,
  val phase: MigrationPhase = MigrationPhase.PREPARING,
  val items: List<MigrationItemRecord> = emptyList(),
)

data class MigrationOutcome(
  val journal: MigrationJournal,
  val verifiedNotes: Int,
  val failedItems: Int,
  val skippedAlreadyVerified: Int,
)

/**
 * Q11 (`DOCUMENTO.md` §5, T09/T19) · Coordinatore di migrazione **strettamente confinato in sandbox**:
 * - Opera esclusivamente sulle directory esplicite passate dal chiamante (`sourceDir`, `targetStoreDir`, `workspaceDir`),
 *   verificandone disgiunzione canonica e assenza di symlink PRIMA di creare qualsiasi directory (non tocca MAI la
 *   biblioteca reale né il database Room della release).
 * - Persistenza atomica su `workspaceDir/migration-journal.json` (`tmp + fsync + ATOMIC_MOVE`) con pre-registrazione
 *   degli ID generati prima del commit così un'interruzione a metà non lascia mai note orfane o duplicate.
 * - Supporta sorgenti `.md`/`.txt` (via [NotebookMarkdownImport] con decodifica UTF-8 stretta) e archivi legacy
 *   `.pn`/`.zip` (via [LegacyNotebookImport]).
 * - Non accoda mai alcuna trascrizione, non scrive testo sensibile nel journal e conserva fedelmente `locked = true`.
 */
class MigrationCoordinator(
  private val sourceDir: File,
  private val targetStoreDir: File,
  private val workspaceDir: File,
  private val targetFolderId: String = NoteInfo.ROOT,
  private val isLockedSource: (relativePath: String) -> Boolean = { false },
) {
  private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
  private val journalFile = File(workspaceDir, JOURNAL_NAME)
  private val srcCanonical: java.nio.file.Path
  private val targetCanonical: java.nio.file.Path

  init {
    require(NotebookDocument.validId(targetFolderId)) { "Cartella destinazione non valida" }
    require(!Files.isSymbolicLink(sourceDir.toPath()) && sourceDir.isDirectory) {
      "Directory sorgente sandbox non valida"
    }
    require(!Files.isSymbolicLink(targetStoreDir.toPath()) && (!targetStoreDir.exists() || targetStoreDir.isDirectory)) {
      "Directory destinazione sandbox non valida"
    }
    require(!Files.isSymbolicLink(workspaceDir.toPath()) && (!workspaceDir.exists() || workspaceDir.isDirectory)) {
      "Directory workspace sandbox non valida"
    }
    // H7 · Controlla la disgiunzione canonica PRIMA di creare qualsiasi directory sul filesystem.
    val srcPath = sourceDir.canonicalFile.toPath()
    val dstPath = targetStoreDir.canonicalFile.toPath()
    val wsPath = workspaceDir.canonicalFile.toPath()
    require(!dstPath.startsWith(srcPath) && !srcPath.startsWith(dstPath)) { "sourceDir e targetStoreDir devono essere disgiunte" }
    require(!wsPath.startsWith(srcPath) && !srcPath.startsWith(wsPath)) { "sourceDir e workspaceDir devono essere disgiunte" }
    require(!wsPath.startsWith(dstPath) && !dstPath.startsWith(wsPath)) { "targetStoreDir e workspaceDir devono essere disgiunte" }
    require(targetStoreDir.isDirectory || targetStoreDir.mkdirs() || targetStoreDir.isDirectory) {
      "Impossibile creare targetStoreDir"
    }
    require(workspaceDir.isDirectory || workspaceDir.mkdirs() || workspaceDir.isDirectory) {
      "Impossibile creare workspaceDir"
    }
    srcCanonical = srcPath
    targetCanonical = targetStoreDir.canonicalFile.toPath()
  }

  fun readJournal(): MigrationJournal? {
    if (!journalFile.isFile) return null
    require(!Files.isSymbolicLink(journalFile.toPath())) { "Journal sandbox non può essere un symlink" }
    val parsed = try {
      json.decodeFromString<MigrationJournal>(journalFile.readText(Charsets.UTF_8))
    } catch (error: Exception) {
      throw IOException("Journal di migrazione danneggiato", error)
    }
    if (parsed.version != JOURNAL_VERSION) {
      throw IOException("Versione journal non supportata: ${parsed.version}")
    }
    return parsed
  }

  /**
   * Esegue o riprende la migrazione sandbox. Se [failAfterConversions] è > 0 (solo per prove di ripresa),
   * interrompe dopo quel numero di conversioni lasciando il journal durevole pronto per il resume.
   */
  fun run(failAfterConversions: Int? = null): MigrationOutcome {
    val existing = readJournal()
    val byKey = existing?.items?.associateBy { it.sourceKey }?.toMutableMap() ?: linkedMapOf()

    // 1. PREPARING / SNAPSHOT: inventario deterministico ordinato dei file nella sandbox sorgente (zero symlink).
    val discovered = mutableListOf<MigrationItemRecord>()
    sourceDir.walkTopDown()
      .onEnter { dir -> !Files.isSymbolicLink(dir.toPath()) }
      .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }
      .sortedBy { it.relativeTo(sourceDir).invariantSeparatorsPath }
      .forEach { file ->
        val rel = file.relativeTo(sourceDir).invariantSeparatorsPath
        val ext = file.extension.lowercase()
        if (ext !in SUPPORTED_EXTENSIONS) return@forEach
        require(file.canonicalFile.toPath().startsWith(srcCanonical))
        val sha = NotebookArchive.sha256(file)
        val key = "$rel#$sha"
        val lockedNow = isLockedSource(rel)
        val prior = byKey[key]
        val verifiedStillValid = prior != null &&
          prior.status == MigrationItemStatus.VERIFIED &&
          prior.locked == lockedNow &&
          prior.noteIds.isNotEmpty() &&
          prior.noteIds.all(::targetNoteExistsSafe)
        val convertedStillValid = prior != null &&
          prior.status == MigrationItemStatus.CONVERTED &&
          prior.locked == lockedNow &&
          prior.noteIds.isNotEmpty() &&
          prior.noteIds.all(::targetNoteExistsSafe)
        discovered += when {
          verifiedStillValid -> prior!!
          convertedStillValid -> prior!!
          else -> MigrationItemRecord(
            sourceKey = key,
            relativePath = rel,
            sha256 = sha,
            locked = lockedNow,
            status = MigrationItemStatus.PENDING,
            noteIds = prior?.noteIds.orEmpty(),
          )
        }
      }

    var journal = MigrationJournal(phase = MigrationPhase.SNAPSHOT, items = discovered)
    writeJournalAtomic(journal)

    // 2. CONVERTING: converte solo gli item `PENDING` o `FAILED` (saltando `VERIFIED` e `CONVERTED`).
    val store = NotebookStore(targetStoreDir)
    val mutableItems = discovered.toMutableList()
    var skippedVerified = 0
    var convertedInThisRun = 0

    journal = journal.copy(phase = MigrationPhase.CONVERTING)
    writeJournalAtomic(journal)

    for (idx in mutableItems.indices) {
      val item = mutableItems[idx]
      if (item.status == MigrationItemStatus.VERIFIED) {
        skippedVerified++
        continue
      }
      if (item.status == MigrationItemStatus.CONVERTED && item.noteIds.isNotEmpty()) {
        continue
      }
      if (failAfterConversions != null && convertedInThisRun >= failAfterConversions) {
        writeJournalAtomic(journal.copy(phase = MigrationPhase.CONVERTING, items = mutableItems.toList()))
        throw InterruptedMigrationException("Interruzione simulata dopo $convertedInThisRun conversioni")
      }
      // H7 · Rimuove eventuali residui `.pn` di tentativi falliti/precedenti prima di riconvertire.
      item.noteIds.forEach(::deleteTargetNoteSafe)
      val srcFile = File(sourceDir, item.relativePath)
      val updated = try {
        val createdIds = convertSingle(srcFile, item, store) { reservedIds ->
          mutableItems[idx] = item.copy(status = MigrationItemStatus.PENDING, noteIds = reservedIds, error = null)
          writeJournalAtomic(journal.copy(phase = MigrationPhase.CONVERTING, items = mutableItems.toList()))
        }
        convertedInThisRun++
        item.copy(status = MigrationItemStatus.CONVERTED, noteIds = createdIds, error = null)
      } catch (error: Exception) {
        // H7 · Mai scrivere `error.message` (potrebbe contenere frammenti sensibili D54) nel journal in chiaro.
        item.copy(status = MigrationItemStatus.FAILED, noteIds = emptyList(), error = error.javaClass.simpleName)
      }
      mutableItems[idx] = updated
      journal = journal.copy(phase = MigrationPhase.CONVERTING, items = mutableItems.toList())
      writeJournalAtomic(journal)
    }

    // 3. VERIFYING: riapre ogni nota convertita in un `NotebookStore` pulito verificando integrità, asset e D54.
    journal = journal.copy(phase = MigrationPhase.VERIFYING, items = mutableItems.toList())
    writeJournalAtomic(journal)
    val verifier = NotebookStore(targetStoreDir)
    var verifiedNotes = 0
    var failedItems = 0

    for (idx in mutableItems.indices) {
      val item = mutableItems[idx]
      when (item.status) {
        MigrationItemStatus.VERIFIED -> {
          verifiedNotes += item.noteIds.size
        }
        MigrationItemStatus.CONVERTED -> {
          val ok = try {
            require(item.noteIds.isNotEmpty())
            for (noteId in item.noteIds) {
              val loaded = verifier.load(noteId)
              loaded.validate()
              require(loaded.draft == null)
              require(loaded.missingMedia.isEmpty())
              require(loaded.info.locked == item.locked)
              require(loaded.recordings.all { it.deferred.isEmpty() })
              for (asset in loaded.assets()) {
                verifier.verifyAsset(noteId, asset)
              }
            }
            true
          } catch (_: Exception) {
            false
          }
          if (ok) {
            mutableItems[idx] = item.copy(status = MigrationItemStatus.VERIFIED, error = null)
            verifiedNotes += item.noteIds.size
          } else {
            mutableItems[idx] = item.copy(status = MigrationItemStatus.FAILED, error = "VerificationFailed")
            failedItems++
          }
        }
        MigrationItemStatus.FAILED, MigrationItemStatus.PENDING -> {
          failedItems++
        }
      }
    }

    val finalPhase = if (failedItems == 0) MigrationPhase.COMPLETED else MigrationPhase.CONVERTING
    journal = journal.copy(phase = finalPhase, items = mutableItems.toList())
    writeJournalAtomic(journal)
    return MigrationOutcome(
      journal = journal,
      verifiedNotes = verifiedNotes,
      failedItems = failedItems,
      skippedAlreadyVerified = skippedVerified,
    )
  }

  /**
   * Annulla in modo non distruttivo solo gli output prodotti nella sandbox `targetStoreDir` registrati nel journal,
   * validando strettamente UUID e confinamento canonico nella sandbox e lasciando `sourceDir` completamente intatta.
   */
  fun rollback(): MigrationJournal {
    val current = readJournal() ?: MigrationJournal()
    for (item in current.items) {
      for (noteId in item.noteIds) {
        deleteTargetNoteSafe(noteId)
      }
    }
    val rolled = current.copy(
      phase = MigrationPhase.ROLLED_BACK,
      items = current.items.map { it.copy(status = MigrationItemStatus.PENDING, noteIds = emptyList(), error = null) },
    )
    writeJournalAtomic(rolled)
    return rolled
  }

  private fun targetNoteExistsSafe(noteId: String): Boolean {
    if (!NotebookDocument.validId(noteId)) return false
    val pn = File(targetStoreDir, "$noteId.pn")
    if (Files.isSymbolicLink(pn.toPath()) || !pn.isFile) return false
    return pn.canonicalFile.toPath().parent == targetCanonical
  }

  private fun deleteTargetNoteSafe(noteId: String) {
    if (!NotebookDocument.validId(noteId)) return
    for (suffix in TARGET_NOTE_SUFFIXES) {
      val f = File(targetStoreDir, "$noteId.pn$suffix")
      if (Files.isSymbolicLink(f.toPath())) continue
      if (f.canonicalFile.toPath().parent != targetCanonical) continue
      if (f.isFile) f.delete()
    }
  }

  private fun convertSingle(
    srcFile: File,
    item: MigrationItemRecord,
    store: NotebookStore,
    reserveIds: (List<String>) -> Unit,
  ): List<String> {
    require(!Files.isSymbolicLink(srcFile.toPath()) && srcFile.isFile) { "Sorgente non valida" }
    require(srcFile.canonicalFile.toPath().startsWith(srcCanonical)) { "Sorgente fuori sandbox" }
    return when (srcFile.extension.lowercase()) {
      "md", "txt" -> {
        val len = srcFile.length()
        require(len in 1L..MAX_TEXT_BYTES) { "File Markdown/testo vuoto o oltre il limite consentito" }
        val rawBytes = srcFile.readBytes()
        require(rawBytes.none { it == 0.toByte() }) { "Byte NUL rilevati nel file testuale" }
        val decoded = Charsets.UTF_8.newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(rawBytes))
          .toString()
          .removePrefix("\uFEFF")
        val fallbackTitle = srcFile.nameWithoutExtension
        val prepared = NotebookMarkdownImport.parse(
          markdown = decoded,
          title = fallbackTitle,
          folderId = targetFolderId,
          preserveOriginal = true,
          rawOriginalBytes = rawBytes,
        )
        // Lotto BL · Half a text is not a migrated text: the source stays where it is, and the item says that it failed.
        require(MarkdownImportWarning.TRUNCATED_LARGE_INPUT !in prepared.warnings) { "Testo oltre il limite di una nota" }
        val preId = newId()
        reserveIds(listOf(preId))
        val doc = prepared.document.copy(
          info = prepared.document.info.copy(id = preId, locked = item.locked),
        )
        val scratch = Files.createTempDirectory(workspaceDir.toPath(), ".md-orig-").toFile()
        try {
          val origAsset = prepared.originalAsset
          val origBytes = prepared.originalBytes
          val assets = if (origAsset != null && origBytes != null) {
            val tmp = File(scratch, "${origAsset.sha256}.md").apply { writeBytes(origBytes) }
            mapOf(origAsset.sha256 to tmp)
          } else emptyMap()
          val saved = store.save(doc, assets)
          listOf(saved.info.id)
        } catch (error: Throwable) {
          deleteTargetNoteSafe(preId)
          throw error
        } finally {
          scratch.deleteRecursively()
        }
      }
      "pn", "zip" -> {
        val scratch = Files.createTempDirectory(workspaceDir.toPath(), ".legacy-mig-").toFile()
        var reserved = emptyList<String>()
        try {
          val prepared = LegacyNotebookImport.prepare(srcFile, scratch, folderId = targetFolderId)
          val preIds = prepared.documents.map { newId() }
          reserved = preIds
          reserveIds(preIds)
          prepared.documents.zip(preIds).map { (doc, preId) ->
            val adjusted = doc.copy(
              info = doc.info.copy(
                id = preId,
                locked = if (item.locked) true else doc.info.locked,
              ),
            )
            store.save(adjusted, prepared.assets).info.id
          }
        } catch (error: Throwable) {
          // H7 · Pulisce tutti gli ID riservati (incluso l'elemento fallito a metà) evitando file orfani su disco.
          reserved.forEach(::deleteTargetNoteSafe)
          throw error
        } finally {
          scratch.deleteRecursively()
        }
      }
      else -> throw IllegalArgumentException("Estensione non supportata: ${srcFile.extension}")
    }
  }

  private fun writeJournalAtomic(journal: MigrationJournal) {
    val tmp = File(workspaceDir, "$JOURNAL_NAME.tmp")
    try {
      FileOutputStream(tmp).use { out ->
        out.write(json.encodeToString(journal).encodeToByteArray())
        out.fd.sync()
      }
      try {
        Files.move(tmp.toPath(), journalFile.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
      } catch (_: Exception) {
        Files.move(tmp.toPath(), journalFile.toPath(), REPLACE_EXISTING)
      }
      runCatching { FileChannel.open(workspaceDir.toPath(), READ).use { it.force(true) } }
    } finally {
      if (tmp.exists()) tmp.delete()
    }
  }

  companion object {
    const val JOURNAL_NAME = "migration-journal.json"
    private const val JOURNAL_VERSION = 1
    private const val MAX_TEXT_BYTES = 8L shl 20
    private val SUPPORTED_EXTENSIONS = setOf("md", "txt", "pn", "zip")
    private val TARGET_NOTE_SUFFIXES = listOf("", ".pending", ".next", ".rollback")
  }
}

class InterruptedMigrationException(message: String) : RuntimeException(message)
