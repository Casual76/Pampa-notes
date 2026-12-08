package dev.pampa.pampanotes.ui.sharein

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.antigravity.fluidengine.sharein.FluidShareInContent
import dev.antigravity.fluidengine.sharein.FluidShareInDestination
import dev.antigravity.fluidengine.sharein.FluidShareInFiles
import dev.antigravity.fluidengine.sharein.FluidShareInPolicy
import dev.antigravity.fluidengine.sharein.FluidShareInReviewCopy
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Folder
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.db.SourceStatus
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.files.Hashing
import dev.pampa.pampanotes.core.importing.AudioPlacement
import dev.pampa.pampanotes.core.importing.ImportCoordinator
import dev.pampa.pampanotes.core.importing.ImportTarget
import dev.pampa.pampanotes.core.importing.PampaBundleImporter
import dev.pampa.pampanotes.core.model.Ids
import dev.pampa.pampanotes.core.repo.FolderRepository
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.search.PampaSearchEngine
import dev.pampa.pampanotes.ui.importing.ImportRequest
import dev.pampa.pampanotes.ui.importing.ImportRequestHolder
import dev.pampa.pampanotes.work.WorkScheduler
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Esito di un salvataggio dal foglio `engine-share-in`. */
sealed interface ShareInSaveResult {
  /** Contenuto salvato direttamente dal foglio nella nota [noteId]. */
  data class Saved(val noteId: String, val destination: FluidShareInDestination) : ShareInSaveResult

  /**
   * File complessi (`.pn`, `.sdocx`, audio) presi in carico atomicamente e consegnati a
   * [ImportRequestHolder]: l'attivita' deve aprire `MainActivity` sul wizard di import.
   */
  data class OpenWizard(val destination: FluidShareInDestination) : ShareInSaveResult
}

/** Copia dall'esito incerto trovata in una cartella d'arrivo (`FluidShareInFiles.copiesToReview`, F8.118/F8.154). */
data class PendingReviewCopy(
  val sessionFolder: File,
  val copy: FluidShareInReviewCopy,
) {
  val key: String get() = "${sessionFolder.name}/${copy.file.name}"
}

/**
 * Motore di salvataggio e recupero per `engine-share-in`.
 *
 * Rispetta tutti i contratti dell'engine:
 * - copie private fuori dalla cache (`filesDir/arrivals`, F8.88 E-55);
 * - `FluidShareInFiles.release(folder, files)` prima di spostare/importare le copie (F8.108 E-79);
 * - uso di `content.nameOf(file)` per il nome finale (F8.97 E-71);
 * - pulizia sempre tramite `FluidShareInFiles.dropNow(folder)` / `clean(...)` (mai `deleteRecursively`,
 *   cosi' le `copiesToReview` restano protette, F8.118/F8.154).
 */
