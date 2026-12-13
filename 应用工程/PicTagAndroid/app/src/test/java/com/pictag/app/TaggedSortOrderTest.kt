package com.pictag.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.MediaFilterState
import com.pictag.app.data.MediaQueryBuilder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 「按打标顺序（最新优先）」的**端到端排序契约**（真实 SQLite，不是只比对字符串）。
 *
 * 口径：
 * - `media.taggedAt = 0` 表示从未打标（Room v15）；
 * - 排序固定 `taggedAt DESC, id DESC`，**已打标永远排在未打标之前**；
 * - 不看 `sortAsc`：升序在这个排序键上没有产品含义。
 */
@RunWith(RobolectricTestRunner::class)
class TaggedSortOrderTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun insert(
        name: String,
        taggedAt: Long,
        favorite: Boolean = false,
    ): Long = db.mediaDao().insert(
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
            takenAt = 1_000L,
            importedAt = 1_000L,
            tagStatus = if (taggedAt > 0) "done" else "pending",
            tagsUpdatedAt = taggedAt,
            taggedAt = taggedAt,
            favorite = favorite,
        ),
    )

    private suspend fun ids(filter: MediaFilterState): List<Long> =
        db.mediaDao().filteredIds(MediaQueryBuilder.buildIdsQuery(filter))

    @Test
    fun taggedItemsComeBeforeUntaggedOnes() = runBlocking {
        val untaggedNew = insert("untagged-new", 0L)
        val taggedOld = insert("tagged-old", 100L)
        val untaggedOld = insert("untagged-old", 0L)
        val taggedNew = insert("tagged-new", 200L)

        val order = ids(MediaFilterState(sortBy = "tagged"))

        assertEquals(
            "已打标的两张必须整体排在未打标之前",
            listOf(taggedNew, taggedOld),
            order.take(2),
        )
        assertTrue("未打标的两张排在后面", order.drop(2).containsAll(listOf(untaggedNew, untaggedOld)))
    }

    @Test
    fun taggedItemsAreStrictlyDescendingByTaggedAt() = runBlocking {
        val a = insert("a", 300L)
        val b = insert("b", 100L)
        val c = insert("c", 200L)

        val order = ids(MediaFilterState(sortBy = "tagged"))
        assertEquals(listOf(a, c, b), order)
    }

    @Test
    fun sameTaggedAtFallsBackToIdDescForStability() = runBlocking {
        val first = insert("first", 500L)
        val second = insert("second", 500L)
        val third = insert("third", 500L)
        assertTrue("自增 id 必须递增", first < second && second < third)

        // 连续两次查询结果一致（稳定），且同一时间戳内 id 大的在前
        val once = ids(MediaFilterState(sortBy = "tagged"))
        val twice = ids(MediaFilterState(sortBy = "tagged"))
        assertEquals(listOf(third, second, first), once)
        assertEquals(once, twice)
    }

    @Test
    fun favoritesFilterKeepsTaggedOrdering() = runBlocking {
        val favTaggedOld = insert("fav-tagged-old", 100L, favorite = true)
        val favUntagged = insert("fav-untagged", 0L, favorite = true)
        val favTaggedNew = insert("fav-tagged-new", 400L, favorite = true)
        insert("not-fav-tagged", 900L, favorite = false)

        val order = ids(MediaFilterState(sortBy = "tagged", favoritesOnly = true))
        assertEquals(
            "收藏夹走同一套排序：最新打标在前，未打标沉底",
            listOf(favTaggedNew, favTaggedOld, favUntagged),
            order,
        )
    }

    @Test
    fun sortAscOrdersOldestTaggedFirstWhileKeepingUntaggedAtBottom() = runBlocking {
        val older = insert("older", 100L)
        val untagged = insert("untagged", 0L)
        val newer = insert("newer", 200L)

        val desc = ids(MediaFilterState(sortBy = "tagged", sortAsc = false))
        val asc = ids(MediaFilterState(sortBy = "tagged", sortAsc = true))
        assertEquals("倒序：最新打标在前，未打标沉底", listOf(newer, older, untagged), desc)
        assertEquals("正序：最早打标在前，未打标仍沉底", listOf(older, newer, untagged), asc)
    }

    @Test
    fun resetColumnsOnlyClearsTaggedAtSoItemSinksToBottom() = runBlocking {
        val tagged = insert("tagged", 800L)
        db.mediaDao().resetTaggingColumnsOnly()

        val order = ids(MediaFilterState(sortBy = "tagged"))
        assertTrue("清空打标后应回到未打标区", order.contains(tagged))
        val reloaded = db.mediaDao().get(tagged)
        assertEquals("打标列必须归零", 0L, reloaded?.taggedAt)
        assertEquals("状态回到 pending", "pending", reloaded?.tagStatus)
    }
}
