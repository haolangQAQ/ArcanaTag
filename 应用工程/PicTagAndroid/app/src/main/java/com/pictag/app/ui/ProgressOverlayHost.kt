package com.pictag.app.ui

import com.pictag.app.data.activeWorkFraction

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * — 不遮挡页面的进度浮层容器。
 *
 * 三条硬规则：
 * 1. **限宽 + 贴右下角**：不再 `fillMaxWidth` 横跨整屏，绝不压住底部 FAB 和左侧按钮。
 * 2. **可收起**：收起后缩成一枚极小的进度胶囊，点一下再展开。
 * 3. **不拦空白区触摸**：容器只占自身测量尺寸，空白区不消费事件
 * （Compose 只在本节点边界内命中触摸，这里不做任何全屏 overlay/pointerInput）。
 */
@Composable
internal fun ProgressOverlayHost(
    visible: Boolean,
    fraction: Float,
    label: String,
    modifier: Modifier = Modifier,
    content: @Composable (expanded: Boolean, onCollapse: () -> Unit) -> Unit,
) {
    if (!visible) return
    var expanded by rememberSaveable { mutableStateOf(true) }

    Box(modifier = modifier) {
        if (expanded) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .widthIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // 收起按钮做成很轻的一行，不占额外交互面积。
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable { expanded = false },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.ExpandMore,
                                contentDescription = "收起进度浮窗",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
                content(true) { expanded = false }
            }
        } else {
            CollapsedProgressPill(
                fraction = fraction,
                label = label,
                onExpand = { expanded = true },
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }
}

/** 收起态：一枚小胶囊，只显示百分比与细进度环，点一下展开。 */
@Composable
internal fun CollapsedProgressPill(
    fraction: Float?,
    label: String,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = fraction?.takeIf { it.isFinite() }?.let { activeWorkFraction(it) }
    Surface(
        modifier = modifier
            .widthIn(max = 168.dp)
            .clip(CircleShape)
            .clickable(onClick = onExpand),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.95f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                if (progress == null) {
                    androidx.compose.material3.CircularProgressIndicator(
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(22.dp),
                    )
                } else {
                    androidx.compose.material3.CircularProgressIndicator(
                        progress = { progress },
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = "${(progress * 100f).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                text = label.ifBlank { "进行中" },
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                Icons.Default.ExpandLess,
                contentDescription = "展开进度浮窗",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

/** 供卡片内使用的小号「收起」按钮。 */
@Composable
internal fun OverlayCollapseButton(onCollapse: () -> Unit) {
    IconButton(onClick = onCollapse, modifier = Modifier.size(26.dp)) {
        Icon(
            Icons.Default.Close,
            contentDescription = "收起",
            modifier = Modifier.size(14.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 极小的角标（无任务时不显示）。 */
@Composable
internal fun OverlayDot(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary),
    )
}
