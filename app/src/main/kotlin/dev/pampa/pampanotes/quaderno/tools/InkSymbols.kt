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
}
