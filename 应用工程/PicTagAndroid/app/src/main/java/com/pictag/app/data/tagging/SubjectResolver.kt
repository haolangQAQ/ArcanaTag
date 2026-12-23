package com.pictag.app.data

/**
 * e621-style subject cardinality guard (hotfix.15).
 *
 * A flat multi-label model can fire `wolf`, `fox`, `cat` at once for a single character,
 * and can fire more species than there are characters in the picture. This object keeps
 * the existing count/gender resolution in FrameEvidence and adds a species ceiling:
 *   solo -> at most 1 concrete species family
 *   duo  -> at most 2
 *   trio -> at most 3
 *   multiple/group (unknown) -> at most [UNKNOWN_MULTI_CAP]
 * Form/umbrella tags (`furry`, `e621_anthro`, `furry_male`, ...) are not concrete species
 * candidates, so they are never removed by this guard.
 */
internal object SubjectResolver {
    private const val UNKNOWN_MULTI_CAP = 2

    private val FORM_ONLY = setOf(
        "furry", "e621_anthro", "e621_feral", "e621_humanoid", "taur", "centaur",
    )
    private val FEATURE_SUFFIXES = listOf(
        "_tail", "_wings", "_wing", "_horns", "_horn", "_ears", "_paws", "_paw",
        "_claws", "_claw", "_fur", "_trim", "_print",
    )
    private val COMPOUND_PARTS = setOf(
        "male", "female", "ambiguous", "andromorph", "gynomorph", "herm", "intersex",
        "duo", "trio", "group", "focus", "nudity", "clothed", "athletic", "dominant",
    )
    private val COMPOUND_WORDS = setOf(
        "fingering", "rimming", "penetration", "macro", "sexual",
    )
    private val SPECIES_WHITELIST = setOf("clothed_pokemon")

    /**
     * taxonomy.json has no canid/felid/mammal ancestor entries (verified by data audit),
     * so families are a small explicit root table. Unknown ids are their own family.
     */
    private val familyBySpecies: Map<String, String> = mapOf(
        "wolf" to "canid", "wolf_girl" to "canid", "wolf_boy" to "canid", "werewolf" to "canid",
        "fox" to "canid", "fox_girl" to "canid", "fox_boy" to "canid", "fox_shadow_puppet" to "canid",
        "dog" to "canid", "shiba_inu" to "canid", "coyote" to "canid",
        "cat" to "felid", "black_cat" to "felid", "white_cat" to "felid", "lion" to "felid",
        "tiger" to "felid", "leopard" to "felid", "leopard_girl" to "felid",
        "horse" to "equine", "deer" to "cervid", "cow" to "bovine", "bear" to "ursid",
        "rabbit" to "leporid", "squirrel" to "rodent", "mouse" to "rodent",
        "dragon" to "draconic", "eastern_dragon" to "draconic", "dragon_girl" to "draconic",
        "dragon_boy" to "draconic", "e621_furred_dragon" to "draconic",
        "shark" to "shark", "whale" to "cetacean", "dolphin" to "cetacean",
        "bird" to "avian", "eagle" to "avian", "owl" to "avian", "crow" to "avian",
        "snake" to "reptile", "lizard" to "reptile",
    )

    fun familyOf(id: String): String = familyBySpecies[id] ?: id.removePrefix("e621_")

    /** True only for a concrete creature-kind species, not form/gender/count/feature/action tags. */
    fun isConcreteSpecies(rule: TagRule): Boolean {
        if (rule.tagType != "species") return false
        if (rule.id in FrameEvidence.totalIds) return false
        if (rule.id in SubjectPolicy.femaleIds || rule.id in SubjectPolicy.maleIds) return false
        if (rule.id in FORM_ONLY) return false
        val base = rule.id.removePrefix("e621_")
        if (base in FORM_ONLY) return false
        if (rule.id in SPECIES_WHITELIST) return true
        if (FEATURE_SUFFIXES.any { base.endsWith(it) } || base in setOf("tail", "wings", "horns", "fur_trim")) return false
        if (base.startsWith("furry_with_")) return false
        val tokens = base.split('_', '/')
        return tokens.none { it in COMPOUND_PARTS || it in COMPOUND_WORDS }
    }

    fun applySpeciesCardinality(
        matches: List<Pair<TagRule, Float>>,
        total: Int?,
    ): List<Pair<TagRule, Float>> {
        val concrete = matches.filter { isConcreteSpecies(it.first) }
        if (concrete.isEmpty()) return matches
        val limit = when (total) {
            0 -> 0
            1 -> 1
            2 -> 2
            3 -> 3
            else -> UNKNOWN_MULTI_CAP
        }
        val kept = concrete.groupBy { familyOf(it.first.id) }
            .mapValues { (_, list) -> list.maxByOrNull { it.second }!! }
            .values.sortedByDescending { it.second }
            .take(limit)
            .mapTo(HashSet()) { it.first.id }
        return matches.filter { pair ->
            !isConcreteSpecies(pair.first) || pair.first.id in kept
        }
    }
}
