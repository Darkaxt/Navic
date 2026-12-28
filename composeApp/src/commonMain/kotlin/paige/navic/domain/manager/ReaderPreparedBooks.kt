package paige.navic.domain.manager

import okio.ByteString.Companion.encodeUtf8
import paige.navic.reader.canonicalReaderResourceHref
import paige.navic.ui.navigation.Screen
import paige.navic.reader.ReaderOrientationLandscape
import paige.navic.reader.ReaderOrientationLockedLandscape
import paige.navic.reader.ReaderOrientationLockedPortrait
import paige.navic.reader.ReaderOrientationPortrait
import paige.navic.reader.ReaderOrientationReversePortrait
import paige.navic.reader.ReaderPageCacheLayouts
import paige.navic.reader.ReaderPreparationOrientation
import paige.navic.reader.ReaderPublicationFormat
import paige.navic.reader.ReaderPublicationKind
import paige.navic.reader.ReaderSettings
import paige.navic.reader.normalizeReaderPageBitmapQuality
import paige.navic.reader.normalizeReaderPageCacheLayouts
import paige.navic.reader.readerSettingsForBook
import paige.navic.util.core.synchronized

/**
 * "Prepare pages" (#66, #68): which layouts of a Bindery edition were prepared. One
 * "editionKey|signature|orientation" entry per prepared orientation; [readerPreparationSignature]
 * changes with pagination settings, so the record goes stale with them.
 */
private const val ReaderPreparedSeparator = '|'

/** All books share one stored list: every change reads and writes it under this lock. */
private val ReaderPreparedEntriesLock = Any()

internal fun Screen.Reader.preparedEditionKey(): String =
	readerPreparedEditionKey(bookId, kind, publicationFormat, resourceHref)

internal fun readerPreparedEditionKey(
	bookId: String,
	kind: ReaderPublicationKind,
	format: ReaderPublicationFormat,
	resourceHref: String
): String {
	val resource = canonicalReaderResourceHref(resourceHref) ?: resourceHref.trim()
	return "edition:${listOf(bookId, kind.name, format.name, resource)
		.joinToString("\n") { part -> "${part.length}:$part" }.encodeUtf8().sha256().hex()}"
}

/** The pagination-affecting reader settings; orientation and viewport are recorded separately. */
fun readerPreparationSignature(settings: ReaderSettings): String =
	listOf(
		settings.fontFamily, settings.fontSource, settings.customFontFamily, settings.customFontUrl,
		settings.fontSizePercent, settings.lineHeight, settings.paragraphSpacingPercent,
		settings.marginPercent, settings.fontWeight, settings.letterSpacing, settings.wordSpacing,
		settings.sideMargin, settings.topMargin, settings.bottomMargin, settings.indent,
		settings.headingFontSize, settings.maxColumnCount, settings.columnThreshold,
		settings.flowMode, settings.direction,
		// Pages prepared at another bitmap quality are re-rendered, so they are not prepared.
		normalizeReaderPageBitmapQuality(settings.pageBitmapQuality).persistedValue
	).joinToString(separator = ",").hashCode().toUInt().toString(16)

/**
 * The orientations a book must have prepared to read it without preparation: the one its
 * orientation setting allows, or both when the reader can rotate and "Both layouts" is on.
 * [current] stands for a rotating reader that caches only the current layout.
 */
fun readerPreparationOrientations(
	settings: ReaderSettings,
	current: ReaderPreparationOrientation
): Set<ReaderPreparationOrientation> =
	when (settings.orientation) {
		ReaderOrientationLandscape, ReaderOrientationLockedLandscape -> setOf(ReaderPreparationOrientation.Landscape)
		ReaderOrientationPortrait, ReaderOrientationLockedPortrait, ReaderOrientationReversePortrait ->
			setOf(ReaderPreparationOrientation.Portrait)
		else -> if (normalizeReaderPageCacheLayouts(settings.pageCacheLayouts) == ReaderPageCacheLayouts.Both) {
			ReaderPreparationOrientation.entries.toSet()
		} else {
			setOf(current)
		}
	}

