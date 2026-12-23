package com.pictag.app.data

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.ln

enum class SeriesClusterKind(val label: String, val badge: String) {
    FILENAME_SERIES("漫画 / 页码序列", "页码序列"),
    VISUAL_ALT("视觉差分 / 变体", "视觉差分"),
    VERTICAL_MANGA("条漫 / 上下漫画", "上下漫画"),
    SEQUENTIAL_SET("连续套图 / 分镜", "连续套图"),
}

/**
 * 套图候选（WP4 7.1 分层）。
 *
 * - [signature]：`stableGroupKey#memberSetHash`，既作持久化主键，也作忽略键；
 * - [stableGroupKey]：跨成员变化的组身份（由重叠成员合并/拆分维护）；
 * - [memberSetHash]：当前成员集合版本；
 * - [targetExistingAlbum]：UI 投影层算出的归档目标；
 * - [incremental]：部分归档时只包含"尚未归档的剩余成员"。
 */
@Immutable
data class SeriesClusterCandidate(
    val signature: String,
    val kind: SeriesClusterKind,
    val suggestedName: String,
    val reason: String,
    val items: List<MediaEntity>,
    val targetExistingAlbum: AlbumEntity? = null,
    val isFilenameMatched: Boolean = false,
    val stableGroupKey: String = "",
    val memberSetHash: String = "",
    val detectorVersion: Int = SeriesClusterDetector.DETECTOR_VERSION,
    val incremental: Boolean = false,
    val splitSource: String? = null,
)

@Immutable
data class SimilarRecommendation(
    val entity: MediaEntity,
    val score: Float,
    val reason: String,
)

/**
 * Offline multi-signal Series & Alt-Art Cluster Engine v2 + single-image similarity finder:
 * - Filename & social-media ID decoder (Pixiv `_pN`, Twitter 15-char snowflake prefixes,
 * Telegram `photo_N@date`, Kemono/Fantia post IDs, chapter/diff suffixes).
 * - Multi-feature similarity graph fusing `SigLIP2` 768-d semantic cosine, `WD+JTP3` sparse IDF,
 * C2 text-bubble-masked `4x4` visual block signature, 64-bit pHash, and unusual canvas dimensions.
 * - Mutual k-NN (`k = 8`) + average-linkage cohesion pruning to prevent false mega-clusters.
 */
object SeriesClusterDetector {

    /** 检测算法版本：阈值/信号变化必须递增，并让缓存与持久化结果失效。 */
    const val DETECTOR_VERSION = 5

    /**
     * /#16：视觉查重（完全重复）与差分查重（同构图局部变化）的硬规则。
     * 纯函数，无 Android/Room 依赖，便于 JVM 单测逐条钉死阈值。
     */
    object P1Similarity {
        /** 完全重复：同宽高比 ≤2% + pHash 汉明 ≤2；有 DINOv2 时还要求余弦 ≥0.985。 */
        fun isExactDuplicate(
            aspectA: Float,
            aspectB: Float,
            phashDistance: Int,
            dinoCosine: Float? = null,
        ): Boolean {
            if (aspectA <= 0f || aspectB <= 0f) return false
            val aspectDiff = kotlin.math.abs(aspectA - aspectB) / maxOf(aspectA, aspectB)
            if (aspectDiff > 0.02f || phashDistance > 2) return false
            return dinoCosine == null || dinoCosine >= 0.985f
        }

        /**
         * 差分：同画幅 ≤4%、排除完全重复，且 DINOv2 余弦 0.85~0.985 + pHash 3~16，
         * 或存在明确局部差异信号。
         */
        fun isDiffVariant(
            aspectA: Float,
            aspectB: Float,
            phashDistance: Int,
            dinoCosine: Float? = null,
            hasLocalDifference: Boolean = false,
        ): Boolean {
            if (isExactDuplicate(aspectA, aspectB, phashDistance, dinoCosine)) return false
            if (aspectA <= 0f || aspectB <= 0f) return false
            val aspectDiff = kotlin.math.abs(aspectA - aspectB) / maxOf(aspectA, aspectB)
            if (aspectDiff > 0.04f) return false
            val dinoBand = dinoCosine != null && dinoCosine in 0.85f..0.985f
            return (dinoBand && phashDistance in 3..16) || (hasLocalDifference && phashDistance <= 16)
        }

        /** 画面高度重叠：平均 pHash ≤14 且 DINOv2 余弦 ≥0.88 → 绝不能判漫画。 */
        fun isHighOverlap(averagePhashDistance: Int, dinoCosine: Float?): Boolean =
            averagePhashDistance <= 14 && dinoCosine != null && dinoCosine >= 0.88f

        /**
         * 第 5 批：**8×8 分块精细差分** 的唯一裁决出口。
         *
         * 具体阈值与像素算法在 [MangaContinuityAnalyzer]，这里只做委托，
         * 保证「完全重复 / 精细差分 / 漫画」在代码里只有一处判定，不会两处漂移。
         */
        fun classifyPair(
            blockDiff: MangaContinuityAnalyzer.BlockDiff?,
            phashDistance: Int? = null,
            dinoCosine: Float? = null,
            seamContinuous: Boolean = false,
        ): MangaContinuityAnalyzer.PairClass = MangaContinuityAnalyzer.classifyPair(
            blockDiff = blockDiff,
            phashDistance = phashDistance,
            dinoCosine = dinoCosine,
            seamContinuous = seamContinuous,
        )

        /** 是否属于「锁死背景 + 局部变化」的精细差分（互斥：命中即不得判漫画）。 */
        fun isFineDiff(blockDiff: MangaContinuityAnalyzer.BlockDiff?, dinoCosine: Float? = null): Boolean =
            classifyPair(blockDiff, dinoCosine = dinoCosine) ==
                MangaContinuityAnalyzer.PairClass.FINE_DIFF

        /** 是否属于大面积构图变化（不同页/分镜，互斥：命中即不得判差分）。 */
        fun isBigCompositionChange(blockDiff: MangaContinuityAnalyzer.BlockDiff?): Boolean =
            blockDiff != null &&
                blockDiff.unchangedRatio < MangaContinuityAnalyzer.MANGA_LOCKED_MAX

