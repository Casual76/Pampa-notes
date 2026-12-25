package dev.pampa.pampanotes.core.quaderno.backup

import dev.pampa.pampanotes.core.importing.PampaBundleArchive
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.security.DigestOutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Local recovery exercise. The caller supplies the authorized computer, key and private destination. */
class NotebookBackup(
  private val objects: BackupObjects,
  private val afterRename: () -> Unit = {},
) {
  private val root = objects.directory
  private val discard = object : OutputStream() {
    override fun write(b: Int) = Unit
    override fun write(b: ByteArray, off: Int, len: Int) = Unit
  }

  fun snapshots(): List<BackupVersion> = catalog().versions

  fun catalog(): BackupCatalog {
    objects.checkAccess()
    val versions = mutableListOf<BackupVersion>()
    var unreadable = 0
    for (name in requireNotNull(root.list())) {
      if (!name.endsWith(".snapshot")) continue
      objects.checkAccess()
      try {
        val id = UUID.fromString(name.removeSuffix(".snapshot"))
        require(marker(id).name == name)
        versions.add(read(id).version())
      } catch (failure: Exception) {
        if (failure is InterruptedIOException ||
          failure !is IllegalArgumentException && failure !is GeneralSecurityException && failure !is IOException) throw failure
        unreadable++
      }
    }
    objects.checkAccess()
    return BackupCatalog(versions.sortedWith(compareByDescending<BackupVersion> { it.createdAt }.thenBy { it.id }), unreadable)
  }

  fun recoverInterrupted(privateParent: File) {
    BackupStage.clean(privateParent, BackupStage.RESTORE)
    BackupStage.clean(root, BackupStage.CAPTURE)
  }

  fun capture(
    source: NotebookStore,
    previous: UUID? = null,
    folders: BackupFolders,
  ): BackupVersion {
    objects.checkAccess()
    BackupStage.clean(root, BackupStage.CAPTURE)
    val tree = folders.begin().also { it.validate() }
    val start = source.backupRevisions()
    val origin = previous?.let { read(it) }
    val id = UUID.randomUUID()
    val temp = BackupStage.create(root, BackupStage.CAPTURE)
    try {
      val pending = objects.generation(temp)
      val writer = BackupWriter(pending, id, origin)
      val notes = start.map { (noteId, revision) ->
        objects.checkAccess()
        val note = source.load(noteId)
        require(tree.preferences.classified(note.info.folderId))
        if (note.revision != revision) throw StaleRevision()
        writer.write(source, note)
      }
      val manifest = BackupManifest(1, id.toString(), previous?.toString(), System.currentTimeMillis(),
        tree, notes, writer.written)
      manifest.validate(id)
      val raw = Json.encodeToString(manifest).encodeToByteArray()
      require(raw.size <= BackupManifest.MAX_BYTES)
      val size = raw.size.toLong()
      pending.put(id, BackupKind.MANIFEST, size) { it.write(raw) }
      File(temp, "size").outputStream().use { file ->
        DataOutputStream(file).writeLong(size)
        file.fd.sync()
      }
      BackupStage.sync(temp)
      require(read(id, pending) == manifest)
      checkContent(manifest, pending)
      source.confirmBackup(start, objects::checkAccess) {
        folders.confirm(tree) { BackupStage.publish(id, temp, marker(id), afterRename) }
      }
      return manifest.version()
    } finally {
      BackupStage.discard(temp)
    }
  }

  fun verify(id: UUID): BackupVersion {
    val manifest = read(id)
    val actualLocked = checkContent(manifest)
    val v = manifest.version()
    return v.copy(
      lockedNotes = maxOf(v.lockedNotes, actualLocked),
      needsProtection = v.needsProtection || actualLocked > 0,
    )
  }

  fun confirmCapture(id: UUID): BackupVersion = verify(id).also { BackupStage.sync(root) }

  /** What has to be there to read the generation [id]: also what an older one had written and this one did not write again. */
  fun requiredObjects(id: UUID): BackupNeeds {
    val notes = read(id).notes
    val items = notes.flatMap { it.entries.values }.distinctBy { it.id }
    val sizes = notes.map { note -> note.entries.values.sumOf { it.size } }
    return BackupNeeds(items.groupBy({ UUID.fromString(it.generation) }, { UUID.fromString(it.id) }).mapValues { it.value.toSet() },
      items.sumOf { it.size }, sizes.sum(), sizes.maxOrNull() ?: 0L)
  }

  private fun checkContent(manifest: BackupManifest, pending: BackupObjects? = null): Int {
    val checked = hashSetOf<String>()
    var lockedCount = 0
    for (record in manifest.notes) {
      objects.checkAccess()
      fun readItem(item: BackupItem, sink: OutputStream) {
        val store = if (pending != null && item.generation == manifest.id) pending else storeFor(item)
        copy(store, item, sink)
        checked.add(item.id)
      }
      val note = NotebookArchive.readBackup(record.entries.mapValues { it.value.size }) { name ->
        val item = record.entries.getValue(name)
        val data = ByteArrayOutputStream(item.size.toInt())
        readItem(item, data)
        data.toByteArray()
      }
      record.checkDocument(note)
      if (note.info.locked) lockedCount++
      for (item in record.entries.values) if (item.id !in checked) readItem(item, discard)
    }
    objects.checkAccess()
    return lockedCount
  }

  private fun BackupNote.checkDocument(document: NotebookDocument) {
    require(document.info.id == id && document.revision == revision && document.info.folderId == folder)
    if (locked) require(document.info.locked)
    requireSettled(document)
    require(waiting == document.missingMedia.size)
  }

  private fun marker(id: UUID) = File(root, "$id.snapshot")

  private fun read(id: UUID, store: BackupObjects = objects.generation(marker(id))): BackupManifest {
    objects.checkAccess()
    val path = File(store.directory, "size").toPath()
    require(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) == 8L)
    val size = DataInputStream(Files.newInputStream(path)).use { it.readLong() }
    require(size in 1..BackupManifest.MAX_BYTES.toLong())
    val bytes = ByteArrayOutputStream(size.toInt())
    store.read(id, BackupKind.MANIFEST, size, bytes)
    val data = Json.decodeFromString<BackupManifest>(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true))
    data.validate(id)
    return data
  }

  private fun storeFor(item: BackupItem) = objects.generation(marker(UUID.fromString(item.generation)))

  private fun copy(store: BackupObjects, item: BackupItem, out: OutputStream) {
    val digest = MessageDigest.getInstance("SHA-256")
    store.read(UUID.fromString(item.id), BackupKind.CONTENT, item.size, DigestOutputStream(out, digest))
    require(digest.digest().toHexString() == item.hash)
  }

  /** The target is a fresh private directory. No existing note or local lock is overwritten. */
  fun restore(id: UUID, destination: File, localProtectionReady: () -> Boolean = { false }) {
    val parent = parentOf(destination)
    BackupStage.clean(parent, BackupStage.RESTORE)
    val manifest = read(id)
    val guard = restoreGuard(manifest, localProtectionReady)
    guard()
    require(Files.notExists(destination.toPath(), NOFOLLOW_LINKS))
    val staging = BackupStage.create(parent, BackupStage.RESTORE)
    try {
      for (section in manifest.sections()) {
        guard()
        val area = staging.area(section)
        val notes = File(area, "notes")
        check(notes.mkdirs())
        val prefs = manifest.layout.section(section)
        val data = Json.encodeToString(prefs).encodeToByteArray()
        File(area, "quaderno_library.json").outputStream().use { out ->
          out.write(data)
          out.fd.sync()
        }
        for (note in manifest.notes) {
          if (manifest.layout.isProtected(note.folder) != section) continue
          guard()
          restoreNote(File(notes, note.id + ".pn"), note, guard)
        }
        BackupStage.sync(notes)
        BackupStage.sync(area)
      }
      BackupStage.sync(staging)
      checkInventory(manifest, staging, guard, compareBytes = false, localProtectionReady = localProtectionReady)
      guard()
      BackupStage.publish(id, staging, destination.absoluteFile, afterRename)
    } finally {
      BackupStage.discard(staging)
    }
  }

  fun confirmRestore(id: UUID, destination: File, localProtectionReady: () -> Boolean = { false }) {
    val parent = parentOf(destination)
    val manifest = read(id)
    val guard = restoreGuard(manifest, localProtectionReady)
    checkInventory(manifest, destination, guard, compareBytes = true, localProtectionReady = localProtectionReady)
    guard()
    BackupStage.sync(parent)
  }

  private fun parentOf(destination: File): File {
    val parent = requireNotNull(destination.absoluteFile.parentFile).canonicalFile
    require(parent.isDirectory && !parent.toPath().startsWith(root.canonicalFile.toPath()))
    return parent
  }

  private fun restoreGuard(manifest: BackupManifest, ready: () -> Boolean): () -> Unit = {
    objects.checkAccess()
    val needsProtection = manifest.layout.protectedRoots.isNotEmpty() || manifest.notes.any { it.locked }
    if (needsProtection && !ready()) throw SecurityException("Set up local protection first")
  }

  private fun BackupManifest.sections() =
    if (layout.protectedRoots.isEmpty()) listOf(false) else listOf(false, true)

  private fun File.area(restricted: Boolean) = File(this, if (restricted) "protected" else "ordinary")

  private fun restoreNote(target: File, record: BackupNote, guard: () -> Unit) {
    FileChannel.open(target.toPath(), CREATE_NEW, WRITE).use { file ->
      ZipOutputStream(Channels.newOutputStream(file).buffered(65536)).use { zip ->
        for ((name, item) in record.entries) {
          guard()
          zip.putNextEntry(ZipEntry(name))
          copy(storeFor(item), item, zip)
          zip.closeEntry()
        }
        zip.finish()
        zip.flush()
        file.force(true)
      }
    }
    ZipFile(target).use { zip ->
      require(NotebookArchive.publicationMarker(zip) == null)
      record.checkDocument(NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = true).single())
    }
  }

  private fun checkInventory(
    manifest: BackupManifest,
    target: File,
    guard: () -> Unit,
    compareBytes: Boolean,
    localProtectionReady: () -> Boolean = { false },
  ) {
    guard()
    require(Files.isDirectory(target.toPath(), NOFOLLOW_LINKS))
    val sections = manifest.sections()
    require(target.list()!!.toSet() == sections.map { target.area(it).name }.toSet() + ".quaderno-work")
    for (section in sections) {
      val area = target.area(section)
      val notes = File(area, "notes")
      val prefs = File(area, "quaderno_library.json")
      require(Files.isDirectory(area.toPath(), NOFOLLOW_LINKS) && Files.isDirectory(notes.toPath(), NOFOLLOW_LINKS))
      val expected = Json.encodeToString(manifest.layout.section(section)).encodeToByteArray()
      require(Files.isRegularFile(prefs.toPath(), NOFOLLOW_LINKS) && prefs.length() == expected.size.toLong() &&
        prefs.readBytes().contentEquals(expected))
      val entries = manifest.notes.filter { manifest.layout.isProtected(it.folder) == section }
      require(notes.list()!!.toSet() == entries.map { it.id + ".pn" }.toSet())
      for (record in entries) {
        guard()
        val file = File(notes, record.id + ".pn")
        require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
        ZipFile(file).use { zip ->
          val (info, revision) = NotebookArchive.privateIndex(zip)
          require(info.id == record.id && revision == record.revision && info.folderId == record.folder)
          if (info.locked && !localProtectionReady()) throw SecurityException("Set up local protection first")
          if (compareBytes) {
            require(zip.size() == record.entries.size)
            for ((name, item) in record.entries) {
              val entry = requireNotNull(zip.getEntry(name))
              zip.getInputStream(entry).use { input ->
                PampaBundleArchive.verify(input, item.size, item.hash, guard, null, entry.crc)
              }
            }
          }
        }
      }
    }
  }

  companion object {
    /**
     * Q9c · Legge e verifica un archivio `.pn` estratto da un backup ripristinato (controllando l'assenza
     * di `publicationMarker`, verificando tutti i digest dei blob e copiando i media in `assetScratch`).
     */
    fun readRestoredArchive(
      archive: File,
      assetScratch: File,
      localProtectionReady: () -> Boolean = { false },
    ): Pair<NotebookDocument, Map<String, File>> {
      assetScratch.mkdirs()
      val extracted = linkedMapOf<String, File>()
      try {
        ZipFile(archive).use { zip ->
          require(NotebookArchive.publicationMarker(zip) == null) { "Backup contiene ordine trascrizione non confermato" }
          val doc = NotebookArchive.read(zip, NotebookArchive.Profile.PRIVATE, verifyAssets = true).single()
          if (doc.info.locked && !localProtectionReady()) {
            throw SecurityException("Set up local protection first")
          }
          for (asset in doc.assets()) {
            if (asset.sha256 in extracted) continue
            val entry = zip.getEntry(NotebookArchive.blob(asset.sha256)) ?: continue
            val tmp = File(assetScratch, "${asset.sha256}.bin")
            zip.getInputStream(entry).use { input -> tmp.outputStream().use { input.copyTo(it) } }
            extracted[asset.sha256] = tmp
          }
          return doc to extracted
        }
      } catch (t: Throwable) {
        extracted.values.forEach { it.delete() }
        throw t
      }
    }
  }
}

