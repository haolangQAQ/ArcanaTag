package com.pictag.app.data

/** Each sample represents the interval bounded by the midpoints of its neighbours. */
internal object FrameEvidence {
    fun detailProbesMs(
        hits: Map<String, Int>,
        evidence: Map<String, TimedConcept>,
        detailIds: Set<String>,
        sampled: Collection<Long>,
        durationMs: Long,
        singleThreshold: Float,
    ): List<Long> {
        if (durationMs <= 1 || sampled.size < 4) return emptyList()
        val offset = (durationMs / (sampled.size * 3L)).coerceIn(40L, 200L)
        return evidence.values.asSequence()
            .filter { it.id in detailIds && hits[it.id] == 1 && it.score < singleThreshold }
            .sortedByDescending { it.score }
            .distinctBy { it.timeMs }
            .flatMap { sequenceOf(it.timeMs + offset, it.timeMs - offset) }
            .filter { it in 0 until durationMs && it !in sampled }
            .distinct().take(2).toList()
    }

    val totalIds = setOf("no_humans", "solo", "e621_duo", "e621_trio", "multiple", "e621_group")
    private val exact = mapOf("no_humans" to 0, "solo" to 1, "e621_duo" to 2, "e621_trio" to 3)
    val subsets = mapOf(
        "1boy" to 1, "1girl" to 1, "2boys" to 2, "2girls" to 2, "3boys" to 3, "3girls" to 3,
        "multiple_boys" to 2, "multiple_girls" to 2, "4boys" to 4, "4girls" to 4,
        "5boys" to 5, "5girls" to 5, "6+boys" to 6, "6+girls" to 6,
    )
    private val maleCountIds = setOf("1boy", "2boys", "3boys", "4boys", "5boys", "6+boys", "multiple_boys")
    private val femaleCountIds = setOf("1girl", "2girls", "3girls", "4girls", "5girls", "6+girls", "multiple_girls")

    fun resolve(matches: List<Pair<TagRule, Float>>, preferred: String? = null): List<Pair<TagRule, Float>> {
        val counts = matches.filter { it.first.id in totalIds }
        val winner = counts.firstOrNull { it.first.id == preferred } ?: counts.maxByOrNull { it.second }
        val total = winner?.let { exact[it.first.id] }
        val people = matches.filter { (rule, _) ->
            (rule.id in SubjectPolicy.femaleIds || rule.id in SubjectPolicy.maleIds) &&
                (total == null || (subsets[rule.id] ?: 1) <= total)
        }
        if (counts.isEmpty() && people.isEmpty()) {
            // Even with no headcount/gender labels the species ceiling still applies.
            return SubjectResolver.applySpeciesCardinality(matches, null)
        }
        val male = people.filter { it.first.id in SubjectPolicy.maleIds }.maxOfOrNull { it.second } ?: 0f
        val female = people.filter { it.first.id in SubjectPolicy.femaleIds }.maxOfOrNull { it.second } ?: 0f
        val hasMultiple = winner != null && total != 0 && total != 1
        // hotfix.14: "multiple" (unknown exact count) no longer keeps both genders blindly.
        // A gender survives only when it is strong on its own and roughly matches the other.
        // A near tie on a known single subject still drops both: never invent a person.
        val keepMale = if (hasMultiple) {
            male >= 0.50f && male >= female * 0.65f
        } else {
            female == 0f || male - female >= 0.12f
        }
        val keepFemale = if (hasMultiple) {
            female >= 0.50f && female >= male * 0.65f
        } else {
            male == 0f || female - male >= 0.12f
        }
        // hotfix.14: at most one count label per gender (2boys vs multiple_boys vs 6+boys).
        val bestMaleCount = people.filter { it.first.id in maleCountIds }.maxByOrNull { it.second }?.first?.id
        val bestFemaleCount = people.filter { it.first.id in femaleCountIds }.maxByOrNull { it.second }?.first?.id
        val filtered = matches.filter { (rule, _) ->
            when {
                rule.id in totalIds -> rule.id == winner?.first?.id
                total == 0 && SubjectPolicy.targets(rule) -> false
                total != null && (subsets[rule.id] ?: 0) > total -> false
                rule.id in maleCountIds -> keepMale && rule.id == bestMaleCount
                rule.id in femaleCountIds -> keepFemale && rule.id == bestFemaleCount
                rule.id in SubjectPolicy.maleIds -> keepMale
                rule.id in SubjectPolicy.femaleIds -> keepFemale
                else -> true
            }
        }
        // e621-style guard: a flat tagger can fire several species for one character.
        return SubjectResolver.applySpeciesCardinality(filtered, total)
    }

    fun dominantCount(hits: List<TimedConcept>, durationMs: Long): String? {
        val samples = hits.sortedBy { it.timeMs }
        val coverage = linkedMapOf<String, Long>()
        var left = 0L
        for ((index, hit) in samples.withIndex()) {
            val next = samples.getOrNull(index + 1)
            val right = if (next == null) durationMs else hit.timeMs + (next.timeMs - hit.timeMs) / 2
            coverage[hit.id] = (coverage[hit.id] ?: 0L) + (right - left).coerceAtLeast(1L)
            left = right
        }
        return coverage.maxByOrNull { it.value }?.key
    }

    /** Keep uniform coverage and spend extra samples at the strongest low-resolution changes. */
    fun scenePlan(uniform: List<Long>, probes: List<Pair<Long, IntArray>>): List<Long> {
        val changes = probes.zipWithNext().mapNotNull { (a, b) ->
            if (a.second.isEmpty() || a.second.size != b.second.size || b.first in uniform) return@mapNotNull null
            val distance = a.second.indices.sumOf { kotlin.math.abs(a.second[it] - b.second[it]) }
            if (distance <= 3 * a.second.size) null else b.first to distance
        }
        val extra = changes.sortedByDescending { it.second }.take(uniform.size / 2)
        return (uniform + extra.map { it.first }).distinct().sorted()
    }
}
