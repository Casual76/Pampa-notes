package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

internal object InkSymbols {
  private fun outline(name: String, line: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
      path(fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 2.1f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = line)
    }.build()

  val fountain by lazy {
    outline("Quaderno.Fountain") {
      moveTo(4f, 20f)
      lineTo(6.6f, 9.2f)
      lineTo(13.9f, 5.3f)
      lineTo(18.7f, 10.1f)
      lineTo(14.8f, 17.4f)
      close()
      moveTo(14.4f, 4.7f)
      lineTo(16.6f, 2.5f)
      lineTo(21.5f, 7.4f)
      lineTo(19.3f, 9.6f)
      moveTo(4.5f, 19.5f)
      lineTo(11.9f, 12.1f)
      moveTo(11.5f, 12.5f)
      curveTo(10.3f, 11.3f, 12.2f, 9.5f, 13.3f, 10.7f)
      curveTo(14.5f, 11.9f, 12.7f, 13.7f, 11.5f, 12.5f)
    }
  }

  val ballpoint by lazy {
    outline("Quaderno.Ballpoint") {
      moveTo(4.5f, 19.5f)
      lineTo(6f, 15f)
      lineTo(16.8f, 4.2f)
      quadTo(18.5f, 2.5f, 20.2f, 4.2f)
      quadTo(21.9f, 5.9f, 20.2f, 7.6f)
      lineTo(9.4f, 18.4f)
      close()
      moveTo(5f, 19f)
      lineTo(2.6f, 21.4f)
      moveTo(7.8f, 13.2f)
      lineTo(11.2f, 16.6f)
      moveTo(13.5f, 7.5f)
      lineTo(10.9f, 4.9f)
      lineTo(5.5f, 10.3f)
    }
  }

  val brush by lazy {
    outline("Quaderno.Brush") {
      moveTo(10f, 12.5f)
      curveTo(14.5f, 6.4f, 18.7f, 3f, 20.7f, 2.8f)
      curveTo(21f, 4.8f, 17.4f, 9.5f, 12f, 14.5f)
      close()
      moveTo(9.5f, 12.5f)
      curveTo(3f, 11.6f, 6.8f, 18.5f, 2.5f, 20f)
      curveTo(7.3f, 22.4f, 13.1f, 19.9f, 12f, 14.4f)
    }
  }

  val expand by lazy {
    outline("Quaderno.FullScreen") {
      moveTo(3f, 9f); verticalLineTo(4f); quadTo(3f, 3f, 4f, 3f); horizontalLineTo(9f)
      moveTo(15f, 3f); horizontalLineTo(20f); quadTo(21f, 3f, 21f, 4f); verticalLineTo(9f)
      moveTo(21f, 15f); verticalLineTo(20f); quadTo(21f, 21f, 20f, 21f); horizontalLineTo(15f)
      moveTo(9f, 21f); horizontalLineTo(4f); quadTo(3f, 21f, 3f, 20f); verticalLineTo(15f)
    }
  }

  val collapse by lazy {
    outline("Quaderno.ExitFullScreen") {
      moveTo(3f, 9f); horizontalLineTo(8f); quadTo(9f, 9f, 9f, 8f); verticalLineTo(3f)
      moveTo(15f, 3f); verticalLineTo(8f); quadTo(15f, 9f, 16f, 9f); horizontalLineTo(21f)
      moveTo(21f, 15f); horizontalLineTo(16f); quadTo(15f, 15f, 15f, 16f); verticalLineTo(21f)
      moveTo(9f, 21f); verticalLineTo(16f); quadTo(9f, 15f, 8f, 15f); horizontalLineTo(3f)
    }
  }

  val guide by lazy {
    outline("Quaderno.Guide") {
      moveTo(2.5f, 20f)
      horizontalLineTo(21.5f)
      moveTo(3f, 14f)
      curveTo(11f, 7f, 10.1f, 1.4f, 7.3f, 4.9f)
      curveTo(4.5f, 8.5f, 3.8f, 16.9f, 8.4f, 15.1f)
      curveTo(11.1f, 14f, 12.2f, 8.9f, 14.3f, 9.2f)
      curveTo(16.6f, 9.7f, 12.8f, 15.8f, 16.8f, 15.1f)
      curveTo(18.5f, 14.8f, 19.4f, 13.6f, 21f, 11.6f)
    }
  }

  val tape by lazy {
    outline("Quaderno.Tape") {
      moveTo(10f, 3f)
      curveTo(5.8f, 3f, 2.5f, 6.6f, 2.5f, 11f)
      curveTo(2.5f, 15.4f, 5.8f, 19f, 10f, 19f)
      horizontalLineTo(21.5f)
      lineTo(19.2f, 16.5f)
      lineTo(21.5f, 14f)
      horizontalLineTo(16.9f)
      moveTo(10f, 3f)
      curveTo(14.2f, 3f, 17.5f, 6.6f, 17.5f, 11f)
      curveTo(17.5f, 15.4f, 14.2f, 19f, 10f, 19f)
      moveTo(13f, 11f)
      curveTo(13f, 6.8f, 7f, 6.8f, 7f, 11f)
      curveTo(7f, 15.2f, 13f, 15.2f, 13f, 11f)
    }
  }

