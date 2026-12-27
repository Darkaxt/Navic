package paige.navic.domain.repositories

import paige.navic.reader.*

internal fun BinderyWordSyncDiscovery.requiredWordSyncIndexHref(): String {
	require(status?.trim()?.lowercase() in setOf("ready", "partial")) {
		"Bindery WordSync discovery is not ready."
	}
	require(schema == WordSyncIndexSchema) { "Bindery WordSync discovery schema is unsupported." }
	require(format == "chapter-sharded-json") { "Bindery WordSync discovery format is unsupported." }
	require(compression == "http") { "Bindery WordSync discovery compression is unsupported." }
	require(timeScale == WordSyncTimeScale) { "Bindery WordSync discovery time scale is unsupported." }
	coverage?.let { require(it in 0.0..1.0) { "Bindery WordSync discovery coverage is invalid." } }
	return opdsIndexHref?.takeIf { it.isNotBlank() }
		?: indexHref?.takeIf { it.isNotBlank() }
		?: throw IllegalArgumentException("Bindery WordSync index route is required.")
}

internal fun BinderyWordSyncDiscovery.validateWordSyncIndex(index: WordSyncIndex) {
	shardCount?.let { require(it == index.chapters.size) { "Bindery WordSync shard count mismatch." } }
	val chapterAudioWords = index.chapters.sumOf { it.audioWordCount }
	val unplacedAudioWords = index.unplaced?.audioWordCount ?: 0
	audioWordCount?.let {
		require(it == chapterAudioWords + unplacedAudioWords) {
			"Bindery WordSync audio word count mismatch."
		}
	}
	matchedAudioWordCount?.let {
		require(it == index.chapters.sumOf(WordSyncChapterSummary::matchedAudioWordCount)) {
			"Bindery WordSync matched word count mismatch."
		}
	}
	reviewAudioWordCount?.let {
		require(it == index.chapters.sumOf(WordSyncChapterSummary::reviewAudioWordCount)) {
			"Bindery WordSync review word count mismatch."
		}
	}
	unmatchedAudioWordCount?.let {
		require(
			it == index.chapters.sumOf(WordSyncChapterSummary::unmatchedAudioWordCount) + unplacedAudioWords
		) { "Bindery WordSync unmatched audio word count mismatch." }
	}
	unmatchedEbookWordCount?.let {
		require(it == index.chapters.sumOf(WordSyncChapterSummary::unmatchedEbookWordCount)) {
			"Bindery WordSync unmatched ebook word count mismatch."
		}
	}
}
