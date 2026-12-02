package paige.navic.reader

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.math.roundToInt
import paige.navic.domain.manager.PreferenceManager
import paige.navic.domain.repositories.BinderyPropertyBag
import paige.navic.domain.repositories.BinderyPropertyValue

// Paper stock by the book's period, effects by its genre and mood.
// Spec: docs/superpowers/specs/2026-11-30-reader-paper-styles-design.md
// Keep these lists in step with assets/reader/navic-reader-paper-effects.js.
val ReaderPaperStocks: List<String> = listOf("vellum", "rag", "pulp", "modern", "polymer", "austerity")
val ReaderPaperEffects: List<String> = listOf("blood", "water", "soot", "wear", "ink")
const val ReaderPaperDefaultStock: String = "modern"

data class ReaderPaperChoice(
	val stock: String,
	val effects: List<String>
)

fun normalizeReaderPaperStock(value: String?): String =
	value?.trim()?.lowercase()?.takeIf { it in ReaderPaperStocks } ?: ReaderPaperDefaultStock

fun normalizeReaderPaperEffects(values: List<String>?): List<String> =
	values.orEmpty()
		.map { it.trim().lowercase() }
		.filter { it in ReaderPaperEffects }
		.distinct()

/** Bindery's `paperStock` / `paperEffects` properties; null when the server sent neither. */
fun binderyPaperChoice(properties: BinderyPropertyBag?): ReaderPaperChoice? {
	if (properties == null) return null
	val stock = properties.string("paperStock")
	val effectsValue = properties["paperEffects"]
	if (stock == null && effectsValue == null) return null
	val effects = when (effectsValue) {
		is BinderyPropertyValue.ArrayValue ->
			effectsValue.values.mapNotNull { (it as? BinderyPropertyValue.StringValue)?.value }
		is BinderyPropertyValue.StringValue -> effectsValue.value.split(',')
		else -> emptyList()
	}
	return ReaderPaperChoice(
		stock = normalizeReaderPaperStock(stock),
		effects = normalizeReaderPaperEffects(effects)
	)
}

/**
 * Navic's per-book menu overrides Bindery field by field: a null Navic value means Automatic,
 * and an empty Navic effects list means "no effects", not Automatic.
 */
fun resolveReaderPaperChoice(
	navicStock: String?,
	navicEffects: List<String>?,
	bindery: ReaderPaperChoice?
): ReaderPaperChoice =
	ReaderPaperChoice(
		stock = normalizeReaderPaperStock(navicStock ?: bindery?.stock),
		effects = normalizeReaderPaperEffects(navicEffects ?: bindery?.effects)
	)

/** The per-book Paper menu: null fields are Automatic (Bindery's choice). */
data class ReaderPaperOverride(
	val stock: String? = null,
	val effects: List<String>? = null
) {
	val isAutomatic: Boolean get() = stock == null && effects == null
}

private val ReaderPaperOverridesJson = Json { ignoreUnknownKeys = true; isLenient = true }

