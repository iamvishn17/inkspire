package com.inkspire.app

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class SentinelSnapshot(
    val timestamp: Long, val pssKb: Int, val privateDirtyKb: Int,
    val javaHeapUsedBytes: Long, val javaHeapMaxBytes: Long, val nativeHeapBytes: Long,
    val systemAvailableKb: Long, val systemLowMemory: Boolean, val cpuTimeMs: Long
)

object Sentinel {
    private const val SAMPLE_PERIOD_SECONDS = 2L
    private const val JOURNAL_FLUSH_EVERY = 3
    private const val EMERGENCY_RESERVE_BYTES = 64L * 1024L
    private val initialized = AtomicBoolean(false)
    private val io = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "Inkspire-Sentinel").apply { isDaemon = true }
    }
    @Volatile private var appContext: Context? = null
    @Volatile private var latest = SentinelSnapshot(0, 0, 0, 0, 0, 0, 0, false, 0)
    @Volatile private var samplesSinceSync = 0
    private var previousHandler: Thread.UncaughtExceptionHandler? = null
    private val lock = Any()

    private fun root() = File(requireNotNull(appContext).filesDir, "sentinel").apply { mkdirs() }
    private fun journal() = File(root(), "session-events.log")
    private fun emergency() = File(root(), "emergency-crash.log")
    private fun sessionMarker() = File(root(), "session.active")
    private fun reportsDir() = File(root(), "reports").apply { mkdirs() }

    fun initialize(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        appContext = context.applicationContext
        try {
            val marker = sessionMarker()
            if (marker.exists()) {
                appendDurable("ABNORMAL_TERMINATION_SUSPECTED previous_session=" + marker.readText().trim())
                File(root(), "previous-session-recovered.txt").writeText(
                    "Previous process ended without recording a clean activity shutdown. This may indicate a crash, ANR, system kill, force-stop, or power loss; it does not identify the cause.\n"
                )
            }
            marker.writeText("started_at=" + System.currentTimeMillis() + " pid=" + Process.myPid())
            RandomAccessFile(File(root(), "emergency.reserve"), "rw").use { it.setLength(EMERGENCY_RESERVE_BYTES) }
        } catch (_: Throwable) { }
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            recordFatalCrash(thread, throwable)
            previousHandler?.uncaughtException(thread, throwable)
        }
        io.scheduleAtFixedRate({
            try {
                latest = sampleNow()
                appendJournal(formatSample(latest))
            } catch (t: Throwable) {
                appendJournal("SAMPLE_FAILURE type=" + t.javaClass.name + " message=" + safe(t.message))
            }
        }, 0, SAMPLE_PERIOD_SECONDS, TimeUnit.SECONDS)
        appendDurable("SESSION_START pid=" + Process.myPid() + " app_version=0.0.7.5")
    }

    fun snapshot(): SentinelSnapshot = latest
    fun recordEvent(name: String, details: String = "") {
        if (appContext == null) return
        synchronized(lock) {
            try {
                journal().appendText("EVENT time=" + System.currentTimeMillis() + " name=" + safe(name) + " details=" + safe(details) + "\n")
                syncJournalOccasionally()
            } catch (_: Throwable) { }
        }
    }
    fun reportFiles(): List<File> = try {
        reportsDir().listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()
    } catch (_: Throwable) { emptyList() }
    fun markCleanExit() {
        try {
            appendDurable("CLEAN_ACTIVITY_EXIT time=" + System.currentTimeMillis())
            sessionMarker().delete()
        } catch (_: Throwable) { }
    }

    private fun sampleNow(): SentinelSnapshot {
        val context = requireNotNull(appContext)
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val debug = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        val runtime = Runtime.getRuntime()
        return SentinelSnapshot(
            System.currentTimeMillis(), debug.totalPss, debug.totalPrivateDirty,
            runtime.totalMemory() - runtime.freeMemory(), runtime.maxMemory(),
            Debug.getNativeHeapAllocatedSize(), memory.availMem / 1024L, memory.lowMemory,
            Process.getElapsedCpuTime()
        )
    }
    private fun formatSample(s: SentinelSnapshot) =
        "SAMPLE t=" + s.timestamp + " pss_kb=" + s.pssKb + " private_dirty_kb=" + s.privateDirtyKb +
        " java_used_b=" + s.javaHeapUsedBytes + " java_max_b=" + s.javaHeapMaxBytes +
        " native_heap_b=" + s.nativeHeapBytes + " system_avail_kb=" + s.systemAvailableKb +
        " system_low=" + s.systemLowMemory + " cpu_ms=" + s.cpuTimeMs

    private fun recordFatalCrash(thread: Thread, throwable: Throwable) {
        val now = System.currentTimeMillis()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date(now))
        val report = File(reportsDir(), "crash-" + stamp + ".txt")
        val snapshot = try { sampleNow().also { latest = it } } catch (_: Throwable) { latest }
        val text = buildString {
            appendLine("INKSPIRE SENTINEL CRASH REPORT")
            appendLine("timestamp=" + now)
            appendLine("app_version=0.0.7.5")
            appendLine("pid=" + Process.myPid() + " thread=" + thread.name)
            appendLine("pss_kb=" + snapshot.pssKb + " private_dirty_kb=" + snapshot.privateDirtyKb)
            appendLine("java_heap_used_bytes=" + snapshot.javaHeapUsedBytes + " java_heap_max_bytes=" + snapshot.javaHeapMaxBytes)
            appendLine("native_heap_bytes=" + snapshot.nativeHeapBytes)
            appendLine("system_available_kb=" + snapshot.systemAvailableKb + " system_low_memory=" + snapshot.systemLowMemory)
            appendLine("cpu_time_ms=" + snapshot.cpuTimeMs)
            appendLine("exception_type=" + throwable.javaClass.name)
            appendLine("exception_message=" + safe(throwable.message))
            appendLine("stacktrace:")
            throwable.stackTrace.take(160).forEach { appendLine(" at " + it) }
            var cause = throwable.cause
            var depth = 0
            while (cause != null && depth++ < 5) {
                appendLine("caused_by=" + cause.javaClass.name + ": " + safe(cause.message))
                cause.stackTrace.take(60).forEach { appendLine(" at " + it) }
                cause = cause.cause
            }
        }
        // Minimal first write: preserve a crash marker even if full report creation fails.
        try {
            FileOutputStream(emergency(), true).use { out ->
                out.write(("CRASH time=" + now + " type=" + throwable.javaClass.name + " pss_kb=" + snapshot.pssKb + "\n").toByteArray())
                out.flush()
                out.fd.sync()
            }
        } catch (_: Throwable) { }
        try {
            FileOutputStream(report, false).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
        } catch (_: Throwable) { }
        appendDurable("FATAL_CRASH time=" + now + " type=" + throwable.javaClass.name + " pss_kb=" + snapshot.pssKb)
    }
    private fun appendDurable(line: String) {
        synchronized(lock) {
            try {
                FileOutputStream(journal(), true).use { out ->
                    out.write((line + "\n").toByteArray(Charsets.UTF_8))
                    out.flush()
                    out.fd.sync()
                }
            } catch (_: Throwable) { }
        }
    }
    private fun appendJournal(line: String) {
        synchronized(lock) {
            try {
                journal().appendText(line + "\n")
                syncJournalOccasionally()
            } catch (_: Throwable) { }
        }
    }
    private fun syncJournalOccasionally() {
        samplesSinceSync++
        if (samplesSinceSync >= JOURNAL_FLUSH_EVERY) {
            RandomAccessFile(journal(), "rw").use { it.fd.sync() }
            samplesSinceSync = 0
        }
    }
    private fun safe(value: String?): String = (value ?: "").replace('\n', ' ').replace('\r', ' ').take(500)
}
