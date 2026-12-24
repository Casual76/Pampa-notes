package dev.pampa.pampanotes.quaderno.text

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.NoCopySpan
import android.text.Spannable
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.UpdateLayout
import androidx.annotation.StringRes
import androidx.core.graphics.withClip
import androidx.core.net.toUri
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.core.quaderno.text.BODY_SIZE
import dev.pampa.pampanotes.core.quaderno.text.TextLinks
import dev.pampa.pampanotes.core.quaderno.text.slice
import kotlin.math.roundToInt

/**
 * N6 · Calcolo, riserva spazio e disegno condivisi delle [TextTable] sia su schermo (`NotebookTextView`) sia su PDF
 * (`PrintText`, sempre in chiaro).
 */
internal object TextTableRenderer {
  private const val OUTER_GAP = 14
  private const val CELL_PAD_H = 12
  private const val CELL_PAD_V = 8
  private const val MIN_ROW_HEIGHT = 44
  private const val MAX_TABLE_HEIGHT = 120_000
  private const val CELL_FONT_SCALE = 0.9f
  private const val BORDER_WIDTH = 1.5f
  private const val MAX_CACHED_TABLES = 48

  /**
   * Why [tables], which are already in [page], cannot stay there: null when they can. Creating, editing and pasting ask
   * here. A table hangs from the end of a line of text, and on a fixed page that line has to be there with it: a title
   * takes more room than a word of the body. A table which does not grow, compared with [was], is never refused: it
   * could not be made shorter either.
   */
  @StringRes
  fun problem(context: Context, page: NotePage, tables: List<TextTable>, paginated: Boolean, was: TextTable? = null): Int? {
    val width = page.width.roundToInt() - 2 * NotebookTextView.MARGIN
    val height = page.height.toInt() - 2 * NotebookTextView.MARGIN
    val regular = context.resources.getFont(dev.antigravity.fluidengine.ui.R.font.inter_regular)
    val bold = context.resources.getFont(dev.antigravity.fluidengine.ui.R.font.inter_bold)
    fun tall(table: TextTable) = measure(table, width, regular, bold).fullHeight
    // The words alone, without the room which the tables take under them.
    val words = page.text.copy(tables = emptyList())
    val lines by lazy(LazyThreadSafetyMode.NONE) { words.paperLayout(context, page.width) }
    for (table in tables) {
      val tall = tall(table)
      if (was != null && tall <= tall(was)) continue
      // As narrow as its margins: the layout of the words does not exist at all there.
      if (width <= 0) return R.string.qlottobs_table_no_room
      if (tall > MAX_TABLE_HEIGHT) return R.string.qlottobs_table_too_long
      if (!paginated) continue
      if (tall > height) return R.string.qn_table_too_tall
      val line = lines.getLineForOffset(table.offset)
      val high = lines.textBottom(line) - lines.getLineTop(line)
      val room = height - tall - high
      if (room < 0) return R.string.qn_table_too_tall
      // Taken to the top of the next page, a line gets the padding of its font, which it does not have here: less than its height.
      if (line > 0 && room < high) {
        val start = lines.getLineStart(line)
        val next = words.slice(start, table.offset + 1).paperLayout(context, page.width)
        if (tall + next.textBottom(next.getLineForOffset(table.offset - start)) > height) return R.string.qn_table_too_tall
      }
    }
    return null
  }

  private data class CacheKey(val table: TextTable, val width: Int, val dark: Boolean)

