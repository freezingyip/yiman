package local.hengdu.reader.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.data.sync.SyncLibrary
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

internal class ReadingSyncJournal(private val library: SyncLibrary) {
    suspend fun capture(current: SyncSnapshot? = null): SyncSnapshot = update(emptyList(), current)

    suspend fun merge(payloads: List<ByteArray>, current: SyncSnapshot? = null): SyncSnapshot {
        val documents = try {
            payloads.map(::decodeDocument)
        } catch (e: IllegalArgumentException) {
            throw IOException("Invalid Wi-Fi sync snapshot", e)
        }
        return update(documents, current)
    }

    private suspend fun update(incoming: List<SyncDocument>, current: SyncSnapshot?): SyncSnapshot {
        val state = library.transact {
            val saved = loadSyncState()
            val previous =
                saved?.let { json.decodeFromString<SyncState>(it) } ?: SyncState(UUID.randomUUID().toString())
            val local = read()
            if (incoming.isEmpty() && current != null && current.deviceId == previous.deviceId &&
                local == previous.observed
            ) {
                return@transact null
            }
            val records = previous.records.toMutableMap()
            val now = System.currentTimeMillis().coerceAtLeast(1)
            val changes = mutableMapOf<String, String?>()

            for (key in local.keys + previous.observed.keys) {
                val value = local[key]
                if (value == previous.observed[key]) continue
                val current = records[key]
                val eventTime = SyncLibrary.operationTime(key, value, previous.observed[key])
                    ?: if (saved == null) 1L else now
                val timestamp = if (current?.writer == previous.deviceId) {
                    maxOf(eventTime, current.timestamp + 1)
                } else {
                    eventTime
                }
                val record = SyncRecord(value, timestamp, previous.deviceId)
                if (current == null || record > current) {
                    records[key] = record
                } else if (current.value != value) {
                    changes[key] = current.value
                }
            }

            incoming.forEach { document ->
                document.records.forEach { (key, record) ->
                    val current = records[key]
                    if (current == null || record > current) {
                        records[key] = record
                        if (local[key] == record.value) changes.remove(key) else changes[key] = record.value
                    }
                }
            }

            if (changes.isNotEmpty()) apply(changes)
            val next = previous.copy(
                observed = if (changes.isEmpty()) local else read(),
                records = records,
            )
            if (saved == null || previous != next) {
                saveSyncState(json.encodeToString(next))
            } else if (current != null && current.deviceId == previous.deviceId) {
                return@transact null
            }
            next
        } ?: return checkNotNull(current)

        return SyncSnapshot(state.deviceId, encodeDocument(SyncDocument(records = state.records.toSortedMap())))
    }

    private fun encodeDocument(document: SyncDocument): ByteArray {
        val bytes = json.encodeToString(document).encodeToByteArray()
        require(bytes.size <= MAX_DOCUMENT_BYTES)
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(bytes) }
        return output.toByteArray().also { require(it.size <= MAX_SYNC_PAYLOAD_BYTES) }
    }

    private fun decodeDocument(payload: ByteArray): SyncDocument {
        require(payload.size in 1..MAX_SYNC_PAYLOAD_BYTES)
        val contents = GZIPInputStream(payload.inputStream()).use { input ->
            val buffer = ByteArray(8192)
            val output = ByteArrayOutputStream()
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= MAX_DOCUMENT_BYTES)
                output.write(buffer, 0, count)
            }
            output.toString(Charsets.UTF_8.name())
        }
        return json.decodeFromString<SyncDocument>(contents).also { document ->
            require(document.format == 1 && document.records.size <= MAX_RECORDS)
            require(
                document.records.all { (key, record) ->
                    key.length in 1..MAX_KEY_LENGTH &&
                        (record.value?.length ?: 0) <= MAX_VALUE_LENGTH &&
                        record.timestamp in 1..MAX_TIMESTAMP &&
                        deviceIdPattern.matches(record.writer)
                },
            )
        }
    }

    @Serializable
    private data class SyncState(
        val deviceId: String,
        val observed: Map<String, String> = emptyMap(),
        val records: Map<String, SyncRecord> = emptyMap(),
    )

    @Serializable
    private data class SyncDocument(
        val format: Int = 1,
        val records: Map<String, SyncRecord>,
    )

    @Serializable
    private data class SyncRecord(
        val value: String?,
        val timestamp: Long,
        val writer: String,
    ) : Comparable<SyncRecord> {
        override fun compareTo(
            other: SyncRecord,
        ): Int = compareValuesBy(this, other, SyncRecord::timestamp, SyncRecord::writer)
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val deviceIdPattern = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        const val MAX_DOCUMENT_BYTES = 48 * 1024 * 1024
        const val MAX_RECORDS = 250_000
        const val MAX_KEY_LENGTH = 16 * 1024
        const val MAX_VALUE_LENGTH = 64 * 1024
        const val MAX_TIMESTAMP = 32_503_680_000_000L
    }
}

internal data class SyncSnapshot(val deviceId: String, val payload: ByteArray)

internal const val MAX_SYNC_PAYLOAD_BYTES = 8 * 1024 * 1024
