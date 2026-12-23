package com.pictag.app.data

import android.content.Context
import org.json.JSONArray

/** e621-compatible numeric tag categories: 0 general, 3 copyright, 4 character, 5 species. */
enum class TagCategory(val code: Int, val e621Name: String, val zh: String) {
    GENERAL(0, "general", "通用"),
    COPYRIGHT(3, "copyright", "作品"),
    CHARACTER(4, "character", "角色"),
    SPECIES(5, "species", "物种");

    companion object {
        fun fromCode(code: Int): TagCategory = entries.firstOrNull { it.code == code } ?: GENERAL
        fun fromLegacy(type: String): TagCategory = when (type) {
            "copyright" -> COPYRIGHT
            "character" -> CHARACTER
            "species" -> SPECIES
            else -> GENERAL
        }

        private val FORM_ONLY = setOf("furry", "e621_anthro", "e621_feral", "e621_humanoid", "taur", "centaur")
        private val FEATURE_SUFFIXES = listOf(
            "_tail", "_wings", "_wing", "_horns", "_horn", "_ears", "_paws", "_paw",
            "_claws", "_claw", "_fur", "_trim", "_print",
        )
        private val NON_SPECIES_PARTS = setOf(
            "male", "female", "ambiguous", "andromorph", "gynomorph", "herm", "intersex",
            "duo", "trio", "group", "focus", "nudity", "clothed", "athletic", "dominant",
        )
        private val NON_SPECIES_WORDS = setOf("fingering", "rimming", "penetration", "macro", "sexual")
        private val SPECIES_WHITELIST = setOf("clothed_pokemon")

        /** taxonomy.json marks gender/action/body-part compounds as `species`; only creature-kind ids stay in 5. */
        fun isCreatureKind(id: String): Boolean {
            if (id in FORM_ONLY || id in SPECIES_WHITELIST) return true
            val base = id.removePrefix("e621_")
            if (FEATURE_SUFFIXES.any { base.endsWith(it) } || base in setOf("tail", "wings", "horns", "fur_trim")) return false
            if (base.startsWith("furry_with_")) return false
            val tokens = base.split('_', '/')
            return tokens.none { it in NON_SPECIES_PARTS || it in NON_SPECIES_WORDS }
        }

        fun resolve(tagType: String, id: String): TagCategory {
            val legacy = fromLegacy(tagType)
            if (legacy != SPECIES) return legacy
            return if (isCreatureKind(id)) SPECIES else GENERAL
        }
    }
}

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
    val work: String = "",
    val pokemonSpecies: Boolean = false,
    /** e621-compatible numeric category: 0 general / 3 copyright / 4 character / 5 species. */
    val tagCategory: Int = TagCategory.resolve(tagType, id).code,
)

data class TagMapOutput(
    val matched: List<Pair<TagRule, Float>>,
    val borderline: List<Pair<TagRule, Float>>,
)

class TagCatalog internal constructor(val defs: List<TagRule>) {
    val byId: Map<String, TagRule> = defs.associateBy { it.id }

    // A historical ambiguous label remains searchable. It cannot identify a single rule for editing.
    private val collisions = defs.groupingBy { it.zh }.eachCount().filterValues { it > 1 }.keys
    fun labelFor(rule: TagRule): String = when {
        rule.zh !in collisions -> rule.zh
        rule.id == "blindfold" -> "遮眼布"
        rule.id == "eyepatch" -> "单眼眼罩"
        else -> "${rule.zh} · ${rule.id}"
    }
    val rulesByZh: Map<String, List<TagRule>> = defs.groupBy(::labelFor)
    val byZh: Map<String, TagRule> = rulesByZh.filterValues { it.size == 1 }.mapValues { it.value.single() }
    val idByZh: Map<String, String> = byZh.mapValues { it.value.id }
    val zhNames: List<String> = defs.map(::labelFor)

    /** 中文名 -> 英文原词，用于在标签菜单里显示副标题。 */
    val enByZh: Map<String, String> = byZh
        .filterValues { it.en.isNotBlank() && it.en != it.zh }
        .mapValues { (_, rule) ->
            listOf(rule.work, rule.en.replace('_', ' ')).filter(String::isNotBlank).joinToString(" · ")
        }
    val tagGroups: List<Pair<String, List<String>>> = defs
        .groupBy { it.category.ifBlank { "其他" } }
        .map { (category, definitions) -> category to definitions.map(::labelFor) }

    private var dictionary: ConceptDictionary? = null

    private val searchIndex: List<PinyinSearch.IndexedTag> by lazy {
        PinyinSearch.index(defs)
    }

