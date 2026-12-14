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
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.paperTint
import dev.pampa.pampanotes.core.quaderno.model.rulingPitch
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
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
  private val clock = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
  }
  private val clip = Rect()
  private val area = RectF()
  private val region = Rect()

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
          if (background != null) canvas.drawBitmap(background, null, area, paint)
          else missing(canvas, dark = false)
        }
      }
      for (image in page.images) if (image.id !in hidden) place(canvas, image, page.width, themed, bitmap, missingMedia)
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
      for (image in images) place(canvas, image, page.width, themed, bitmap, missingMedia)
    } finally {
      canvas.restoreToCount(saved)
    }
  }

  private fun place(
    canvas: Canvas, image: PageImage, pageWidth: Float, themed: Boolean, bitmap: AssetBitmap, missingMedia: Set<String>,
  ) {
    val centerX = image.left + image.width / 2f
    val centerY = image.top + image.height / 2f
    val radius = hypot(image.width, image.height) / 2f
    if (centerX + radius < clip.left || centerY + radius < clip.top ||
      centerX - radius > clip.right || centerY - radius > clip.bottom) return
    canvas.withRotation(image.rotation, centerX, centerY) {
      area.set(image.left, image.top, image.left + image.width, image.top + image.height)
      if (!canvas.quickRejectCompat(area)) {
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
    region.setCrop(image.crop, original.width, original.height)
    if (region.isEmpty) missing(canvas, dark = false)
    else canvas.drawBitmap(original, region, area, paint)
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
}

/** Lines of ruled paper across the width of a sheet: also the measure of the tape's thicknesses. */
internal const val RULES_ACROSS = 36f
