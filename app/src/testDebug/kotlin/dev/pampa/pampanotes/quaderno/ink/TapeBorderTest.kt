package dev.pampa.pampanotes.quaderno.ink

import kotlin.math.ceil
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class TapeBorderTest {
  @Test fun cachedHorizontalRunsMatchEveryNeighbourInTheOriginalDisk() {
    val random = Random(319)
    val width = 173
    val height = 109
    for (band in listOf(1f, 1.4142135f, 1.4142137f, 2.98f, 5f, 12.75f, 32f)) {
      val pad = ceil(band).toInt() + 2
      for (kind in 0..4) {
        val pixels = IntArray(width * height) { i ->
          val x = i % width
          val y = i / width
          val alpha = when (kind) {
            0 -> 0
            1 -> 255
            2 -> if (x + y < 130) 0 else 255
            3 -> if (x % 41 == 17 && y % 19 == 3) 127 else 255
            else -> if (random.nextInt(8) == 0) random.nextInt(256) else 0
          }
          (alpha shl 24) or random.nextInt(0x1000000)
        }
        val fast = ColdTapeCases.Border(pixels, width, band)
        val limit = band.toInt()
        fun reference(i: Int, alpha: Int): Boolean {
          if (alpha in 1..254) return true
          for (dy in -limit..limit) for (dx in -limit..limit) {
            if (dx * dx + dy * dy > band * band) continue
            if (pixels[i + dy * width + dx] ushr 24 != alpha) return true
          }
          return false
        }
        repeat(1_000) {
          val index = random.nextInt(pad, height - pad) * width + random.nextInt(pad, width - pad)
          val alpha = pixels[index] ushr 24
          assertEquals("radius=$band sample=$index case=$kind", reference(index, alpha), fast.near(index, alpha))
        }
      }
    }
  }
}
