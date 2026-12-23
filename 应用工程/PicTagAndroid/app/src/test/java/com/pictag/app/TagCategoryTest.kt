package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.TagCategory
import com.pictag.app.ui.TagVisualKind
import com.pictag.app.ui.resolveTagVisualKind
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** hotfix.15 / e621 D1: numeric tag categories 0/3/4/5 derived at runtime. */
@RunWith(RobolectricTestRunner::class)
class TagCategoryTest {
    private val catalog get() = TagCatalog.load(ApplicationProvider.getApplicationContext<Context>())

    @Test
    fun categoryDistributionMatchesAuditedE621Codes() {
        val c = catalog
        val byCode = c.defs.groupingBy { it.tagCategory }.eachCount()
        assertEquals(12639, c.defs.size)
        assertEquals(mapOf(0 to 8677, 3 to 48, 4 to 2828, 5 to 1086), byCode)
    }

    @Test
    fun sampleIdsUseExpectedCodesAndWhitelist() {
        val c = catalog
        assertEquals(0, c.byId.getValue("solo").tagCategory)
        assertEquals(0, c.byId.getValue("1girl").tagCategory)
        assertEquals(4, c.byId.getValue("hatsune_miku").tagCategory)
        assertEquals(3, c.byId.getValue("copyright_pokemon").tagCategory)
        assertEquals(5, c.byId.getValue("wolf").tagCategory)
        assertEquals(5, c.byId.getValue("furry").tagCategory)
        // 101 species-typed compounds must not pollute category 5.
        for (id in listOf(
            "e621_duo", "e621_trio", "e621_group", "furry_male", "wolf_tail",
            "e621_anthro_fingering_anthro",
        )) {
            assertEquals(id, 0, c.byId.getValue(id).tagCategory)
        }
        // Token matching must not swallow macropod; whitelisted pokemon variant stays species.
        assertEquals(5, c.byId.getValue("e621_macropod").tagCategory)
        assertEquals(5, c.byId.getValue("clothed_pokemon").tagCategory)
    }

    @Test
    fun legacyJsonWithoutTagCategoryFallsBackToRuntimeResolve() {
        val json = """
            [
              {"id":"wolf","zh":"狼","tag_type":"species","rules":[]},
              {"id":"e621_duo","zh":"双人","tag_type":"species","rules":[]},
              {"id":"hatsune_miku","zh":"初音未来","character":true,"rules":[]},
              {"id":"copyright_pokemon","zh":"宝可梦（作品）","tag_type":"copyright","rules":[]},
              {"id":"solo","zh":"单人","rules":[]}
            ]
        """.trimIndent()
        val legacy = TagCatalog.fromJson(json)
        assertEquals(5, legacy.byId.getValue("wolf").tagCategory)
        assertEquals(0, legacy.byId.getValue("e621_duo").tagCategory)
        assertEquals(4, legacy.byId.getValue("hatsune_miku").tagCategory)
        assertEquals(3, legacy.byId.getValue("copyright_pokemon").tagCategory)
        assertEquals(0, legacy.byId.getValue("solo").tagCategory)

        // An explicit tag_category in the asset wins over runtime derivation.
        val explicit = TagCatalog.fromJson(
            """[{"id":"wolf","zh":"狼","tag_type":"species","tag_category":0,"rules":[]}]""",
        )
        assertEquals(0, explicit.byId.getValue("wolf").tagCategory)
    }

    @Test
    fun tagVisualKindFollowsNumericCategoryWithLegacySuffixFallback() {
        val c = catalog
        assertEquals(TagCategory.GENERAL.code, TagCategory.fromCode(0).code)
        assertEquals(TagCategory.COPYRIGHT.code, TagCategory.fromCode(3).code)
        assertEquals(TagCategory.CHARACTER.code, TagCategory.fromCode(4).code)
        assertEquals(TagCategory.SPECIES.code, TagCategory.fromCode(5).code)
        assertEquals(TagVisualKind.SPECIES, TagVisualKind.fromCategory(TagCategory.SPECIES))
        assertEquals(TagVisualKind.CHARACTER, resolveTagVisualKind("初音未来", c))
        assertEquals(TagVisualKind.COPYRIGHT, resolveTagVisualKind("宝可梦（作品）", c))
        assertEquals(TagVisualKind.SPECIES, resolveTagVisualKind("狼", c))
        // Demoted species-typed compounds render as GENERAL instead of species color.
        assertEquals(TagVisualKind.GENERAL, resolveTagVisualKind("双人", c))
        assertEquals(TagVisualKind.GENERAL, resolveTagVisualKind("狼尾", c))
        // Legacy suffix fallback still applies when the label is not in the catalog.
        assertEquals(TagVisualKind.CHARACTER, resolveTagVisualKind("某某（角色）", c))
        assertEquals(TagVisualKind.COPYRIGHT, resolveTagVisualKind("某某（作品名）", c))
        assertEquals(TagVisualKind.SPECIES, resolveTagVisualKind("皮卡丘（宝可梦）", c))
    }
}
