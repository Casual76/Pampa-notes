package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.core.graphics.withRotation
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.Crop
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.PaperTemplate
import dev.pampa.pampanotes.core.quaderno.model.paperTemplate
import dev.pampa.pampanotes.core.quaderno.model.paperTint
import dev.pampa.pampanotes.core.quaderno.model.pdfPlace
import dev.pampa.pampanotes.core.quaderno.model.rulingPitch
import dev.pampa.pampanotes.quaderno.ink.ColdDrawStats
import dev.pampa.pampanotes.quaderno.ink.startNs
import dev.pampa.pampanotes.quaderno.media.NotebookImages
import dev.pampa.pampanotes.quaderno.media.setCrop
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

internal typealias AssetBitmap = (Asset, Int?) -> Bitmap?

/**
 * Plain paper follows the app's theme in dark mode, and so do black and white ink and text on it. A PDF page keeps its
 * own colours, and so does a page whose paper is a photo: a locked image filling the page from its corner, as a
 * converted annotation has. A photo the writer placed (never locked) stays a photo on themed paper.
 */
internal val NotePage.paperFollowsTheme: Boolean
  get() = pdf == null && images.firstOrNull()?.let { paper ->
    paper.locked && paper.left == 0f && paper.top == 0f && paper.width == width && paper.height == height &&
      paper.rotation == 0f
  } != true

