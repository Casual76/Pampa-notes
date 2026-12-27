package dev.pampa.pampanotes.quaderno

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.documentfile.provider.DocumentFile
import dev.pampa.pampanotes.core.quaderno.backup.*
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.newId
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.hasTheContentOf
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class LocalBackupMeta(
  val version: Int = 1,
  val account: String,
  val library: String,
  val saltHex: String,
)

/** Not enough room on the device to bring a copy back: at least [bytes] have to be free. */
internal class BackupNeedsSpace(val bytes: Long) : IOException()

internal data class LocalBackupVerifyResult(
  val catalog: BackupCatalog,
  val latest: BackupVersion,
)

internal data class LocalBackupRestoreResult(
  val version: BackupVersion,
  val restoredNotes: Int,
  val lockedNotes: Int,
  val folders: LibraryPreferences,
  /** The notes which hold what came back, in this library. */
  val noteIds: Set<String> = emptySet(),
)

/**
 * Q9c (`SYNC.md`, T20/T21) · Backup locale cifrato AES-GCM con chiave derivata da passphrase utente
 * (PBKDF2WithHmacSHA256, 120.000 iterazioni) indipendente dal Keystore del vecchio dispositivo, utilizzabile sia
 * direttamente su cartella privata sia su qualsiasi cartella esterna SAF (`OpenDocumentTree`).
 * - Mai salva la passphrase su disco né nei log e azzera sempre i byte grezzi di chiave in `finally`.
 * - Convalida rigorosamente nomi UUID, path canonici e limiti byte contro path traversal / DoS SAF.
 * - Conserva D54 (`info.locked`) e richiede `localProtectionReady()` prima di ripristinare note bloccate.
 * - Non crea mai `publicationMarker` e non riavvia mai alcuna trascrizione.
 */
internal object LocalBackupManager {
  private const val META_FILE = "backup-meta.json"
  private const val BACKUP_BLOB_MIME = "application/x-quaderno-backup"
  private const val PBKDF2_ITERATIONS = 120_000
  private const val KEY_BITS = 256
  private const val MAX_META_BYTES = 16L * 1024L
  private const val SIZE_FILE_BYTES = 8L
  private const val ABANDONED_SNAPSHOT_AGE_MS = 24L * 60L * 60L * 1000L
  private const val MAX_CLEANUP_DEPTH = 8
  /** What was written has to come back, or the second backup would refuse the first one. */
  private const val MAX_OBJECT_BYTES = BackupObjects.MAX_FILE
  private const val MAX_COPY_TITLE = 2048
  private val json = Json { ignoreUnknownKeys = true }

  fun captureToDirectory(
    targetDir: File,
    privateStagingParent: File,
    store: NotebookStore,
    folders: LibraryPreferences,
    passphrase: CharArray,
    /** The other copies have been read already: here there is only what the last one needs. */
    looked: Boolean = false,
    /** The copy whose objects are here, when they are not all. */
    after: UUID? = null,
  ): BackupVersion {
    require(passphrase.size >= 6) { "Frase segreta troppo corta" }
    targetDir.mkdirs()
    privateStagingParent.mkdirs()
    val meta = readOrCreateMeta(targetDir)
    val key = deriveKey(passphrase, meta.saltHex)
    val objects = BackupObjects(
      directory = targetDir,
      account = UUID.fromString(meta.account),
      library = UUID.fromString(meta.library),
      key = key,
      authorized = { true },
    )
    val backup = NotebookBackup(objects)
    backup.recoverInterrupted(privateStagingParent)
    val catalog = backup.catalog()
    if (catalog.unreadable > 0 && !looked) {
      throw IOException("Backup esistente non leggibile con questa frase segreta")
    }
    val previous = after ?: catalog.versions.firstOrNull()?.id
    val layout = BackupLayout(folders, emptySet()).also { it.validate() }
    val captured = backup.capture(store, previous = previous, folders = BackupFolders(layout))
    return backup.confirmCapture(captured.id)
  }

  fun verifyDirectory(
    targetDir: File,
    passphrase: CharArray,
    generationId: UUID? = null,
  ): LocalBackupVerifyResult {
    require(passphrase.size >= 6) { "Frase segreta troppo corta" }
    val meta = readMetaStrict(targetDir) ?: throw IOException("Nessun backup valido trovato")
    val key = deriveKey(passphrase, meta.saltHex)
    val objects = BackupObjects(
      directory = targetDir,
      account = UUID.fromString(meta.account),
      library = UUID.fromString(meta.library),
      key = key,
      authorized = { true },
    )
    val backup = NotebookBackup(objects)
    val catalog = backup.catalog()
    val target = if (generationId != null) {
      catalog.versions.firstOrNull { it.id == generationId }
        ?: throw IOException("Generazione di backup non trovata")
    } else {
      catalog.versions.firstOrNull() ?: throw IOException("Nessuna generazione di backup trovata")
    }
    val verified = backup.verify(target.id)
    return LocalBackupVerifyResult(catalog, verified)
  }

