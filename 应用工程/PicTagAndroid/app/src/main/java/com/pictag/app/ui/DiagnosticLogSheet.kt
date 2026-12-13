package com.pictag.app.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.pictag.app.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 设置页「诊断日志」面板：查看最近 200 行、复制、分享 .log、清空。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DiagnosticLogSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var refreshKey by remember { mutableStateOf(0) }
    var notice by remember { mutableStateOf("") }
    // 「仅看错误/异常」开关：开启后只看 W/E，并优先展示最近 50 条 E 的环形缓冲
    // （即使日志文件被轮转/清空，真实报错也不会被普通 I 日志冲掉）。
    var problemsOnly by rememberSaveable { mutableStateOf(false) }

    val lines by produceState(initialValue = emptyList<String>(), refreshKey, problemsOnly) {
        value = withContext(Dispatchers.IO) {
            if (problemsOnly) {
                val ring = AppLogger.recentErrorEntries(AppLogger.MAX_ERROR_ENTRIES)
                val fromFile = AppLogger.recentProblemEntries(200)
                (fromFile + ring).distinct()
            } else {
                AppLogger.recentLines(200)
            }
        }
    }
    val errorCount by produceState(initialValue = 0, refreshKey) {
        value = AppLogger.errorCount()
    }

    LaunchedEffect(notice) {
        if (notice.isBlank()) return@LaunchedEffect
        kotlinx.coroutines.delay(2400L)
        notice = ""
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("诊断日志", style = MaterialTheme.typography.headlineSmall)
            val adbPath = remember { AppLogger.adbLogPath() }
            Text(
                if (adbPath != null) {
                    "ADB 可直读：$adbPath · 单文件 3 MB · 保留 2 份轮转"
                } else {
                    "路径：${context.filesDir}/logs/pictag.log · 单文件 3 MB · 保留 2 份轮转"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (notice.isNotBlank()) {
                Text(notice, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
            }

            // 错误筛选：一键在「全部」与「仅错误/异常(W/E)」之间切换。
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !problemsOnly,
                    onClick = { problemsOnly = false },
                    label = { Text("全部") },
                )
                FilterChip(
                    selected = problemsOnly,
                    onClick = { problemsOnly = true },
                    label = { Text(if (errorCount > 0) "仅错误/异常 ($errorCount)" else "仅错误/异常") },
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    if (problemsOnly) "只显示 W/E，含完整异常栈" else "最近 ${lines.size} 条",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    modifier = Modifier.weight(1f),
                    onClick = { refreshKey++ },
                ) { Text("刷新") }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val text = lines.joinToString("\n")
                        clipboard.setText(AnnotatedString(text))
                        notice = if (text.isEmpty()) "暂无日志" else "已复制 ${lines.size} 行"
                    },
                ) { Text("复制") }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            val file = AppLogger.currentLogFile()
                            if (file == null || !file.exists()) {
                                notice = "暂无日志文件"
                                return@launch
                            }
                            val uri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file,
                            )
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                putExtra(Intent.EXTRA_SUBJECT, "ArcanaTag 诊断日志")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            withContext(Dispatchers.Main) {
                                runCatching {
                                    context.startActivity(Intent.createChooser(intent, "导出诊断日志"))
                                }.onFailure { notice = "分享失败：${it.message}" }
                            }
                        }
                    },
                ) { Text("分享") }
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = {
                        AppLogger.clear()
                        refreshKey++
                        notice = "日志已清空"
                    },
                ) { Text("清空") }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 420.dp)
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                    ),
            ) {
                if (lines.isEmpty()) {
                    Text(
                        "暂无日志。发生崩溃、模型加载失败或导入异常时会自动记录。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                } else {
                    SelectionContainer {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            items(lines) { line ->
                                Text(
                                    line,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    maxLines = 6,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            clipboard.setText(AnnotatedString(line))
                                            notice = "已复制该条日志"
                                        }
                                        .padding(horizontal = 10.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    "共 ${lines.size} 行",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
            Box(modifier = Modifier.fillMaxWidth().heightIn(min = 4.dp), contentAlignment = Alignment.Center) {}
        }
    }
}
