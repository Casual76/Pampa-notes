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

/** La distanza fra due righe sulla carta: un trentaseiesimo del lato corto, per il passo scelto. */
val NotePage.rulingPitch: Float get() = shortSide / 36f * paperSpacing / PaperSpacing.DEFAULT
