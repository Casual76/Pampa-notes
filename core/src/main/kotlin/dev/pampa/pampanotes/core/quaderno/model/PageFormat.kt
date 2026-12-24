package dev.pampa.pampanotes.core.quaderno.model

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * N2a / N6b · I formati di una pagina nuova. La dimensione sta già nella pagina (`width`, `height`): il formato è solo il
 * modo di sceglierla. L'unità è quella della nota: un A4 verticale su una nota di sempre è 1080×1528, il default di
 * [NotePage]; A5 è scalato di `1/√2` (764×1081 su nota standard, 421×596 in un PDF da 595 pt); Quadrata è 1:1.
 */
enum class PageFormat(val ratio: Float, val scale: Float = 1f) {
  A4(1.41421356f, 1f),
  A5(1.41421356f, 0.70710678f),
  LETTER(11f / 8.5f, 1f),
  SQUARE(1f, 1f),
}

enum class PageOrientation { PORTRAIT, LANDSCAPE }

data class PageSize(val width: Float, val height: Float)

/** Il lato corto delle pagine che la nota ha da sempre. */
const val DEFAULT_SHORT_SIDE = 1080f

private val STANDARD_A5_SHORT_SIDE = ceil(DEFAULT_SHORT_SIDE * PageFormat.A5.scale)

/** Il lato lungo si arrotonda in su: un A4 da 1080 è alto 1528 come ogni pagina scritta finora. */
fun pageSize(format: PageFormat, orientation: PageOrientation, shortSide: Float = DEFAULT_SHORT_SIDE): PageSize {
  require(shortSide in 1f..100_000f)
  val short = if (format.scale == 1f) shortSide else ceil(shortSide * format.scale).coerceIn(1f, 100_000f)
  val long = if (format.ratio == 1f) short else ceil(short * format.ratio).coerceIn(1f, 100_000f)
  return if (orientation == PageOrientation.PORTRAIT) PageSize(short, long) else PageSize(long, short)
}

/**
 * N6b · Lato corto di riferimento per scegliere nuovi formati in una nota esistente: su un PDF (o in una nota che
 * contiene pagine PDF) segue la scala del PDF; su una pagina A5 standard (o PDF-A5) risale al riferimento A4 così
 * aggiungere un'altra A5 consecutiva non rimpicciolisce mai ad A6.
 */
fun referenceShortSide(page: NotePage?, notePages: List<NotePage> = emptyList()): Float {
  if (page == null) return DEFAULT_SHORT_SIDE
  if (page.pdf != null) return page.shortSide
  notePages.firstOrNull { it.pdf != null }?.let { return it.shortSide }
  val side = page.shortSide
  if (abs(side - STANDARD_A5_SHORT_SIDE) <= 2f) return DEFAULT_SHORT_SIDE
  val pdfA5 = ceil(595f * PageFormat.A5.scale)
  if (abs(side - pdfA5) <= 2f) return 595f
  return side
}

/** Il formato di una pagina, se è uno di quelli noti (entro mezzo punto percentuale). */
fun formatOf(width: Float, height: Float): Pair<PageFormat, PageOrientation>? {
  if (width <= 0f || height <= 0f) return null
  val short = min(width, height)
  val ratio = max(width, height) / short
  val orientation = if (height >= width) PageOrientation.PORTRAIT else PageOrientation.LANDSCAPE
  if (abs(ratio - PageFormat.SQUARE.ratio) <= 0.005f) return PageFormat.SQUARE to PageOrientation.PORTRAIT
  if (abs(ratio - PageFormat.A4.ratio) <= PageFormat.A4.ratio * 0.005f) {
    val format = if (abs(short - STANDARD_A5_SHORT_SIDE) <= 2f) PageFormat.A5 else PageFormat.A4
    return format to orientation
  }
  if (abs(ratio - PageFormat.LETTER.ratio) <= PageFormat.LETTER.ratio * 0.005f) {
    return PageFormat.LETTER to orientation
  }
  return null
}

