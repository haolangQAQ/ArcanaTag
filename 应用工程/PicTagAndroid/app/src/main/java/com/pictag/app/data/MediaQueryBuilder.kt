package com.pictag.app.data

import androidx.compose.runtime.Immutable
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import org.json.JSONArray
import org.json.JSONObject

@Immutable
data class MediaFilterState(
    val favoritesOnly: Boolean = false,
    val mediaKind: String = "all", // all / image / video
    val r18: String = "all", // all / yes / no
    val selectedTags: List<String> = emptyList(),
    val tagMatchMode: String = "and", // and / or
    val excludedTags: List<String> = emptyList(), // NOT tags
    val tagCountMode: String = "all", // all / untagged / sparse (<2 tags)
    val query: String = "",
    val sortBy: String = "time", // time / name / aesthetic / shuffle / tagged
    val sortAsc: Boolean = false,
    val shuffleSeed: Int = 1,
    val collapseClusterStacks: Boolean = false,
    /** 自动堆叠的相册 id（来自 DataStore 总开关 + 单夹显式关闭）。 */
    val autoStackAlbumIds: Set<Long> = emptySet(),
    // Ephemeral. UI and SQL use the same cover assignment, including overlapping albums.
    internal val stackCoverIds: Set<Long>? = null,
    internal val queryTerms: List<ConceptTerm> = emptyList(),
    internal val tagTerms: Map<String, ConceptTerm> = emptyMap(),
) {
    val hasActiveCriteria: Boolean
        get() = favoritesOnly ||
            mediaKind != "all" ||
            r18 != "all" ||
            selectedTags.isNotEmpty() ||
            excludedTags.isNotEmpty() ||
            tagCountMode != "all" ||
            query.isNotBlank()

    fun toJson(): String {
        val obj = JSONObject()
        obj.put("favoritesOnly", favoritesOnly)
        obj.put("mediaKind", mediaKind)
        obj.put("r18", r18)
        obj.put("selectedTags", JSONArray(selectedTags.distinct()))
        obj.put("tagMatchMode", tagMatchMode)
        obj.put("excludedTags", JSONArray(excludedTags.distinct()))
        obj.put("tagCountMode", tagCountMode)
        obj.put("query", query)
        obj.put("sortBy", sortBy)
        obj.put("sortAsc", sortAsc)
        obj.put("shuffleSeed", shuffleSeed)
        obj.put("collapseClusterStacks", collapseClusterStacks)
        obj.put("autoStackAlbumIds", JSONArray(autoStackAlbumIds.toList()))
        return obj.toString()
    }

    fun summaryText(): String {
        val parts = mutableListOf<String>()
        if (favoritesOnly) parts += "仅收藏"
        when (mediaKind) {
            "image" -> parts += "图片"
            "video" -> parts += "视频"
        }
        when (r18) {
            "yes" -> parts += "仅 R18"
            "no" -> parts += "常规"
            "confirmed" -> parts += "隐藏待复核"
            "review" -> parts += "分级待复核"
        }
        when (tagCountMode) {
            "untagged" -> parts += "无标签"
            "sparse" -> parts += "少标签(<2)"
        }
        if (selectedTags.isNotEmpty()) {
            val joiner = if (tagMatchMode == "or") " | " else " & "
            parts += selectedTags.take(3).joinToString(joiner) +
                if (selectedTags.size > 3) " +${selectedTags.size - 3}" else ""
        }
        if (excludedTags.isNotEmpty()) {
            parts += "排除:" + excludedTags.take(2).joinToString(",") +
                if (excludedTags.size > 2) "+${excludedTags.size - 2}" else ""
        }
        if (query.isNotBlank()) {
            parts += "「${query.trim()}」"
        }
        return if (parts.isEmpty()) "全部馆藏" else parts.joinToString(" · ")
    }

    companion object {
        fun fromJson(raw: String): MediaFilterState = try {
            val obj = JSONObject(raw)
            fun readList(key: String): List<String> {
                val arr = obj.optJSONArray(key) ?: return emptyList()
                return (0 until arr.length())
                    .mapNotNull { i -> arr.optString(i).trim().takeIf { it.isNotEmpty() } }
                    .distinct()
            }
            MediaFilterState(
                favoritesOnly = obj.optBoolean("favoritesOnly", false),
                mediaKind = obj.optString("mediaKind", "all").ifBlank { "all" },
                r18 = obj.optString("r18", "all").ifBlank { "all" },
                selectedTags = readList("selectedTags"),
                tagMatchMode = obj.optString("tagMatchMode", "and")
                    .lowercase()
                    .let { if (it == "or") "or" else "and" },
                excludedTags = readList("excludedTags"),
                tagCountMode = obj.optString("tagCountMode", "all")
                    .lowercase()
                    .let { if (it in setOf("untagged", "sparse")) it else "all" },
                query = obj.optString("query", ""),
                sortBy = obj.optString("sortBy", "time").let {
                    if (it in setOf("name", "aesthetic", "shuffle", "tagged")) it else "time"
                },
                sortAsc = obj.optBoolean("sortAsc", false),
                shuffleSeed = obj.optInt("shuffleSeed", 1),
                collapseClusterStacks = obj.optBoolean("collapseClusterStacks", false),
                autoStackAlbumIds = runCatching {
                    val arr = obj.optJSONArray("autoStackAlbumIds") ?: JSONArray()
                    (0 until arr.length()).mapNotNull { arr.optLong(it, -1L).takeIf { id -> id > 0 } }.toSet()
                }.getOrDefault(emptySet()),
            )
        } catch (_: Exception) {
            MediaFilterState()
        }
    }
}

