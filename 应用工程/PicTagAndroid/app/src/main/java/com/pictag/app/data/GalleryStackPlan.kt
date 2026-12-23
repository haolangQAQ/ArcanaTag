package com.pictag.app.data

internal object GalleryStackPlan {
    /** Assign a distinct active cover per album, moving an earlier choice only if necessary. */
    fun assign(options: Map<Long, List<Long>>): Map<Long, Long> {
        val owner = linkedMapOf<Long, Long>()
        val assigned = mutableMapOf<Long, Long>()
        for (album in options.keys.sortedWith(compareBy<Long> { options.getValue(it).size }.thenBy { it })) {
            val queue = ArrayDeque<Long>()
            val parent = mutableMapOf(album to album)
            queue.addLast(album)
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                val ids = options.getValue(current)
                val free = ids.firstOrNull { it !in owner }
                if (free != null) {
                    var id: Long = free
                    var node = current
                    while (true) {
                        owner[id] = node
                        val previous = assigned.put(node, id) ?: break
                        id = previous
                        node = parent.getValue(node)
                    }
                    break
                }
                for (id in ids) {
                    val next = owner[id] ?: continue
                    if (next !in parent) {
                        parent[next] = current
                        queue.addLast(next)
                    }
                }
            }
        }
        return owner
    }

    fun matches(item: MediaEntity, kind: String, rating: String): Boolean =
        item.trashedAt == 0L && when (kind) {
            "image" -> item.mediaType != "video"
            "video" -> item.mediaType == "video"
            else -> true
        } && when (rating) {
            "yes" -> item.isR18
            "no" -> !item.isR18
            "confirmed" -> !item.ratingReview || item.manualR18 != null
            "review" -> item.ratingReview && item.manualR18 == null
            else -> true
        }
}
