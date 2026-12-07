package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.PinyinSearch
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.TaggingProfile
import com.pictag.app.data.TaggingSensitivity
import com.pictag.app.ui.TagVisualKind
import com.pictag.app.ui.resolveTagVisualKind
import com.pictag.app.ui.tagPillPaletteFor
import com.pictag.app.ui.viewerTagOverlayColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TagCatalogAndPinyinTest {
    private val sampleJson = """
        [
          {
            "id": "white_pantyhose",
            "zh": "白丝",
            "en": "white_pantyhose",
            "category": "身体与服装",
            "rules": [["white_pantyhose"]],
            "threshold": 0.35,
            "exclude_tags": [["leggings"]],
            "exclude_threshold": 0.4,
            "filename_keywords": ["白丝"]
          },
          {
            "id": "bondage",
            "zh": "束缚",
            "en": "bondage",
            "category": "行为与癖好",
            "rules": [["bondage"]],
            "threshold": 0.40,
            "exclude_tags": [],
            "exclude_threshold": 0.4,
            "filename_keywords": []
          },
          {
            "id": "bdsm",
            "zh": "BDSM",
            "en": "bdsm",
            "category": "行为与癖好",
            "rules": [["bdsm"]],
            "threshold": 0.45,
            "exclude_tags": [],
            "exclude_threshold": 0.4,
            "filename_keywords": []
          }
        ]
    """.trimIndent()

    /**
     * Mirrors the v1.0.2 taxonomy shape: furry-domain flags, a character entry at
     * the raised 0.78 base threshold, the white_pantyhose furry exclusions, and
     * two entries that share one Chinese name.
     */
    private val domainJson = """
        [
          {
            "id": "furry",
            "zh": "兽人",
            "en": "furry",
            "category": "人物与兽人",
            "rules": [["furry"]],
            "threshold": 0.25,
            "furry_domain": true
          },
          {
            "id": "pawpads",
            "zh": "肉垫",
            "en": "pawpads",
            "category": "身体与服装",
            "rules": [["pawpads"]],
            "threshold": 0.35,
            "furry_domain": true
          },
          {
            "id": "glasses",
            "zh": "眼镜",
            "en": "glasses",
            "category": "身体与服装",
            "rules": [["glasses"]],
            "threshold": 0.35
          },
          {
            "id": "hatsune_miku",
            "zh": "初音未来",
            "en": "hatsune miku",
            "category": "动漫角色",
            "rules": [["hatsune_miku"]],
            "threshold": 0.78,
            "character": true
          },
          {
            "id": "white_pantyhose",
            "zh": "白丝",
            "en": "white pantyhose",
            "category": "身体与服装",
            "rules": [["white_pantyhose"]],
            "exclude_tags": [
              ["leggings"], ["sportswear", "pants"],
              ["furry"], ["fur_trim"], ["furry_male"], ["furry_female"], ["animal_ear_fluff"]
            ],
            "exclude_threshold": 0.22
          },
          {
            "id": "orc",
            "zh": "兽人",
            "en": "orc",
            "category": "人物与兽人",
            "rules": [["orc"]],
            "threshold": 0.35
          }
        ]
    """.trimIndent()

    private fun matchedIds(
        catalog: TagCatalog,
        scores: Map<String, Float>,
        profile: TaggingProfile = TaggingProfile.AUTO,
        sensitivity: TaggingSensitivity = TaggingSensitivity.BALANCED,
        includeCharacterTags: Boolean = false,
        thresholdOverrides: Map<String, Float> = emptyMap(),
    ): Set<String> = catalog.mapScores(
        scores = scores,
        thresholdOverrides = thresholdOverrides,
        profile = profile,
        sensitivity = sensitivity,
        includeCharacterTags = includeCharacterTags,
    ).map { it.first.id }.toSet()

    @Test
    fun exclusionRulesSuppressMatch() {
        val catalog = TagCatalog.fromJson(sampleJson)
        val matched = catalog.mapScores(
            mapOf("white_pantyhose" to 0.90f, "leggings" to 0.50f),
        )
        assertTrue(matched.none { it.first.id == "white_pantyhose" })
    }

    @Test
    fun thresholdOverridesControlMatching() {
        val catalog = TagCatalog.fromJson(sampleJson)
        val scores = mapOf("white_pantyhose" to 0.28f)
        assertTrue(catalog.mapScores(scores).isEmpty())

        val lowered = catalog.mapScores(scores, thresholdOverrides = mapOf("white_pantyhose" to 0.25f))
        assertEquals(listOf("white_pantyhose"), lowered.map { it.first.id })
    }

    @Test
    fun borderlineCandidatesCapturedNearThreshold() {
        val catalog = TagCatalog.fromJson(sampleJson)
        val output = catalog.mapScoresDetailed(mapOf("white_pantyhose" to 0.28f))
        assertTrue(output.matched.isEmpty())
        assertEquals(listOf("white_pantyhose"), output.borderline.map { it.first.id })
    }

    @Test
    fun bdsmDerivedAutomaticallyFromSubtag() {
        val catalog = TagCatalog.fromJson(sampleJson)
        val matched = catalog.mapScores(mapOf("bondage" to 0.72f))
        val ids = matched.map { it.first.id }.toSet()
        assertTrue("bondage" in ids)
        assertTrue("bdsm" in ids)
    }

    @Test
    fun searchSupportsEnglishAndSubstring() {
        val catalog = TagCatalog.fromJson(sampleJson)
        val byEn = catalog.search("pantyhose")
        assertEquals(listOf("white_pantyhose"), byEn.map { it.id })
        val byZh = catalog.search("束缚")
        assertEquals(listOf("bondage"), byZh.map { it.id })
        assertFalse(PinyinSearch.toPinyinKeys("white pantyhose").first.isBlank())
    }

    @Test
    fun furryProfileLowersFurryDomainThresholdOnly() {
        val catalog = TagCatalog.fromJson(domainJson)
        // 0.31 sits between the calibrated furry threshold (0.35 - 0.06) and the base 0.35.
        val scores = mapOf("pawpads" to 0.31f, "glasses" to 0.31f)

        assertTrue(matchedIds(catalog, scores, TaggingProfile.ANIME).isEmpty())

        val furry = matchedIds(catalog, scores, TaggingProfile.FURRY)
        assertTrue("furry-domain tag should match under FURRY", "pawpads" in furry)
        assertFalse("non-domain tag keeps its base threshold", "glasses" in furry)
    }

    @Test
    fun autoProfileEnablesFurryCalibrationOnlyWhenFurryFeaturesPresent() {
        val catalog = TagCatalog.fromJson(domainJson)

        // No furry evidence: AUTO behaves like the generic thresholds.
        assertFalse("pawpads" in matchedIds(catalog, mapOf("pawpads" to 0.31f)))

        // One primary hint (furry >= 0.14) is enough.
        val withPrimary = matchedIds(catalog, mapOf("pawpads" to 0.31f, "furry" to 0.20f))
        assertTrue("pawpads" in withPrimary)
        // The furry tag itself is furry-domain too: 0.25 - 0.06 = 0.19 <= 0.20.
        assertTrue("furry" in withPrimary)

        // A single secondary hint is not enough, two are.
        assertFalse(
            "pawpads" in matchedIds(catalog, mapOf("pawpads" to 0.31f, "snout" to 0.30f)),
        )
        assertTrue(
            "pawpads" in matchedIds(
                catalog,
                mapOf("pawpads" to 0.31f, "snout" to 0.30f, "fox_tail" to 0.30f),
            ),
        )

        // ANIME pins the generic thresholds even when furry features are present.
        assertFalse(
            "pawpads" in matchedIds(
                catalog,
                mapOf("pawpads" to 0.31f, "furry" to 0.90f),
                TaggingProfile.ANIME,
            ),
        )
    }

    @Test
    fun characterTagsHiddenByDefaultAndHarderToHitOnFurryImages() {
        val catalog = TagCatalog.fromJson(domainJson)
        val confident = mapOf("hatsune_miku" to 0.95f)

        val hidden = catalog.mapScoresDetailed(confident)
        assertTrue(hidden.matched.none { it.first.isCharacter })
        assertTrue(hidden.borderline.none { it.first.isCharacter })

        assertEquals(
            setOf("hatsune_miku"),
            matchedIds(catalog, confident, includeCharacterTags = true),
        )

        // 0.82 clears the 0.78 base but not the furry-context 0.78 + 0.08.
        val borderlineScore = mapOf("hatsune_miku" to 0.82f)
        assertTrue(
            "hatsune_miku" in matchedIds(
                catalog, borderlineScore, TaggingProfile.ANIME, includeCharacterTags = true,
            ),
        )
        assertFalse(
            "hatsune_miku" in matchedIds(
                catalog, borderlineScore, TaggingProfile.FURRY, includeCharacterTags = true,
            ),
        )

        // An explicit per-tag threshold is the user opting that character back in.
        assertTrue(
            "hatsune_miku" in matchedIds(
                catalog, confident, thresholdOverrides = mapOf("hatsune_miku" to 0.80f),
            ),
        )
    }

    @Test
    fun sensitivityShiftsThresholds() {
        val catalog = TagCatalog.fromJson(domainJson)

        // STRICT: 0.35 + 0.06
        val justAboveBase = mapOf("glasses" to 0.38f)
        assertTrue("glasses" in matchedIds(catalog, justAboveBase, TaggingProfile.ANIME))
        assertFalse(
            "glasses" in matchedIds(
                catalog, justAboveBase, TaggingProfile.ANIME, TaggingSensitivity.STRICT,
            ),
        )

        // RECALL: 0.35 - 0.05
        val justBelowBase = mapOf("glasses" to 0.32f)
        assertFalse("glasses" in matchedIds(catalog, justBelowBase, TaggingProfile.ANIME))
        assertTrue(
            "glasses" in matchedIds(
                catalog, justBelowBase, TaggingProfile.ANIME, TaggingSensitivity.RECALL,
            ),
        )

        // A per-tag override wins over the sensitivity shift.
        assertTrue(
            "glasses" in matchedIds(
                catalog,
                justAboveBase,
                TaggingProfile.ANIME,
                TaggingSensitivity.STRICT,
                thresholdOverrides = mapOf("glasses" to 0.36f),
            ),
        )
    }

    @Test
    fun sensitivityCapsTagCount() {
        val many = (1..40).joinToString(prefix = "[", postfix = "]") { index ->
            """{"id":"tag_$index","zh":"标签$index","en":"tag $index","category":"通用",""" +
                """"rules":[["tag_$index"]],"threshold":0.35}"""
        }
        val catalog = TagCatalog.fromJson(many)
        val scores = (1..40).associate { "tag_$it" to 0.90f }

        TaggingSensitivity.entries.forEach { sensitivity ->
            val matched = catalog.mapScores(
                scores,
                profile = TaggingProfile.ANIME,
                sensitivity = sensitivity,
            )
            assertEquals(sensitivity.name, sensitivity.maxTags, matched.size)
        }
        assertTrue(TaggingSensitivity.STRICT.maxTags < TaggingSensitivity.BALANCED.maxTags)
        assertTrue(TaggingSensitivity.BALANCED.maxTags < TaggingSensitivity.RECALL.maxTags)
    }

    @Test
    fun whitePantyhoseExcludedByFurryFeatures() {
        val catalog = TagCatalog.fromJson(domainJson)

        assertTrue(
            "white_pantyhose" in matchedIds(
                catalog, mapOf("white_pantyhose" to 0.90f), TaggingProfile.ANIME,
            ),
        )
        // Below the 0.22 exclusion threshold the furry hint does not veto it.
        assertTrue(
            "white_pantyhose" in matchedIds(
                catalog,
                mapOf("white_pantyhose" to 0.90f, "furry" to 0.10f),
                TaggingProfile.ANIME,
            ),
        )
        listOf("furry", "fur_trim", "furry_male", "furry_female", "animal_ear_fluff").forEach { hint ->
            TaggingProfile.entries.forEach { profile ->
                val ids = matchedIds(
                    catalog,
                    mapOf("white_pantyhose" to 0.90f, hint to 0.30f),
                    profile,
                )
                assertFalse("$hint under $profile should veto 白丝", "white_pantyhose" in ids)
            }
        }
    }

    @Test
    fun sharedChineseNamesAreGroupedAndResolveToFirstEntry() {
        val catalog = TagCatalog.fromJson(domainJson)
        assertEquals(listOf("furry", "orc"), catalog.rulesByZh["兽人"]?.map { it.id })
        assertEquals("furry", catalog.idByZh["兽人"])
        assertEquals("furry", catalog.byZh["兽人"]?.id)
        assertEquals("furry", catalog.enByZh["兽人"])
        assertEquals(0.35f, TagCatalog.defaultThreshold(catalog.byId.getValue("white_pantyhose")), 0f)
        assertEquals(0.25f, TagCatalog.defaultThreshold(catalog.byId.getValue("furry")), 0f)
    }

    /** Guards the calibration that ships in assets/taxonomy.json itself. */
    @Test
    fun bundledTaxonomyCarriesV102Calibration() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val text = context.assets.open("taxonomy.json").bufferedReader().use { it.readText() }
        val catalog = TagCatalog.fromJson(text)

        val characters = catalog.defs.filter { it.isCharacter }
        assertTrue("character entries should be flagged", characters.size > 2000)
        assertTrue(characters.all { it.threshold >= 0.78f })
        assertTrue("furry-domain entries should be flagged", catalog.defs.count { it.isFurryDomain } > 100)
        assertTrue("furry itself is a furry-domain tag", catalog.byId.getValue("furry").isFurryDomain)

        val pantyhose = catalog.byId["white_pantyhose"]
        assertNotNull(pantyhose)
        listOf("furry", "fur_trim", "furry_male", "furry_female", "animal_ear_fluff").forEach { hint ->
            val ids = matchedIds(catalog, mapOf("white_pantyhose" to 0.90f, hint to 0.30f))
            assertFalse("$hint should veto 白丝 in the bundled taxonomy", "white_pantyhose" in ids)
        }

        val sampleCharacter = characters.first { it.rules.isNotEmpty() }
        val characterScores = sampleCharacter.rules.first().associateWith { 0.99f }
        assertFalse(sampleCharacter.id in matchedIds(catalog, characterScores))
        assertTrue(sampleCharacter.id in matchedIds(catalog, characterScores, includeCharacterTags = true))
    }

    @Test
    fun bundledTaxonomyV2FusesJtp3AndExcludesUnderageTags() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val text = context.assets.open("taxonomy.json").bufferedReader().use { it.readText() }
        val catalog = TagCatalog.fromJson(text)

        assertTrue("v2 taxonomy should exceed 12,000 entries", catalog.defs.size >= 12_000)
        assertTrue("at least 1500 entries should carry jtp_rules", catalog.defs.count { it.jtpRules.isNotEmpty() } >= 1500)

        val forbiddenUnderage = setOf("loli", "shota", "cub", "toddlercon", "lolicon", "shotacon", "underage", "young", "child", "toddler")
        catalog.defs.forEach { rule ->
            if (rule.rules.isEmpty()) {
                assertFalse("Forbidden new e621 id ${rule.id}", rule.id in forbiddenUnderage)
            }
            rule.jtpRules.forEach { group ->
                group.forEach { tag ->
                    assertFalse("Forbidden jtp tag $tag in ${rule.id}", tag in forbiddenUnderage)
                }
            }
        }

        // Pure JTP-3 furry context + dual-model agreement boosts furry match without WD score
        val jtpOnly = catalog.mapScores(
            scores = emptyMap(),
            jtpScores = mapOf("anthro" to 0.72f, "wolf" to 0.68f),
            profile = TaggingProfile.AUTO,
        ).map { it.first.id }
        assertTrue("JTP-3 scores should activate furry taxonomy tags", jtpOnly.isNotEmpty())
    }

    @Test
    fun bundledTaxonomyV3IsPureChineseAndCarriesE621Types() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val text = context.assets.open("taxonomy.json").bufferedReader().use { it.readText() }
        val catalog = TagCatalog.fromJson(text)

        val asciiRegex = Regex("[A-Za-z]")
        val leaks = catalog.defs.filter { asciiRegex.containsMatchIn(it.zh) }
        assertTrue(
            "All v3 taxonomy zh labels must have zero ASCII letters, found: ${leaks.take(5).map { it.id to it.zh }}",
            leaks.isEmpty(),
        )

        val characterRules = catalog.defs.filter { it.tagType == "character" }
        assertTrue("Expected > 2000 character rules", characterRules.size > 2000)
        assertTrue(
            "Every character rule must use （来自《...》里的角色） or （角色） suffix",
            characterRules.all { it.zh.endsWith("里的角色）") || it.zh.endsWith("（角色）") },
        )

        val copyrightRules = catalog.defs.filter { it.tagType == "copyright" }
        assertTrue("Expected >= 30 copyright rules", copyrightRules.size >= 30)
        assertTrue(
            "Every copyright rule must end with （作品名）",
            copyrightRules.all { it.zh.endsWith("（作品名）") },
        )

        val speciesRules = catalog.defs.filter { it.tagType == "species" }
        assertTrue("Expected >= 300 species rules, got ${speciesRules.size}", speciesRules.size >= 300)

        val gifRule = catalog.byId["animated_gif"]
        assertNotNull("Expected animated_gif tag in bundled taxonomy", gifRule)
        assertEquals("动图", gifRule!!.zh)
        assertTrue("Expected animated in JTP rules", gifRule.jtpRules.flatten().contains("animated"))
        assertTrue(catalog.filenameTags("happy_loop.gif").any { it.first.zh == "动图" })
    }

    @Test
    fun tagPillColorsHighlightOnlyCharacterAndCopyrightNotSpecies() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val text = context.assets.open("taxonomy.json").bufferedReader().use { it.readText() }
        val catalog = TagCatalog.fromJson(text)

        val charKind = resolveTagVisualKind("蕾米莉亚·斯卡蕾特（来自《东方幻想乡》里的角色）", catalog)
        assertEquals(TagVisualKind.CHARACTER, charKind)
        assertNotNull(tagPillPaletteFor(charKind, isDark = true))
        assertNotNull(tagPillPaletteFor(charKind, isDark = false))
        assertNotNull(viewerTagOverlayColors(charKind))

        val copyrightKind = resolveTagVisualKind("东方幻想乡（作品名）", catalog)
        assertEquals(TagVisualKind.COPYRIGHT, copyrightKind)
        assertNotNull(tagPillPaletteFor(copyrightKind, isDark = true))
        assertNotNull(tagPillPaletteFor(copyrightKind, isDark = false))
        assertNotNull(viewerTagOverlayColors(copyrightKind))

        val speciesKind = resolveTagVisualKind("路卡利欧（宝可梦）", catalog)
        assertEquals(TagVisualKind.SPECIES, speciesKind)
        assertNull(tagPillPaletteFor(speciesKind, isDark = true))
        assertNull(tagPillPaletteFor(speciesKind, isDark = false))
        assertNull(viewerTagOverlayColors(speciesKind))

        val catalogSpeciesRule = catalog.defs.first { it.tagType == "species" }
        assertEquals(TagVisualKind.SPECIES, resolveTagVisualKind(catalogSpeciesRule.zh, catalog))
        assertNull(tagPillPaletteFor(TagVisualKind.SPECIES, isDark = true))
        assertNull(tagPillPaletteFor(TagVisualKind.SPECIES, isDark = false))
        assertNull(viewerTagOverlayColors(TagVisualKind.SPECIES))
    }

    @Test
    fun customMaxTagsCapsOutputFrom1To34() {
        val many = (1..40).joinToString(prefix = "[", postfix = "]") { index ->
            """{"id":"tag_$index","zh":"标签$index","en":"tag $index","category":"通用",""" +
                """"rules":[["tag_$index"]],"threshold":0.35}"""
        }
        val catalog = TagCatalog.fromJson(many)
        val scores = (1..40).associate { "tag_$it" to 0.90f }

        assertEquals(
            1,
            catalog.mapScores(
                scores,
                profile = TaggingProfile.ANIME,
                sensitivity = TaggingSensitivity.BALANCED,
                maxTags = 1,
            ).size,
        )
        assertEquals(
            8,
            catalog.mapScores(
                scores,
                profile = TaggingProfile.ANIME,
                sensitivity = TaggingSensitivity.RECALL,
                maxTags = 8,
            ).size,
        )
        assertEquals(
            34,
            catalog.mapScores(
                scores,
                profile = TaggingProfile.ANIME,
                sensitivity = TaggingSensitivity.STRICT,
                maxTags = 34,
            ).size,
        )
    }

    @Test
    fun bundledTaxonomyCalibrationPreventsTkMaleGirlAndFalsePokemon() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val text = context.assets.open("taxonomy.json").bufferedReader().use { it.readText() }
        val catalog = TagCatalog.fromJson(text)

        // #6: "tk" removed from foot_tickling filename keywords
        assertFalse(catalog.filenameTags("sketch_tk_final.png").any { it.first.id == "foot_tickling" })
        assertTrue(catalog.filenameTags("foot tickle art.png").any { it.first.id == "foot_tickling" })

        // #7: Strong male furry signals suppress spurious 1girl / furry_female
        val maleFurryMatched = catalog.mapScores(
            scores = mapOf(
                "furry_male" to 0.75f,
                "furry" to 0.80f,
                "1girl" to 0.56f,
                "furry_female" to 0.34f,
            ),
            jtpScores = mapOf(
                "male_only" to 0.85f,
                "male" to 0.90f,
                "anthro" to 0.88f,
                "female" to 0.10f,
            ),
            profile = TaggingProfile.AUTO,
        ).map { it.first.id }.toSet()
        assertFalse("Strong male JTP should veto 1girl", "1girl" in maleFurryMatched)
        assertFalse("Strong male JTP should veto furry_female", "furry_female" in maleFurryMatched)

        // #8: Wolf furry with borderline WD pokemon score and no real Pokemon signal is vetoed
        val nonPokemonWolf = catalog.mapScores(
            scores = mapOf(
                "furry" to 0.78f,
                "furry_male" to 0.70f,
                "pokemon_(creature)" to 0.42f,
            ),
            jtpScores = mapOf(
                "anthro" to 0.88f,
                "wolf" to 0.82f,
                "male" to 0.85f,
                "male_only" to 0.80f,
                "zoroark" to 0.48f,
            ),
            profile = TaggingProfile.AUTO,
        ).map { it.first.id }.toSet()
        assertFalse("pokemon_(creature) should be vetoed for regular wolf furry", "pokemon_(creature)" in nonPokemonWolf)
        assertFalse("e621_zoroark should be vetoed below raised threshold", "e621_zoroark" in nonPokemonWolf)

        // Genuine Pokemon art passes cleanly
        val realPikachu = catalog.mapScores(
            scores = mapOf("pikachu" to 0.86f, "pokemon_(creature)" to 0.76f),
            jtpScores = mapOf("pikachu" to 0.90f, "pokemon" to 0.82f),
            profile = TaggingProfile.AUTO,
        ).map { it.first.id }.toSet()
        assertTrue("Real Pokemon art must keep copyright_pokemon", "copyright_pokemon" in realPikachu || "pokemon_(creature)" in realPikachu)
    }
}
