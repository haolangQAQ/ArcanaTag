package com.pictag.app

import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AppDatabase
import com.pictag.app.data.AutoTagger
import com.pictag.app.data.BatchAlbumCreateRequest
import com.pictag.app.data.CryptoManager
import com.pictag.app.data.ManagedCloseable
import com.pictag.app.data.MangaContinuityAnalyzer
import com.pictag.app.data.MediaEntity
import com.pictag.app.data.MediaRepository
import com.pictag.app.data.SeriesClusterDetector
import com.pictag.app.data.SeriesClusterKind
import com.pictag.app.data.tagsToJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
class B2P7StabilityAndPrecisionTest {

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    private fun paintRect(
        px: IntArray,
        w: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        color: Int,
    ) {
        val h = px.size / w
        for (y in top.coerceAtLeast(0) until bottom.coerceAtMost(h)) {
            val row = y * w
            for (x in left.coerceAtLeast(0) until right.coerceAtMost(w)) {
                px[row + x] = color
            }
        }
    }

    private fun makeImage(
        id: Long,
        name: String,
        w: Int = 1000,
        h: Int = 1400,
        tags: List<String> = listOf("兽人男性", "立绘"),
        pHash: String? = null,
        takenAt: Long = 1_700_000_000_000L + id * 1000L,
    ) = MediaEntity(
        id = id,
        displayName = name,
        mimeType = "image/jpeg",
        mediaType = "image",
        encryptedName = "$id.bin",
        encryptedThumbName = null,
        sizeBytes = 4096L,
        width = w,
        height = h,
        durationMs = null,
        takenAt = takenAt,
        importedAt = takenAt,
        tagsJson = tagsToJson(tags),
        tagStatus = "done",
        contentHash = "hash_$id",
        perceptualHash = pHash,
    )

    @Test
    fun `appLogger dual-writes to ADB-readable mirror dir and clears both`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        AppLogger.init(ctx)
        AppLogger.clear()
        AppLogger.flush()

        AppLogger.i("TestTag", "hello_adb_log_mirror")
        AppLogger.e("TestTag", "synthetic_err_summary")
        AppLogger.flush()

        val internalLog = File(File(ctx.filesDir, "logs"), "pictag.log")
        assertTrue(internalLog.exists())
        val adbPath = AppLogger.adbLogPath()
        assertNotNull("adbLogPath must be populated when external files dir is available", adbPath)
        val mirrorLog = File(adbPath!!)
        assertTrue("ADB mirror log must exist at $adbPath", mirrorLog.exists())
        val content = mirrorLog.readText()
        assertTrue(content.contains("hello_adb_log_mirror"))
        assertTrue(content.contains("synthetic_err_summary"))

