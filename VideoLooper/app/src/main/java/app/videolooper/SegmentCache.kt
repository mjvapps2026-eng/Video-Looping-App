package app.videolooper

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/**
 * Keeps encoded loops in the app's cache folder, so exporting the same clip at another length skips
 * encoding. The least recently used loops are removed first, and Android may clear the folder too.
 */
class SegmentCache(private val dir: File) {

    class Entry(val segment: Segment, val payload: File)

    fun payloadFile(key: String) = File(dir, "$key.payload")
    private fun indexFile(key: String) = File(dir, "$key.index")
    fun tempFile(name: String) = File(dir, "$name.tmp")

    /** Call before an export: removes what an interrupted one may have left behind. */
    fun prepare() {
        dir.mkdirs()
        dir.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    fun find(key: String): Entry? {
        val index = indexFile(key)
        val payload = payloadFile(key)
        if (!index.exists()) return null
        try {
            val segment = DataInputStream(index.inputStream().buffered()).use { Segment.readFrom(it) }
            if (payload.length() != segment.payloadSize) throw IOException("Damaged cache entry")
            index.setLastModified(System.currentTimeMillis())
            return Entry(segment, payload)
        } catch (e: IOException) {
            index.delete()
            payload.delete()
            return null
        }
    }

    /** The index is renamed into place last, so a half-written entry is never found. */
    fun store(key: String, segment: Segment, tempPayload: File): Entry {
        val payload = payloadFile(key)
        val tempIndex = tempFile("index")
        DataOutputStream(tempIndex.outputStream().buffered()).use { segment.writeTo(it) }
        if (!tempPayload.renameTo(payload) || !tempIndex.renameTo(indexFile(key))) {
            throw IOException("Could not save the encoded loop")
        }
        return Entry(segment, payload)
    }

    /** Removes the oldest entries until the cache fits [maxBytes]; [keepKey] always stays. */
    fun trim(maxBytes: Long, keepKey: String?) {
        val payloads = dir.listFiles { f -> f.name.endsWith(".payload") } ?: return
        var total = payloads.sumOf { it.length() }
        for (payload in payloads.sortedBy { indexFile(it.nameWithoutExtension).lastModified() }) {
            if (total <= maxBytes) return
            val key = payload.nameWithoutExtension
            if (key == keepKey) continue
            total -= payload.length()
            indexFile(key).delete()
            payload.delete()
        }
    }
}
