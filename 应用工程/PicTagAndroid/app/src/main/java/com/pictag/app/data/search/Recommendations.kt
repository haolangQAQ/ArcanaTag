package com.pictag.app.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class AlbumCoverScore(val mediaId: Long, val aestheticScore: Float)

data class SeriesFeatureProjection(
    val mediaId: Long, val siglipVec: ByteArray?, val dinov2Vec: ByteArray?, val wdJtpSparse: ByteArray?,
    val blockHash: ByteArray?, val textRatio: Float, val updatedAt: Long, val visualEngineId: String,
) {
    fun feature() = MediaAiFeatureEntity(mediaId, siglipVec, dinov2Vec, wdJtpSparse, blockHash,
        textRatio = textRatio, updatedAt = updatedAt, visualEngineId = visualEngineId)
}

internal suspend fun MediaDao.recommend(id: Long, limit: Int, composition: Boolean): List<SimilarRecommendation> {
    if (limit <= 0) return emptyList()
    val target = get(id)?.takeIf { it.trashedAt == 0L } ?: return emptyList()
    val anchor = getAiFeature(id)
    var after = 0L
    var best = emptyList<SimilarRecommendation>()
    while (true) {
        currentCoroutineContext().ensureActive()
        val batch = recommendationBatch(after)
        if (batch.isEmpty()) break
        after = batch.last().id
        val rows = seriesFeatures(batch.map { it.id }).associateByTo(HashMap(), { it.mediaId }, { it.feature() })
        if (anchor != null) rows[id] = anchor
        val candidates = batch + target
        val top = if (composition) SeriesClusterDetector.findSimilarByComposition(id, candidates, rows, limit)
            else SeriesClusterDetector.findSimilarByStyleOrCharacter(id, candidates, rows, limit)
        best = (best + top).sortedByDescending { it.score }.take(limit)
    }
    return best
}
