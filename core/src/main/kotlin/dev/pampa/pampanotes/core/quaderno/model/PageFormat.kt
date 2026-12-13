package dev.pampa.pampanotes.core.quaderno.model

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * N2a · I formati di una pagina nuova. La dimensione sta già nella pagina (`width`, `height`): il formato è solo il
 * modo di sceglierla. L'unità è quella della nota: un A4 verticale su una nota di sempre è 1080×1528, il default di
 * [NotePage]; in un PDF da 595 punti è 595×842.
 */
enum class PageFormat(val ratio: Float) {
  A4(1.41421356f),
  LETTER(11f / 8.5f),
}

enum class PageOrientation { PORTRAIT, LANDSCAPE }

data class PageSize(val width: Float, val height: Float)

/** Il lato corto delle pagine che la nota ha da sempre. */
const val DEFAULT_SHORT_SIDE = 1080f

/** Il lato lungo si arrotonda in su: un A4 da 1080 è alto 1528 come ogni pagina scritta finora. */
fun pageSize(format: PageFormat, orientation: PageOrientation, shortSide: Float = DEFAULT_SHORT_SIDE): PageSize {
  require(shortSide in 1f..100_000f)
  val long = ceil(shortSide * format.ratio)
  return if (orientation == PageOrientation.PORTRAIT) PageSize(shortSide, long) else PageSize(long, shortSide)
}

/** Il formato di una pagina, se è uno di quelli noti (entro mezzo punto percentuale). */
fun formatOf(width: Float, height: Float): Pair<PageFormat, PageOrientation>? {
  if (width <= 0f || height <= 0f) return null
  val ratio = max(width, height) / min(width, height)
  val format = PageFormat.entries.firstOrNull { abs(ratio - it.ratio) <= it.ratio * 0.005f } ?: return null
  return format to if (height >= width) PageOrientation.PORTRAIT else PageOrientation.LANDSCAPE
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
