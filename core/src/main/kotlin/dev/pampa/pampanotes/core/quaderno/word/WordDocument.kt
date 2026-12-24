package dev.pampa.pampanotes.core.quaderno.word

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.text.canBeOne
import dev.pampa.pampanotes.core.quaderno.text.continuesText
import dev.pampa.pampanotes.core.quaderno.text.joined
import dev.pampa.pampanotes.core.quaderno.text.withoutPageReturn
import java.io.Writer
import kotlin.math.roundToInt

private const val WP = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
private const val DRAWING = "http://schemas.openxmlformats.org/drawingml/2006/main"
private const val PICTURE = "http://schemas.openxmlformats.org/drawingml/2006/picture"
private const val A4_WIDTH = 11906
private const val A4_HEIGHT = 16838
private const val MAX_TWIPS = 31680
private const val EMU_PER_TWIP = 635
internal const val FONT_SIZE = 28f
internal const val MARGIN = 64f

internal class WordPaper(page: NotePage, fixed: Boolean) {
  private val target = if (fixed && page.width > page.height) A4_HEIGHT else A4_WIDTH
  val scale = if (fixed) minOf(target / page.width, MAX_TWIPS / page.height) else target / page.width
  val width = (page.width * scale).roundToInt().coerceAtLeast(1)
  val height = if (fixed) (page.height * scale).roundToInt().coerceIn(1, MAX_TWIPS) else A4_HEIGHT
  private val margin = (MARGIN * scale).roundToInt().coerceAtMost(minOf(width, height) / 4)

  fun size(font: Float = FONT_SIZE) = (font * scale / 10).roundToInt().coerceIn(2, 1638)

  fun section(xml: Writer) {
    val orientation = if (width > height) "landscape" else "portrait"
    xml.write("""<w:sectPr><w:type w:val="nextPage"/>""")
    xml.write("""<w:pgSz w:w="$width" w:h="$height" w:orient="$orientation"/>""")
    xml.write("""<w:pgMar w:top="$margin" w:right="$margin" w:bottom="$margin" w:left="$margin" """)
    xml.write("""w:header="0" w:footer="0" w:gutter="0"/></w:sectPr>""")
  }
}

internal fun Writer.styles() {
  write("""<w:styles xmlns:w="$W"><w:style w:type="paragraph" w:default="1" w:styleId="Normal">""")
  write("""<w:name w:val="Normal"/><w:pPr><w:widowControl w:val="0"/>""")
  write("""<w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/></w:pPr>""")
  write("""<w:rPr><w:rFonts w:ascii="Inter" w:hAnsi="Inter"/><w:color w:val="000000"/></w:rPr>""")
  write("</w:style></w:styles>")
}

/** [count] pages from [first] on with one text: [page] has all of it, and each one begins at one of the [starts]. */
internal class WordPages(val first: Int, val count: Int, val page: NotePage, val starts: List<Int>)

/** A sentence which goes on in the next page is one sentence in Word too, as long as the paper is the same. */
internal fun NotebookDocument.wordTexts(): List<WordPages> = buildList {
  var first = 0
  while (first < pages.size) {
    checkpoint()
    val paper = pages[first]
    val parts = mutableListOf(paper.text)
    val starts = mutableListOf(0)
    var length = paper.text.value.length
    var next = first + 1
    while (paginated && next < pages.size) {
      checkpoint()
      val below = pages[next]
      if (!below.continuesText(pages[next - 1]) || below.width != paper.width || below.height != paper.height ||
        length == 0 || below.text.value.isEmpty()) break
      parts += below.text
      if (!parts.canBeOne()) {
        parts.removeAt(parts.lastIndex)
        break
      }
      starts += length
      length += below.text.value.length
      next++
    }
    var page = paper.copy(text = parts.joined())
    // Where it goes on in another section, the return at the end would be a line more on this page.
    if (next < pages.size && pages[next].continuesText(pages[next - 1])) page = page.copy(text = page.text.withoutPageReturn())
    add(WordPages(first, next - first, page, starts))
    first = next
  }
}

internal fun Writer.document(
  note: NotebookDocument,
  regions: List<WordSheet>,
  hyperlinks: Map<String, String> = emptyMap(),
  texts: List<WordPages> = note.wordTexts(),
) {
  write("""<w:document xmlns:w="$W" xmlns:r="$REL" xmlns:wp="$WP" xmlns:a="$DRAWING" xmlns:pic="$PICTURE">""")
  write("""<w:background w:color="FFFFFF"/><w:body>""")
  for (sheet in texts) {
    checkpoint()
    val fixed = note.paginated || sheet.page.pdf != null
    val paper = WordPaper(sheet.page, fixed)
    val slices = if (fixed) regions.subList(sheet.first, sheet.first + sheet.count) else regions
    val last = sheet === texts.last()
    pageText(sheet.page, paper, slices, last, hyperlinks, sheet.starts.takeIf { sheet.count > 1 })
    if (last) paper.section(this)
  }
  write("</w:body></w:document>")
}

internal fun Writer.picture(paper: WordPaper, region: WordSheet, id: Int, tape: Boolean) {
  val cx = paper.width * EMU_PER_TWIP
  val cy = (region.height * paper.scale * EMU_PER_TWIP).roundToInt().coerceIn(1, paper.height * EMU_PER_TWIP)
  write("""<w:r><w:drawing><wp:anchor distT="0" distB="0" distL="0" distR="0" simplePos="0" """)
  write(if (tape) """relativeHeight="1" behindDoc="0" """ else """relativeHeight="0" behindDoc="1" """)
  write("""locked="0" layoutInCell="1" allowOverlap="1">""")
  write("""<wp:simplePos x="0" y="0"/>""")
  write("""<wp:positionH relativeFrom="page"><wp:posOffset>0</wp:posOffset></wp:positionH>""")
  write("""<wp:positionV relativeFrom="page"><wp:posOffset>0</wp:posOffset></wp:positionV>""")
  write("""<wp:extent cx="$cx" cy="$cy"/><wp:wrapNone/><wp:docPr id="$id" name="Image $id"/>""")
  write("""<wp:cNvGraphicFramePr><a:graphicFrameLocks noChangeAspect="1"/></wp:cNvGraphicFramePr>""")
  write("""<a:graphic><a:graphicData uri="$PICTURE"><pic:pic><pic:nvPicPr>""")
  write("""<pic:cNvPr id="$id" name="image$id.png"/><pic:cNvPicPr/></pic:nvPicPr>""")
  write("""<pic:blipFill><a:blip r:embed="image$id"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>""")
  write("""<pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>""")
  write("""<a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData>""")
  write("</a:graphic></wp:anchor></w:drawing></w:r>")
}
