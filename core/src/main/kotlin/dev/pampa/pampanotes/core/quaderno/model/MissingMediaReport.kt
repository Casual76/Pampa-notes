package dev.pampa.pampanotes.core.quaderno.model

/** Lotto F · Tipo di allegato mancante referenziato dal documento (`missingMedia`). */
enum class MissingMediaKind {
  PDF,
  IMAGE,
  AUDIO,
  ORIGINAL,
}

/** Lotto F · Dettaglio azionabile di un allegato locale in attesa di ripristino/sincronizzazione. */
data class MissingMediaItem(
  val sha256: String,
  val shortSha: String,
  val kind: MissingMediaKind,
  val mime: String,
  val expectedBytes: Long,
  val pageNumbers: List<Int> = emptyList(),
  val recordingNames: List<String> = emptyList(),
)

/**
 * Lotto F · Ispeziona [NotebookDocument.missingMedia] raccogliendo tipo, dimensione attesa,
 * pagine o registrazioni impattate e impronta abbreviata (`8` caratteri) in ordine deterministico.
 */
fun NotebookDocument.missingMediaItems(): List<MissingMediaItem> {
  if (missingMedia.isEmpty()) return emptyList()
  val pdfPages = linkedMapOf<String, MutableList<Int>>()
  val pdfAssets = hashMapOf<String, Asset>()
  val imagePages = linkedMapOf<String, MutableList<Int>>()
  val imageAssets = hashMapOf<String, Asset>()
  pages.forEachIndexed { idx, page ->
    val pageNum = idx + 1
    page.pdf?.let { pdf ->
      if (pdf.asset.sha256 in missingMedia) {
        pdfAssets.putIfAbsent(pdf.asset.sha256, pdf.asset)
        val list = pdfPages.getOrPut(pdf.asset.sha256) { mutableListOf() }
        if (list.lastOrNull() != pageNum) list += pageNum
      }
    }
    for (img in page.images) {
      if (img.asset.sha256 in missingMedia) {
        imageAssets.putIfAbsent(img.asset.sha256, img.asset)
        val list = imagePages.getOrPut(img.asset.sha256) { mutableListOf() }
        if (list.lastOrNull() != pageNum) list += pageNum
      }
    }
  }

  val audioRecs = linkedMapOf<String, MutableList<String>>()
  val audioAssets = hashMapOf<String, Asset>()
  recordings.forEachIndexed { recIdx, rec ->
    val label = rec.title.trim().ifEmpty { "#${recIdx + 1}" }
    for (part in rec.parts) {
      if (part.asset.sha256 in missingMedia) {
        audioAssets.putIfAbsent(part.asset.sha256, part.asset)
        val list = audioRecs.getOrPut(part.asset.sha256) { mutableListOf() }
        if (label !in list) list += label
      }
    }
  }

  val seen = hashSetOf<String>()
  val result = mutableListOf<MissingMediaItem>()

  for ((sha, nums) in pdfPages) {
    val asset = pdfAssets.getValue(sha)
    seen += sha
    result += MissingMediaItem(
      sha256 = sha,
      shortSha = sha.take(8),
      kind = MissingMediaKind.PDF,
      mime = asset.mime,
      expectedBytes = asset.bytes,
      pageNumbers = nums.toList(),
    )
  }
  for ((sha, nums) in imagePages) {
    if (!seen.add(sha)) continue
    val asset = imageAssets.getValue(sha)
    result += MissingMediaItem(
      sha256 = sha,
      shortSha = sha.take(8),
      kind = MissingMediaKind.IMAGE,
      mime = asset.mime,
      expectedBytes = asset.bytes,
      pageNumbers = nums.toList(),
    )
  }
  for ((sha, names) in audioRecs) {
    if (!seen.add(sha)) continue
    val asset = audioAssets.getValue(sha)
    result += MissingMediaItem(
      sha256 = sha,
      shortSha = sha.take(8),
      kind = MissingMediaKind.AUDIO,
      mime = asset.mime,
      expectedBytes = asset.bytes,
      recordingNames = names.toList(),
    )
  }
  for (orig in originals) {
    if (orig.sha256 !in missingMedia || !seen.add(orig.sha256)) continue
    result += MissingMediaItem(
      sha256 = orig.sha256,
      shortSha = orig.sha256.take(8),
      kind = MissingMediaKind.ORIGINAL,
      mime = orig.mime,
      expectedBytes = orig.bytes,
    )
  }
  for (sha in missingMedia.sorted()) {
    if (!seen.add(sha)) continue
    result += MissingMediaItem(
      sha256 = sha,
      shortSha = sha.take(8),
      kind = MissingMediaKind.ORIGINAL,
      mime = "application/octet-stream",
      expectedBytes = 0L,
    )
  }
  return result
}
