package com.pictag.app.data

internal object ActionRules {
    private val equivalentJtp = mapOf(
        "nipple_tweak" to "nipple_pinch",
        "licking_nipple" to "nipple_lick",
        "nipple_clamps" to "nipple_clamp",
        "nipple_rings" to "nipple_ring",
        "nipple_bar" to "nipple_barbell",
        "tape_on_nipples" to "nipple_tape",
        "breast_sucking" to "breast_suck",
        "squirting" to "vaginal_squirting",
        "captive" to "prisoner",
        "licking_armpit" to "armpit_lick",
        "licking_finger" to "finger_lick",
        "french_kiss" to "french_kissing",
        "kiss" to "kiss_on_lips",
        "hug_from_behind" to "hugging_from_behind",
        "holding_hands" to "hand_holding",
        "bound_arms" to "arms_tied",
        "bound_legs" to "legs_tied",
        "bound_ankles" to "ankles_tied",
        "sex_machine" to "fucking_machine",
        "e621_big_penetration" to "large_penetration",
        "e621_musk_clouds" to "musk_cloud",
        "e621_censored_pussy" to "censored_vulva",
        "e621_feline_pussy" to "feline_vulva",
        "e621_glowing_pussy" to "glowing_vulva",
        "e621_hyper_pussy" to "hyper_vulva",
        "e621_pussy_close-up" to "vulva_close-up",
        "e621_pussy_focus" to "vulva_focus",
        "e621_pussy_ring" to "vulva_ring",
    )

    private val sameName = setOf(
        "nipple_pull", "tickling_armpits", "covered_nipples", "deep_penetration",
        "crotch_rope", "cum_overflow", "falling", "torso_grab", "climbing",
        "ankle_grab", "crawling", "pussy_peek", "anus_peek",
    )

    private val additionalJtp = mapOf(
        "nipple_play" to listOf("nipple_pinch", "nipple_pull", "nipple_lick", "nipple_suck"),
        "tickling" to listOf("tickling_feet", "tickling_armpits", "tickle_torture"),
        "hug" to listOf("hugging_another", "hugging_from_behind"),
        "handcuffs" to listOf("handcuffed"),
        "french_kiss" to listOf("extreme_french_kiss"),
        "bondage" to listOf("rope_bondage", "chair_bondage", "bed_bondage", "suspension_bondage", "tape_bondage"),
    )

    private val jointEvidence = mapOf(
        "training" to listOf(listOf("training", "bdsm"), listOf("training", "bondage")),
        "e621_intersex_feral" to listOf(listOf("solo", "intersex", "feral")),
        "e621_intersex_humanoid" to listOf(listOf("solo", "intersex", "humanoid")),
        "e621_herm_anthro" to listOf(listOf("solo", "herm", "anthro")),
        "e621_male_fingering_anthro" to listOf(listOf("duo", "male_fingering", "anthro_fingered", "fingering_partner")),
        "e621_anthro_fingering_male" to listOf(listOf("duo", "anthro_fingering_anthro", "male_fingered", "fingering_partner")),
        "e621_anthro_rimming_anthro" to listOf(listOf("duo", "anthro_on_anthro", "rimming")),
        "e621_anthro_rimming_male" to listOf(listOf("duo", "anthro_on_anthro", "male_rimmed", "rimming")),
        "e621_female_rimming_anthro" to listOf(listOf("duo", "anthro_on_anthro", "female_rimming")),
        "e621_male_rimming_anthro" to listOf(listOf("duo", "anthro_on_anthro", "male_rimming")),
    )

