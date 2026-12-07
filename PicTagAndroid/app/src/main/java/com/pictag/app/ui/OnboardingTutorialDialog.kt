package com.pictag.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FolderSpecial
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MovieFilter
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pictag.app.ui.theme.PicTagTokens
import com.pictag.app.ui.theme.PicTagType

private data class TutorialStep(
    val kicker: String,
    val title: String,
    val summary: String,
    val bullets: List<String>,
    val icon: ImageVector,
    val badge: String,
)

@Composable
internal fun OnboardingTutorialDialog(
    onFinish: () -> Unit,
) {
    val steps = remember {
        listOf(
            TutorialStep(
                kicker = "01 // PRIVACY & SAFETY",
                title = "100% 本地离线 · 绝不用作品训练 AI",
                summary = "所有图片、视频加密与 AI 识图都在你的手机内部运行，安装包没有任何联网权限。",
                bullets = listOf(
                    "绝对不把你的任何画作、照片或视频用于 AI 训练、微调、风格模仿或任何二次创作。",
                    "绝对不上传云端，不收集账号、设备信息或标签记录；换机时可通过加密备份包自主迁移。",
                    "支持主密码与「伪装空库密码」，并可防止系统截屏及后台多任务偷窥。",
                ),
                icon = Icons.Default.Lock,
                badge = "零联网零上传",
            ),
            TutorialStep(
                kicker = "02 // IMPORT & STORAGE",
                title = "省心入库 · 空间无感瘦身",
                summary = "点右下角「+ 导入」把相册里的图画或视频收入私密保险库。",
                bullets = listOf(
                    "三种存储模式：复制加密（保留相册原图）、移动加密（删掉相册原图）、原位索引（仅占几 KB）。",
                    "图库太占空间时，可在「设置」里一键把旧版缩略图转为省流高画质 WebP，或给大体积 PNG 无损感瘦身。",
                    "所有缩略图与原图分块加密，滑动看图依然丝滑流畅。",
                ),
                icon = Icons.Default.FolderSpecial,
                badge = "安全省空间",
            ),
            TutorialStep(
                kicker = "03 // 9-MODEL OFFLINE AI",
                title = "9 合 1 自动打标与中文搜图",
                summary = "无需懂英文词条！离线识别二次元与兽人画风、R18 分级、画质与人脸位置。",
                bullets = listOf(
                    "ConvNeXt v3 搭配 JTP-3 兽人专家模型，自动贴出中文+英文常用标签。",
                    "顶部搜索框可直接打中文大白话搜图（如「白发红眼少女」「穿胶衣的狼人」），不用记准确词条。",
                    "按「精选画质」排序或看人脸居中封面，系统会自动避开裁掉主角头部。",
                ),
                icon = Icons.Default.AutoAwesome,
                badge = "直觉中文搜图",
            ),
            TutorialStep(
                kicker = "04 // VIEWER & PLAYER",
                title = "看漫、锁镜头比差分与专业播放器",
                summary = "专为画师、收图党和漫画阅读打磨的本地看图体验。",
                bullets = listOf(
                    "相似差分图支持放大后锁死位置，点 1 / 2 / 3 / 4 或「按住看首图」无缝对比改动。",
                    "收藏夹支持普通翻页、条漫上下无缝下拉、日漫从右往左翻页，并自动记住上次看到第几页。",
                    "视频支持 A-B 逐帧循环、拖进度看缩略预览图、5 倍双指缩放与一键截取高清帧入库。",
                ),
                icon = Icons.Default.MovieFilter,
                badge = "看图看漫看片",
            ),
        )
    }

    var page by remember { mutableIntStateOf(0) }
    val current = steps[page]

    AlertDialog(
        onDismissRequest = {},
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        current.kicker,
                        style = PicTagType.monoKicker,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            current.badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            current.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                    Text(
                        current.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    current.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Medium,
                )
                current.bullets.forEachIndexed { idx, line ->
                    Surface(
                        shape = RoundedCornerShape(PicTagTokens.radiusSmall),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(
                            0.75.dp,
                            if (page == 0 && idx == 0) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.48f)
                            } else {
                                Color.Transparent
                            },
                        ),
                    ) {
                        Text(
                            "• $line",
                            style = MaterialTheme.typography.bodySmall,
                            lineHeight = 19.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    steps.indices.forEach { idx ->
                        val active = idx == page
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 4.dp)
                                .size(width = if (active) 20.dp else 7.dp, height = 7.dp)
                                .clip(CircleShape)
                                .background(
                                    if (active) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant,
                                ),
                        )
                    }
                }
            }
        },
        dismissButton = {
            if (page > 0) {
                TextButton(onClick = { page-- }) {
                    Text("上一步")
                }
            } else {
                TextButton(onClick = onFinish) {
                    Text("跳过")
                }
            }
        },
        confirmButton = {
            if (page < steps.lastIndex) {
                Button(onClick = { page++ }) {
                    Text("下一步 (${page + 1}/${steps.size})")
                }
            } else {
                Button(onClick = onFinish) {
                    Text("开始使用")
                }
            }
        },
    )
}
