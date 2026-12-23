package com.pictag.app

import android.content.Context
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.AiEngineRegistry
import com.pictag.app.data.DepthEstimator
import com.pictag.app.data.ImageTranslator
import com.pictag.app.data.MangaGgufTranslator
import com.pictag.app.data.OfflineModelCatalog
import com.pictag.app.data.PerformanceTier
import com.pictag.app.data.toTaggingOptions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/**
 * 真机 4 个问题的回归测试。
 *
 * 1. 设置页：性能分级文案逐字对齐 + 档位绑定引擎；离线模型清单逐条对齐
 * 2. 译文排版：取色（中位数/墨色/对比度）与字号上限估计
 * 3. 3D 景深：深度归一化后的方差（不能是平值）
 * 4. R18：Marqo 类别索引（index 0 = NSFW）与双路 OR 融合
 */
@RunWith(RobolectricTestRunner::class)
class P8RealDeviceFixesTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        MangaGgufTranslator.allowBundledAsset = false
        context = ApplicationProvider.getApplicationContext()
        MangaGgufTranslator.modelDir(context).listFiles()?.forEach { it.delete() }
    }

    @After
    fun tearDown() {
        MangaGgufTranslator.modelDir(context).listFiles()?.forEach { it.delete() }
        MangaGgufTranslator.allowBundledAsset = true
    }

    // ── 1. 设置页：性能分级文案 + 档位绑定引擎 ─────────────────────────

    @Test
    fun performanceTierDescriptionsAreVerbatim() {
        assertEquals("根据设备内存与温控自动匹配最佳模型", PerformanceTier.AUTO.description())
        assertEquals(
            "使用 Arcana-Matto Lite，极致轻量省电，适合快速批量打标",
            PerformanceTier.LOW.description(),
        )
        assertEquals(
            "使用 Arcana-Matto，精度与速度均衡（推荐）",
            PerformanceTier.MID.description(),
        )
        assertEquals(
            "使用 Arcana-Matto 与 WD 联合打标（Arcana-Fortuna 侧挂计算当前已暂停）",
            PerformanceTier.HIGH.description(),
        )
        // 展示名：不暴露内部版本号（低档底层仍是 v2.1，中档底层仍是 v1）
        assertEquals("Arcana-Matto Lite", PerformanceTier.LOW.displayName())
        assertEquals("Arcana-Matto", PerformanceTier.MID.displayName())
        assertEquals("Arcana-Matto + WD", PerformanceTier.HIGH.displayName())
    }

    @Test
    fun performanceTierBindsVisualEngine() {
        assertEquals(AiEngineRegistry.ID_MATTO_V21, PerformanceTier.LOW.visualEngineId(8))
        assertEquals(AiEngineRegistry.ID_MATTO_V1, PerformanceTier.MID.visualEngineId(12))
        assertEquals(AiEngineRegistry.ID_FORTUNA_V1, PerformanceTier.HIGH.visualEngineId(16))
        // 自动：按内存档位映射；未知（0）取中档，避免用极速档牺牲精度
        assertEquals(AiEngineRegistry.ID_MATTO_V21, PerformanceTier.AUTO.visualEngineId(8))
        assertEquals(AiEngineRegistry.ID_MATTO_V1, PerformanceTier.AUTO.visualEngineId(12))
        assertEquals(AiEngineRegistry.ID_FORTUNA_V1, PerformanceTier.AUTO.visualEngineId(16))
        assertEquals(AiEngineRegistry.ID_MATTO_V1, PerformanceTier.AUTO.visualEngineId(0))
    }

    @Test
    fun taggingOptionsCarryTierEngine() {
        val high = com.pictag.app.data.AppSettings(performanceTier = "high").toTaggingOptions(16)
        assertEquals(AiEngineRegistry.ID_FORTUNA_V1, high.visualEngineId)

        val low = com.pictag.app.data.AppSettings(performanceTier = "low").toTaggingOptions(8)
        assertEquals(AiEngineRegistry.ID_MATTO_V21, low.visualEngineId)

        val auto16 = com.pictag.app.data.AppSettings(performanceTier = "auto").toTaggingOptions(16)
        assertEquals(AiEngineRegistry.ID_FORTUNA_V1, auto16.visualEngineId)
    }

    @Test
    fun offlineModelListIsVerbatim() {
        val rows = OfflineModelCatalog.rows
        assertEquals("清单含动作与分级分流模型", 16, rows.size)
        val labels = rows.map { "${it.name} · ${it.detail} · ${it.license}" }
        assertEquals(
            listOf(
                "Arcana-Matto · 视觉标签与语义检索主力 · Apache-2.0",
                "Arcana-Matto Lite · 轻量快速视觉标签 · Apache-2.0",
                "Arcana-Fortuna · 解耦视觉特征适配（侧挂计算已暂停） · Apache-2.0",
                "Arcana-Mago · 离线文本检索 · MIT / Apache-2.0",
                "Comic Text & Bubble Detector · 漫画气泡与文字区域检测 · Apache-2.0",
                "Baberu OCR · 离线日/英/中漫画文字识别 · Apache-2.0",
                "OwenElliott Safety S · 通用内容初筛 · MIT / Apache-2.0",
                "DeepGHS Anime Rating MobileNetV3 · 插画分级初筛 · MIT",
                "DeepGHS Anime Rating CAFormer S36 · 插画分级复核 · MIT",
                "WD ConvNeXt V3 · 动作、偏好标签与四级内容识别 · Apache-2.0",
                "Anime / Real ResNet18 · 真人与绘画分流 · Apache-2.0",
                "DeepGHS Anime Classification · 漫画、动画、插画和 3D 识别 · MIT",
                "Viddexa NSFW Detection 2 Mini · 区分性暗示与露骨内容 · Apache-2.0",
                "Marqo NSFW 384 · 仅在 Viddexa 不可用时备用 · Apache-2.0",
                "Depth Anything V2 Small · 3D 景深视差估计 · Apache-2.0",
                "Qwen3 Manga Translate · 离线漫画翻译 · Apache-2.0 / MIT",
            ),
            labels,
        )
        // 只有漫画翻译走内置/外置 GGUF
        assertEquals(listOf("Qwen3 Manga Translate"), rows.filter { it.external }.map { it.name })
    }

    @Test
    fun offlineModelListShowsLiveGgufStatus() {
        val row = OfflineModelCatalog.rows.last()
        val missing = OfflineModelCatalog.label(context, row)
        assertEquals(
            "Qwen3 Manga Translate · 离线漫画翻译（外置 · 未安装） · Apache-2.0 / MIT",
            missing,
        )

        // 推一个大到「体积合理」的稀疏文件
        val file = File(MangaGgufTranslator.modelDir(context), MangaGgufTranslator.FILE_LIGHT)
        file.parentFile?.mkdirs()
        RandomAccessFile(file, "rw").use { it.setLength(120L * 1024 * 1024) }
        assertEquals(
            "Qwen3 Manga Translate · 离线漫画翻译（外置 · 已就绪） · Apache-2.0 / MIT",
            OfflineModelCatalog.label(context, row),
        )
    }

    // ── 2. 译文排版：取色与字号 ───────────────────────────────────────

    @Test
    fun medianColorIsRobustToOutliers() {
        val samples = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(),
            0xFFFEFEFE.toInt(), 0xFF000000.toInt(), // 一个黑色描边离群点
        )
        val c = ImageTranslator.medianColor(samples)
        // 中位数不会被单个黑点拉暗
        assertEquals(255, (c shr 16) and 0xFF)
        assertEquals(255, (c shr 8) and 0xFF)
        assertEquals(255, c and 0xFF)
    }

    @Test
    fun pickTextColorPrefersInkWhenReadable() {
        val cover = 0xFFFFFFFF.toInt()
        val ink = 0xFF1A1A1A.toInt()
        assertEquals("白底黑字：直接用原文墨色", ink, ImageTranslator.pickTextColor(cover, ink))
    }

    @Test
    fun pickTextColorFallsBackWhenContrastTooLow() {
        val cover = 0xFF808080.toInt()
        val ink = 0xFF777777.toInt()
        val chosen = ImageTranslator.pickTextColor(cover, ink)
        // 墨色与底色几乎同灰 → 必须换成对比更高的纯黑/纯白
        assertTrue(
            "对比度不足时必须退到黑或白，实际=${Integer.toHexString(chosen)}",
            chosen == 0xFF000000.toInt() || chosen == 0xFFFFFFFF.toInt(),
        )
        assertTrue(ImageTranslator.contrastRatio(chosen, cover) >= 4.5f)
    }

    @Test
    fun contrastRatioMatchesWcagAnchors() {
        assertEquals(21f, ImageTranslator.contrastRatio(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 0.01f)
        assertEquals(1f, ImageTranslator.contrastRatio(0xFF123456.toInt(), 0xFF123456.toInt()), 0.01f)
    }

    @Test
    fun maxFontSizeFollowsBoxShape() {
        // 3x 密度（≈xxhdpi）：22sp 硬顶 = 66px
        val wide = estimateMaxFontSizeForTest(200f, 40f, 5)
        // 宽框：估算原文字号 40×0.92=36.8，×1.15 后超过框高 → 夹到框高 40
        assertEquals(40f, wide, 0.01f)
        // 窄高竖框：字号跟着框宽走（否则会横向溢出）
        val tall = estimateMaxFontSizeForTest(30f, 200f, 5)
        assertEquals(30f, tall, 0.01f)
        // 长文本塞进扁框：先压一半给换行留空间
        val long = estimateMaxFontSizeForTest(200f, 40f, 100)
        assertTrue("长文本必须更小，实际=$long", long < wide)
        // 字号永不超过可用宽高，也不超过 22sp 硬顶
        assertTrue(tall <= 30f)
        assertTrue(wide <= 40f)
        assertTrue(long <= 22f * 3f)
    }

    private fun estimateMaxFontSizeForTest(w: Float, h: Float, len: Int): Float =
        com.pictag.app.ui.estimateMaxFontSize(w, h, len, density = 3f)

    @Test
    fun translationCacheKeepsTextColor() {
        assertEquals(11, ImageTranslator.CACHE_VERSION)
        val blocks = listOf(
            com.pictag.app.data.TranslatedBlock(
                left = 1, top = 2, right = 30, bottom = 40,
                source = "おはよう",
                translation = "早上好",
                lang = "JA",
                backgroundColor = 0xFFF2EAD8.toInt(),
                useLightText = false,
                textColor = 0xFF2B1A0E.toInt(),
            ),
        )
        ImageTranslator.saveCache(context, 777L, blocks, 100, 100, 0L)
        val loaded = ImageTranslator.loadCache(context, 777L)
        assertNotNull(loaded)
        assertEquals(1, loaded!!.blocks.size)
        assertEquals(0xFF2B1A0E.toInt(), loaded.blocks[0].textColor)
        assertEquals(0xFFF2EAD8.toInt(), loaded.blocks[0].backgroundColor)
    }

    // ── 3. 3D 景深：归一化后方差必须够大 ──────────────────────────────

    @Test
    fun normalizedDepthIsNotFlat() {
        val w = 64
        val h = 64
        // 原始相对视差：0.2 ~ 0.8 的斜坡（模拟真实 Depth Anything 输出范围）
        val raw = FloatArray(w * h) { 0.2f + 0.6f * (it % w) / (w - 1f) }
        val gray = DepthEstimator.normalizeDepth(raw, w, h)
        val stats = DepthEstimator.stats(gray, w, h)
        assertEquals("p2~p98 拉伸后应铺满 0..255", 255, stats.span)
        assertTrue(
            "标准差必须明显大于平值阈值，实际=${stats.stdDev}",
            stats.stdDev > DepthEstimator.FLAT_DEPTH_STD_DEV * 3f,
        )
        // 近景（右侧，视差大）必须比远景亮
        val left = gray[10].toInt() and 0xFF
        val right = gray[w - 11].toInt() and 0xFF
        assertTrue("前景应比背景亮：$right > $left", right > left)
    }

    @Test
    fun flatDepthIsDetectedByStats() {
        val gray = ByteArray(64 * 64) { 128.toByte() }
        val stats = DepthEstimator.stats(gray, 64, 64)
        assertEquals(0, stats.span)
        assertTrue(stats.stdDev < DepthEstimator.FLAT_DEPTH_STD_DEV)
    }

    @Test
    fun depthStatsIgnoresNonFiniteInput() {
        val w = 8
        val h = 8
        val raw = FloatArray(w * h) { if (it % 3 == 0) Float.NaN else 0.5f + it * 0.001f }
        val gray = DepthEstimator.normalizeDepth(raw, w, h)
        assertEquals(w * h, gray.size)
        val stats = DepthEstimator.stats(gray, w, h)
        assertTrue("NaN 不能污染统计", stats.stdDev.isFinite())
    }

    // ── 4. R18：类别索引 + 双路 OR 融合 ───────────────────────────────

    @Test
    fun marqoLabelIndexZeroIsNsfw() {
        val tagger = com.pictag.app.data.AutoTagger(context)
        // label_names = ["NSFW","SFW"] → index 0 才是 NSFW
        val nsfw = tagger.nsfwProbability(floatArrayOf(3f, 0f))
        assertTrue("logits=[3,0] 必须判为 NSFW，实际=$nsfw", nsfw > 0.9f)
        val sfw = tagger.nsfwProbability(floatArrayOf(0f, 3f))
        assertTrue("logits=[0,3] 必须判为安全，实际=$sfw", sfw < 0.1f)
    }

    @Test
    fun marqoSfwImageRegressionStaysLow() {
        val tagger = com.pictag.app.data.AutoTagger(context)
        // 实跑 Python 得到的真实 SFW logits（旧实现会算成 0.888 的"露骨概率"）
        val p = tagger.nsfwProbability(floatArrayOf(-0.012f, 2.062f))
        assertTrue("SFW 图不能被判成 R18，实际 p(NSFW)=$p", p < 0.2f)
        assertFalse(
            "SFW 不应触发 R18",
            tagger.computeFusedR18(0.1f, p, 0f),
        )
    }

    @Test
    fun parseNsfwLogitsUsesIndexZero() {
        val tagger = com.pictag.app.data.AutoTagger(context)
        val d = tagger.parseNsfwLogits(floatArrayOf(4f, 0f))
        assertTrue(d.explicitMax > 0.95f)
    }

    @Test
    fun r18FusionIsDualPathOr() {
        val tagger = com.pictag.app.data.AutoTagger(context)
        // 路径 A 单独触发
        assertTrue("Matto explicit 高即判 R18", tagger.computeFusedR18(0.9f, 0f, 0f))
        // 路径 B 单独触发
        assertTrue("Marqo 高即判 R18", tagger.computeFusedR18(0f, 0.9f, 0f))
        // 两路都低 → 安全
        assertFalse(tagger.computeFusedR18(0.2f, 0.2f, 0f))
        // 边界：恰好到阈值
        assertTrue(tagger.computeFusedR18(0.5f, 0f, 0f))
        assertTrue(tagger.computeFusedR18(0f, 0.5f, 0f))
        assertFalse(tagger.computeFusedR18(0.49f, 0.49f, 0f))
    }

    @Test
    fun r18ThresholdIsSane() {
        assertTrue(
            "阈值不能高到漏判（>0.6 会漏掉大量二次元图）",
            com.pictag.app.data.AutoTagger.SAFETY_THRESHOLD <= 0.6f,
        )
        assertTrue(
            "阈值不能低到误判（<0.35 会把泳装/肤色图全判 R18）",
            com.pictag.app.data.AutoTagger.SAFETY_THRESHOLD >= 0.35f,
        )
        assertTrue(abs(com.pictag.app.data.AutoTagger.SAFETY_THRESHOLD - 0.5f) < 1e-6f)
    }

    // ── 附带：译文框底色采样不崩 ─────────────────────────────────────

    @Test
    fun coverColorSamplingSurvivesTinyBitmap() {
        val bmp = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFFFFFFFF.toInt())
        val cover = ImageTranslator.sampleCoverColor(bmp, Rect(2, 2, 6, 6))
        assertTrue("白底采样应接近白", ((cover shr 16) and 0xFF) > 200)
        val ink = ImageTranslator.sampleInkColor(bmp, Rect(2, 2, 6, 6))
        assertNotNull(ink)
        bmp.recycle()
        // 越界框也不能抛
        val again = ImageTranslator.sampleCoverColor(
            android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888),
            Rect(-10, -10, 100, 100),
        )
        assertNotNull(again)
    }

    @Test
    fun emptyCacheLookupReturnsNull() {
        assertNull(ImageTranslator.loadCache(context, 999_999L))
    }
}
