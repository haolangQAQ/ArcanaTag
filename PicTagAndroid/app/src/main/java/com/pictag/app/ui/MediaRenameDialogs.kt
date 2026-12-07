package com.pictag.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.data.MediaItem
import com.pictag.app.data.NaturalSort
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType

internal fun splitDisplayName(name: String): Pair<String, String> {
    val dot = name.lastIndexOf('.')
    return if (dot > 0 && dot < name.length - 1) {
        val ext = name.substring(dot)
        if (ext.length <= 8 && ext.drop(1).all { it.isLetterOrDigit() }) {
            name.substring(0, dot) to ext
        } else {
            name to ""
        }
    } else {
        name to ""
    }
}

@Composable
internal fun SingleRenameDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (newStem: String) -> Unit,
) {
    val (origStem, origExt) = remember(currentName) { splitDisplayName(currentName) }
    var stem by remember(currentName) { mutableStateOf(origStem) }
    val trimmed = stem.trim()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名文件") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "只修改图库中的显示名称，不会破坏底层加密文件或原文件链接。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = stem,
                        onValueChange = { stem = it.take(120) },
                        label = { Text("文件名") },
                        singleLine = true,
                        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                        modifier = Modifier.weight(1f),
                    )
                    if (origExt.isNotEmpty()) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            border = BorderStroke(1.dp, accentBorderBrush(0.6f)),
                        ) {
                            Text(
                                origExt,
                                style = PicTagType.monoNumber.copy(fontSize = 12.sp),
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = trimmed.isNotEmpty(),
                onClick = { onConfirm(trimmed) },
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BatchRenameDialog(
    items: List<MediaItem>,
    defaultPrefix: String = "",
    onDismiss: () -> Unit,
    onConfirm: (orderedIds: List<Long>, prefix: String, startNumber: Int) -> Unit,
) {
    val suggestedPrefix = remember(items, defaultPrefix) {
        defaultPrefix.trim().takeIf { it.isNotEmpty() }
            ?: items.firstOrNull()?.name?.substringBeforeLast('.')?.take(24)
            ?: "作品"
    }
    var prefix by remember(suggestedPrefix) { mutableStateOf(suggestedPrefix) }
    var startText by remember { mutableStateOf("1") }
    var orderMode by remember { mutableStateOf("natural") } // natural / current / time

    val orderedItems = remember(items, orderMode) {
        when (orderMode) {
            "current" -> items
            "time" -> items.sortedWith(compareBy<MediaItem> { it.timestamp }.thenBy { it.id })
            else -> items.sortedWith(
                compareBy<MediaItem, String>(NaturalSort.FilenameComparator) { it.name }
                    .thenBy { it.timestamp }
                    .thenBy { it.id },
            )
        }
    }
    val startNum = startText.toIntOrNull()?.coerceIn(0, 99999) ?: 1
    val cleanPrefix = prefix.trim().trimEnd('_', '-', ' ')
    val digits = maxOf(2, (startNum + orderedItems.size - 1).coerceAtLeast(1).toString().length)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("批量序列重命名（${items.size} 项）") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = prefix,
                    onValueChange = { prefix = it.take(48) },
                    label = { Text("统一前缀（例如：第01话）") },
                    singleLine = true,
                    shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = startText,
                    onValueChange = { raw ->
                        startText = raw.filter { it.isDigit() }.take(5)
                    },
                    label = { Text("起始编号") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "编号依据顺序",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = orderMode == "natural",
                        onClick = { orderMode = "natural" },
                        label = { Text("原文件名自然序") },
                    )
                    FilterChip(
                        selected = orderMode == "time",
                        onClick = { orderMode = "time" },
                        label = { Text("时间从早到晚") },
                    )
                    FilterChip(
                        selected = orderMode == "current",
                        onClick = { orderMode = "current" },
                        label = { Text("当前展示顺序") },
                    )
                }
                if (cleanPrefix.isNotEmpty() && orderedItems.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, accentBorderBrush(0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "重命名预览（自动保留原扩展名）",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            val previewIndices = buildList {
                                val last = orderedItems.lastIndex
                                for (i in 0 until minOf(3, orderedItems.size)) add(i)
                                if (last >= 3) add(last)
                            }.distinct()
                            previewIndices.forEachIndexed { pos, idx ->
                                if (pos == 3 && idx > 3) {
                                    Text(
                                        "……",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                val item = orderedItems[idx]
                                val (_, ext) = splitDisplayName(item.name)
                                val seq = (startNum + idx).toString().padStart(digits, '0')
                                Text(
                                    "${item.name}  →  ${cleanPrefix}_$seq$ext",
                                    style = PicTagType.monoNumber.copy(fontSize = 11.sp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
            }
        },
        confirmButton = {
            TextButton(
                enabled = cleanPrefix.isNotEmpty() && orderedItems.isNotEmpty(),
                onClick = { onConfirm(orderedItems.map { it.id }, cleanPrefix, startNum) },
            ) {
                Text("确认重命名")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
