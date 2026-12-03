package paige.navic.ui.screens.bindery

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import paige.navic.domain.repositories.BinderyReadingProgress
import paige.navic.domain.repositories.BinderyReadingProgressKind
import paige.navic.reader.ReaderPublicationFormat
import paige.navic.reader.canonicalReaderResourceHref

/** The open sheet's remembered languages and media type for one book; null means "no choice yet". */
@Serializable
data class BinderyBookLanguageChoice(
	val ebook: String? = null,
	val audio: String? = null,
	/** Read and listen (true) or read only (false). */
	val audiobook: Boolean? = null
)

/** "Continue from 42% (Other edition)": the fraction of another edition of the same book. */
data class BinderyProgressImportSuggestion(
	val fraction: Double,
	val sourceTitle: String,
	/** The selected edition has no progress of its own, so importing is the default. */
	val selectedByDefault: Boolean,
	/** Where the selected edition itself was left, when it has been opened before. */
	val ownFraction: Double? = null
)

private val BinderyLanguageChoiceJson = Json { ignoreUnknownKeys = true }

/** Ebook rows the reader can open, one per edition, in every language. */
fun binderyReadableEbookEditions(rows: List<BinderyBookVersionRow>): List<BinderyBookVersionRow> =
	rows.filter { row ->
		row.kind == BinderyBookVersionKind.Ebook &&
			row.readerSupported &&
			canonicalReaderResourceHref(row.id) != null
	}

fun binderyEditionLanguages(editions: List<BinderyBookVersionRow>): List<String> =
	editions.mapNotNull(BinderyBookVersionRow::language).distinct().sorted()

fun binderyMatchLanguages(matches: List<BinderyWhispersyncMatch>): List<String> =
	matches.mapNotNull(BinderyWhispersyncMatch::oppositeLanguage).distinct().sorted()

/** Matches of one audiobook language; an unknown or absent language keeps every match. */
fun binderyMatchesForLanguage(
	matches: List<BinderyWhispersyncMatch>,
	language: String?
): List<BinderyWhispersyncMatch> =
	if (language == null || language !in binderyMatchLanguages(matches)) {
		matches
	} else {
		matches.filter { match -> match.oppositeLanguage == language }
	}

/** The edition to open in [language]: the current one when it already matches, else the most recently read. */
fun binderyEditionForLanguage(
	editions: List<BinderyBookVersionRow>,
	language: String,
	current: BinderyBookVersionRow,
	progresses: List<BinderyReadingProgress>
): BinderyBookVersionRow {
	if (current.language == language) return current
	val candidates = editions.filter { row -> row.language == language }
	if (candidates.isEmpty()) return current
	return candidates.maxByOrNull { row ->
		progresses.progressFor(row)?.updatedAtValue() ?: Long.MIN_VALUE
	}?.takeIf { row -> progresses.progressFor(row) != null }
		?: candidates.firstOrNull { row -> row.format == ReaderPublicationFormat.Epub }
		?: candidates.first()
}

/**
 * Suggests carrying the reading position over from another edition (or language) of the same book when
 * that edition was read more recently. Positions map by whole-book fraction: editions differ in pages.
 */
fun binderyProgressImportSuggestion(
	selected: BinderyBookVersionRow,
	editions: List<BinderyBookVersionRow>,
	progresses: List<BinderyReadingProgress>
): BinderyProgressImportSuggestion? {
	val own = progresses.progressFor(selected)
	val other = editions
		.filter { row -> canonicalReaderResourceHref(row.id) != canonicalReaderResourceHref(selected.id) }
		.mapNotNull { row -> progresses.progressFor(row)?.let { progress -> row to progress } }
		.filter { (_, progress) -> progress.validFraction() != null }
		.maxByOrNull { (_, progress) -> progress.updatedAtValue() }
		?: return null
	val (sourceRow, sourceProgress) = other
	val fraction = sourceProgress.validFraction() ?: return null
	if (own != null) {
		if (sourceProgress.updatedAtValue() <= own.updatedAtValue()) return null
		val ownFraction = own.validFraction() ?: 0.0
		if (kotlin.math.abs(ownFraction - fraction) < 0.01) return null
	}
	return BinderyProgressImportSuggestion(
		fraction = fraction,
		sourceTitle = listOfNotNull(
			sourceRow.title.trim().takeIf { it.isNotEmpty() },
			sourceRow.language?.takeIf { it != selected.language }?.let(::binderyLanguageDisplayName)
		).joinToString(" · "),
		selectedByDefault = own == null,
		ownFraction = own?.validFraction()
	)
}