  /** Lotto F · Elenca tutte le generazioni di backup presenti nella cartella locale (ordinate dalla più recente). */
  fun listGenerationsDirectory(
    targetDir: File,
    passphrase: CharArray,
  ): BackupCatalog {
    require(passphrase.size >= 6) { "Frase segreta troppo corta" }
    val meta = readMetaStrict(targetDir) ?: throw IOException("Nessun backup valido trovato")
    val key = deriveKey(passphrase, meta.saltHex)
    val objects = BackupObjects(
      directory = targetDir,
      account = UUID.fromString(meta.account),
      library = UUID.fromString(meta.library),
      key = key,
      authorized = { true },
    )
    val catalog = NotebookBackup(objects).catalog()
    if (catalog.versions.isEmpty() && catalog.unreadable > 0) {
      throw IOException("Backup esistente non leggibile con questa frase segreta")
    }
    return catalog
  }

  fun restoreFromDirectory(
    targetDir: File,
    privateStagingParent: File,
    store: NotebookStore,
    passphrase: CharArray,
    generationId: UUID? = null,
    beforeNotes: (LibraryPreferences) -> Unit = {},
    /** Each note which holds something that came back, as soon as it does: what comes after can fail. */
    onArrival: (String) -> Unit = {},
    /** The notes have been taken out of the copy, which is not needed any more. */
    onRead: () -> Unit = {},
    /** Throws when nobody waits for the notes any more. */
    check: () -> Unit = {},
    localProtectionReady: () -> Boolean,
  ): LocalBackupRestoreResult {
    require(passphrase.size >= 6) { "Frase segreta troppo corta" }
    privateStagingParent.mkdirs()
    val meta = readMetaStrict(targetDir) ?: throw IOException("Nessun backup valido trovato")
    val key = deriveKey(passphrase, meta.saltHex)
    val objects = BackupObjects(
      directory = targetDir,
      account = UUID.fromString(meta.account),
      library = UUID.fromString(meta.library),
      key = key,
      authorized = { true },
    )
    val backup = NotebookBackup(objects)
    backup.recoverInterrupted(privateStagingParent)
    val targetVersion = if (generationId != null) backup.verify(generationId)
    else backup.snapshots().firstOrNull()?.let { backup.verify(it.id) }
      ?: throw IOException("Nessuna generazione di backup trovata")

    val dest = File(privateStagingParent, "restore-${UUID.randomUUID()}")
    val assetScratch = File(privateStagingParent, "assets-${UUID.randomUUID()}").apply { mkdirs() }
    var restoredCount = 0
    var restoredFolders = LibraryPreferences()
    try {
      backup.restore(targetVersion.id, dest, localProtectionReady)
      backup.confirmRestore(targetVersion.id, dest, localProtectionReady)
      onRead()

      // Lotto BH · Carica i metadati cartelle di entrambe le sezioni prima di salvare le note, così un errore parziale
      // a metà ripristino non lascia mai note già salvate con `folderId` sconosciuti.
      val sections = listOf("ordinary", "protected")
      for (section in sections) {
        val prefsFile = File(File(dest, section), "quaderno_library.json")
        if (prefsFile.isFile) {
          val sectionPrefs = json.decodeFromString<LibraryPreferences>(prefsFile.readText(Charsets.UTF_8))
          restoredFolders = mergeLibraryPreferencesSafely(restoredFolders, sectionPrefs)
        }
      }

      val existing = store.catalog().notes.associateBy { it.id }
      // Each of these can be here by its own name: it is not the copy of another one.
      val names = sections.flatMapTo(hashSetOf()) { section -> File(File(dest, section), "notes").list().orEmpty().map { it.removeSuffix(".pn") } }
      var lockedCount = 0
      var foldersGiven = false
      val arrived = linkedSetOf<String>()
      fun arrived(id: String) { arrived += id; onArrival(id) }

      for (section in sections) {
        val area = File(dest, section)
        if (!area.isDirectory) continue
        val notesDir = File(area, "notes")
        for (pn in notesDir.listFiles().orEmpty().sortedBy { it.name }) {
          if (!pn.isFile || !pn.name.endsWith(".pn")) continue
          check()
          val (doc, assets) = NotebookBackup.readRestoredArchive(pn, assetScratch, localProtectionReady)
          // Lotto BK · Prima le cartelle: se Android chiude l'app a metà, le note già tornate si vedono lo stesso.
          if (!foldersGiven) {
            foldersGiven = true
            beforeNotes(restoredFolders)
          }
          try {
            val local = existing[doc.info.id]
            val hasUnreadableLocalFile = local == null && store.hasStoredFile(doc.info.id)
            check()
            if (local != null && store.sameContent(doc, check)) {
              // Già rimessa da un tentativo interrotto, e da allora uguale: una seconda copia non salva niente in più.
              arrived(local.id)
            } else if (local == null && !hasUnreadableLocalFile) {
              // Ripristino pulito su dispositivo vuoto o nota assente: conserva ID, cartella e blocco D54, 0 trascrizioni.
              arrived(store.save(doc.copy(revision = 0L), assets).info.id)
            } else {
              // Nota già presente localmente (anche corrotta/illeggibile): non sovrascrivere mai lavoro locale silenziosamente.
              val copyTitle = boundedBackupTitle(doc.info.title)
              // One which has been thrown away is not this version come back, and neither is the copy of another note.
              val already = existing.values.firstOrNull {
                it.title == copyTitle && it.id !in arrived && it.id !in names && (it.trashedAt == null || doc.info.trashedAt != null) &&
                  (it.locked || !doc.info.locked && local?.locked != true) && store.isCopyOf(it.id, doc, check)
              }
              check()
              if (already != null) {
                // Lotto BK · Questa versione è già tornata come copia: ripetere il ripristino non ne aggiunge un'altra.
                arrived(already.id)
              } else if (hasUnreadableLocalFile || doc.info.trashedAt != null) {
                // Evita di aprire un `.pn` locale corrotto (o di chiamare `duplicateContent` su una nota nel cestino):
                // salva con nuovo ID preservando cartella, stato cestino e blocco D54, anche se messo dopo il backup.
                val reassigned = doc.copy(
                  info = doc.info.copy(id = newId(), title = copyTitle, locked = doc.info.locked || local?.locked == true),
                  revision = 0L,
                )
                arrived(store.save(reassigned, assets).info.id)
              } else {
                arrived(store.saveLocalCopy(doc, assets, copyTitle).info.id)
              }
            }
            restoredCount++
            if (doc.info.locked) lockedCount++
          } finally {
            assets.values.forEach { it.delete() }
          }
          // It is in the library now: the room is for the next one.
          pn.delete()
        }
      }
      return LocalBackupRestoreResult(targetVersion, restoredCount, lockedCount, restoredFolders, arrived)
    } finally {
      dest.deleteRecursively()
      assetScratch.deleteRecursively()
    }
  }

