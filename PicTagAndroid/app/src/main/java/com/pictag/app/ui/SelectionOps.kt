package com.pictag.app.ui

/**
 * 第 5 批 · 全选 / 反选的纯逻辑。
 *
 * 抽成纯函数的原因：四个多选页面（图库、相册详情、本地选图器、回收站）都有这套操作，
 * 但"反选"的语义很容易写错（应当只对**当前可见列表**取补集，而不是对全库）。
 * 这里钉死语义并单测覆盖，UI 层只负责调用。
 */
object SelectionOps {

    /**
     * 泛型全选：在已选集合上并入 [visibleKeys]。
     * 只并入可见项，避免"看不见的也被选上"。
     */
    fun <T> selectAllKeys(current: Set<T>, visibleKeys: Collection<T>): Set<T> {
        if (visibleKeys.isEmpty()) return current
        return current + visibleKeys
    }

    /**
     * 泛型反选：**只对当前可见列表**取补集，可见列表之外的选择保持不变。
     */
    fun <T> invertKeys(current: Set<T>, visibleKeys: Collection<T>): Set<T> {
        if (visibleKeys.isEmpty()) return current
        val visible = visibleKeys.toSet()
        val outside = current.filterNot { it in visible }.toSet()
        val flipped = visible.filterNot { it in current }.toSet()
        return outside + flipped
    }

    /** 当前可见项是否已全部选中（用于把按钮文案切成"取消全选"）。 */
    fun <T> isAllKeysSelected(current: Set<T>, visibleKeys: Collection<T>): Boolean {
        if (visibleKeys.isEmpty()) return false
        return current.containsAll(visibleKeys)
    }

    /**
     * 泛型「全选 / 取消全选」一键切换：已全选则清空可见项，否则选中全部可见项。
     * 可见范围之外的选择始终保留。
     */
    fun <T> toggleSelectAllKeys(current: Set<T>, visibleKeys: Collection<T>): Set<T> {
        if (visibleKeys.isEmpty()) return current
        val visible = visibleKeys.toSet()
        return if (current.containsAll(visible)) {
            current.filterNot { it in visible }.toSet()
        } else {
            current + visible
        }
    }

    /**
     * 全选：在已选集合上并入 [visibleIds]。
     * 只并入可见项，避免"看不见的也被选上"。
     */
    fun selectAll(current: Set<Long>, visibleIds: Collection<Long>): Set<Long> =
        selectAllKeys(current, visibleIds)

    /**
     * 反选：**只对当前可见列表**取补集，可见列表之外的选择保持不变。
     *
     * 例如可见 [1,2,3]、已选 {2,4} → 结果 {1,3,4}（4 不在可见范围内，保持已选）。
     */
    fun invert(current: Set<Long>, visibleIds: Collection<Long>): Set<Long> =
        invertKeys(current, visibleIds)

    /** 当前可见项是否已全部选中（用于把按钮文案切成"取消全选"）。 */
    fun isAllSelected(current: Set<Long>, visibleIds: Collection<Long>): Boolean =
        isAllKeysSelected(current, visibleIds)

    /**
     * 「全选 / 取消全选」一键切换：已全选则清空可见项，否则选中全部可见项。
     * 可见范围之外的选择始终保留。
     */
    fun toggleSelectAll(current: Set<Long>, visibleIds: Collection<Long>): Set<Long> =
        toggleSelectAllKeys(current, visibleIds)

    /** 多选模式下删除/移出后，把已选集合收敛到仍存在的项（避免残留 id 引发误操作）。 */
    fun retainExisting(current: Set<Long>, existingIds: Collection<Long>): Set<Long> {
        val existing = existingIds.toSet()
        return current.filter { it in existing }.toSet()
    }
}
