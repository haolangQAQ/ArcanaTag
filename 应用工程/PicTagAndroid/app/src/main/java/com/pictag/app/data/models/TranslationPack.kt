package com.pictag.app.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One immutable, app-pinned offline pack. No remote manifest, gallery data, credentials or archive paths. */
internal object TranslationPack {
    const val SIZE = 396704608L
    const val SHA = "85d89eab3fb0f99b70e26c243b9955d491277d15897e7b3ab25ba357148484d4"
    private val installing = Mutex()
    private fun target(context: Context) =
        File(context.noBackupFilesDir, "translation-v1/${MangaGgufTranslator.FILE_LIGHT}")

    fun active(context: Context) = target(context).takeIf { it.isFile && it.length() == SIZE }

    internal suspend fun verifyCopy(input: InputStream, tmp: File, progress: (Int) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        var last = -1
        val buffer = ByteArray(128 * 1024)
        tmp.outputStream().use { stream ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                count += n
                require(count <= SIZE) { "模型文件过大" }
                digest.update(buffer, 0, n)
                stream.write(buffer, 0, n)
                val percent = (count * 100 / SIZE).toInt()
                if (last != percent) { last = percent; progress(percent) }
            }
            stream.fd.sync()
        }
        check(count == SIZE && digest.digest().joinToString("") { "%02x".format(it) } == SHA) {
            "文件不完整或版本不符，请选择本版 0.6B 模型包"
        }
    }

    suspend fun install(context: Context, local: Uri?, url: String, progress: (Int) -> Unit) =
        withContext(Dispatchers.IO) {
            installing.withLock {
                val target = target(context)
                val dir = requireNotNull(target.parentFile)
                check(dir.isDirectory || dir.mkdirs())
                val tmp = File(dir, "install.part")
                tmp.delete()
                check(dir.usableSpace > SIZE + 32 * 1024 * 1024) { "请先留出 420 MiB 可用空间" }
                try {
                    if (local != null) {
                        requireNotNull(context.contentResolver.openInputStream(local)).use { verifyCopy(it, tmp, progress) }
                    } else {
                        val address = URL(url.trim())
                        require(address.protocol == "https" && address.userInfo == null) { "请使用 HTTPS 模型直链" }
                        val connection = address.openConnection() as HttpsURLConnection
                        try {
                            connection.connectTimeout = 15_000
                            connection.readTimeout = 30_000
                            connection.useCaches = false
                            check(connection.responseCode == 200 && connection.url.protocol == "https")
                            connection.inputStream.use { verifyCopy(it, tmp, progress) }
                        } finally { connection.disconnect() }
                    }
                    currentCoroutineContext().ensureActive()
                    MangaGgufTranslator.checkAndInstall(tmp, target)
                } finally { tmp.delete() }
            }
        }
}
