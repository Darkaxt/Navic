package paige.navic.reader

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import okio.ByteString.Companion.encodeUtf8
import kotlin.math.abs
import kotlin.math.roundToLong

private val WhispersyncJson = Json {
	ignoreUnknownKeys = true
	isLenient = true
}

private const val WhispersyncBoundarySnapToleranceMs = 50L
private const val WhispersyncCacheCueMetadataVersionKey = "_navicCueMetadataVersion"
private const val WhispersyncCacheCueMetadataVersion = 1
private const val WhispersyncCacheRevisionDigestKey = "_navicRevisionDigest"
private const val WhispersyncCacheSourceOrdinalKey = "_navicSourceOrdinal"
private const val WhispersyncBinderyExtractor = "bindery-epub-text"
private const val WhispersyncBinderyExtractorVersion = "1"
private const val WhispersyncBinderyNormalization = "raw-extracted-text-offsets"
private const val WhispersyncBinderyUnit = "utf8-byte"
private const val WhispersyncBinderyScope = "spine"
private val WhispersyncCanonicalSha256 = Regex("sha256:[0-9a-f]{64}")

@Serializable
data class WhispersyncCoordinateBasis(
	val extractor: String,
	val extractorVersion: String,
	val normalization: String,
	val unit: String,
	val scope: String,
	val spines: List<WhispersyncSpineCoordinateProof>
) {
	init {
		require(extractor == WhispersyncBinderyExtractor)
		require(extractorVersion == WhispersyncBinderyExtractorVersion)
		require(normalization == WhispersyncBinderyNormalization)
		require(unit == WhispersyncBinderyUnit)
		require(scope == WhispersyncBinderyScope)
		require(spines.isNotEmpty())
		require(spines.map(WhispersyncSpineCoordinateProof::spineIndex).distinct().size == spines.size)
		require(spines.map(WhispersyncSpineCoordinateProof::href).distinct().size == spines.size)
	}
}

@Serializable
data class WhispersyncSpineCoordinateProof(
	val href: String,
	val spineIndex: Int,
	val sourceHash: String,
	val extractedTextHash: String,
	val byteLength: Int,
	val tokenCount: Int
) {
	init {
		require(href.isNotBlank() && href == href.trim())
		require(spineIndex >= 0)
		require(sourceHash.matches(WhispersyncCanonicalSha256))
		require(extractedTextHash.matches(WhispersyncCanonicalSha256))
		require(byteLength >= 0)
		require(tokenCount >= 0)
	}

	internal val provenanceId: String
		get() = "wordsync-v1-spine-$spineIndex"

	internal fun toRawTextProvenanceDescriptor() = ReaderRawTextProvenanceDescriptor(
		id = provenanceId,
		href = href,
		spineIndex = spineIndex,
		sourceHash = sourceHash,
		extractedTextHash = extractedTextHash,
		byteLength = byteLength,
		tokenCount = tokenCount
	)
}

@Serializable
data class WhispersyncSidecar(
	val artifactId: String? = null,
	val ebookBookFileId: String? = null,
	val audiobookBookFileId: String? = null,
	val score: Double? = null,
	val coverage: Double? = null,
	val audioCoverage: Double? = null,
	val ebookCoverage: Double? = null,
	val ebookManifestHref: String? = null,
	val audiobookManifestHref: String? = null,
	val documentTextLength: Int? = null,
	val coordinateBasis: WhispersyncCoordinateBasis? = null,
	val timeline: WhispersyncTimeline = WhispersyncTimeline(),
	val droppedSegmentCount: Int = 0,
	val droppedSegmentReasons: List<String> = emptyList(),
	@Transient val revisionDigest: String = ""
) {
	// Immutable sidecar: scanning every timeline segment on each provenance event was a main-thread hotspot.
	internal val referencedRawTextProvenanceDescriptorList: List<ReaderRawTextProvenanceDescriptor> by lazy {
		computeReferencedRawTextProvenanceDescriptors()
	}
}

