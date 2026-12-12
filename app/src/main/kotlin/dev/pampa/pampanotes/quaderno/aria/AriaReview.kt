package dev.pampa.pampanotes.quaderno.aria

import dev.pampa.pampanotes.core.quaderno.aria.LightRegion

internal enum class AriaAction { SEARCH, SUMMARY, GRAMMAR, CHAT }
internal enum class AriaIssue { UNAVAILABLE, UNREADABLE, CHANGED, EMPTY, DRAFT, INCOMPLETE_SEARCH, LIMIT }

internal data class AriaSearchResult(val id: String, val title: String)

internal data class AriaPageImage(
  val area: LightRegion,
  val title: String,
  val pageNumber: Int,
  val included: Boolean = true,
)

internal data class AriaReview(
  val action: AriaAction = AriaAction.SEARCH,
  val notes: Int = 0,
  val selectedText: Boolean = false,
  val selectedObjects: Boolean = false,
  val visibleArea: Boolean = false,
  val query: String = "",
  val results: List<AriaSearchResult> = emptyList(),
  val busy: Boolean = false,
  val issue: AriaIssue? = null,
  val characters: Int = 0,
  val excerpt: String = "",
  val truncated: Boolean = false,
  val images: List<AriaPageImage> = emptyList(),
  val omittedImages: Int = 0,
  val unavailableImages: Int = 0,
)
