package com.pictag.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.pictag.app.data.MangaGgufTranslator
import com.pictag.app.data.TranslationPack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TranslationPackSettings() {
    val context = LocalContext.current.applicationContext
    if (remember { MangaGgufTranslator.hasBundledLightAsset(context) }) return
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var showUrl by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("漫画翻译 0.6B · 378 MiB，可选。导入后自动校验并试译。") }
    fun start(uri: Uri?) {
        if (busy) return
        busy = true
        status = "正在准备模型…"
        scope.launch {
            try {
                TranslationPack.install(context, uri, url) {
                    status = if (it == 100) "正在校验并试译…" else "接收模型 · $it%"
                }
                status = "试译通过，离线翻译已启用"
                url = ""
                showUrl = false
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Throwable) {
                status = "安装失败，原模型已保留。请检查文件、网络、内存和 420 MiB 可用空间。"
            } finally { busy = false }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) start(uri)
    }
    Text(status, style = MaterialTheme.typography.bodySmall)
    Row {
        TextButton(enabled = !busy, onClick = { pick.launch(arrayOf("*/*")) }) { Text("导入 GGUF") }
        TextButton(enabled = !busy, onClick = { showUrl = !showUrl }) { Text("使用下载链接") }
    }
    if (showUrl) {
        OutlinedTextField(value = url, onValueChange = { url = it }, enabled = !busy, singleLine = true,
            label = { Text("模型包 HTTPS 直链") })
        TextButton(enabled = !busy && url.trim().startsWith("https://"), onClick = { start(null) }) {
            Text("下载并启用")
        }
    }
}