/** `{"<bookId>": {"stock": "rag", "effects": ["blood"]}}`; malformed entries are dropped. */
fun decodeReaderPaperOverrides(json: String): Map<String, ReaderPaperOverride> {
	if (json.isBlank()) return emptyMap()
	val root = runCatching { ReaderPaperOverridesJson.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return emptyMap()
	return root.mapNotNull { (bookId, value) ->
		val entry = value as? JsonObject ?: return@mapNotNull null
		val stock = (entry["stock"] as? JsonPrimitive)?.contentOrNull?.let(::normalizeReaderPaperStock)
		val effects = (entry["effects"] as? JsonArray)
			?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
			?.let(::normalizeReaderPaperEffects)
		ReaderPaperOverride(stock, effects).takeUnless { it.isAutomatic }?.let { bookId.trim() to it }
	}.toMap()
}

fun encodeReaderPaperOverrides(overrides: Map<String, ReaderPaperOverride>): String =
	buildJsonObject {
		overrides.forEach { (bookId, override) ->
			if (bookId.isBlank() || override.isAutomatic) return@forEach
			put(bookId.trim(), buildJsonObject {
				override.stock?.let { put("stock", normalizeReaderPaperStock(it)) }
				override.effects?.let { effects ->
					put("effects", JsonArray(normalizeReaderPaperEffects(effects).map(::JsonPrimitive)))
				}
			})
		}
	}.toString()

fun PreferenceManager.readerPaperOverride(bookId: String): ReaderPaperOverride =
	decodeReaderPaperOverrides(readerPaperOverridesJson)[bookId.trim()] ?: ReaderPaperOverride()

fun PreferenceManager.setReaderPaperOverride(bookId: String, override: ReaderPaperOverride) {
	val key = bookId.trim().takeIf { it.isNotEmpty() } ?: return
	val next = decodeReaderPaperOverrides(readerPaperOverridesJson).toMutableMap()
	if (override.isAutomatic) next.remove(key) else next[key] = override
	readerPaperOverridesJson = encodeReaderPaperOverrides(next)
}

/**
 * "Match paper" for the WordSync highlight. Unset (`""`) migrates from the stored colour: only the
 * untouched default colour follows the paper, so a colour the reader picked is kept.
 */
fun effectiveReaderHighlightMatchesPaper(storedMatchPaper: String, colorArgb: Int): Boolean =
	when (storedMatchPaper.trim().lowercase()) {
		"true" -> true
		"false" -> false
		else -> colorArgb == DefaultReaderWhispersyncHighlightColorArgb
	}

/** The WordSync highlight's shape (assets/reader/navic-reader-paper-effects.js `highlight.shape`). */
enum class ReaderWhispersyncHighlightShape(val value: String) {
	Wash("wash"),
	Underline("underline"),
	Bar("bar"),
	Glow("glow"),
	Backlight("backlight")
}

/** How the WordSync highlight paints over the page: [multiply] tints the paper like ink, under the text. */
data class ReaderWhispersyncHighlightPaint(
	val colorArgb: Int,
	val multiply: Boolean = false,
	val shape: ReaderWhispersyncHighlightShape = ReaderWhispersyncHighlightShape.Wash
)

private fun readerPaperHighlight(
	red: Int,
	green: Int,
	blue: Int,
	lightAlpha: Double,
	multiply: Boolean,
	shape: ReaderWhispersyncHighlightShape
): ReaderWhispersyncHighlightPaint =
	ReaderWhispersyncHighlightPaint(
		colorArgb = ((lightAlpha * 255).roundToInt() shl 24) or (red shl 16) or (green shl 8) or blue,
		multiply = multiply,
		shape = shape
	)

/**
 * Each stock's light-paper highlight: `PaperDefaultParams.stocks[stock].highlight` (rgb, alpha.light,
 * blend, shape) in navic-reader-paper-effects.js. Keep in step with it (a host test checks parity).
 */
val ReaderPaperStockHighlights: Map<String, ReaderWhispersyncHighlightPaint> = mapOf(
	"vellum" to readerPaperHighlight(140, 46, 30, 0.24, multiply = true, shape = ReaderWhispersyncHighlightShape.Wash),
	"rag" to readerPaperHighlight(92, 74, 58, 0.5, multiply = true, shape = ReaderWhispersyncHighlightShape.Underline),
	"pulp" to readerPaperHighlight(236, 196, 52, 0.38, multiply = true, shape = ReaderWhispersyncHighlightShape.Wash),
	"modern" to readerPaperHighlight(246, 195, 67, 0.4, multiply = false, shape = ReaderWhispersyncHighlightShape.Wash),
	"polymer" to readerPaperHighlight(139, 92, 246, 0.5, multiply = false, shape = ReaderWhispersyncHighlightShape.Backlight),
	"austerity" to readerPaperHighlight(110, 110, 110, 0.3, multiply = true, shape = ReaderWhispersyncHighlightShape.Bar)
)

/**
 * The WordSync highlight the native page rasters draw: the paper stock's while "Match paper" is on
 * (as the web runtime's readerWhispersyncPaperHighlight), otherwise the picked colour as a plain wash.
 */
fun readerEffectiveWhispersyncHighlight(
	matchPaper: Boolean?,
	paperStock: String?,
	colorArgb: Int
): ReaderWhispersyncHighlightPaint =
	if (matchPaper == true) {
		ReaderPaperStockHighlights.getValue(normalizeReaderPaperStock(paperStock))
	} else {
		ReaderWhispersyncHighlightPaint(colorArgb)
	}