/**
 * Builds parameterized SQL queries against the normalized `media` + `media_tag`
 * schema, supporting AND / OR / NOT boolean tag algebra and untagged/sparse-tag filters.
 */
object MediaQueryBuilder {
    /**
     * 标签筛选的产品上限（WP6 9.1）。
     *
     * SQLite 绑定变量上限是 999：包含/排除标签 + 查询条件必须留足余量。
     * 超过上限时由上层显式拒绝并提示，**不静默截断**筛选语义。
     */
    const val MAX_TAG_FILTERS = 400

    /** 单条 `IN (...)` 的分块大小，避免一次塞入过多占位符。 */
    private const val TAG_CHUNK = 200

    fun exceedsTagFilterLimit(filter: MediaFilterState): Boolean =
        filter.selectedTags.distinct().size + filter.excludedTags.distinct().size > MAX_TAG_FILTERS

    private fun fromClause(filter: MediaFilterState): String =
        if (filter.sortBy == "aesthetic") {
            "media m LEFT JOIN media_ai_features af ON af.mediaId = m.id"
        } else {
            "media m"
        }

    fun buildPagedQuery(filter: MediaFilterState): SupportSQLiteQuery {
        val args = ArrayList<Any>()
        val where = buildWhere(filter, args)
        val orderBy = buildOrderBy(filter)
        return SimpleSQLiteQuery(
            "SELECT m.* FROM ${fromClause(filter)} WHERE $where ORDER BY $orderBy",
            args.toTypedArray(),
        )
    }

    private const val gridColumns = "m.id, m.displayName, m.mimeType, m.mediaType, m.encryptedThumbName, " +
            "m.sizeBytes, m.width, m.height, m.durationMs, m.takenAt, m.importedAt, m.isR18, m.favorite, m.tagStatus, " +
            "m.tagsUpdatedAt, " +
            "(SELECT tag FROM media_tag WHERE mediaId = m.id ORDER BY rowid LIMIT 1) AS tagOne, " +
            "(SELECT tag FROM media_tag WHERE mediaId = m.id ORDER BY rowid LIMIT 1 OFFSET 1) AS tagTwo, " +
            "(SELECT COUNT(*) FROM media_tag WHERE mediaId = m.id) AS tagCount"

