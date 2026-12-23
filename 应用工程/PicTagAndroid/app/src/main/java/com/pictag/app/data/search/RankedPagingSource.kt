package com.pictag.app.data

import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlinx.coroutines.CancellationException

/** Only keys are retained. Room materializes one visible page at a time, in rank order. */
internal class RankedPagingSource<T : Any>(
    private val keys: List<SearchCursor>,
    private val loadRows: suspend (List<Long>) -> List<T>,
    private val id: (T) -> Long,
) : PagingSource<Int, T>() {
    override fun getRefreshKey(state: PagingState<Int, T>): Int? =
        state.anchorPosition?.let { (it - state.config.initialLoadSize / 2).coerceAtLeast(0) }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, T> = try {
        val anchor = (params.key ?: 0).coerceIn(0, keys.size)
        val size = params.loadSize.coerceIn(1, 500)
        val before = params is LoadParams.Prepend
        val start = if (before) maxOf(0, anchor - size) else anchor
        val end = if (before) anchor else minOf(keys.size, anchor + size)
        val ids = keys.subList(start, end).map { it.mediaId }
        val rows = if (ids.isEmpty()) emptyMap() else loadRows(ids).associateBy(id)
        LoadResult.Page(
            data = ids.mapNotNull(rows::get),
            prevKey = start.takeIf { it > 0 },
            nextKey = end.takeIf { it < keys.size },
            itemsBefore = start,
            itemsAfter = keys.size - end,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        LoadResult.Error(e)
    }
}
