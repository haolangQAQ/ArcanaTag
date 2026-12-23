package com.pictag.app.data

import kotlin.math.ceil

data class ClusterTagInput(
    val mediaId: Long,
    val autoTags: List<String>,
    val manualTags: Set<String>,
    val suppressedTags: Set<String>,
)

data class ClusterTagUpdate(
    val mediaId: Long,
    val finalAutoTags: List<String>,
    val addedTags: List<String>,
    val removedTags: List<String>,
)

/**
 * Cross-item tag consensus engine (#17) for confirmed comic / diff / vertical-manga groups:
 * 1. Promotes high-consensus identity/subject/species/character/copyright tags across siblings
 * (excluding transient expression/pose/clothing/layout/text attributes).
 * 2. Prunes isolated auto-tag gender/Pokemon hallucinations when sibling consensus opposes them,
 * never modifying user-added [ClusterTagInput.manualTags].
 */
object SeriesTagConsensusRefiner {
    private val TRANSIENT_OR_LAYOUT_TAGS = setOf(
        "微笑", "笑脸", "闭眼", "睁眼", "张嘴", "吐舌", "脸红", "流汗", "流泪", "哭泣",
        "看镜头", "侧脸", "背面", "特写", "全身", "半身", "七分身构图", "广角",
        "含对话/文字", "双人特写", "多人脸", "竖图", "横图", "高画质", "精选画质",
        "单人", "双人", "多人", "简单背景", "白色背景", "黑色背景", "灰色背景",
        "裸体", "穿衣", "全裸", "半裸", "泳装", "死库水", "内衣", "女仆装",
        "站姿", "坐姿", "躺姿", "蹲姿", "常规", "动图", "动图/GIF",
    )

    private val MALE_CONSENSUS_TAGS = setOf("一名男性", "兽人男性", "男性兽人", "两名男性", "三名男性", "多名男性", "肌肉男", "肌肉发达男性")
    private val FEMALE_CONSENSUS_TAGS = setOf("一名女性", "兽人女性", "女性兽人", "两名女性", "三名女性", "多名女性", "少女", "成熟女性")

    private fun isEligibleForPromotion(tag: String): Boolean {
        if (tag.isBlank() || tag in TRANSIENT_OR_LAYOUT_TAGS) return false
        if (tag.endsWith("表情") || tag.endsWith("姿势") || tag.endsWith("背景")) return false
        return true
    }

    private fun isPokemonTag(tag: String): Boolean =
        TagCatalog.cachedOrNull()?.byZh?.get(tag)?.let {
            it.pokemonSpecies || it.id in setOf("pokemon_(creature)", "copyright_pokemon")
        } ?: (tag == "宝可梦" || tag.endsWith("（宝可梦）") || tag == "宝可梦（作品名）")

    fun refine(
        members: List<ClusterTagInput>,
        clusterKind: String = "comic",
    ): List<ClusterTagUpdate> {
        val n = members.size
        if (n < 2) return emptyList()

        val allTagsByMember = members.associate { m ->
            m.mediaId to (m.autoTags + m.manualTags).distinct()
        }
        val tagMemberCount = HashMap<String, Int>()
        allTagsByMember.values.forEach { tags ->
            tags.forEach { t -> tagMemberCount[t] = (tagMemberCount[t] ?: 0) + 1 }
        }

        val promoMinCount = maxOf(2, ceil(n * 0.60).toInt())
        val promoteTags = tagMemberCount.entries
            .asSequence()
            .filter { (tag, count) ->
                count >= promoMinCount &&
                    isEligibleForPromotion(tag) &&
                    // Diffs share tight scene/clothing/character, comics share core identity/species/copyright
                    (clusterKind == "diff" || !tag.startsWith("多"))
            }
            .sortedByDescending { it.value }
            .map { it.key }
            .toList()

        val consensusMinCount = maxOf(2, ceil(n * 0.70).toInt())
        val outlierMaxCount = maxOf(1, (n * 0.25).toInt())

        val maleMembers = members.count { m ->
            allTagsByMember[m.mediaId].orEmpty().any { it in MALE_CONSENSUS_TAGS }
        }
        val femaleMembers = members.count { m ->
            allTagsByMember[m.mediaId].orEmpty().any { it in FEMALE_CONSENSUS_TAGS }
        }
        val pruneFemaleOutliers = maleMembers >= consensusMinCount && femaleMembers <= outlierMaxCount
        val pruneMaleOutliers = femaleMembers >= consensusMinCount && maleMembers <= outlierMaxCount

        val pokemonMembers = members.count { m ->
            allTagsByMember[m.mediaId].orEmpty().any(::isPokemonTag)
        }
        val prunePokemonOutliers = (n - pokemonMembers) >= consensusMinCount && pokemonMembers <= outlierMaxCount

        val updates = ArrayList<ClusterTagUpdate>()
        for (m in members) {
            val currentAll = allTagsByMember[m.mediaId].orEmpty().toSet()
            val added = ArrayList<String>()
            val removed = ArrayList<String>()

            val keptAuto = m.autoTags.filterTo(ArrayList()) { tag ->
                val isAutoOnly = tag !in m.manualTags
                val shouldPrune = isAutoOnly && (
                    (pruneFemaleOutliers && tag in FEMALE_CONSENSUS_TAGS) ||
                        (pruneMaleOutliers && tag in MALE_CONSENSUS_TAGS) ||
                        (prunePokemonOutliers && isPokemonTag(tag))
                    )
                if (shouldPrune) {
                    removed += tag
                    false
                } else {
                    true
                }
            }

            for (candidate in promoteTags) {
                if (candidate !in currentAll && candidate !in keptAuto && candidate !in m.suppressedTags) {
                    keptAuto += candidate
                    added += candidate
                }
            }

            if (added.isNotEmpty() || removed.isNotEmpty()) {
                updates += ClusterTagUpdate(
                    mediaId = m.mediaId,
                    finalAutoTags = keptAuto.distinct(),
                    addedTags = added,
                    removedTags = removed,
                )
            }
        }
        return updates
    }
}
