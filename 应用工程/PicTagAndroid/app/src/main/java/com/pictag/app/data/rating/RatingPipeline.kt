package com.pictag.app.data

import android.graphics.Bitmap
import com.pictag.app.data.RoutedRating.Domain

/** Frame-local result. A concurrent job must never inherit another work's content domain. */
internal data class FrameRating(
    val value: Float?,
    val subjectDomain: Domain,
    val checkRegion: Boolean,
    val evidence: RatingEvidence? = null,
    val decision: RatingDecision? = null,
)

internal class RatingPipeline(
    private val experts: VisualExperts,
    /** Returns the raw 3-class safety/anime model output; conversion happens here. */
    private val mobileRaw: (Bitmap, Boolean) -> FloatArray?,
    private val threshold: () -> Float = { BinaryRating.THRESHOLD },
) {
    fun evaluate(
        view: Bitmap,
        grades: FloatArray,
        evidence: Map<String, Float>,
        trace: StringBuilder? = null,
        traceId: String? = null,
        frameMs: Long? = null,
        cropId: String? = null,
    ): FrameRating {
        fun score(name: String) = evidence[name] ?: 0f
        val realism = maxOf(score("realistic"), score("photorealistic"))
        val furry = maxOf(score("furry"), score("furry_male"), score("furry_female"))
        val realRaw = experts.realRaw(view)
        val real = realRaw?.let { BinaryRating.legacyProbability(floatArrayOf(it[1], it[0])) }
        val comic = score("comic")
        val render = score("3d")
        val styles = if (real != null && real >= 0.96f && comic < 0.15f &&
            furry < 0.20f && render < 0.20f && score("cosplay") < 0.20f
        ) null else experts.styles(view)
        val domain = RoutedRating.route(real, styles, realism, score("no_humans"), comic, furry,
            score("cosplay"), render)
        val subject = RoutedRating.subjectDomain(domain, real, comic, render)
        val safetyRaw = mobileRaw(view, false)
        val safety = safetyRaw?.let(BinaryRating::probability)
        val art = domain == Domain.DRAWING || domain == Domain.MIXED
        val animeRaw = if (art) mobileRaw(view, true) else null
        val anime = animeRaw?.let(BinaryRating::illustration)
        val reviewRaw = if (art && RoutedRating.needsReview(grades, anime, safety)) experts.reviewRaw(view) else null
        val review = reviewRaw?.let(BinaryRating::illustration)
        val explicitResult = if (domain != Domain.DRAWING) {
            experts.explicit(view, trace)
        } else {
            VisualExperts.ExplicitResult(null, "not_run_drawing")
        }
        val explicit = explicitResult.probability
        val result = RoutedRating.decide(domain, grades, safety, anime, explicit, review)
        val conflictingArt = art && ((review != null && anime != null && kotlin.math.abs(review - anime) > 0.45f) ||
            (grades[3] >= 0.65f && (anime ?: 0f) < 0.30f))
        val checkRegion = conflictingArt || RoutedRating.photoConflict(safety, explicit)
        trace?.append(" domain=$domain, subject=$subject, real=$real, WD=${grades.contentToString()}, safety=$safety, anime=$anime, S36=$review, explicit=$explicit, score=$result")

        val validGrades = grades.takeIf { g ->
            g.size == 4 && g.all { it.isFinite() && it in 0f..1f } && g.any { it > 0f }
        }
        val missing = ArrayList<String>(6)
        if (real == null) missing += "real"
        if (validGrades == null) missing += "wd"
        if (safety == null) missing += "safety"
        if (art && anime == null) missing += "anime"
        if (art && review == null) missing += "s36"
        if (domain != Domain.DRAWING && explicit == null) missing += "explicit"
        val thresholdValue = threshold()
        val evidenceSnapshot = RatingEvidence(
            domain = domain,
            subjectDomain = subject,
            real = real,
            realRaw = realRaw,
            styles = styles,
            wdGrades = validGrades?.copyOf(),
            // Raw WD explicit grade only; never the derived tag written back later by applyNudeDetections.
            wdExplicitRaw = validGrades?.getOrNull(3),
            safety = safety,
            safetyRaw = safetyRaw,
            anime = anime,
            animeRaw = animeRaw,
            s36 = review,
            s36Raw = reviewRaw,
            explicit = explicit,
            explicitRaw = explicitResult.raw,
            explicitSource = explicitResult.source,
            tagEvidence = R18TagEvidence.snapshot(evidence),
            conflict = checkRegion,
            missing = missing,
            threshold = thresholdValue,
        )
        val decision = RatingDecision(
            isR18 = result != null && result >= thresholdValue,
            score = result,
            review = result == null,
            reason = when {
                result == null -> "missing_evidence"
                result >= thresholdValue -> "at_or_above_threshold"
                else -> "below_threshold"
            },
            threshold = thresholdValue,
        )
        // hotfix.15: structured local trace for offline calibration (opt-in, scores only).
        if (RatingTrace.enabled) {
            RatingTrace.record(
                domain = domain,
                subject = subject,
                real = real,
                wd = grades,
                safety = safety,
                anime = anime,
                s36 = review,
                explicit = explicit,
                explicitSource = explicitResult.source,
                score = result,
                conflict = checkRegion,
                missing = missing,
                traceId = traceId,
                frameMs = frameMs,
                cropId = cropId,
                threshold = thresholdValue,
                evidence = evidenceSnapshot,
                decision = decision,
            )
        }
        return FrameRating(result, subject, checkRegion, evidenceSnapshot, decision)
    }
}