/** Whole-book fraction where [row] was left, if it has been read. */
fun binderyEditionProgressFraction(
	row: BinderyBookVersionRow,
	progresses: List<BinderyReadingProgress>
): Double? = progresses.progressFor(row)?.validFraction()

fun binderyBookLanguageChoice(json: String, bookId: String): BinderyBookLanguageChoice =
	decodeBinderyBookLanguageChoices(json)[bookId.trim()] ?: BinderyBookLanguageChoice()

fun binderyBookLanguageChoicesJsonWithUpdate(
	json: String,
	bookId: String,
	choice: BinderyBookLanguageChoice
): String {
	val key = bookId.trim().takeIf { it.isNotEmpty() } ?: return json
	val updated = decodeBinderyBookLanguageChoices(json).toMutableMap()
	if (choice == BinderyBookLanguageChoice()) updated.remove(key) else updated[key] = choice
	return BinderyLanguageChoiceJson.encodeToString(updated)
}

fun binderyLanguageDisplayName(language: String): String =
	when (language) {
		"eng" -> "English"
		"spa" -> "Español"
		"fra" -> "Français"
		"deu" -> "Deutsch"
		"ita" -> "Italiano"
		"por" -> "Português"
		"jpn" -> "日本語"
		"kor" -> "한국어"
		"zho" -> "中文"
		else -> language.uppercase()
	}

private fun decodeBinderyBookLanguageChoices(json: String): Map<String, BinderyBookLanguageChoice> =
	json.trim().takeIf { it.isNotEmpty() }?.let { raw ->
		runCatching {
			BinderyLanguageChoiceJson.decodeFromString<Map<String, BinderyBookLanguageChoice>>(raw)
		}.getOrNull()
	}.orEmpty()

private fun List<BinderyReadingProgress>.progressFor(row: BinderyBookVersionRow): BinderyReadingProgress? {
	val href = canonicalReaderResourceHref(row.id) ?: return null
	return filter { progress ->
		progress.kind == BinderyReadingProgressKind.Ebook && progress.readerResourceHref() == href
	}.maxByOrNull { progress -> progress.updatedAtValue() }
}

private fun BinderyReadingProgress.updatedAtValue(): Long = updatedAt?.trim()?.toLongOrNull() ?: 0L

private fun BinderyReadingProgress.validFraction(): Double? =
	progressFraction?.takeIf { it.isFinite() && it > 0.0 }?.coerceAtMost(1.0)

/** Languages offered by the Bindery language filter, in display order. */
val BinderySelectableLanguages = listOf("eng", "spa", "fra", "deu", "ita", "por", "jpn", "kor", "zho")

/** The flag shown beside a language; an unknown language gets a neutral white flag. */
fun binderyLanguageFlag(language: String): String =
	when (language) {
		"eng" -> "\uD83C\uDDEC\uD83C\uDDE7"
		"spa" -> "\uD83C\uDDEA\uD83C\uDDF8"
		"fra" -> "\uD83C\uDDEB\uD83C\uDDF7"
		"deu" -> "\uD83C\uDDE9\uD83C\uDDEA"
		"ita" -> "\uD83C\uDDEE\uD83C\uDDF9"
		"por" -> "\uD83C\uDDF5\uD83C\uDDF9"
		"jpn" -> "\uD83C\uDDEF\uD83C\uDDF5"
		"kor" -> "\uD83C\uDDF0\uD83C\uDDF7"
		"zho" -> "\uD83C\uDDE8\uD83C\uDDF3"
		else -> "\uD83C\uDFF3\uFE0F"
	}

/** "🇪🇸 Español": a language chip or row label. */
fun binderyLanguageFlagLabel(language: String): String =
	"${binderyLanguageFlag(language)} ${binderyLanguageDisplayName(language)}"