@Serializable
data class WhispersyncTimeline(
	val segments: List<WhispersyncSegment> = emptyList(),
	@Transient val coordinateBasis: WhispersyncCoordinateBasis? = null
) {
	fun activeSegment(
		audioResource: String,
		positionMs: Long,
		audioTrackIndex: Int? = null
	): WhispersyncSegment? {
		val normalizedAudioCandidates = audioResource.normalizedWhispersyncResourceCandidates()
		val position = positionMs.coerceAtLeast(0L)
		val matchingSegments = segments.filter { segment ->
			segment.matchesAudioResourceOrTrack(
				normalizedAudioCandidates = normalizedAudioCandidates,
				audioTrackIndex = audioTrackIndex
			)
		}
		return matchingSegments.firstOrNull { segment ->
			position >= segment.startMs &&
				position < segment.endMs
		}
			?: matchingSegments.nearestBoundarySnap(position)
	}

	/** The segment of the same audio that ended most recently at or before [positionMs]. */
	fun precedingSegment(
		audioResource: String,
		positionMs: Long,
		audioTrackIndex: Int? = null
	): WhispersyncSegment? {
		val normalizedAudioCandidates = audioResource.normalizedWhispersyncResourceCandidates()
		return segments
			.filter { segment ->
				segment.endMs <= positionMs &&
					segment.matchesAudioResourceOrTrack(
						normalizedAudioCandidates = normalizedAudioCandidates,
						audioTrackIndex = audioTrackIndex
					)
			}
			.maxByOrNull { segment -> segment.endMs }
	}

	fun seekTargetForVisibleTextRange(
		textHref: String,
		visibleStart: Int,
		visibleEnd: Int,
		rawProvenanceId: String? = null,
		rawSpineIndex: Int? = null,
		rawByteStart: Int? = null,
		rawByteEnd: Int? = null
	): WhispersyncAudioSeekTarget? {
		val normalizedText = normalizedMediaOverlayResource(textHref)
		val canonical = segments.any { segment -> segment.rawProvenanceId != null }
		val start: Int
		val end: Int
		val requiredProvenanceId: String?
		val requiredSpineIndex: Int?
		if (canonical) {
			requiredProvenanceId = rawProvenanceId
				?.takeIf { it.isNotBlank() && it == it.trim() }
				?: return null
			requiredSpineIndex = rawSpineIndex?.takeIf { it >= 0 } ?: return null
			start = rawByteStart?.takeIf { it >= 0 } ?: return null
			end = rawByteEnd?.takeIf { it > start } ?: return null
		} else {
			requiredProvenanceId = null
			requiredSpineIndex = null
			start = minOf(visibleStart, visibleEnd).coerceAtLeast(0)
			end = maxOf(visibleStart, visibleEnd).coerceAtLeast(start)
		}
		val visibleCenter = (start + end) / 2.0
		return segments
			.asSequence()
			.filter { segment ->
				normalizedMediaOverlayResource(segment.textHref) == normalizedText &&
					(!canonical || (
						segment.rawProvenanceId == requiredProvenanceId &&
						segment.spineIndex == requiredSpineIndex
					))
			}
			.mapNotNull { segment ->
				segment.overlapScore(start, end, visibleCenter)
					?.let { score -> segment to score }
			}
			.sortedWith(
				compareByDescending<Pair<WhispersyncSegment, WhispersyncRangeScore>> { (_, score) -> score.containsVisibleStart }
					.thenBy { (_, score) -> score.anchorDistance }
					.thenBy { (_, score) -> score.centerDistance }
					.thenByDescending { (_, score) -> score.overlap }
			)
			.firstOrNull()
			?.first
			?.let { segment ->
				WhispersyncAudioSeekTarget(
					audioResource = segment.audioResource,
					positionMs = segment.startMs,
					segment = segment
				)
			}
	}

	fun seekTargetForTextPoint(
		textHref: String,
		textOffset: Int,
		rawProvenanceId: String? = null,
		rawByteOffset: Int? = null
	): WhispersyncAudioSeekTarget? {
		val normalizedText = normalizedMediaOverlayResource(textHref)
		val canonical = segments.any { segment -> segment.rawProvenanceId != null }
		val requiredProvenanceId = if (canonical) {
			rawProvenanceId
				?.takeIf { it.isNotBlank() && it == it.trim() }
				?: return null
		} else {
			null
		}
		val point = if (canonical) {
			rawByteOffset?.takeIf { it >= 0 } ?: return null
		} else {
			textOffset.coerceAtLeast(0)
		}
		return segments
			.firstOrNull { segment ->
				normalizedMediaOverlayResource(segment.textHref) == normalizedText &&
					(!canonical || segment.rawProvenanceId == requiredProvenanceId) &&
					segment.containsTextPoint(point)
			}
			?.let { segment ->
				WhispersyncAudioSeekTarget(
					audioResource = segment.audioResource,
					positionMs = segment.startMs,
					segment = segment
				)
			}
	}

	fun nextSegmentAfter(segment: WhispersyncSegment): WhispersyncSegment? {
		val normalizedText = normalizedMediaOverlayResource(segment.textHref)
		val normalizedAudio = normalizedMediaOverlayResource(segment.audioResource)
		return segments
			.asSequence()
			.filter { candidate ->
				candidate !== segment &&
					candidate.startMs >= segment.endMs &&
					normalizedMediaOverlayResource(candidate.textHref) == normalizedText &&
					normalizedMediaOverlayResource(candidate.audioResource) == normalizedAudio &&
					(segment.audioTrackIndex == null || candidate.audioTrackIndex == segment.audioTrackIndex)
			}
			.minWithOrNull(
				compareBy<WhispersyncSegment> { candidate -> candidate.startMs }
					.thenBy { candidate -> candidate.textStart ?: Int.MAX_VALUE }
			)
	}
}

