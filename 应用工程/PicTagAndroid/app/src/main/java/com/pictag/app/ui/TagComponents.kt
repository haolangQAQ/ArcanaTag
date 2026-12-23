package com.pictag.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.data.TagCatalog
import com.pictag.app.data.TagCategory
import com.pictag.app.ui.theme.LocalPicTagAccents
import com.pictag.app.ui.theme.PicTagTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

internal enum class TagVisualKind {
    GENERAL,
    CHARACTER,
    COPYRIGHT,
    SPECIES,
    ;

    companion object {
        /** 与 e621 数值类别一一映射：GENERAL↔0、COPYRIGHT↔3、CHARACTER↔4、SPECIES↔5。 */
        fun fromCategory(category: TagCategory): TagVisualKind = when (category) {
            TagCategory.GENERAL -> GENERAL
            TagCategory.COPYRIGHT -> COPYRIGHT
            TagCategory.CHARACTER -> CHARACTER
            TagCategory.SPECIES -> SPECIES
        }
    }
}

internal data class TagPillPalette(
    val container: Color,
    val content: Color,
    val border: Color,
    val selectedContainer: Color,
    val selectedContent: Color,
)

private val TRAILING_COUNT_RE = Regex("\\s+\\d+$")

internal fun resolveTagVisualKind(
    rawLabel: String,
    tagCatalog: TagCatalog? = TagCatalog.cachedOrNull(),
): TagVisualKind {
    val clean = rawLabel
        .trim()
        .removePrefix("★ ")
        .removePrefix("+ ")
        .removePrefix("- ")
        .replace(TRAILING_COUNT_RE, "")
        .trim()
    if (clean.isEmpty()) return TagVisualKind.GENERAL
    val rule = tagCatalog?.byZh?.get(clean)
    if (rule != null) {
        // e621 数值类别是权威口径；旧字符串口径只在 catalog 未命中时按标签后缀回退。
        return TagVisualKind.fromCategory(TagCategory.fromCode(rule.tagCategory))
    }
    return when {
        clean.endsWith("里的角色）") || clean.endsWith("（角色）") -> TagVisualKind.CHARACTER
        clean.endsWith("（作品名）") -> TagVisualKind.COPYRIGHT
        clean.endsWith("（宝可梦）") ||
            clean.endsWith("（数码宝贝）") ||
            clean.endsWith("（幻兽帕鲁）") -> TagVisualKind.SPECIES
        else -> TagVisualKind.GENERAL
    }
}

internal fun tagPillPaletteFor(kind: TagVisualKind, isDark: Boolean): TagPillPalette? {
    return when (kind) {
        TagVisualKind.CHARACTER -> if (isDark) {
            TagPillPalette(
                container = Color(0xFF14532D).copy(alpha = 0.42f),
                content = Color(0xFF4ADE80),
                border = Color(0xFF22C55E).copy(alpha = 0.48f),
                selectedContainer = Color(0xFF166534),
                selectedContent = Color(0xFFDCFCE7),
            )
        } else {
            TagPillPalette(
                container = Color(0xFFDCFCE7),
                content = Color(0xFF15803D),
                border = Color(0xFF16A34A).copy(alpha = 0.42f),
                selectedContainer = Color(0xFF16A34A),
                selectedContent = Color.White,
            )
        }
        TagVisualKind.COPYRIGHT -> if (isDark) {
            TagPillPalette(
                container = Color(0xFF581C87).copy(alpha = 0.44f),
                content = Color(0xFFD8B4FE),
                border = Color(0xFFA855F7).copy(alpha = 0.48f),
                selectedContainer = Color(0xFF6B21A8),
                selectedContent = Color(0xFFF3E8FF),
            )
        } else {
            TagPillPalette(
                container = Color(0xFFF3E8FF),
                content = Color(0xFF7E22CE),
                border = Color(0xFF9333EA).copy(alpha = 0.42f),
                selectedContainer = Color(0xFF9333EA),
                selectedContent = Color.White,
            )
        }
        TagVisualKind.SPECIES, TagVisualKind.GENERAL -> null
    }
}

@Composable
internal fun rememberTagPillPalette(kind: TagVisualKind): TagPillPalette? {
    if (kind != TagVisualKind.CHARACTER && kind != TagVisualKind.COPYRIGHT) return null
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return tagPillPaletteFor(kind, isDark)
}

