package com.pictag.app.data

import kotlin.math.abs

object RoutedRating {
    enum class Domain { PHOTO, DRAWING, MIXED, OTHER }

    private fun Float?.valid(): Float? = this?.takeIf { it in 0f..1f }

    fun route(
        real: Float?,
        styles: FloatArray?,
        realism: Float,
        noPeople: Float,
        comic: Float,
        furry: Float,
        cosplay: Float,
        render: Float,
    ): Domain {
        val photo = real.valid()
        val style = styles?.takeIf { scores ->
            scores.size == 5 && scores.all { it in 0f..1f } && abs(scores.sum() - 1f) <= 0.005f
        }
        val drawn = style?.let { it[1] + it[2] + it[3] } ?: 0f
        val artwork = comic >= 0.30f || furry >= 0.40f || drawn >= 0.70f
        val photograph = (photo ?: realism) >= 0.80f
        return when {
            render >= 0.40f || (style?.get(0) ?: 0f) >= 0.45f -> Domain.MIXED
            artwork && (photograph || cosplay >= 0.40f) -> Domain.MIXED
            photograph -> Domain.PHOTO
            comic >= 0.30f || furry >= 0.40f -> Domain.DRAWING
            noPeople >= 0.65f -> Domain.OTHER
            cosplay >= 0.40f || realism >= 0.45f -> Domain.MIXED
            (style?.get(4) ?: 0f) >= 0.80f -> Domain.OTHER
            artwork || (photo != null && photo <= 0.20f) -> Domain.DRAWING
            else -> Domain.MIXED
        }
    }

    // A false WD species hit must not route a confident photograph into the species vocabulary.
    internal fun subjectDomain(domain: Domain, real: Float?, comic: Float, render: Float): Domain =
        if ((real.valid() ?: 0f) >= 0.90f && comic < 0.30f && render < 0.40f) Domain.PHOTO else domain

    private fun FloatArray?.validLevels() = this?.takeIf { scores ->
        scores.size == 4 && scores.all { it in 0f..1f } && scores.any { it > 0f }
    }

    // Viddexa: safe, hentai, porn, sexy, drawing. The two explicit classes are disjoint.
    internal fun explicitProbability(output: FloatArray?): Float? {
        if (output == null || output.size != 5 || output.any { it !in 0f..1f } ||
            abs(output.sum() - 1f) > 0.005f) return null
        return (output[1] + output[2]).coerceAtMost(1f)
    }

    internal fun needsReview(wd: FloatArray?, anime: Float?, safety: Float?): Boolean {
        val grades = wd.validLevels() ?: return true
        val art = anime.valid() ?: return true
        val adult = maxOf(grades[2], grades[3])
        return art in 0.30f..0.78f || adult in 0.30f..0.78f ||
            abs(art - adult) > 0.42f ||
            (maxOf(art, adult) >= 0.50f && maxOf(grades[0], grades[1]) >= 0.45f) ||
            (art >= 0.50f && (safety.valid() ?: 0f) < 0.20f)
    }

    internal fun photoConflict(safety: Float?, explicit: Float?): Boolean =
        safety.valid() != null && explicit.valid() != null &&
            maxOf(safety!!, explicit!!) >= 0.50f && abs(safety - explicit) >= 0.45f

    fun decide(
        domain: Domain,
        wd: FloatArray?,
        safety: Float?,
        anime: Float?,
        photoExplicit: Float?,
        review: Float? = null,
    ): Float? {
        val general = safety.valid()
        val photo = photoExplicit.valid()
        // Suggestive content may score highly on a general safety head. Require explicit support.
        val pairedPhoto = if (general != null && photo != null) minOf(general, photo) else null
        if (domain == Domain.PHOTO || domain == Domain.OTHER) return pairedPhoto
        val illustration = anime.valid()
        val second = review.valid()
        val levels = wd.validLevels()
        val supported = if (levels == null) general else {
            val adult = maxOf(levels[2], levels[3])
            minOf(1f - maxOf(levels[0], levels[1]), maxOf(adult, general ?: 0f))
        }
        val drawing = when {
            // Only two agreeing specialist heads can override a contradictory WD rating.
            second != null && illustration != null -> maxOf(
                minOf(second, illustration),
                minOf(second, supported ?: 0f, levels?.get(3) ?: 0f),
            )
            second != null && supported != null -> minOf(second, supported)
            illustration != null && supported != null -> minOf(illustration, supported)
            else -> supported?.takeIf { it < 0.30f }
        }
        if (domain != Domain.MIXED) return drawing
        return if (pairedPhoto == null) drawing else maxOf(pairedPhoto, drawing ?: 0f)
    }
}