fun WhispersyncTimeline.cueMapProjectionForVisibleTextRange(
	textHref: String,
	visibleStart: Int,
	visibleEnd: Int
): List<WhispersyncSegment> {
	val normalizedTextHref = normalizedMediaOverlayResource(textHref)
	val start = minOf(visibleStart, visibleEnd).coerceAtLeast(0)
	val end = maxOf(visibleStart, visibleEnd).coerceAtLeast(start)
	return segments.filter { segment ->
		val cueStart = segment.textStart
		val cueEnd = segment.textEnd
		cueStart != null && cueEnd != null && cueEnd > cueStart &&
			normalizedMediaOverlayResource(segment.textHref) == normalizedTextHref &&
			cueEnd > start && cueStart < end
	}
}

@Serializable
data class WhispersyncSegment(
	val id: String? = null,
	val audioResourceId: String? = null,
	val audioTrackIndex: Int? = null,
	val audioResource: String,
	val startMs: Long,
	val endMs: Long,
	val textHref: String,
	val spineIndex: Int? = null,
	val fragmentId: String? = null,
	val rangeCfi: String? = null,
	val textStart: Int? = null,
	val textEnd: Int? = null,
	val spokenText: String? = null,
	val ebookText: String? = null,
	val label: String? = null,
	@Transient val sourceOrdinal: Int = -1,
	@Transient val rawProvenanceId: String? = null
) {
	fun toReaderOverlayFragment(
		textProgressEnd: Int? = null,
		textProgressFraction: Double? = null,
		playbackSpeed: Float? = null,
		nextSegment: WhispersyncSegment? = null
	): ReaderOverlayFragment = if (rawProvenanceId != null) {
		ReaderOverlayFragment(
			resourceHref = audioResource,
			coordinateMode = ReaderOverlayCoordinateMode.WordSyncV1ExtractedUtf8,
			wordBoundarySequence = sourceOrdinal.takeIf { it >= 0 }?.toLong(),
			textHref = textHref,
			clipBeginSeconds = startMs / 1000.0,
			clipEndSeconds = endMs / 1000.0,
			spokenText = spokenText,
			playbackSpeed = playbackSpeed,
			label = label,
			rawProvenanceId = rawProvenanceId,
			rawSpineIndex = spineIndex,
			rawByteStart = textStart,
			rawByteEnd = textEnd,
			rawProgressFraction = textProgressFraction
		)
	} else {
		ReaderOverlayFragment(
			resourceHref = audioResource,
			fragmentId = fragmentId,
			textHref = textHref,
			clipBeginSeconds = startMs / 1000.0,
			clipEndSeconds = endMs / 1000.0,
			textStart = textStart,
			textEnd = textEnd,
			textProgressEnd = textProgressEnd,
			textProgressFraction = textProgressFraction,
			spokenText = spokenText,
			ebookText = ebookText,
			nextTextHref = nextSegment?.textHref,
			nextTextStart = nextSegment?.textStart,
			nextTextEnd = nextSegment?.textEnd,
			nextEbookText = nextSegment?.ebookText,
			playbackSpeed = playbackSpeed,
			label = label
		)
	}
}