  /** La nota locale con lo stesso id è questa, a parte il numero di revisione. Se non si legge, non lo è. */
  private fun NotebookStore.sameContent(doc: NotebookDocument, check: () -> Unit): Boolean =
    readable {
      val here = load(doc.info.id)
      // What the copy was still waiting for can have come here since.
      doc.missingMedia.containsAll(here.missingMedia) && here.copy(revision = doc.revision, missingMedia = doc.missingMedia) == doc && whole(doc.info.id, doc, check)
    }

  /** What cannot be read is another version. Who has gone away is not. */
  private fun readable(read: () -> Boolean): Boolean = try {
    read()
  } catch (cancelled: java.util.concurrent.CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    if (Thread.currentThread().isInterrupted) throw InterruptedException()
    false
  }

  /** Its photos and voices are read to the end: a card can be right over bytes which are not, and then the good ones are in the backup. */
  private fun NotebookStore.whole(id: String, doc: NotebookDocument, check: () -> Unit): Boolean {
    for (asset in doc.assets()) if (asset.sha256 !in doc.missingMedia) verifyAsset(id, asset, check)
    return true
  }

  /** La nota [id] è una copia di [doc] fatta da un ripristino, e da allora nessuno l'ha cambiata. */
  private fun NotebookStore.isCopyOf(id: String, doc: NotebookDocument, check: () -> Unit): Boolean =
    readable { load(id).hasTheContentOf(doc) && whole(id, doc, check) }

  // ── Bridge SAF (`OpenDocumentTree`) ────────────────────────────────────────────────────────────────────

  fun captureToTree(
    context: Context,
    treeUri: Uri,
    store: NotebookStore,
    folders: LibraryPreferences,
    passphrase: CharArray,
    now: () -> Long = System::currentTimeMillis,
    check: () -> Unit = {},
  ): BackupVersion {
    store.checkBackup()
    val tree = DocumentFile.fromTreeUri(context, treeUri) ?: throw IOException("Cartella SAF non accessibile")
    val rootStage = File(context.noBackupFilesDir, "quaderno-backup-stage").apply { mkdirs() }
    val work = File(rootStage, "cap-${UUID.randomUUID()}").apply { mkdirs() }
    val repo = File(work, "repo").apply { mkdirs() }
    val parent = File(work, "parent").apply { mkdirs() }
    try {
      // What did not change since the last copy is not written again, but the new one is read whole before it is trusted.
      val last = pullGenerationFromTree(context, tree, repo, passphrase, whole = true, check = check)
      val version = captureToDirectory(repo, parent, store, folders, passphrase, looked = true, after = last)
      pushBackupToTree(context, repo, tree, version.id)
      cleanAbandonedSnapshots(context, tree, version.id, now())
      return version
    } finally {
      work.deleteRecursively()
    }
  }