/**
 * A note is kept as it is. What it is waiting for, as a voice which stayed on the computer, was not here to be copied: the note says it by itself,
 * and [BackupVersion.waiting] says it of all of them. A library with one of them would otherwise have no copy at all.
 */
private fun requireSettled(note: NotebookDocument) {
  require(note.draft == null && note.recordings.none { it.deferred.isNotEmpty() })
}

private class BackupWriter(private val objects: BackupObjects, private val generation: UUID, previous: BackupManifest?) {
  private val known = mutableMapOf<String, BackupItem>()
  private var references = 0
  var written = 0
    private set

  init {
    previous?.notes?.forEach { note -> note.entries.values.forEach { known[it.hash] = it } }
  }

  fun write(source: NotebookStore, note: NotebookDocument): BackupNote {
    requireSettled(note)
    val entries = linkedMapOf<String, BackupItem>()
    fun save(name: String, hash: String, size: Long, write: (OutputStream) -> Unit) {
      require(++references <= BackupManifest.MAX_ENTRIES)
      val item = known.getOrPut(hash) {
        val id = UUID.randomUUID()
        objects.put(id, BackupKind.CONTENT, size, write)
        written++
        BackupItem(id.toString(), size, hash, generation.toString())
      }
      require(item.size == size && entries.put(name, item) == null)
    }
    NotebookArchive.Plan(listOf(note), NotebookArchive.Profile.PRIVATE).backupPayloads { name, bytes ->
      val hash = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
      save(name, hash, bytes.size.toLong()) { it.write(bytes) }
    }
    for (asset in note.assets()) if (asset.sha256 !in note.missingMedia) {
      save(NotebookArchive.blob(asset.sha256), asset.sha256, asset.bytes) { source.copyAsset(note.info.id, asset, it) }
    }
    return BackupNote(note.info.id, note.revision, note.info.folderId, entries, locked = note.info.locked, waiting = note.missingMedia.size)
  }
}