/** The filter's languages as Bindery codes; empty means every language. */
fun binderyLanguageFilterCodes(filter: String): Set<String> =
	normalizedBinderyAvailabilityLanguageFilter(filter).orEmpty()

/** The filter with [language] switched on or off; switching the last one off means every language. */
fun binderyLanguageFilterToggled(filter: String, language: String): String {
	val current = binderyLanguageFilterCodes(filter)
	val next = if (language in current) current - language else current + language
	return BinderySelectableLanguages.filter { it in next }
		.plus(next.filterNot { it in BinderySelectableLanguages }.sorted())
		.joinToString(",")
		.ifEmpty { "all" }
}

/**
 * "Minotauro · EPUB": publisher (or the file's edition note) and format, never the whole file name.
 * Rows built without an [BinderyBookVersionRow.editionName] fall back to their title.
 */
fun binderyEditionLabel(row: BinderyBookVersionRow): String {
	val format = row.format.name.uppercase()
	val name = (row.editionName ?: row.title).trim()
	return if (name.isEmpty() || name.equals(format, ignoreCase = true)) format else "$name · $format"
}

/** [binderyEditionLabel] for each row; labels that would repeat add the page count, else a number. */
fun binderyEditionLabels(rows: List<BinderyBookVersionRow>): List<String> {
	val labels = rows.map(::binderyEditionLabel)
	val counts = labels.groupingBy { it }.eachCount()
	val seen = mutableMapOf<String, Int>()
	return rows.mapIndexed { index, row ->
		val label = labels[index]
		if ((counts[label] ?: 0) < 2) return@mapIndexed label
		val pagesShared = rows.indices.any { other ->
			other != index && labels[other] == label && rows[other].pageCount == row.pageCount
		}
		if (row.pageCount != null && !pagesShared) return@mapIndexed "$label · ${row.pageCount} p"
		val ordinal = (seen[label] ?: 0) + 1
		seen[label] = ordinal
		"$label #$ordinal"
	}
}

/**
 * The editions worth offering at launch. Bindery keeps every crawled file, but the launcher shows the
 * best candidates per language: files identified by a publisher or an edition note, one per edition,
 * and a PDF only when no EPUB of the same publisher exists. Anonymous files appear only when a language
 * has nothing identified (EPUBs first). Rows in [keepIds] and editions already read always stay.
 */
fun binderyLaunchEditions(
	editions: List<BinderyBookVersionRow>,
	keepIds: Set<String>,
	progresses: List<BinderyReadingProgress>
): List<BinderyBookVersionRow> {
	fun kept(row: BinderyBookVersionRow) = row.id in keepIds || progresses.progressFor(row) != null
	val chosen = editions.groupBy { row -> row.language }.values.flatMap { group ->
		val identified = group.filter { row -> row.editionIdentified }
		val epubNames = identified
			.filter { row -> row.format == ReaderPublicationFormat.Epub }
			.mapNotNull { row -> row.editionName?.publisherKey() }
			.toSet()
		val best = identified
			.filterNot { row ->
				row.format != ReaderPublicationFormat.Epub && row.editionName?.publisherKey() in epubNames
			}
			.distinctBy { row -> binderyEditionLabel(row).lowercase() }
		best.ifEmpty {
			group.filter { row -> row.format == ReaderPublicationFormat.Epub }.ifEmpty { group }
		}
	}.map { row -> row.id }.toSet()
	return editions.filter { row -> row.id in chosen || kept(row) }
}

/** "Houghton" and "Houghton Mifflin Harcourt" are one publisher: compare by the first word. */
private fun String.publisherKey(): String =
	trim().substringBefore(' ').lowercase()

/** Editions in [language], the most recently read first, then EPUBs. */
fun binderyEditionsInLanguage(
	editions: List<BinderyBookVersionRow>,
	language: String?,
	progresses: List<BinderyReadingProgress>
): List<BinderyBookVersionRow> =
	editions
		.filter { row -> row.language == language }
		.sortedWith(
			compareByDescending<BinderyBookVersionRow> { row ->
				progresses.progressFor(row)?.updatedAtValue() ?: Long.MIN_VALUE
			}.thenBy { row -> if (row.format == ReaderPublicationFormat.Epub) 0 else 1 }
		)
