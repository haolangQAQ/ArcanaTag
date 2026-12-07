package com.pictag.app.data

/**
 * #2 大图浏览器的定位逻辑。
 *
 * 浏览器里真正渲染的是 `activeIds`，它会随「阅读模式 / 差分锁 / 视频过滤」变化，
 * 与调用方传进来的 `viewerIds` 并不是同一个列表。任何拿裸 position 下标的做法
 * 都会在列表被过滤后错位，所以统一用 mediaId 定位。
 */
object ViewerLocator {
    /**
     * 在 [ids] 里找 [mediaId] 的位置。
     *
     * - 命中返回真实下标；
     * - 找不到（被过滤掉 / 已删除）回退到 0；
     * - 空列表返回 0（调用方会自行处理空态）。
     */
    fun indexOf(ids: List<Long>, mediaId: Long?): Int {
        if (ids.isEmpty()) return 0
        val idx = mediaId?.let { ids.indexOf(it) } ?: -1
        return if (idx >= 0) idx else 0
    }

    /**
     * 列表内容变化后重新锚定，保证「还是同一张」。
     *
     * 用变化前 [previousIndex] 指向的 mediaId 去新列表 [nextIds] 里定位；
     * 该条目被过滤掉时退化为「夹紧到合法范围」，绝不跳到第一张。
     */
    fun reanchorIndex(previousIds: List<Long>, previousIndex: Int, nextIds: List<Long>): Int {
        if (nextIds.isEmpty()) return 0
        val lastIndex = nextIds.lastIndex
        if (previousIds.isEmpty()) return previousIndex.coerceIn(0, lastIndex)
        val previousId = previousIds.getOrNull(previousIndex) ?: return previousIndex.coerceIn(0, lastIndex)
        val resolved = nextIds.indexOf(previousId)
        return if (resolved >= 0) resolved else previousIndex.coerceIn(0, lastIndex)
    }
}

/**
 * #14 画廊列表的「原地更新」策略。
 *
 * 点赞只影响单条数据，不应该重建整个列表，更不应该让卡片带着弹簧动画乱飞。
 */
object GalleryListPolicy {
    /**
     * 只有「展开 / 收起堆叠」这种整列会重排的场景才需要位移动画。
     * 普通浏览时的分页刷新（收藏、打标回写都会触发 Room 失效）必须关掉，
     * 否则占位符 key 换成 mediaId key 的瞬间，所有卡片会按弹簧动画重新落位。
     */
    fun shouldAnimatePlacement(stackExpanded: Boolean): Boolean = stackExpanded

    /**
     * 收藏状态的乐观覆盖：只改 [MediaItem.favorite]，id / 顺序 / 其它字段保持原样，
     * 保证列表在下一帧就能原地更新。
     */
    fun withOptimisticFavorite(item: MediaItem, override: Boolean?): MediaItem =
        if (override == null || override == item.favorite) item else item.copy(favorite = override)
}