fun PreferenceManager.readerPreparedOrientations(
	bookId: String,
	settings: ReaderSettings
): Set<ReaderPreparationOrientation> {
	val signature = readerPreparationSignature(settings)
	return readerPreparedEntries()
		.filter { entry -> entry.bookId == bookId && entry.signature == signature }
		.mapTo(mutableSetOf()) { entry -> entry.orientation }
}

/** Whether a single matching record covers every required orientation. The picker also checks disk. */
fun PreferenceManager.isReaderBookPrepared(
	bookId: String,
	settings: ReaderSettings,
	current: ReaderPreparationOrientation,
	legacyBookId: String? = null
): Boolean {
	val required = readerPreparationOrientations(settings, current)
	return listOfNotNull(bookId, legacyBookId).any { key ->
		key.isNotBlank() && readerPreparedOrientations(key, settings).containsAll(required)
	}
}

/** Records [orientation] as prepared for [settings]; entries for other settings are dropped. */
fun PreferenceManager.markReaderBookPrepared(
	bookId: String,
	settings: ReaderSettings,
	orientation: ReaderPreparationOrientation
) {
	if (bookId.isBlank() || ReaderPreparedSeparator in bookId) return
	val signature = readerPreparationSignature(settings)
	changeReaderPreparedEntries { entries ->
		entries.filterNot { entry ->
			entry.bookId == bookId && (entry.signature != signature || entry.orientation == orientation)
		} + ReaderPreparedEntry(bookId, signature, orientation)
	}
}

/**
 * The server replaced this edition's file, so none of its layouts is prepared any more. A record from
 * before editions had their own names it by [bookId] alone and could stand for this file: it goes too.
 */
internal fun PreferenceManager.forgetReaderPreparedEdition(editionKey: String, bookId: String) {
	changeReaderPreparedEntries { entries ->
		entries.filterNot { entry -> entry.bookId == editionKey || entry.bookId == bookId }
	}
}

private fun PreferenceManager.changeReaderPreparedEntries(
	change: (List<ReaderPreparedEntry>) -> List<ReaderPreparedEntry>
) = synchronized(ReaderPreparedEntriesLock) {
	val entries = readerPreparedEntries()
	val changed = change(entries)
	if (changed != entries) readerPreparedBookIds = changed.joinToString(separator = "\n") { entry ->
		listOf(entry.bookId, entry.signature, entry.orientation.persistedValue)
			.joinToString(separator = ReaderPreparedSeparator.toString())
	}
}

/**
 * The reader finished preparing [bookId] in [orientation] under its current settings: records it
 * and returns an orientation still missing (#68 "Both layouts"), or null when the book is prepared.
 */
fun PreferenceManager.recordReaderBookPrepared(
	bookId: String,
	orientation: ReaderPreparationOrientation,
	editionKey: String = bookId
): ReaderPreparationOrientation? {
	val settings = readerSettingsForBook(bookId)
	markReaderBookPrepared(editionKey, settings, orientation)
	return (readerPreparationOrientations(settings, orientation) - readerPreparedOrientations(editionKey, settings))
		.firstOrNull()
}

private data class ReaderPreparedEntry(
	val bookId: String,
	val signature: String,
	val orientation: ReaderPreparationOrientation
)

/** v1.5.0 stored bare book ids; those entries carry no layout and are ignored. */
private fun PreferenceManager.readerPreparedEntries(): List<ReaderPreparedEntry> =
	readerPreparedBookIds.lineSequence()
		.mapNotNull { line ->
			val parts = line.trim().split(ReaderPreparedSeparator)
			if (parts.size != 3 || parts[0].isBlank() || parts[1].isBlank()) return@mapNotNull null
			val orientation = ReaderPreparationOrientation.fromPersisted(parts[2]) ?: return@mapNotNull null
			ReaderPreparedEntry(parts[0], parts[1], orientation)
		}
		.toList()
