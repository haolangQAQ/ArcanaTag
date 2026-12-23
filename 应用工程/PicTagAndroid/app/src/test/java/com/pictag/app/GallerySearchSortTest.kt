package com.pictag.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.ConceptDictionary
import com.pictag.app.data.GallerySearch
import com.pictag.app.data.MediaConceptRow
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.MediaFilterState
import com.pictag.app.data.MediaTagEntity
import com.pictag.app.data.SearchTier
import com.pictag.app.data.TagCatalog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * hotfix.15 / diagnostic report stage 1: when the ranked path is used (single tag chip or
 * free-text query), an explicit field sort (time / name / tagged) must be honoured inside
 * each tier while concept expansion and manual-tag weighting still decide the candidate set.
 */
@RunWith(RobolectricTestRunner::class)
class GallerySearchSortTest {
    private class FakeAutoTagger(context: Context) : AutoTagger(context) {
        override fun encodeTextQuery(query: String): FloatArray? = null
    }

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var search: GallerySearch
    private lateinit var catalog: TagCatalog

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        catalog = TagCatalog.load(context)
        val dictionary = ConceptDictionary.load(context, catalog)
        search = GallerySearch(
            database = db,
            autoTagger = FakeAutoTagger(context),
            tagDictionary = dictionary,
            withConceptQuery = { it },
            selectedEngine = MutableStateFlow(null),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun addMedia(name: String, takenAt: Long, taggedAt: Long): Long =
        db.mediaDao().insert(
            MediaEntity(
                displayName = name,
                mimeType = "image/jpeg",
                mediaType = "image",
                encryptedName = "$name.enc",
                encryptedThumbName = null,
                sizeBytes = 1024,
                width = 100,
                height = 100,
                durationMs = null,
                takenAt = takenAt,
                importedAt = 1_000L,
                tagStatus = "done",
                tagsUpdatedAt = taggedAt,
                taggedAt = taggedAt,
            ),
        )

    private suspend fun tag(mediaId: Long, ruleId: String, source: String = "auto") {
        val rule = catalog.byId.getValue(ruleId)
        val label = catalog.labelFor(rule)
        db.mediaDao().insertMediaTags(listOf(MediaTagEntity(mediaId, label, 0.9f, source)))
        db.mediaConceptDao().write(listOf(MediaConceptRow(mediaId, ruleId, label, 0.9f, source)))
    }

    private suspend fun ids(filter: MediaFilterState): List<Long> =
        search.ranking(filter, engine = "test-engine").rows.map { it.mediaId }

    @Test
    fun singleTagRespectsTaggedOrderWithinTier() = runBlocking {
        val a = addMedia("a.jpg", takenAt = 10L, taggedAt = 200L)
        val b = addMedia("b.jpg", takenAt = 10L, taggedAt = 100L)
        val c = addMedia("c.jpg", takenAt = 10L, taggedAt = 300L)
        for (id in listOf(a, b, c)) tag(id, "animal_ears")

        val desc = ids(MediaFilterState(selectedTags = listOf("兽耳"), sortBy = "tagged", sortAsc = false))
        assertEquals("最新打标在前（旧实现退化为 mediaId 升序）", listOf(c, a, b), desc)

        val asc = ids(MediaFilterState(selectedTags = listOf("兽耳"), sortBy = "tagged", sortAsc = true))
        assertEquals("最早打标在前", listOf(b, a, c), asc)
    }

    @Test
    fun singleTagRespectsNameAndTimeOrder() = runBlocking {
        val a = addMedia("zebra.jpg", takenAt = 100L, taggedAt = 5L)
        val b = addMedia("apple.jpg", takenAt = 300L, taggedAt = 5L)
        val c = addMedia("mango.jpg", takenAt = 200L, taggedAt = 5L)
        for (id in listOf(a, b, c)) tag(id, "animal_ears")

        val byName = ids(MediaFilterState(selectedTags = listOf("兽耳"), sortBy = "name", sortAsc = true))
        assertEquals(listOf(b, c, a), byName)

        val byTime = ids(MediaFilterState(selectedTags = listOf("兽耳"), sortBy = "time", sortAsc = false))
        assertEquals(listOf(b, c, a), byTime)
    }

    @Test
    fun freeTextRespectsExplicitNameOrderWithinTier() = runBlocking {
        val a = addMedia("zebra.jpg", takenAt = 100L, taggedAt = 5L)
        val b = addMedia("apple.jpg", takenAt = 300L, taggedAt = 5L)
        val c = addMedia("mango.jpg", takenAt = 200L, taggedAt = 5L)
        for (id in listOf(a, b, c)) tag(id, "animal_ears")
        val child = addMedia("child.jpg", takenAt = 400L, taggedAt = 50L)
        tag(child, "cat_ears")

        val rows = search.ranking(
            MediaFilterState(query = "兽耳", sortBy = "name", sortAsc = true),
            engine = "test-engine",
        ).rows
        assertEquals(listOf(b, c, a, child), rows.map { it.mediaId })
        assertEquals(SearchTier.EXACT, rows[0].tier)
        assertEquals(SearchTier.NARROWER, rows.last().tier)
    }

    @Test
    fun parentChipStillRecallsChildConceptMediaAndKeepsTierGrouping() = runBlocking {
        val exactOld = addMedia("exact-old.jpg", takenAt = 10L, taggedAt = 100L)
        val exactNew = addMedia("exact-new.jpg", takenAt = 10L, taggedAt = 300L)
        val child = addMedia("child.jpg", takenAt = 10L, taggedAt = 999L)
        tag(exactOld, "animal_ears")
        tag(exactNew, "animal_ears")
        tag(child, "cat_ears")

        val rows = search.ranking(
            MediaFilterState(selectedTags = listOf("兽耳"), sortBy = "tagged", sortAsc = false),
            engine = "test-engine",
        ).rows
        assertEquals(listOf(exactNew, exactOld, child), rows.map { it.mediaId })
        assertTrue("父标签必须仍能召回子概念媒体", rows.last().tier == SearchTier.NARROWER)
    }

    @Test
    fun nonFieldSortKeepsRelevanceManualWeighting() = runBlocking {
        val auto = addMedia("auto.jpg", takenAt = 10L, taggedAt = 300L)
        val manual = addMedia("manual.jpg", takenAt = 10L, taggedAt = 100L)
        tag(auto, "animal_ears", source = "auto")
        tag(manual, "animal_ears", source = "manual")

        val byTagged = ids(MediaFilterState(selectedTags = listOf("兽耳"), sortBy = "tagged", sortAsc = false))
        assertEquals("显式打标排序按 taggedAt", listOf(auto, manual), byTagged)

        val relevance = ids(MediaFilterState(selectedTags = listOf("兽耳"), sortBy = "aesthetic", sortAsc = false))
        assertEquals("非字段排序保持 tier/score 相关度顺序（人工加权优先）", listOf(manual, auto), relevance)
    }
}