  // H8 · Cache LRU condivisa per evitare la ricostruzione di tutti gli StaticLayout a 120 Hz durante lo scorrimento/penna.
  private val measureCache = object : LinkedHashMap<CacheKey, MeasuredTable>(MAX_CACHED_TABLES + 1, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, MeasuredTable>?): Boolean =
      size > MAX_CACHED_TABLES
  }

  /** L4 · Svuota la cache LRU delle tabelle in RAM alla chiusura o al riblocco D54 di una nota bloccata. */
  fun clearCache() {
    synchronized(measureCache) { measureCache.clear() }
  }

  private val borderPaintLight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = BORDER_WIDTH
    color = 0xFFCBD5E1.toInt()
  }
  private val borderPaintDark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = BORDER_WIDTH
    color = 0xFF475569.toInt()
  }
  private val bgPaintLight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0xFFFFFFFF.toInt()
  }
  private val bgPaintDark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0xFF1E293B.toInt()
  }
  private val headerBgPaintLight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0xFFF1F5F9.toInt()
  }
  private val headerBgPaintDark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
    color = 0xFF334155.toInt()
  }

  data class MeasuredTable(
    val width: Int,
    val totalHeight: Int,
    val colWidths: IntArray,
    val rowHeights: IntArray,
    val layouts: List<List<StaticLayout>>,
  ) {
    /** Also of the rows which are past the most that a sheet can show. */
    val fullHeight get() = rowHeights.sum() + 2 * OUTER_GAP
  }

  fun measure(
    table: TextTable,
    availableWidth: Int,
    regularFace: Typeface,
    boldFace: Typeface,
    dark: Boolean = false,
  ): MeasuredTable {
    val safeWidth = availableWidth.coerceAtLeast(120)
    val key = CacheKey(table, safeWidth, dark)
    synchronized(measureCache) {
      measureCache[key]?.let { return it }
    }
    val built = computeMeasure(table, safeWidth, regularFace, boldFace, dark)
    synchronized(measureCache) {
      measureCache[key] = built
    }
    return built
  }

  private fun computeMeasure(
    table: TextTable,
    safeWidth: Int,
    regularFace: Typeface,
    boldFace: Typeface,
    dark: Boolean,
  ): MeasuredTable {
    val cols = table.columnCount
    val baseCol = safeWidth / cols
    val remainder = safeWidth - baseCol * cols
    val colWidths = IntArray(cols) { idx -> baseCol + if (idx < remainder) 1 else 0 }

    val textColor = if (dark) Color.WHITE else Color.BLACK
    val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      typeface = regularFace
      textSize = BODY_SIZE * CELL_FONT_SCALE
      color = textColor
    }
    val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      typeface = boldFace
      textSize = BODY_SIZE * CELL_FONT_SCALE
      color = textColor
    }

    val rowHeights = IntArray(table.rows.size)
    val layouts = ArrayList<List<StaticLayout>>(table.rows.size)
    var contentHeight = 0
    table.rows.forEachIndexed { rIdx, row ->
      val paint = if (table.headerRow && rIdx == 0) headerPaint else bodyPaint
      val rowLayouts = ArrayList<StaticLayout>(cols)
      var maxH = MIN_ROW_HEIGHT
      row.forEachIndexed { cIdx, cell ->
        val innerW = (colWidths[cIdx] - 2 * CELL_PAD_H).coerceAtLeast(16)
        val layout = StaticLayout.Builder.obtain(cell, 0, cell.length, paint, innerW)
          .setAlignment(Layout.Alignment.ALIGN_NORMAL)
          .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
          .apply { if (Build.VERSION.SDK_INT >= 28) setUseLineSpacingFromFallbacks(true) }
          .build()
        rowLayouts += layout
        maxH = maxOf(maxH, layout.height + 2 * CELL_PAD_V)
      }
      rowHeights[rIdx] = maxH
      layouts += rowLayouts
      contentHeight += maxH
    }
    val totalHeight = (contentHeight + 2 * OUTER_GAP).coerceIn(MIN_ROW_HEIGHT + 2 * OUTER_GAP, MAX_TABLE_HEIGHT)
    return MeasuredTable(safeWidth, totalHeight, colWidths, rowHeights, layouts)
  }

  /** Interior horizontal rules, relative to the top of the measured table. */
  fun rowBreaks(measured: MeasuredTable): List<Int> = buildList {
    var y = OUTER_GAP
    for (row in 0 until measured.rowHeights.lastIndex) {
      y += measured.rowHeights[row]
      if (y >= measured.totalHeight - OUTER_GAP) break
      add(y)
    }
  }

  private fun MeasuredTable.gridHeight() =
    minOf(rowHeights.sum(), (totalHeight - 2 * OUTER_GAP).coerceAtLeast(MIN_ROW_HEIGHT)).toFloat()

  /** Origine del testo e ritaglio effettivo della cella, nelle coordinate del layout del corpo. */
  class Cell(val layout: StaticLayout, val x: Float, val y: Float, val clip: RectF)

  fun cellOf(layout: Layout, table: TextTable, measured: MeasuredTable, row: Int, column: Int): Cell? {
    val bounds = boundsOf(layout, table, measured.width) ?: return null
    if (bounds.height() != measured.totalHeight.toFloat()) return null
    val cell = measured.layouts.getOrNull(row)?.getOrNull(column) ?: return null
    val gridTop = bounds.top + OUTER_GAP
    var y = gridTop
    var x = bounds.left
    for (r in 0 until row) y += measured.rowHeights[r]
    for (c in 0 until column) x += measured.colWidths[c]
    val bottom = minOf(y + measured.rowHeights[row] - 1f, gridTop + measured.gridHeight())
    val clip = RectF(x + 1f, y + 1f, x + measured.colWidths[column] - 1f, bottom)
    if (clip.isEmpty) return null
    return Cell(cell, x + CELL_PAD_H, y + CELL_PAD_V, clip)
  }

  fun draw(
    canvas: Canvas,
    measured: MeasuredTable,
    table: TextTable,
    left: Float,
    top: Float,
    dark: Boolean,
  ) {
    val gridTop = top + OUTER_GAP
    val gridWidth = measured.width.toFloat()
    val gridHeight = measured.gridHeight()
    val borderPaint = if (dark) borderPaintDark else borderPaintLight
    val bgPaint = if (dark) bgPaintDark else bgPaintLight
    val headerBgPaint = if (dark) headerBgPaintDark else headerBgPaintLight

    // L3 · Ritaglia entro l'altezza massima riservata in TableSpace così una tabella enorme non sborda mai sul testo sotto.
    canvas.withClip(left - BORDER_WIDTH, gridTop - BORDER_WIDTH, left + gridWidth + BORDER_WIDTH, gridTop + gridHeight + BORDER_WIDTH) {
      drawRect(left, gridTop, left + gridWidth, gridTop + gridHeight, bgPaint)
      if (table.headerRow && measured.rowHeights.isNotEmpty()) {
        drawRect(left, gridTop, left + gridWidth, minOf(gridTop + gridHeight, gridTop + measured.rowHeights[0]), headerBgPaint)
      }

      // Disegna il testo delle celle.
      var y = gridTop
      measured.layouts.forEachIndexed { rIdx, rowLayouts ->
        if (y >= gridTop + gridHeight) return@forEachIndexed
        var x = left
        val rowH = measured.rowHeights[rIdx]
        val cellBottom = minOf(y + rowH - 1f, gridTop + gridHeight)
        rowLayouts.forEachIndexed { cIdx, cellLayout ->
          withClip(x + 1f, y + 1f, x + measured.colWidths[cIdx] - 1f, cellBottom) {
            translate(x + CELL_PAD_H, y + CELL_PAD_V)
            cellLayout.draw(this)
          }
          x += measured.colWidths[cIdx]
        }
        y += rowH
      }

      // Disegna i bordi esterni e le linee interne della griglia.
      drawRect(left, gridTop, left + gridWidth, gridTop + gridHeight, borderPaint)
      var hx = left
      for (cIdx in 0 until measured.colWidths.lastIndex) {
        hx += measured.colWidths[cIdx]
        drawLine(hx, gridTop, hx, gridTop + gridHeight, borderPaint)
      }
      var hy = gridTop
      for (rIdx in 0 until measured.rowHeights.lastIndex) {
        hy += measured.rowHeights[rIdx]
        if (hy >= gridTop + gridHeight) break
        drawLine(left, hy, left + gridWidth, hy, borderPaint)
      }
    }
  }

  /** Restituisce il rettangolo in coordinate di layout (senza padding) per [table], o `null` se non posizionabile. */
  fun boundsOf(layout: Layout, table: TextTable, availableWidth: Int): RectF? {
    val body = layout.text as? Spanned ?: return null
    val lf = table.offset
    if (lf !in 0 until body.length || body[lf] != '\n') return null
    val space = body.getSpans(lf, lf + 1, TableSpace::class.java)
      .firstOrNull { body.getSpanStart(it) == lf && it.tableId == table.id }
      ?: return null
    val line = layout.getLineForOffset(lf)
    val bottom = layout.getLineBottom(line).toFloat()
    val top = bottom - space.height
    return RectF(0f, top, availableWidth.toFloat(), bottom)
  }
}

