package com.pictag.app.data

/**
 * Candidate tag-evidence tables for offline calibration / trace only.
 *
 * hotfix.15 review §6.3: tags are NOT independent votes (same WD model, hypernym /
 * co-occurrence relations). They are grouped into concepts and recorded as raw evidence;
 * v1 does not let them flip the automatic rating by themselves.
 *
 * Words are candidates pending word-by-word audit and per-domain validation.
 */
internal object R18TagEvidence {
    const val VERSION = 1

    /** Explicit sexual acts / genitals / fluids / toys (hard-explicit candidates). */
    val explicitAct: Set<String> = setOf(
        "sex", "vaginal", "anal", "oral", "fellatio", "cunnilingus", "paizuri", "handjob", "footjob",
        "masturbation", "female_masturbation", "male_masturbation", "mutual_masturbation",
        "fingering", "anal_fingering", "cum", "cum_in_pussy", "cum_in_ass", "cum_in_mouth",
        "cum_on_body", "cum_on_breasts", "cum_on_penis", "cum_on_feet", "cum_on_tongue", "cum_on_hair",
        "cum_on_clothes", "cum_on_stomach", "cum_on_ass", "cum_on_legs", "cum_on_hands", "cum_on_pectorals",
        "cum_on_male", "cum_on_self", "cum_on_pussy", "cumdrip", "precum", "excessive_cum", "bukkake",
        "facial", "ejaculation", "female_ejaculation", "orgasm", "female_orgasm", "forced_orgasm",
        "group_sex", "threesome", "mmf_threesome", "ffm_threesome", "gangbang", "orgy",
        "double_penetration", "triple_penetration", "deep_penetration", "sex_from_behind",
        "cowgirl_position", "reverse_cowgirl_position", "squatting_cowgirl_position", "missionary",
        "doggystyle", "mating_press", "standing_sex", "clothed_sex", "happy_sex", "rough_sex",
        "emotionless_sex", "stealth_sex", "after_sex", "after_vaginal", "after_anal", "after_fellatio",
        "after_paizuri", "implied_sex", "imminent_penetration", "imminent_vaginal", "imminent_anal",
        "imminent_fellatio", "imminent_rape", "penis", "large_penis", "huge_penis", "small_penis",
        "veiny_penis", "girthy_penis", "dark_penis", "penis_out", "penis_on_face", "penis_on_ass",
        "penis_in_panties", "penis_peek", "penis_awe", "penis_grab", "testicles", "large_testicles",
        "huge_testicles", "testicle_grab", "testicle_sucking", "caressing_testicles", "pussy",
        "spread_pussy", "pussy_juice", "pussy_juice_trail", "pussy_juice_stain", "pussy_juice_puddle",
        "pussy_juice_drip_through_clothes", "spread_pussy_under_clothes", "spread_anus", "spread_ass",
        "anus", "puckered_anus", "anus_peek", "anal_fluid", "anal_beads", "anal_tail",
        "anal_object_insertion", "object_insertion", "vaginal_object_insertion", "dildo", "huge_dildo",
        "double_dildo", "dildo_riding", "sex_toy", "vibrator", "egg_vibrator", "remote_control_vibrator",
        "vibrator_under_clothes", "vibrator_under_panties", "vibrator_in_thighhighs", "vibrator_on_nipple",
        "sex_machine", "milking_machine", "condom", "used_condom", "condom_on_penis", "condom_in_mouth",
        "condom_wrapper", "condom_belt", "condom_box", "condom_packet_strip", "multiple_condoms",
        "holding_condom", "pointless_condom", "used_condom_on_penis", "nipple_slip", "nipple_tweak",
        "nipple_pull", "nipple_clamps", "nipple_chain", "nipple_rings", "nipple_piercing", "nipple_bar",
        "nipple_jewelry", "nipple_stimulation", "nipple_play", "licking_nipple", "breast_sucking",
        "areola_slip", "lactation", "projectile_lactation", "lactation_through_clothes", "breast_milk",
        "breast_bondage", "breast_cutout", "rape", "after_rape", "you_gonna_get_raped", "bestiality",
        "animal_penis", "dog_penis", "horse_penis", "tentacle_sex", "tentacles_on_male", "tentacle_pit",
        "tentacles_under_clothes", "x-ray", "cross-section", "internal_cumshot",
    )

    /** Explicit nudity candidates: calibrated per domain, never promoted as a whole group. */
    val explicitNudity: Set<String> = setOf(
        "nude", "completely_nude", "topless", "bottomless", "naked_shirt", "naked_towel", "naked_sweater",
        "naked_jacket", "naked_coat", "naked_sheet", "naked_cape", "naked_kimono", "naked_hoodie",
        "naked_scarf", "naked_tabard", "naked_cloak", "naked_bandage", "naked_ribbon", "naked_overalls",
        "public_nudity", "undressing", "undressing_another", "crotchless", "crotchless_panties",
        "crotchless_pantyhose", "crotch_rub", "crotch_grab", "crotch_cutout", "crotch_zipper",
        "hand_in_panties", "hand_between_legs", "grabbing_own_breast", "grabbing_another's_breast",
        "grabbing_own_ass", "grabbing_another's_ass", "ass_grab", "breast_hold", "breast_poke",
        "groping", "molestation", "sleep_molestation", "spread_legs", "nipples", "puffy_nipples",
        "huge_nipples", "dark_nipples", "large_areolae", "covered_nipples", "covered_penis",
    )

    /** Suggestive / clothing / intimacy / bondage / feet: never used for automatic flips. */
    val suggestive: Set<String> = setOf(
        "kiss", "french_kiss", "hug", "mutual_hug", "hug_from_behind", "incoming_kiss", "surprise_kiss",
        "swimsuit", "bikini", "underwear", "panties", "bra", "cleavage", "lingerie", "see-through",
        "cameltoe", "upskirt", "pantyshot", "panty_pull", "panty_lift", "panty_peek", "side-tie_peek",
        "bondage", "bdsm", "shibari", "collar", "leash", "gag", "blindfold", "spanking", "feet",
        "foot_focus", "soles", "armpits", "navel", "ass", "ahegao", "sexually_suggestive",
        "heavy_breathing", "open_fly", "presenting", "topless_male", "cameltoe",
    )

    /** Age-related tags are NOT rating evidence; handled by separate protection/review policy. */
    val ageRelated: Set<String> = setOf(
        "child", "loli", "shota", "child_on_child", "toddlercon", "training_bra",
    )

    val audited: Set<String> = explicitAct + explicitNudity + suggestive

    /** Snapshot raw tag scores before tag mapping / derived `explicit` write-back. */
    fun snapshot(evidence: Map<String, Float>): Map<String, Float> {
        val out = LinkedHashMap<String, Float>()
        for ((name, value) in evidence) {
            if (name !in audited || !value.isFinite() || value < 0.05f) continue
            out[name] = value
        }
        return out
    }

    /** Concept-group maxima (same group never counts as independent votes). */
    fun groups(snapshot: Map<String, Float>): Map<String, Float> = mapOf(
        "explicit_act" to (explicitAct.maxOfOrNull { snapshot[it] ?: 0f } ?: 0f),
        "explicit_nudity" to (explicitNudity.maxOfOrNull { snapshot[it] ?: 0f } ?: 0f),
        "suggestive" to (suggestive.maxOfOrNull { snapshot[it] ?: 0f } ?: 0f),
    )
}