val NotePage.shortSide: Float get() = min(width, height)

/**
 * N2a · Il passo delle righe, dei quadretti e dei puntini, in percentuale di quello di sempre. Vive negli attributi
 * della pagina ([NotePage.attributes], PN v2): il valore di serie non si scrive.
 */
object PaperSpacing {
  const val ATTRIBUTE = "paper.spacing"
  const val DEFAULT = 100
  val STEPS = listOf(75, 100, 125, 150)

  /** Da dove si misura il passo: [SHORT_SIDE] per le pagine orizzontali nate dalla scelta del formato. */
  const val BASIS = "paper.basis"
  const val SHORT_SIDE = "short"
}

/** Un valore che questa versione non conosce si disegna come quello di serie, ma resta scritto. */
val NotePage.paperSpacing: Int
  get() = attributes[PaperSpacing.ATTRIBUTE]?.toIntOrNull()?.takeIf { it in PaperSpacing.STEPS } ?: PaperSpacing.DEFAULT

fun NotePage.withPaperSpacing(spacing: Int): NotePage {
  require(spacing in PaperSpacing.STEPS)
  val next = if (spacing == PaperSpacing.DEFAULT) attributes - PaperSpacing.ATTRIBUTE
  else LinkedHashMap(attributes).apply { put(PaperSpacing.ATTRIBUTE, spacing.toString()) }
  return if (next == attributes) this else copy(attributes = next)
}

/**
 * Recensione N2a · Una pagina orizzontale nata dalla scelta del formato misura le righe dal lato corto, come la sua
 * verticale; si segna nella pagina ([PaperSpacing.BASIS]). Una verticale non ne ha bisogno: lì larghezza e lato corto
 * coincidono.
 */
fun NotePage.withShortSideRuling(): NotePage =
  if (width <= height || attributes[PaperSpacing.BASIS] == PaperSpacing.SHORT_SIDE) this
  else copy(attributes = LinkedHashMap(attributes).apply { put(PaperSpacing.BASIS, PaperSpacing.SHORT_SIDE) })

/**
 * La distanza fra due righe sulla carta: un trentaseiesimo della larghezza, come da sempre, o del lato corto per le
 * pagine segnate da [withShortSideRuling]; poi il passo scelto. Così una pagina orizzontale scritta prima di N2a tiene
 * le sue righe, e 150% resta sempre più largo di 100%.
 */
val NotePage.rulingPitch: Float
  get() {
    val basis = if (attributes[PaperSpacing.BASIS] == PaperSpacing.SHORT_SIDE) shortSide else width
    return basis / 36f * paperSpacing / PaperSpacing.DEFAULT
  }

/**
 * N6b · Tinta di sfondo della carta. Vive negli attributi PN v2 della pagina ([ATTRIBUTE]): il bianco di serie non
 * viene scritto per mantenere compatibilità al bit con tutte le note esistenti. Valori futuri sconosciuti si disegnano
 * come bianco ma restano preservati negli attributi.
 */
enum class PaperTint(val key: String, val lightArgb: Int, val darkArgb: Int) {
  WHITE("white", 0xFFFFFFFF.toInt(), 0xFF000000.toInt()),
  CREAM("cream", 0xFFFDF5E6.toInt(), 0xFF1C1A15.toInt()),
  SAGE("sage", 0xFFF1F7F1.toInt(), 0xFF141B16.toInt()),
  SKY("sky", 0xFFF1F6FC.toInt(), 0xFF141921.toInt()),
  SAND("sand", 0xFFF6F1E9.toInt(), 0xFF1D1915.toInt()),
  GRAY("gray", 0xFFF3F4F6.toInt(), 0xFF18191C.toInt()),
  ;

  fun backgroundArgb(dark: Boolean): Int = if (dark) darkArgb else lightArgb

  companion object {
    const val ATTRIBUTE = "paper.tint"

    fun fromKey(raw: String?): PaperTint = entries.firstOrNull { it.key == raw } ?: WHITE
  }
}

