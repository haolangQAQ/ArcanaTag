package com.pictag.app.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.GalleryViewModel
import com.pictag.app.data.AiFeatureSummary
import com.pictag.app.data.Album
import com.pictag.app.data.MediaItem
import com.pictag.app.data.trashDaysLeft
import com.pictag.app.ui.theme.LocalPicTagAccents
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType

private val StaticMosaicShape = RoundedCornerShape(15.dp)

/**
 * #14 收藏状态的乐观覆盖。
 *
 * 点赞只影响一条记录，不应该为了刷新一个图标去重建整条 PagingData；
 * 由 App 根部提供，卡片按 mediaId 取覆盖值，做到原地更新。
 */
internal val LocalOptimisticFavorites = androidx.compose.runtime.compositionLocalOf<Map<Long, Boolean>> { emptyMap() }

/** 网格卡片快捷喜欢按钮，默认关闭以避免滑屏误触。 */
internal val LocalGridQuickFavorite = androidx.compose.runtime.compositionLocalOf { false }

@Composable
private fun MediaItem.isFavoriteNow(): Boolean {
    val overrides = LocalOptimisticFavorites.current
    return overrides[id] ?: favorite
}

/**
 * 144Hz-Optimized Antigravity Media Cards:
 * - Zero hardware `shadowElevation` inside scrolling cells (eliminates RenderThread shadow-caster stalls!).
 * - Zero-allocation idle state; dynamic pebble corner morphing (`15dp -> 26dp`) activates ONLY while pressed/selected.
 * - Supports natural artwork aspect ratios (`masonryMode = true`) for Pinterest/Google Arts-style staggered galleries.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MediaCard(
    item: MediaItem,
    viewModel: GalleryViewModel,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    showFavorite: Boolean = true,
    compactTile: Boolean = false,
    masonryMode: Boolean = false,
    enableLongClick: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val accents = LocalPicTagAccents.current
    val isFavorite = item.isFavoriteNow()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val morphing = pressed || (selectionMode && selected)

    val tileScale = if (morphing) {
        val animated by animateFloatAsState(
            targetValue = if (selectionMode && selected) 0.89f else 0.94f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
            label = "antigravityCardScale",
        )
        animated
    } else {
        1f
    }

    // 瀑布流按原图比例排版；但横图的原比例会让高度骤降（16:9 → 高只有宽的 0.56 倍），
    // 看起来就是"图片突然变小一大截"。这里把比例夹到 0.85~1.45，保证任何图都填满格子。
    val tileAspect = if (masonryMode) item.aspectRatio.coerceIn(0.85f, 1.45f) else 1f

    if (compactTile) {
        val tileShape = if (morphing) {
            val radius by animateDpAsState(
                targetValue = if (selectionMode && selected) 26.dp else 22.dp,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
                label = "mosaicMorphRadius",
            )
            RoundedCornerShape(radius)
        } else {
            StaticMosaicShape
        }

        Box(
            modifier = modifier
                .fillMaxWidth()
                .aspectRatio(tileAspect)
                .clip(StaticMosaicShape)
                .background(
                    if (selectionMode && selected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                )
                .semantics { if (selectionMode) this.selected = selected }
                .then(
                    if (enableLongClick) {
                        Modifier.combinedClickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = onClick,
                            onLongClick = onLongClick,
                        )
                    } else {
                        Modifier.clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = onClick,
                        )
                    },
                ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (tileScale != 1f) {
                            scaleX = tileScale
                            scaleY = tileScale
                        }
                    }
                    .clip(tileShape)
                    .border(
                        width = if (selectionMode && selected) 1.6.dp else 0.75.dp,
                        color = if (selectionMode && selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                        },
                        shape = tileShape,
                    ),
            ) {
                MediaThumb(
                    item = item,
                    viewModel = viewModel,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.48f)),
                            ),
                        ),
                )
                if (item.type == "video") {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(5.dp)
                            .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = "视频",
                            tint = Color.White,
                            modifier = Modifier.size(12.dp),
                        )
                        if (item.durationMs != null) {
                            Spacer(Modifier.width(2.dp))
                            Text(
                                formatDuration(item.durationMs),
                                style = PicTagType.monoNumber.copy(fontSize = 10.sp),
                                color = Color.White,
                            )
                        }
                    }
                }
                if (item.isR18) {
                    Text(
                        "R18",
                        style = PicTagType.monoKicker.copy(fontSize = 9.sp, letterSpacing = 0.6.sp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(5.dp)
                            .background(
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.94f),
                                CircleShape,
                            )
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
                if (showFavorite && LocalGridQuickFavorite.current && !selectionMode) {
                    IconButton(
                        onClick = onToggleFavorite,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(34.dp),
                    ) {
                        Icon(
                            if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            contentDescription = if (isFavorite) "取消收藏" else "收藏",
                            tint = if (isFavorite) accents.favorite else Color.White.copy(alpha = 0.90f),
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
            if (selectionMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary
                            else Color.Black.copy(alpha = 0.42f),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (selected) {
                            Icons.Default.CheckCircle
                        } else {
                            Icons.Default.RadioButtonUnchecked
                        },
                        contentDescription = null,
                        tint = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
        }
        return
    }

    // 2-column Editorial Art Bento Card (zero shadowElevation for locked 144Hz scroll!)
    val bentoAspect = if (masonryMode) item.aspectRatio.coerceIn(0.64f, 1.45f) else 0.90f
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                if (tileScale != 1f) {
                    scaleX = tileScale
                    scaleY = tileScale
                }
            }
            .semantics { if (selectionMode) this.selected = selected }
            .then(
                if (enableLongClick) {
                    Modifier.combinedClickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick,
                        onLongClick = onLongClick,
                    )
                } else {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick,
                    )
                },
            ),
        shape = RoundedCornerShape(PicTagTokens.radiusMedium),
        color = if (selectionMode && selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.58f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = if (selectionMode && selected) {
            BorderStroke(1.8.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f))
        },
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(bentoAspect)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(17.dp)),
            ) {
                MediaThumb(
                    item = item,
                    viewModel = viewModel,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)),
                            ),
                        ),
                )
                if (item.type == "video") {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.48f))
                            .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = "视频",
                            modifier = Modifier.size(22.dp),
                            tint = Color.White,
                        )
                    }
                    if (item.durationMs != null) {
                        Text(
                            formatDuration(item.durationMs),
                            style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                            color = Color.White,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(PicTagTokens.s)
                                .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                if (item.isR18) {
                    Text(
                        "R18",
                        style = PicTagType.monoKicker.copy(fontSize = 9.sp, letterSpacing = 0.7.sp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(PicTagTokens.s)
                            .background(
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.94f),
                                CircleShape,
                            )
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                if (selectionMode) {
                    Icon(
                        imageVector = if (selected) {
                            Icons.Default.CheckCircle
                        } else {
                            Icons.Default.RadioButtonUnchecked
                        },
                        contentDescription = null,
                        tint = if (selected) MaterialTheme.colorScheme.primary else Color.White,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(PicTagTokens.s)
                            .size(24.dp),
                    )
                } else if (showFavorite && LocalGridQuickFavorite.current) {
                    IconButton(
                        onClick = onToggleFavorite,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(30.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.42f))
                                .border(0.75.dp, Color.White.copy(alpha = 0.22f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = if (isFavorite) "取消收藏" else "收藏",
                                tint = if (isFavorite) accents.favorite else Color.White,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
            Column(
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.trashedAt > 0) {
                    Text(
                        "回收站 · 剩余 ${item.trashDaysLeft()} 天",
                        style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                } else if (item.tags.isEmpty()) {
                    Text(
                        "暂无标签",
                        style = PicTagType.editorialSubtitle.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val preview = remember(item.id, item.tags) { item.tags.take(2) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f, fill = false),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            preview.forEach { tag ->
                                val tagPalette = rememberTagPillPalette(resolveTagVisualKind(tag))
                                Surface(
                                    shape = CircleShape,
                                    color = tagPalette?.container ?: MaterialTheme.colorScheme.surfaceContainer,
                                    border = tagPalette?.let { BorderStroke(0.5.dp, it.border) },
                                    modifier = Modifier.widthIn(max = 112.dp),
                                ) {
                                    Text(
                                        tag,
                                        style = PicTagType.condensedPill.copy(fontSize = 11.sp),
                                        color = tagPalette?.content ?: MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        if (item.tagCount > 2) {
                            Text(
                                "+${item.tagCount - 2}",
                                style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FanStackMediaCard(
    coverItem: MediaItem,
    backPreviews: List<MediaItem>,
    album: Album,
    memberCount: Int,
    viewModel: GalleryViewModel,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    compactTile: Boolean = false,
    masonryMode: Boolean = false,
    enableLongClick: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val isFavorite = coverItem.isFavoriteNow()
    // 角标文案与 CollectionsScreen 的菜单文案同源，避免"菜单写文件夹、卡片写合集"这种不一致。
    val pillLabel = remember(album.clusterKind, memberCount) {
        stackBadgeLabelOf(album.clusterKind, memberCount)
    }
    val backShape = RoundedCornerShape(if (compactTile) 14.dp else 20.dp)
    val tileAspect = if (compactTile) {
        if (masonryMode) coverItem.aspectRatio.coerceIn(0.85f, 1.45f) else 1f
    } else {
        if (masonryMode) coverItem.aspectRatio.coerceIn(0.85f, 1.45f) else 0.90f
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp, start = 4.dp, end = 4.dp),
    ) {
        if (backPreviews.size >= 2) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(tileAspect)
                    .graphicsLayer {
                        rotationZ = -5.2f
                        translationX = -6f
                        translationY = -4f
                        alpha = 0.82f
                    }
                    .clip(backShape)
                    .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f), backShape),
            ) {
                MediaThumb(
                    item = backPreviews[1],
                    viewModel = viewModel,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        if (backPreviews.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(tileAspect)
                    .graphicsLayer {
                        rotationZ = 4.6f
                        translationX = 6f
                        translationY = -2f
                        alpha = 0.90f
                    }
                    .clip(backShape)
                    .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.78f), backShape),
            ) {
                MediaThumb(
                    item = backPreviews[0],
                    viewModel = viewModel,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        Box(modifier = Modifier.fillMaxWidth()) {
            MediaCard(
                item = coverItem,
                viewModel = viewModel,
                selectionMode = selectionMode,
                selected = selected,
                onClick = onClick,
                onLongClick = onLongClick,
                onToggleFavorite = onToggleFavorite,
                compactTile = compactTile,
                masonryMode = masonryMode,
                enableLongClick = enableLongClick,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!selectionMode) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.74f),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(if (compactTile) 6.dp else 10.dp),
                ) {
                    Text(
                        text = pillLabel,
                        style = PicTagType.monoNumber.copy(fontSize = 10.sp),
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MediaRow(
    item: MediaItem,
    viewModel: GalleryViewModel,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    showFavorite: Boolean = true,
    stackBadge: String? = null,
) {
    val accents = LocalPicTagAccents.current
    val isFavorite = item.isFavoriteNow()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val rowScale = if (pressed) {
        val animated by animateFloatAsState(
            targetValue = 0.97f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
            label = "rowScale",
        )
        animated
    } else {
        1f
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                if (rowScale != 1f) {
                    scaleX = rowScale
                    scaleY = rowScale
                }
            }
            .semantics { if (selectionMode) this.selected = selected }
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        shape = RoundedCornerShape(PicTagTokens.radiusMedium),
        color = if (selectionMode && selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = if (selectionMode && selected) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f))
        },
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) {
                MediaThumb(
                    item = item,
                    viewModel = viewModel,
                    modifier = Modifier.fillMaxSize(),
                )
                if (item.type == "video") {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.48f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.width(PicTagTokens.m))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        item.trashedAt > 0 ->
                            "回收站 · 还剩 ${item.trashDaysLeft()} 天"
                        item.tags.isEmpty() -> "暂无标签 · 点此添加"
                        else -> item.tags.joinToString(" · ")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(PicTagTokens.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!stackBadge.isNullOrBlank()) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                text = stackBadge,
                                style = PicTagType.monoNumber.copy(fontSize = 10.sp),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                            )
                        }
                    }
                    if (item.isR18) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Text(
                                "R18",
                                style = PicTagType.monoKicker.copy(fontSize = 9.sp, letterSpacing = 0.5.sp),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                            )
                        }
                    }
                    if (item.type == "video" && item.durationMs != null) {
                        Text(
                            formatDuration(item.durationMs),
                            style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (selectionMode) {
                Icon(
                    imageVector = if (selected) {
                        Icons.Default.CheckCircle
                    } else {
                        Icons.Default.RadioButtonUnchecked
                    },
                    contentDescription = null,
                    tint = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier
                        .padding(horizontal = PicTagTokens.s)
                        .size(22.dp),
                )
            } else if (showFavorite) {
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = if (isFavorite) "取消收藏" else "收藏",
                        tint = if (isFavorite) accents.favorite
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

internal val LocalAiFeatureSummaries =
    compositionLocalOf<State<Map<Long, AiFeatureSummary>>> { mutableStateOf(emptyMap()) }

/**
 * 网格里一个格子大概有多宽（像素）。
 *
 * 缩略图解码按这个值做降采样档位，避免"小格子解码大原图"。
 * 0 表示调用方没提供，按存储尺寸（[com.pictag.app.data.MediaRepository] 的 THUMB_MAX）解码。
 */
