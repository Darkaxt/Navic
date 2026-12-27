package paige.navic.reader

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

const val DefaultReaderHighlightColor = "#f4d35e"

private val ReaderAnnotationJson = Json {
	ignoreUnknownKeys = true
	encodeDefaults = false
}

@Serializable
data class ReaderAnnotation(
	val id: String,
	val bookId: String,
	val bookTitle: String,
	val cfi: String,
	val text: String,
	val href: String? = null,
	val color: String = DefaultReaderHighlightColor,
	val note: String? = null,
	val sectionTitle: String? = null,
	/** Edition the mark was made in; null for marks saved before editions were recorded. */
	val edition: String? = null
) {
	val displayTitle: String
		get() = sectionTitle ?: text

	fun toLocator(): ReaderLocator =
		ReaderLocator(
			href = href?.trim()?.takeIf { it.isNotEmpty() },
			cfi = cfi.trim().takeIf { it.isNotEmpty() }
		)
}

data class ReaderAnnotationState(
	val annotations: List<ReaderAnnotation> = emptyList()
) {
	fun annotationsForEdition(bookId: String, edition: String?): List<ReaderAnnotation> =
		annotations.filter { it.bookId == bookId && readerMarkBelongsToEdition(it.edition, edition) }

	fun removeAnnotation(id: String): ReaderAnnotationState =
		copy(annotations = annotations.filterNot { it.id == id })

	/** Replaces the mark at the same place in the same edition; marks of other editions stay. */
	private fun withAnnotation(annotation: ReaderAnnotation): ReaderAnnotationState = copy(
		annotations = annotations.filterNot { it.isAtSamePlaceAs(annotation) } + annotation
	)

	/** An old mark without an edition may come from any of them, so a new mark never replaces it. */
	private fun ReaderAnnotation.isAtSamePlaceAs(other: ReaderAnnotation): Boolean =
		bookId == other.bookId && cfi == other.cfi && edition == other.edition

	fun addSelectionHighlight(
		bookId: String,
		bookTitle: String,
		selection: ReaderBridgeEvent.SelectionChanged?,
		sectionTitle: String?,
		color: String = DefaultReaderHighlightColor,
		edition: String? = null
	): ReaderAnnotationState =
		addSelectionHighlight(
			bookId = bookId,
			bookTitle = bookTitle,
			selectionText = selection?.text,
			selectionCfi = selection?.cfi,
			selectionHref = selection?.href,
			sectionTitle = sectionTitle,
			color = color,
			edition = edition
		)

	fun addSelectionHighlight(
		bookId: String,
		bookTitle: String,
		selectionText: String?,
		selectionCfi: String?,
		selectionHref: String?,
		sectionTitle: String?,
		color: String = DefaultReaderHighlightColor,
		edition: String? = null
	): ReaderAnnotationState {
		val cfi = selectionCfi?.trim()?.takeIf { it.isNotEmpty() } ?: return this
		val text = selectionText?.trim()?.takeIf { it.isNotEmpty() } ?: return this
		val annotation = ReaderAnnotation(
			id = readerMarkId(bookId, edition, cfi),
			bookId = bookId,
			bookTitle = bookTitle,
			cfi = cfi,
			text = text,
			href = selectionHref?.trim()?.takeIf { it.isNotEmpty() },
			color = color,
			sectionTitle = sectionTitle?.trim()?.takeIf { it.isNotEmpty() },
			edition = edition
		)
		// Highlighting a passage again must not drop the note written on it.
		val note = annotations.firstOrNull { it.isAtSamePlaceAs(annotation) }?.note
		return withAnnotation(annotation.copy(note = note))
	}

	fun addSelectionNote(
		draft: ReaderSelectionNoteDraft,
		note: String,
		color: String = DefaultReaderHighlightColor,
		edition: String? = null
	): ReaderAnnotationState {
		val normalizedNote = note.trim().takeIf { it.isNotEmpty() } ?: return this
		val annotation = ReaderAnnotation(
			id = readerMarkId(draft.bookId, edition, draft.cfi),
			bookId = draft.bookId,
			bookTitle = draft.bookTitle,
			cfi = draft.cfi,
			text = draft.text,
			href = draft.href,
			color = color,
			note = normalizedNote,
			sectionTitle = draft.sectionTitle,
			edition = edition
		)
		return withAnnotation(annotation)
	}
}

fun encodeReaderAnnotations(annotations: List<ReaderAnnotation>): String =
	ReaderAnnotationJson.encodeToString(annotations)

fun decodeReaderAnnotations(json: String): List<ReaderAnnotation> =
	runCatching {
		ReaderAnnotationJson.decodeFromString<List<ReaderAnnotation>>(json)
			.filter { it.id.isNotBlank() && it.bookId.isNotBlank() && it.cfi.isNotBlank() }
	}.getOrDefault(emptyList())
