package dev.pampa.pampanotes.ui.aria

import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.antigravity.fluidengine.foundation.FluidLanguage
import java.util.Locale

/**
 * Wave C · Le parole che Pampa Notes scrive **per Aria** (le righe della pagina, le risposte dei tool del ponte), in
 * italiano e in inglese. Le stringhe dell'interfaccia stanno nelle risorse; queste vivono in Kotlin perche' le usano
 * anche il ponte (`NotesBridgeTools`, senza `Context` di composizione) e le prove JVM. F9.11: **Aria** e'
 * l'assistente, **PampAI** solo il nome dell'app (qui non compare mai).
 */
data class AriaWords(
  val note: String,
  val recording: String,
  val subject: String,
  val source: String,
  val kindNote: String,
  val kindTranscript: String,
  val kindSubject: String,
  val kindSource: String,
  val audio: String,
  val attachments: String,
  val words: String,
  val notes: String,
  val subfolders: String,
  val sessions: String,
  val section: String,
  val onScreen: String,
  val listeningAt: String,
  val aroundMoment: String,
  val chapter: String,
  val recent: String,
  val fileType: String,
  val parentNote: String,
  val excerpt: String,
  val noTranscript: String,
) {
  companion object {
    val Italian = AriaWords(
      note = "Nota",
      recording = "Registrazione",
      subject = "Materia",
      source = "Fonte",
      kindNote = "nota",
      kindTranscript = "trascrizione",
      kindSubject = "materia",
      kindSource = "fonte",
      audio = "audio",
      attachments = "allegati",
      words = "parole",
      notes = "note",
      subfolders = "sottocartelle",
      sessions = "sessioni",
      section = "Sezione visibile",
      onScreen = "In vista",
      listeningAt = "In ascolto al minuto",
      aroundMoment = "Intorno a questo momento",
      chapter = "Capitolo",
      recent = "Recente",
      fileType = "Tipo",
      parentNote = "Nella nota",
      excerpt = "Estratto",
      noTranscript = "senza trascrizione",
    )

    val English = AriaWords(
      note = "Note",
      recording = "Recording",
      subject = "Subject",
      source = "Source",
      kindNote = "note",
      kindTranscript = "transcript",
      kindSubject = "subject",
      kindSource = "source",
      audio = "audio",
      attachments = "attachments",
      words = "words",
      notes = "notes",
      subfolders = "subfolders",
      sessions = "sessions",
      section = "Visible section",
      onScreen = "On screen",
      listeningAt = "Listening at",
      aroundMoment = "Around this moment",
      chapter = "Chapter",
      recent = "Recent",
      fileType = "Type",
      parentNote = "In note",
      excerpt = "Excerpt",
      noTranscript = "no transcript",
    )

    /** Le parole per la sigla [language] (`it`, `en`, `it-IT`…): l'italiano solo per l'italiano, l'inglese per il resto. */
    fun of(language: String?): AriaWords = if (isItalian(language)) Italian else English

    fun of(language: FluidLanguage): AriaWords = language.pick(Italian, English)

    fun isItalian(language: String?): Boolean = language?.lowercase(Locale.ROOT)?.startsWith("it") == true
  }
}

/** Wave C · I tempi come li scrivono export e capitoli: `[mm:ss]` sotto l'ora, `[h:mm:ss]` da un'ora in su. */
object AriaTime {
  fun stamp(ms: Long): String {
    val total = (ms.coerceAtLeast(0L) / 1_000L)
    val h = total / 3_600L
    val m = (total % 3_600L) / 60L
    val s = total % 60L
    return if (h > 0L) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%02d:%02d", m, s)
  }

  /** `[mm:ss]` fra parentesi quadre. */
  fun bracket(ms: Long): String = "[${stamp(ms)}]"
}

/**
 * Wave C · Il testo «in vista» per la pagina di Aria: dove sta la lettura nella nota (dallo scorrimento della lista), il
 * paragrafo a cui corrisponde, il titolo della sezione che lo contiene e le righe da 160 caratteri che entrano in
 * `AiAssistPage.lines`. Funzioni pure, provate in JVM.
 *
 * Il corpo della nota e' Markdown in un solo elemento della lista: dalla parte gia' scorsa via di quell'elemento
 * ([fractionOf]) si ricava la posizione nel testo, a paragrafi interi ([paragraphAt]). E' una stima per proporzione,
 * dichiarata come tale: un'immagine o un titolo grande spostano di qualche riga, mai di sezione.
 */
object AriaVisibleText {

  /** Un paragrafo del corpo: da [start] (incluso) a [end] (escluso), nel testo originale. */
  data class Block(val start: Int, val end: Int)

  /** I paragrafi di [body]: blocchi separati da una riga vuota (o piu'). Mai vuoto per un testo non vuoto. */
  fun blocks(body: String): List<Block> {
    if (body.isBlank()) return emptyList()
    val result = ArrayList<Block>()
    var start = -1
    var index = 0
    var lineStart = 0
    while (index <= body.length) {
      val atEnd = index == body.length
      if (atEnd || body[index] == '\n') {
        val line = body.substring(lineStart, index)
        if (line.isBlank()) {
          if (start >= 0) {
            result += Block(start, lineStart)
            start = -1
          }
        } else if (start < 0) {
          start = lineStart
        }
        lineStart = index + 1
      }
      index++
    }
    if (start >= 0) result += Block(start, body.length)
    return result.map { block -> Block(block.start, trimEnd(body, block.start, block.end)) }
  }

