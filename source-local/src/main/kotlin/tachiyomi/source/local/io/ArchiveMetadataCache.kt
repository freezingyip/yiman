package tachiyomi.source.local.io

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import tachiyomi.core.metadata.comicinfo.ComicInfo
import java.io.File
import java.io.IOException
import java.security.MessageDigest

@Inject
@SingleIn(AppScope::class)
class ArchiveMetadataCache(context: Context) {
    private val directory = File(context.cacheDir, "archive-metadata-v1")
    private var generation = 0L

    @Synchronized
    fun size(): Long = directory.listFiles().orEmpty().sumOf { it.length() }

    @Synchronized
    fun clear(): Int {
        generation++
        val entries = directory.listFiles().orEmpty()
        if (entries.count { it.delete() } != entries.size) throw IOException("Could not clear archive index")
        return entries.size
    }

    @Synchronized
    fun scan(folder: String): Scan {
        val digest = MessageDigest.getInstance("SHA-256").digest(folder.encodeToByteArray())
        val file = File(directory, digest.joinToString("") { "%02x".format(it) } + ".json")
        val saved = try {
            if (file.length() in 1L..MAX_BOOK_BYTES) {
                Json.decodeFromString<Map<String, ComicInfo?>>(file.readText())
            } else {
                emptyMap()
            }
        } catch (_: IOException) {
            emptyMap()
        } catch (_: SerializationException) {
            emptyMap()
        }
        return Scan(file, saved, generation)
    }

    inner class Scan internal constructor(
        private val file: File,
        private val saved: Map<String, ComicInfo?>,
        private val started: Long,
    ) {
        private val current = mutableMapOf<String, ComicInfo?>()

        fun lookup(uri: String, size: Long, modified: Long, read: () -> ComicInfo?): ComicInfo? {
            if (size <= 0 || modified <= 0) return read()
            val key = "$modified:$size:$uri"
            // A missing ComicInfo.xml is a successful lookup. An exception must be retried on the next scan.
            val info = if (key in saved) saved[key] else read()
            current[key] = info
            return info
        }

        fun finish() {
            if (current == saved) return
            val bytes = Json.encodeToString(current).encodeToByteArray()
            synchronized(this@ArchiveMetadataCache) {
                if (started != generation) return
                if (current.isEmpty() || bytes.size > MAX_BOOK_BYTES) {
                    file.delete()
                    return
                }
                if (!directory.isDirectory && !directory.mkdirs()) return
                val temp = File(directory, file.name + ".tmp")
                try {
                    temp.writeBytes(bytes)
                    temp.renameTo(file)
                } catch (_: IOException) {
                    // A full cache volume must not prevent opening the original archive.
                } finally {
                    temp.delete()
                }
            }
        }
    }

    private companion object {
        const val MAX_BOOK_BYTES = 4L * 1024 * 1024
    }
}
