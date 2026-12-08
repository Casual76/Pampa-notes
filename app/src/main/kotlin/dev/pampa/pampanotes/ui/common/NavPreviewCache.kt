package dev.pampa.pampanotes.ui.common

import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.NoteEntity
import java.util.Collections

/**
 * Cache leggera in memoria per evitare flash di placeholder («Cartella», «Nota», «Nota vuota» o
 * lavaggio viola) durante i primi frame di apertura di una cartella o di una nota scolastica.
 *
 * Per isolamento privacy (Fase 5), le cartelle e note personali («Registrazioni») non vengono
 * mai memorizzate qui e la cache viene svuotata al blocco della sezione.
 */
object NavPreviewCache {
  private const val MAX_ENTRIES = 32

  data class FolderPreview(
    val id: String,
    val name: String,
    val tone: String?,
    val icon: String?,
  ) {
    fun asSubject(): SubjectIdentity = SubjectIdentity(
      folderId = id,
      name = name,
      tone = toneFromName(tone),
      icon = FolderIcon.fromKey(icon),
    )
  }

  data class NotePreview(
    val id: String,
    val title: String,
    val folder: FolderPreview?,
  )

  private val folders: MutableMap<String, FolderPreview> = Collections.synchronizedMap(
    object : LinkedHashMap<String, FolderPreview>(16, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FolderPreview>?): Boolean =
        size > MAX_ENTRIES
    },
  )

  private val notes: MutableMap<String, NotePreview> = Collections.synchronizedMap(
    object : LinkedHashMap<String, NotePreview>(16, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NotePreview>?): Boolean =
        size > MAX_ENTRIES
    },
  )

  fun putFolder(folder: FolderEntity, personal: Boolean = false) {
    if (personal || folder.kind == FolderEntity.KIND_PERSONAL) return
    folders[folder.id] = FolderPreview(
      id = folder.id,
      name = folder.name,
      tone = folder.tone,
      icon = folder.icon,
    )
  }

  fun putNote(note: NoteEntity, folder: FolderEntity?, personal: Boolean = false) {
    if (personal || folder?.kind == FolderEntity.KIND_PERSONAL) return
    val folderPreview = folder?.let {
      FolderPreview(id = it.id, name = it.name, tone = it.tone, icon = it.icon).also { preview ->
        folders[it.id] = preview
      }
    }
    notes[note.id] = NotePreview(
      id = note.id,
      title = note.title,
      folder = folderPreview,
    )
  }

  fun folder(id: String): FolderPreview? = folders[id]

  fun note(id: String): NotePreview? = notes[id]

  fun clear() {
    folders.clear()
    notes.clear()
  }
}
