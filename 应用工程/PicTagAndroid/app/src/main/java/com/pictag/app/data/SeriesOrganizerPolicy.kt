package com.pictag.app.data

/** One actionable group per item. Exact duplicates stay in the duplicate review workflow. */
internal object SeriesOrganizerPolicy {
    fun uniqueImages(rows: List<MediaEntity>, pixelKey: (MediaEntity) -> String?): List<MediaEntity> {
        val content = HashSet<String>()
        val pixels = HashSet<String>()
        return rows.sortedBy { it.id }.filter { item ->
            val hash = item.contentHash?.takeIf { it.isNotBlank() }
            val pixel = pixelKey(item)
            val freshContent = hash == null || content.add(hash)
            val freshPixel = pixel == null || pixels.add(pixel)
            freshContent && freshPixel
        }
    }

    fun combine(
        verified: List<SeriesClusterCandidate>,
        near: List<DuplicateScanGroup>,
        active: Map<Long, MediaEntity>,
    ): List<SeriesClusterCandidate> {
        val claimed = HashSet<Long>()
        val output = mutableListOf<SeriesClusterCandidate>()
        fun add(candidate: SeriesClusterCandidate) {
            val members = candidate.items.mapNotNull { active[it.id] }.distinctBy { it.id }.filterNot { it.id in claimed }
            if (members.size < 2) return
            val signature = candidate.kind.name + ":" + members.map { it.id }.sorted().joinToString(",")
            claimed.addAll(members.map { it.id })
            output += candidate.copy(items = members, signature = signature)
        }
        // Keep explicit page series intact. Verified visual matches fill gaps in the graph.
        verified.filter { it.isFilenameMatched || it.kind == SeriesClusterKind.VERTICAL_MANGA }
            .sortedByDescending { it.items.size }.forEach(::add)
        verified.filter { !it.isFilenameMatched && it.kind == SeriesClusterKind.VISUAL_ALT }
            .sortedByDescending { it.items.size }.forEach(::add)
        for (group in near.sortedByDescending { it.items.size }) {
            if (group.isExact || group.evidence != DuplicateEvidence.VISUAL_NEAR) continue
            val members = group.items.filter { it.id in active && it.id !in claimed }
            if (members.size < 2) continue
            val name = members.first().displayName.substringBeforeLast('.').take(32).ifBlank { "图片" }
            add(SeriesClusterCandidate("", SeriesClusterKind.VISUAL_ALT, "$name · 差分",
                "构图相近，待确认 · 共 ${members.size} 张", members))
        }
        verified.filter { !it.isFilenameMatched && it.kind == SeriesClusterKind.SEQUENTIAL_SET }
            .sortedByDescending { it.items.size }.forEach(::add)
        return output.sortedWith(compareBy<SeriesClusterCandidate> { it.kind.ordinal }.thenByDescending { it.items.size })
    }
}