    fun rankedRows(ids: List<Long>): SupportSQLiteQuery {
        require(ids.size in 1..500)
        val slots = ids.joinToString(",") { "?" }
        return SimpleSQLiteQuery(
            "SELECT $gridColumns FROM media m WHERE m.trashedAt = 0 AND m.id IN ($slots)", ids.toTypedArray(),
        )
    }

    fun buildGridQuery(filter: MediaFilterState): SupportSQLiteQuery {
        val args = ArrayList<Any>()
        val where = buildWhere(filter, args)
        return SimpleSQLiteQuery(
            "SELECT $gridColumns FROM ${fromClause(filter)} WHERE $where ORDER BY ${buildOrderBy(filter)}",
            args.toTypedArray(),
        )
    }

    fun buildPreviewQuery(filter: MediaFilterState, limit: Int = 4): SupportSQLiteQuery {
        val args = ArrayList<Any>()
        val where = buildWhere(filter, args)
        val orderBy = buildOrderBy(filter)
        val safeLimit = limit.coerceIn(1, 16)
        return SimpleSQLiteQuery(
            "SELECT m.* FROM ${fromClause(filter)} WHERE $where ORDER BY $orderBy LIMIT $safeLimit",
            args.toTypedArray(),
        )
    }

    fun buildCountQuery(filter: MediaFilterState): SupportSQLiteQuery {
        val args = ArrayList<Any>()
        val where = buildWhere(filter, args)
        return SimpleSQLiteQuery("SELECT COUNT(*) FROM media m WHERE $where", args.toTypedArray())
    }

    fun buildIdsQuery(filter: MediaFilterState): SupportSQLiteQuery {
        val args = ArrayList<Any>()
        val where = buildWhere(filter, args)
        val orderBy = buildOrderBy(filter)
        return SimpleSQLiteQuery(
            "SELECT m.id FROM ${fromClause(filter)} WHERE $where ORDER BY $orderBy",
            args.toTypedArray(),
        )
    }

