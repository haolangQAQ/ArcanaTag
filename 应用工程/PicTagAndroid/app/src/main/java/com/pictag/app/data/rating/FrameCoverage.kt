package com.pictag.app.data

import org.json.JSONObject

/**
 * hotfix.15 审查 §5.2/§7.3: video/GIF coverage must not collapse to one boolean.
 * A frame that was decoded and intentionally deduplicated/skipped counts as covered;
 * decode failure or a missing score is missing evidence and must force review.
 */
data class FrameCoverage(
    val basePlanned: Int = 0,
    val baseDecoded: Int = 0,
    val baseSkipped: Int = 0,
    val baseScored: Int = 0,
    val baseMissing: Int = 0,
    val scenePlanned: Int = 0,
    val sceneCovered: Int = 0,
    val extraPlanned: Int = 0,
    val extraScored: Int = 0,
    val extraMissing: Int = 0,
) {
    val decodeCoverage: Float
        get() = if (basePlanned <= 0) 0f else (baseDecoded.toFloat() / basePlanned).coerceIn(0f, 1f)
    val scoreCoverage: Float
        get() = if (basePlanned <= 0) 0f else ((baseScored + baseSkipped).toFloat() / basePlanned).coerceIn(0f, 1f)
    val sceneCoverage: Float
        get() = if (scenePlanned <= 0) 1f else (sceneCovered.toFloat() / scenePlanned).coerceIn(0f, 1f)

    fun needsReview(positiveUnconfirmed: Boolean = false): Boolean =
        basePlanned <= 0 || baseScored <= 0 || baseMissing > 0 || extraMissing > 0 ||
            (scenePlanned > 0 && sceneCovered < scenePlanned) || positiveUnconfirmed

    fun toJson(): JSONObject = JSONObject()
        .put("basePlanned", basePlanned)
        .put("baseDecoded", baseDecoded)
        .put("baseSkipped", baseSkipped)
        .put("baseScored", baseScored)
        .put("baseMissing", baseMissing)
        .put("scenePlanned", scenePlanned)
        .put("sceneCovered", sceneCovered)
        .put("extraPlanned", extraPlanned)
        .put("extraScored", extraScored)
        .put("extraMissing", extraMissing)
        .put("decodeCoverage", decodeCoverage.toDouble())
        .put("scoreCoverage", scoreCoverage.toDouble())
        .put("sceneCoverage", sceneCoverage.toDouble())
}
