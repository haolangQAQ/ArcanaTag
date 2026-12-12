package com.pictag.app.data

import android.content.Context
import org.json.JSONArray

data class TagRule(
    val id: String,
    val zh: String,
    /** 原始 danbooru 词条，界面上作为副标题显示。 */
    val en: String,
    val category: String,
    val rules: List<List<String>>,
    val threshold: Float,
    val excludeTags: List<List<String>>,
    val excludeThreshold: Float,
    val filenameKeywords: List<String>,
    val isCharacter: Boolean = false,
    val isFurryDomain: Boolean = false,
    val jtpRules: List<List<String>> = emptyList(),
    val tagType: String = if (isCharacter) "character" else "general",
)

data class TagMapOutput(
    val matched: List<Pair<TagRule, Float>>,
    val borderline: List<Pair<TagRule, Float>>,
)

class TagCatalog internal constructor(val defs: List<TagRule>) {
    val byId: Map<String, TagRule> = defs.associateBy { it.id }

    /**
     * 同一个中文名可能对应多个词条（如「兽人」= furry / orc，「脚」= foot / feet）。
     * 界面只认中文名，所以按阈值反馈时要把同名词条一起调整。
     */
    val rulesByZh: Map<String, List<TagRule>> = defs.groupBy { it.zh }

    // 精选词条排在词库前部，同名时取第一个，避免阈值与英文副标题落到后面批量导入的词条上。
    val byZh: Map<String, TagRule> = rulesByZh.mapValues { it.value.first() }
    val idByZh: Map<String, String> = byZh.mapValues { it.value.id }
    val zhNames: List<String> = defs.map { it.zh }

    /** 中文名 -> 英文原词，用于在标签菜单里显示副标题。 */
    val enByZh: Map<String, String> = byZh
        .filterValues { it.en.isNotBlank() && it.en != it.zh }
        .mapValues { it.value.en }
    val tagGroups: List<Pair<String, List<String>>> = defs
        .groupBy { it.category.ifBlank { "其他" } }
        .map { (category, definitions) -> category to definitions.map { it.zh } }

    private val searchIndex: List<PinyinSearch.IndexedTag> by lazy {
        PinyinSearch.index(defs)
    }