@Singleton
class ShareInSaver @Inject constructor(
  @ApplicationContext private val context: Context,
  private val folders: FolderRepository,
  private val notes: NoteRepository,
  private val sources: SourceDao,
  private val files: AppFiles,
  private val coordinator: ImportCoordinator,
  private val bundleImporter: PampaBundleImporter,
  private val importRequests: ImportRequestHolder,
  private val settingsStore: PampaSettingsStore,
  private val scheduler: WorkScheduler,
) {

  /**
   * Nota gia' creata durante un tentativo parzialmente riuscito dello stesso foglio (`sessionFolder`
   * + `destination.id`): un retry sullo stesso foglio accoda i file rimasti nella stessa nota
   * invece di crearne una seconda.
   */
  private val partialNoteBySession = ConcurrentHashMap<String, String>()

  /**
   * Mappa `canonicalPath -> sha256` degli originali gia' persistiti nel DB in questa sessione
   * Share-In la cui cancellazione dal disco (`original.delete()`) e' fallita: impedisce una doppia
   * importazione al retry (anche cambiando destinazione), senza mai scartare ne' cancellare un
   * diverso allegato omonimo eventualmente ricreato dall'engine sullo stesso percorso dopo una
   * cancellazione riuscita.
   */
  private val persistedFilesBySession = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

  /** Ultima nota creata/aggiornata in questa sessione Share-In (fallback se tutti i file erano gia' persistiti). */
  private val lastPersistedNoteBySession = ConcurrentHashMap<String, String>()

  suspend fun isPersonalDestination(destinationId: String): Boolean = withContext(Dispatchers.IO) {
    val allFolders = folders.all()
    val personalIds = dev.pampa.pampanotes.core.repo.PersonalScope.folderIds(allFolders)
    if (personalIds.isEmpty()) return@withContext false
    when {
      destinationId.startsWith(PREFIX_NOTE) -> {
        val noteId = destinationId.removePrefix(PREFIX_NOTE)
        val note = notes.get(noteId) ?: return@withContext false
        note.folderId in personalIds
      }
      destinationId.startsWith(PREFIX_FOLDER) -> {
        val folderId = destinationId.removePrefix(PREFIX_FOLDER)
        folderId in personalIds
      }
      else -> false
    }
  }

  /**
   * Ritira dal chooser Android (`ShortcutManagerCompat`) le scorciatoie Direct Share protette:
   * - se il blocco globale dell'app e' attivo, rimuove tutte le scorciatoie `fluid-share-in:`;
   * - se e' attivo solo il blocco di Registrazioni, rimuove le scorciatoie di note/cartelle personali.
   */
  suspend fun pruneProtectedShortcuts(
    appLockEnabled: Boolean,
    lockRecordingsSection: Boolean,
  ) = withContext(Dispatchers.IO) {
    if (!appLockEnabled && !lockRecordingsSection) return@withContext
    val flags = androidx.core.content.pm.ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or
      androidx.core.content.pm.ShortcutManagerCompat.FLAG_MATCH_CACHED
    val published = runCatching {
      androidx.core.content.pm.ShortcutManagerCompat.getShortcuts(context, flags)
    }.getOrDefault(emptyList())
    val shareShortcuts = published.filter { it.id.startsWith(SHORTCUT_PREFIX) }
    if (shareShortcuts.isEmpty()) return@withContext
    val toRemove = if (appLockEnabled) {
      shareShortcuts.map { it.id }
    } else {
      val allFolders = folders.all()
      val personalIds = dev.pampa.pampanotes.core.repo.PersonalScope.folderIds(allFolders)
      shareShortcuts.mapNotNull { info ->
        val destId = info.id.removePrefix(SHORTCUT_PREFIX)
        val isPersonalOrMissing = when {
          destId.startsWith(PREFIX_NOTE) -> {
            val note = notes.get(destId.removePrefix(PREFIX_NOTE))
            note == null || note.folderId in personalIds
          }
          destId.startsWith(PREFIX_FOLDER) -> {
            val folderId = destId.removePrefix(PREFIX_FOLDER)
            folderId in personalIds || allFolders.none { it.id == folderId }
          }
          else -> false
        }
        info.id.takeIf { isPersonalOrMissing }
      }
    }
    if (toRemove.isNotEmpty()) {
      runCatching { androidx.core.content.pm.ShortcutManagerCompat.removeDynamicShortcuts(context, toRemove) }
      runCatching { androidx.core.content.pm.ShortcutManagerCompat.removeLongLivedShortcuts(context, toRemove) }
    }
  }

  suspend fun loadDestinations(
    newNoteInFolderLabel: String,
    defaultFolderLabel: String,
    excludePersonal: Boolean = false,
  ): List<FluidShareInDestination> = withContext(Dispatchers.IO) {
    val allFolders = folders.all()
    val personalIds = if (excludePersonal) dev.pampa.pampanotes.core.repo.PersonalScope.folderIds(allFolders) else emptySet()
    val foldersById = allFolders.associateBy { it.id }
    val recentNotes = notes.all()
      .let { list -> if (excludePersonal) list.filterNot { it.folderId in personalIds } else list }
      .take(MAX_RECENT_NOTES)

    val list = ArrayList<FluidShareInDestination>()
    for (note in recentNotes) {
      val path = PampaSearchEngine.buildFolderPath(note.folderId, foldersById)
      list.add(
        FluidShareInDestination(
          id = "$PREFIX_NOTE${note.id}",
          title = note.title,
          subtitle = path,
          icon = FluidIcons.Description,
        ),
      )
    }
    val topFolders = allFolders
      .let { list -> if (excludePersonal) list.filterNot { it.id in personalIds } else list }
      .sortedWith(compareBy({ it.isPersonal }, { it.sortOrder }, { it.name.lowercase(Locale.ROOT) }))
    for (folder in topFolders.take(MAX_FOLDERS)) {
      list.add(
        FluidShareInDestination(
          id = "$PREFIX_FOLDER${folder.id}",
          title = folder.name,
          subtitle = newNoteInFolderLabel,
          icon = FluidIcons.Folder,
        ),
      )
    }
    if (list.isEmpty()) {
      list.add(
        FluidShareInDestination(
          id = DEST_DEFAULT,
          title = defaultFolderLabel,
          subtitle = newNoteInFolderLabel,
          icon = FluidIcons.Folder,
        ),
      )
    }
    list
  }

  suspend fun save(
    destination: FluidShareInDestination,
    content: FluidShareInContent,
    sessionFolder: File?,
    untitledNote: String,
    defaultFolderName: String,
    excludePersonal: Boolean = false,
  ): ShareInSaveResult = withContext(Dispatchers.IO) {
    if (excludePersonal && isPersonalDestination(destination.id)) {
      throw SecurityException("La sezione Registrazioni è bloccata.")
    }
    if (content.files.isNotEmpty()) {
      return@withContext saveFiles(
        destination = destination,
        content = content,
        sessionFolder = sessionFolder,
        untitledNote = untitledNote,
        defaultFolderName = defaultFolderName,
      )
    }
    saveTextOrLink(
      destination = destination,
      content = content,
      untitledNote = untitledNote,
      defaultFolderName = defaultFolderName,
    )
  }

  private suspend fun saveFiles(
    destination: FluidShareInDestination,
    content: FluidShareInContent,
    sessionFolder: File?,
    untitledNote: String,
    defaultFolderName: String,
  ): ShareInSaveResult {
    // Su un eventuale retry dopo un salvataggio parziale, i file gia' archiviati nel DB vengono
    // sempre saltati (sia per assenza sul disco sia tramite `persistedFilesBySession` legato alla
    // sola `sessionFolder`, anche se l'utente cambia destinazione prima di riprovare).
    val sessionFolderKey = sessionFolder?.let(::canonicalPathOf)
    val sessionNoteKey = sessionFolderKey?.let { "$it|${destination.id}" }
    val resumedNoteId = sessionNoteKey?.let { key ->
      partialNoteBySession[key]?.takeIf { notes.get(it) != null }
    }
    val alreadyPersisted = sessionFolderKey?.let { persistedFilesBySession[it] }.orEmpty()
    val skippedAlreadyPersisted = LinkedHashMap<String, File>()
    val seenLivePaths = LinkedHashMap<String, File>()
    for (file in content.files) {
      if (!file.isFile) continue
      val path = canonicalPathOf(file)
      val expectedSha = alreadyPersisted[path]
      if (expectedSha != null && runCatching { file.inputStream().use(Hashing::sha256) }.getOrNull() == expectedSha) {
        skippedAlreadyPersisted[path] = file
      } else {
        // Deduplica per percorso canonico: se «Riprova» nell'engine riusa il percorso di un
        // allegato gia' salvato e cancellato, `content.files` puo' contenere due riferimenti allo
        // stesso file; tenendo l'ultimo riferimento lo importiamo una sola volta col nome piu' recente.
        seenLivePaths[path] = file
      }
    }
    val liveFiles = seenLivePaths.values.toList()
    if (liveFiles.isEmpty()) {
      val fallbackNoteId = resumedNoteId ?: sessionFolderKey?.let { key ->
        lastPersistedNoteBySession[key]?.takeIf { notes.get(it) != null }
      }
      if (fallbackNoteId != null) {
        val accompanying = formatTextBody(content.text, content.link, content.subject)
        if (accompanying.isNotBlank()) {
          notes.appendBody(fallbackNoteId, accompanying)
        }
        skippedAlreadyPersisted.values.forEach { file -> runCatching { file.delete() } }
        clearSessionTracking(sessionFolderKey)
        sessionFolder?.let { runCatching { FluidShareInFiles.dropNow(it) } }
        schedulePostSaveWork()
        return ShareInSaveResult.Saved(noteId = fallbackNoteId, destination = destination)
      }
      throw IOException("Nessun file disponibile da salvare.")
    }
    if (needsFullWizard(content, liveFiles)) {
      return saveWizardHandoff(
        destination = destination,
        content = content,
        liveFiles = liveFiles,
        sessionFolder = sessionFolder,
        forceBundle = hasPampaBundle(content, liveFiles),
      )
    }

    // Salvataggio diretto (PDF, DOCX, immagini, testo): ispezioniamo e importiamo PRIMA di
    // rilasciare/cancellare le copie d'arrivo, rifiutando perdite parziali silenziose.
    val stagingDir = File(files.temp, "sharein-${UUID.randomUUID()}").apply { mkdirs() }
    val stagedUris = ArrayList<Uri>(liveFiles.size)
    try {
      for (file in liveFiles) {
        val desiredName = sanitizeFileName(content.nameOf(file))
        val target = uniqueChild(stagingDir, desiredName)
        file.inputStream().use { input ->
          target.outputStream().use { output -> input.copyTo(output) }
        }
        stagedUris.add(Uri.fromFile(target))
      }

      val candidates = coordinator.inspect(stagedUris)
      // Se lo sniffing MIME ha rilevato un `.pn`, `.sdocx` o audio anche senza estensione tipica,
      // deviamo al wizard prima di qualunque scrittura sul database.
      if (candidates.any { it.bundle != null || it.isAudio || it.isSamsungNote }) {
        candidates.forEach { it.file?.delete() }
        return saveWizardHandoff(
          destination = destination,
          content = content,
          liveFiles = liveFiles,
          sessionFolder = sessionFolder,
          forceBundle = candidates.any { it.bundle != null },
        )
      }

      val broken = candidates.filter { it.inspectionError != null || it.file == null }
      if (candidates.isEmpty() || broken.isNotEmpty()) {
        candidates.forEach { it.file?.delete() }
        val detail = broken.firstOrNull()?.let { "${it.displayName}: ${it.inspectionError ?: "file non disponibile"}" }
          ?: "Nessun file leggibile da salvare."
        throw IOException(detail)
      }

      val target = if (resumedNoteId != null) {
        ImportTarget.ExistingNote(resumedNoteId)
      } else {
        resolveImportTarget(
          destination = destination,
          suggestedTitle = content.subject?.takeIf { it.isNotBlank() }
            ?: liveFiles.firstOrNull()?.let { content.nameOf(it).substringBeforeLast('.') }?.takeIf { it.isNotBlank() }
            ?: untitledNote,
          defaultFolderName = defaultFolderName,
        )
      }
      // Importiamo un documento alla volta con `onItemPersisted` invocato subito dopo
      // `importDocument` (prima di `applyDates`): appena la fonte e' scritta nel DB memorizziamo
      // `noteId` per eventuali retry e rilasciamo/eliminiamo l'originale, evitando sia duplicati
      // sia seconde note anche se `applyDates` o un allegato successivo solleva eccezione.
      var currentTarget: ImportTarget = target
      var resolvedNoteId: String? = (target as? ImportTarget.ExistingNote)?.noteId
      var failedCount = 0
      var firstError: Exception? = null
      for ((index, candidate) in candidates.withIndex()) {
        val original = liveFiles.getOrNull(index)
        var itemPersisted = false
        try {
          val singleOutcome = coordinator.importAll(
            candidates = listOf(candidate),
            target = currentTarget,
            audioPlacement = AudioPlacement.NewSession(),
            onItemPersisted = { noteId, item ->
              if (resolvedNoteId == null) {
                resolvedNoteId = noteId
                currentTarget = ImportTarget.ExistingNote(noteId)
              }
              if (sessionNoteKey != null) {
                partialNoteBySession[sessionNoteKey] = noteId
              }
              if (sessionFolderKey != null) {
                lastPersistedNoteBySession[sessionFolderKey] = noteId
              }
              if (item.candidateId == candidate.id && item.sourceId != null) {
                itemPersisted = true
                if (original != null) {
                  if (sessionFolder != null) FluidShareInFiles.release(sessionFolder, listOf(original))
                  val deleted = runCatching { original.delete() }.getOrDefault(false)
                  if (!deleted && sessionFolderKey != null) {
                    persistedFilesBySession
                      .computeIfAbsent(sessionFolderKey) { ConcurrentHashMap() }[canonicalPathOf(original)] = candidate.sha256
                  }
                }
              }
            },
          )
          if (resolvedNoteId == null) {
            resolvedNoteId = singleOutcome.noteId
            currentTarget = ImportTarget.ExistingNote(singleOutcome.noteId)
            if (sessionNoteKey != null) {
              partialNoteBySession[sessionNoteKey] = singleOutcome.noteId
            }
            if (sessionFolderKey != null) {
              lastPersistedNoteBySession[sessionFolderKey] = singleOutcome.noteId
            }
          }
          if (!itemPersisted) {
            failedCount++
          }
        } catch (error: Exception) {
          if (error is CancellationException) throw error
          failedCount++
          if (firstError == null) firstError = error
        }
      }
      if (failedCount > 0 || firstError != null || resolvedNoteId == null) {
        throw firstError ?: IOException("Uno o piu' file non sono stati salvati: i file mancanti restano disponibili per riprovare.")
      }

      // Eventuale didascalia/link che accompagna il file viene aggiunta al corpo della nota.
      val accompanying = formatTextBody(content.text, content.link, content.subject)
      if (accompanying.isNotBlank()) {
        notes.appendBody(resolvedNoteId, accompanying)
      }

      // Commit DB + AppFiles riuscito al 100%: puliamo cache sessione e cartella d'arrivo.
      skippedAlreadyPersisted.values.forEach { file -> runCatching { file.delete() } }
      clearSessionTracking(sessionFolderKey)
      sessionFolder?.let { runCatching { FluidShareInFiles.dropNow(it) } }
      schedulePostSaveWork()

      return ShareInSaveResult.Saved(noteId = resolvedNoteId, destination = destination)
    } catch (error: Exception) {
      if (error is CancellationException) throw error
      throw error
    } finally {
      stagingDir.deleteRecursively()
    }
  }

  private suspend fun saveWizardHandoff(
    destination: FluidShareInDestination,
    content: FluidShareInContent,
    liveFiles: List<File>,
    sessionFolder: File?,
    forceBundle: Boolean,
  ): ShareInSaveResult {
    // Passaggio durevole al wizard: copiamo i file in `filesDir/pending-imports/<id>/files/`
    // (sottocartella separata cosi' un allegato chiamato `manifest.json` non collide mai col
    // manifesto) PRIMA di rilasciare o rimuovere le copie d'arrivo.
    val handoffDir = File(pendingImportsDir(context), "sharein-${UUID.randomUUID()}").apply { mkdirs() }
    val payloadDir = File(handoffDir, PAYLOAD_SUBDIR).apply { mkdirs() }
    val stagedNames = ArrayList<String>(liveFiles.size)
    val stagedUris = ArrayList<Uri>(liveFiles.size)
    try {
      for (file in liveFiles) {
        val desiredName = sanitizeFileName(content.nameOf(file))
        val target = uniqueChild(payloadDir, desiredName)
        file.inputStream().use { input ->
          target.outputStream().use { output -> input.copyTo(output) }
        }
        stagedNames.add(target.name)
        stagedUris.add(Uri.fromFile(target))
      }
      val rawNoteId = destination.id.removePrefix(PREFIX_NOTE).takeIf { destination.id.startsWith(PREFIX_NOTE) }
      val rawFolderId = destination.id.removePrefix(PREFIX_FOLDER).takeIf { destination.id.startsWith(PREFIX_FOLDER) }
      // Un pacchetto `.pn` non puo' avere `intoNoteId` fisso (`ImportUiState.blocked` lo rifiuta):
      // se la persona ha scelto una nota, proponiamo comunque la sua cartella nel wizard.
      val intoNoteId = if (forceBundle) null else rawNoteId
      val intoFolderId = when {
        rawFolderId != null -> rawFolderId
        forceBundle && rawNoteId != null -> notes.get(rawNoteId)?.folderId
        else -> null
      }
      writePendingManifest(
        dir = handoffDir,
        manifest = PendingImportManifest(
          fileNames = stagedNames,
          intoNoteId = intoNoteId,
          intoFolderId = intoFolderId,
          createdAt = System.currentTimeMillis(),
        ),
      )
      // Solo ora che i file + manifesto sono al sicuro in `filesDir/pending-imports/` rilasciamo
      // e rimuoviamo le copie d'arrivo (F8.108 E-79; `dropNow` preserva sempre `copiesToReview`).
      if (sessionFolder != null && !FluidShareInFiles.release(sessionFolder, liveFiles)) {
        throw IOException("Impossibile prendere in carico i file condivisi.")
      }
      liveFiles.forEach { runCatching { it.delete() } }
      sessionFolder?.let { runCatching { FluidShareInFiles.dropNow(it) } }

      importRequests.offer(
        ImportRequest(
          uris = stagedUris,
          intoNoteId = intoNoteId,
          intoFolderId = intoFolderId,
          cleanupDirPath = handoffDir.absolutePath,
        ),
      )
      return ShareInSaveResult.OpenWizard(destination)
    } catch (error: Exception) {
      handoffDir.deleteRecursively()
      if (error is CancellationException) throw error
      throw error
    }
  }

  private suspend fun saveTextOrLink(
    destination: FluidShareInDestination,
    content: FluidShareInContent,
    untitledNote: String,
    defaultFolderName: String,
  ): ShareInSaveResult {
    val body = formatTextBody(content.text, content.link, content.subject)
    if (body.isBlank()) {
      throw IOException("Nessun testo da salvare.")
    }

    val noteId: String = when {
      destination.id.startsWith(PREFIX_NOTE) -> {
        val id = destination.id.removePrefix(PREFIX_NOTE)
        val existing = notes.get(id)
        if (existing != null) {
          notes.appendBody(existing.id, body)
          existing.id
        } else {
          val folderId = ensureDefaultFolder(defaultFolderName)
          notes.create(
            folderId = folderId,
            title = suggestedTitleForText(content, untitledNote),
            body = body,
            untitled = untitledNote,
          ).id
        }
      }
      destination.id.startsWith(PREFIX_FOLDER) -> {
        val folderId = destination.id.removePrefix(PREFIX_FOLDER)
          .takeIf { folders.get(it) != null }
          ?: ensureDefaultFolder(defaultFolderName)
        notes.create(
          folderId = folderId,
          title = suggestedTitleForText(content, untitledNote),
          body = body,
          untitled = untitledNote,
        ).id
      }
      else -> {
        val folderId = ensureDefaultFolder(defaultFolderName)
        notes.create(
          folderId = folderId,
          title = suggestedTitleForText(content, untitledNote),
          body = body,
          untitled = untitledNote,
        ).id
      }
    }

    val now = System.currentTimeMillis()
    val bytes = body.toByteArray(Charsets.UTF_8)
    sources.upsert(
      SourceEntity(
        id = Ids.newId(),
        noteId = noteId,
        kind = if (content.selection) SourceKind.CLIPBOARD else SourceKind.SHARE,
        originalName = suggestedTitleForText(content, untitledNote),
        mime = "text/plain",
        sizeBytes = bytes.size.toLong(),
        sha256 = Hashing.sha256(body),
        storedFileName = null,
        extractedChars = body.length,
        status = SourceStatus.OK,
        importedAt = now,
      ),
    )

    schedulePostSaveWork()
    return ShareInSaveResult.Saved(noteId = noteId, destination = destination)
  }

  private suspend fun resolveImportTarget(
    destination: FluidShareInDestination,
    suggestedTitle: String,
    defaultFolderName: String,
  ): ImportTarget = when {
    destination.id.startsWith(PREFIX_NOTE) -> {
      val id = destination.id.removePrefix(PREFIX_NOTE)
      if (notes.get(id) != null) {
        ImportTarget.ExistingNote(id)
      } else {
        ImportTarget.NewNote(ensureDefaultFolder(defaultFolderName), suggestedTitle)
      }
    }
    destination.id.startsWith(PREFIX_FOLDER) -> {
      val folderId = destination.id.removePrefix(PREFIX_FOLDER)
        .takeIf { folders.get(it) != null }
        ?: ensureDefaultFolder(defaultFolderName)
      ImportTarget.NewNote(folderId, suggestedTitle)
    }
    else -> ImportTarget.NewNote(ensureDefaultFolder(defaultFolderName), suggestedTitle)
  }

  private suspend fun ensureDefaultFolder(defaultFolderName: String): String {
    val all = folders.all()
    val preferred = all.firstOrNull { !it.isPersonal } ?: all.firstOrNull()
    if (preferred != null) return preferred.id
    return folders.create(name = defaultFolderName, untitled = defaultFolderName).id
  }

  private fun clearSessionTracking(sessionFolderKey: String?) {
    if (sessionFolderKey == null) return
    persistedFilesBySession.remove(sessionFolderKey)
    lastPersistedNoteBySession.remove(sessionFolderKey)
    val prefix = "$sessionFolderKey|"
    partialNoteBySession.keys.removeIf { it.startsWith(prefix) }
  }

  private suspend fun schedulePostSaveWork() {
    runCatching {
      val settings = settingsStore.current()
      if (settings.archiveEnabled) scheduler.archiveNow(settings.archiveOnlyUnmetered)
      if (settings.syncEnabled) scheduler.syncNow()
    }
  }

  // --- Copie da verificare (F8.118, F8.154) ------------------------------------------------------

  /**
   * Scansiona tutte le cartelle d'arrivo sotto `filesDir/arrivals` (comprese quelle con soli file
   * nascosti) e raccoglie i pezzi incerti da verificare.
   */
  suspend fun listCopiesToReview(): List<PendingReviewCopy> = withContext(Dispatchers.IO) {
    val root = arrivalsDir(context)
    if (!root.isDirectory) return@withContext emptyList()
    val result = ArrayList<PendingReviewCopy>()
    val dirs = root.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.lastModified() }.orEmpty()
    for (sessionDir in dirs) {
      val copies = runCatching { FluidShareInFiles.copiesToReview(sessionDir) }.getOrDefault(emptyList())
      for (copy in copies) {
        result.add(PendingReviewCopy(sessionFolder = sessionDir, copy = copy))
      }
    }
    result
  }

  /** Spazio totale occupato dagli arrivi privati (`filesDir/arrivals` + `filesDir/pending-imports`). */
  suspend fun totalArrivalsBytes(): Long = withContext(Dispatchers.IO) {
    val arrivals = arrivalsDir(context).takeIf { it.isDirectory }
      ?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
    val pending = pendingImportsDir(context).takeIf { it.isDirectory }
      ?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
    arrivals + pending
  }

  /**
   * «Controlla e salva» per una copia da verificare (F8.118 punto 3): verifica il contenuto, lo
   * salva in una nota con nome ripulito (supportando anche pacchetti `.pn`) e chiama
   * `discardCopyToReview` solo a salvataggio riuscito.
   */
  suspend fun recoverReviewCopy(
    item: PendingReviewCopy,
    fallbackName: String,
    defaultFolderName: String,
  ): Boolean = withContext(Dispatchers.IO) {
    val sourceFile = item.copy.file
    if (!sourceFile.isFile || sourceFile.length() <= 0L) return@withContext false
    val expected = item.copy.expectedBytes
    if (expected != null && expected > 0L && sourceFile.length() < expected) {
      // File palesemente troncato rispetto al peso atteso: rifiutiamo il recupero silenzioso.
      return@withContext false
    }

    val safeName = sanitizeFileName(item.copy.displayName?.takeIf { it.isNotBlank() } ?: fallbackName)
    val stagingDir = File(files.temp, "review-${UUID.randomUUID()}").apply { mkdirs() }
    try {
      val staged = uniqueChild(stagingDir, safeName)
      sourceFile.inputStream().use { input ->
        staged.outputStream().use { output -> input.copyTo(output) }
      }
      val candidates = coordinator.inspect(listOf(Uri.fromFile(staged)))
      val valid = candidates.filter { it.inspectionError == null }
      if (valid.isEmpty()) return@withContext false
      val folderId = ensureDefaultFolder(defaultFolderName)
      val bundleCandidate = valid.singleOrNull()?.takeIf { it.bundle != null }
      val saved = if (bundleCandidate != null) {
        val bundleFile = bundleCandidate.file ?: staged
        try {
          val result = bundleImporter.import(file = bundleFile, updateExisting = false, intoFolderId = folderId)
          result.noteIds.isNotEmpty()
        } finally {
          bundleCandidate.file?.delete()
        }
      } else {
        try {
          val title = safeName.substringBeforeLast('.').ifBlank { fallbackName }
          val outcome = coordinator.importAll(valid, ImportTarget.NewNote(folderId, title), AudioPlacement.NewSession())
          outcome.imported.size == valid.size && outcome.imported.none { it.status == SourceStatus.FAILED }
        } finally {
          valid.forEach { it.file?.delete() }
        }
      }
      if (!saved) return@withContext false
      FluidShareInFiles.discardCopyToReview(item.sessionFolder, sourceFile)
      schedulePostSaveWork()
      true
    } finally {
      stagingDir.deleteRecursively()
    }
  }

  /** «Scarta» esplicito per una copia da verificare (F8.118 punto 3). */
  suspend fun discardReviewCopy(item: PendingReviewCopy): Boolean =
    FluidShareInFiles.discardCopyToReview(item.sessionFolder, item.copy.file)

  companion object {
    const val SHARE_TARGET_CATEGORY = "dev.pampa.pampanotes.SHARE_TARGET"
    const val PREFIX_NOTE = "note:"
    const val PREFIX_FOLDER = "folder:"
    const val DEST_DEFAULT = "default"
    const val SHORTCUT_PREFIX = "fluid-share-in:"
    const val ARRIVALS_KEEP_MS = 30L * 24 * 60 * 60 * 1000L
    const val PENDING_IMPORTS_KEEP_MS = 7L * 24 * 60 * 60 * 1000L

    private const val MANIFEST_NAME = "manifest.json"
    private const val PAYLOAD_SUBDIR = "files"
    private const val MAX_RECENT_NOTES = 5
    private const val MAX_FOLDERS = 8

    private val ManifestJson = Json { ignoreUnknownKeys = true }

    private val WIZARD_EXTENSIONS = setOf(
      "pn", "sdocx", "sdoc",
      "m4a", "mp3", "wav", "ogg", "opus", "flac", "aac", "amr", "3gp", "webm", "mp4",
    )

    val Policy: FluidShareInPolicy = FluidShareInPolicy(
      acceptedTypes = listOf("*/*"),
      // Copre registrazioni lunghe (fino a 19 ore) e pacchetti `.pn` con audio incorporato.
      maxFileBytes = 2L * 1024 * 1024 * 1024,
      maxTotalBytes = 4L * 1024 * 1024 * 1024,
      maxFiles = ImportRequest.MAX_ITEMS,
      acceptText = true,
    )

    fun arrivalsDir(context: Context): File = File(context.applicationContext.filesDir, "arrivals")

    fun pendingImportsDir(context: Context): File = File(context.applicationContext.filesDir, "pending-imports")

    /**
     * Recupera eventuali passaggi al wizard salvati su disco (`filesDir/pending-imports`) rimasti
     * in attesa dopo una morte del processo fra `ShareInActivity` e `MainActivity`.
     */
    fun loadPersistedPendingImports(context: Context): List<ImportRequest> {
      val root = pendingImportsDir(context)
      if (!root.isDirectory) return emptyList()
      val dirs = root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.lastModified() }.orEmpty()
      val recovered = ArrayList<ImportRequest>()
      for (dir in dirs) {
        val manifestFile = File(dir, MANIFEST_NAME)
        if (!manifestFile.isFile) continue
        val parsed = runCatching {
          ManifestJson.decodeFromString(PendingImportManifest.serializer(), manifestFile.readText())
        }.getOrNull() ?: continue
        val payloadDir = File(dir, PAYLOAD_SUBDIR).takeIf { it.isDirectory } ?: dir
        val expectedParent = payloadDir.canonicalFile
        val uris = parsed.fileNames.mapNotNull { name ->
          val f = File(payloadDir, name)
          if (f.isFile && f.parentFile?.canonicalFile == expectedParent) Uri.fromFile(f) else null
        }
        if (uris.isEmpty()) {
          runCatching { dir.deleteRecursively() }
          continue
        }
        recovered.add(
          ImportRequest(
            uris = uris,
            intoNoteId = parsed.intoNoteId,
            intoFolderId = parsed.intoFolderId,
            cleanupDirPath = dir.absolutePath,
          ),
        )
      }
      return recovered
    }

    /** Ripulisce cartelle `pending-imports` abbandonate da piu' di [olderThanMillis] (default 7 giorni). */
    fun cleanStalePendingImports(
      context: Context,
      olderThanMillis: Long = PENDING_IMPORTS_KEEP_MS,
      now: Long = System.currentTimeMillis(),
    ) {
      val root = pendingImportsDir(context)
      if (!root.isDirectory) return
      root.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
        if (now - dir.lastModified() > olderThanMillis) {
          runCatching { dir.deleteRecursively() }
        }
      }
    }

    internal fun hasPampaBundle(
      content: FluidShareInContent,
      files: List<File> = content.files,
    ): Boolean = files.any { file ->
      content.nameOf(file).substringAfterLast('.', "").equals("pn", ignoreCase = true)
    }

    private fun writePendingManifest(dir: File, manifest: PendingImportManifest) {
      val tmp = File(dir, "$MANIFEST_NAME.tmp")
      val dst = File(dir, MANIFEST_NAME)
      tmp.writeText(ManifestJson.encodeToString(PendingImportManifest.serializer(), manifest))
      if (!tmp.renameTo(dst)) {
        tmp.copyTo(dst, overwrite = true)
        tmp.delete()
      }
    }

    /**
     * File `.pn`, `.sdocx` e audio richiedono il wizard completo (aggiornamento Samsung Notes,
     * raggruppamento lezioni, impostazioni di trascrizione). Documenti e immagini si salvano
     * direttamente dal foglio trasparente.
     */
    fun needsFullWizard(
      content: FluidShareInContent,
      files: List<File> = content.files,
    ): Boolean = files.any { file ->
      val ext = content.nameOf(file).substringAfterLast('.', "").lowercase(Locale.ROOT)
      ext in WIZARD_EXTENSIONS
    }

    internal fun formatTextBody(text: String?, link: String?, subject: String?): String {
      val cleanLink = link?.trim().orEmpty()
      val cleanText = text?.trim().orEmpty()
      val cleanSubject = subject?.trim().orEmpty()
      return when {
        cleanLink.isNotEmpty() && cleanSubject.isNotEmpty() -> "[$cleanSubject]($cleanLink)"
        cleanLink.isNotEmpty() -> cleanLink
        cleanText.isNotEmpty() -> cleanText
        else -> ""
      }
    }

    internal fun suggestedTitleForText(content: FluidShareInContent, fallback: String): String {
      content.subject?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.take(60) }
      val source = content.text?.trim().orEmpty().ifEmpty { content.link?.trim().orEmpty() }
      val firstLine = source.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.removePrefix("#")?.trim().orEmpty()
      if (firstLine.isEmpty()) return fallback
      return if (firstLine.length <= 48) firstLine else firstLine.take(48).substringBeforeLast(' ', firstLine.take(48)) + "…"
    }

    internal fun sanitizeFileName(raw: String): String {
      val base = raw.substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("""[/\\:*?"<>|\u0000-\u001F\u007F]"""), "_")
        .trim('.', ' ')
      return base.ifEmpty { "allegato" }.take(180)
    }

    private fun canonicalPathOf(file: File): String =
      runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

    private fun uniqueChild(dir: File, fileName: String): File {
      var candidate = File(dir, fileName)
      if (!candidate.exists()) return candidate
      val stem = fileName.substringBeforeLast('.', fileName)
      val ext = fileName.substringAfterLast('.', "").takeIf { '.' in fileName && it.isNotEmpty() }
      var index = 2
      while (candidate.exists()) {
        val name = if (ext != null) "$stem ($index).$ext" else "$stem ($index)"
        candidate = File(dir, name)
        index++
      }
      return candidate
    }
  }
}

@Serializable
internal data class PendingImportManifest(
  val fileNames: List<String>,
  val intoNoteId: String? = null,
  val intoFolderId: String? = null,
  val createdAt: Long = 0L,
)