    private fun buildWhere(filter: MediaFilterState, args: MutableList<Any>): String {
        val clauses = ArrayList<String>(10)
        clauses += "m.trashedAt = 0"

        if (filter.favoritesOnly) {
            clauses += "m.favorite = 1"
        }
        when (filter.mediaKind) {
            "image" -> clauses += "m.mediaType != 'video'"
            "video" -> clauses += "m.mediaType = 'video'"
        }
        when (filter.r18) {
            "yes" -> clauses += "m.isR18 = 1"
            "no" -> clauses += "m.isR18 = 0"
            "confirmed" -> clauses += "(m.ratingReview = 0 OR m.manualR18 IS NOT NULL)"
            "review" -> clauses += "m.ratingReview = 1 AND m.manualR18 IS NULL"
        }
        when (filter.tagCountMode) {
            "untagged" -> {
                clauses += "NOT EXISTS (SELECT 1 FROM media_tag mtc WHERE mtc.mediaId = m.id)"
            }
            "sparse" -> {
                clauses += "(SELECT COUNT(*) FROM media_tag mtc WHERE mtc.mediaId = m.id) < 2"
            }
        }

        // The encrypted database and older SQLite builds need not ship the JSON extension.
        // Keep normal IN queries indexed and bind large alias groups as one delimited set.
        val allTerms = filter.queryTerms + (filter.selectedTags + filter.excludedTags).mapNotNull(filter.tagTerms::get)
        val compact = allTerms.sumOf { it.ids.size + it.values.size } +
            filter.selectedTags.size + filter.excludedTags.size + filter.queryTerms.size * 2 > 950
        fun membership(column: String, values: Set<String>): String {
            if (compact && values.size > 1) {
                val encoded = values.map { value ->
                    value.toByteArray(Charsets.UTF_8).joinToString("") { "%02X".format(it.toInt() and 255) }
                }
                args += encoded.joinToString("|", "|", "|")
                return "instr(?, '|' || hex($column) || '|') > 0"
            }
            args.addAll(values)
            return "$column IN (" + values.joinToString(",") { "?" } + ")"
        }
        fun termCondition(term: ConceptTerm): String {
            val conditions = ArrayList<String>()
            if (term.ids.isNotEmpty()) {
                val idMatch = membership("mc.conceptId", term.ids)
                conditions += "EXISTS (SELECT 1 FROM media_concept mc WHERE mc.mediaId = m.id AND $idMatch " +
                    "AND EXISTS (SELECT 1 FROM media_tag active WHERE active.mediaId = mc.mediaId AND active.tag = mc.displayName))"
            }
            if (term.values.isNotEmpty()) {
                val nameMatch = membership("mtq.tag", term.values)
                conditions += "EXISTS (SELECT 1 FROM media_tag mtq WHERE mtq.mediaId = m.id AND $nameMatch " +
                    "AND NOT EXISTS (SELECT 1 FROM media_concept known WHERE known.mediaId = mtq.mediaId AND known.displayName = mtq.tag AND known.conceptId NOT LIKE 'legacy:%'))"
            } else {
                val pattern = "%${escapeLike(term.label)}%"
                args += pattern
                args += pattern
                conditions += "(m.displayName LIKE ? ESCAPE '\\' OR EXISTS (SELECT 1 FROM media_tag mtq WHERE mtq.mediaId = m.id AND mtq.tag LIKE ? ESCAPE '\\'))"
            }
            val result = conditions.joinToString(" OR ", "(", ")")
            return if (term.negative) "NOT $result" else result
        }
        val selected = filter.selectedTags.map(String::trim).filter(String::isNotEmpty).distinct()
        val excluded = filter.excludedTags.map(String::trim).filter(String::isNotEmpty).distinct()
        val knownSelected = selected.mapNotNull(filter.tagTerms::get).distinct()
        val knownExcluded = excluded.mapNotNull(filter.tagTerms::get).distinct()
        val orTerms = ArrayList<String>()
        for (term in knownSelected) {
            if (filter.tagMatchMode == "or") orTerms += termCondition(term)
            else clauses += termCondition(term)
        }
        val incTags = selected.filterNot { it in filter.tagTerms }
        if (incTags.isNotEmpty()) {
            if (filter.tagMatchMode == "or") {
                // OR：任意分块命中即可。
                val parts = incTags.chunked(TAG_CHUNK).map { chunk ->
                    val placeholders = chunk.joinToString(",") { "?" }
                    args.addAll(chunk)
                    "EXISTS (SELECT 1 FROM media_tag mt WHERE mt.mediaId = m.id AND mt.tag IN ($placeholders))"
                }
                orTerms += parts
            } else {
                // AND：每个标签一条 EXISTS，逐条命中；标签数由 MAX_TAG_FILTERS 约束。
                incTags.forEach { tag ->
                    clauses += "EXISTS (SELECT 1 FROM media_tag mt WHERE mt.mediaId = m.id AND mt.tag = ?)"
                    args += tag
                }
            }
        }

        if (orTerms.isNotEmpty()) clauses += orTerms.joinToString(" OR ", "(", ")")
        for (term in knownExcluded) clauses += termCondition(term.copy(negative = true))
        val excTags = excluded.filterNot { it in filter.tagTerms }
        if (excTags.isNotEmpty()) {
            // NOT：每个分块都必须不命中。
            excTags.chunked(TAG_CHUNK).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                clauses += "NOT EXISTS (SELECT 1 FROM media_tag mtex WHERE mtex.mediaId = m.id " +
                    "AND mtex.tag IN ($placeholders))"
                args.addAll(chunk)
            }
        }

