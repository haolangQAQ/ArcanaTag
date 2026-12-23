package com.pictag.app.data

/** Subject identity is independent of the content rating. Use stable IDs for old and new labels. */
internal object SubjectPolicy {
    /** hotfix.14: a furry subject needs a fur clue, not just animal ears. */
    private const val FURRY_SCORE_MIN = 0.50f
    private const val FURRY_EVIDENCE_MIN = 0.35f

    private val furryIds = setOf(
        "furry", "furry_male", "furry_female", "furry_with_non-furry", "furry_with_furry",
        "furrification", "animalization", "humanization", "personification", "orc", "werewolf",
        "centauroid", "centaur", "taur", "creature_and_personification", "vehicle_and_personification",
        "e621_fur", "e621_paws", "e621_fur_tuft", "snout", "pawpads", "body_fur",
    )
    // The taxonomy gives some ordinary activities a second, explicitly furry, display label.
    // Only scope that variant. Keep the corresponding general activity available.
    private val variants = setOf(
        "1_eye", "1_horn", "2_tails", "9_tails", "after_oral", "balls", "belly_tattoo",
        "big_balls", "big_nipples", "big_penis", "big_tail", "bite", "black_horn", "clothed",
        "cumshot", "foot_lick", "gynomorph", "huge_belly", "huge_hips", "line_art", "looking_away",
        "penis_kissing", "penis_lick", "red_horn", "speedo", "stockings", "thick_penis",
        "vaginal_penetration", "watercolor_(artwork)", "wearing_glasses",
    ).mapTo(HashSet()) { "e621_$it" }

    val femaleIds = setOf("1girl", "2girls", "3girls", "4girls", "5girls", "6+girls", "multiple_girls",
        "e621_female", "furry_female", "e621_female_anthro", "e621_female_humanoid", "e621_female_feral",
        "e621_female_focus", "female_focus")
    val maleIds = setOf("1boy", "2boys", "3boys", "4boys", "5boys", "6+boys", "multiple_boys",
        "e621_male", "furry_male", "e621_male_anthro", "e621_male_humanoid", "e621_male_feral",
        "e621_male_focus", "male_focus")
    private fun species(rule: TagRule): Boolean {
        val id = rule.id
        if (id in furryIds || id.contains("anthro") || id.contains("humanoid") ||
            id.contains("feral") || id.contains("scalie")) return true
        return id.startsWith("e621_") && (rule.tagType == "species" || rule.isCharacter) &&
            id !in variants && id != "e621_group_nudity"
    }

    fun targets(rule: TagRule): Boolean = rule.id in FrameEvidence.totalIds ||
        rule.id in femaleIds || rule.id in maleIds || species(rule) || rule.id == "ambiguous_gender"

    /** Fur-colour / surface features that describe the subject's species look. */
    private val furFeatures = setOf(
        "white_fur", "black_fur", "multicolored_fur", "blue_fur", "grey_fur", "brown_fur",
        "orange_fur", "yellow_fur", "red_fur", "purple_fur", "pink_fur", "green_fur",
        "two-tone_fur", "white_tail", "multicolored_tail", "animal_ears", "cat_ears",
        "fox_ears", "wolf_ears", "cat_paws", "claws", "scalie", "digitigrade", "muzzle", "whiskers",
    )

    /**
     * Labels that say what/who the subject is (species, gender, headcount, fur).
     * hotfix.14: the e621 helper head may not create these on its own — it fires on blank
     * input, so jtp-only evidence for identity labels is treated as noise.
     */
    fun identityLabel(rule: TagRule): Boolean =
        targets(rule) || rule.tagType == "species" || rule.id in furFeatures

    fun allow(rule: TagRule, domain: RoutedRating.Domain?): Boolean {
        if (domain != RoutedRating.Domain.PHOTO && domain != RoutedRating.Domain.OTHER) return true
        return rule.id in portraitCounts || (!targets(rule) && rule.id !in variants)
    }

    private val generalPeople = setOf("e621_male", "e621_female", "e621_human")
    private val portraitCounts = setOf("solo", "multiple", "no_humans")

    /** A high anthro or humanoid score alone is common even on a blank input. */
    class Evidence(
        wd: Map<String, Float>,
        private val jtp: Map<String, Float>,
        private val domain: RoutedRating.Domain?,
    ) {
        private val drawing = domain != RoutedRating.Domain.PHOTO && domain != RoutedRating.Domain.OTHER
        private val furry = maxOf(wd["furry"] ?: 0f, wd["furry_male"] ?: 0f, wd["furry_female"] ?: 0f)
        /**
         * Fur cues a kemonomimi portrait (animal ears only) does not carry. `animal_ears`
         * and `tail` are intentionally excluded: cat/fox girls have both.
         */
        private val furEvidence = maxOf(
            wd["snout"] ?: 0f,
            wd["pawpads"] ?: 0f,
            wd["body_fur"] ?: 0f,
            wd["claws"] ?: 0f,
        )
        /**
         * hotfix.14: the e621 auxiliary head (jtp) can no longer confirm a subject on its
         * own — it fires on blank input, so `anthro + species` from jtp is not evidence.
         * A confirmed subject needs both the tagger score and an anatomical fur cue.
         */
        val confirmed = drawing && furry >= FURRY_SCORE_MIN && furEvidence >= FURRY_EVIDENCE_MIN

        fun accepts(rule: TagRule): Boolean {
            if (!allow(rule, domain)) return false
            val id = rule.id
            if (id in generalPeople) return false // Duplicates the more informative WD subject counts.
            if (id in variants) return confirmed
            if (id in portraitCounts || !species(rule)) return true
            if (rule.pokemonSpecies && (jtp["pokemon"] ?: 0f) >= 0.65f) return true
            // Keep legacy WD-only calibration available to callers without a routing result.
            if (domain == null && jtp.isEmpty() && rule.rules.isNotEmpty()) return true
            if (id == "e621_humanoid") return confirmed && (jtp["humanoid"] ?: 0f) >= 0.75f
            return confirmed
        }

        fun jtpScore(rule: TagRule, score: Float): Float {
            // A generic male/female probability has no count. Do not turn it into 1boy/1girl,
            // even if another independent generic column such as solo is also high.
            if (rule.id in FrameEvidence.totalIds || rule.id in FrameEvidence.subsets) {
                return if (confirmed && rule.id.startsWith("e621_") && score >= 0.75f) score else 0f
            }
            if (rule.tagType == "species" && !confirmed && !rule.pokemonSpecies) return 0f
            return score
        }
    }
}