@Serializable
data class WhispersyncAudioSeekTarget(
	val audioResource: String,
	val positionMs: Long,
	val segment: WhispersyncSegment,
	val audioTrackIndex: Int? = null
)

fun encodeWhispersyncSidecar(sidecar: WhispersyncSidecar): String {
	val serialized = WhispersyncJson.encodeToJsonElement(
		WhispersyncSidecar.serializer(),
		sidecar
	).jsonObject
	val serializedTimeline = serialized["timeline"] as? JsonObject ?: JsonObject(emptyMap())
	val serializedSegments = serializedTimeline["segments"] as? JsonArray ?: JsonArray(emptyList())
	val cachedSegments = buildJsonArray {
		sidecar.timeline.segments.forEachIndexed { index, segment ->
			val serializedSegment = serializedSegments.getOrNull(index) as? JsonObject
				?: JsonObject(emptyMap())
			add(
				JsonObject(
					serializedSegment + (
						WhispersyncCacheSourceOrdinalKey to JsonPrimitive(segment.sourceOrdinal)
					)
				)
			)
		}
	}
	val cachedTimeline = JsonObject(serializedTimeline + ("segments" to cachedSegments))
	val cached = buildJsonObject {
		serialized.forEach { (key, value) -> put(key, value) }
		put("timeline", cachedTimeline)
		put(WhispersyncCacheCueMetadataVersionKey, JsonPrimitive(WhispersyncCacheCueMetadataVersion))
		put(WhispersyncCacheRevisionDigestKey, JsonPrimitive(sidecar.revisionDigest))
	}
	return WhispersyncJson.encodeToString(JsonObject.serializer(), cached)
}

fun decodeCachedWhispersyncSidecar(json: String): WhispersyncSidecar {
	val root = WhispersyncJson.parseToJsonElement(json).jsonObject
	val cachedSegments = (root.segmentArray() ?: root.objectValue("timeline")?.segmentArray()).orEmpty()
	val cachedSourceOrdinals = cachedSegments.mapNotNull { element ->
		(element as? JsonObject)?.intValue(WhispersyncCacheSourceOrdinalKey)?.takeIf { it >= 0 }
	}
	val hasRecognizedMetadata =
		root.intValue(WhispersyncCacheCueMetadataVersionKey) == WhispersyncCacheCueMetadataVersion &&
		root.stringValue(WhispersyncCacheRevisionDigestKey)?.matches(Regex("[0-9a-f]{12}")) == true &&
		cachedSourceOrdinals.size == cachedSegments.size &&
		cachedSourceOrdinals.distinct().size == cachedSourceOrdinals.size
	require(hasRecognizedMetadata) {
		"Cached Whispersync sidecar lacks stable cue metadata"
	}
	return decodeWhispersyncSidecar(json)
}

