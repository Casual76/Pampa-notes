package dev.pampa.pampanotes.core.db

import androidx.room.Embedded
import androidx.room.Relation

/** Una cartella con quello che la lista deve dire di lei senza aprire niente. */
data class FolderRow(
  @Embedded val folder: FolderEntity,
  val noteCount: Int,
  val childCount: Int,
)

/** Una nota nella lista di una cartella: i numeri che stanno nel badge e nel meta. */
data class NoteRow(
  @Embedded val note: NoteEntity,
  val sessionCount: Int,
  val audioCount: Int,
  val audioDurationMs: Long,
  val sourceCount: Int,
  /** Sessioni con audio e senza una trascrizione scelta: quello che "da trascrivere" conta. */
  val untranscribedSessions: Int,
)

/**
 * Una sessione con il segno «in trascrizione su»: quello che serve per sapere chi ci sta lavorando
 * e se la lezione ha gia' una trascrizione. Vedi `TranscribingMarker`.
 */
data class SessionMarkerRow(
  val id: String,
  val noteId: String,
  val activeTranscriptId: String?,
  val transcribingOn: String?,
  val transcribingSince: Long?,
)

data class SessionWithParts(
  @Embedded val session: SessionEntity,
  @Relation(parentColumn = "id", entityColumn = "sessionId")
  val parts: List<AudioPartEntity>,
) {
  val partsSorted: List<AudioPartEntity> get() = parts.sortedBy { it.position }
  val durationMs: Long get() = parts.sumOf { it.durationMs }
}

data class NoteHit(
  val noteId: String,
  val snippet: String,
)

data class TranscriptHit(
  val transcriptId: String,
  val sessionId: String,
  val noteId: String,
  val snippet: String,
)

/** Una materia e quanto audio ha in tutto: la piu' ascoltata sta in cima alla home. */
data class SubjectMinutes(
  val name: String,
  val durationMs: Long,
)

/** Il totale di una categoria di file, per la pagina Archiviazione. */
data class SizeTotal(
  val count: Int,
  val bytes: Long,
)

/** Proiezioni leggere per l'indicizzazione incrementale (`engine-search`) senza leggere i corpi/testi. */
data class FolderSearchMeta(
  val id: String,
  val parentId: String?,
  val name: String,
)

data class NoteSearchMeta(
  val id: String,
  val folderId: String,
  val title: String,
  val updatedAt: Long,
  val pinned: Boolean,
  val bodyLen: Int,
)

data class TranscriptSearchMeta(
  val id: String,
  val sessionId: String,
  val kind: TranscriptKind,
  val wordCount: Int,
  val createdAt: Long,
  val textLen: Int,
)

data class SourceSearchMeta(
  val id: String,
  val noteId: String,
  val originalName: String,
  val detail: String?,
  val sizeBytes: Long,
  val importedAt: Long,
)

data class SearchTableSummary(
  val count: Int,
  val maxTs: Long,
  val metricA: Long,
  val metricB: Long,
)
