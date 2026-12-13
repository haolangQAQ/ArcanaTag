package com.pictag.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.data.ImportStorageMode
import com.pictag.app.data.PendingImport
import com.pictag.app.data.TaggingAcceleration
import com.pictag.app.data.TaggingMode
import com.pictag.app.data.TaggingOptions
import com.pictag.app.data.TaggingProfile
import com.pictag.app.data.TaggingSensitivity
import com.pictag.app.data.estimateImportOccupiedBytes
import com.pictag.app.ui.theme.LocalPicTagAccents
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType

@Composable
internal fun ImportOptionsDialog(
    pending: PendingImport,
    defaults: TaggingOptions,
    onEmptyTrash: () -> Unit = {},
    onAddMoreMedia: () -> Unit = {},
    onAddFolder: () -> Unit = {},
    onCancel: () -> Unit,
    onConfirm: (TaggingOptions) -> Unit,
) {
    var mode by remember { mutableStateOf(defaults.mode) }
    var acceleration by remember { mutableStateOf(defaults.acceleration) }
    var optimizeGraph by remember { mutableStateOf(defaults.optimizeGraph) }
    var videoKeyframes by remember { mutableStateOf(defaults.videoKeyframes) }
    var useCache by remember { mutableStateOf(defaults.useCache) }
    var storageMode by remember {
        mutableStateOf(
            if (!pending.allowExternalLink && defaults.storageMode == ImportStorageMode.LINK_EXTERNAL) {
                ImportStorageMode.COPY_ENCRYPTED
            } else {
                defaults.storageMode
            },
        )
    }
    LaunchedEffect(pending.allowExternalLink) {
        if (!pending.allowExternalLink && storageMode == ImportStorageMode.LINK_EXTERNAL) {
            storageMode = ImportStorageMode.COPY_ENCRYPTED
        }
    }
    var compressImages by remember { mutableStateOf(defaults.compressImages) }
    var profile by remember { mutableStateOf(defaults.profile) }
    var sensitivity by remember { mutableStateOf(defaults.sensitivity) }
    var maxTags by remember { mutableStateOf(defaults.clampedMaxTags) }
    var includeCharacterTags by remember { mutableStateOf(defaults.includeCharacterTags) }
    var showCancelConfirm by remember { mutableStateOf(false) }

    BackHandler(enabled = true) {
        showCancelConfirm = true
    }

    val estimatedOccupied = estimateImportOccupiedBytes(pending, storageMode, compressImages)
    val mediaSourceBytes = (pending.estimatedBytes - pending.otherBytes).coerceAtLeast(0L)
    val webpSavableBytes = if (compressImages && storageMode != ImportStorageMode.LINK_EXTERNAL) {
        (pending.compressibleImageBytes * 0.58).toLong()
    } else {
        0L
    }
    val safetyBytes = if (storageMode == ImportStorageMode.LINK_EXTERNAL) {
        40L * 1024 * 1024
    } else {
        120L * 1024 * 1024
    }
    val required = estimatedOccupied + safetyBytes
    val enough = if (pending.sizeUnknown && storageMode != ImportStorageMode.LINK_EXTERNAL) {
        pending.freeBytes > 200L * 1024 * 1024
    } else {
        pending.freeBytes >= required
    }

    val accents = LocalPicTagAccents.current
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            AtelierTopBar(
                title = "导入确认",
                subtitle = "离线加密 · 零联网",
                onBack = { showCancelConfirm = true },
                actions = {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
                        modifier = Modifier.padding(end = 6.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.Default.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                "本地隐私库",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                },
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 840.dp)
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = PicTagTokens.lg, vertical = PicTagTokens.m),
                    verticalArrangement = Arrangement.spacedBy(PicTagTokens.m),
                ) {
                    // Hero Import Summary Bento Card
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.78f)),
                    ) {
                        Column(
                            modifier = Modifier.padding(PicTagTokens.l),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        if (pending.otherCount > 0) {
                                            "本次共导入 ${pending.importableCount} 项（已跳过 ${pending.otherCount} 个非图视文件）"
                                        } else {
                                            "本次共导入 ${pending.importableCount} 项"
                                        },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        if (storageMode == ImportStorageMode.LINK_EXTERNAL) {
                                            "原位建立离线链接与索引，不复制原文件"
                                        } else {
                                            "入库后自动加密并离线识别标签"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    SmallActionPill(
                                        icon = Icons.Default.AddPhotoAlternate,
                                        label = "继续添加",
                                        onClick = onAddMoreMedia,
                                    )
                                    SmallActionPill(
                                        icon = Icons.Default.CreateNewFolder,
                                        label = "文件夹",
                                        onClick = onAddFolder,
                                    )
                                }
                            }

                            // 4-metric breakdown row: 总计 / 图片 / 视频 / 其他格式
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                BreakdownMetricTile(
                                    label = "总项目",
                                    value = pending.itemCount.toString(),
                                    unit = "项",
                                    subtext = null,
                                    accentColor = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                BreakdownMetricTile(
                                    label = "图片",
                                    value = pending.imageCount.toString(),
                                    unit = "张",
                                    subtext = if (pending.gifCount > 0) "含 ${pending.gifCount} 动图" else null,
                                    accentColor = accents.particleCyan,
                                    modifier = Modifier.weight(1f),
                                )
                                BreakdownMetricTile(
                                    label = "视频",
                                    value = pending.videoCount.toString(),
                                    unit = "个",
                                    subtext = null,
                                    accentColor = accents.particleViolet,
                                    modifier = Modifier.weight(1f),
                                )
                                BreakdownMetricTile(
                                    label = "其他格式",
                                    value = pending.otherCount.toString(),
                                    unit = "个",
                                    subtext = if (pending.otherCount > 0) "将自动略过" else null,
                                    accentColor = if (pending.otherCount > 0) {
                                        MaterialTheme.colorScheme.tertiary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            AnimatedVisibility(visible = pending.otherCount > 0) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                                ) {
                                    Text(
                                        text = if (pending.importableCount == 0) {
                                            "当前仅包含非图片/视频格式，请点击右上角「继续添加」挑选图库媒体。"
                                        } else {
                                            "已识别到 ${pending.otherCount} 个非图片/视频文件，导入时将自动略过，仅加密保存有效媒体。"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    )
                                }
                            }

                            // Estimated space panel
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            "预计导入占用空间",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            text = if (pending.sizeUnknown && storageMode != ImportStorageMode.LINK_EXTERNAL) {
                                                "大小待读取"
                                            } else {
                                                formatBytes(estimatedOccupied)
                                            },
                                            style = PicTagType.monoNumber.copy(fontSize = 15.sp),
                                            fontWeight = FontWeight.Bold,
                                            color = if (enough) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.error
                                            },
                                        )
                                    }

                                    val ratio = if (pending.freeBytes > 0L && (!pending.sizeUnknown || storageMode == ImportStorageMode.LINK_EXTERNAL)) {
                                        (estimatedOccupied.toFloat() / pending.freeBytes.toFloat()).coerceIn(0.03f, 1f)
                                    } else {
                                        0.08f
                                    }
                                    val animatedRatio by animateFloatAsState(
                                        targetValue = ratio,
                                        animationSpec = spring(
                                            dampingRatio = 0.85f,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                        label = "spaceRatioBar",
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(6.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(animatedRatio)
                                                .fillMaxHeight()
                                                .clip(CircleShape)
                                                .background(
                                                    if (enough) {
                                                        Brush.horizontalGradient(
                                                            listOf(accents.particleBlue, accents.particleCyan),
                                                        )
                                                    } else {
                                                        Brush.horizontalGradient(
                                                            listOf(
                                                                MaterialTheme.colorScheme.error,
                                                                MaterialTheme.colorScheme.tertiary,
                                                            ),
                                                        )
                                                    },
                                                ),
                                        )
                                    }

                                    val spaceDetail = when {
                                        storageMode == ImportStorageMode.LINK_EXTERNAL ->
                                            "原图/视频留在原处 · 仅存缩略图与索引 · 手机剩余 ${formatBytes(pending.freeBytes)}"
                                        storageMode == ImportStorageMode.MOVE_ENCRYPTED && webpSavableBytes > 0L ->
                                            "入库后可删原图释出空间，WebP 再省约 ${formatBytes(webpSavableBytes)} · 剩余 ${formatBytes(pending.freeBytes)}"
                                        storageMode == ImportStorageMode.MOVE_ENCRYPTED ->
                                            "源媒体 ${formatBytes(mediaSourceBytes)} · 导入后可一键删除相册原文件 · 剩余 ${formatBytes(pending.freeBytes)}"
                                        webpSavableBytes > 0L ->
                                            "源媒体 ${formatBytes(mediaSourceBytes)} · 已按 WebP 预估省约 ${formatBytes(webpSavableBytes)} · 剩余 ${formatBytes(pending.freeBytes)}"
                                        else ->
                                            "源媒体 ${if (pending.sizeUnknown) "未知" else formatBytes(mediaSourceBytes)} · 手机剩余 ${formatBytes(pending.freeBytes)}"
                                    }
                                    Text(
                                        spaceDetail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (enough) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (!enough) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Column(modifier = Modifier.padding(PicTagTokens.l)) {
                                Text(
                                    "手机可用空间不足",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Text(
                                    if (pending.allowExternalLink) {
                                        "可改用「原位索引」零复制入库，或使用「移动加密」分批移入。"
                                    } else {
                                        "建议清空回收站，或分批使用「移动加密」腾出空间。"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                                if (pending.trashBytes > 0L) {
                                    Spacer(Modifier.height(PicTagTokens.s))
                                    OutlinedButton(onClick = onEmptyTrash, shape = CircleShape) {
                                        Text("清空回收站（释放 ${formatBytes(pending.trashBytes)}）")
                                    }
                                }
                            }
                        }
                    } else if (pending.trashBytes > 50L * 1024 * 1024) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(PicTagTokens.radiusMedium),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = PicTagTokens.l, vertical = PicTagTokens.s),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "回收站占用 ${formatBytes(pending.trashBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedButton(onClick = onEmptyTrash, shape = CircleShape) {
                                    Text("立即清空")
                                }
                            }
                        }
                    }

                    // Storage strategy section card
                    ImportBentoSection(
                        icon = Icons.Default.Storage,
                        title = "存储方式",
                    ) {
                        ImportRadioRow(
                            selected = storageMode == ImportStorageMode.COPY_ENCRYPTED,
                            title = "复制加密（推荐）",
                            description = "库内保存加密副本，相册原文件保持不动",
                            onClick = { storageMode = ImportStorageMode.COPY_ENCRYPTED },
                        )
                        ImportRadioRow(
                            selected = storageMode == ImportStorageMode.MOVE_ENCRYPTED,
                            title = "移动加密（省双倍空间）",
                            description = "加密入库后请求系统删除原文件",
                            onClick = { storageMode = ImportStorageMode.MOVE_ENCRYPTED },
                        )
                        if (pending.allowExternalLink) {
                            ImportRadioRow(
                                selected = storageMode == ImportStorageMode.LINK_EXTERNAL,
                                title = "原位索引（几乎不占空间）",
                                description = "仅建缩略图与标签，删原文件会失效",
                                onClick = { storageMode = ImportStorageMode.LINK_EXTERNAL },
                            )
                        }
                        if (storageMode != ImportStorageMode.LINK_EXTERNAL) {
                            Spacer(Modifier.height(4.dp))
                            CompactImportSwitchRow(
                                title = "图片转省空间 WebP",
                                subtitle = "静态大图压至 86% 高画质 WebP（GIF 与视频不变）",
                                checked = compressImages,
                                onCheckedChange = { compressImages = it },
                            )
                        }
                    }

                    // AI Tagging strategy section card
                    ImportBentoSection(
                        icon = Icons.Default.AutoAwesome,
                        title = "AI 自动打标",
                    ) {
                        Text(
                            "仅对本次新导入的图片自动打标，不会重扫已有的老图",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                        Text(
                            "识别精度",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                        AntigravitySegmentedTrack(
                            options = listOf(
                                TaggingMode.FAST to "快速",
                                TaggingMode.CASCADE to "智能",
                                TaggingMode.HIGH to "精细",
                            ),
                            selected = mode,
                            onSelect = { mode = it },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val modeHint = buildString {
                            append(
                                when (mode) {
                                    TaggingMode.FAST -> "全图单次识别，速度最快、发热最低"
                                    TaggingMode.CASCADE -> "平时快速，遇长图或细节不足时自动补看局部"
                                    TaggingMode.HIGH -> "全图 + 多视野局部放大识别，细节更完整"
                                },
                            )
                            if (pending.gifCount > 0) {
                                append(" · 已启用多帧 GIF 动图采样识别")
                            }
                        }
                        Text(
                            modeHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )

                        ExpandableSection(
                            title = "高级打标选项",
                            subtitle = "画风偏好、标签上限 (${maxTags} 个)、芯片加速与抽帧",
                        ) {
                            Text(
                                "画风偏好",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                            )
                            AntigravitySegmentedTrack(
                                options = listOf(
                                    TaggingProfile.AUTO to "自动",
                                    TaggingProfile.FURRY to "兽人",
                                    TaggingProfile.ANIME to "二次元",
                                ),
                                selected = profile,
                                onSelect = { profile = it },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Text(
                                "标签数量策略",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
                            )
                            AntigravitySegmentedTrack(
                                options = listOf(
                                    TaggingSensitivity.STRICT to "精简",
                                    TaggingSensitivity.BALANCED to "均衡",
                                    TaggingSensitivity.RECALL to "丰富",
                                ),
                                selected = sensitivity,
                                onSelect = {
                                    sensitivity = it
                                    maxTags = it.maxTags
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            AnimatedTagCountSlider(
                                value = maxTags,
                                onValueChange = { maxTags = it },
                                modifier = Modifier.padding(top = 8.dp, bottom = 6.dp),
                            )

                            Text(
                                "计算引擎",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp, bottom = 6.dp),
                            )
                            AntigravitySegmentedTrack(
                                options = listOf(
                                    TaggingAcceleration.CPU to "CPU 兼容",
                                    TaggingAcceleration.NNAPI to "系统加速",
                                    TaggingAcceleration.QNN to "骁龙 NPU",
                                ),
                                selected = acceleration,
                                onSelect = { acceleration = it },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Spacer(Modifier.height(6.dp))
                            CompactImportSwitchRow(
                                title = "识别动漫角色名",
                                subtitle = "关闭可避免原创或兽设误匹配",
                                checked = includeCharacterTags,
                                onCheckedChange = { includeCharacterTags = it },
                            )
                            CompactImportSwitchRow(
                                title = "视频与动图精简抽帧",
                                subtitle = "加快长视频与动图处理速度（推荐）",
                                checked = videoKeyframes,
                                onCheckedChange = { videoKeyframes = it },
                            )
                            CompactImportSwitchRow(
                                title = "跳过已有标签作品",
                                subtitle = "节省重复识别时间",
                                checked = useCache,
                                onCheckedChange = { useCache = it },
                            )
                            CompactImportSwitchRow(
                                title = "开启多线程加速",
                                subtitle = "调用多核并行推理",
                                checked = optimizeGraph,
                                onCheckedChange = { optimizeGraph = it },
                            )
                        }
                    }

                    Spacer(Modifier.height(PicTagTokens.xs))
                }
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        modifier = Modifier
                            .widthIn(max = 840.dp)
                            .fillMaxWidth()
                            .padding(horizontal = PicTagTokens.lg, vertical = PicTagTokens.m),
                        horizontalArrangement = Arrangement.spacedBy(PicTagTokens.m),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { showCancelConfirm = true },
                            shape = CircleShape,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Text("取消")
                        }
                        Button(
                            enabled = enough && pending.importableCount > 0,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = accents.ctaContainer,
                                contentColor = accents.ctaContent,
                            ),
                            modifier = Modifier
                                .weight(1.75f)
                                .heightIn(min = 48.dp),
                            onClick = {
                                onConfirm(
                                    defaults.copy(
                                        mode = mode,
                                        acceleration = acceleration,
                                        optimizeGraph = optimizeGraph,
                                        videoKeyframes = videoKeyframes,
                                        useCache = useCache,
                                        moveOriginals = storageMode == ImportStorageMode.MOVE_ENCRYPTED,
                                        storageMode = storageMode,
                                        compressImages = compressImages,
                                        profile = profile,
                                        sensitivity = sensitivity,
                                        maxTags = maxTags,
                                        includeCharacterTags = includeCharacterTags,
                                        enableFurryJtp = defaults.enableFurryJtp,
                                    ),
                                )
                            },
                        ) {
                            Text(
                                if (pending.importableCount > 0) {
                                    "开始导入 ${pending.importableCount} 项"
                                } else {
                                    "暂无可导入媒体"
                                },
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCancelConfirm) {
        AlertDialog(
            onDismissRequest = { showCancelConfirm = false },
            title = { Text("放弃本次导入？") },
            text = { Text("已选中的 ${pending.itemCount} 项尚未入库，退出后需重新勾选。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCancelConfirm = false
                        onCancel()
                    },
                ) { Text("放弃导入") }
            },
            dismissButton = {
                TextButton(onClick = { showCancelConfirm = false }) {
                    Text("继续导入")
                }
            },
        )
    }
}

@Composable
private fun SmallActionPill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun BreakdownMetricTile(
    label: String,
    value: String,
    unit: String,
    subtext: String?,
    accentColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.padding(top = 3.dp),
            ) {
                Text(
                    value,
                    style = PicTagType.monoNumber.copy(fontSize = 18.sp),
                    fontWeight = FontWeight.Bold,
                    color = accentColor,
                )
                Text(
                    unit,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }
            if (!subtext.isNullOrBlank()) {
                Text(
                    subtext,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = accentColor.copy(alpha = 0.9f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun ImportBentoSection(
    icon: ImageVector,
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(PicTagTokens.radiusMedium),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Column(modifier = Modifier.padding(PicTagTokens.l)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 10.dp),
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            content()
        }
    }
}

@Composable
private fun CompactImportSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
internal fun ImportRadioRow(
    selected: Boolean,
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = PicTagTokens.xs),
        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.75f)
        },
        border = if (selected) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.85f))
        } else {
            null
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .padding(horizontal = PicTagTokens.m, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(20.dp),
            )
            Spacer(Modifier.width(PicTagTokens.m))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
internal fun ImportCheckRow(
    checked: Boolean,
    title: String,
    description: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = PicTagTokens.xs),
        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
        color = if (checked) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.75f)
        },
        border = if (checked) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f))
        } else {
            null
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
                .padding(horizontal = PicTagTokens.m, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(20.dp),
            )
            Spacer(Modifier.width(PicTagTokens.m))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

internal fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(java.util.Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
    val mb = kb / 1024.0
    if (mb < 10.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
    if (mb < 1024.0) return String.format(java.util.Locale.US, "%.0f MB", mb)
    val gb = mb / 1024.0
    return String.format(java.util.Locale.US, "%.1f GB", gb)
}