    fun search(query: String, limit: Int = 60): List<TagRule> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return defs.take(limit)
        val equivalent = dictionary?.searchTerm(trimmed)?.ids.orEmpty()
        val direct = equivalent.mapNotNull(byId::get)
        return (direct.asSequence() + searchIndex.asSequence()
            .filter { PinyinSearch.matches(it, trimmed) }
            .sortedByDescending { PinyinSearch.scoreMatch(it, trimmed) }
            .map { it.rule })
            .distinctBy { it.id }
            .take(limit)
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

    // A conjunction scores at its minimum. If its first term is below the absolute
    // floor, the whole alternative is impossible. BitSet preserves taxonomy order.
    private val candidates by lazy {
        val lookup = HashMap<String, MutableList<Int>>()
        defs.forEachIndexed { i, rule ->
            for (group in rule.rules + rule.jtpRules) {
                val first = group.firstOrNull() ?: continue
                lookup.getOrPut(first) { ArrayList() }.add(i)
            }
        }
        lookup.mapValues { it.value.toIntArray() }
    }
    private val positions by lazy { defs.indices.associateBy { defs[it].id } }

    fun mapScoresDetailed(
        scores: Map<String, Float>,
        thresholdOverrides: Map<String, Float> = emptyMap(),
        profile: TaggingProfile = TaggingProfile.AUTO,
        sensitivity: TaggingSensitivity = TaggingSensitivity.BALANCED,
        includeCharacterTags: Boolean = false,
        jtpScores: Map<String, Float> = emptyMap(),
        maxTags: Int = sensitivity.maxTags,
        actions: Map<String, ActionScore> = emptyMap(),
        domain: RoutedRating.Domain? = null,
    ): TagMapOutput {
        val subjects = SubjectPolicy.Evidence(scores, jtpScores, domain)
        val furryContext = domain != RoutedRating.Domain.PHOTO && domain != RoutedRating.Domain.OTHER && when (profile) {
            TaggingProfile.FURRY -> true
            TaggingProfile.ANIME -> false
            TaggingProfile.AUTO -> subjects.confirmed || (domain == null && isFurryContext(scores))
        }
        val matched = mutableListOf<Pair<TagRule, Float>>()
        val borderline = mutableListOf<Pair<TagRule, Float>>()
        val eligible = java.util.BitSet(defs.size)
        val lookup = candidates
        fun collect(source: Map<String, Float>) {
            for ((key, value) in source) if (value >= 0.10f) lookup[key]?.forEach { eligible.set(it) }
        }
        collect(scores)
        collect(jtpScores)
        for (id in actions.keys) positions[id]?.let { eligible.set(it) }
        var index = eligible.nextSetBit(0)
        while (index >= 0) {
            val definition = defs[index]
            index = eligible.nextSetBit(index + 1)
            if (!subjects.accepts(definition)) continue
            val specialist = actions[definition.id]
            if (definition.isCharacter && !includeCharacterTags && definition.id !in thresholdOverrides) {
                continue
            }
            val wdBest = bestScore(definition.rules, scores)
            val jtpRaw = bestScore(definition.jtpRules, jtpScores)
            // hotfix.14: the e621 helper head fires on blank input. For labels that describe
            // what the subject is (species/gender/headcount/fur) it may only refine a label
            // that WD evidence already supports, or that belongs to a confirmed furry subject.
            // Ordinary detail/action labels keep the old jtp behaviour.
            val jtpBest = if (jtpRaw >= 0.10f &&
                (wdBest >= 0.10f || subjects.confirmed ||
                    !SubjectPolicy.identityLabel(definition))
            ) {
                subjects.jtpScore(definition, jtpRaw)
            } else {
                0f
            }
            // Overrides start at 0.10, borderline at 0.15 and agreement requires two scores >= 0.18.
            if (specialist == null && wdBest < 0.10f && jtpBest < 0.10f) continue
            // A zero threshold would make a missing WD/JTP score (0) satisfy the
            // rule, tagging every item. Keep sane defaults even if an older
            // taxonomy asset left the field empty/zero.
            val rawBase = defaultThreshold(definition)
            val threshold = thresholdOverrides[definition.id]?.coerceIn(0.10f, 0.95f)
                ?: specialist?.threshold
                ?: run {
                    var adjusted = rawBase + sensitivity.thresholdDelta
                    if (furryContext) {
                        val suppressFurryBonus = definition.id in GENDER_AND_POKEMON_NO_BONUS_IDS ||
                            definition.pokemonSpecies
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

            val best = specialist?.probability ?: when {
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
        matched.removeAll { (rule, _) ->
            val canonical = ActionRules.duplicateIds[rule.id]
            canonical != null && canonical in matchedIds && rule.id !in thresholdOverrides
        }
        if ("bdsm" !in matchedIds && "bdsm" !in thresholdOverrides && "bdsm" !in actions) {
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
            matched = FrameEvidence.resolve(matched.distinctBy { it.first.id }),
            borderline = borderline.filter { it.first.id !in matchedIds }.distinctBy { it.first.id },
        )
    }

    private fun bestScore(alternatives: List<List<String>>, scores: Map<String, Float>): Float {
        if (alternatives.isEmpty() || scores.isEmpty()) return 0f
        var best = 0f
        for (keys in alternatives) {
            if (keys.isEmpty()) continue
            var candidate = scores[keys[0]] ?: 0f
            for (i in 1 until keys.size) {
                if (candidate <= best) break
                candidate = minOf(candidate, scores[keys[i]] ?: 0f)
            }
            if (candidate > best) best = candidate
        }
        return best
    }

    private fun isFurryContext(scores: Map<String, Float>): Boolean {
        if (FURRY_PRIMARY_HINTS.any { (scores[it] ?: 0f) >= 0.14f }) return true
        val secondaryHits = FURRY_SECONDARY_HINTS.count { (scores[it] ?: 0f) >= 0.22f }
        return secondaryHits >= 2
    }

    private fun isPokemonRule(rule: TagRule): Boolean =
        rule.id == "pokemon_(creature)" || rule.id == "copyright_pokemon" || rule.pokemonSpecies

    private fun applyGenderAndPokemonArbitration(
        matched: MutableList<Pair<TagRule, Float>>,
        borderline: MutableList<Pair<TagRule, Float>>,
        scores: Map<String, Float>,
        jtpScores: Map<String, Float>,
    ) {
        // The legacy "only" labels are mutually exclusive. Generic male/female scores
        // do not have that meaning and must not veto a WD label or an activity.
        val onlyMale = (jtpScores["male_only"] ?: 0f) >= 0.75f
        val onlyFemale = (jtpScores["female_only"] ?: 0f) >= 0.75f
        if (onlyMale != onlyFemale) {
            val contradicted = if (onlyMale) SubjectPolicy.femaleIds else SubjectPolicy.maleIds
            matched.removeAll { it.first.id in contradicted }
            borderline.removeAll { it.first.id in contradicted }
        }

        // 2. Non-Pokemon Copyright/Species Veto (#8)
        if (jtpScores.isNotEmpty()) {
            val jtpPokeCopy = jtpScores["pokemon"] ?: 0f
            val jtpPokeSp = jtpScores["pokemon_(species)"] ?: 0f
            val realSpeciesMax = REAL_SPECIES_JTP_TAGS.maxOfOrNull { jtpScores[it] ?: 0f } ?: 0f
            val maxSpecificPokeJtp = matched
                .asSequence()
                .filter { it.first.id.startsWith("e621_") && it.first.pokemonSpecies }
                .flatMap { it.first.jtpRules.asSequence().flatten() }
                .maxOfOrNull { jtpScores[it] ?: 0f } ?: 0f

            val keepUmbrellaPokemon = (jtpPokeCopy >= 0.55f || jtpPokeSp >= 0.55f || maxSpecificPokeJtp >= 0.62f) &&
                !(realSpeciesMax >= 0.65f && jtpPokeCopy < 0.45f)
            val speciesMin = if (realSpeciesMax >= 0.70f && jtpPokeCopy < 0.35f) 0.72f else 0.58f

            val vetoPredicate: (TagRule) -> Boolean = { rule ->
                when {
                    rule.id == "pokemon_(creature)" || rule.id == "copyright_pokemon" -> !keepUmbrellaPokemon
                    rule.id.startsWith("e621_") && rule.pokemonSpecies -> {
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

    private val filenameRules = defs.filter { it.filenameKeywords.isNotEmpty() }.map { definition ->
        definition to definition.filenameKeywords.map { it.lowercase() }
    }

    fun filenameTags(fileName: String): List<Pair<TagRule, Float>> {
        val name = fileName.lowercase()
        val result = mutableListOf<Pair<TagRule, Float>>()
        for ((definition, keywords) in filenameRules) {
            if (keywords.any { it in name }) {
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
            "bondage", "shibari", "breast_bondage", "ribbon_bondage",
            "petplay", "spanking", "nipple_clamps",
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
                return fromJson(text).also {
                    it.dictionary = ConceptDictionary.load(context, it)
                    cached = it
                }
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
                    work = obj.optString("work"),
                    pokemonSpecies = obj.optBoolean("pokemon_species", obj.getString("zh").endsWith("（宝可梦）")),
                    tagType = obj.optString("tag_type", defaultType).ifBlank { defaultType },
                    tagCategory = obj.optInt(
                        "tag_category",
                        TagCategory.resolve(
                            obj.optString("tag_type", defaultType).ifBlank { defaultType },
                            obj.getString("id"),
                        ).code,
                    ),
                ).let(ActionRules::connect)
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
