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
import dev.pampa.pampanotes.quaderno.media.setCrop
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

internal typealias AssetBitmap = (Asset, Int?) -> Bitmap?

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

  fun draw(
    canvas: Canvas, page: NotePage, matrix: Matrix, dark: Boolean, bitmap: AssetBitmap, missingMedia: Set<String>,
  ) {
    val saved = canvas.save()
    try {
      canvas.concat(matrix)
      if (!canvas.clipRect(0f, 0f, page.width, page.height) || !canvas.getClipBounds(clip)) return
      canvas.drawColor(if (dark && page.pdf == null) Color.BLACK else Color.WHITE)
      val pdf = page.pdf
      if (pdf == null) {
        ruling(canvas, page, dark)
      } else {
        area.set(0f, 0f, page.width, page.height)
        if (pdf.asset.sha256 in missingMedia) waiting(canvas, page.width, dark = false)
        else {
          val background = bitmap(pdf.asset, pdf.index)
          if (background != null) canvas.drawBitmap(background, null, area, paint)
          else missing(canvas, dark = false)
        }
      }
      for (image in page.images) {
        val centerX = image.left + image.width / 2f
        val centerY = image.top + image.height / 2f
        val radius = hypot(image.width, image.height) / 2f
        if (centerX + radius < clip.left || centerY + radius < clip.top ||
          centerX - radius > clip.right || centerY - radius > clip.bottom) continue
        canvas.withRotation(image.rotation, centerX, centerY) {
          area.set(image.left, image.top, image.left + image.width, image.top + image.height)
          if (!canvas.quickRejectCompat(area)) {
            if (image.asset.sha256 in missingMedia) waiting(canvas, page.width, dark && pdf == null)
            else {
              val original = bitmap(image.asset, null)
              if (original != null) drawImage(canvas, image, original) else missing(canvas, dark)
            }
          }
        }
      }
    } finally {
      canvas.restoreToCount(saved)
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
    val pitch = page.width / 36f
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
