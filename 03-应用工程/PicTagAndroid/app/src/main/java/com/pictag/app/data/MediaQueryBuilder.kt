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
        }
        when (filter.tagCountMode) {
            "untagged" -> {
                clauses += "NOT EXISTS (SELECT 1 FROM media_tag mtc WHERE mtc.mediaId = m.id)"
            }
            "sparse" -> {
                clauses += "(SELECT COUNT(*) FROM media_tag mtc WHERE mtc.mediaId = m.id) < 2"
            }
        }

        val incTags = filter.selectedTags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (incTags.isNotEmpty()) {
            if (filter.tagMatchMode == "or" && incTags.size > 1) {
                // OR：任意分块命中即可。
                val parts = incTags.chunked(TAG_CHUNK).map { chunk ->
                    val placeholders = chunk.joinToString(",") { "?" }
                    args.addAll(chunk)
                    "EXISTS (SELECT 1 FROM media_tag mt WHERE mt.mediaId = m.id AND mt.tag IN ($placeholders))"
                }
                clauses += "(" + parts.joinToString(" OR ") + ")"
            } else {
                // AND：每个标签一条 EXISTS，逐条命中；标签数由 MAX_TAG_FILTERS 约束。
                incTags.forEach { tag ->
                    clauses += "EXISTS (SELECT 1 FROM media_tag mt WHERE mt.mediaId = m.id AND mt.tag = ?)"
                    args += tag
                }
            }
        }

        val excTags = filter.excludedTags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (excTags.isNotEmpty()) {
            // NOT：每个分块都必须不命中。
            excTags.chunked(TAG_CHUNK).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                clauses += "NOT EXISTS (SELECT 1 FROM media_tag mtex WHERE mtex.mediaId = m.id " +
                    "AND mtex.tag IN ($placeholders))"
                args.addAll(chunk)
            }
        }

        val trimmed = filter.query.trim()
        if (trimmed.isNotEmpty()) {
            val pattern = "%${escapeLike(trimmed)}%"
            clauses += "(m.displayName LIKE ? ESCAPE '\\' OR EXISTS (SELECT 1 FROM media_tag mtq WHERE mtq.mediaId = m.id AND mtq.tag LIKE ? ESCAPE '\\'))"
            args += pattern
            args += pattern
        }
        if (filter.collapseClusterStacks) {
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
