package com.pictag.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * P0 #4 — 应用内轻量运行日志。
 *
 * 全部写盘都在单后台线程完成，主线程只做字符串拼接和一次任务入队，绝不阻塞 UI。
 * `filesDir/logs/pictag.log` 单文件 3 MiB，超过即轮转为 pictag.1.log / pictag.2.log
 * （最多保留 2 份轮转）。日志不含图片内容、路径以外的个人隐私信息尽量最小化。
 */
object AppLogger {
    private const val MAX_FILE_BYTES = 3L * 1024 * 1024
    private const val ROTATION_COUNT = 2
    private const val MAX_LINE_CHARS = 8_000

    /** 内存中单独保留的最近错误条数：绝不因普通 I 日志刷屏而丢失真实报错。 */
    const val MAX_ERROR_ENTRIES = 50

    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pictag-logger").apply { isDaemon = true }
    }
    /**
     * 线程安全的时间戳格式器（WP6 9.1）。
     *
     * 旧的共享 `SimpleDateFormat` 不是线程安全的：多线程同时写日志会出现乱码时间戳，
     * 甚至抛 ArrayIndexOutOfBoundsException。`DateTimeFormatter` 不可变且线程安全。
     */
    private val timeFormat: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

    /** 外部镜像默认关闭：只有显式调试才允许把日志镜像到外部目录（WP6 9.1 隐私）。 */
    @Volatile
    private var externalMirrorEnabled: Boolean = false

    fun setExternalMirrorEnabled(enabled: Boolean) {
        externalMirrorEnabled = enabled
    }

    private val FILE_TOKEN = Regex(
        "[\\w\\-\\u4e00-\\u9fa5（）()\\[\\]【】 ]{1,120}" +
            "\\.(?:jpe?g|png|webp|gif|bmp|heic|avif|mp4|mov|mkv|webm|avi)",
        RegexOption.IGNORE_CASE,
    )
    private val URI_TOKEN = Regex("(?:content|file|android\\.resource)://\\S+")
    private val HASH_TOKEN = Regex("\\b[0-9a-fA-F]{32,128}\\b")

    /**
     * 日志脱敏：默认不落文件名、URI 与哈希全文。
     *
     * 不追求覆盖所有私有内容，只保证"最容易泄漏媒体信息的字段"不进日志；
     * 真正需要定位时用 mediaId 而不是文件名。
     */
    private fun sanitize(message: String): String {
        var out = URI_TOKEN.replace(message, "<uri>")
        out = FILE_TOKEN.replace(out, "<file>")
        // 十六进制哈希（contentHash / pixelHash）只保留前 8 位。
        out = HASH_TOKEN.replace(out) { m ->
            val hex = m.value
            if (hex.length >= 32) hex.take(8) + "…" else hex
        }
        return out
    }

    /** E 级错误（含完整异常栈）的环形缓冲。 */
    private val errorRing = ArrayDeque<String>()

    @Volatile
    private var logDir: File? = null

    @Volatile
    private var mirrorLogDir: File? = null

    @Volatile
    private var installed = false

    /** Application.onCreate 调用一次；重复调用安全。 */
    fun init(context: Context) {
        val app = context.applicationContext
        val dir = File(app.filesDir, "logs")
        runCatching { if (!dir.exists()) dir.mkdirs() }
        logDir = dir
        val extDir = if (externalMirrorEnabled || BuildConfig.DEBUG) {
            runCatching { app.getExternalFilesDir("logs") }
                .getOrNull()
                ?.takeIf { it.absolutePath != dir.absolutePath }
        } else {
            null
        }
        if (extDir != null) {
            runCatching { if (!extDir.exists()) extDir.mkdirs() }
            mirrorLogDir = extDir
            writer.execute { runCatching { backfillMirrorLogs(dir, extDir) } }
        }
        if (!installed) {
            installed = true
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                e("Crash", "未捕获异常 thread=${thread.name}", error)
                flush()
                previous?.uncaughtException(thread, error)
            }
        }
        i("AppLogger", "started pid=${android.os.Process.myPid()} log=${dir.absolutePath} adb=${extDir?.absolutePath ?: "none"}")
    }

    /** ADB 可直接读取的外部私有目录日志路径（无需 root / debuggable）。 */
    fun adbLogPath(): String? = mirrorLogDir?.let { File(it, "pictag.log").absolutePath }

    fun d(tag: String, message: String) = log("D", tag, message, null)
    fun i(tag: String, message: String) = log("I", tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = log("W", tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = log("E", tag, message, error)

    /** 供调用方显式脱敏单个字段（例如需要记录文件名时改用 mediaId）。 */
    fun redact(value: String): String = sanitize(value)

    /** 模型加载/推理耗时与异常栈。 */
    fun model(tag: String, modelName: String, phase: String, elapsedMs: Long, error: Throwable? = null) {
        val msg = "model=$modelName phase=$phase elapsed=${elapsedMs}ms"
        if (error != null) e(tag, msg, error) else i(tag, msg)
    }

    /** 导入批次事件：start / skip / pause / resume / cancel / done / error。 */
    fun import(event: String, detail: String, error: Throwable? = null) {
        val msg = "import event=$event $detail"
        if (error != null) e("Import", msg, error) else i("Import", msg)
    }

    /** Room 迁移与关键数据库错误。 */
    fun database(event: String, detail: String, error: Throwable? = null) {
        val msg = "db event=$event $detail"
        if (error != null) e("Database", msg, error) else i("Database", msg)
    }

    /** 3D 空间深度估计事件：start / done / cache-hit / failed / released。 */
    fun depth(event: String, detail: String, error: Throwable? = null) {
        val msg = "depth event=$event $detail"
        if (error != null) e("Depth", msg, error) else i("Depth", msg)
    }

    private fun log(level: String, tag: String, message: String, error: Throwable?) {
        val dir = logDir ?: return
        val safeMessage = if (message.length > MAX_LINE_CHARS) {
            message.take(MAX_LINE_CHARS) + "…(truncated)"
        } else {
            message
        }
        val line = buildString {
            append(timeFormat.format(Instant.ofEpochMilli(System.currentTimeMillis())))
            append(" ").append(level).append("/").append(tag).append(": ").append(sanitize(safeMessage))
            if (error != null) {
                append('\n')
                append(stackTraceOf(error))
            }
        }
        // 错误单独进环形缓冲：即使日志文件被轮转/清空，最近 50 条 E 仍可在诊断页直接看到。
        if (level == "E") pushErrorEntry(line)
        if (level == "E" || level == "W") {
            val summary = safeMessage.take(500)
            runCatching {
                if (level == "E") {
                    android.util.Log.e("PicTag-$tag", summary, error)
                } else {
                    android.util.Log.w("PicTag-$tag", summary, error)
                }
            }
        }
        val mirror = mirrorLogDir
        writer.execute {
            runCatching { appendLine(dir, line) }
            if (mirror != null) {
                runCatching { appendLine(mirror, line) }
            }
        }
    }

    private fun backfillMirrorLogs(srcDir: File, dstDir: File) {
        if (!dstDir.exists()) dstDir.mkdirs()
        val names = listOf("pictag.log") + (1..ROTATION_COUNT).map { "pictag.$it.log" }
        for (name in names) {
            val src = File(srcDir, name)
            val dst = File(dstDir, name)
            if (src.exists() && src.length() > 0L && (!dst.exists() || dst.length() < src.length())) {
                src.copyTo(dst, overwrite = true)
            }
        }
    }

    @Synchronized
    private fun pushErrorEntry(entry: String) {
        while (errorRing.size >= MAX_ERROR_ENTRIES) errorRing.removeFirst()
        errorRing.addLast(entry)
    }

    /** 最近 N 条 E 级错误（含完整异常栈），新→旧不变，按时间正序返回。 */
    @Synchronized
    fun recentErrorEntries(limit: Int = MAX_ERROR_ENTRIES): List<String> {
        val take = limit.coerceIn(1, MAX_ERROR_ENTRIES)
        val list = errorRing.toList()
        return if (list.size > take) list.takeLast(take) else list
    }

    /** 错误条数（诊断页角标用）。 */
    @Synchronized
    fun errorCount(): Int = errorRing.size

    private fun stackTraceOf(error: Throwable): String {
        val out = java.io.StringWriter()
        java.io.PrintWriter(out).use { error.printStackTrace(it) }
        val text = out.toString()
        return if (text.length > MAX_LINE_CHARS) text.take(MAX_LINE_CHARS) + "…(truncated)" else text
    }

    private fun appendLine(dir: File, line: String) {
        val current = File(dir, "pictag.log")
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        if (current.exists() && current.length() + bytes.size > MAX_FILE_BYTES) rotate(dir, current)
        FileOutputStream(current, true).use { it.write(bytes) }
    }

    private fun rotate(dir: File, current: File) {
        val oldest = File(dir, "pictag.$ROTATION_COUNT.log")
        if (oldest.exists()) oldest.delete()
        for (i in ROTATION_COUNT - 1 downTo 1) {
            val src = File(dir, "pictag.$i.log")
            if (src.exists()) src.renameTo(File(dir, "pictag.${i + 1}.log"))
        }
        current.renameTo(File(dir, "pictag.1.log"))
    }

    /** 等待后台队列写完（仅供崩溃兜底与测试/导出前使用）。 */
    fun flush() {
        val latch = CountDownLatch(1)
        writer.execute { latch.countDown() }
        runCatching { latch.await(3, TimeUnit.SECONDS) }
    }

    fun currentLogFile(): File? = logDir?.let { File(it, "pictag.log") }.takeIf { it?.exists() == true }

    /** 仅供单测直接构造大日志，绕过后台队列以便快速验证轮转。 */
    internal fun writeLineForTest(line: String) {
        val dir = logDir ?: return
        appendLine(dir, line)
        mirrorLogDir?.let { mirror -> runCatching { appendLine(mirror, line) } }
    }

    /** 最近 N 行；先读当前文件，不足再读轮转文件。此方法是同步磁盘读，调用方应在 IO 线程。 */
    fun recentLines(limit: Int = 200): List<String> {
        flush()
        val dir = logDir ?: return emptyList()
        val result = ArrayList<String>(limit)
        val files = listOf(File(dir, "pictag.log")) +
            (1..ROTATION_COUNT).map { File(dir, "pictag.$it.log") }
        for (file in files) {
            if (!file.exists()) continue
            val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
            result.addAll(lines)
        }
        return if (result.size > limit) result.takeLast(limit) else result
    }

    /** 清空当前日志及所有轮转文件；异步执行。 */
    fun clear() {
        synchronized(this) { errorRing.clear() }
        val mirror = mirrorLogDir
        writer.execute {
            val dir = logDir ?: return@execute
            File(dir, "pictag.log").delete()
            for (i in 1..ROTATION_COUNT) File(dir, "pictag.$i.log").delete()
            if (mirror != null) {
                File(mirror, "pictag.log").delete()
                for (i in 1..ROTATION_COUNT) File(mirror, "pictag.$i.log").delete()
            }
        }
    }

    /**
     * 只看 W/E 级（含异常栈的多行条目）。
     * 先把多行日志按「行首时间戳」聚合成条目，再按级别过滤，避免栈信息被拆散。
     */
    fun recentProblemEntries(limit: Int = 200): List<String> {
        flush()
        val dir = logDir ?: return emptyList()
        val files = listOf(File(dir, "pictag.log")) +
            (1..ROTATION_COUNT).map { File(dir, "pictag.$it.log") }
        val entries = ArrayList<String>()
        for (file in files) {
            if (!file.exists()) continue
            runCatching { file.readLines(Charsets.UTF_8) }.getOrDefault(emptyList()).forEach { line ->
                if (ENTRY_HEADER.containsMatchIn(line)) {
                    entries += line
                } else if (entries.isNotEmpty()) {
                    entries[entries.size - 1] = entries[entries.size - 1] + "\n" + line
                }
            }
        }
        val problems = entries.filter { entry ->
            val header = entry.substringBefore('\n')
            PROBLEM_HEADER.containsMatchIn(header)
        }
        return if (problems.size > limit) problems.takeLast(limit) else problems
    }

    private val ENTRY_HEADER = Regex("^\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3} [DIWE]/")
    private val PROBLEM_HEADER = Regex("^\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3} [WE]/")
}