  /** Lotto F · Elenca rapidamente le generazioni da SAF scaricando solo `backup-meta.json`, `size` e i manifest `<id>.obj`. */
  fun listGenerationsTree(
    context: Context,
    treeUri: Uri,
    passphrase: CharArray,
    check: () -> Unit = {},
  ): BackupCatalog {
    val tree = DocumentFile.fromTreeUri(context, treeUri) ?: throw IOException("Cartella SAF non accessibile")
    val rootStage = File(context.noBackupFilesDir, "quaderno-backup-stage").apply { mkdirs() }
    val work = File(rootStage, "ls-${UUID.randomUUID()}").apply { mkdirs() }
    val repo = File(work, "repo").apply { mkdirs() }
    try {
      // One which does not answer is said, and does not hide the others.
      pullManifestsFromTree(context, tree, repo, others = true, check = check)
      return listGenerationsDirectory(repo, passphrase)
    } finally {
      work.deleteRecursively()
    }
  }

  fun verifyTree(
    context: Context,
    treeUri: Uri,
    passphrase: CharArray,
    generationId: UUID? = null,
    check: () -> Unit = {},
  ): LocalBackupVerifyResult {
    val tree = DocumentFile.fromTreeUri(context, treeUri) ?: throw IOException("Cartella SAF non accessibile")
    val rootStage = File(context.noBackupFilesDir, "quaderno-backup-stage").apply { mkdirs() }
    val work = File(rootStage, "ver-${UUID.randomUUID()}").apply { mkdirs() }
    val repo = File(work, "repo").apply { mkdirs() }
    try {
      val id = pullGenerationFromTree(context, tree, repo, passphrase, generationId, check = check) ?: throw IOException("Nessun backup valido trovato")
      return verifyDirectory(repo, passphrase, generationId = id)
    } finally {
      work.deleteRecursively()
    }
  }

  /**
   * Q9c + Lotto F · Ripristina da cartella SAF la generazione scelta (o l'ultima se `generationId == null`) con un solo download:
   * verifica sullo staging locale, invoca [authorizeProtection] se `needsProtection` (note D54 o radici protette) e solo poi scrive in [store].
   */
  suspend fun restoreFromTree(
    context: Context,
    treeUri: Uri,
    store: NotebookStore,
    passphrase: CharArray,
    generationId: UUID? = null,
    beforeNotes: (LibraryPreferences) -> Unit = {},
    onArrival: (String) -> Unit = {},
    authorizeProtection: suspend (BackupVersion) -> Boolean,
  ): LocalBackupRestoreResult {
    var work: File? = null
    try {
      val (repo, parent, verified) = withContext(Dispatchers.IO) {
        val tree = DocumentFile.fromTreeUri(context, treeUri) ?: throw IOException("Cartella SAF non accessibile")
        val rootStage = File(context.noBackupFilesDir, "quaderno-backup-stage").apply { mkdirs() }
        val staging = File(rootStage, "res-${UUID.randomUUID()}").apply { mkdirs() }
        work = staging
        val localRepo = File(staging, "repo").apply { mkdirs() }
        val localParent = File(staging, "parent").apply { mkdirs() }
        val id = pullGenerationFromTree(context, tree, localRepo, passphrase, generationId, restoring = true) { ensureActive() } ?: throw IOException("Nessun backup valido trovato")
        Triple(localRepo, localParent, verifyDirectory(localRepo, passphrase, generationId = id))
      }
      val ready = if (verified.latest.needsProtection) {
        authorizeProtection(verified.latest)
      } else {
        // Anche per backup pre-Lotto B senza flag `locked` sul manifest: se un archivio contiene `info.locked == true`,
        // `NotebookBackup` blocca se `ready` è false.
        false
      }
      if (verified.latest.needsProtection && !ready) {
        throw SecurityException("Set up local protection first")
      }
      return withContext(Dispatchers.IO) {
        restoreFromDirectory(
          targetDir = repo,
          privateStagingParent = parent,
          store = store,
          passphrase = passphrase,
          generationId = verified.latest.id,
          beforeNotes = beforeNotes,
          onArrival = onArrival,
          onRead = { repo.deleteRecursively() },
          check = { ensureActive() },
          localProtectionReady = { ready },
        )
      }
    } finally {
      val staging = work
      if (staging != null) {
        withContext(NonCancellable + Dispatchers.IO) { staging.deleteRecursively() }
      }
    }
  }

  fun cleanAbandonedStaging(context: Context) {
    val rootStage = File(context.noBackupFilesDir, "quaderno-backup-stage")
    if (rootStage.isDirectory) rootStage.listFiles()?.forEach { it.deleteRecursively() }
  }