        /** 漫画/条漫必须满足：单图长条漫，或多图存在明确分镜变化。 */
        fun isComicLike(
            isSingleWebtoon: Boolean,
            averagePhashDistance: Int,
            dinoCosine: Float?,
        ): Boolean {
            if (isSingleWebtoon) return true
            return averagePhashDistance > 14 || (dinoCosine != null && dinoCosine < 0.88f)
        }
    }
    private val PIXIV_PATTERN = Regex("""^(\d{6,12})_p(\d{1,3})(?:_master\d+)?$""", RegexOption.IGNORE_CASE)
    private val TWITTER_ID_PATTERN = Regex("""^([A-Za-z0-9_-]{5})[A-Za-z0-9_-]{10}$""")
    private val KEMONO_PATTERN = Regex("""^(\d{5,12})_([a-z0-9_-]{4,16})_p?(\d{1,3})$""", RegexOption.IGNORE_CASE)
    private val TELEGRAM_PATTERN = Regex("""^photo_\d+@(\d{2}-\d{2}-\d{4})_\d{2}-\d{2}-\d{2}$""", RegexOption.IGNORE_CASE)
    private val EXPLICIT_PAGE_PATTERN = Regex(
        """^(.+?)[_\-\s]*(?:page|part|ch|ep|vol|p|话|页|集)\.?[_\-\s]*(\d{1,4})$""",
        RegexOption.IGNORE_CASE,
    )
    private val PAREN_INDEX_PATTERN = Regex("""^(.+?)\s*(?:\((\d{1,4})\)|\[(\d{1,4})]|（(\d{1,4})）)$""")
    private val DIFF_SUFFIX_PATTERN = Regex(
        """^(.+?)[_\-\s]*(差分\d*|无字版?|有字版?|去字版?|文字なし|表情\d*|变体\d*|战损\d*|异色\d*|alt\d*|ver\.?\s*\d+|v\d+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val VERTICAL_SEP_PART_PATTERN = Regex(
        """^(.{2,64}?)[_\-\s]+(上|中|下|上篇|中篇|下篇|前篇|后篇|第一?[一二三四五六七八九十\d]+[话回幕部节])$""",
        RegexOption.IGNORE_CASE,
    )
    private val VERTICAL_BRACKET_PART_PATTERN = Regex(
        """^(.{2,64}?)\s*[（(\[](上|中|下|上篇|中篇|下篇|前篇|后篇)[）)\]]$""",
        RegexOption.IGNORE_CASE,
    )
    private val TRAILING_NUM_PATTERN = Regex("""^(.{2,64}?)[_\-\s]+(\d{1,4})$""")

    private val GENERIC_STEMS = setOf(
        "img", "dsc", "pxl", "vid", "mvimg", "screenshot", "mmexport", "wx_camera",
        "cache", "image", "photo", "pic", "download", "picture", "export", "import",
        "camera", "shot", "screen", "qq_image", "micromsg", "received",
    )

    private val NON_SUBJECT_TAGS = setOf(
        "单人", "双人", "多人", "1girl", "solo", "highres", "absurdres",
        "commentary", "dated", "常规", "高分辨率", "竖图", "横图",
    )

    private val STANDARD_RESOLUTIONS = setOf(
        1080L to 1920L, 1920L to 1080L, 1080L to 1080L, 720L to 1280L,
        1280L to 720L, 1024L to 1024L, 1440L to 2560L, 2560L to 1440L,
        1080L to 2400L, 1080L to 2340L, 1080L to 2412L, 1220L to 2712L,
        1280L to 2772L, 1284L to 2778L, 1290L to 2796L, 1170L to 2532L,
        1179L to 2556L, 1440L to 3120L, 1440L to 3200L,
    )

    private val SCREENSHOT_NAME_PATTERN = Regex(
        """^(?:screenshot|screen_?shot|screen_?cap|截屏|屏幕截图|录屏)[_\-\s0-9]*.*$""",
        RegexOption.IGNORE_CASE,
    )

    private val HEX_OR_UUID_STEM_PATTERN = Regex(
        """^(?:[0-9a-f]{8,}|[0-9a-f]{8}-[0-9a-f-]{8,})$""",
        RegexOption.IGNORE_CASE,
    )

    private const val MUTUAL_KNN_K = 6

    /** 单图条漫硬规则阈值：高 >= 宽 * 2.2（9:16=1.78 的竖图不会命中）。 */
    internal const val WEBTOON_ASPECT_THRESHOLD = 2.2f

    fun detect(
        allMedia: List<MediaEntity>,
        albums: List<AlbumWithItems>,
        ignoredSignatures: Set<String> = emptySet(),
        aiFeatures: Map<Long, MediaAiFeatureEntity> = emptyMap(),
        checkCancelled: () -> Unit = {},
        onGraphProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<SeriesClusterCandidate> {
        val images = allMedia.filter { it.trashedAt == 0L && it.mediaType == "image" }
        if (images.size < 2) return emptyList()

        val albumMembersByAlbum = albums.associate { row ->
            row.album to row.items.asSequence().filter { it.trashedAt == 0L }.map { it.id }.toSet()
        }
        val albumsByMediaId = HashMap<Long, MutableList<AlbumEntity>>()
        albumMembersByAlbum.forEach { (album, memberIds) ->
            memberIds.forEach { mid ->
                albumsByMediaId.getOrPut(mid) { mutableListOf() }.add(album)
            }
        }

        fun alreadyGroupedInOneAlbum(memberIds: Collection<Long>): Boolean =
            albumMembersByAlbum.values.any { it.containsAll(memberIds) }

        fun findBestTargetAlbum(memberIds: Collection<Long>): AlbumEntity? {
            val counts = LinkedHashMap<AlbumEntity, Int>()
            memberIds.forEach { mid ->
                albumsByMediaId[mid].orEmpty().forEach { album ->
                    counts[album] = (counts[album] ?: 0) + 1
                }
            }
            return counts.entries.maxByOrNull { it.value }?.key
        }

        /** 整组画面高度重叠（相邻帧 pHash 近 + DINOv2 余弦高，或无向量时极近 pHash 且同画幅）→ 强制差分。 */
        fun isHighOverlapGroup(members: Collection<MediaEntity>): Boolean {
            if (members.size < 2) return false
            val list = members.toList()
            val hashes = list.map {
                PerceptualHash.parseHex(it.perceptualHash ?: return false) ?: return false
            }
            val aspects = list.mapNotNull { media ->
                if (media.width > 0 && media.height > 0) media.width.toDouble() / media.height else null
            }
            if (aspects.isNotEmpty() && ln(aspects.max() / aspects.min()) > 0.045) return false
            val bitCounts = IntArray(Long.SIZE_BITS)
            for (hash in hashes) {
                checkCancelled()
                var setBits = hash
                while (setBits != 0L) {
                    bitCounts[java.lang.Long.numberOfTrailingZeros(setBits)]++
                    setBits = setBits and (setBits - 1)
                }
            }
            // A bit contributes once per pair whose images disagree at that bit.
            val pairCount = hashes.size.toLong() * (hashes.size - 1) / 2
            val phashSum = bitCounts.sumOf { ones -> ones.toLong() * (hashes.size - ones) }
            val avgPhash = (phashSum / pairCount).toInt()
            val engine = aiFeatures[list.first().id]?.visualEngineId
            val vectors = list.map { media -> aiFeatures[media.id]?.takeIf {
                engine != null && VisualSpace.compatible(it.visualEngineId, engine)
            }?.dinov2Vec }
            if (vectors.any { it == null }) return avgPhash <= 6
            if (avgPhash > 14) return false
            var cosSum = 0f
            for (i in vectors.indices) {
                checkCancelled()
                val left = requireNotNull(vectors[i])
                for (j in i + 1 until vectors.size) {
                    cosSum += AiFeatureCodec.cosineFloat16Pair(left, requireNotNull(vectors[j])).coerceIn(0f, 1f)
                }
            }
            return P1Similarity.isHighOverlap(avgPhash, cosSum / pairCount)
        }

        val candidates = mutableListOf<SeriesClusterCandidate>()
        val filenameGroupById = HashMap<Long, Int>()
        val tagCache = images.associate { e ->
            e.id to e.tagList().filter { it !in NON_SUBJECT_TAGS }.toSet()
        }

        // ------------------------------------------------------------------
        // Dimension 1: Filename series, Pixiv/Kemono/Telegram, diff suffixes
        // ------------------------------------------------------------------
        data class NameKey(
            val stem: String,
            val isStrong: Boolean,
            val pageNum: Int?,
            val isVerticalPart: Boolean = false,
            val isDiffSuffix: Boolean = false,
        )

        fun partRank(label: String): Int = when {
            label.startsWith("上") || label.startsWith("前") -> 1
            label.startsWith("中") -> 2
            label.startsWith("下") || label.startsWith("后") -> 3
            else -> Regex("""\d+""").find(label)?.value?.toIntOrNull() ?: 99
        }

        fun extractNameKey(displayName: String): NameKey? {
            val rawBase = displayName.substringBeforeLast('.').trim()
            if (rawBase.length < 3) return null
            val base = rawBase.replace(Regex("[\uFF10-\uFF19]")) {
                ('0'.code + (it.value[0].code - '\uFF10'.code)).toChar().toString()
            }

            PIXIV_PATTERN.matchEntire(base)?.let { m ->
                return NameKey("Pixiv_${m.groupValues[1]}", isStrong = true, pageNum = m.groupValues[2].toIntOrNull())
            }
            KEMONO_PATTERN.matchEntire(base)?.let { m ->
                return NameKey("${m.groupValues[1]}_${m.groupValues[2]}", isStrong = true, pageNum = m.groupValues[3].toIntOrNull())
            }
            DIFF_SUFFIX_PATTERN.matchEntire(base)?.let { m ->
                val stem = m.groupValues[1].trim('_', '-', ' ')
                if (stem.length >= 2) return NameKey(stem, isStrong = true, pageNum = null, isDiffSuffix = true)
            }
            VERTICAL_SEP_PART_PATTERN.matchEntire(base)?.let { m ->
                val stem = m.groupValues[1].trim('_', '-', ' ')
                if (stem.length >= 2 && stem.lowercase() !in GENERIC_STEMS) {
                    return NameKey(stem, isStrong = true, pageNum = partRank(m.groupValues[2]), isVerticalPart = true)
                }
            }
            VERTICAL_BRACKET_PART_PATTERN.matchEntire(base)?.let { m ->
                val stem = m.groupValues[1].trim('_', '-', ' ')
                if (stem.length >= 2 && stem.lowercase() !in GENERIC_STEMS) {
                    return NameKey(stem, isStrong = true, pageNum = partRank(m.groupValues[2]), isVerticalPart = true)
                }
            }
            PAREN_INDEX_PATTERN.matchEntire(base)?.let { m ->
                val stem = m.groupValues[1].trim('_', '-', ' ')
                val num = m.groupValues[2].ifEmpty { m.groupValues[3] }.ifEmpty { m.groupValues[4] }.toIntOrNull()
                if (stem.length >= 2 && stem.lowercase() !in GENERIC_STEMS && !HEX_OR_UUID_STEM_PATTERN.matches(stem)) {
                    return NameKey(stem, isStrong = true, pageNum = num)
                }
            }
            EXPLICIT_PAGE_PATTERN.matchEntire(base)?.let { m ->
                val stem = m.groupValues[1].trim('_', '-', ' ')
                val num = m.groupValues[2].toIntOrNull()
                if (stem.length >= 2 && stem.lowercase() !in GENERIC_STEMS && !HEX_OR_UUID_STEM_PATTERN.matches(stem)) {
                    return NameKey(stem, isStrong = true, pageNum = num)
                }
            }
            TRAILING_NUM_PATTERN.matchEntire(base)?.let { m ->
                val stem = m.groupValues[1].trim('_', '-', ' ')
                val lower = stem.lowercase()
                val num = m.groupValues[2].toIntOrNull()
                val looksLikeDateOrCamera = lower in GENERIC_STEMS ||
                    lower.all { it.isDigit() } ||
                    HEX_OR_UUID_STEM_PATTERN.matches(stem) ||
                    Regex("""^(?:img|vid|pxl|dsc|screenshot|screen_?shot|screen_?cap|mmexport|wx)[_\-\s]?\d*$""", RegexOption.IGNORE_CASE)
                        .matches(stem)
                if (stem.length >= 2 && !looksLikeDateOrCamera && num != null) {
                    return NameKey(stem, isStrong = false, pageNum = num)
                }
            }
            return null
        }

        val nameBuckets = LinkedHashMap<String, MutableList<Pair<MediaEntity, NameKey>>>()
        images.forEach { entity ->
            checkCancelled()
            val key = extractNameKey(entity.displayName) ?: return@forEach
            nameBuckets.getOrPut(key.stem.lowercase()) { mutableListOf() }.add(entity to key)
        }

        nameBuckets.values.forEachIndexed { groupIndex, entries ->
            checkCancelled()
            val deduped = deduplicateByContentHash(entries.map { it.first })
            if (deduped.size < 2) return@forEachIndexed
            val strong = entries.any { it.second.isStrong }
            if (!strong) {
                val nums = entries.mapNotNull { it.second.pageNum }.distinct()
                val consecutiveVertical2 = deduped.size == 2 &&
                    nums.size == 2 &&
                    (nums.max() - nums.min()) <= 2 &&
                    isVerticalStripGroup(deduped, hasVerticalPartName = false)
                if (!consecutiveVertical2) {
                    if (deduped.size < 3) return@forEachIndexed
                    if (nums.size < 3) return@forEachIndexed
                    val span = (nums.max() - nums.min())
                    if (span > deduped.size) return@forEachIndexed
                }
            }
            val ordered = if (entries.any { it.second.isVerticalPart }) {
                val partById = entries.associate { it.first.id to (it.second.pageNum ?: Int.MAX_VALUE) }
                deduped.sortedWith(
                    compareBy<MediaEntity> { partById[it.id] ?: Int.MAX_VALUE }
                        .thenBy(NaturalSort.FilenameComparator) { it.displayName }
                        .thenBy { it.takenAt }
                        .thenBy { it.id },
                )
            } else {
                deduped.sortedWith(
                    compareBy<MediaEntity, String>(NaturalSort.FilenameComparator) { it.displayName }
                        .thenBy { it.takenAt }
                        .thenBy { it.id },
                )
            }
            val ids = ordered.map { it.id }
            ids.forEach { filenameGroupById[it] = groupIndex }

            val verticalNamed = entries.count { it.second.isVerticalPart } >= 2
            val highOverlap = isHighOverlapGroup(ordered)
            val isVerticalStrip = !highOverlap &&
                isVerticalStripGroup(ordered, hasVerticalPartName = verticalNamed)
            val hasDiffSuffix = entries.any { it.second.isDiffSuffix }
            val kind = when {
                isVerticalStrip -> SeriesClusterKind.VERTICAL_MANGA
                hasDiffSuffix || highOverlap -> SeriesClusterKind.VISUAL_ALT
                else -> SeriesClusterKind.FILENAME_SERIES
            }
            val sig = buildSignature(kind, ids)
            if (sig !in ignoredSignatures && !alreadyGroupedInOneAlbum(ids)) {
                val stemDisplay = entries.first().second.stem.ifBlank { "系列套图" }
                candidates += SeriesClusterCandidate(
                    signature = sig,
                    kind = kind,
                    suggestedName = stemDisplay.take(40),
                    reason = when (kind) {
                        SeriesClusterKind.VERTICAL_MANGA -> "同前缀条漫 / 上下分镜 · 共 ${ordered.size} 张"
                        SeriesClusterKind.VISUAL_ALT -> "同前缀差分后缀 · 共 ${ordered.size} 张"
                        else -> "同前缀 / 页码规律 · 共 ${ordered.size} 张"
                    },
                    items = ordered,
                    targetExistingAlbum = findBestTargetAlbum(ids),
                    isFilenameMatched = true,
                )
            }
        }

        // ------------------------------------------------------------------
        // Dimension 2 + 3: Mutual k-NN Graph over Multi-Modal AI + Social ID Signals
        // ------------------------------------------------------------------
        val pool = deduplicateByContentHash(images)
        if (pool.size >= 2) {
            val n = pool.size
            data class VisualSignals(
                val media: MediaEntity,
                val features: MediaAiFeatureEntity?,
                val phash: Long?,
                val twitterPrefix: String?,
                val tags: Set<String>,
                val manga: Boolean,
                val aspect: Double,
                val heightRatio: Float,
                val tallStrip: Boolean,
                val unusualCanvas: Boolean,
            )
            val points = pool.map { media ->
                val features = aiFeatures[media.id]
                val tags = tagCache[media.id].orEmpty()
                val aspect = if (media.width > 0 && media.height > 0) media.width.toDouble() / media.height else 0.0
                val heightRatio = if (media.width > 0) media.height.toFloat() / media.width else 0f
                VisualSignals(
                    media, features, PerceptualHash.parseHex(media.perceptualHash),
                    extractTwitterPrefix5(media.displayName), tags,
                    MangaContinuityAnalyzer.mangaTagHits(tags) >= 1 || (features?.textRatio ?: 0f) >= 0.025f,
                    aspect, heightRatio, heightRatio >= 1.85f && !isLikelyScreenshot(media),
                    isUnusualCanvas(media.width, media.height),
                )
            }

            data class EdgeScore(
                val weight: Float,
                val visualAltScore: Float,
                val sameTwitterPrefix: Boolean,
                val isStripEdge: Boolean = false,
            )

            val hashIndex = VisualNearCandidateIndex(14, n)
            val byStripWidth = java.util.TreeMap<Int, MutableList<Int>>()
            val bySequenceTag = HashMap<String, MutableList<Int>>()
            for ((index, point) in points.withIndex()) {
                point.phash?.let { hashIndex.add(it, index) }
                if (point.tallStrip) byStripWidth.getOrPut(point.media.width) { ArrayList() }.add(index)
                if (point.features?.siglipVec != null) {
                    for (tag in point.tags) bySequenceTag.getOrPut(tag) { ArrayList() }.add(index)
                }
            }

            val adj = Array(n) { ArrayList<Pair<Int, EdgeScore>>() }
            val weightMap = HashMap<Long, EdgeScore>()

            for (i in 0 until n) {
                checkCancelled()
                if (i % 16 == 0) onGraphProgress(i, n)
                val left = points[i]
                val a = left.media
                val fa = left.features
                val ha = left.phash
                val tagsA = left.tags

                val candidates = HashSet<Int>()
                if (ha != null) candidates.addAll(hashIndex.possibleAnchors(ha, i))
                if (left.tallStrip) {
                    val delta = maxOf(6, (a.width * 0.026).toInt() + 1)
                    for (bucket in byStripWidth.subMap(a.width - delta, true, a.width + delta, true).values) {
                        candidates.addAll(bucket)
                    }
                }
                if (fa?.siglipVec != null && tagsA.size >= 3) {
                    val tagHits = HashMap<Int, Int>()
                    for (tag in tagsA) {
                        for (j in bySequenceTag[tag].orEmpty()) {
                            if (j <= i) continue
                            val point = points[j]
                            if (!(left.manga || point.manga || left.unusualCanvas)) continue
                            val hits = (tagHits[j] ?: 0) + 1
                            tagHits[j] = hits
                            if (hits == 3) candidates += j
                        }
                    }
                }

                for (j in candidates.filter { it > i }.sorted()) {
                    checkCancelled()
                    val right = points[j]
                    val b = right.media
                    val fb = right.features
                    val hb = right.phash
                    val tagsB = right.tags
                    val phashDist = if (ha != null && hb != null) java.lang.Long.bitCount(ha xor hb) else 64
                    val sameRes = a.width > 0 && a.width == b.width && a.height == b.height
                    val unusualCanvas = sameRes && left.unusualCanvas
                    val mangaSignal = left.manga || right.manga
                    val tallerRatio = maxOf(left.heightRatio, right.heightRatio)
                    val sameWidthStrip = left.tallStrip && right.tallStrip &&
                        abs(a.width - b.width) <= maxOf(6, (maxOf(a.width, b.width) * 0.025f).toInt()) &&
                        (!sameRes || unusualCanvas || left.heightRatio >= 2.15f)
                    val mayBeStrip = sameWidthStrip && (mangaSignal || tallerRatio >= 2.15f)
                    val mayBeSequence = (mangaSignal || unusualCanvas) && fa?.siglipVec != null && fb?.siglipVec != null
                    if (phashDist > 14 && !mayBeStrip && !mayBeSequence) continue

                    val aspectGap = if (left.aspect > 0.0 && right.aspect > 0.0) abs(ln(left.aspect / right.aspect)) else 0.0
                    val mayBeAlt = phashDist <= 14 && aspectGap <= 0.045
                    val sharedTags = if (mayBeStrip || mayBeSequence) tagsA.count { it in tagsB } else 0
                    val sequenceEligible = mayBeSequence && aspectGap <= 0.085 && sharedTags >= 3
                    if (!mayBeAlt && !mayBeStrip && !sequenceEligible) continue

                    val blockSim = if (mayBeAlt) AiFeatureCodec.maskedBlockSimilarity(fa?.blockHash, fb?.blockHash) else 0f
                    val localDiffScore = if (mayBeAlt) AiFeatureCodec.localDiffSignatureScore(fa?.blockHash, fb?.blockHash) else 0f
                    val siglipSim = if (fa?.siglipVec != null && fb?.siglipVec != null && VisualSpace.compatible(fa.visualEngineId, fb.visualEngineId)) {
                        AiFeatureCodec.cosineFloat16Pair(fa.siglipVec, fb.siglipVec).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    val sparseSim = if (fa?.wdJtpSparse != null && fb?.wdJtpSparse != null && VisualSpace.compatible(fa.visualEngineId, fb.visualEngineId)) {
                        AiFeatureCodec.sparseCosine(fa.wdJtpSparse, fb.wdJtpSparse)
                    } else {
                        tagJaccard(tagsA, tagsB)
                    }
                    val dinoSim = if (fa?.dinov2Vec != null && fb?.dinov2Vec != null &&
                        VisualSpace.compatible(fa.visualEngineId, fb.visualEngineId)
                    ) {
                        AiFeatureCodec.cosineFloat16Pair(fa.dinov2Vec!!, fb.dinov2Vec!!).coerceIn(0f, 1f)
                    } else {
                        null
                    }
                    // #16 铁律：画面高度重叠的相邻帧只能是差分，不能抢成漫画/条漫。
                    val forceDiff = mayBeAlt && (
                        (dinoSim != null && P1Similarity.isHighOverlap(phashDist, dinoSim)) ||
                            (dinoSim == null && phashDist <= 6 && blockSim >= 0.72f)
                        )

                    val sameTw = left.twitterPrefix != null && left.twitterPrefix == right.twitterPrefix

                    // 严格差分判据：禁用推特 5 位时间前缀与 4×4 均色单独拉边；无 DINOv2 时只信极近 pHash 或多重结构印证
                    val strictDinoAlt = mayBeAlt && dinoSim != null && (
                        (dinoSim >= 0.88f && phashDist <= 12) ||
                            (dinoSim >= 0.84f && phashDist <= 10 && localDiffScore >= 0.80f)
                        )
                    val strictFallbackAlt = mayBeAlt && dinoSim == null && (
                        phashDist <= 6 ||
                            (phashDist <= 10 && (localDiffScore >= 0.82f || blockSim >= 0.78f) &&
                                (siglipSim == 0f || siglipSim >= 0.75f))
                        )
                    val visualAltScore = when {
                        forceDiff -> maxOf(0.80f, 1f - phashDist / 20f).coerceIn(0f, 1f)
                        strictDinoAlt || strictFallbackAlt -> {
                            val baseScore = maxOf(
                                (1f - phashDist / 18f).coerceIn(0f, 1f),
                                dinoSim ?: 0f,
                                localDiffScore,
                            )
                            (baseScore + if (sameTw) 0.06f else 0f).coerceIn(0f, 1f)
                        }
                        else -> 0f
                    }

                    // 严格条漫切分判据：必须真长竖图且带漫画/文字气泡特征或语义+DINOv2 连贯，绝不凭"保存时间近"拉边
                    val stripQualified = !forceDiff && visualAltScore == 0f && mayBeStrip && (
                        (mangaSignal && (siglipSim >= 0.55f || sharedTags >= 2)) ||
                            (tallerRatio >= 2.15f && (
                                siglipSim >= 0.68f ||
                                    (dinoSim != null && dinoSim in 0.48f..0.84f && sharedTags >= 2)
                                ))
                        )
                    val stripScore = if (stripQualified) {
                        val sem = (siglipSim * 0.55f + sparseSim * 0.45f).coerceIn(0f, 1f)
                        (sem * 0.65f + (if (mangaSignal) 0.24f else 0.14f) + (if (sameTw) 0.08f else 0f))
                            .coerceIn(0f, 1f)
                    } else {
                        0f
                    }

                    // 严格连续套图/漫画页：必须同画幅 + 强语义/角色/漫画信号 + DINOv2 中等连贯区间
                    val seqScore = if (!forceDiff && visualAltScore == 0f && stripScore == 0f && sequenceEligible) {
                        val sem = (siglipSim * 0.55f + sparseSim * 0.45f).coerceIn(0f, 1f)
                        val dinoMidOk = if (dinoSim != null) {
                            dinoSim in 0.52f..0.84f
                        } else {
                            sparseSim >= 0.52f && sharedTags >= 4
                        }
                        val qualified = siglipSim >= 0.72f && dinoMidOk
                        if (qualified) {
                            (sem * 0.76f + (if (mangaSignal) 0.16f else 0.08f) + (if (unusualCanvas) 0.08f else 0f))
                                .coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                    } else {
                        0f
                    }

                    val totalWeight = maxOf(visualAltScore, stripScore, seqScore)
                    if (totalWeight >= 0.56f) {
                        val edge = EdgeScore(
                            weight = totalWeight,
                            visualAltScore = visualAltScore,
                            sameTwitterPrefix = sameTw,
                            isStripEdge = stripScore > 0f && !forceDiff,
                        )
                        adj[i] += j to edge
                        adj[j] += i to edge
                        weightMap[pairKey(i.toLong(), j.toLong())] = edge
                    }
                }
            }
            onGraphProgress(n, n)

            // Mutual k-NN filtering (edge survives only if u in top-K(v) AND v in top-K(u))
            val topNeighbors = Array(n) { i ->
                adj[i].sortedByDescending { it.second.weight }
                    .take(MUTUAL_KNN_K)
                    .mapTo(HashSet()) { it.first }
            }
            val mutualAdj = Array(n) { ArrayList<Int>() }
            for (i in 0 until n) {
                for ((j, _) in adj[i]) {
                    if (i < j && j in topNeighbors[i] && i in topNeighbors[j]) {
                        mutualAdj[i] += j
                        mutualAdj[j] += i
                    }
                }
            }

            // Connected components over mutual k-NN + average-linkage cohesion pruning
            val visited = BooleanArray(n)
            for (start in 0 until n) {
                checkCancelled()
                if (visited[start] || mutualAdj[start].isEmpty()) continue
                val comp = ArrayList<Int>()
                val queue = ArrayDeque<Int>()
                visited[start] = true
                queue.add(start)
                while (queue.isNotEmpty()) {
                    val u = queue.removeFirst()
                    comp += u
                    for (v in mutualAdj[u]) {
                        if (!visited[v]) {
                            visited[v] = true
                            queue.add(v)
                        }
                    }
                }

                // Track weighted degrees so removing an outlier only updates its neighbors.
                val degree = if (comp.size > 2) {
                    val members = comp.toHashSet()
                    comp.associateWithTo(HashMap()) { node ->
                        adj[node].sumOf { (neighbor, edge) -> if (neighbor in members) edge.weight.toDouble() else 0.0 }
                    }
                } else {
                    emptyMap<Int, Double>().toMutableMap()
                }
                while (comp.size > 2) {
                    checkCancelled()
                    val weakIndex = comp.indices.minBy { degree.getValue(comp[it]) }
                    val weak = comp[weakIndex]
                    if (degree.getValue(weak) / (comp.size - 1) >= 0.48f) break
                    comp.removeAt(weakIndex)
                    degree.remove(weak)
                    for ((neighbor, edge) in adj[weak]) {
                        val previous = degree[neighbor] ?: continue
                        degree[neighbor] = previous - edge.weight
                    }
                }

                if (comp.size < 2) continue
                val members = comp.map { pool[it] }
                val ordered = members.sortedWith(
                    compareBy<MediaEntity, String>(NaturalSort.FilenameComparator) { it.displayName }
                        .thenBy { it.takenAt }
                        .thenBy { it.id },
                )
                val ids = ordered.map { it.id }

                // Skip if every pair was already grouped in Dim 1
                val filenameGroup = filenameGroupById[ids.first()]
                if (filenameGroup != null && ids.all { filenameGroupById[it] == filenameGroup }) continue

                var altEdges = 0
                var stripEdges = 0
                var totalEdges = 0
                var hasTw = false
                var strongPairSeq = false
                for (aPos in comp.indices) {
                    for (bPos in aPos + 1 until comp.size) {
                        val e = weightMap[pairKey(comp[aPos].toLong(), comp[bPos].toLong())] ?: continue
                        totalEdges++
                        if (e.visualAltScore > 0f) altEdges++
                        if (e.isStripEdge) stripEdges++
                        if (e.sameTwitterPrefix) hasTw = true
                        if (e.weight >= 0.68f) strongPairSeq = true
                    }
                }
                val possiblePairs = comp.size.toLong() * (comp.size - 1) / 2
                // ── 优先级：条漫 > 差分 ────────────────────────────────────────
                val highOverlap = isHighOverlapGroup(ordered)
                val isVerticalStrip = !highOverlap && (
                    (stripEdges > 0 && stripEdges * 2 >= totalEdges.coerceAtLeast(1)) ||
                        isVerticalStripGroup(ordered, hasVerticalPartName = false)
                    )
                val isVisualAlt = !isVerticalStrip && (
                    highOverlap || (altEdges > 0 && altEdges * 2 >= totalEdges.coerceAtLeast(1))
                    )
                // 防链式滚雪球：多图差分至少 60% 成对直接相连
                if (isVisualAlt && comp.size >= 3 && totalEdges.toLong() * 5 < possiblePairs * 3) continue
                if (!isVisualAlt && !isVerticalStrip && ordered.size < 3 && !strongPairSeq) continue

                val kind = when {
                    isVerticalStrip -> SeriesClusterKind.VERTICAL_MANGA
                    isVisualAlt -> SeriesClusterKind.VISUAL_ALT
                    else -> SeriesClusterKind.SEQUENTIAL_SET
                }
                val sig = buildSignature(kind, ids)
                if (sig !in ignoredSignatures && !alreadyGroupedInOneAlbum(ids)) {
                    val reason = when {
                        isVisualAlt -> "同构图高度一致 · 疑似局部差分 (${ordered.size}张)"
                        isVerticalStrip -> "同宽条漫 / 上下分镜拼接 (${ordered.size}张)"
                        else -> "画风/分镜/标签高度一致 (${ordered.size}张)"
                    }
                    candidates += SeriesClusterCandidate(
                        signature = sig,
                        kind = kind,
                        suggestedName = when {
                            isVisualAlt -> suggestVisualAltName(ordered)
                            isVerticalStrip -> suggestVerticalStripName(ordered, tagCache)
                            else -> suggestSequentialName(ordered, tagCache)
                        },
                        reason = reason,
                        items = ordered,
                        targetExistingAlbum = findBestTargetAlbum(ids),
                    )
                }
            }
        }

        return candidates.sortedWith(
            compareBy<SeriesClusterCandidate> { it.kind.ordinal }
                .thenByDescending { it.items.size },
        )
    }

    /** Single-image similarity tab 1: Same Character / Same Art Style (`SigLIP2` + `WD/JTP3` sparse IDF). */
    fun findSimilarByStyleOrCharacter(
        targetId: Long,
        allMedia: List<MediaEntity>,
        aiFeatures: Map<Long, MediaAiFeatureEntity> = emptyMap(),
        limit: Int = 24,
    ): List<SimilarRecommendation> {
        val target = allMedia.firstOrNull { it.id == targetId && it.trashedAt == 0L } ?: return emptyList()
        val fTarget = aiFeatures[targetId]
        val targetTags = target.tagList().filter { it !in NON_SUBJECT_TAGS }.toSet()

        val scored = ArrayList<SimilarRecommendation>()
        for (other in allMedia) {
            if (other.id == targetId || other.trashedAt != 0L) continue
            if (!target.contentHash.isNullOrBlank() && target.contentHash == other.contentHash) continue
            val fOther = aiFeatures[other.id]
            val otherTags = other.tagList().filter { it !in NON_SUBJECT_TAGS }.toSet()

            val siglip = if (fTarget?.siglipVec != null && fOther?.siglipVec != null && VisualSpace.compatible(fTarget.visualEngineId, fOther.visualEngineId)) {
                AiFeatureCodec.cosineFloat16Pair(fTarget.siglipVec, fOther.siglipVec).coerceIn(0f, 1f)
            } else {
                0f
            }
            val sparse = if (fTarget?.wdJtpSparse != null && fOther?.wdJtpSparse != null && VisualSpace.compatible(fTarget.visualEngineId, fOther.visualEngineId)) {
                AiFeatureCodec.sparseCosine(fTarget.wdJtpSparse, fOther.wdJtpSparse)
            } else {
                0f
            }
            val jaccard = tagJaccard(targetTags, otherTags)
            val tagScore = maxOf(sparse, jaccard)

            val combined = when {
                siglip > 0f && tagScore > 0f -> siglip * 0.56f + tagScore * 0.44f
                siglip > 0f -> siglip
                else -> tagScore * 0.85f
            }
            if (combined >= 0.28f || (jaccard >= 0.35f && targetTags.count { it in otherTags } >= 2)) {
                val sharedCount = targetTags.count { it in otherTags }
                val reason = when {
                    siglip >= 0.65f && sharedCount >= 3 -> "画风角色双高匹配 ($sharedCount 个共有标签)"
                    siglip >= 0.58f -> "画面语义高度相似"
                    else -> "共有 $sharedCount 个核心设定词条"
                }
                scored += SimilarRecommendation(other, combined.coerceIn(0f, 1f), reason)
            }
        }
        return scored.sortedByDescending { it.score }.take(limit)
    }

    /** Single-image similarity tab 2: Same Composition / Alt-Art Diffs (C2 bubble-masked `4x4` + pHash). */
    fun findSimilarByComposition(
        targetId: Long,
        allMedia: List<MediaEntity>,
        aiFeatures: Map<Long, MediaAiFeatureEntity> = emptyMap(),
        limit: Int = 24,
    ): List<SimilarRecommendation> {
        val target = allMedia.firstOrNull { it.id == targetId && it.trashedAt == 0L } ?: return emptyList()
        val fTarget = aiFeatures[targetId]
        val hTarget = PerceptualHash.parseHex(target.perceptualHash)
        val twTarget = extractTwitterPrefix5(target.displayName)

        val scored = ArrayList<SimilarRecommendation>()
        for (other in allMedia) {
            if (other.id == targetId || other.trashedAt != 0L) continue
            if (!target.contentHash.isNullOrBlank() && target.contentHash == other.contentHash) continue
            val fOther = aiFeatures[other.id]
            val hOther = PerceptualHash.parseHex(other.perceptualHash)

            val blockSim = AiFeatureCodec.maskedBlockSimilarity(fTarget?.blockHash, fOther?.blockHash)
            val phashSim = if (hTarget != null && hOther != null) {
                (1f - java.lang.Long.bitCount(hTarget xor hOther) / 64f).coerceIn(0f, 1f)
            } else {
                0f
            }
            val aspectOk = aspectCompatible(target, other)
            val sameTw = twTarget != null && twTarget == extractTwitterPrefix5(other.displayName)
            val aspectFactor = if (aspectOk) 1.0f else 0.72f

            val base = when {
                blockSim > 0f && phashSim > 0f -> (blockSim * 0.62f + phashSim * 0.38f) * aspectFactor
                blockSim > 0f -> blockSim * aspectFactor
                else -> phashSim * aspectFactor
            } + (if (sameTw && aspectOk) 0.12f else 0f)

            val finalScore = base.coerceIn(0f, 1f)
            if (finalScore >= 0.45f) {
                val reason = when {
                    sameTw -> "同期构图 / 疑似推特差分"
                    blockSim >= 0.72f && phashSim < 0.78f -> "去字或局部重绘差分"
                    else -> "相似分镜构图与色彩分布"
                }
                scored += SimilarRecommendation(other, finalScore, reason)
            }
        }
        return scored.sortedByDescending { it.score }.take(limit)
    }

    fun findClusterForMedia(
        mediaId: Long,
        allMedia: List<MediaEntity>,
        albums: List<AlbumWithItems>,
        ignoredSignatures: Set<String> = emptySet(),
        aiFeatures: Map<Long, MediaAiFeatureEntity> = emptyMap(),
    ): SeriesClusterCandidate? =
        detect(allMedia, albums, ignoredSignatures, aiFeatures)
            .firstOrNull { candidate -> candidate.items.any { it.id == mediaId } }

    fun encodeIgnoredSignatures(signatures: Set<String>): String {
        val arr = JSONArray()
        signatures.sorted().forEach { arr.put(it) }
        return arr.toString()
    }

    fun decodeIgnoredSignatures(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            buildSet {
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }.getOrDefault(emptySet())
    }

    internal fun extractTwitterPrefix5(displayName: String): String? {
        val stem = displayName.substringBeforeLast('.').trim()
        val match = TWITTER_ID_PATTERN.matchEntire(stem) ?: return null
        val hasUpper = stem.any { it in 'A'..'Z' }
        val hasLower = stem.any { it in 'a'..'z' }
        if (!hasUpper || !hasLower) return null
        return match.groupValues[1]
    }

    private fun isUnusualCanvas(w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0) return false
        return (w.toLong() to h.toLong()) !in STANDARD_RESOLUTIONS
    }

    internal fun isLikelyScreenshot(entity: MediaEntity): Boolean {
        if (SCREENSHOT_NAME_PATTERN.matches(entity.displayName.substringBeforeLast('.'))) return true
        val w = entity.width
        val h = entity.height
        if (w <= 0 || h <= 0) return false
        return (w.toLong() to h.toLong()) in STANDARD_RESOLUTIONS
    }

    /**
     * 单图条漫硬规则：原图高 >= 宽 * 2.2。
     *
     * 这个阈值把"竖构图的普通照片/截图"（9:16 = 1.78）排除在外，
     * 只命中真正上下拼接的条漫分镜。
     */
    internal fun isWebtoonAspect(entity: MediaEntity): Boolean {
        val w = entity.width
        val h = entity.height
        if (w <= 0 || h <= 0) return false
        return h.toFloat() >= w.toFloat() * WEBTOON_ASPECT_THRESHOLD
    }

    private fun isVerticalStripGroup(
        items: List<MediaEntity>,
        hasVerticalPartName: Boolean,
    ): Boolean {
        if (items.size < 2) return false
        val valid = items.filter { it.width > 0 && it.height > 0 }
        if (hasVerticalPartName && valid.all { it.height >= it.width }) {
            return true
        }
        if (valid.size * 5 < items.size * 3) return false
        val tall = valid.filter { it.height >= it.width * 1.45f }
        if (tall.size * 5 < items.size * 3) return false
        val maxW = valid.maxOf { it.width }
        val minW = valid.minOf { it.width }
        if (maxW - minW > maxOf(6, (maxW * 0.025f).toInt())) return false
        val distinctHeights = valid.map { it.height }.distinct().size
        val hasLongWebtoonRatio = valid.any { it.height >= it.width * 2.15f && isUnusualCanvas(it.width, it.height) }
        return distinctHeights >= 2 || hasLongWebtoonRatio
    }

    private fun suggestVerticalStripName(
        items: List<MediaEntity>,
        tagCache: Map<Long, Set<String>>,
    ): String {
        val stems = items.map { it.displayName.substringBeforeLast('.').trim() }
        val common = longestCommonPrefix(stems).trim('_', '-', ' ', '(', '[')
        if (common.length >= 3 && common.lowercase() !in GENERIC_STEMS) {
            return "${common.take(32)} · 条漫"
        }
        val topTags = items.flatMap { tagCache[it.id].orEmpty() }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(2)
            .map { it.key }
        return if (topTags.isNotEmpty()) {
            "${topTags.joinToString("·")} · 条漫".take(40)
        } else {
            "上下条漫 (${items.size}张)"
        }
    }

    private fun tagJaccard(a: Set<String>, b: Set<String>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val shared = a.count { it in b }
        val union = (a.size + b.size - shared).coerceAtLeast(1)
        return shared.toFloat() / union
    }

    private fun buildSignature(kind: SeriesClusterKind, ids: List<Long>): String =
        "${kind.name}:${ids.sorted().joinToString(",")}"

    private fun pairKey(a: Long, b: Long): Long {
        val lo = minOf(a, b)
        val hi = maxOf(a, b)
        return (lo shl 32) xor hi
    }

    private fun aspectCompatible(a: MediaEntity, b: MediaEntity, maxLogDiff: Double = 0.085): Boolean {
        if (a.width <= 0 || a.height <= 0 || b.width <= 0 || b.height <= 0) return true
        val ra = a.width.toDouble() / a.height.toDouble()
        val rb = b.width.toDouble() / b.height.toDouble()
        return abs(ln(ra / rb)) <= maxLogDiff
    }

    private fun deduplicateByContentHash(items: List<MediaEntity>): List<MediaEntity> {
        val seenHashes = HashSet<String>()
        val result = ArrayList<MediaEntity>(items.size)
        items.forEach { item ->
            val hash = item.contentHash
            if (hash.isNullOrBlank() || seenHashes.add(hash)) {
                result += item
            }
        }
        return result
    }

    private fun suggestVisualAltName(items: List<MediaEntity>): String {
        val stems = items.map { it.displayName.substringBeforeLast('.').trim() }
        val common = longestCommonPrefix(stems).trim('_', '-', ' ', '(', '[')
        if (common.length >= 3 && common.lowercase() !in GENERIC_STEMS) {
            return "${common.take(32)} · 差分"
        }
        val topTags = items.flatMap { it.tagList() }
            .filter { it !in NON_SUBJECT_TAGS }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(2)
            .map { it.key }
        return if (topTags.isNotEmpty()) {
            "${topTags.joinToString("·")} · 差分".take(40)
        } else {
            "视觉差分 (${items.size}张)"
        }
    }

    private fun suggestSequentialName(
        items: List<MediaEntity>,
        tagCache: Map<Long, Set<String>>,
    ): String {
        val topTags = items.flatMap { tagCache[it.id].orEmpty() }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(2)
            .map { it.key }
        return if (topTags.isNotEmpty()) {
            "${topTags.joinToString("·")} 套图".take(40)
        } else {
            "连续套图 (${items.first().width}×${items.first().height})"
        }
    }

    private fun longestCommonPrefix(strings: List<String>): String {
        if (strings.isEmpty()) return ""
        var prefix = strings.first()
        for (i in 1 until strings.size) {
            val s = strings[i]
            val limit = minOf(prefix.length, s.length)
            var idx = 0
            while (idx < limit && prefix[idx].equals(s[idx], ignoreCase = true)) idx++
            prefix = prefix.substring(0, idx)
            if (prefix.isEmpty()) break
        }
        return prefix
    }
}
