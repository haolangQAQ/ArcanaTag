package com.pictag.app.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Versioned, immutable snapshot of one frame/crop's raw model evidence.
 *
 * Raw model outputs and raw tag scores are captured BEFORE tag mapping, automatic tag
 * limits, suppressed words, filename hints or derived `explicit` write-back. Missing
 * evidence is `null` plus a `missing` entry; it is never coerced to a negative score.
 */
internal data class RatingEvidence(
    val domain: RoutedRating.Domain,
    val subjectDomain: RoutedRating.Domain,
    val real: Float?,
    val realRaw: FloatArray?,
    val styles: FloatArray?,
    /** WD ConvNeXt V3 four grades: general / sensitive / questionable / explicit. */
    val wdGrades: FloatArray?,
    /** WD's raw explicit grade (grades[3]) before any derived tag write-back. */
    val wdExplicitRaw: Float?,
    val safety: Float?,
    val safetyRaw: FloatArray?,
    val anime: Float?,
    val animeRaw: FloatArray?,
    val s36: Float?,
    val s36Raw: FloatArray?,
    val explicit: Float?,
    val explicitRaw: FloatArray?,
    val explicitSource: String,
    /** Audited raw tag scores (never the derived `explicit` tag). */
    val tagEvidence: Map<String, Float>,
    val conflict: Boolean,
    val missing: List<String>,
    val panels: List<Float> = emptyList(),
    val threshold: Float = BinaryRating.THRESHOLD,
) {
    fun toJson(): JSONObject {
        fun arr(values: FloatArray?): Any? =
            if (values == null) null
            else JSONArray().apply { values.forEach { put(it.toDouble()) } }

        val out = JSONObject()
        out.put("domain", domain.name)
        out.put("subject", subjectDomain.name)
        out.put("real", real?.toDouble())
        out.put("styles", arr(styles))
        out.put("wd", arr(wdGrades))
        out.put("wdExplicitRaw", wdExplicitRaw?.toDouble())
        out.put("safety", safety?.toDouble())
        out.put("anime", anime?.toDouble())
        out.put("s36", s36?.toDouble())
        out.put("explicit", explicit?.toDouble())
        out.put("explicitSource", explicitSource)
        val tags = JSONObject()
        tagEvidence.toSortedMap().forEach { (k, v) -> tags.put(k, v.toDouble()) }
        out.put("tagEvidence", tags)
        out.put("conflict", conflict)
        out.put("missing", JSONArray(missing))
        out.put("panels", JSONArray().apply { panels.forEach { put(it.toDouble()) } })
        out.put("threshold", threshold.toDouble())
        val raw = JSONObject()
        raw.put("real", arr(realRaw))
        raw.put("safety", arr(safetyRaw))
        raw.put("anime", arr(animeRaw))
        raw.put("s36", arr(s36Raw))
        raw.put("explicit", arr(explicitRaw))
        out.put("raw", raw)
        return out
    }
}

/** One explainable automatic rating outcome. UI still shows only 全年龄 / R18 + 待复核. */
internal data class RatingDecision(
    val isR18: Boolean,
    val score: Float?,
    val review: Boolean,
    val reason: String,
    val threshold: Float,
    val strategyVersion: String = STRATEGY_VERSION,
) {
    companion object {
        const val STRATEGY_VERSION = "routed-15"
    }
}