internal fun viewerTagOverlayColors(kind: TagVisualKind): Triple<Color, Color, Color>? = when (kind) {
    TagVisualKind.CHARACTER -> Triple(
        Color(0xFF16A34A).copy(alpha = 0.30f),
        Color(0xFF86EFAC),
        Color(0xFF4ADE80).copy(alpha = 0.52f),
    )
    TagVisualKind.COPYRIGHT -> Triple(
        Color(0xFF9333EA).copy(alpha = 0.32f),
        Color(0xFFE9D5FF),
        Color(0xFFC084FC).copy(alpha = 0.52f),
    )
    TagVisualKind.SPECIES, TagVisualKind.GENERAL -> null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DrawerTagFilter(
    tagGroups: List<Pair<String, List<String>>>,
    enByZh: Map<String, String>,
    selectedTags: List<String>,
    counts: Map<String, Int>,
    favoriteTags: Set<String>,
    onToggle: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    tagCatalog: TagCatalog? = null,
    tagThresholds: Map<String, Float> = emptyMap(),
    onSetTagThreshold: ((String, Float?) -> Unit)? = null,
) {
    var query by remember { mutableStateOf("") }
    var showOnlyUsed by remember { mutableStateOf(true) }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }

    val candidates by produceState<List<String>>(
        initialValue = emptyList(),
        query,
        tagCatalog,
        tagGroups,
    ) {
        if (query.isBlank()) {
            value = emptyList()
            return@produceState
        }
        delay(70)
        value = withContext(Dispatchers.Default) {
            if (tagCatalog != null) {
                tagCatalog.search(query, limit = 24).map(tagCatalog::labelFor)
            } else {
                tagGroups.asSequence()
                    .flatMap { it.second.asSequence() }
                    .filter { it.contains(query, ignoreCase = true) }
                    .take(24)
                    .toList()
            }
        }
    }

    val selectedSet = remember(selectedTags) { selectedTags.toSet() }
    val frequentTags = remember(counts, favoriteTags, selectedSet) {
        counts.entries
            .asSequence()
            .filter { it.value > 0 && it.key !in favoriteTags && it.key !in selectedSet }
            .sortedByDescending { it.value }
            .take(12)
            .map { it.key }
            .toList()
    }

    AntigravityTagSearchField(
        query = query,
        onQueryChange = { query = it },
        placeholder = "搜索中文、英文或拼音首字母（如 bs）",
    )

    if (candidates.isNotEmpty()) {
        TagSectionHeader("搜索匹配", countBadge = "${candidates.size}")
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            candidates.forEach { tag ->
                val count = counts[tag] ?: 0
                val tagId = tagCatalog?.idByZh?.get(tag)
                TagChipWithMenu(
                    label = if (count > 0) "$tag $count" else tag,
                    selected = tag in selectedSet,
                    favorite = tag in favoriteTags,
                    onToggle = { onToggle(tag) },
                    onToggleFavorite = { onToggleFavorite(tag) },
                    subtitle = enByZh[tag].orEmpty(),
                    customThreshold = tagId?.let { tagThresholds[it] },
                    defaultThreshold = tagId?.let { tagCatalog.byId[it]?.threshold },
                    onSetThreshold = if (tagId != null && onSetTagThreshold != null) {
                        { value -> onSetTagThreshold(tagId, value) }
                    } else null,
                )
            }
        }
    }

    // 1. 已选筛选标签置顶展示
    AnimatedVisibility(
        visible = selectedTags.isNotEmpty(),
        enter = expandVertically(tween(PicTagTokens.motionFast)) + fadeIn(tween(PicTagTokens.motionFast)),
        exit = shrinkVertically(tween(PicTagTokens.motionFast)) + fadeOut(tween(100)),
    ) {
        Column(modifier = Modifier.fillMaxWidth().animateContentSize()) {
            TagSectionHeader(
                title = "已选筛选",
                countBadge = "${selectedTags.size}",
                accent = MaterialTheme.colorScheme.primary,
                subtitle = "点标签移除 · 点星标收藏",
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                selectedTags.forEach { tag ->
                    SelectedTagPill(
                        tag = tag,
                        favorite = tag in favoriteTags,
                        onRemove = { onToggle(tag) },
                        onToggleFavorite = { onToggleFavorite(tag) },
                    )
                }
            }
        }
    }

    // 2. 喜欢的标签紧随其后
    if (favoriteTags.isNotEmpty()) {
        val sortedFavs = remember(favoriteTags, selectedSet) {
            favoriteTags.sortedWith(compareBy<String> { it in selectedSet }.thenBy { it })
        }
        TagSectionHeader(
            title = "★ 喜欢的标签",
            countBadge = "${favoriteTags.size}",
            accent = LocalPicTagAccents.current.lineAlt,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            sortedFavs.take(80).forEach { tag ->
                val count = counts[tag] ?: 0
                val tagId = tagCatalog?.idByZh?.get(tag)
                TagChipWithMenu(
                    label = if (count > 0) "$tag $count" else tag,
                    selected = tag in selectedSet,
                    favorite = true,
                    onToggle = { onToggle(tag) },
                    onToggleFavorite = { onToggleFavorite(tag) },
                    subtitle = enByZh[tag].orEmpty(),
                    customThreshold = tagId?.let { tagThresholds[it] },
                    defaultThreshold = tagId?.let { tagCatalog.byId[it]?.threshold },
                    onSetThreshold = if (tagId != null && onSetTagThreshold != null) {
                        { value -> onSetTagThreshold(tagId, value) }
                    } else null,
                )
            }
        }
    }

    // 3. 高频标签
    if (frequentTags.isNotEmpty() && query.isBlank()) {
        TagSectionHeader(
            title = "高频标签",
            accent = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            frequentTags.forEach { tag ->
                val count = counts[tag] ?: 0
                val tagId = tagCatalog?.idByZh?.get(tag)
                TagChipWithMenu(
                    label = "$tag $count",
                    selected = tag in selectedSet,
                    favorite = false,
                    onToggle = { onToggle(tag) },
                    onToggleFavorite = { onToggleFavorite(tag) },
                    subtitle = enByZh[tag].orEmpty(),
                    customThreshold = tagId?.let { tagThresholds[it] },
                    defaultThreshold = tagId?.let { tagCatalog.byId[it]?.threshold },
                    onSetThreshold = if (tagId != null && onSetTagThreshold != null) {
                        { value -> onSetTagThreshold(tagId, value) }
                    } else null,
                )
            }
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 4.dp),
        shape = RoundedCornerShape(PicTagTokens.radiusMedium),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("只看图库中已有的标签", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = showOnlyUsed,
                onCheckedChange = { showOnlyUsed = it },
            )
        }
    }

    val candidateSet = remember(candidates) { candidates.toSet() }
    tagGroups.forEach { (category, tags) ->
        val searched = if (query.isBlank()) {
            tags
        } else {
            tags.filter {
                it in candidateSet ||
                    it.contains(query, true) ||
                    enByZh[it]?.contains(query, true) == true
            }
        }
        val visible = if (query.isBlank() && showOnlyUsed) {
            searched.filter { (counts[it] ?: 0) > 0 }
        } else {
            searched
        }
        if (visible.isEmpty()) return@forEach

        val isExpanded = query.isNotBlank() || (expanded[category] ?: false)
        val selectedInGroup = visible.count { it in selectedSet }
        CategoryAccordionHeader(
            category = category,
            badgeText = if (selectedInGroup > 0) "已选 $selectedInGroup · 共 ${visible.size}" else "${visible.count { (counts[it] ?: 0) > 0 }}/${visible.size}",
            highlighted = selectedInGroup > 0,
            expanded = isExpanded,
            onClick = { expanded[category] = !isExpanded },
        )
        AnimatedVisibility(
            visible = isExpanded,
            enter = expandVertically(tween(180, easing = FastOutSlowInEasing)) + fadeIn(tween(140)),
            exit = shrinkVertically(tween(140)) + fadeOut(tween(90)),
        ) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                visible.take(120).forEach { tag ->
                    val count = counts[tag] ?: 0
                    val tagId = tagCatalog?.idByZh?.get(tag)
                    TagChipWithMenu(
                        label = if (count > 0) "$tag $count" else tag,
                        selected = tag in selectedSet,
                        favorite = tag in favoriteTags,
                        onToggle = { onToggle(tag) },
                        onToggleFavorite = { onToggleFavorite(tag) },
                        subtitle = enByZh[tag].orEmpty(),
                        customThreshold = tagId?.let { tagThresholds[it] },
                        defaultThreshold = tagId?.let { tagCatalog.byId[it]?.threshold },
                        onSetThreshold = if (tagId != null && onSetTagThreshold != null) {
                            { value -> onSetTagThreshold(tagId, value) }
                        } else null,
                    )
                }
                if (visible.size > 120) {
                    Text(
                        "仅显示前 120 个，输入关键词继续筛选",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AntigravityTagSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text(placeholder, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "清空搜索", modifier = Modifier.size(16.dp))
                }
            }
        } else null,
        singleLine = true,
        shape = CircleShape,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
        ),
    )
}

