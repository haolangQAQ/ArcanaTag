package com.pictag.app.data

import android.app.ActivityManager
import android.app.KeyguardManager
import android.os.PowerManager
import com.pictag.app.TaggingService
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Bounded, opt-in diagnostic events. Inputs are state counters and process-local tokens. */
internal object TaggingDiagnostics {
    private val processToken = UUID.randomUUID().toString()
    private val events = ArrayDeque<String>()
    private var lastCpu = Process.getElapsedCpuTime()
    private var lastCommit = 0L
    private var sequence = 0L
    private val workerItem = ThreadLocal<String>()

    fun beginItem(token: String?) {
        if (token != null) workerItem.set(token)
    }

    fun endItem() = workerItem.remove()

    fun workerEvent(event: String, outcome: String = "", durationMs: Long? = null) {
        val token = workerItem.get() ?: return
        record(event, TaggingSessionController.current(), outcome, token, durationMs)
    }
    @Volatile private var context: Context? = null
    @Volatile var enabled = false
        private set

    @Synchronized
    fun bind(app: Context) {
        if (context != null) return
        context = app.applicationContext
        enabled = app.getSharedPreferences("tag_diagnostics", Context.MODE_PRIVATE).getBoolean("enabled", false)
    }

    @Synchronized
    fun configure(app: Context, on: Boolean) {
        bind(app)
        enabled = on
        app.getSharedPreferences("tag_diagnostics", Context.MODE_PRIVATE).edit().putBoolean("enabled", on).apply()
        if (!on) {
            events.clear()
            AtomicFile(traceFile(app)).delete()
        }
    }

    @Synchronized
    fun record(
        event: String,
        snapshot: TaggingSessionSnapshot?,
        outcome: String = "",
        itemToken: String? = null,
        durationMs: Long? = null,
    ) {
        if (!enabled) return
        val now = SystemClock.elapsedRealtime()
        if (event == "job_created") lastCommit = 0L
        if (event == "tags_and_features_committed") lastCommit = now
        val cpu = Process.getElapsedCpuTime()
        val entry = JSONObject()
            .put("event", event)
            .put("runId", snapshot?.runToken)
            .put("seq", ++sequence)
            .put("durationMs", durationMs)
            .put("service", TaggingService.foregroundState.name)
            .put("sinceCommitMs", if (lastCommit == 0L) null else now - lastCommit)
            .put("remaining", snapshot?.let { (it.totalKnown - it.completed).coerceAtLeast(0) })
            .put("retries", snapshot?.retries)
            .put("failed", snapshot?.failed)
            .put("succeeded", snapshot?.succeeded)
            .put("generation", snapshot?.generation)
            .put("itemToken", itemToken)
            .put("phase", snapshot?.phaseLabel)
            .put("elapsedMs", SystemClock.elapsedRealtime())
            .put("uptimeMs", SystemClock.uptimeMillis())
            .put("cpuDeltaMs", (cpu - lastCpu).coerceAtLeast(0))
            .put("process", processToken)
            .put("api", Build.VERSION.SDK_INT)
            .put("completed", snapshot?.completed)
            .put("total", snapshot?.totalKnown)
            .put("outcome", outcome)
        if (event == "heartbeat" || event == "ui_hidden" || event == "job_created") {
            runCatching {
                val power = context?.getSystemService(PowerManager::class.java)
                entry.put("screenOn", power?.isInteractive)
                entry.put("thermal", power?.currentThermalStatus)
                entry.put("locked", context?.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked)
            }
        }
        lastCpu = cpu
        if (events.size == 400) events.removeFirst()
        events.addLast(entry.toString())
    }

    fun recordPreviousExit() {
        if (!enabled || Build.VERSION.SDK_INT < 30) return
        val app = context ?: return
        val activity = app.getSystemService(ActivityManager::class.java)
        val reason = runCatching {
            activity?.getHistoricalProcessExitReasons(app.packageName, 0, 1)?.firstOrNull()?.reason
        }.getOrNull() ?: return
        record("process_restart", null, reason.toString())
    }

    @Synchronized
    fun flush(): File? {
        val app = context ?: return null
        if (!enabled) return null
        val target = traceFile(app)
        if (events.isEmpty()) return target.takeIf { it.isFile }
        target.parentFile?.mkdirs()
        val file = AtomicFile(target)
        val previous = runCatching { file.openRead().bufferedReader().use { it.readLines() } }.getOrDefault(emptyList())
        val merged = (previous + events).takeLast(400)
        val pending = File(target.parentFile, target.name + ".pending")
        try {
            pending.outputStream().use { out ->
                out.write(merged.joinToString("\n", postfix = "\n").toByteArray())
                out.fd.sync()
            }
            Files.move(
                pending.toPath(), target.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
            )
            events.clear()
            return target
        } finally {
            pending.delete()
        }
    }

    private fun traceFile(app: Context) = File(app.filesDir, "logs/tagging-anonymous.jsonl")
}
