package com.inkspire.studio

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Rolling frame timing, shown in the status bar and included in reports. */
class FrameMeter {
    private val ring = FloatArray(240)
    private var n = 0
    private var last = 0L
    @Volatile var worst = 0f; private set
    @Volatile var average = 0f; private set
    fun frame() {
        val now = SystemClock.elapsedRealtimeNanos()
        val d = (now - last) / 1e6f
        last = now
        if (d > 400) return                       // idle gap, not a slow frame
        ring[n++ % ring.size] = d
        if (n % 20 == 0) { val c = minOf(n, ring.size); var s = 0f; var w = 0f; for (i in 0 until c) { s += ring[i]; if (ring[i] > w) w = ring[i] }; average = s / c; worst = w }
    }
}

/** Records what happened before a crash and turns it into a report the artist can send. */
object Diagnostics {
    private lateinit var dir: File
    private lateinit var app: Context
    private val recent = ArrayDeque<String>()
    private val time get() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())

    fun install(context: Context) {
        app = context.applicationContext
        dir = File(app.filesDir, "diagnostics").apply { mkdirs() }
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val w = StringWriter().also { e.printStackTrace(PrintWriter(it)) }
                File(dir, "crash-${System.currentTimeMillis()}.txt").writeText("$time on ${t.name}\n$w\n\nRecent events\n${synchronized(recent) { recent.joinToString("\n") }}\n")
                dir.listFiles()?.filter { it.name.startsWith("crash-") }?.sortedByDescending { it.name }?.drop(20)?.forEach { it.delete() }
            }
            next?.uncaughtException(t, e)
        }
        log("start ${BuildConfig.VERSION_NAME} on ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
    }
    fun log(s: String) { synchronized(recent) { recent.addLast("$time  $s"); while (recent.size > 300) recent.removeFirst() } }

    /** Android's own record of how the app last ended, which also covers native crashes and freezes. */
    private fun exits(): List<ApplicationExitInfo> =
        if (Build.VERSION.SDK_INT >= 30) runCatching { app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 10) }.getOrDefault(emptyList()) else emptyList()

    private fun reason(e: ApplicationExitInfo) = if (Build.VERSION.SDK_INT < 30) "" else when (e.reason) {
        ApplicationExitInfo.REASON_CRASH -> "app crash"; ApplicationExitInfo.REASON_CRASH_NATIVE -> "engine crash"; ApplicationExitInfo.REASON_ANR -> "not responding"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "closed by Android: low memory"; ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "closed by you"
        ApplicationExitInfo.REASON_EXIT_SELF -> "normal exit"; ApplicationExitInfo.REASON_SIGNALED -> "stopped by Android"; else -> "other (${e.reason})"
    }
    fun summary(): List<String> {
        val f = SimpleDateFormat("d MMM, HH:mm", Locale.getDefault())
        return if (Build.VERSION.SDK_INT >= 30) exits().map { "${f.format(Date(it.timestamp))}: ${reason(it)}, ${it.pss / 1024} MB" } else dir.listFiles()?.map { it.name } ?: emptyList()
    }

    fun writeZip(out: File, engineStats: String, meter: FrameMeter) {
        ZipOutputStream(out.outputStream()).use { z ->
            fun put(n: String, b: ByteArray) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
            val mem = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
            put("report.txt", buildString {
                appendLine("Inkspire ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Build.SUPPORTED_ABIS.joinToString()}")
                appendLine("RAM ${mem.totalMem shr 20} MB, free ${mem.availMem shr 20} MB")
                appendLine("Engine $engineStats")
                appendLine("Frames: average ${"%.1f".format(meter.average)} ms, worst ${"%.1f".format(meter.worst)} ms")
                appendLine("\nEarlier sessions"); summary().forEach { appendLine(it) }
                appendLine("\nThis session"); synchronized(recent) { recent.forEach { appendLine(it) } }
            }.toByteArray())
            dir.listFiles()?.filter { it.name.startsWith("crash-") }?.forEach { put(it.name, it.readBytes()) }
            if (Build.VERSION.SDK_INT >= 30) exits().forEachIndexed { i, e -> runCatching { e.traceInputStream?.use { put("trace-$i-${reason(e).replace(Regex("[^a-z]+"), "-")}.txt", it.readBytes()) } } }
        }
    }
}