/** Riserva lo spazio verticale sotto il `\n` della tabella nel `StaticLayout`/`EditText` (gemello di `PhotoSpace`). */
internal class TableSpace(val tableId: String, val height: Int) : BlockHeightSpan(height), UpdateLayout, NoCopySpan

internal fun Spannable.applyTables(
  tables: List<TextTable>,
  width: Int,
  regularFace: Typeface,
  boldFace: Typeface,
) {
  val existing = mutableMapOf<Int, TableSpace>()
  for (span in getSpans(0, length, TableSpace::class.java)) {
    existing.put(getSpanStart(span), span)?.let { removeSpan(it) }
  }
  val safeWidth = width.coerceAtLeast(120)
  for (table in tables) {
    if (table.offset !in 0 until length || this[table.offset] != '\n') continue
    val measured = TextTableRenderer.measure(table, safeWidth, regularFace, boldFace, dark = false)
    val old = existing.remove(table.offset)
    if (old != null && getSpanEnd(old) == table.offset + 1 && old.tableId == table.id && old.height == measured.totalHeight) {
      continue
    }
    if (old != null) removeSpan(old)
    setSpan(
      TableSpace(table.id, measured.totalHeight),
      table.offset,
      table.offset + 1,
      Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
    )
  }
  existing.values.forEach { removeSpan(it) }
}

