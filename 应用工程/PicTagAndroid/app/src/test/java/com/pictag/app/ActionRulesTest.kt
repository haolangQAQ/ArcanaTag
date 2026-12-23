package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.ActionRules
import com.pictag.app.data.ConceptDictionary
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.WdVocabulary
import com.pictag.app.data.FrameEvidence
import com.pictag.app.data.TimedConcept
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ActionRulesTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val catalog get() = TagCatalog.load(context)

    @Test fun dualTaggingChecksAllSharedColumnsButLeavesMaskedActionsIndependent() {
        val csv = context.assets.open("models/wd-convnext-v3-tags.csv").bufferedReader().use { it.readText() }
        val names = csv.lineSequence().drop(1).map { it.substringAfter(',').substringBefore(',') }.toList()
        val output = FloatArray(10861)
        output[names.indexOf("solo")] = 0.92f
        output[names.indexOf("1girl")] = 0.02f
        output[names.indexOf("glasses")] = 0.82f
        output[1553] = 0.85f
        val scores = hashMapOf("solo" to 0.83f, "1girl" to 0.71f, "glasses" to 0.34f)
        WdVocabulary(csv).addEvidence(scores, output, setOf("nipple_tweak"), scores.keys.toSet())
        assertTrue(scores.getValue("solo") in 0.83f..0.92f)
        assertTrue(scores.getValue("1girl") < 0.45f)
        assertTrue(scores.getValue("glasses") in 0.55f..0.75f)
        assertEquals(0.85f, scores.getValue("nipple_tweak"), 0f)
    }

    @Test fun independentWdRestoresMaskedColumnsWithoutMixingRatingsOrCharacters() {
        val csv = context.assets.open("models/wd-convnext-v3-tags.csv").bufferedReader().use { it.readText() }
        val vocabulary = WdVocabulary(csv)
        val output = FloatArray(10861)
        output[3] = 0.99f
        output[1553] = 0.80f
        output[4352] = 0.74f
        output[4946] = 0.71f
        output[7655] = 0.69f
        val scores = hashMapOf("hug" to 0.91f)
        vocabulary.addEvidence(scores, output, catalog.scoreNames())
        assertFalse("explicit" in scores)
        assertEquals(0.91f, scores.getValue("hug"), 0f)
        val ids = catalog.mapScores(scores).map { it.first.id }
        for (id in listOf("nipple_tweak", "breast_bondage", "spanking", "tickling_armpits")) {
            assertTrue(id, id in ids)
        }
        assertFalse("nipple_pull" in ids)
    }

    @Test fun supplementalActionFramesAreBoundedDistinctAndInsideDuration() {
        val details = setOf("hug", "nipple_tweak", "kiss")
        val evidence = listOf(TimedConcept("hug", 400, 0.91f), TimedConcept("nipple_tweak", 1_900, 0.51f),
            TimedConcept("kiss", 0, 0.55f), TimedConcept("solo", 800, 0.61f)).associateBy { it.id }
        val sampled = listOf(0L, 400L, 800L, 1_900L)
        fun probes(hits: Int) = FrameEvidence.detailProbesMs(
            evidence.mapValues { hits }, evidence, details, sampled, 2_000L, 0.68f,
        )
        assertEquals(listOf(166L, 1734L), probes(1))
        assertTrue(probes(2).isEmpty())
    }

    private fun matches(wd: Map<String, Float> = emptyMap(), jtp: Map<String, Float> = emptyMap()) =
        catalog.mapScores(wd, jtpScores = jtp).map { it.first.id }.toSet()

    @Test fun actionColumnsAreConnectedAcrossAllCategories() {
        val pairs = mapOf(
            "nipple_pinch" to "nipple_tweak", "nipple_pull" to "nipple_pull", "nipple_lick" to "licking_nipple",
            "vaginal_squirting" to "squirting", "musk_cloud" to "e621_musk_clouds",
            "tickling_armpits" to "tickling_armpits", "nipple_clamp" to "nipple_clamps",
            "hand_holding" to "holding_hands", "french_kissing" to "french_kiss",
            "large_penetration" to "e621_big_penetration", "vulva_focus" to "e621_pussy_focus",
            "crotch_rope" to "crotch_rope", "hugging_from_behind" to "hug_from_behind",
        )
        for ((source, id) in pairs) {
            assertTrue(source, source in catalog.jtpScoreNames())
            assertTrue(id, id in matches(jtp = mapOf(source to 0.88f)))
        }
        assertTrue("nipple_tweak" in matches(mapOf("tweaking_own_nipple" to 0.87f)))
        assertFalse("nipple_tweak" in catalog.mapScores(
            mapOf("nipple_tweak" to 0.70f), thresholdOverrides = mapOf("nipple_tweak" to 0.85f),
        ).map { it.first.id })
    }

    @Test fun genericEvidenceCannotCreateASpecificAction() {
        val body = matches(mapOf("nipples" to 0.99f, "nipple_stimulation" to 0.9f))
        assertTrue("nipple_play" in body)
        assertTrue(body.intersect(setOf("nipple_pull", "nipple_tweak", "licking_nipple", "nipple_stimulation")).isEmpty())
        assertFalse("foot_tickling" in matches(mapOf("feet" to 0.99f, "tickling" to 0.92f)))
        assertFalse("foot_tickling" in matches(jtp = mapOf("feet" to 0.99f, "tickling" to 0.92f)))
        val precise = matches(jtp = mapOf("tickling_feet" to 0.9f))
        assertTrue("foot_tickling" in precise)
        assertFalse("e621_tickling_feet" in precise)
        assertFalse("bdsm" in matches(mapOf("leash" to 0.93f)))
        assertFalse("training" in matches(jtp = mapOf("training" to 0.97f)))
        assertTrue("training" in matches(jtp = mapOf("training" to 0.97f, "bondage" to 0.91f)))
    }

    @Test fun specificActionsCanBeFoundFromParentsButDoNotRecallSiblings() {
        val dictionary = ConceptDictionary.load(context, catalog)
        fun expanded(query: String) = dictionary.expand(dictionary.parse(query).single()).ids
        assertTrue("tweaking_own_nipple" in expanded("乳头"))
        assertTrue("tweaking_own_nipple" in expanded("捏乳头"))
        assertFalse("nipple_pull" in expanded("捏乳头"))
        assertTrue("nipple_clamps" in expanded("乳头"))
        assertFalse("nipple_clamps" in expanded("乳头刺激"))
        assertTrue("e621_tickling_feet" in expanded("挠痒痒"))
        assertTrue("foot_tickling" in expanded("挠脚"))
        assertTrue("ball_gag" in expanded("口塞"))
        assertFalse("gag" in expanded("ball_gag"))
        assertTrue(ActionRules.children.all { (id, children) -> id in catalog.byId && children.all { it in catalog.byId } })
    }

    @Test fun inventoryReportsRealSourcesRatherThanDictionaryEntries() {
        fun asset(path: String) = context.assets.open(path).bufferedReader().use { JSONObject(it.readText()) }
        val jtp = asset("models/pictag_v322_jtp_tags.json").getJSONArray("tags")
        val jtpNames = (0 until jtp.length()).mapTo(HashSet()) { jtp.getJSONArray(it).getString(0) }
        val wdNames = context.assets.open("models/wd-convnext-v3-tags.csv").bufferedReader().useLines { lines ->
            lines.drop(1).map { it.substringAfter(',').substringBefore(',') }.toHashSet()
        }
        val main = asset("models/pictag_v322_wd_tags.json")
        val tags = main.getJSONArray("tags")
        val masked = main.getJSONArray("r18")
        val blocked = (0 until masked.length()).mapTo(HashSet()) { masked.getInt(it) }
        for (index in 0 until tags.length()) {
            val row = tags.getJSONArray(index)
            if (row.getInt(1) != 0 && index !in blocked) wdNames += row.getString(0)
        }
        val missing = catalog.defs.filter { rule ->
            rule.rules.none { it.isNotEmpty() && wdNames.containsAll(it) } &&
                rule.jtpRules.none { it.isNotEmpty() && jtpNames.containsAll(it) }
        }
        assertEquals(listOf("e621_dire_machine"), missing.filter { it.category == "行为与癖好" }.map { it.id })
        val priority = asset("action_concepts.json").getJSONArray("entries")
        val ids = (0 until priority.length()).map { priority.getJSONObject(it).getString("id") }
        assertTrue(missing.none { it.id in ids })
    }
}