  // Two ruled lines, 10 apart, and a band as thick as the tape against them: half a line, three
  // quarters, a line and a bit (D59). Filled, so the three read apart even at icon size.
  private fun thicknessSymbol(name: String, band: Float): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
      path(fill = null, stroke = SolidColor(Color.Black), strokeAlpha = .45f, strokeLineWidth = 1.2f,
        strokeLineCap = StrokeCap.Round) {
        moveTo(2.5f, 7f)
        horizontalLineTo(21.5f)
        moveTo(2.5f, 17f)
        horizontalLineTo(21.5f)
      }
      val top = 12f - band / 2
      val bottom = 12f + band / 2
      val r = minOf(2f, band / 2)
      path(fill = SolidColor(Color.Black)) {
        moveTo(4f + r, top)
        horizontalLineTo(20f - r)
        quadTo(20f, top, 20f, top + r)
        verticalLineTo(bottom - r)
        quadTo(20f, bottom, 20f - r, bottom)
        horizontalLineTo(4f + r)
        quadTo(4f, bottom, 4f, bottom - r)
        verticalLineTo(top + r)
        quadTo(4f, top, 4f + r, top)
        close()
      }
    }.build()

  private val thin by lazy { thicknessSymbol("Quaderno.TapeThin", 5f) }
  private val medium by lazy { thicknessSymbol("Quaderno.TapeMedium", 7.5f) }
  private val thick by lazy { thicknessSymbol("Quaderno.TapeThick", 12f) }

  fun tapeThickness(thickness: TapeThickness): ImageVector = when (thickness) {
    TapeThickness.THIN -> thin
    TapeThickness.MEDIUM -> medium
    TapeThickness.THICK -> thick
  }

  val minus by lazy {
    outline("Quaderno.Minus") {
      moveTo(4f, 12f)
      horizontalLineTo(20f)
    }
  }

  val marker by lazy {
    outline("Quaderno.Marker") {
      moveTo(6.4f, 11.8f)
      lineTo(15.7f, 2.5f)
      lineTo(21.5f, 8.3f)
      lineTo(12.2f, 17.6f)
      lineTo(8.7f, 18.3f)
      lineTo(5.7f, 15.3f)
      close()
      moveTo(7f, 11.7f)
      lineTo(12.3f, 17f)
      moveTo(6.1f, 15.7f)
      lineTo(2.6f, 19.2f)
      lineTo(6.8f, 20.6f)
      lineTo(8.8f, 18.4f)
      moveTo(12f, 21f)
      horizontalLineTo(21f)
    }
  }

  val eraser by lazy {
    outline("Quaderno.Eraser") {
      moveTo(8f, 20f)
      lineTo(3.2f, 15.2f)
      curveTo(2.5f, 14.5f, 2.5f, 13.4f, 3.2f, 12.7f)
      lineTo(12.4f, 3.5f)
      curveTo(13.1f, 2.8f, 14.2f, 2.8f, 14.9f, 3.5f)
      lineTo(20.3f, 8.9f)
      curveTo(21f, 9.6f, 21f, 10.7f, 20.3f, 11.4f)
      lineTo(11.7f, 20f)
      close()
      moveTo(7.5f, 8.6f)
      lineTo(15.5f, 16.6f)
      moveTo(11.3f, 20f)
      horizontalLineTo(21f)
    }
  }

  val lasso by lazy {
    outline("Quaderno.Lasso") {
      moveTo(4.1f, 6.7f)
      curveTo(5.3f, 5.5f, 6.8f, 4.9f, 8.1f, 4.5f)
      moveTo(11.6f, 4f)
      curveTo(13.3f, 4f, 14.5f, 4.2f, 15.8f, 4.7f)
      moveTo(18.9f, 6.2f)
      curveTo(20.3f, 7.2f, 21.3f, 8.5f, 21.5f, 10f)
      moveTo(20.7f, 13.2f)
      curveTo(19f, 15.8f, 15.6f, 17f, 12.1f, 17f)
      moveTo(2.6f, 9.8f)
      curveTo(2.2f, 12.4f, 4.3f, 14.5f, 6.9f, 15.7f)
      moveTo(11.6f, 16.7f)
      curveTo(11.6f, 13.5f, 6.9f, 13.5f, 6.9f, 16.7f)
      curveTo(6.9f, 19.9f, 11.6f, 19.9f, 11.6f, 16.7f)
      moveTo(9f, 19.2f)
      curveTo(8.3f, 21f, 5.9f, 21.9f, 3.9f, 20.6f)
    }
  }

  val ruler by lazy {
    outline("Quaderno.Ruler") {
      moveTo(3.5f, 15.5f)
      lineTo(15.5f, 3.5f)
      quadTo(16.5f, 2.5f, 17.5f, 3.5f)
      lineTo(20.5f, 6.5f)
      quadTo(21.5f, 7.5f, 20.5f, 8.5f)
      lineTo(8.5f, 20.5f)
      quadTo(7.5f, 21.5f, 6.5f, 20.5f)
      lineTo(3.5f, 17.5f)
      quadTo(2.5f, 16.5f, 3.5f, 15.5f)
      close()
      moveTo(13.2f, 5.8f)
      lineTo(15.2f, 7.8f)
      moveTo(10.5f, 8.5f)
      lineTo(12.9f, 10.9f)
      moveTo(7.8f, 11.2f)
      lineTo(9.8f, 13.2f)
      moveTo(5.2f, 13.8f)
      lineTo(7.6f, 16.2f)
    }
  }

  val eyedropper by lazy {
    outline("Quaderno.Eyedropper") {
      moveTo(19.9f, 4.1f)
      curveTo(21f, 5.2f, 21f, 7f, 19.9f, 8.1f)
      lineTo(17.2f, 10.8f)
      lineTo(13.2f, 6.8f)
      lineTo(15.9f, 4.1f)
      curveTo(17f, 3f, 18.8f, 3f, 19.9f, 4.1f)
      close()
      moveTo(11.8f, 5.4f)
      lineTo(18.6f, 12.2f)
      moveTo(15.5f, 11.5f)
      lineTo(8.5f, 18.5f)
      lineTo(4.2f, 19.8f)
      lineTo(5.5f, 15.5f)
      lineTo(12.5f, 8.5f)
    }
  }
}