internal val LocalThumbTargetPx = compositionLocalOf { 0 }

/**
 * Zero-Flicker 144Hz Thumbnail Loader:
 * Synchronously checks `viewModel.peekThumbnail` on Frame 0 so cached thumbnails render immediately
 * without launching a coroutine or flashing a placeholder!
 */
@Composable
internal fun MediaThumb(
    item: MediaItem,
    viewModel: GalleryViewModel,
    modifier: Modifier = Modifier,
) {
    var measuredPx by remember { mutableStateOf(0) }
    val targetPx = if (measuredPx > 0) measuredPx else LocalThumbTargetPx.current
    val thumbName = item.entity.encryptedThumbName
    val syncCached = remember(thumbName, targetPx) {
        viewModel.peekThumbnail(item.entity, targetPx)
    }
    var asyncBitmap by remember(thumbName, targetPx) { mutableStateOf<Bitmap?>(null) }
    var finished by remember(thumbName, targetPx) { mutableStateOf(thumbName == null || syncCached != null) }

    if (syncCached == null && !finished) {
        LaunchedEffect(thumbName, targetPx) {
            asyncBitmap = viewModel.loadThumbnail(item.entity, targetPx)
            finished = true
        }
    }

    val summaries = LocalAiFeatureSummaries.current
    val faceSummary by remember(summaries, item.id) {
        derivedStateOf { summaries.value[item.id] }
    }
    val cropAlignment = remember(faceSummary?.faceCenterX, faceSummary?.faceCenterY) {
        val fx = faceSummary?.faceCenterX
        val fy = faceSummary?.faceCenterY
        if (fx != null && fy != null) {
            BiasAlignment(
                horizontalBias = ((fx - 0.5f) * 2f).coerceIn(-1f, 1f),
                verticalBias = ((fy - 0.5f) * 2f).coerceIn(-1f, 1f),
            )
        } else {
            Alignment.Center
        }
    }

    val bitmap = syncCached ?: asyncBitmap
    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    Box(
        modifier = modifier.onSizeChanged { size ->
            val width = size.width
            val bucket = ((width + 31) / 32) * 32
            if (measuredPx != bucket) measuredPx = bucket
        }.background(MaterialTheme.colorScheme.surfaceContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                alignment = cropAlignment,
                filterQuality = FilterQuality.Low,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (finished && item.type != "video") {
            Icon(
                Icons.Default.Photo,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
internal fun ThumbShimmerPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

internal fun cardBrush(item: MediaItem): Brush {
    val palettes = listOf(
        Color(0xFF1A222D) to Color(0xFF283548),
        Color(0xFF1C2630) to Color(0xFF273746),
        Color(0xFF222831) to Color(0xFF313946),
    )
    val pair = palettes[(item.id % palettes.size).toInt()]
    return Brush.linearGradient(listOf(pair.first, pair.second))
}

internal fun formatDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
