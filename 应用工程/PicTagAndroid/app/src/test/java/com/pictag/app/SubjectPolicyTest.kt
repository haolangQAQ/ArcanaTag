package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.FrameEvidence
import com.pictag.app.data.RoutedRating.Domain
import com.pictag.app.data.SubjectPolicy
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.TaggingProfile
import com.pictag.app.data.TaggingSensitivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SubjectPolicyTest {
    private val catalog get() = TagCatalog.load(ApplicationProvider.getApplicationContext<Context>())

    private fun labels(
        wd: Map<String, Float>,
        jtp: Map<String, Float> = emptyMap(),
        domain: Domain = Domain.DRAWING,
    ) = catalog.mapScoresDetailed(wd, jtpScores = jtp, domain = domain).matched.map { it.first.id }.toSet()

    @Test fun grayControlsCannotCreatePeopleFromTheAuxiliaryHead() {
        // RGB(128,128,128) through the bundled 448 and 384 Q8 models, sigmoid(logits_j).
        val controls = listOf(
            mapOf("no_humans" to .642f, "1girl" to .247f, "solo" to .114f) to
                mapOf("anthro" to .639f, "humanoid" to .541f, "human" to .524f, "female" to .671f,
                    "male" to .717f, "female_anthro" to .009f, "male_anthro" to .008f,
                    "solo" to .438f, "duo" to .526f, "mammal" to .608f, "feral" to .252f),
            mapOf("no_humans" to .966f, "solo" to .461f) to
                mapOf("anthro" to .488f, "humanoid" to .388f, "female" to .545f, "male" to .450f,
                    "solo" to .850f, "duo" to .517f, "human" to .580f, "feral" to .543f),
        )
        for ((wd, jtp) in controls) for (domain in Domain.entries) {
            val result = labels(wd, jtp, domain)
            assertEquals(setOf("no_humans"), result)
        }
    }

    @Test fun routedPhotoRejectsEvenStrongFurryAliasesButPreservesSpecificActions() {
        val result = catalog.mapScoresDetailed(
            scores = mapOf("furry" to .98f, "furry_female" to .80f, "orc" to .99f, "1boy" to .93f,
                "1girl" to .83f, "glasses" to .90f, "solo" to .90f),
            jtpScores = mapOf("anthro" to .98f, "humanoid" to .96f, "female_anthro" to .93f,
                "wolf" to .90f, "male" to .86f, "female" to .92f, "hand_holding" to .91f),
            profile = TaggingProfile.FURRY, sensitivity = TaggingSensitivity.RECALL,
            domain = Domain.PHOTO, thresholdOverrides = mapOf("furry" to .10f),
        )
        val ids = result.matched.map { it.first.id }
        assertTrue(ids.containsAll(listOf("solo", "glasses", "holding_hands")))
        assertTrue((result.matched + result.borderline).none { (tag, _) ->
            SubjectPolicy.targets(tag) && tag.id != "solo"
        })
        val aliases = catalog.defs.filter { "兽人" in it.zh || "类人" in it.zh || "拟人" in it.zh }
        assertTrue(aliases.isNotEmpty())
        assertEquals(emptyList<String>(), aliases.filter { SubjectPolicy.allow(it, Domain.PHOTO) }.map { it.id })
        for (id in listOf("e621_bite", "hug", "nipple_tweak", "glasses")) {
            assertFalse(id, SubjectPolicy.targets(catalog.byId.getValue(id)))
        }
    }

    @Test fun subjectCountsUseFrameEvidenceAndNeverCombineGenderMarginals() {
        val noisy = mapOf("male" to .87f, "female" to .92f, "solo" to .92f, "duo" to .99f,
            "anthro" to .94f, "humanoid" to .97f)
        assertTrue(labels(emptyMap(), noisy).isEmpty())
        assertEquals(setOf("1girl", "solo"), labels(mapOf("1girl" to .95f, "solo" to .88f), noisy))
        assertEquals(setOf("solo"), labels(mapOf("1girl" to .84f, "1boy" to .86f, "solo" to .88f)))
        assertTrue(labels(mapOf("1girl" to .84f, "1boy" to .86f)).isEmpty())
        val genuine = labels(mapOf("furry" to .92f, "pawpads" to .60f),
            mapOf("female_anthro" to .89f, "anthro" to .94f))
        assertTrue("furry" in genuine && "furry_female" in genuine)
        assertFalse("furry_female" in labels(mapOf("furry" to .92f), mapOf("anthro" to .94f, "female" to .86f)))
    }

    @Test fun animalEarsAloneDoNotConfirmFurry() {
        // hotfix.14: cat/fox ears + tail are typical kemonomimi, not furry confirmation.
        assertFalse("furry" in labels(mapOf("furry" to .80f, "animal_ears" to .90f, "tail" to .70f)))
        assertTrue("furry" in labels(mapOf("furry" to .80f, "pawpads" to .50f)))
        assertFalse("furry" in labels(mapOf("furry" to .80f, "snout" to .20f)))
    }

    @Test fun conflictingCountLabelsCollapseToTheStrongestPerGender() {
        val ids = labels(mapOf("2boys" to .86f, "multiple_boys" to .80f, "3boys" to .70f))
        assertTrue("2boys" in ids)
        assertFalse("multiple_boys" in ids)
        assertFalse("3boys" in ids)
        val multiple = labels(mapOf("multiple_girls" to .70f, "6+girls" to .65f))
        assertTrue("multiple_girls" in multiple)
        assertFalse("6+girls" in multiple)
    }

    @Test fun videoRecapDoesNotMergeOpposingSubjectLabelsIntoASinglePortrait() {
        val mixed = listOf("solo" to .88f, "e621_duo" to .90f, "1girl" to .91f,
            "e621_male" to .64f, "furry_male" to .58f, "6+boys" to .95f)
            .map { catalog.byId.getValue(it.first) to it.second }
        assertEquals(setOf("solo", "1girl"), FrameEvidence.resolve(mixed, "solo").map { it.first.id }.toSet())
        val duo = FrameEvidence.resolve(mixed, "e621_duo").map { it.first.id }
        assertTrue("1girl" in duo && "e621_male" in duo && "6+boys" !in duo)
    }
}