internal fun Layout.drawTables(
  canvas: Canvas,
  tables: List<TextTable>,
  width: Int,
  regularFace: Typeface,
  boldFace: Typeface,
  dark: Boolean,
  paddingLeft: Int = 0,
  paddingTop: Int = 0,
  clipScratch: Rect? = null,
) {
  if (tables.isEmpty()) return
  val clip = clipScratch ?: Rect()
  val hasClip = canvas.getClipBounds(clip)
  val safeWidth = width.coerceAtLeast(120)
  for (table in tables) {
    val rect = TextTableRenderer.boundsOf(this, table, safeWidth) ?: continue
    val top = rect.top + paddingTop
    val bottom = rect.bottom + paddingTop
    if (hasClip && (bottom < clip.top || top > clip.bottom)) continue
    val measured = TextTableRenderer.measure(table, safeWidth, regularFace, boldFace, dark = dark)
    TextTableRenderer.draw(canvas, measured, table, paddingLeft.toFloat(), top, dark = dark)
  }
}

internal fun Layout.tableAt(tables: List<TextTable>, width: Int, x: Float, y: Float): TextTable? {
  if (tables.isEmpty()) return null
  val safeWidth = width.coerceAtLeast(120)
  for (table in tables) {
    val rect = TextTableRenderer.boundsOf(this, table, safeWidth) ?: continue
    if (x in rect.left..rect.right && y in rect.top..rect.bottom) return table
  }
  return null
}

/**
 * N6 · Apre un URL esterno sicuro (`https://`, `http://`, `mailto:`) nel browser/app di sistema.
 * Rifiuta sempre schemi non sicuri (`file://`, `content://`, `javascript:`, `intent:`) prima ancora di costruire l'Intent.
 */
internal fun openExternalLink(context: Context, rawUrl: String): Boolean {
  val safe = TextLinks.normalizeSafeUrl(rawUrl) ?: return false
  val intent = Intent(Intent.ACTION_VIEW, safe.toUri().normalizeScheme()).apply {
    addCategory(Intent.CATEGORY_BROWSABLE)
    if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }
  return try {
    context.startActivity(intent)
    true
  } catch (_: ActivityNotFoundException) {
    false
  } catch (_: SecurityException) {
    false
  }
}