internal class PaperRenderer {
  var stats: ColdDrawStats? = null
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
  private val clock = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
  }
  private val clip = Rect()
  private val area = RectF()
  private val region = Rect()
  private val window = PhotoWindow()
  private val full = Crop()

  fun draw(canvas: Canvas, page: NotePage, matrix: Matrix, dark: Boolean, bitmap: AssetBitmap) =
    draw(canvas, page, matrix, dark, bitmap, emptySet())

  /** [hidden] are photos another pass draws: N1, a selection that moves draws them with [drawImages]. */
  fun draw(
    canvas: Canvas, page: NotePage, matrix: Matrix, dark: Boolean, bitmap: AssetBitmap, missingMedia: Set<String>,
    hidden: Set<String> = emptySet(),
  ) {
    val saved = canvas.save()
    try {
      canvas.concat(matrix)
      if (!canvas.clipRect(0f, 0f, page.width, page.height) || !canvas.getClipBounds(clip)) return
      val observer = stats
      val start = observer.startNs
      val follows = page.paperFollowsTheme
      val themed = dark && follows
      canvas.drawColor(if (follows) page.paperTint.backgroundArgb(themed) else Color.WHITE)
      val pdf = page.pdf
      if (pdf == null) {
        ruling(canvas, page, themed)
      } else {
        area.set(0f, 0f, page.width, page.height)
        if (pdf.asset.sha256 in missingMedia) waiting(canvas, page.width, dark = false)
        else {
          val background = bitmap(pdf.asset, pdf.index)
          if (background == null) missing(canvas, dark = false) else {
            val place = page.pdfPlace
            canvas.withRotation(place.degrees, page.width / 2, page.height / 2) {
              area.set(place.left, place.top, place.left + place.width, place.top + place.height)
              drawBitmap(background, null, area, paint)
            }
          }
        }
      }
      val photos = observer.startNs
      observer?.let { it.paperNs += photos - start }
      for (image in page.images) if (image.id !in hidden) place(canvas, image, page.width, themed, bitmap, missingMedia, observer)
      observer?.let { it.photoNs += System.nanoTime() - photos }
    } finally {
      canvas.restoreToCount(saved)
    }
  }

  /** N1 · Le foto di una selezione in movimento, sopra la carta e sotto l'inchiostro, portate da [extra]. */
  fun drawImages(
    canvas: Canvas, page: NotePage, images: List<PageImage>, matrix: Matrix, extra: Matrix?, dark: Boolean,
    bitmap: AssetBitmap, missingMedia: Set<String>,
  ) {
    if (images.isEmpty()) return
    val saved = canvas.save()
    try {
      canvas.concat(matrix)
      if (!canvas.clipRect(0f, 0f, page.width, page.height)) return
      if (extra != null) canvas.concat(extra)
      if (!canvas.getClipBounds(clip)) return
      val themed = dark && page.paperFollowsTheme
      val observer = stats
      val photos = observer.startNs
      for (image in images) place(canvas, image, page.width, themed, bitmap, missingMedia, observer)
      observer?.let { it.photoNs += System.nanoTime() - photos }
    } finally {
      canvas.restoreToCount(saved)
    }
  }

  private fun place(
    canvas: Canvas, image: PageImage, pageWidth: Float, themed: Boolean, bitmap: AssetBitmap, missingMedia: Set<String>,
    observer: ColdDrawStats?,
  ) {
    observer?.let { it.photosExamined++ }
    val centerX = image.left + image.width / 2f
    val centerY = image.top + image.height / 2f
    val radius = hypot(image.width, image.height) / 2f
    if (centerX + radius < clip.left || centerY + radius < clip.top ||
      centerX - radius > clip.right || centerY - radius > clip.bottom) return
    canvas.withRotation(image.rotation, centerX, centerY) {
      area.set(image.left, image.top, image.left + image.width, image.top + image.height)
      if (!canvas.quickRejectCompat(area)) {
        observer?.let { it.photosVisible++ }
        if (image.asset.sha256 in missingMedia) waiting(canvas, pageWidth, themed)
        else {
          val original = bitmap(image.asset, null)
          if (original != null) drawImage(canvas, image, original) else missing(canvas, themed)
        }
      }
    }
  }

  private fun Canvas.quickRejectCompat(bounds: RectF): Boolean {
    val local = Rect()
    return !getClipBounds(local) || !local.intersects(floor(bounds.left).toInt(), floor(bounds.top).toInt(),
      ceil(bounds.right).toInt(), ceil(bounds.bottom).toInt())
  }

  private fun drawImage(canvas: Canvas, image: PageImage, original: Bitmap) {
    val crop = image.crop
    if (crop == full) {
      canvas.drawBitmap(original, null, area, paint)
      return
    }
    val source = NotebookImages.previewSource(original)
    if (source == null) {
      region.setCrop(crop, original.width, original.height)
      if (!window.draw(canvas, original, area, region.left.toDouble(), region.top.toDouble(),
          region.right.toDouble(), region.bottom.toDouble())) missing(canvas, dark = false)
      return
    }

    // Round inward once on the same pixel grid as the PNG and PN, including the safety inset
    // of very large exports. In a reduced bitmap the resulting edges can fall between pixels.
    val plan = try {
      source.exportPlan(source.mime, crop)
    } catch (_: IllegalArgumentException) {
      return missing(canvas, dark = false)
    }
    val rect = plan.cropRect
    val left = rect.left.toDouble() * original.width / plan.targetSize.width
    val top = rect.top.toDouble() * original.height / plan.targetSize.height
    val right = rect.right.toDouble() * original.width / plan.targetSize.width
    val bottom = rect.bottom.toDouble() * original.height / plan.targetSize.height
    if (!window.draw(canvas, original, area, left, top, right, bottom, source)) {
      missing(canvas, dark = false)
    }
  }

  private fun waiting(canvas: Canvas, pageWidth: Float, dark: Boolean) {
    missing(canvas, dark)
    val radius = minOf(area.width(), area.height(), pageWidth / 4f) / 6f
    val x = area.centerX()
    val y = area.centerY()
    clock.color = paint.color
    clock.alpha = 128
    clock.strokeWidth = radius / 7f
    canvas.drawCircle(x, y, radius, clock)
    canvas.drawLine(x, y, x, y - radius * .6f, clock)
    canvas.drawLine(x, y, x + radius * .4f, y + radius * .2f, clock)
  }

  private fun missing(canvas: Canvas, dark: Boolean) {
    paint.color = if (dark) Color.WHITE else Color.BLACK
    paint.alpha = 24
    canvas.drawRect(area, paint)
    paint.alpha = 255
  }

  private fun ruling(canvas: Canvas, page: NotePage, dark: Boolean) {
    val template = page.paperTemplate
    if (template != PaperTemplate.STANDARD) {
      drawTemplate(canvas, page, template, dark)
      return
    }
    if (page.paper == Paper.PLAIN) return
    // N2a · Dal lato corto (o larghezza per pagine orizzontali pre-N2a), col passo scelto.
    val pitch = page.rulingPitch
    paint.color = if (dark) Color.WHITE else Color.BLACK
    paint.alpha = if (page.paper == Paper.DOTS) 56 else 28
    paint.strokeWidth = pitch / 38f
    val columns = floor(clip.left / pitch).toInt()..ceil(clip.right / pitch).toInt()
    val rows = floor(clip.top / pitch).toInt()..ceil(clip.bottom / pitch).toInt()
    if (page.paper == Paper.GRID) for (column in columns) {
      canvas.drawLine(column * pitch, clip.top.toFloat(), column * pitch, clip.bottom.toFloat(), paint)
    }
    for (row in rows) {
      if (page.paper == Paper.DOTS) {
        for (column in columns) canvas.drawCircle(column * pitch, row * pitch, pitch / 26f, paint)
      } else {
        canvas.drawLine(clip.left.toFloat(), row * pitch, clip.right.toFloat(), row * pitch, paint)
      }
    }
    paint.alpha = 255
  }

  /** Lotto 4 (NUCLEO §1.3) · Modelli speciali di carta da studio in O(righe visibili), coerenti con `paperSpacing`. */
  private fun drawTemplate(canvas: Canvas, page: NotePage, template: PaperTemplate, dark: Boolean) {
    val pitch = page.rulingPitch
    if (!pitch.isFinite() || pitch <= 0f) return
    val baseColor = if (dark) Color.WHITE else Color.BLACK
    val marginAccent = if (dark) Color.argb(115, 232, 118, 118) else Color.argb(95, 200, 72, 72)
    val left = clip.left.toFloat()
    val right = clip.right.toFloat()
    val top = clip.top.toFloat()
    val bottom = clip.bottom.toFloat()
    when (template) {
      PaperTemplate.STANDARD -> Unit
      PaperTemplate.CORNELL -> {
        val headerY = (pitch * 4.5f).coerceAtMost(page.height * 0.22f)
        // M8 · Su pagine a formato fisso (non rotoli continui estesi) mostra la fascia riassunto in fondo;
        // su rotoli lunghi la omette per evitare che l'estensione del foglio sposti la linea sopra le note.
        val hasSummary = page.height > pitch * 10.5f && page.height <= page.width * 2.5f
        val summaryTop = if (hasSummary) (page.height - pitch * 6f).coerceAtLeast(headerY + pitch * 2f) else page.height
        val cueX = page.width * 0.28f

        // Righe orizzontali nella zona note (dalla colonna spunti al margine destro) e nel riassunto.
        paint.color = baseColor
        paint.alpha = 28
        paint.strokeWidth = pitch / 38f
        val firstNoteRow = ceil((maxOf(top, headerY + pitch * 0.5f) - headerY) / pitch).toInt().coerceAtLeast(1)
        val lastNoteRow = floor((minOf(bottom, summaryTop - pitch * 0.25f) - headerY) / pitch).toInt()
        val notesLeft = maxOf(left, cueX)
        if (notesLeft < right) {
          for (row in firstNoteRow..lastNoteRow) {
            val y = headerY + row * pitch
            canvas.drawLine(notesLeft, y, right, y, paint)
          }
        }
        if (hasSummary && bottom >= summaryTop) {
          val firstSum = ceil((maxOf(top, summaryTop + pitch * 0.5f) - summaryTop) / pitch).toInt().coerceAtLeast(1)
          val lastSum = floor((minOf(bottom, page.height - pitch * 0.4f) - summaryTop) / pitch).toInt()
          for (row in firstSum..lastSum) {
            val y = summaryTop + row * pitch
            canvas.drawLine(left, y, right, y, paint)
          }
        }

        // Linee strutturali Cornell (intestazione, colonna spunti e fascia riassunto).
        paint.color = baseColor
        paint.alpha = 76
        paint.strokeWidth = pitch / 22f
        if (headerY in top..bottom) canvas.drawLine(left, headerY, right, headerY, paint)
        if (hasSummary && summaryTop in top..bottom) canvas.drawLine(left, summaryTop, right, summaryTop, paint)
        val cueTop = maxOf(top, headerY)
        val cueBottom = minOf(bottom, summaryTop)
        if (cueX in left..right && cueTop < cueBottom) {
          paint.color = marginAccent
          canvas.drawLine(cueX, cueTop, cueX, cueBottom, paint)
        }
      }
      PaperTemplate.STAFF -> {
        val marginX = page.width * 0.075f
        val staffLeft = maxOf(marginX, left)
        val staffRight = minOf(page.width - marginX, right)
        if (staffLeft < staffRight) {
          val lineGap = pitch * 0.34f
          val staffHeight = lineGap * 4f
          val blockPitch = staffHeight + pitch * 2.0f
          val firstTop = pitch * 2.5f
          val firstBlock = floor((top - firstTop - staffHeight) / blockPitch).toInt().coerceAtLeast(0)
          val lastBlock = ceil((bottom - firstTop) / blockPitch).toInt()
          paint.color = baseColor
          paint.alpha = 68
          paint.strokeWidth = pitch / 34f
          for (block in firstBlock..lastBlock) {
            val staffTop = firstTop + block * blockPitch
            val staffBottom = staffTop + staffHeight
            if (staffBottom > page.height - pitch * 0.75f) break
            if (staffBottom < top || staffTop > bottom) continue
            for (line in 0..4) {
              val y = staffTop + line * lineGap
              if (y in top..bottom) canvas.drawLine(staffLeft, y, staffRight, y, paint)
            }
            if (marginX in left..right) canvas.drawLine(marginX, staffTop, marginX, staffBottom, paint)
            val rightCap = page.width - marginX
            if (rightCap in left..right) canvas.drawLine(rightCap, staffTop, rightCap, staffBottom, paint)
          }
        }
      }
      PaperTemplate.ISOMETRIC -> {
        val s = pitch * 1.15f
        val dx = s * COS_30
        val slope = TAN_30
        paint.color = baseColor
        paint.alpha = 32
        paint.strokeWidth = pitch / 40f
        // Linee verticali.
        val firstCol = floor(left / dx).toInt()
        val lastCol = ceil(right / dx).toInt()
        for (col in firstCol..lastCol) {
          val x = col * dx
          canvas.drawLine(x, top, x, bottom, paint)
        }
        // Diagonali +30°: y = slope * x + k * s.
        val minPos = floor((top - slope * right) / s).toInt()
        val maxPos = ceil((bottom - slope * left) / s).toInt()
        for (k in minPos..maxPos) {
          val c = k * s
          canvas.drawLine(left, slope * left + c, right, slope * right + c, paint)
        }
        // Diagonali -30°: y = -slope * x + k * s.
        val minNeg = floor((top + slope * left) / s).toInt()
        val maxNeg = ceil((bottom + slope * right) / s).toInt()
        for (k in minNeg..maxNeg) {
          val c = k * s
          canvas.drawLine(left, -slope * left + c, right, -slope * right + c, paint)
        }
      }
      PaperTemplate.WIDE_MARGIN -> {
        paint.color = baseColor
        paint.alpha = 28
        paint.strokeWidth = pitch / 38f
        val rows = floor(top / pitch).toInt()..ceil(bottom / pitch).toInt()
        for (row in rows) {
          canvas.drawLine(left, row * pitch, right, row * pitch, paint)
        }
        // Doppio margine verticale sinistro da quaderno classico.
        val marginX = page.width * 0.14f
        val secondX = marginX + pitch * 0.18f
        paint.color = marginAccent
        paint.strokeWidth = pitch / 28f
        if (marginX in left..right) canvas.drawLine(marginX, top, marginX, bottom, paint)
        if (secondX in left..right) canvas.drawLine(secondX, top, secondX, bottom, paint)
      }
    }
    paint.alpha = 255
  }
}

private const val COS_30 = 0.8660254f
private const val TAN_30 = 0.57735027f

/** Lines of ruled paper across the width of a sheet: also the measure of the tape's thicknesses. */
internal const val RULES_ACROSS = 36f