@Composable
private fun TagSectionHeader(
    title: String,
    countBadge: String? = null,
    accent: Color = MaterialTheme.colorScheme.primary,
    subtitle: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(14.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
            Text(
                title,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
            if (countBadge != null) {
                Surface(
                    shape = CircleShape,
                    color = accent.copy(alpha = 0.14f),
                ) {
                    Text(
                        countBadge,
                        color = accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                    )
                }
            }
        }
        if (subtitle != null) {
            Text(
                subtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
            )
        }
    }
}

/**
 * Pill chip specifically tailored for active/selected tags:
 * - Left/body tap removes the tag (`×`)
 * - Right star button toggles `favorite` (`★` / `☆`) in one tap without opening a dropdown menu!
 */
@Composable
internal fun SelectedTagPill(
    tag: String,
    favorite: Boolean,
    onRemove: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val accents = LocalPicTagAccents.current
    val tagPalette = rememberTagPillPalette(resolveTagVisualKind(tag))
    val pillBg = tagPalette?.selectedContainer ?: MaterialTheme.colorScheme.primaryContainer
    val pillFg = tagPalette?.selectedContent ?: MaterialTheme.colorScheme.onPrimaryContainer
    val pillBorder = tagPalette?.border ?: MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    Surface(
        shape = CircleShape,
        color = pillBg,
        border = BorderStroke(1.dp, pillBorder),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.heightIn(min = 34.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onRemove)
                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    tag,
                    color = pillFg,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Icon(
                    Icons.Default.Close,
                    contentDescription = "移除 $tag",
                    tint = pillFg.copy(alpha = 0.72f),
                    modifier = Modifier.size(14.dp),
                )
            }
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(16.dp)
                    .background(pillFg.copy(alpha = 0.16f)),
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onToggleFavorite)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (favorite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    contentDescription = if (favorite) "取消喜欢 $tag" else "标记喜欢 $tag",
                    tint = if (favorite) accents.lineAlt else pillFg.copy(alpha = 0.65f),
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun CategoryAccordionHeader(
    category: String,
    badgeText: String,
    highlighted: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
        color = if (expanded) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            Color.Transparent
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                category,
                modifier = Modifier.weight(1f).semantics { heading() },
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                badgeText,
                color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.padding(end = 4.dp),
            )
            Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun TagChipWithMenu(
    label: String,
    selected: Boolean,
    favorite: Boolean,
    onToggle: () -> Unit,
    onToggleFavorite: () -> Unit,
    subtitle: String = "",
    customThreshold: Float? = null,
    defaultThreshold: Float? = null,
    onSetThreshold: ((Float?) -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var thresholdDialogOpen by remember { mutableStateOf(false) }
    val tagPalette = rememberTagPillPalette(resolveTagVisualKind(label))

    Box {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = selected,
                onClick = onToggle,
                shape = CircleShape,
                leadingIcon = if (selected) {
                    {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                } else null,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = tagPalette?.container ?: MaterialTheme.colorScheme.surfaceContainer,
                    labelColor = tagPalette?.content ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    selectedContainerColor = tagPalette?.selectedContainer ?: MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = tagPalette?.selectedContent ?: MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedLeadingIconColor = tagPalette?.selectedContent ?: MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selected,
                    borderColor = tagPalette?.border ?: MaterialTheme.colorScheme.outlineVariant,
                    selectedBorderColor = tagPalette?.border ?: MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                ),
                label = {
                    val text = buildString {
                        if (favorite) append("★ ")
                        append(label)
                        if (customThreshold != null) {
                            append(" · ")
                            append(String.format(Locale.US, "%.2f", customThreshold))
                        }
                    }
                    Text(text, fontSize = 13.sp)
                },
            )
            IconButton(
                onClick = { menuOpen = true },
                modifier = Modifier.size(26.dp),
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = "标签操作",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle.replace('_', ' '),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
            DropdownMenuItem(
                text = { Text(if (favorite) "取消喜欢" else "★ 标记喜欢", fontSize = 14.sp) },
                onClick = {
                    menuOpen = false
                    onToggleFavorite()
                },
            )
            if (onSetThreshold != null) {
                DropdownMenuItem(
                    text = {
                        val effective = customThreshold ?: defaultThreshold ?: TagCatalog.WD14_THRESHOLD
                        Text(
                            "识别阈值 (${String.format(Locale.US, "%.2f", effective)})",
                            fontSize = 14.sp,
                        )
                    },
                    onClick = {
                        menuOpen = false
                        thresholdDialogOpen = true
                    },
                )
            }
        }
    }

    if (thresholdDialogOpen && onSetThreshold != null) {
        val base = (defaultThreshold ?: TagCatalog.WD14_THRESHOLD).coerceIn(0.10f, 0.90f)
        var draft by remember(customThreshold) { mutableStateOf(customThreshold ?: base) }
        AlertDialog(
            onDismissRequest = { thresholdDialogOpen = false },
            title = { Text("调整标签阈值") },
            text = {
                Column {
                    Text(
                        "阈值越低越容易打上该标签（可能增加误标）；越高越严格。只影响之后的自动打标。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "当前：${String.format(Locale.US, "%.2f", draft)}（默认 ${String.format(Locale.US, "%.2f", base)}）",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    Slider(
                        value = draft.coerceIn(0.12f, 0.92f),
                        onValueChange = { draft = it },
                        valueRange = 0.12f..0.92f,
                        steps = 15,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSetTag(draft, onSetThreshold)
                        thresholdDialogOpen = false
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                Row {
                    if (customThreshold != null) {
                        TextButton(
                            onClick = {
                                onSetThreshold(null)
                                thresholdDialogOpen = false
                            },
                        ) { Text("恢复默认") }
                    }
                    TextButton(onClick = { thresholdDialogOpen = false }) { Text("取消") }
                }
            },
        )
    }
}

private fun onSetTag(value: Float, onSetThreshold: (Float?) -> Unit) {
    val rounded = kotlin.math.round(value * 20f) / 20f
    onSetThreshold(rounded.coerceIn(0.12f, 0.92f))
}

/**
 * Single-image Tag Editor prioritizing:
 * 1) Already-selected tags on this image (full list, 1-tap remove + 1-tap star favorite)
 * 2) Starred / Favorite tags (1-tap toggle onto this image)
 * 3) Frequent library tags (excluding above)
 * 4) Collapsible category accordions
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TagEditorContent(
    tagGroups: List<Pair<String, List<String>>>,
    enByZh: Map<String, String>,
    selectedTags: List<String>,
    favoriteTags: Set<String>,
    onToggle: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    tagCatalog: TagCatalog? = null,
    counts: Map<String, Int> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val candidates by produceState<List<String>>(
        initialValue = emptyList(),
        query,
        tagCatalog,
        tagGroups,
    ) {
        if (query.isBlank()) {
            value = emptyList()
            return@produceState
        }
        delay(70)
        value = withContext(Dispatchers.Default) {
            if (tagCatalog != null) {
                tagCatalog.search(query, limit = 24).map(tagCatalog::labelFor)
            } else {
                tagGroups.asSequence()
                    .flatMap { it.second.asSequence() }
                    .filter { it.contains(query, ignoreCase = true) }
                    .take(24)
                    .toList()
            }
        }
    }

    val selectedSet = remember(selectedTags) { selectedTags.toSet() }
    val frequentTags = remember(counts, favoriteTags, selectedSet) {
        counts.entries
            .asSequence()
            .filter { it.value > 0 && it.key !in favoriteTags && it.key !in selectedSet }
            .sortedByDescending { it.value }
            .take(10)
            .map { it.key }
            .toList()
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .nestedScroll(rememberConsumeSheetNestedScroll())
            .verticalScroll(rememberScrollState()),
    ) {
        AntigravityTagSearchField(
            query = query,
            onQueryChange = { query = it },
            placeholder = "搜索中文、英文、拼音首字母，或直接新建标签",
        )

        val trimmedQuery = query.trim()
        val hasExactMatch = trimmedQuery.isNotEmpty() && (
            selectedTags.any { it.equals(trimmedQuery, ignoreCase = true) } ||
                candidates.any { it.equals(trimmedQuery, ignoreCase = true) }
            )
        if (trimmedQuery.isNotEmpty() && !hasExactMatch) {
            val accents = LocalPicTagAccents.current
            Surface(
                onClick = {
                    onToggle(trimmedQuery)
                    query = ""
                },
                shape = CircleShape,
                color = accents.ctaContainer,
                contentColor = accents.ctaContent,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Text(
                    "＋ 新建并添加自定义标签「$trimmedQuery」",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                )
            }
        }

        if (candidates.isNotEmpty()) {
            TagSectionHeader("匹配候选", countBadge = "${candidates.size}")
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                candidates.forEach { tag ->
                    TagChipWithMenu(
                        label = tag,
                        selected = tag in selectedSet,
                        favorite = tag in favoriteTags,
                        onToggle = { onToggle(tag) },
                        onToggleFavorite = { onToggleFavorite(tag) },
                        subtitle = enByZh[tag].orEmpty(),
                    )
                }
            }
        }

        // 1. 当前已选标签（最优先置顶展示完整列表，支持一键移除与一键加星标喜欢）
        AnimatedVisibility(
            visible = selectedTags.isNotEmpty() && query.isBlank(),
            enter = expandVertically(tween(PicTagTokens.motionFast)) + fadeIn(tween(PicTagTokens.motionFast)),
            exit = shrinkVertically(tween(PicTagTokens.motionFast)) + fadeOut(tween(100)),
        ) {
            Column(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                TagSectionHeader(
                    title = "当前已选",
                    countBadge = "${selectedTags.size}",
                    accent = MaterialTheme.colorScheme.primary,
                    subtitle = "点标签移除 · 点右侧 ★ 设为喜欢",
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    selectedTags.forEach { tag ->
                        SelectedTagPill(
                            tag = tag,
                            favorite = tag in favoriteTags,
                            onRemove = { onToggle(tag) },
                            onToggleFavorite = { onToggleFavorite(tag) },
                        )
                    }
                }
            }
        }

        // 2. 喜欢的标签（紧随当前已选，未添加的排在前面方便一键补标）
        if (favoriteTags.isNotEmpty() && query.isBlank()) {
            val sortedFavs = remember(favoriteTags, selectedSet) {
                favoriteTags.sortedWith(compareBy<String> { it in selectedSet }.thenBy { it })
            }
            TagSectionHeader(
                title = "★ 喜欢的标签",
                countBadge = "${favoriteTags.size}",
                accent = LocalPicTagAccents.current.lineAlt,
                subtitle = "点一下即可添加或取消",
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                sortedFavs.take(80).forEach { tag ->
                    TagChipWithMenu(
                        label = tag,
                        selected = tag in selectedSet,
                        favorite = true,
                        onToggle = { onToggle(tag) },
                        onToggleFavorite = { onToggleFavorite(tag) },
                        subtitle = enByZh[tag].orEmpty(),
                    )
                }
            }
        }

        // 3. 图库常用标签（自动过滤已在上面出现过的标签）
        if (frequentTags.isNotEmpty() && query.isBlank()) {
            TagSectionHeader(
                title = "常用标签",
                accent = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                frequentTags.forEach { tag ->
                    TagChipWithMenu(
                        label = tag,
                        selected = false,
                        favorite = false,
                        onToggle = { onToggle(tag) },
                        onToggleFavorite = { onToggleFavorite(tag) },
                        subtitle = enByZh[tag].orEmpty(),
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // 4. 全部分类折叠面板
        val candidateSet = remember(candidates) { candidates.toSet() }
        tagGroups.forEach { (category, tags) ->
            val visible = if (query.isBlank()) {
                tags
            } else {
                tags.filter {
                    it in candidateSet ||
                        it.contains(query, true) ||
                        enByZh[it]?.contains(query, true) == true
                }
            }
            if (visible.isEmpty()) return@forEach

            val isExpanded = query.isNotBlank() || (expanded[category] ?: false)
            val selectedInCat = tags.count { it in selectedSet }
            CategoryAccordionHeader(
                category = category,
                badgeText = if (selectedInCat > 0) "已选 $selectedInCat / ${tags.size}" else "${tags.size}",
                highlighted = selectedInCat > 0,
                expanded = isExpanded,
                onClick = { expanded[category] = !isExpanded },
            )
            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically(tween(180, easing = FastOutSlowInEasing)) + fadeIn(tween(140)),
                exit = shrinkVertically(tween(140)) + fadeOut(tween(90)),
            ) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    visible.take(120).forEach { tag ->
                        TagChipWithMenu(
                            label = tag,
                            selected = tag in selectedSet,
                            favorite = tag in favoriteTags,
                            onToggle = { onToggle(tag) },
                            onToggleFavorite = { onToggleFavorite(tag) },
                            subtitle = enByZh[tag].orEmpty(),
                        )
                    }
                    if (visible.size > 120) {
                        Text(
                            "仅显示前 120 个，输入关键词继续筛选",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
    }
}
