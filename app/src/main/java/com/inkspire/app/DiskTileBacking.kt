package com.inkspire.app

import android.content.Context
import java.io.File
import java.util.UUID
import java.util.zip.CRC32

/**
 * Owns process-scoped, app-private temporary tile swap storage.
 *
 * Swap files are deliberately separate from durable project/recovery data:
 * they bound the active decoded working set, but are disposable after process
 * death. Crash recovery will use a separate journal/project store.
 */
internal object InkspireTileStorage {
    private val lock = Any()
    @Volatile private var sessionDirectory: File? = null

    fun initialize(context: Context) = synchronized(lock) {
        if (sessionDirectory != null) return@synchronized
        val root = File(context.applicationContext.filesDir, "inkspire/swap")
        check(root.exists() || root.mkdirs()) { "Cannot create Inkspire's private tile storage." }

        // Swap sessions are process-scoped and deliberately not recovery data.
        // Any prior session belongs to a dead process and can be reclaimed now.
        root.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("session-") }
            ?.forEach { it.deleteRecursively() }

        val session = File(root, "session-${UUID.randomUUID()}")
        check(session.mkdirs()) { "Cannot create Inkspire's tile swap session." }
        sessionDirectory = session
    }

    fun newStoreFile(): File = synchronized(lock) {
        val directory = checkNotNull(sessionDirectory) {
            "Inkspire tile storage must be initialized by InkCanvasView first."
        }
        File(directory, "tiles-${UUID.randomUUID()}.swap")
    }
}

/**
 * Append-only compressed tile backing with a compact in-memory index.
 * Records are CRC checked before decode. Replaced records are reclaimed by
 * compaction so repeated painting does not grow the swap file without bound.
 */
internal class DiskTileBacking(private val file: File) {
    private data class Record(val payloadOffset: Long, val length: Int, val crc: Long)

    private var handle = java.io.RandomAccessFile(file, "rw")
    private val records = HashMap<Long, Record>()
    private var livePayloadBytes = 0L
    private var staleBytes = 0L
    private var closed = false

    @Synchronized
    fun write(key: Long, bitmap: android.graphics.Bitmap) {
        checkOpen()
        val output = java.io.ByteArrayOutputStream(64 * 1024)
        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)) {
            "Could not encode a tile for local swap."
        }
        val payload = output.toByteArray()
        val crc = CRC32().apply { update(payload, 0, payload.size) }.value
        val previous = records[key]
        val projected = handle.length() + payload.size + HEADER_BYTES
        if (projected > MAX_FILE_BYTES) compact()
        check(handle.length() + payload.size + HEADER_BYTES <= MAX_FILE_BYTES) {
            "Inkspire's local tile swap reached its storage limit. Free device storage before continuing."
        }

        handle.seek(handle.length())
        handle.writeInt(payload.size)
        handle.writeLong(crc)
        val offset = handle.filePointer
        handle.write(payload)

        if (previous != null) {
            staleBytes += previous.length + HEADER_BYTES
            livePayloadBytes -= previous.length
        }
        records[key] = Record(offset, payload.size, crc)
        livePayloadBytes += payload.size
        compactIfNeeded()
    }

    @Synchronized
    fun read(key: Long): android.graphics.Bitmap? {
        checkOpen()
        val record = records[key] ?: return null
        handle.seek(record.payloadOffset - HEADER_BYTES)
        val length = handle.readInt()
        val expectedCrc = handle.readLong()
        check(length == record.length && expectedCrc == record.crc && length in 1..MAX_RECORD_BYTES) {
            "Inkspire tile swap record is damaged."
        }
        val payload = ByteArray(length)
        handle.readFully(payload)
        val actualCrc = CRC32().apply { update(payload, 0, payload.size) }.value
        check(actualCrc == expectedCrc) { "Inkspire tile swap checksum failed." }
        val options = android.graphics.BitmapFactory.Options().apply {
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            inMutable = true
            inScaled = false
        }
        val decoded = android.graphics.BitmapFactory.decodeByteArray(
            payload, 0, payload.size, options
        ) ?: error("Inkspire could not decode a tile from local swap.")

        // Drawing tiles must always be mutable: drawPath() creates a Canvas(tile).
        // Keep a defensive fallback because decoder implementations may not honour
        // mutability for every encoded/configuration combination.
        return if (decoded.isMutable) {
            decoded
        } else {
            try {
                decoded.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
                    ?: error("Inkspire could not create a mutable tile from local swap.")
            } finally {
                if (!decoded.isRecycled) decoded.recycle()
            }
        }
    }

    @Synchronized
    fun remove(key: Long) {
        checkOpen()
        records.remove(key)?.let {
            livePayloadBytes -= it.length
            staleBytes += it.length + HEADER_BYTES
            compactIfNeeded()
        }
    }

    @Synchronized
    fun clear() {
        checkOpen()
        records.clear()
        livePayloadBytes = 0L
        staleBytes = 0L
        handle.setLength(0L)
        handle.seek(0L)
    }

    @Synchronized
    fun closeAndDelete() {
        if (closed) return
        runCatching { handle.close() }
        closed = true
        runCatching { file.delete() }
    }

    private fun compactIfNeeded() {
        if (staleBytes > COMPACT_MIN_STALE_BYTES &&
            staleBytes > livePayloadBytes / 2L
        ) compact()
    }

    private fun compact() {
        checkOpen()
        if (records.isEmpty()) {
            handle.setLength(0L)
            handle.seek(0L)
            staleBytes = 0L
            livePayloadBytes = 0L
            return
        }

        val temporary = File(file.parentFile, file.name + ".compact")
        val newRecords = HashMap<Long, Record>(records.size)
        java.io.RandomAccessFile(temporary, "rw").use { output ->
            output.setLength(0L)
            records.forEach { (key, record) ->
                handle.seek(record.payloadOffset - HEADER_BYTES)
                val length = handle.readInt()
                val crc = handle.readLong()
                check(length == record.length && crc == record.crc)
                val payload = ByteArray(length)
                handle.readFully(payload)
                output.seek(output.length())
                output.writeInt(length)
                output.writeLong(crc)
                val offset = output.filePointer
                output.write(payload)
                newRecords[key] = Record(offset, length, crc)
            }
            output.fd.sync()
        }
        handle.close()
        try {
            check(temporary.renameTo(file)) { "Could not compact Inkspire's local tile swap." }
            handle = java.io.RandomAccessFile(file, "rw")
        } catch (error: Throwable) {
            // Preserve access to the old backing file if replacement fails.
            handle = java.io.RandomAccessFile(file, "rw")
            runCatching { temporary.delete() }
            throw error
        }
        records.clear()
        records.putAll(newRecords)
        staleBytes = 0L
        livePayloadBytes = records.values.sumOf { it.length.toLong() }
    }

    private fun checkOpen() = check(!closed) { "Inkspire tile swap is already closed." }

    companion object {
        private const val HEADER_BYTES = 12L
        private const val MAX_RECORD_BYTES = 4 * 1024 * 1024
        private const val MAX_FILE_BYTES = 1024L * 1024L * 1024L
        private const val COMPACT_MIN_STALE_BYTES = 4L * 1024L * 1024L
    }
}