val NotePage.paperTint: PaperTint
  get() = PaperTint.fromKey(attributes[PaperTint.ATTRIBUTE])

fun NotePage.withPaperTint(tint: PaperTint): NotePage {
  val next = if (tint == PaperTint.WHITE) attributes - PaperTint.ATTRIBUTE
  else LinkedHashMap(attributes).apply { put(PaperTint.ATTRIBUTE, tint.key) }
  return if (next == attributes) this else copy(attributes = next)
}

/**
 * Lotto 4 (NUCLEO §1.3) · Modelli speciali di carta da studio, memorizzati negli attributi PN v2 ([ATTRIBUTE]).
 * [STANDARD] non viene scritto per mantenere 100% di compatibilità al bit con tutte le note esistenti;
 * valori sconosciuti da versioni future ripiegano su [STANDARD] nel disegno restando preservati negli attributi.
 */
enum class PaperTemplate(val key: String) {
  STANDARD("standard"),
  CORNELL("cornell"),
  STAFF("staff"),
  ISOMETRIC("isometric"),
  WIDE_MARGIN("wide_margin"),
  ;

  companion object {
    const val ATTRIBUTE = "paper.template"

    fun fromKey(raw: String?): PaperTemplate = entries.firstOrNull { it.key == raw } ?: STANDARD
  }
}

val NotePage.paperTemplate: PaperTemplate
  get() = PaperTemplate.fromKey(attributes[PaperTemplate.ATTRIBUTE])

fun NotePage.withPaperTemplate(template: PaperTemplate): NotePage {
  val next = if (template == PaperTemplate.STANDARD) attributes - PaperTemplate.ATTRIBUTE
  else LinkedHashMap(attributes).apply { put(PaperTemplate.ATTRIBUTE, template.key) }
  return if (next == attributes) this else copy(attributes = next)
}

/**
 * Lotto E · Segnalibro di pagina salvato negli attributi PN v2 ([ATTRIBUTE]), compatibile al bit con le note esistenti
 * (assente quando non contrassegnato). Un valore vuoto `""` indica segnalibro senza etichetta personalizzata.
 */
object PageBookmark {
  const val ATTRIBUTE = "page.bookmark"
  const val MAX_LABEL_CHARS = 120

  fun sanitizeLabel(raw: String?): String = raw.orEmpty()
    .replace(Regex("[\\r\\n\\u000B\\u000C\\u0085\\u2028\\u2029]+"), " ")
    .trim()
    .let { text ->
      if (text.length <= MAX_LABEL_CHARS) text
      else {
        var cut = MAX_LABEL_CHARS
        if (cut > 0 && Character.isHighSurrogate(text[cut - 1])) cut--
        text.substring(0, cut).trimEnd()
      }
    }
}

val NotePage.isBookmarked: Boolean
  get() = PageBookmark.ATTRIBUTE in attributes

val NotePage.pageBookmarkLabel: String?
  get() = attributes[PageBookmark.ATTRIBUTE]?.takeIf { it.isNotBlank() }

fun NotePage.withPageBookmark(bookmarked: Boolean, label: String? = null): NotePage {
  val next = if (!bookmarked) attributes - PageBookmark.ATTRIBUTE
  else LinkedHashMap(attributes).apply { put(PageBookmark.ATTRIBUTE, PageBookmark.sanitizeLabel(label)) }
  return if (next == attributes) this else copy(attributes = next)
}

/** La pagina nuova ha passo righe, modello carta e tinta di quella da cui nasce; gli altri attributi restano a lei. */
internal fun NotePage.sameRuling(source: NotePage): NotePage = withPaperSpacing(source.paperSpacing)
  .withPaperTemplate(source.paperTemplate)
  .withPaperTint(source.paperTint)
  .let {
    if (source.attributes[PaperSpacing.BASIS] == PaperSpacing.SHORT_SIDE) it.withShortSideRuling() else it
  }