        if (filter.queryTerms.isNotEmpty()) {
            clauses += filter.queryTerms.map(::termCondition)
        } else {
            val trimmed = filter.query.trim()
            if (trimmed.isNotEmpty()) {
                val pattern = "%${escapeLike(trimmed)}%"
                clauses += "(m.displayName LIKE ? ESCAPE '\\' OR EXISTS (SELECT 1 FROM media_tag mtq WHERE mtq.mediaId = m.id AND mtq.tag LIKE ? ESCAPE '\\'))"
                args += pattern
                args += pattern
            }
        }
        if (filter.collapseClusterStacks && filter.stackCoverIds != null && filter.query.isBlank() &&
            filter.queryTerms.isEmpty() && filter.selectedTags.isEmpty() && filter.excludedTags.isEmpty()
        ) {
            // Only typed database IDs are inlined, so 1000+ folders do not exhaust SQLite bind slots.
            val albums = filter.autoStackAlbumIds.filter { it > 0 }
            val covers = filter.stackCoverIds.filter { it > 0 }
            if (albums.isNotEmpty() && covers.isNotEmpty()) {
                clauses += "(m.id IN (${covers.joinToString()}) OR m.id NOT IN " +
                    "(SELECT mediaId FROM album_media WHERE albumId IN (${albums.joinToString()})))"
            }
        } else if (filter.collapseClusterStacks && !filter.hasActiveCriteria && filter.queryTerms.isEmpty()) {
            val autoIds = filter.autoStackAlbumIds.filter { it > 0 }.distinct()
            val autoClause = if (autoIds.isEmpty()) {
                ""
            } else {
                " OR a.id IN (${autoIds.joinToString(",") { "?" }})"
            }
            clauses += """
                m.id NOT IN (
                  SELECT am.mediaId FROM album_media am
                  INNER JOIN albums a ON a.id = am.albumId
                  WHERE (a.collapseInGallery = 1$autoClause)
                    AND (
                      SELECT COUNT(*) FROM album_media amn
                      INNER JOIN media mn ON mn.id = amn.mediaId AND mn.trashedAt = 0
                      WHERE amn.albumId = a.id
                    ) >= 2
                    AND am.mediaId != COALESCE(
                      (SELECT amc.mediaId FROM album_media amc
                       INNER JOIN media mc ON mc.id = amc.mediaId AND mc.trashedAt = 0
                       WHERE amc.albumId = a.id AND amc.mediaId = a.coverMediaId LIMIT 1),
                      (SELECT am2.mediaId FROM album_media am2
                       INNER JOIN media m2 ON m2.id = am2.mediaId AND m2.trashedAt = 0
                       WHERE am2.albumId = a.id
                       ORDER BY am2.addedAt ASC, am2.mediaId ASC LIMIT 1)
                    )
                )
            """.trimIndent().replace('\n', ' ')
            args.addAll(autoIds)
        }
        return clauses.joinToString(" AND ")
    }

    private fun buildOrderBy(filter: MediaFilterState): String {
        val dir = if (filter.sortAsc) "ASC" else "DESC"
        return when (filter.sortBy) {
            "name" -> "m.displayName COLLATE NOCASE $dir, m.id $dir"
            "aesthetic" -> "COALESCE(af.aestheticScore, 0.0) $dir, m.takenAt DESC, m.id DESC"
            // 打标顺序：默认最新打标在前（DESC 时 0 天然沉底）；
            // 显式切到正序（sortAsc = true）时，最早打标在前、未打标（0）仍沉底。
            "tagged" -> if (filter.sortAsc) {
                "CASE WHEN m.taggedAt > 0 THEN 0 ELSE 1 END ASC, m.taggedAt ASC, m.id ASC"
            } else {
                "m.taggedAt DESC, m.id DESC"
            }
            "shuffle" -> {
                val seed = (filter.shuffleSeed.toLong() and 0x7FFFFFFFL).coerceAtLeast(1L)
                "((m.id * 1103515245 + $seed * 12345) & 2147483647) ASC, m.id DESC"
            }
            else -> "m.takenAt $dir, m.id $dir"
        }
    }

    fun escapeLike(raw: String): String = raw
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")
}