fun decodeWhispersyncSidecar(json: String): WhispersyncSidecar {
	val root = WhispersyncJson.parseToJsonElement(json).jsonObject
	val coordinateBasis = root.toWhispersyncCoordinateBasisOrNull()
	val ebook = root.objectValue("ebook")
	val audiobook = root.objectValue("audiobook")
	val resources = root.objectValue("resources")
	val audioResources = audiobook
		?.arrayValue("resources")
		.orEmpty()
		.mapNotNull { (it as? JsonObject)?.stringValue("href") }
	val defaultAudioResource = audioResources.firstOrNull()
	val defaultTextHref = ebook?.stringValue("href") ?: ebook?.stringValue("textHref")
	val hasCacheCueMetadata = root.intValue(WhispersyncCacheCueMetadataVersionKey) ==
		WhispersyncCacheCueMetadataVersion
	val parsedSegments = (root.segmentArray() ?: root.objectValue("timeline")?.segmentArray())
		.orEmpty()
		.mapIndexed { index, element ->
			val segment = element as? JsonObject
				?: return@mapIndexed WhispersyncSegmentParseResult.dropped(index, "invalid-segment")
			segment.toWhispersyncSegmentResult(
				index = index,
				sourceOrdinal = segment.intValue(WhispersyncCacheSourceOrdinalKey)
					?.takeIf { hasCacheCueMetadata && it >= 0 }
					?: index,
				defaultAudioResource = defaultAudioResource,
				defaultTextHref = defaultTextHref
			)
		}
	val segments = parsedSegments.mapNotNull { it.segment }
		.map { segment -> coordinateBasis?.canonicalize(segment) ?: segment }
	val droppedReasons = parsedSegments.mapNotNull { it.dropReason }
	val cachedDroppedReasons = root.arrayValue("droppedSegmentReasons")
		.orEmpty()
		.mapNotNull { element ->
			(element as? JsonPrimitive)
				?.contentOrNull
				?.trim()
				?.takeIf(String::isNotEmpty)
		}
		.takeIf { hasCacheCueMetadata }

	return WhispersyncSidecar(
		artifactId = root.stringValue("artifactId") ?: root.stringValue("id"),
		ebookBookFileId = root.stringValue("ebookBookFileId")
			?: ebook?.stringValue("bookFileId")
			?: ebook?.stringValue("id"),
		audiobookBookFileId = root.stringValue("audiobookBookFileId")
			?: audiobook?.stringValue("bookFileId")
			?: audiobook?.stringValue("id"),
		score = root.doubleValue("score"),
		coverage = root.doubleValue("coverage"),
		audioCoverage = root.doubleValue("audioCoverage"),
		ebookCoverage = root.doubleValue("ebookCoverage"),
		ebookManifestHref = resources?.stringValue("ebookManifestHref")
			?: root.stringValue("ebookManifestHref")?.takeIf { hasCacheCueMetadata },
		audiobookManifestHref = resources?.stringValue("audiobookManifestHref")
			?: root.stringValue("audiobookManifestHref")?.takeIf { hasCacheCueMetadata },
		documentTextLength = root.intValue("documentTextLength")
			?: ebook?.intValue("documentTextLength"),
		coordinateBasis = coordinateBasis,
		timeline = WhispersyncTimeline(
			segments = segments,
			coordinateBasis = coordinateBasis
		),
		droppedSegmentCount = root.intValue("droppedSegmentCount")
			?.takeIf { hasCacheCueMetadata && it >= 0 }
			?: droppedReasons.size,
		droppedSegmentReasons = cachedDroppedReasons ?: droppedReasons,
		revisionDigest = root.stringValue(WhispersyncCacheRevisionDigestKey)
			?.takeIf { hasCacheCueMetadata && it.matches(Regex("[0-9a-f]{12}")) }
			?: json.encodeUtf8().sha256().hex().take(12)
	)
}

internal fun WhispersyncSidecar.referencedRawTextProvenanceDescriptors(): List<ReaderRawTextProvenanceDescriptor> =
	referencedRawTextProvenanceDescriptorList

private fun WhispersyncSidecar.computeReferencedRawTextProvenanceDescriptors(): List<ReaderRawTextProvenanceDescriptor> {
	val basis = coordinateBasis ?: return emptyList()
	val referencedIds = timeline.segments.mapNotNull(WhispersyncSegment::rawProvenanceId).toSet()
	return basis.spines
		.asSequence()
		.filter { proof -> proof.provenanceId in referencedIds }
		.sortedWith(compareBy(WhispersyncSpineCoordinateProof::spineIndex).thenBy(WhispersyncSpineCoordinateProof::href))
		.map(WhispersyncSpineCoordinateProof::toRawTextProvenanceDescriptor)
		.toList()
}

