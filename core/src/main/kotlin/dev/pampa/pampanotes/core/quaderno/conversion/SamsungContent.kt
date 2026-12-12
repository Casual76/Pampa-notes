package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.samsung.*
import java.util.TreeMap

internal fun validateText(value: String, checkCancelled: () -> Unit) {
  for (i in value.indices) {
    if (i % 4096 == 0) checkCancelled()
    val char = value[i]
    if (char.isHighSurrogate()) expect(value.getOrNull(i + 1)?.isLowSurrogate() == true)
    if (char.isLowSurrogate()) expect(i > 0 && value[i - 1].isHighSurrogate())
  }
}

internal fun convertStroke(
  source: SamsungStroke,
  report: ImportReport,
  checkCancelled: () -> Unit,
): PenStroke? {
  val points = InkPoints.Builder(source.x.size)
  var lastTime = 0
  for (i in source.x.indices) {
    if (i % 1024 == 0) checkCancelled()
    val x = source.x[i].toFloat()
    val y = source.y[i].toFloat()
    if (x !in -10_000_000f..10_000_000f || y !in -10_000_000f..10_000_000f) {
      report.warn(SamsungWarning.STROKE_SKIPPED)
      return null
    }
    val relative = source.time[i] - source.time[0]
    val time = relative.coerceIn(lastTime.toLong(), 16_777_215L).toInt()
    if (time.toLong() != relative) report.warn(SamsungWarning.TIME_ADJUSTED)
    lastTime = time
    val pressure = source.pressure[i].coerceIn(0f, 1f)
    val tilt = source.tilt[i].coerceIn(0f, 1.571f)
    val orientation = source.orientation[i].coerceIn(-6.284f, 6.284f)
    if (pressure != source.pressure[i]) report.warn(SamsungWarning.PRESSURE_CLAMPED)
    if (tilt != source.tilt[i]) report.warn(SamsungWarning.TILT_CLAMPED)
    if (orientation != source.orientation[i]) report.warn(SamsungWarning.ORIENTATION_CLAMPED)
    points.add(x, y, time, pressure, tilt, orientation)
  }
  val brush = when (source.penName?.substringAfterLast('.')) {
    "FountainPen" -> Brush.FOUNTAIN
    "Marker3", "Marker4" -> Brush.HIGHLIGHTER
    "BrushPen" -> Brush.BRUSH
    "TapePen" -> Brush.TAPE
    else -> {
      report.warn(SamsungWarning.BRUSH_FALLBACK)
      Brush.MONOLINE
    }
  }
  val width = source.size?.coerceIn(.01f, 1024f) ?: 3.5f
  if (width != source.size || source.argb == null) report.warn(SamsungWarning.STROKE_STYLE_ADJUSTED)
  report.warn(SamsungWarning.INK_UNVERIFIED)
  return PenStroke(brush = brush, color = source.argb ?: 0xff000000.toInt(), width = width, points = points.build())
}

private fun SamsungRange.hasTextStyle() =
  candidateArgb != null || candidateBold != null || candidateItalic != null ||
    candidateUnderline != null || candidateStrike != null || candidateHighlight != null ||
    candidateSize?.let { it in 1f..512f } == true

internal fun convertText(
  note: SamsungNote,
  pageCount: Int,
  report: ImportReport,
  budget: ImportBudget,
  checkCancelled: () -> Unit,
): PageText {
  for (text in listOf(note.title, note.body)) {
    for (inline in text.embedded) {
      checkCancelled()
      report.warn(SamsungWarning.INLINE_SKIPPED)
      when (val item = inline.element) {
        is SamsungImage -> if (!report.imageProblem(item)) report.warn(SamsungWarning.IMAGE_UNAVAILABLE)
        is SamsungStroke -> report.warn(SamsungWarning.STROKE_SKIPPED)
        is SamsungUnknown -> report.warn(SamsungWarning.UNKNOWN_OBJECT_SKIPPED)
      }
    }
  }
  for ((index, range) in note.title.styles.withIndex()) {
    if (index % 256 == 0) checkCancelled()
    report.warn(if (range.candidateTime != null) SamsungWarning.AUDIO_LINK_SKIPPED else SamsungWarning.TITLE_STYLE_SKIPPED)
  }
  val body = note.body
  val value = body.value
  budget.metadata(value.length * 6)
  validateText(value, checkCancelled)
  if (value.isNotEmpty()) {
    report.warn(SamsungWarning.TEXT_LAYOUT_UNVERIFIED)
    if (pageCount > 1) report.warn(SamsungWarning.TEXT_ON_FIRST_PAGE)
  }
  val events = LongArray(2 * body.styles.size)
  var count = 0
  for ((index, range) in body.styles.withIndex()) {
    if (index % 256 == 0) checkCancelled()
    val start = range.start
    val end = range.endExclusive
    if (range.candidateTime != null) {
      report.warn(SamsungWarning.AUDIO_LINK_SKIPPED)
    } else if (start >= end || value[start].isLowSurrogate() || value.getOrNull(end)?.isLowSurrogate() == true ||
      !range.hasTextStyle()) {
      report.warn(SamsungWarning.TEXT_STYLE_SKIPPED)
    } else {
      events[count++] = (start.toLong() shl 32) or index.toLong()
      events[count++] = (end.toLong() shl 32) or index.toLong()
    }
  }
  events.sort(0, count)
  val active = mutableMapOf<Int, TreeMap<Int, SamsungRange>>()
  fun current(kind: Int) = active[kind]?.lastEntry()?.value
  val spans = mutableListOf<TextSpan>()
  val plain = TextStyle()
  var cursor = 0
  for (i in 0 until count) {
    if (i % 256 == 0) checkCancelled()
    val at = (events[i] ushr 32).toInt()
    if (at != cursor) {
      val style = TextStyle(
        bold = current(5)?.candidateBold == true,
        italic = current(6)?.candidateItalic == true,
        underline = current(7)?.candidateUnderline == true,
        strike = current(20)?.candidateStrike == true,
        fontSize = current(3)?.candidateSize,
        color = current(1)?.candidateArgb,
        // Il trasparente annulla lo sfondo sottostante solo finché questo intervallo è attivo.
        highlight = current(17)?.candidateHighlight?.takeUnless { it ushr 24 == 0 },
      )
      val previous = spans.lastOrNull()
      if (previous != null && previous.end == cursor && previous.style == style) {
        spans[spans.lastIndex] = previous.copy(end = at)
      } else if (style != plain) {
        budget.metadata(192)
        spans.add(TextSpan(cursor, at, style))
      }
      cursor = at
    }
    val index = events[i].toInt()
    val range = body.styles[index]
    val attribute = active.getOrPut(range.kind) { TreeMap() }
    if (range.start == at) attribute[index] = range else attribute.remove(index)
  }
  return PageText(value, spans, paragraphs = samsungParagraphs(value, body.paragraphs, report, budget, checkCancelled))
}