  /**
   * Unisce le cartelle ripristinate con quelle locali mantenendo precedenza locale (`restored + local`)
   * e spezzando eventuali cicli nei `parentId` verso `NoteInfo.ROOT`.
   */
  internal fun mergeLibraryPreferencesSafely(
    local: LibraryPreferences,
    restored: LibraryPreferences,
  ): LibraryPreferences {
    val mergedRaw = restored.folders + local.folders
    val sanitized = linkedMapOf<String, LibraryFolder>()
    for ((id, folder) in mergedRaw) {
      val visited = hashSetOf(id)
      var parent = folder.parentId
      var valid = true
      while (parent != NoteInfo.ROOT) {
        if (!visited.add(parent)) {
          valid = false
          break
        }
        val next = mergedRaw[parent]
        if (next == null) {
          valid = false
          break
        }
        parent = next.parentId
      }
      sanitized[id] = if (valid) folder else folder.copy(parentId = NoteInfo.ROOT)
    }
    val validKey: (String) -> Boolean = { it == NoteInfo.ROOT || it in sanitized }
    return local.copy(
      folders = sanitized,
      papers = (restored.papers + local.papers).filterKeys(validKey),
      spacings = (restored.spacings + local.spacings).filterKeys(validKey),
      sorts = (restored.sorts + local.sorts).filterKeys(validKey),
      tints = (restored.tints + local.tints).filterKeys(validKey),
      templates = (restored.templates + local.templates).filterKeys(validKey),
      sortReversed = (restored.sortReversed + local.sortReversed).filterTo(linkedSetOf(), validKey),
      pinnedFirst = local.pinnedFirst || restored.pinnedFirst,
    )
  }

  private class Entry(val uri: Uri, val directory: Boolean, val bytes: Long, val lastModified: Long = 0L)

  /**
   * What is in a folder, by name, in one question: asked one by one, the names of thousands of objects take minutes. `DocumentFile` says
   * «empty» also when it could not read (a stick which was taken away, a folder on the net which is still loading): here it is an error.
   * On some disks two things can have the same name, and one can be what is left of an upload: the biggest comes first.
   */
  private fun inside(resolver: ContentResolver, directory: Uri): Map<String, List<Entry>> {
    val found = LinkedHashMap<String, MutableList<Entry>>()
    if (directory.scheme != ContentResolver.SCHEME_CONTENT) {
      val files = File(requireNotNull(directory.path)).listFiles() ?: throw IOException("Cartella non leggibile")
      for (file in files) {
        val modified = file.lastModified().takeIf { it > 0L } ?: 0L
        found.getOrPut(file.name) { mutableListOf() } += Entry(Uri.fromFile(file), file.isDirectory, file.length(), modified)
      }
      return found
    }
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(directory, DocumentsContract.getDocumentId(directory))
    try {
      val columns = arrayOf(
        Document.COLUMN_DOCUMENT_ID,
        Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE,
        Document.COLUMN_LAST_MODIFIED,
      )
      val cursor = resolver.query(children, columns, null, null, null) ?: throw IOException("Cartella SAF non leggibile")
      cursor.use { rows ->
        if (rows.extras?.getBoolean(DocumentsContract.EXTRA_LOADING) == true) throw IOException("Cartella SAF ancora in caricamento")
        val (id, name, mime, size, lastMod) = columns.map(rows::getColumnIndex)
        // Without these nobody can say what is in it, and «empty» would be wrong. The size and timestamp can be missing.
        if (minOf(id, name, mime) < 0) throw IOException("Cartella SAF non leggibile")
        fun has(column: Int) = column >= 0 && !rows.isNull(column)
        // Nobody says it: it comes after the ones which are known, and before the empty ones.
        fun bytes() = if (has(size)) rows.getLong(size).let { if (it < 0) 1L else it } else 1L
        fun modified() = if (has(lastMod)) rows.getLong(lastMod).takeIf { it > 0L } ?: 0L else 0L
        while (rows.moveToNext()) {
          if (!has(id) || !has(name)) continue
          found.getOrPut(rows.getString(name)) { mutableListOf() } += Entry(DocumentsContract.buildDocumentUriUsingTree(directory, rows.getString(id)),
            has(mime) && rows.getString(mime) == Document.MIME_TYPE_DIR, bytes(), modified())
        }
      }
    } catch (failure: RuntimeException) {
      throw IOException("Cartella SAF non leggibile", failure)
    }
    for (same in found.values) if (same.size > 1) same.sortByDescending { it.bytes }
    return found
  }

  private fun Map<String, List<Entry>>.file(name: String): Uri? = get(name)?.firstOrNull { !it.directory }?.uri