private fun JsonObject.toWhispersyncCoordinateBasisOrNull(): WhispersyncCoordinateBasis? {
	val value = this["coordinateBasis"] ?: return null
	val basis = value as? JsonObject
		?: throw IllegalArgumentException("Malformed Whispersync coordinate basis")
	val spines = (basis["spines"] as? JsonArray)
		?.map { element ->
			(element as? JsonObject)?.toWhispersyncSpineCoordinateProof()
				?: throw IllegalArgumentException("Malformed Whispersync spine coordinate proof")
		}
		?: throw IllegalArgumentException("Malformed Whispersync spine coordinate proofs")
	return WhispersyncCoordinateBasis(
		extractor = basis.exactString("extractor")
			?: throw IllegalArgumentException("Malformed Whispersync coordinate extractor"),
		extractorVersion = basis.exactString("extractorVersion")
			?: throw IllegalArgumentException("Malformed Whispersync coordinate extractor version"),
		normalization = basis.exactString("normalization")
			?: throw IllegalArgumentException("Malformed Whispersync coordinate normalization"),
		unit = basis.exactString("unit")
			?: throw IllegalArgumentException("Malformed Whispersync coordinate unit"),
		scope = basis.exactString("scope")
			?: throw IllegalArgumentException("Malformed Whispersync coordinate scope"),
		spines = spines
	)
}

private fun JsonObject.toWhispersyncSpineCoordinateProof() = WhispersyncSpineCoordinateProof(
	href = exactString("href")
		?: throw IllegalArgumentException("Malformed Whispersync spine href"),
	spineIndex = intValue("spineIndex")
		?: throw IllegalArgumentException("Malformed Whispersync spine index"),
	sourceHash = exactString("sourceHash")
		?: throw IllegalArgumentException("Malformed Whispersync source hash"),
	extractedTextHash = exactString("extractedTextHash")
		?: throw IllegalArgumentException("Malformed Whispersync extracted text hash"),
	byteLength = intValue("byteLength")
		?: throw IllegalArgumentException("Malformed Whispersync extracted byte length"),
	tokenCount = intValue("tokenCount")
		?: throw IllegalArgumentException("Malformed Whispersync token count")
)

private fun JsonObject.exactString(key: String): String? =
	(this[key] as? JsonPrimitive)
		?.takeIf(JsonPrimitive::isString)
		?.contentOrNull

private fun WhispersyncCoordinateBasis.canonicalize(segment: WhispersyncSegment): WhispersyncSegment {
	val spineIndex = segment.spineIndex
		?: throw IllegalArgumentException("Canonical Whispersync cue lacks spine index")
	val proof = spines.singleOrNull { candidate ->
		candidate.spineIndex == spineIndex && candidate.href == segment.textHref
	} ?: throw IllegalArgumentException("Canonical Whispersync cue lacks matching spine proof")
	val start = segment.textStart
		?: throw IllegalArgumentException("Canonical Whispersync cue lacks byte start")
	val end = segment.textEnd
		?: throw IllegalArgumentException("Canonical Whispersync cue lacks byte end")
	require(start >= 0 && end > start && end <= proof.byteLength) {
		"Canonical Whispersync cue has invalid byte range"
	}
	return segment.copy(rawProvenanceId = proof.provenanceId)
}

private data class WhispersyncSegmentParseResult(
	val segment: WhispersyncSegment? = null,
	val dropReason: String? = null
) {
	companion object {
		fun dropped(index: Int, reason: String): WhispersyncSegmentParseResult =
			WhispersyncSegmentParseResult(dropReason = "segment[$index]: $reason")
	}
}

private data class WhispersyncRangeScore(
	val containsVisibleStart: Boolean,
	val anchorDistance: Int,
	val overlap: Int,
	val centerDistance: Double
)

private data class WhispersyncBoundarySnapCandidate(
	val segment: WhispersyncSegment,
	val distanceMs: Long,
	val priority: Int
)

private fun List<WhispersyncSegment>.nearestBoundarySnap(positionMs: Long): WhispersyncSegment? =
	asSequence()
		.mapNotNull { segment -> segment.boundarySnapCandidate(positionMs) }
		.sortedWith(
			compareBy<WhispersyncBoundarySnapCandidate> { candidate -> candidate.distanceMs }
				.thenBy { candidate -> candidate.priority }
				.thenBy { candidate -> candidate.segment.startMs }
		)
		.firstOrNull()
		?.segment

