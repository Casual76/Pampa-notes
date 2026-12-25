package dev.pampa.pampanotes.core.quaderno.output

import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.SegmentEntity
import dev.pampa.pampanotes.core.db.TranscriptEntity
import dev.pampa.pampanotes.core.db.TranscriptKind
import dev.pampa.pampanotes.core.export.*
import dev.pampa.pampanotes.core.model.slugify
import dev.pampa.pampanotes.core.model.wordCount
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.transcription.VoiceNames
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Some notes for an assistant: an index to begin from, the notes and what was said in files of their own, the rules to read them by. The writers are
 * the ones of the app which came before, which only had to know what a note is here.
 */
class AssistantPackage(
  private val generator: String, private val labels: ExportLabels, private val page: NotebookMarkdown.Labels, private val zone: ZoneId = ZoneId.systemDefault(),
) {
  private val options = ExportOptions(format = ExportFormat.BUNDLE, target = ExportTarget.CHAT, includeSkill = true)

  /**
   * What is written and said in a note, without its ink and its photos: many of them can wait together. [folders]: the names which lead to it.
   * [sheet]: its pages as they are seen, in a PDF. Null when the words say everything.
   */
  fun entry(note: NotebookDocument, folders: List<String>, sheet: File? = null): ExportNote {
    val info = note.info
    require(!info.locked && info.trashedAt == null)
    val body = NotebookMarkdown.body(note, if (sheet == null) page.copy(sheet = null) else page)
    return ExportNote(
      note = NoteEntity(info.id, info.folderId, info.title, body, info.pinned, createdAt = info.createdAt, updatedAt = info.updatedAt),
      folderPath = folders, tags = info.tags.sorted(), sources = emptyList(),
      sessions = note.recordings.mapIndexed { index, voice -> session(voice, index + 1, info.createdAt) },
      handwriting = listOfNotNull(sheet?.let { ExportImage(it.name, 1, it.length(), document = true) }),
    )
  }

  /** [sheets]: where the PDF of the notes are. */
  fun write(notes: List<ExportNote>, sheets: File, title: String, at: Long, out: OutputStream, checkCancelled: () -> Unit) {
    require(notes.all { note -> note.handwriting.all { File(sheets, it.storedFileName).isFile } })
    BundleWriter(sheets, sheets, labels, checkCancelled, withNative = false).write(set(notes, title, at), options, out)
  }

  /** The same words in one text only, for whoever cannot attach a file. */
  fun text(notes: List<ExportNote>, title: String, at: Long): String =
    BundleWriter(File(""), File(""), labels, withNative = false).single(set(notes, title, at), options.copy(format = ExportFormat.SINGLE))

  /** How much an assistant has to read. [pages]: the ones which are not only words. */
  fun tokens(notes: List<ExportNote>, pages: Int): Long = ExportEstimator.estimate(set(notes, "", 0L), options).tokens + pages * ExportEstimator.TOKENS_PER_PAGE

  private fun set(notes: List<ExportNote>, title: String, at: Long): ExportSet {
    require(notes.isNotEmpty())
    return ExportSet(title, title.slugify(40), notes, generator, at)
  }

  private fun session(voice: Recording, number: Int, noteCreatedAt: Long): ExportSession {
    var before = 0L
    val parts = voice.parts.mapIndexed { index, part ->
      ExportPart(part.id, "${index + 1}", "", part.effectiveDurationMs, before, part.asset.bytes).also { before += part.effectiveDurationMs }
    }
    val version = voice.versions.firstOrNull { it.id == voice.currentVersion && it.text.isNotBlank() }
    val said = version?.let { TranscriptEntity(it.id, voice.id, TranscriptKind.RAW, "", it.model, text = it.text, wordCount = it.text.wordCount(), createdAt = voice.startedAt ?: noteCreatedAt) }
    val passages = version?.passages(voice).orEmpty()
    return ExportSession(voice.id, number, voice.title, day(voice.startedAt ?: noteCreatedAt), parts, said, said, passages,
      passages.mapNotNull { one -> one.speaker?.let { VoiceNames.key(one.partId, it) to it } }.toMap())
  }

  private fun day(at: Long): String = LocalDate.ofInstant(Instant.ofEpochMilli(at), zone).toString()
}

/** Whether something of a page is not in its words: ink, a handout, a photo. */
fun NotePage.hasSomethingToSee(): Boolean = strokes.isNotEmpty() || images.isNotEmpty() || pdf != null

/**
 * All the words of a version, with the time they were said at. Not one is left out: the ones which were corrected by hand have no time of their own, and go
 * with the ones before them. Empty when nothing of it has a time.
 */
internal fun RecordingVersion.passages(voice: Recording): List<SegmentEntity> {
  val parts = voice.parts.associateBy { it.id }
  val begins = HashMap<String, Long>()
  var before = 0L
  for (part in voice.parts) { begins[part.id] = before - part.effectiveStartMs; before += part.effectiveDurationMs }
  var said = 0
  val timed = anchors.filter { it.audio.partId in parts && it.start in 0 until it.end && it.end <= text.length }.sortedWith(compareBy({ it.start }, { -it.end }))
    // A word inside of a sentence which has its own time says nothing more.
    .filter { anchor -> (anchor.end > said).also { if (it) said = anchor.end } }
  if (timed.isEmpty()) return emptyList()
  val speakers = voices.sortedBy { it.start }
  fun speaker(anchor: TextAnchor): String? {
    val at = speakers.binarySearchBy(anchor.start + 1) { it.start }.let { if (it < 0) it.inv() else it }
    return (at - 1 downTo maxOf(0, at - 4)).map(speakers::get).firstOrNull { anchor.start in it.start until it.end }?.label
  }
  val groups = ArrayList<Pair<Int, Int>>()
  var from = 0
  for (i in 1..timed.size) {
    val last = timed[i - 1]
    val next = timed.getOrNull(i)
    val goesOn = next != null && next.audio.partId == last.audio.partId && next.audio.startMs - last.audio.endMs in 0 until PAUSE_MS && i - from < WORDS &&
      text[last.end - 1] !in ENDS && speaker(next) == speaker(last)
    if (goesOn) continue
    groups += from to i
    from = i
  }
  return groups.mapIndexed { index, (first, end) ->
    val group = timed.subList(first, end)
    val part = parts.getValue(group[0].audio.partId)
    val start = group[0].audio.startMs.coerceIn(part.effectiveStartMs, part.effectiveEndMs)
    val stop = group.maxOf { it.audio.endMs }.coerceIn(part.effectiveStartMs, part.effectiveEndMs).coerceAtLeast(start + 1)
    val shift = begins.getValue(part.id)
    val words = text.substring(if (index == 0) 0 else group[0].start, groups.getOrNull(index + 1)?.let { timed[it.first].start } ?: text.length)
    SegmentEntity(transcriptId = id, partId = part.id, indexInPart = index, partStartMs = start, partEndMs = stop, sessionStartMs = start + shift, sessionEndMs = stop + shift,
      text = words.trim(), speaker = speaker(group[0]))
  }
}

private const val PAUSE_MS = 1_500L
private const val WORDS = 40
private const val ENDS = ".!?…"