  /**
   * Lotto BH · `pushBackupToTree` scrive `size` per ultimo, otto byte. Un caricamento interrotto (processo ucciso, chiavetta
   * staccata) lo lascia assente o a metà: quella snapshot si salta, invece di far sembrare sbagliata la frase segreta.
   * Un marcatore che non si riesce a leggere resta un errore: la copia potrebbe essere buona.
   */
  private fun marker(resolver: ContentResolver, entries: Map<String, List<Entry>>): Uri? {
    val markers = entries["size"].orEmpty().filter { !it.directory }.sortedByDescending { it.bytes == Long.SIZE_BYTES.toLong() }
    return markers.firstOrNull { marker ->
      val input = resolver.openInputStream(marker.uri) ?: throw IOException("Stream SAF non disponibile")
      input.use {
        var length = 0
        while (length <= Long.SIZE_BYTES && it.read() >= 0) length++
        length == Long.SIZE_BYTES
      }
    }?.uri
  }

  /** What is in the folders of a copy which were written to the end. One which does not answer does not hide another with the same name. */
  private fun wholeOnes(resolver: ContentResolver, found: List<Entry>?): List<Map<String, List<Entry>>> {
    var failure: IOException? = null
    val good = found.orEmpty().filter { it.directory }.mapNotNull { folder ->
      try {
        inside(resolver, folder.uri).takeIf { marker(resolver, it) != null }
      } catch (error: IOException) {
        failure = failure ?: error
        null
      }
    }
    if (good.isEmpty()) failure?.let { throw it }
    return good
  }

  private fun fetch(resolver: ContentResolver, source: Uri, target: File, limit: Long, check: () -> Unit) {
    val input = resolver.openInputStream(source) ?: throw IOException("Impossibile leggere ${target.name}")
    input.use { copyBounded(it, target, limit, check) }
  }

  /**
   * The lists of what is in the copies, without their objects. [only]: of this copy. [others]: one which cannot be read does not stop the
   * rest, and is still counted as one which cannot be read.
   */
  internal fun pullManifestsFromTree(
    context: Context, tree: DocumentFile, localRepo: File, only: UUID? = null, others: Boolean = false, check: () -> Unit = {},
  ) {
    val resolver = context.contentResolver
    val repoCanonical = localRepo.canonicalFile.toPath()
    val children = inside(resolver, tree.uri)
    children.file(META_FILE)?.let { fetch(resolver, it, safeChild(localRepo, repoCanonical, META_FILE), MAX_META_BYTES, check) }
    for ((name, found) in children) {
      if (!name.endsWith(".snapshot")) continue
      val snapUuid = name.removeSuffix(".snapshot")
      if (!isCanonicalUuid(snapUuid) || only != null && snapUuid != only.toString()) continue
      check()
      val snapDir = safeChild(localRepo, repoCanonical, name)
      try {
        val entries = wholeOnes(resolver, found).firstOrNull() ?: continue
        snapDir.mkdirs()
        val snapCanonical = snapDir.canonicalFile.toPath()
        for ((file, limit) in listOf("size" to SIZE_FILE_BYTES, "$snapUuid.obj" to BackupObjects.MAX_MANIFEST_FILE)) {
          (if (file == "size") marker(resolver, entries) else entries.file(file))?.let { fetch(resolver, it, safeChild(snapDir, snapCanonical, file), limit, check) }
        }
      } catch (failure: IOException) {
        // With the device full, it is not that copy which cannot be read.
        if (!others || failure.isNoSpace()) throw failure
        snapDir.deleteRecursively()
        snapDir.mkdirs()
      }
    }
  }

  /**
   * What the copy [generationId] needs, or the newest one: the lists of what is in the copies, and then only its objects, wherever they are.
   * With a copy which was chosen not even the lists of the others are read. [whole]: every copy has to be readable, because a new one is
   * about to be put next to them. [restoring]: there has to be room for its notes too. Null when there is no copy yet.
   */
  internal fun pullGenerationFromTree(
    context: Context, tree: DocumentFile, localRepo: File, passphrase: CharArray, generationId: UUID? = null, whole: Boolean = false,
    restoring: Boolean = false, check: () -> Unit = {},
  ): UUID? {
    pullManifestsFromTree(context, tree, localRepo, only = generationId, check = check)
    val meta = readMetaStrict(localRepo) ?: return null
    val backup = NotebookBackup(BackupObjects(localRepo, UUID.fromString(meta.account), UUID.fromString(meta.library), deriveKey(passphrase, meta.saltHex)) { true })
    val catalog = backup.catalog()
    if (catalog.unreadable > 0 && (whole || catalog.versions.isEmpty())) throw IOException("Backup esistente non leggibile con questa frase segreta")
    if (generationId != null && catalog.versions.none { it.id == generationId }) throw IOException("Generazione di backup non trovata")
    val id = generationId ?: catalog.versions.firstOrNull()?.id ?: return null
    val needs = backup.requiredObjects(id)
    // Better now than after half an hour, with the device full. Its notes are written once more, one at a time, while the first ones go away.
    val room = needs.bytes + needs.bytes / 64 + needs.objects.values.sumOf { it.size } * 64L + if (restoring) needs.notes + needs.largest else 0L
    if (localRepo.totalSpace > 0L && localRepo.usableSpace < room) throw BackupNeedsSpace(room)
    val resolver = context.contentResolver
    val repoCanonical = localRepo.canonicalFile.toPath()
    val snapshots = inside(resolver, tree.uri)
    for ((generation, objects) in needs.objects) {
      val name = "$generation.snapshot"
      val folders = wholeOnes(resolver, snapshots[name])
      val snapDir = safeChild(localRepo, repoCanonical, name).apply { mkdirs() }
      val snapCanonical = snapDir.canonicalFile.toPath()
      for (needed in objects) {
        check()
        val file = "$needed.obj"
        val source = folders.firstNotNullOfOrNull { it.file(file) } ?: throw IOException("Manca $file")
        fetch(resolver, source, safeChild(snapDir, snapCanonical, file), MAX_OBJECT_BYTES, check)
      }
    }
    return id
  }