private fun WhispersyncSegment.boundarySnapCandidate(positionMs: Long): WhispersyncBoundarySnapCandidate? {
	val distanceToStart = startMs - positionMs
	if (distanceToStart in 1..WhispersyncBoundarySnapToleranceMs) {
		return WhispersyncBoundarySnapCandidate(
			segment = this,
			distanceMs = distanceToStart,
			priority = 0
		)
	}
	val distanceAfterEnd = positionMs - endMs
	if (distanceAfterEnd in 0..WhispersyncBoundarySnapToleranceMs) {
		return WhispersyncBoundarySnapCandidate(
			segment = this,
			distanceMs = distanceAfterEnd,
			priority = 1
		)
	}
	return null
}

private fun WhispersyncSegment.overlapScore(
	visibleStart: Int,
	visibleEnd: Int,
	visibleCenter: Double
): WhispersyncRangeScore? {
	val rangeStart = textStart
	val rangeEnd = textEnd
	if (rangeStart == null || rangeEnd == null) {
		return null
	}
	val start = minOf(rangeStart, rangeEnd)
	val end = maxOf(rangeStart, rangeEnd)
	val overlap = (minOf(end, visibleEnd) - maxOf(start, visibleStart)).coerceAtLeast(0)
	if (overlap == 0) return null
	val center = (start + end) / 2.0
	val anchorDistance = when {
		visibleStart in start until end -> visibleStart - start
		start >= visibleStart -> start - visibleStart
		else -> visibleStart - end
	}
	return WhispersyncRangeScore(
		containsVisibleStart = visibleStart in start until end,
		anchorDistance = anchorDistance,
		overlap = overlap,
		centerDistance = abs(center - visibleCenter)
	)
}

private fun WhispersyncSegment.containsTextPoint(textOffset: Int): Boolean {
	val rangeStart = textStart
	val rangeEnd = textEnd
	if (rangeStart == null || rangeEnd == null) {
		return false
	}
	val start = minOf(rangeStart, rangeEnd)
	val end = maxOf(rangeStart, rangeEnd)
	return textOffset >= start && textOffset < end
}

private fun JsonObject.segmentArray(): List<JsonElement>? =
	arrayValue("segments")
		?: arrayValue("alignments")
		?: arrayValue("clips")
		?: arrayValue("cues")

private fun JsonObject.toWhispersyncSegmentResult(
	index: Int,
	sourceOrdinal: Int,
	defaultAudioResource: String?,
	defaultTextHref: String?
): WhispersyncSegmentParseResult {
	val audio = objectValue("audio")
	val text = objectValue("text") ?: objectValue("ebook")
	val audioResource = stringValue("audioResource")
		?: stringValue("audioHref")
		?: stringValue("audioUrl")
		?: audio?.stringValue("href")
		?: audio?.stringValue("resource")
		?: defaultAudioResource
		?: return WhispersyncSegmentParseResult.dropped(index, "missing-audio-resource")
	val textHref = stringValue("textHref")
		?: stringValue("textResource")
		?: stringValue("ebookHref")
		?: stringValue("href")
		?: text?.stringValue("href")
		?: text?.stringValue("resource")
		?: defaultTextHref
		?: return WhispersyncSegmentParseResult.dropped(index, "missing-text-href")
	val startMs = millisecondValue("startMs")
		?: millisecondValue("audioStartMs")
		?: secondsValue("audioStart")
		?: secondsValue("startSeconds")
		?: secondsValue("audioStartSeconds")
		?: secondsValue("start")
		?: return WhispersyncSegmentParseResult.dropped(index, "missing-audio-start")
	val endMs = millisecondValue("endMs")
		?: millisecondValue("audioEndMs")
		?: secondsValue("audioEnd")
		?: secondsValue("endSeconds")
		?: secondsValue("audioEndSeconds")
		?: secondsValue("end")
		?: return WhispersyncSegmentParseResult.dropped(index, "missing-audio-end")
	if (endMs <= startMs) {
		return WhispersyncSegmentParseResult.dropped(index, "invalid-audio-range")
	}
	return WhispersyncSegmentParseResult(
		segment = WhispersyncSegment(
			id = stringValue("id"),
			audioResourceId = stringValue("audioResourceId")
				?: stringValue("audioId")
				?: audio?.stringValue("resourceId")
				?: audio?.stringValue("id"),
			audioTrackIndex = intValue("audioTrackIndex")
				?: intValue("trackIndex")
				?: audio?.intValue("trackIndex"),
			audioResource = audioResource,
			startMs = startMs,
			endMs = endMs,
			textHref = textHref,
			spineIndex = intValue("spineIndex") ?: text?.intValue("spineIndex"),
			fragmentId = stringValue("fragmentId"),
			rangeCfi = stringValue("rangeCfi") ?: stringValue("cfi"),
			textStart = intValue("textStart") ?: intValue("ebookStart") ?: intValue("startChar") ?: text?.intValue("start"),
			textEnd = intValue("textEnd") ?: intValue("ebookEnd") ?: intValue("endChar") ?: text?.intValue("end"),
			spokenText = stringValue("spokenText")
				?: stringValue("asrText")
				?: stringValue("transcript")
				?: stringValue("text"),
			ebookText = stringValue("ebookText")
				?: stringValue("epubText")
				?: text?.stringValue("ebookText")
				?: text?.stringValue("epubText"),
			label = stringValue("label") ?: stringValue("chapterLabel") ?: stringValue("sectionLabel"),
			sourceOrdinal = sourceOrdinal
		)
	)
}