    fun search(query: String, limit: Int = 60): List<TagRule> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return defs.take(limit)
        return searchIndex
            .asSequence()
            .filter { PinyinSearch.matches(it, trimmed) }
            .sortedByDescending { PinyinSearch.scoreMatch(it, trimmed) }
            .take(limit)
            .map { it.rule }
            .toList()
    }

    private val neededScoreNames: Set<String> = buildSet {
        defs.forEach { definition ->
            definition.rules.forEach { addAll(it) }
            definition.excludeTags.forEach { addAll(it) }
        }
        add("explicit")
        addAll(FURRY_PRIMARY_HINTS)
        addAll(FURRY_SECONDARY_HINTS)
    }

    private val neededJtpScoreNames: Set<String> = buildSet {
        defs.forEach { definition ->
            definition.jtpRules.forEach { addAll(it) }
        }
        addAll(FURRY_JTP_HINTS)
        addAll(ARBITRATION_JTP_HINTS)
    }

    fun scoreNames(): Set<String> = neededScoreNames

    fun jtpScoreNames(): Set<String> = neededJtpScoreNames

    /**
     * Maps raw model scores to taxonomy matches & near-threshold candidates with
     * optional domain calibration (furry / anime / auto) and sensitivity scaling.
     */
    fun mapScores(
        scores: Map<String, Float>,
        thresholdOverrides: Map<String, Float> = emptyMap(),
        profile: TaggingProfile = TaggingProfile.AUTO,
        sensitivity: TaggingSensitivity = TaggingSensitivity.BALANCED,
        includeCharacterTags: Boolean = false,
        jtpScores: Map<String, Float> = emptyMap(),
        maxTags: Int = sensitivity.maxTags,
    ): List<Pair<TagRule, Float>> = mapScoresDetailed(
        scores = scores,
        thresholdOverrides = thresholdOverrides,
        profile = profile,
        sensitivity = sensitivity,
        includeCharacterTags = includeCharacterTags,
        jtpScores = jtpScores,
        maxTags = maxTags,
    ).matched

    fun mapScoresDetailed(
        scores: Map<String, Float>,
        thresholdOverrides: Map<String, Float> = emptyMap(),
        profile: TaggingProfile = TaggingProfile.AUTO,
        sensitivity: TaggingSensitivity = TaggingSensitivity.BALANCED,
        includeCharacterTags: Boolean = false,
        jtpScores: Map<String, Float> = emptyMap(),
        maxTags: Int = sensitivity.maxTags,
    ): TagMapOutput {
        val furryContext = when (profile) {
            TaggingProfile.FURRY -> true
            TaggingProfile.ANIME -> false
            TaggingProfile.AUTO -> isFurryContext(scores) ||
                (jtpScores.isNotEmpty() && isFurryJtpContext(jtpScores))
        }
        val matched = mutableListOf<Pair<TagRule, Float>>()
        val borderline = mutableListOf<Pair<TagRule, Float>>()
        for (definition in defs) {
            if (definition.rules.isEmpty() && definition.jtpRules.isEmpty()) continue
            if (definition.isCharacter && !includeCharacterTags && definition.id !in thresholdOverrides) {
                continue
            }
            // A zero threshold would make a missing WD/JTP score (0) satisfy the
            // rule, tagging every item. Keep sane defaults even if an older
            // taxonomy asset left the field empty/zero.
            val rawBase = defaultThreshold(definition)
            val threshold = thresholdOverrides[definition.id]?.coerceIn(0.10f, 0.95f)
                ?: run {
                    var adjusted = rawBase + sensitivity.thresholdDelta
                    if (furryContext) {
                        val suppressFurryBonus = definition.id in GENDER_AND_POKEMON_NO_BONUS_IDS ||
                            definition.zh.endsWith("（宝可梦）")
                        if (definition.isFurryDomain && !suppressFurryBonus) {
                            adjusted -= FURRY_DOMAIN_BONUS
                        } else if (definition.isCharacter) {
                            adjusted += 0.08f
                        }
                    }
                    val minFloor = if (definition.isCharacter) 0.55f else 0.16f
                    adjusted.coerceIn(minFloor, 0.92f)
                }
            val excludeThreshold = definition.excludeThreshold.takeIf { it > 0f } ?: 0.4f
            val excluded = definition.excludeTags.any { alternative ->
                alternative.isNotEmpty() &&
                    alternative.all {
                        maxOf(scores[it] ?: 0f, jtpScores[it] ?: 0f) >= excludeThreshold
                    }
            }
            if (excluded) continue

            var wdBest = 0f
            for (alternative in definition.rules) {
                if (alternative.isEmpty()) continue
                val values = alternative.map { scores[it] ?: 0f }
                val candidate = values.min()
                if (candidate > wdBest) wdBest = candidate
            }
            var jtpBest = 0f
            if (jtpScores.isNotEmpty() && definition.jtpRules.isNotEmpty()) {
                for (alternative in definition.jtpRules) {
                    if (alternative.isEmpty()) continue
                    var candidate = Float.MAX_VALUE
                    for (key in alternative) {
                        val v = jtpScores[key] ?: 0f
                        if (v < candidate) candidate = v
                    }
                    if (candidate != Float.MAX_VALUE && candidate > jtpBest) {
                        jtpBest = candidate
                    }
                }
            }
            val best = when {
                jtpBest <= 0f -> wdBest
                wdBest <= 0f -> jtpBest
                else -> {
                    val dualAgreement = if (wdBest >= 0.18f && jtpBest >= 0.18f) {
                        ((wdBest * 0.45f) + (jtpBest * 0.65f)).coerceAtMost(0.99f)
                    } else {
                        0f
                    }
                    maxOf(wdBest, jtpBest, dualAgreement)
                }
            }
            if (best >= threshold) {
                matched += definition to best
            } else {
                val lowerBound = maxOf(0.15f, threshold - BORDERLINE_MARGIN)
                if (best >= lowerBound) {
                    borderline += definition to best
                }
            }
        }

        applyGenderAndPokemonArbitration(matched, borderline, scores, jtpScores)

        val matchedIds = matched.mapTo(mutableSetOf()) { it.first.id }
        if ("bdsm" !in matchedIds) {
            val derived = matched.filter { it.first.id in BDSM_DERIVE_IDS }
            val bdsm = byId["bdsm"]
            if (derived.isNotEmpty() && bdsm != null) {
                matched += bdsm to derived.maxOf { it.second }
                matchedIds += "bdsm"
            }
        }

        matched.sortByDescending { (definition, confidence) ->
            confidence + specificityBonus(definition, furryContext)
        }
        borderline.sortByDescending { (definition, confidence) ->
            confidence + specificityBonus(definition, furryContext) * 0.5f
        }

        return TagMapOutput(
            matched = matched.take(maxTags.coerceIn(1, 34)),
            borderline = borderline.filter { it.first.id !in matchedIds }.take(8),
        )
    }

    private fun isFurryContext(scores: Map<String, Float>): Boolean {
        if (FURRY_PRIMARY_HINTS.any { (scores[it] ?: 0f) >= 0.14f }) return true
        val secondaryHits = FURRY_SECONDARY_HINTS.count { (scores[it] ?: 0f) >= 0.22f }
        return secondaryHits >= 2
    }

    private fun isFurryJtpContext(jtpScores: Map<String, Float>): Boolean =
        FURRY_JTP_HINTS.count { (jtpScores[it] ?: 0f) >= 0.30f } >= 1

    private fun isPokemonRule(rule: TagRule): Boolean =
        rule.id == "pokemon_(creature)" || rule.id == "copyright_pokemon" || rule.zh.endsWith("（宝可梦）")

    private fun applyGenderAndPokemonArbitration(
        matched: MutableList<Pair<TagRule, Float>>,
        borderline: MutableList<Pair<TagRule, Float>>,
        scores: Map<String, Float>,
        jtpScores: Map<String, Float>,
    ) {
        // 1. Male-vs-Female Arbitration (#7)
        if (jtpScores.isNotEmpty()) {
            val maleOnly = jtpScores["male_only"] ?: 0f
            val male = jtpScores["male"] ?: 0f
            val female = jtpScores["female"] ?: 0f
            val breasts = maxOf(jtpScores["breasts"] ?: 0f, scores["breasts"] ?: 0f)
            val pussy = maxOf(jtpScores["pussy"] ?: 0f, scores["pussy"] ?: 0f)
            val strongMale = maleOnly >= 0.45f ||
                (male >= 0.55f && female < 0.28f && breasts < 0.35f && pussy < 0.25f)
            if (strongMale) {
                matched.removeAll { it.first.id in FEMALE_ARBITRATION_IDS }
                borderline.removeAll { it.first.id in FEMALE_ARBITRATION_IDS }
            } else if (female < 0.32f && male >= 0.35f && (scores["1girl"] ?: 0f) < 0.78f) {
                matched.removeAll { it.first.id == "1girl" || it.first.id == "furry_female" }
                borderline.removeAll { it.first.id == "1girl" || it.first.id == "furry_female" }
            }
        } else {
            val furryMale = scores["furry_male"] ?: 0f
            val bara = scores["bara"] ?: 0f
            val boy = scores["1boy"] ?: 0f
            val breasts = scores["breasts"] ?: 0f
            val pussy = scores["pussy"] ?: 0f
            val strongWdMale = (furryMale >= 0.35f || bara >= 0.38f ||
                (boy >= 0.55f && breasts < 0.25f && pussy < 0.20f)) &&
                (scores["furry_female"] ?: 0f) < 0.45f &&
                (scores["1girl"] ?: 0f) < 0.72f
            if (strongWdMale) {
                matched.removeAll { it.first.id == "1girl" || it.first.id == "furry_female" }
                borderline.removeAll { it.first.id == "1girl" || it.first.id == "furry_female" }
            }
        }

        // 2. Non-Pokemon Copyright/Species Veto (#8)
        if (jtpScores.isNotEmpty()) {
            val jtpPokeCopy = jtpScores["pokemon"] ?: 0f
            val jtpPokeSp = jtpScores["pokemon_(species)"] ?: 0f
            val realSpeciesMax = REAL_SPECIES_JTP_TAGS.maxOfOrNull { jtpScores[it] ?: 0f } ?: 0f
            val maxSpecificPokeJtp = matched
                .asSequence()
                .filter { it.first.id.startsWith("e621_") && it.first.zh.endsWith("（宝可梦）") }
                .flatMap { it.first.jtpRules.asSequence().flatten() }
                .maxOfOrNull { jtpScores[it] ?: 0f } ?: 0f

            val keepUmbrellaPokemon = (jtpPokeCopy >= 0.55f || jtpPokeSp >= 0.55f || maxSpecificPokeJtp >= 0.62f) &&
                !(realSpeciesMax >= 0.65f && jtpPokeCopy < 0.45f)
            val speciesMin = if (realSpeciesMax >= 0.70f && jtpPokeCopy < 0.35f) 0.72f else 0.58f

            val vetoPredicate: (TagRule) -> Boolean = { rule ->
                when {
                    rule.id == "pokemon_(creature)" || rule.id == "copyright_pokemon" -> !keepUmbrellaPokemon
                    rule.id.startsWith("e621_") && rule.zh.endsWith("（宝可梦）") -> {
                        val spScore = rule.jtpRules.asSequence().flatten().maxOfOrNull { jtpScores[it] ?: 0f } ?: 0f
                        spScore < speciesMin
                    }
                    else -> false
                }
            }
            matched.removeAll { vetoPredicate(it.first) }
            borderline.removeAll { isPokemonRule(it.first) && vetoPredicate(it.first) }
        } else {
            val maxWdSpecific = WD_POKEMON_SPECIFIC_TAGS.maxOfOrNull { scores[it] ?: 0f } ?: 0f
            val wdPokeScore = scores["pokemon_(creature)"] ?: 0f
            if (wdPokeScore < 0.62f && maxWdSpecific < 0.48f) {
                matched.removeAll { it.first.id == "pokemon_(creature)" }
                borderline.removeAll { it.first.id == "pokemon_(creature)" }
            }
        }
    }

    private fun specificityBonus(definition: TagRule, furryContext: Boolean): Float {
        if (definition.id in GENERIC_FILLER_IDS) return -0.10f
        if (definition.isFurryDomain && furryContext) return 0.10f
        return when (definition.category) {
            "行为与癖好" -> 0.08f
            "身体与服装", "人物与兽人" -> 0.04f
            else -> 0f
        }
    }

    fun filenameTags(fileName: String): List<Pair<TagRule, Float>> {
        val name = fileName.lowercase()
        val result = mutableListOf<Pair<TagRule, Float>>()
        for (definition in defs) {
            if (definition.filenameKeywords.any { it.lowercase() in name }) {
                result += definition to 0.95f
            }
        }
        return result
    }

    companion object {
        const val WD14_THRESHOLD = 0.35f
        const val R18_THRESHOLD = 0.5f
        const val BORDERLINE_MARGIN = 0.12f
        const val FURRY_DOMAIN_BONUS = 0.06f

        val FURRY_PRIMARY_HINTS = setOf(
            "furry",
            "furry_male",
            "furry_female",
            "furry_with_non-furry",
            "werewolf",
            "bara",
        )

        val FURRY_SECONDARY_HINTS = setOf(
            "snout",
            "wolf_tail",
            "fox_tail",
            "shark_tail",
            "scales",
            "animal_ears",
            "sheath",
            "sheathed",
            "muscular_male",
            "collar",
            "leash",
        )

        val FURRY_JTP_HINTS = setOf(
            "anthro",
            "feral",
            "furry",
            "fur",
            "snout",
            "scalie",
            "canid",
            "felid",
            "digitigrade",
        )

        val ARBITRATION_JTP_HINTS = setOf(
            "male",
            "female",
            "male_only",
            "female_only",
            "breasts",
            "pussy",
            "pokemon",
            "pokemon_(species)",
            "wolf",
            "fox",
            "canid",
            "felid",
            "dragon",
            "lion",
            "tiger",
            "dog",
            "cat",
            "bear",
            "shark",
            "equine",
            "bovine",
        )

        val GENDER_AND_POKEMON_NO_BONUS_IDS = setOf(
            "1girl",
            "furry_female",
            "furry_male",
            "pokemon_(creature)",
            "copyright_pokemon",
        )

        val FEMALE_ARBITRATION_IDS = setOf(
            "1girl",
            "2girls",
            "3girls",
            "4girls",
            "5girls",
            "6+girls",
            "multiple_girls",
            "furry_female",
            "dark-skinned_female",
            "cat_girl",
            "fox_girl",
            "horse_girl",
            "demon_girl",
            "leopard_girl",
            "monster_girl",
            "magical_girl",
            "female_masturbation",
            "female_orgasm",
            "female_pubic_hair",
            "girl_on_top",
            "cowgirl_position",
        )

        val REAL_SPECIES_JTP_TAGS = setOf(
            "wolf", "fox", "canid", "felid", "dragon", "lion", "tiger",
            "dog", "cat", "bear", "shark", "equine", "bovine",
        )

        val WD_POKEMON_SPECIFIC_TAGS = setOf(
            "pikachu", "eevee", "lucario", "charizard", "mewtwo", "gardevoir", "lopunny", "pokeball",
        )

        val GENERIC_FILLER_IDS = setOf(
            "general",
            "looking_at_viewer",
            "simple_background",
            "white_background",
            "1girl",
            "1boy",
            "solo",
        )

        val BDSM_DERIVE_IDS = setOf(
            "bondage", "shibari", "handcuffs", "leash", "gag", "blindfold",
            "training", "petplay", "spanking", "nipple_clamps",
        )

        /** 词条自带的基础阈值；旧词库里缺省或为 0 时退回 WD14 默认值。 */
        fun defaultThreshold(rule: TagRule): Float =
            rule.threshold.takeIf { it > 0f } ?: WD14_THRESHOLD

        @Volatile
        private var cached: TagCatalog? = null

        fun cachedOrNull(): TagCatalog? = cached

        fun load(context: Context): TagCatalog {
            cached?.let { return it }
            synchronized(this) {
                cached?.let { return it }
                val text = context.assets.open("taxonomy.json").bufferedReader()
                    .use { it.readText() }
                return fromJson(text).also { cached = it }
            }
        }

        fun fromJson(text: String): TagCatalog {
            val clean = text.trimStart('\uFEFF')
            val array = JSONArray(clean)
            val defs = (0 until array.length()).map { index ->
                val obj = array.getJSONObject(index)
                val isChar = obj.optBoolean("character", false)
                val defaultType = if (isChar) "character" else "general"
                TagRule(
                    id = obj.getString("id"),
                    zh = obj.getString("zh"),
                    en = obj.optString("en").ifBlank { obj.getString("id") },
                    category = obj.optString("category", ""),
                    rules = readGroups(obj.optJSONArray("rules")),
                    threshold = obj.optDouble("threshold", WD14_THRESHOLD.toDouble()).toFloat(),
                    excludeTags = readGroups(obj.optJSONArray("exclude_tags")),
                    excludeThreshold = obj.optDouble("exclude_threshold", 0.4).toFloat(),
                    filenameKeywords = readStrings(obj.optJSONArray("filename_keywords")),
                    isCharacter = isChar,
                    isFurryDomain = obj.optBoolean("furry_domain", false),
                    jtpRules = readGroups(obj.optJSONArray("jtp_rules")),
                    tagType = obj.optString("tag_type", defaultType).ifBlank { defaultType },
                )
            }
            return TagCatalog(defs)
        }

        private fun readGroups(array: JSONArray?): List<List<String>> {
            if (array == null) return emptyList()
            return (0 until array.length()).map { index ->
                readStrings(array.optJSONArray(index))
            }
        }

        private fun readStrings(array: JSONArray?): List<String> {
            if (array == null) return emptyList()
            return (0 until array.length()).mapNotNull { index ->
                array.optString(index).takeIf { it.isNotBlank() }
            }
        }
    }
}