  /**
   * Removes `<UUID>.snapshot` directories left without a valid `size` marker by an interrupted upload.
   * Valid generations only ever chain onto generations with an 8-byte `size` file (`wholeOnes`), so an
   * incomplete snapshot cannot hold objects shared by any valid generation. Cleanup errors are ignored.
   */
  internal fun cleanAbandonedSnapshots(
    context: Context,
    tree: DocumentFile,
    publishedId: UUID,
    now: Long = System.currentTimeMillis(),
  ) {
    val cutoff = now - ABANDONED_SNAPSHOT_AGE_MS
    if (cutoff <= 0L) return
    val resolver = context.contentResolver
    val children = try {
      inside(resolver, tree.uri)
    } catch (_: Exception) {
      return
    }
    for ((name, entries) in children) {
      if (!name.endsWith(".snapshot")) continue
      val snapUuid = name.removeSuffix(".snapshot")
      if (!isCanonicalUuid(snapUuid) || snapUuid == publishedId.toString()) continue
      for (entry in entries) {
        if (!entry.directory) continue
        if (entry.lastModified <= 0L || entry.lastModified >= cutoff) continue
        try {
          val contents = inside(resolver, entry.uri)
          if (marker(resolver, contents) != null) continue
          if (!allEntriesOlderThan(resolver, contents, cutoff, depth = 0)) continue
          deleteTreeEntry(resolver, entry.uri)
        } catch (_: Exception) {
          // A single unreadable or protected entry never aborts cleanup or fails the backup.
        }
      }
    }
  }

  private fun allEntriesOlderThan(
    resolver: ContentResolver,
    entries: Map<String, List<Entry>>,
    cutoff: Long,
    depth: Int,
  ): Boolean {
    if (depth > MAX_CLEANUP_DEPTH) return false
    for (group in entries.values) {
      for (item in group) {
        if (item.lastModified <= 0L || item.lastModified >= cutoff) return false
        if (item.directory) {
          val sub = inside(resolver, item.uri)
          if (!allEntriesOlderThan(resolver, sub, cutoff, depth + 1)) return false
        }
      }
    }
    return true
  }

