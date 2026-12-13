package dev.lattice.edge.markdown

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

enum class ChartType { BAR, LINE, PIE }

data class ChartSeries(val name: String, val values: List<Double>)

/**
 * What a ```chart fence in a reply asks for, already checked: every series has one value per
 * label, all values are finite, a pie has one series of non-negative values with a positive sum.
 * Values are limited to +/-1e12 so the drawing maths cannot overflow.
 */
data class ChartSpec(
    val type: ChartType,
    val title: String?,
    val labels: List<String>,
    val series: List<ChartSeries>,
) {
    companion object {
        const val MAX_LABELS = 50
        const val MAX_SERIES = 6
        private const val MAX_JSON_CHARS = 8 * 1024
        private const val MAX_TEXT = 80
        private const val MAX_ABS = 1e12

        /** Null for anything that is not a valid chart, so the caller shows the fence as code. */
        fun parse(json: String): ChartSpec? {
            if (json.length > MAX_JSON_CHARS) return null
            val o = try { Json.parseToJsonElement(json).jsonObject } catch (e: Exception) { return null }
            val type = when (text(o, "type")?.lowercase()) {
                "bar" -> ChartType.BAR
                "line" -> ChartType.LINE
                "pie" -> ChartType.PIE
                else -> return null
            }
            val labels = (o["labels"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content?.take(MAX_TEXT) ?: return null } ?: return null
            if (labels.isEmpty() || labels.size > MAX_LABELS) return null
            val rawSeries = o["series"] as? JsonArray ?: return null
            if (rawSeries.isEmpty() || rawSeries.size > MAX_SERIES) return null
            val series = rawSeries.mapIndexed { i, e ->
                val so = e as? JsonObject ?: return null
                val values = (so["values"] as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull ?: return null } ?: return null
                if (values.size != labels.size || values.any { !it.isFinite() || kotlin.math.abs(it) > MAX_ABS }) return null
                ChartSeries(text(so, "name") ?: "Series ${i + 1}", values)
            }
            if (type == ChartType.PIE) {
                val v = series.singleOrNull()?.values ?: return null
                if (v.any { it < 0 } || v.sum() <= 0.0) return null
            }
            return ChartSpec(type, text(o, "title"), labels, series)
        }

        private fun text(o: JsonObject, key: String): String? = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.take(MAX_TEXT)?.ifBlank { null }
    }
}