    fun connect(rule: TagRule): TagRule {
        if (rule.isCharacter || rule.tagType == "copyright") return rule
        val id = rule.id
        // Per-subject labels require their own head. Two unrelated marginal scores cannot
        // establish that a gender and a species belong to the same figure.
        if (id == "furry_female") return rule.copy(jtpRules = listOf(listOf("female_anthro")))
        if (id == "furry_male") return rule.copy(jtpRules = listOf(listOf("male_anthro")))
        if (id == "furry_with_non-furry") return rule.copy(jtpRules = emptyList())
        if (id == "foot_tickling") return rule.copy(
            rules = listOf(listOf("tickling", "foot_focus", "soles")),
            jtpRules = listOf(listOf("tickling_feet")),
        )
        val wdRules = when (id) {
            "nipple_play", "nipple_tweak" -> rule.rules + listOf(listOf("tweaking_own_nipple"))
            else -> rule.rules
        }
        val synonym = equivalentJtp[id] ?: id.takeIf { it in sameName }
        val direct = additionalJtp[id].orEmpty()
        val joint = jointEvidence[id].orEmpty()
        if (synonym == null && direct.isEmpty() && joint.isEmpty() && wdRules === rule.rules) return rule
        val jtp = rule.jtpRules + (direct + listOfNotNull(synonym)).map { listOf(it) } + joint
        return rule.copy(
            rules = wdRules.distinct(),
            jtpRules = jtp.distinct(),
            threshold = if (joint.isEmpty()) rule.threshold else maxOf(0.55f, rule.threshold),
        )
    }

    val children = mapOf(
        "nipple_tweak" to listOf("tweaking_own_nipple"),
        "nipples" to listOf("nipple_clamps", "nipple_piercing", "nipple_chain", "nipple_rings", "nipple_bar", "tape_on_nipples", "vibrator_on_nipple"),
        "nipple_stimulation" to listOf("nipple_tweak", "nipple_pull", "licking_nipple"),
        "foot" to listOf("feet", "foot_tickling", "e621_tickling_feet", "licking_foot", "e621_foot_lick", "footjob"),
        "feet" to listOf("e621_tickling_feet", "licking_foot", "e621_foot_lick", "footjob"),
        "foot_tickling" to listOf("e621_tickling_feet"),
        "armpits" to listOf("licking_armpit"),
        "licking" to listOf("licking_nipple", "licking_foot", "e621_foot_lick", "licking_armpit", "licking_finger", "licking_ear", "licking_lips", "licking_penis", "e621_penis_lick"),
        "licking_foot" to listOf("e621_foot_lick"),
        "licking_penis" to listOf("e621_penis_lick"),
        "kiss" to listOf("e621_kissing"),
        "bondage" to listOf("e621_rope_bondage", "e621_tail_bondage", "bound_wrists", "bound_legs", "bound_arms", "bound_ankles", "bound_together"),
        "shibari" to listOf("e621_rope_bondage"),
        "gag" to listOf("bit_gag", "ball_gag", "ring_gag", "tape_gag", "cloth_gag", "cleave_gag", "wiffle_gag", "improvised_gag", "gag_harness", "e621_harness_gag"),
        "leash" to listOf("chain_leash", "holding_leash", "viewer_holding_leash"),
        "vibrator" to listOf("egg_vibrator", "remote_control_vibrator", "vibrator_under_clothes", "vibrator_under_panties", "vibrator_in_thighhighs", "vibrator_on_nipple"),
        "masturbation" to listOf("male_masturbation", "female_masturbation", "mutual_masturbation", "clothed_masturbation", "masturbation_through_clothes", "futanari_masturbation", "e621_group_masturbation", "e621_anal_masturbation", "e621_vaginal_masturbation", "e621_oral_masturbation", "e621_tail_masturbation"),
        "orgasm" to listOf("female_orgasm", "forced_orgasm", "e621_anal_orgasm", "e621_oral_orgasm"),
        "tentacles" to listOf("tentacle_sex"),
        "spanking" to listOf("spanked"),
    )

    val duplicateIds = mapOf(
        "nipple_stimulation" to "nipple_play",
        "e621_tickling_feet" to "foot_tickling",
        "e621_rope_bondage" to "shibari",
    )

    val legacyIds = duplicateIds.entries.groupBy({ it.value }, { it.key })
    private val specifics = children.values.flatten().toSet() + equivalentJtp.keys + sameName

    fun prioritize(rule: TagRule): Boolean = rule.tagType == "general" &&
        (rule.category == "行为与癖好" || rule.id in specifics)
}