  private fun trimEnd(body: String, start: Int, end: Int): Int {
    var e = end
    while (e > start && body[e - 1].isWhitespace()) e--
    return e
  }

  /**
   * Quanto dell'elemento della lista e' gia' passato sopra la linea di lettura: 0 se l'elemento comincia sotto, 1 se e'
   * tutto sopra. [itemOffset] e [itemSize] come in `LazyListItemInfo`; in Compose `offset == 0` e' gia' il bordo
   * inferiore di `contentPadding.top` (sotto la top bar), quindi [readTop] vale `0` di norma.
   */
  fun fractionOf(itemOffset: Int, itemSize: Int, readTop: Int): Float {
    if (itemSize <= 0) return 0f
    val passed = (readTop - itemOffset).coerceIn(0, itemSize)
    return passed.toFloat() / itemSize.toFloat()
  }

  /** Il paragrafo che contiene la posizione [fraction] del testo lungo [length]; -1 senza paragrafi. */
  fun paragraphAt(blocks: List<Block>, length: Int, fraction: Float): Int {
    if (blocks.isEmpty()) return -1
    val target = (fraction.coerceIn(0f, 1f) * length).toInt()
    val index = blocks.indexOfLast { it.start <= target }
    return index.coerceAtLeast(0)
  }

  /** Il titolo Markdown (`#`…) piu' vicino prima del paragrafo [index] (lui compreso), senza i cancelletti. */
  fun headingBefore(body: String, blocks: List<Block>, index: Int): String? {
    if (index < 0) return null
    for (i in index.coerceAtMost(blocks.lastIndex) downTo 0) {
      val block = blocks[i]
      val firstLine = body.substring(block.start, block.end).lineSequence().firstOrNull()?.trim().orEmpty()
      if (firstLine.startsWith("#")) return firstLine.trimStart('#').trim().takeIf { it.isNotEmpty() }
    }
    return null
  }

  /**
   * Il testo da [index] in avanti, a paragrafi interi finche' sta in [maxChars], senza i segni del Markdown che a una
   * persona non direbbero niente (`#`, `>`, i punti elenco, l'enfasi).
   */
  fun excerptFrom(body: String, blocks: List<Block>, index: Int, maxChars: Int): String {
    if (blocks.isEmpty() || index < 0) return ""
    val out = StringBuilder()
    for (i in index until blocks.size) {
      val block = blocks[i]
      val text = plain(body.substring(block.start, block.end))
      if (text.isEmpty()) continue
      if (out.isNotEmpty()) {
        if (out.length + 1 + text.length > maxChars) break
        out.append(' ')
      }
      if (out.isEmpty() && text.length > maxChars) {
        out.append(text, 0, maxChars)
        break
      }
      out.append(text)
    }
    return out.toString().trim()
  }

  private val Emphasis = Regex("(\\*\\*|__|\\*|_|`|~~)")
  private val ListMark = Regex("^\\s*([-*+]|\\d+[.)])\\s+")
  private val Spaces = Regex("\\s+")

  /** Una riga di Markdown resa testo semplice, su una riga. */
  fun plain(markdown: String): String = markdown.lineSequence()
    .map { line -> line.trim().trimStart('#', '>').trim().replace(ListMark, "") }
    .filter { it.isNotEmpty() }
    .joinToString(" ")
    .replace(Emphasis, "")
    .replace(Spaces, " ")
    .trim()

  /**
   * [text] spezzato in righe da al piu' [width] caratteri, ai confini di parola (una parola piu' lunga si taglia), al piu'
   * [maxLines] righe: e' il formato di `AiAssistPage.lines`.
   */
  fun chunks(text: String, width: Int = AiAssistPage.MaxLineChars, maxLines: Int = AiAssistPage.MaxLines): List<String> {
    if (width <= 0 || maxLines <= 0) return emptyList()
    val words = text.replace(Spaces, " ").trim().split(' ').filter { it.isNotEmpty() }
    val lines = ArrayList<String>()
    val current = StringBuilder()
    for (raw in words) {
      var word = raw
      while (word.length > width) {
        if (current.isNotEmpty()) {
          lines += current.toString()
          current.clear()
          if (lines.size >= maxLines) return lines
        }
        lines += word.take(width)
        if (lines.size >= maxLines) return lines
        word = word.drop(width)
      }
      if (current.isEmpty()) {
        current.append(word)
      } else if (current.length + 1 + word.length <= width) {
        current.append(' ').append(word)
      } else {
        lines += current.toString()
        if (lines.size >= maxLines) return lines
        current.clear().append(word)
      }
    }
    if (current.isNotEmpty() && lines.size < maxLines) lines += current.toString()
    return lines
  }
}

/** Wave C · Le regole della selezione vera che va in `AiAssistPage.selection`. */
object AriaSelection {
  /** La selezione pulita: null se vuota o fatta di soli spazi; mai oltre il tetto della pagina. */
  fun clean(raw: String?): String? {
    val text = raw?.replace("\r\n", "\n")?.trim() ?: return null
    if (text.isEmpty()) return null
    return text.take(AiAssistPage.MaxSelectionChars)
  }
}