private fun JsonObject.objectValue(key: String): JsonObject? =
	valueFor(key) as? JsonObject

private fun JsonObject.arrayValue(key: String): List<JsonElement>? =
	(valueFor(key) as? JsonArray)?.toList()

private fun JsonObject.stringValue(key: String): String? =
	(valueFor(key) as? JsonPrimitive)
		?.contentOrNull
		?.trim()
		?.takeIf { it.isNotEmpty() }

private fun JsonObject.intValue(key: String): Int? =
	(valueFor(key) as? JsonPrimitive)
		?.intOrNull

private fun JsonObject.doubleValue(key: String): Double? =
	(valueFor(key) as? JsonPrimitive)
		?.doubleOrNull

private fun JsonObject.millisecondValue(key: String): Long? =
	(valueFor(key) as? JsonPrimitive)
		?.let { primitive ->
			primitive.longOrNull ?: primitive.doubleOrNull?.roundToLong()
		}

private fun JsonObject.secondsValue(key: String): Long? =
	(valueFor(key) as? JsonPrimitive)
		?.doubleOrNull
		?.let { seconds -> (seconds * 1000.0).roundToLong() }

private fun JsonObject.valueFor(key: String): JsonElement? =
	entries.firstOrNull { (entryKey, _) -> entryKey.equals(key, ignoreCase = true) }?.value

private fun WhispersyncSegment.matchesAudioResourceOrTrack(
	normalizedAudioCandidates: List<String>,
	audioTrackIndex: Int?
): Boolean {
	if (audioTrackIndex != null && this.audioTrackIndex != null) {
		return this.audioTrackIndex == audioTrackIndex
	}
	val resourceMatches = audioResourceCandidates().any { candidate ->
		candidate in normalizedAudioCandidates
	}
	if (resourceMatches) return true
	return false
}

internal fun WhispersyncSegment.audioResourceCandidates(): List<String> =
	listOfNotNull(audioResource, audioResourceId)
		.flatMap(String::normalizedWhispersyncResourceCandidates)
		.distinct()

internal fun String.normalizedWhispersyncResourceCandidates(): List<String> {
	val cleaned = trim()
		.substringBefore('#')
		.substringBefore('?')
		.replace('\\', '/')
		.trimStart('/')
		.takeIf { it.isNotBlank() }
		?: return emptyList()
	val hasScheme = cleaned.contains("://")
	val withoutScheme = cleaned.substringAfter("://", missingDelimiterValue = cleaned)
	val urlPath = if (hasScheme) {
		withoutScheme.substringAfter('/', missingDelimiterValue = withoutScheme)
	} else {
		null
	}
	return listOfNotNull(
		cleaned,
		withoutScheme,
		urlPath
	)
		.map(::normalizedMediaOverlayResource)
		.filter { it.isNotBlank() }
		.distinct()
}
