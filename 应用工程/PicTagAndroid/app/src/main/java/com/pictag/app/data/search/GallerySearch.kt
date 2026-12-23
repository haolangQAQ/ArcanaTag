package com.pictag.app.data

import androidx.room.InvalidationTracker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal object VisualSpace {
    private val full = listOf(AiEngineRegistry.ID_MATTO_V1, AiEngineRegistry.ID_FORTUNA_V1)
    fun engines(id: String) = if (id in full) full else listOf(id)
    fun compatible(left: String, right: String) = left == right || (left in full && right in full)
    fun selected(id: String) = AiEngineRegistry.byId(id)?.takeIf { it.role == AiEngineRole.VISUAL }?.id
        ?: AiEngineRegistry.ID_MATTO_V1
}

internal data class SearchRanking(
    val rows: List<SearchCursor>, val exact: Int, val narrower: Int, val semanticCount: Int,
    val mode: SemanticSearchMode, val missing: Int?,
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal class GallerySearch(
    database: AppDatabase,
    private val autoTagger: AutoTagger,
    private val tagDictionary: ConceptDictionary,
    private val withConceptQuery: (MediaFilterState) -> MediaFilterState,
    private val selectedEngine: MutableStateFlow<String?>,
) {
    private val mediaDao = database.mediaDao()
    private val generation = MutableStateFlow(0L)
    private val lock = Mutex()
    private data class Key(val filter: MediaFilterState, val engine: String, val revision: Long, val version: Long)
    private var cache: Pair<Key, SearchRanking>? = null
    private val observer = object : InvalidationTracker.Observer("media_ai_features", "media", "media_tag", "media_concept") {
        override fun onInvalidated(tables: Set<String>) {
            generation.value++
        }
    }
    init { database.invalidationTracker.addWeakObserver(observer) }

    fun observe(filter: MediaFilterState) =
        combine(generation, ConceptDictionary.changes, selectedEngine) { version, revision, engine ->
            Key(filter, engine ?: autoTagger.visualEngineId, revision, version)
        }.conflate().map {
            kotlinx.coroutines.delay(160)
            ranking(filter, it.engine)
        }.flowOn(Dispatchers.IO)

    suspend fun ranking(
        filter: MediaFilterState,
        engine: String = selectedEngine.value ?: autoTagger.visualEngineId,
        refresh: Boolean = false,
    ) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val key = Key(filter, engine, ConceptDictionary.changes.value, generation.value)
                cache?.takeIf { !refresh && it.first == key }?.second ?: build(filter, engine).also { cache = key to it }
            }
        }

    private suspend fun build(filter: MediaFilterState, engine: String): SearchRanking {
        val chip = filter.selectedTags.singleOrNull()?.takeIf { filter.query.isBlank() }
        val selected = chip?.let(tagDictionary::searchTerm)
        val literal = filter.query.trim()
        val parsed = if (selected != null) listOf(selected) else tagDictionary.parse(literal)
        val custom = literal.isNotBlank() && parsed.none { it.negative || it.ids.isNotEmpty() } &&
            mediaDao.hasActiveTag(literal)
        val terms = if (custom) listOf(ConceptTerm(literal, emptySet(), setOf(literal))) else parsed
        if (literal.isNotBlank() && terms.isEmpty()) {
            return SearchRanking(emptyList(), 0, 0, 0, SemanticSearchMode.LEXICAL_ONLY_NO_QUERY, null)
        }
        val positive = terms.filterNot { it.negative }
        val base = if (selected == null) filter else filter.copy(selectedTags = emptyList())
        val eligibility = withConceptQuery(base.copy(query = "")).copy(
            collapseClusterStacks = false,
        )
        suspend fun idsFor(criteria: List<ConceptTerm>): List<Long> =
            mediaDao.filteredIds(MediaQueryBuilder.buildIdsQuery(eligibility.copy(queryTerms = criteria)))

        val exact = idsFor(terms)
        val seen = exact.toHashSet()
        val expanded = terms.map(tagDictionary::expand)
        // buildIdsQuery already applies buildOrderBy (time / name / tagged); reuse that
        // ordered sequence as the intra-tier baseline for explicit field sorts.
        val expandedIds = if (terms == expanded) exact else idsFor(expanded)
        val narrower = if (terms == expanded) emptyList() else expandedIds.filter(seen::add)
        val manual = positive.flatMap { it.ids }.distinct().chunked(400)
            .flatMap { mediaDao.manuallyTagged(it) }.toHashSet()
        val rows = ArrayList<SearchCursor>()
        exact.forEach { id -> rows += SearchCursor(SearchTier.EXACT, if (id in manual) 2f else 1f, id) }
        narrower.forEach { id -> rows += SearchCursor(SearchTier.NARROWER, 1f, id) }
        // A known tag is a required condition. Neither an image embedding nor a
        // single frame can stand in for it, even when the cosine is perfect.
        val required = expanded.filter { it.negative || it.ids.isNotEmpty() }
        val free = positive.filter { it.ids.isEmpty() }.joinToString(" ") { it.label }
        val allowText = !custom && filter.query.isNotBlank() && free.count { it.isLetterOrDigit() } >= 2 &&
            terms.isNotEmpty() && !filter.query.trim().let {
                (it.startsWith('"') && it.endsWith('"')) || (it.startsWith('“') && it.endsWith('”'))
            }
        val vector = if (!allowText) null else autoTagger.encodeTextQuery(free)?.takeIf {
            it.size == AiFeatureCodec.IMAGE_SEMANTIC_DIM && it.all(Float::isFinite) && it.any { v -> v != 0f }
        }
        val enabled = vector != null
        var missing = 0
        var valid = 0
        var requiredIds: List<Long> = emptyList()
        if (vector != null) {
            val engines = VisualSpace.engines(engine)
            val proposals = ArrayList<SearchCursor>()
            var sum = 0.0
            var sumSquares = 0.0
            var best = -1f
            requiredIds = idsFor(required)
            for (ids in requiredIds.chunked(400)) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                missing += ids.size
                for (row in mediaDao.searchVectorBatch(ids, engines)) {
                    val bytes = row.siglipVec
                    if (!AiFeatureCodec.semanticSpaceCompatible(bytes, vector) ||
                        !AiFeatureCodec.validVector(bytes, vector.size)) continue
                    missing--
                    if (row.mediaId in seen) continue
                    val global = AiFeatureCodec.cosineFloat16VsFloat(bytes, vector)
                    val scene = SceneVectors.decode(row.sceneVectors)?.bestMatch(vector)
                    // Multiple frame comparisons give a video more chances to match by accident.
                    val sceneScore = (scene?.second ?: -1f) - 0.035f
                    val score = maxOf(global, sceneScore)
                    if (!score.isFinite()) continue
                    valid++
                    sum += score
                    sumSquares += score * score
                    best = maxOf(best, score)
                    if (score >= 0.14f) proposals += SearchCursor(
                        SearchTier.SEMANTIC, score, row.mediaId, scene?.takeIf { sceneScore > global }?.first,
                    )
                }
            }
            // Never pad the list to a quota. Reject a weak tail even for a large library.
            val mean = sum / valid.coerceAtLeast(1)
            val deviation = kotlin.math.sqrt((sumSquares / valid.coerceAtLeast(1) - mean * mean).coerceAtLeast(0.0))
            val cutoff = if (valid >= 24) (mean + 2.5 * deviation).toFloat().coerceIn(0.14f, 0.30f) else 0.18f
            val floor = maxOf(cutoff, minOf(best - 0.06f, 0.32f))
            proposals.filterTo(rows) { it.score >= floor }
        }
        if (filter.sortBy in FIELD_SORTS) {
            // hotfix.15: the ranked path still decides WHICH items are candidates (concept
            // expansion, manual-tag weighting, semantic fusion), but when the user picked an
            // explicit field sort the order inside each tier follows the same SQL ORDER BY
            // baseline instead of collapsing to tier/score/mediaId.
            val order = HashMap<Long, Int>((expandedIds.size + requiredIds.size).coerceAtLeast(16))
            expandedIds.forEachIndexed { index, id -> order[id] = index }
            requiredIds.forEachIndexed { index, id -> order.putIfAbsent(id, index) }
            rows.sortWith(
                compareBy<SearchCursor> { it.tier }
                    .thenBy { order[it.mediaId] ?: Int.MAX_VALUE }
                    .thenByDescending { it.score }
                    .thenBy { it.mediaId },
            )
        } else {
            rows.sortWith(SearchCursor.order)
        }
        val mode = when {
            positive.isEmpty() -> SemanticSearchMode.LEXICAL_ONLY_NO_QUERY
            !allowText -> SemanticSearchMode.LEXICAL_ONLY_TAGS
            !enabled -> SemanticSearchMode.LEXICAL_ONLY_NO_TEXT_TOWER
            valid == 0 -> SemanticSearchMode.LEXICAL_ONLY_INCOMPATIBLE
            else -> SemanticSearchMode.FULL
        }
        return SearchRanking(rows, exact.size, narrower.size, rows.size - seen.size, mode, missing.takeIf { enabled })
    }

    /** Explicit field sorts exposed by the sort panel; all other values keep relevance order. */
    private val FIELD_SORTS = setOf("time", "name", "tagged")

    suspend fun semanticSearch(
        engine: String, query: String, baseFilter: MediaFilterState, limit: Int = 60,
        includeExact: Boolean = true, after: SearchCursor? = null,
    ): SemanticSearchOutcome {
        if (query.isBlank()) return SemanticSearchOutcome(emptyList(), SemanticSearchMode.LEXICAL_ONLY_NO_QUERY)
        // The first request can race Room's asynchronous invalidation after a write.
        val r = ranking(baseFilter.copy(query = query), engine, refresh = after == null)
        val offset = if (after == null) {
            if (includeExact) 0 else r.exact
        } else {
            // hotfix.15: rows may be ordered by an explicit field sort, so locate the cursor
            // by identity instead of assuming SearchCursor.order (binarySearch is invalid then).
            val index = r.rows.indexOfFirst { it.mediaId == after.mediaId && it.tier == after.tier }
            if (index >= 0) index + 1
            else r.rows.binarySearch(after, SearchCursor.order).let { if (it < 0) -it - 1 else it + 1 }
        }
        val end = minOf(offset + limit.coerceIn(1, 500), r.rows.size)
        val keys = r.rows.subList(offset, end)
        val media = if (keys.isEmpty()) emptyMap() else mediaDao.activeMediaByIds(keys.map { it.mediaId }).associateBy { it.id }
        val hits = keys.mapNotNull { key ->
            media[key.mediaId]?.let { SemanticSearchHit(it.toUi().copy(semanticMatchMs = key.matchMs), key.score, key.tier) }
        }
        return SemanticSearchOutcome(hits = hits, mode = r.mode,
            next = if (end < r.rows.size) keys.lastOrNull() else null,
            exactCount = r.exact, narrowerCount = r.narrower,
            semanticCount = r.semanticCount, missingVectors = r.missing)
    }
}
