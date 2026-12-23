package com.pictag.app.data

import kotlin.math.exp
import kotlin.math.sqrt

/** Two levels only. Review records missing evidence, never a third level. */
internal object BinaryRating {
    const val THRESHOLD = 0.5f
    const val SETTING = "safety_s_rating"
    fun threshold(overrides: Map<String, Float>) =
        overrides[SETTING]?.takeIf { it.isFinite() }?.coerceIn(0.30f, 0.80f) ?: THRESHOLD

    // Safety S owns normalization and softmax. A malformed inference is missing evidence.
    fun probability(output: FloatArray): Float? {
        if (output.size != 3 || output.any { !it.isFinite() || it !in 0f..1f } ||
            kotlin.math.abs(output.sum() - 1f) > 0.005f) return null
        return output[1]
    }

    // Separate output contract: safe, r15, r18. R15 is never a positive vote.
    fun illustration(output: FloatArray): Float? {
        if (probability(output) == null) return null
        return output[2]
    }

    fun useIllustration(realism: Float, noPeople: Float, comic: Float, furry: Float): Boolean =
        comic >= 0.30f || (realism < 0.45f && (noPeople < 0.65f || furry >= 0.40f))

    fun combine(safety: Float?, anime: Float?): Float? = when {
        safety == null || safety !in 0f..1f -> null
        anime == null || anime !in 0f..1f -> safety
        else -> sqrt(safety * anime)
    }

    // A single crop may contain little context. Require corroboration from both models
    // or a second overlapping window before it can replace the full-image decision.
    // Missing full-image evidence is NOT zero: weak local scores cannot turn it into a
    // confident negative. Only a STRONG local peak may stand on its own.
    fun withPanels(full: Float?, panels: List<Float>): Float? {
        val top = panels.filter { it.isFinite() && it in 0f..1f }.sortedDescending()
        if (full == null) return top.firstOrNull()?.takeIf { it >= STRONG }
        val peak = top.firstOrNull() ?: return full
        // hotfix.14: a lone 0.90 panel was enough to flip the verdict; require the same
        // STRONG confidence that video single-peak confirmation uses.
        val evidence = if (peak >= STRONG) peak else top.getOrNull(1) ?: return full
        return maxOf(full, evidence)
    }

    // Provisional working points. Calibrate on independent works, not on correlated frames.
    const val STRONG = 0.95f
    const val NEAR_US = 500_000L
    fun confirmed(peak: Float, timesUs: List<Long>): Boolean {
        if (peak >= STRONG) return true
        return timesUs.distinct().sorted().zipWithNext().any { (a, b) -> b - a in 1..NEAR_US }
    }

    fun legacyProbability(logits: FloatArray): Float? {
        if (logits.size != 2 || logits.any { !it.isFinite() }) return null
        return (1.0 / (1.0 + exp(logits[1].toDouble() - logits[0]))).toFloat()
    }

    fun positive(primary: Float, safety: Float): Boolean =
        primary >= TagCatalog.R18_THRESHOLD || safety >= THRESHOLD

    /**
     * hotfix.15 review §5.4:
     * 1. manualR18 always wins;
     * 2. a reliable new automatic conclusion overwrites the old value;
     * 3. insufficient evidence keeps the last displayed value, but callers must mark
     *    ratingReview + ratingStale so the UI never presents it as a new conclusion.
     */
    fun commit(current: MediaEntity, observed: MediaEntity, result: TaggingResult): Boolean {
        current.manualR18?.let { return it }
        if (current.ratingEditedAt != observed.ratingEditedAt) return current.isR18
        if (result.ratingReview) return current.isR18
        return result.isR18
    }

    /** True when a previous rating is carried over because the new evidence is insufficient. */
    fun stale(current: MediaEntity, result: TaggingResult): Boolean =
        result.ratingReview && (
            current.tagStatus == "done" || current.modelR18 != null ||
                current.isR18 || current.ratingReview
            )
}