        AppLogger.clear()
        AppLogger.flush()
        assertFalse(internalLog.exists())
        assertFalse(mirrorLog.exists())
    }

    @Test
    fun `managedCloseable defers session close until active inference finishes`() {
        val closeCalls = AtomicInteger(0)
        val guard = ManagedCloseable { closeCalls.incrementAndGet() }

        val entered = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val worker = Thread {
            val res = guard.useIfActive {
                entered.countDown()
                allowFinish.await(2, TimeUnit.SECONDS)
                42
            }
            assertEquals(42, res)
        }
        worker.start()
        assertTrue(entered.await(2, TimeUnit.SECONDS))

        // 请求销毁会话时，推理仍在进行中 -> 绝不能立刻 close 原生对象
        guard.requestClose()
        assertEquals(0, closeCalls.get())
        assertFalse(guard.isActive)
        assertFalse("After requestClose, new inference acquires must be rejected", guard.tryAcquire())

        // 放行推理线程 -> releaseUse 退出时才安全执行一次 close
        allowFinish.countDown()
        worker.join(2000)
        assertEquals(1, closeCalls.get())
        assertTrue(guard.isClosed)
    }

    @Test
    fun `application and tagging service protect active background tagging`() = runBlocking {
        val appText = File("src/main/java/com/pictag/app/PicTagApplication.kt").readText()
        val svcText = File("src/main/java/com/pictag/app/TaggingService.kt").readText()
        val controller = com.pictag.app.data.TaggingSessionController
        var released = false
        controller.mutex.lock()
        try {
            controller.trimIdleModels { released = true }
            assertFalse(released)
        } finally {
            controller.mutex.unlock()
        }
        controller.trimIdleModels { released = true }
        assertTrue(released)
        assertTrue(appText.contains("TaggingSessionController.trimIdleModels"))
        assertTrue(svcText.contains("override fun onTimeout("))
    }

    @Test
    fun `batch album creation persists all groups atomically including single webtoon and same names`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val repo = MediaRepository(
                context = ctx,
                database = db,
                crypto = CryptoManager(ctx, masterKeyOverride = SecretKeySpec(keyBytes, "AES")),
                autoTagger = object : AutoTagger(ctx) {},
            )
            val id1 = db.mediaDao().insert(makeImage(1, "webtoon_1.jpg", w = 800, h = 2600))
            val id2 = db.mediaDao().insert(makeImage(2, "diff_a.jpg"))
            val id3 = db.mediaDao().insert(makeImage(3, "diff_b.jpg"))
            val id4 = db.mediaDao().insert(makeImage(4, "diff_c.jpg"))
            val id5 = db.mediaDao().insert(makeImage(5, "diff_d.jpg"))

            val result = repo.createAlbumsBatch(
                listOf(
                    BatchAlbumCreateRequest(
                        signature = "VERTICAL_MANGA:$id1",
                        name = "条漫组",
                        orderedIds = listOf(id1),
                        readMode = "webtoon",
                        clusterKind = "vertical_manga",
                        collapseInGallery = true,
                    ),
                    BatchAlbumCreateRequest(
                        signature = "VISUAL_ALT:$id2,$id3",
                        name = "条漫组", // Deliberate duplicate name to verify disambiguation
                        orderedIds = listOf(id2, id3),
                        readMode = "standard",
                        clusterKind = "diff",
                        collapseInGallery = true,
                    ),
                    BatchAlbumCreateRequest(
                        signature = "VISUAL_ALT:$id4,$id5",
                        name = "第二差分",
                        orderedIds = listOf(id4, id5),
                        readMode = "standard",
                        clusterKind = "diff",
                        collapseInGallery = true,
                    ),
                ),
            )
            assertEquals(3, result.completedSignatures.size)
            assertEquals(3, result.createdAlbumIds.size)
            val allAlbums = db.albumDao().allAlbumsWithItemsOnce()
            assertEquals(3, allAlbums.size)
            assertEquals(setOf("条漫组", "条漫组 (2)", "第二差分"), allAlbums.map { it.album.name }.toSet())
        } finally {
            db.close()
        }
    }

    @Test
    fun `verifyFineDiff rejects different characters on white background while accepting true character diff`() {
        val side = MangaContinuityAnalyzer.BLOCK_SIDE
        val white = argb(255, 255, 255)

        // 图 A：纯白底中间竖条蓝色角色（占中间 1/4 宽，70% 空白白底）
        val charA = IntArray(side * side) { white }
        paintRect(charA, side, 40, 16, 88, 112, argb(25, 90, 220))
        // 图 A 差分：完全同位置蓝色角色，仅右上角落多出一个红色挂件/对话框（局部差分）
        val charADiff = charA.copyOf()
        paintRect(charADiff, side, 64, 32, 88, 64, argb(240, 40, 40))

        // 图 B：同样纯白底，但中间角色换成完全不同配色和部位的橙黑人物
        val charB = IntArray(side * side) { white }
        paintRect(charB, side, 36, 16, 92, 112, argb(245, 175, 25))
        paintRect(charB, side, 48, 48, 80, 96, argb(30, 30, 30))

        val diffCheck = MangaContinuityAnalyzer.verifyFineDiff(charA, charADiff)
        assertTrue("同角色局部编辑必须判为精细差分，实际=$diffCheck", diffCheck.isVerifiedFineDiff)

        val falseCheck = MangaContinuityAnalyzer.verifyFineDiff(charA, charB)
        assertFalse("白底不同角色绝不能判成精细差分，实际=$falseCheck", falseCheck.isVerifiedFineDiff)
    }

    @Test
    fun `isVerifiedWebtoonSeam prevents white margins from hijacking locked-background diff`() {
        val w = 128
        val h = 128
        val white = argb(255, 255, 255)
        val a = IntArray(w * h) { white }
        val b = IntArray(w * h) { white }
        // 中间同主体锁死，底部留 16px 纯白，中间局部不同
        paintRect(a, w, 16, 20, 112, 108, argb(40, 110, 180))
        paintRect(b, w, 16, 20, 112, 108, argb(40, 110, 180))
        paintRect(b, w, 80, 64, 112, 96, argb(240, 50, 50))

        val bottom = MangaContinuityAnalyzer.edgeProfile(a, w, h, fromTop = false)
        val top = MangaContinuityAnalyzer.edgeProfile(b, w, h, fromTop = true)
        val diff = MangaContinuityAnalyzer.blockDiffOf(a, w, h, b, w, h)
        assertFalse(
            "纯白留白但前景锁死的差分图绝不能被条漫接缝劫持",
            MangaContinuityAnalyzer.isVerifiedWebtoonSeam(bottom, top, diff),
        )
    }

    @Test
    fun `detector rejects twitter time-prefix noise, telegram day bucket, and mega-bucket webtoons`() {
        // 1. 推特同周前缀 + 完全不同的 pHash -> 绝不能成组
        val tw1 = makeImage(1, "HN9TLgmbYAAEVlw.jpg", 1200, 1600, pHash = "0000000000000000")
        val tw2 = makeImage(2, "HN9TLe_akAAyCrp.jpg", 1200, 1600, pHash = "ffffffffffffffff")

        // 2. Telegram 同一天保存的无关图片 -> 绝不能合并成系列
        val tg1 = makeImage(3, "photo_1@07-12-2026_10-00-01.jpg", 1000, 1200, tags = listOf("狼人"))
        val tg2 = makeImage(4, "photo_2@07-12-2026_10-00-05.jpg", 900, 1100, tags = listOf("机甲"))

        // 3. 同一秒保存的同宽普通插画（无漫画信号、非连续文件名）-> 绝不能成条漫
        val tallA = makeImage(5, "art_alpha.jpg", 1000, 1900, tags = listOf("狼人", "铠甲"), takenAt = 10_000L)
        val tallB = makeImage(6, "art_beta.jpg", 1000, 1900, tags = listOf("狼人", "铠甲"), takenAt = 11_000L)

        // 4. 两张毫无关系的独立长条漫 (800x2400) + 一张手机长截图 -> 截图和单张条漫均不展示
        val web1 = makeImage(7, "manga_one.jpg", 800, 2400, tags = listOf("条漫"), pHash = "0101010101010101")
        val web2 = makeImage(8, "other_strip.jpg", 800, 2600, tags = listOf("分镜"), pHash = "fefefefefefefefe")
        val shot = makeImage(9, "Screenshot_2026-12-07.png", 1080, 2700, tags = listOf("文字"))

        val clusters = SeriesClusterDetector.detect(
            allMedia = listOf(tw1, tw2, tg1, tg2, tallA, tallB, web1, web2, shot),
            albums = emptyList(),
        )
        // 单张长图不应被推荐为组
        assertFalse("Twitter 不同 pHash 散图不能被判成差分", clusters.any { c -> setOf(1L, 2L).any { it in c.items.map { m -> m.id } } })
        assertFalse("Telegram 同日照片不能被判成漫画", clusters.any { c -> setOf(3L, 4L).any { it in c.items.map { m -> m.id } } })
        assertFalse("同宽同时间普通竖图不能被判成条漫", clusters.any { c -> setOf(5L, 6L).any { it in c.items.map { m -> m.id } } })
        assertFalse("手机长截屏不能被判成条漫", clusters.any { c -> 9L in c.items.map { m -> m.id } })

        val webClusters = clusters.filter { it.kind == SeriesClusterKind.VERTICAL_MANGA }
        assertTrue("单张图片不能生成条漫组", webClusters.isEmpty())
    }
}
