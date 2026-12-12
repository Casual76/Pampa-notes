package dev.pampa.pampanotes.quaderno.output

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.ceil
import dev.pampa.pampanotes.core.quaderno.aria.LightRegion
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class AriaGraphic(private val store: NotebookStore, private val media: NotebookMedia) {
  suspend fun prepare(region: LightRegion, authorized: (LightRegion) -> Boolean): ByteArray =
    withContext(Dispatchers.IO) {
      rendering.withLock {
        require(authorized(region) && region.note.revision > 0)
        val page = store.visualPage(region) { authorized(region) }
        val area = region.area
        require(area.right <= page.width && area.bottom <= page.height)
        val budget = PrintBudget()
        val index = InkIndex()
        budget.includeRegion(page, Rect(area.left.toInt(), area.top.toInt(), ceil(area.right).toInt(), ceil(area.bottom).toInt()), index)
        val output = ByteArrayOutputStream()
        PrintGraphics(media, region.note.id, page, budget, index = index).selection(area) { image ->
          check(image.width <= region.widthPx && image.height <= region.heightPx)
          check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        currentCoroutineContext().ensureActive()
        val latest = store.revisions(listOf(region.note.id)).getValue(region.note.id)
        if (latest != region.note.revision) throw StaleRevision()
        require(authorized(region))
        output.toByteArray()
      }
    }

  private companion object {
    val rendering = Mutex()
  }
}
