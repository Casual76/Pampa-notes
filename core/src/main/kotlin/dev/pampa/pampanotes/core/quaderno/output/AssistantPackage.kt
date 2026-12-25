package dev.pampa.pampanotes.core.quaderno.output

import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.SegmentEntity
import dev.pampa.pampanotes.core.db.TranscriptEntity
import dev.pampa.pampanotes.core.db.TranscriptKind
import dev.pampa.pampanotes.core.export.*
import dev.pampa.pampanotes.core.model.slugify
import dev.pampa.pampanotes.core.model.wordCount
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.withTextJoint
import dev.pampa.pampanotes.core.transcription.VoiceNames
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.PriorityQueue

/**
 * Some notes for an assistant: an index to begin from, the notes and what was said in files of their own, the rules to read them by. The writers are
 * the ones of the app which came before, which only had to know what a note is here.
 */
class AssistantPackage(
  private val generator: String, private val labels: ExportLabels, private val page: NotebookMarkdown.Labels, private val zone: ZoneId = ZoneId.systemDefault(),
) {
  private val options = ExportOptions(format = ExportFormat.BUNDLE, target = ExportTarget.CHAT, includeSkill = true)

  /** The pages of a note as they are seen, in a PDF: on which one of it each page begins, and how many there are. */
  class Sheet(val file: File, val numbers: Map<String, Int>, val count: Int)

  /**
   * What is written and said in a note, without its ink and its photos: many of them can wait together. [folders]: the names which lead to it.
   * [sheet]: null when the words say everything.
   */
  fun entry(note: NotebookDocument, folders: List<String>, sheet: Sheet? = null): ExportNote {
    val info = note.info
    require(!info.locked && info.trashedAt == null)
    val body = NotebookMarkdown.body(note, if (sheet == null) page.copy(sheet = null) else page, sheet?.numbers.orEmpty())
    return ExportNote(
      note = NoteEntity(info.id, info.folderId, info.title.oneLine(), body, info.pinned, createdAt = info.createdAt, updatedAt = info.updatedAt),
      folderPath = folders.map { it.oneLine() }, tags = info.tags.map { it.oneLine() }.filter { it.isNotEmpty() }.sorted(), sources = emptyList(),
      sessions = note.recordings.mapIndexed { index, voice -> session(voice, index + 1, info.createdAt) },
      handwriting = listOfNotNull(sheet?.let { ExportImage(it.file.name, 1, it.file.length(), document = true, pages = it.count) }),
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

  /** How much an assistant has to read. [pages]: the ones which are in a PDF. */
  fun tokens(notes: List<ExportNote>, pages: Int): Long =
    if (notes.isEmpty()) 0L else ExportEstimator.estimate(set(notes, "", 0L), options).tokens + pages.toLong() * ExportEstimator.TOKENS_PER_PAGE

  private fun set(notes: List<ExportNote>, title: String, at: Long): ExportSet {
    require(notes.isNotEmpty())
    return ExportSet(title.oneLine(), title.slugify(40), notes, generator, at)
  }

  private fun session(voice: Recording, number: Int, noteCreatedAt: Long): ExportSession {
    var before = 0L
    val parts = voice.parts.mapIndexed { index, part ->
      ExportPart(part.id, "${index + 1}", "", part.effectiveDurationMs, before, part.asset.bytes).also { before += part.effectiveDurationMs }
    }
    val version = voice.versions.firstOrNull { it.id == voice.currentVersion && it.text.isNotBlank() }
    val said = version?.let { TranscriptEntity(it.id, voice.id, TranscriptKind.RAW, "", it.model, text = it.text, wordCount = it.text.wordCount(), createdAt = voice.startedAt ?: noteCreatedAt) }
    val passages = version?.passages(voice).orEmpty()
    return ExportSession(voice.id, number, voice.title.oneLine(), day(voice.startedAt ?: noteCreatedAt), parts, said, said, passages,
      passages.mapNotNull { one -> one.speaker?.let { VoiceNames.key(one.partId, it) to it } }.toMap())
  }

  private fun day(at: Long): String = Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toString()
}

/** What is a name, and would become something else on two lines. */
private fun String.oneLine() = replace(Regex("[\\p{Cntrl}\\u2028\\u2029]+"), " ").trim()

/** Whether something of a page is not in its words: ink, a handout, a photo. */
fun NotePage.hasSomethingToSee(): Boolean = strokes.isNotEmpty() || images.isNotEmpty() || pdf != null

/** Only the pages which show something that the words do not say, each one as it is. Null when there are none. */
fun NotebookDocument.onlyWhatIsSeen(): NotebookDocument? =
  copy(pages = pages.filter { it.hasSomethingToSee() }.map { it.withTextJoint(null) ?: it }.ifEmpty { return null })

/**
 * All the words of a version, with the time they were said at. Not one is left out: the ones which were corrected by hand have no time of their own, and go
 * with the ones they are written with, of the same voice and in the same paragraph. Empty when nothing of it has a time.
 */
internal fun RecordingVersion.passages(voice: Recording): List<SegmentEntity> {
  val parts = voice.parts.associateBy { it.id }
  val order = voice.parts.withIndex().associate { it.value.id to it.index }
  val begins = HashMap<String, Long>()
  var before = 0L
  for (part in voice.parts) { begins[part.id] = before - part.effectiveStartMs; before += part.effectiveDurationMs }
  /** In the time of the lesson. Whoever reads it wants a moment to last something, also the last one. */
  fun at(part: RecordingPart, ms: Long) = ms.coerceIn(part.effectiveStartMs, maxOf(part.effectiveStartMs, part.effectiveEndMs - 1)) + begins.getValue(part.id)
  fun first(from: Int, to: Int) = (from until to).firstOrNull { !text[it].isWhitespace() }
  fun emptyLine(from: Int, to: Int) = (from until to - 1).any { text[it] == '\n' && text[it + 1] == '\n' }
  var said = 0
  val timed = anchors.filter { it.audio.partId in parts && it.start in 0 until it.end && it.end <= text.length && first(it.start, it.end) != null }
    .sortedWith(compareBy({ it.start }, { -it.end }))
    // A word inside of a sentence which has its own time says nothing more, and one which is half of it neither.
    .filter { anchor -> (anchor.start >= said).also { if (it) said = anchor.end } }
    .goingOn { at(parts.getValue(it.audio.partId), it.audio.startMs) to order.getValue(it.audio.partId) }
  if (timed.isEmpty()) return emptyList()
  val speakers = Speakers(voices)

  class Piece(var from: Int, var to: Int, val who: String?, val part: RecordingPart, val start: Long, var stop: Long)
  /** [from] and [to]: its first letter, and after its last one. */
  class Chunk(val from: Int, val to: Int, val who: String?)
  /** The words between two points, one for each voice and each paragraph. */
  fun chunks(from: Int, to: Int): List<Chunk> {
    if (first(from, to) == null) return emptyList()
    val cuts = sortedSetOf(from, to)
    cuts += speakers.changes(from, to)
    for (i in from until to - 1) if (text[i] == '\n' && text[i + 1] == '\n') cuts += i + 1
    return cuts.zipWithNext().mapNotNull { (start, end) ->
      val begin = first(start, end) ?: return@mapNotNull null
      Chunk(begin, (end - 1 downTo begin).first { !text[it].isWhitespace() } + 1, speakers.at(begin))
    }
  }

  val pieces = ArrayList<Piece>()
  var count = 0
  for (anchor in timed) {
    val last = pieces.lastOrNull()
    val part = parts.getValue(anchor.audio.partId)
    val start = at(part, anchor.audio.startMs)
    val stop = maxOf(start + 1, at(part, anchor.audio.endMs))
    val who = speakers.at(first(anchor.start, anchor.end)!!)
    if (last != null && part.id == last.part.id && start - last.stop < PAUSE_MS && count < WORDS && text[last.to - 1] !in ENDS && who == last.who &&
      !emptyLine(last.to, anchor.start) && chunks(last.to, anchor.start).all { it.who == null || it.who == who }) {
      last.to = anchor.end
      last.stop = maxOf(last.stop, stop)
      count++
      continue
    }
    pieces += Piece(anchor.start, anchor.end, who, part, start, stop)
    count = 1
  }
  val all = ArrayList<Piece>()
  for (i in 0..pieces.size) {
    val above = pieces.getOrNull(i - 1)
    val below = pieces.getOrNull(i)
    // Two words can be said one over the other: what is heard next begins where it begins.
    if (above != null && below != null && above.stop > below.start) above.stop = maxOf(above.start + 1, below.start)
    val left = ArrayDeque(chunks(above?.to ?: 0, below?.from ?: text.length))
    fun Chunk.isOf(piece: Piece) = who == null || who == piece.who
    while (above != null && left.isNotEmpty() && left.first().isOf(above) && !emptyLine(above.to, left.first().from)) above.to = left.removeFirst().to
    while (below != null && left.isNotEmpty() && left.last().isOf(below) && !emptyLine(left.last().to, below.from)) below.from = left.removeLast().from
    if (above != null) all += above
    // Somebody else, or another paragraph, without a time: when it was said is known only by what is around.
    val near = above ?: below!!
    val moment = if (above == null) near.start else minOf(above.stop, below?.start ?: above.stop)
    for (chunk in left) all += Piece(chunk.from, chunk.to, chunk.who, near.part, moment, moment + 1)
  }
  return all.mapIndexed { index, piece ->
    val shift = begins.getValue(piece.part.id)
    SegmentEntity(transcriptId = id, partId = piece.part.id, indexInPart = index, partStartMs = piece.start - shift, partEndMs = piece.stop - shift, sessionStartMs = piece.start, sessionEndMs = piece.stop,
      text = text.substring(piece.from, piece.to).trim(), speaker = piece.who)
  }
}

/** The most of them which go on in time as they do in the text. A sentence which was moved somewhere else does not say when that place was said. */
private fun List<TextAnchor>.goingOn(at: (TextAnchor) -> Pair<Long, Int>): List<TextAnchor> {
  val times = map(at)
  fun after(a: Int, b: Int) = compareValuesBy(times[a], times[b], { it.first }, { it.second }) >= 0
  if ((1 until size).all { after(it, it - 1) }) return this
  // The last one of the best series of each length, and which one comes before each.
  val ends = IntArray(size)
  val previous = IntArray(size)
  var length = 0
  for (i in indices) {
    var low = 0
    var high = length
    while (low < high) { val middle = (low + high) / 2; if (after(i, ends[middle])) low = middle + 1 else high = middle }
    previous[i] = if (low > 0) ends[low - 1] else -1
    ends[low] = i
    if (low == length) length++
  }
  val kept = ArrayList<TextAnchor>(length)
  var i = ends[length - 1]
  while (i >= 0) { kept += this[i]; i = previous[i] }
  return kept.asReversed()
}

/** Who speaks at each point of a text. Where two voices are one inside of the other, it is the inner one. */
private class Speakers(voices: List<VoiceSpan>) {
  private val edges: IntArray
  private val names: List<String?>
  init {
    val sorted = voices.filter { it.end > it.start }.sortedBy { it.start }
    val all = sorted.flatMap { listOf(it.start, it.end) }.distinct().sorted()
    val open = PriorityQueue<VoiceSpan>(compareBy({ -it.start }, { it.end }))
    var next = 0
    val found = all.map { edge ->
      while (next < sorted.size && sorted[next].start <= edge) open += sorted[next++]
      while (open.isNotEmpty() && open.peek()!!.end <= edge) open.poll()
      open.peek()?.let { VoiceNames.normalize(it.label) }
    }
    edges = all.toIntArray()
    names = found
  }
  private fun index(at: Int) = edges.binarySearch(at).let { if (it < 0) it.inv() - 1 else it }
  fun at(point: Int): String? = names.getOrNull(index(point))
  fun changes(from: Int, to: Int): List<Int> = buildList { var i = index(from) + 1; while (i < edges.size && edges[i] < to) add(edges[i++]) }
}

private const val PAUSE_MS = 1_500L
private const val WORDS = 40
private const val ENDS = ".!?…"