  private fun deleteTreeEntry(resolver: ContentResolver, uri: Uri) {
    if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
      DocumentsContract.deleteDocument(resolver, uri)
    } else {
      File(requireNotNull(uri.path)).deleteRecursively()
    }
  }

  private fun pushBackupToTree(context: Context, localRepo: File, tree: DocumentFile, generationId: UUID) {
    val resolver = context.contentResolver
    val createdDocs = mutableListOf<DocumentFile>()
    try {
      // 1. Scrive `backup-meta.json` se assente.
      val localMeta = File(localRepo, META_FILE)
      if (tree.findFile(META_FILE) == null) {
        val destMeta = tree.createFile("application/json", META_FILE)
          ?: throw IOException("Impossibile scrivere meta backup")
        createdDocs += destMeta
        if (destMeta.name != META_FILE) {
          throw IOException("Il provider SAF ha alterato il nome di $META_FILE in ${destMeta.name}")
        }
        resolver.openOutputStream(destMeta.uri, "wt")?.use { out ->
          localMeta.inputStream().use { it.copyTo(out) }
        } ?: throw IOException("Stream SAF non disponibile")
      }
      // 2. Scrive prima tutti gli `.obj` e per ultimo il file `size` (marcatore atomico di completamento).
      val snapName = "$generationId.snapshot"
      val localSnap = File(localRepo, snapName)
      val existingSnap = tree.findFile(snapName)
      val remoteSnap = existingSnap ?: tree.createDirectory(snapName)?.also { createdDocs += it }
        ?: throw IOException("Impossibile creare cartella snapshot")
      val existingNames = remoteSnap.listFiles().mapNotNullTo(hashSetOf()) { it.name }
      val files = localSnap.listFiles().orEmpty().sortedBy { if (it.name == "size") 1 else 0 }
      for (f in files) {
        if (!f.isFile || (f.name != "size" && !f.name.endsWith(".obj"))) continue
        if (f.name in existingNames) continue
        // MIME non registrato così `ExternalStorageProvider` non aggiunge suffissi `.bin` a `size` o `*.obj`.
        val dest = remoteSnap.createFile(BACKUP_BLOB_MIME, f.name)
          ?: throw IOException("Impossibile scrivere ${f.name}")
        createdDocs += dest
        if (dest.name != f.name) {
          throw IOException("Il provider SAF ha alterato il nome di ${f.name} in ${dest.name}")
        }
        resolver.openOutputStream(dest.uri, "wt")?.use { out ->
          f.inputStream().use { it.copyTo(out) }
        } ?: throw IOException("Stream SAF non disponibile")
        existingNames += f.name
      }
    } catch (t: Throwable) {
      createdDocs.asReversed().forEach { doc -> runCatching { doc.delete() } }
      throw t
    }
  }

  private fun safeChild(parent: File, parentCanonical: java.nio.file.Path, name: String): File {
    require(name.isNotEmpty() && '/' !in name && '\\' !in name && name != "." && name != "..") {
      "Nome file backup non valido: $name"
    }
    val file = File(parent, name)
    require(file.canonicalFile.toPath().startsWith(parentCanonical)) { "Percorso fuori staging: $name" }
    return file
  }

  private fun copyBounded(input: InputStream, target: File, maxBytes: Long, check: () -> Unit) {
    val buffer = ByteArray(16 * 1024)
    var total = 0L
    target.outputStream().use { out ->
      while (true) {
        check()
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) throw IOException("File backup oltre il limite ($maxBytes B)")
        out.write(buffer, 0, read)
      }
    }
  }

  private fun isCanonicalUuid(value: String): Boolean {
    if (value.length != 36) return false
    return runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
  }

  private fun validateMeta(meta: LocalBackupMeta): LocalBackupMeta {
    if (meta.version != 1) throw IOException("Versione backup non supportata: ${meta.version}")
    if (!isCanonicalUuid(meta.account) || !isCanonicalUuid(meta.library)) {
      throw IOException("Metadati backup non validi (UUID)")
    }
    if (meta.saltHex.length < 32 || meta.saltHex.length % 2 != 0 ||
      !meta.saltHex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    ) {
      throw IOException("Metadati backup non validi (salt)")
    }
    return meta
  }

  private fun readMetaStrict(dir: File): LocalBackupMeta? {
    val file = File(dir, META_FILE)
    if (!file.exists()) return null
    if (!file.isFile || file.length() > MAX_META_BYTES) {
      throw IOException("Metadati backup corrotti o fuori limite")
    }
    val parsed = try {
      json.decodeFromString<LocalBackupMeta>(file.readText(Charsets.UTF_8))
    } catch (e: Exception) {
      throw IOException("Metadati backup corrotti", e)
    }
    return validateMeta(parsed)
  }

  private fun readOrCreateMeta(dir: File): LocalBackupMeta {
    readMetaStrict(dir)?.let { return it }
    val existingSnapshots = dir.listFiles().orEmpty().any { it.isDirectory && it.name.endsWith(".snapshot") }
    if (existingSnapshots) {
      throw IOException("Cartella backup incompleta: manca $META_FILE")
    }
    val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val meta = LocalBackupMeta(
      version = 1,
      account = UUID.randomUUID().toString(),
      library = UUID.randomUUID().toString(),
      saltHex = salt.joinToString("") { "%02x".format(it) },
    )
    val file = File(dir, META_FILE)
    file.outputStream().use { out ->
      out.write(json.encodeToString(meta).encodeToByteArray())
      out.fd.sync()
    }
    return meta
  }

  private fun boundedBackupTitle(original: String): String {
    if (original.isBlank()) return "Backup"
    val suffix = " (backup)"
    val maxBase = (MAX_COPY_TITLE - suffix.length).coerceAtLeast(1)
    val trimmed = if (original.length <= maxBase) original else {
      original.take(maxBase).trimEnd { it.isHighSurrogate() }
    }
    return "$trimmed$suffix"
  }

  internal fun deriveKey(passphrase: CharArray, saltHex: String): SecretKey {
    require(saltHex.length >= 32 && saltHex.length % 2 == 0) { "Salt non valido" }
    val salt = ByteArray(saltHex.length / 2) { i ->
      saltHex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
    val spec = PBEKeySpec(passphrase, salt, PBKDF2_ITERATIONS, KEY_BITS)
    var rawKey: ByteArray? = null
    return try {
      val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
      rawKey = factory.generateSecret(spec).encoded
      SecretKeySpec(rawKey, "AES")
    } finally {
      spec.clearPassword()
      rawKey?.fill(0)
    }
  }
}
