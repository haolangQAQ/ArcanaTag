package com.pictag.app

import com.pictag.app.data.MediaFilterState
import com.pictag.app.data.MediaQueryBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MediaQueryBuilderTest {
    @Test
    fun buildsParameterizedQueryWithEscapedLikeAndTagExists() {
        val filter = MediaFilterState(
            favoritesOnly = true,
            mediaKind = "video",
            r18 = "yes",
            selectedTags = listOf("白丝", "单人"),
            query = "100%_test\\a",
            sortBy = "name",
            sortAsc = true,
        )
        val sqlQuery = MediaQueryBuilder.buildPagedQuery(filter)
        val sql = sqlQuery.sql
        assertTrue(sql.contains("m.trashedAt = 0"))
        assertTrue(sql.contains("m.favorite = 1"))
        assertTrue(sql.contains("m.mediaType = 'video'"))
        assertTrue(sql.contains("m.isR18 = 1"))
        assertTrue(sql.contains("EXISTS (SELECT 1 FROM media_tag mt WHERE mt.mediaId = m.id AND mt.tag = ?)"))
        assertTrue(sql.contains("ESCAPE '\\'"))
        assertTrue(sql.contains("ORDER BY m.displayName COLLATE NOCASE ASC"))

        val escaped = MediaQueryBuilder.escapeLike("100%_test\\a")
        assertEquals("100\\%\\_test\\\\a", escaped)
    }

    @Test
    fun supportsBooleanOrExcludedNotAndUntaggedSparseModesAndJsonRoundTrip() {
        val filter = MediaFilterState(
            selectedTags = listOf("狼兽人", "犬兽人"),
            tagMatchMode = "or",
            excludedTags = listOf("多人"),
            tagCountMode = "sparse",
            r18 = "no",
        )
        val sql = MediaQueryBuilder.buildPagedQuery(filter).sql
        assertTrue(sql.contains("mt.tag IN (?,?)"))
        assertTrue(sql.contains("NOT EXISTS (SELECT 1 FROM media_tag mtex WHERE mtex.mediaId = m.id AND mtex.tag IN (?))"))
        assertTrue(sql.contains("(SELECT COUNT(*) FROM media_tag mtc WHERE mtc.mediaId = m.id) < 2"))
        assertTrue(sql.contains("m.isR18 = 0"))

        val untaggedSql = MediaQueryBuilder.buildCountQuery(
            MediaFilterState(tagCountMode = "untagged"),
        ).sql
        assertTrue(untaggedSql.contains("NOT EXISTS (SELECT 1 FROM media_tag mtc WHERE mtc.mediaId = m.id)"))

        val restored = MediaFilterState.fromJson(filter.toJson())
        assertEquals(filter, restored)
    }

    @Test
    fun shuffleSortUsesDeterministicLinearSeedAndRoundTripsJson() {
        val filter = MediaFilterState(
            sortBy = "shuffle",
            shuffleSeed = 778899,
        )
        val sql = MediaQueryBuilder.buildPagedQuery(filter).sql
        assertTrue(sql.contains("ORDER BY ((m.id * 1103515245 + 778899 * 12345) & 2147483647) ASC"))
        assertEquals(filter, MediaFilterState.fromJson(filter.toJson()))
    }

    @Test
    fun taggedSortSupportsDescAndAscWithUntaggedLast() {
        val desc = MediaQueryBuilder.buildPagedQuery(MediaFilterState(sortBy = "tagged", sortAsc = false)).sql
        assertTrue(desc.contains("ORDER BY m.taggedAt DESC, m.id DESC"))

        val asc = MediaQueryBuilder.buildPagedQuery(
            MediaFilterState(sortBy = "tagged", sortAsc = true),
        ).sql
        assertTrue(asc.contains("CASE WHEN m.taggedAt > 0 THEN 0 ELSE 1 END ASC, m.taggedAt ASC, m.id ASC"))

        // 持久化往返不能把它降级回 time
        val filter = MediaFilterState(sortBy = "tagged")
        assertEquals("tagged", MediaFilterState.fromJson(filter.toJson()).sortBy)
        // 未打标的图（taggedAt=0）不能插到已打标的图前面：DESC + id DESC 保证
        assertTrue(desc.indexOf("m.taggedAt DESC") < desc.indexOf("m.id DESC"))
    }

    @Test
    fun collapseClusterStacksGeneratesExclusionSubqueryAndRoundTripsJson() {
        val defaultFilter = MediaFilterState()
        val defaultSql = MediaQueryBuilder.buildPagedQuery(defaultFilter).sql
        assertTrue(!defaultSql.contains("a.collapseInGallery = 1"))

        val collapsedFilter = MediaFilterState(collapseClusterStacks = true)
        val collapsedSql = MediaQueryBuilder.buildPagedQuery(collapsedFilter).sql
        assertTrue(collapsedSql.contains("FROM album_media am"))
        assertTrue(collapsedSql.contains("a.collapseInGallery = 1"))
        assertTrue(collapsedSql.contains("COALESCE("))
        assertEquals(collapsedFilter, MediaFilterState.fromJson(collapsedFilter.toJson()))
    }
}
