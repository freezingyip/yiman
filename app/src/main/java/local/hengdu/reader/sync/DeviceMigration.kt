package local.hengdu.reader.sync

import android.content.Context
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

internal sealed interface MoveState {
    data object Preparing : MoveState
    data object Scanning : MoveState
    data class Cleanup(val count: Int, val bytes: Long) : MoveState
    data class Cleaned(val failures: Int) : MoveState
    data class Ready(val code: String, val offer: MigrationOffer) : MoveState
    data class Confirm(val offer: MigrationOffer, val available: Long) : MoveState
    data class Progress(val index: Int, val bytes: Long, val offer: MigrationOffer) : MoveState
    data object Restoring : MoveState
    data class Done(val conflicts: Int, val errors: Int, val paths: List<String> = emptyList()) : MoveState
}

internal class NotEnoughSpace(val path: String) : Exception()

internal class NoWifi : Exception()
internal class EmptyTransfer : Exception()

@Inject
class DeviceMigration(
    private val context: Context,
    private val files: MigrationFiles,
    private val creator: BackupCreator.Factory,
    private val restorer: BackupRestorer.Factory,
    private val notifier: BackupNotifier,
    private val downloads: DownloadCache,
) {
    internal suspend fun temporaryFiles() = withContext(Dispatchers.IO) { files.temporaryFiles() }

    private fun spaceProbe(root: UniFile?): () -> Long {
        if (root == null) return { DiskUtil.getAvailableStorageSpace(context.cacheDir) }
        val uri = root.uri
        if (uri.authority == "com.android.externalstorage.documents" && DocumentsContract.isTreeUri(uri)) {
            val volume = DocumentsContract.getTreeDocumentId(uri).substringBefore(':')
            val locations = context.getExternalFilesDirs(null)
            val dir = if (volume == "primary") {
                locations.firstOrNull()
            } else {
                locations.filterNotNull().firstOrNull { it.path.startsWith("/storage/$volume/", ignoreCase = true) }
            }
            if (dir != null) return { DiskUtil.getAvailableStorageSpace(dir) }
        }
        return { DiskUtil.getAvailableStorageSpace(root) }
    }

    private suspend fun wifi() = withTimeoutOrNull(5000) {
        ReadingSync.get(context).lan.wifiLinks().firstOrNull { it?.address != null }
    } ?: throw NoWifi()

    internal suspend fun send(parts: Set<MigrationPart>, update: (MoveState) -> Unit) = withContext(Dispatchers.IO) {
        val link = wifi()
        val address = checkNotNull(link.address)
        val library = MigrationPart.LIBRARY in parts
        val settings = MigrationPart.SETTINGS in parts
        val backup = File.createTempFile("send-", ".tachibk", context.cacheDir)
        try {
            val sources = files.collect(parts).toMutableList()
            if (library || settings) {
                val options = BackupOptions(
                    libraryEntries = library,
                    categories = library,
                    readEntries = library,
                    appSettings = settings,
                    extensionStores = false,
                    sourceSettings = false,
                )
                creator.create(false).backup(backup.toUri(), options)
                sources.add(MigrationSource(BACKUP, checkNotNull(UniFile.fromFile(backup))))
            }
            if (sources.isEmpty()) throw EmptyTransfer()
            val offer = MigrationOffer(parts, sources.size, sources.sumOf { it.size })
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val token = Base64.getUrlEncoder().withoutPadding().encodeToString(key)
            ServerSocket(0, 1, address).during {
                soTimeout = 300_000
                update(MoveState.Ready("yiman-move-v1:${address.hostAddress}:$localPort:$token", offer))
                val client = accept()
                close()
                client.during {
                    require(link.includes(inetAddress))
                    soTimeout = 10_000
                    val wire = LanSyncWire(key, "sender").transfer(this, receiver = false)
                    soTimeout = 300_000
                    wire.writeValue(offer)
                    check(wire.readValue<Boolean>())
                    var done = 0L
                    val buffer = ByteArray(LanSyncWire.MAX_BLOCK)
                    sources.forEachIndexed { index, source ->
                        update(MoveState.Progress(index + 1, done, offer))
                        val entry = MigrationEntry(source.path, source.size, source.file.checksum())
                        wire.writeValue(entry)
                        val offset = wire.readValue<Long>()
                        require(offset in 0..source.size)
                        done += offset
                        if (offset < source.size) {
                            source.file.openInputStream().use { input ->
                                input.advance(offset)
                                var left = source.size - offset
                                while (left > 0) {
                                    currentCoroutineContext().ensureActive()
                                    val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                                    if (n <= 0) throw EOFException()
                                    wire.send(if (n == buffer.size) buffer else buffer.copyOf(n))
                                    left -= n
                                    done += n
                                    update(MoveState.Progress(index + 1, done, offer))
                                }
                            }
                        }
                    }
                    update(MoveState.Restoring)
                    val result = wire.readValue<List<Int>>()
                    update(MoveState.Done(result[0], result[1]))
                }
            }
        } finally {
            backup.delete()
        }
    }

    internal suspend fun receive(
        code: String,
        confirm: suspend (MoveState.Confirm) -> Unit,
        update: (MoveState) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val match = requireNotNull(CODE.matchEntire(code))
        val (ip, port, token) = match.destructured
        val address = InetAddress.getByAddress(
            ip.split('.').map {
                it.toInt().also { n -> require(n in 0..255) }.toByte()
            }.toByteArray(),
        )
        val link = wifi()
        require(address != link.address && link.includes(address))
        val key = Base64.getUrlDecoder().decode(token)
        link.network.socketFactory.createSocket().during {
            connect(InetSocketAddress(address, port.toInt()), 10_000)
            soTimeout = 300_000
            val wire = LanSyncWire(key, "receiver").transfer(this, receiver = true)
            val offer = wire.readValue<MigrationOffer>()
            val availableSpace = spaceProbe(files.mediaRoot(offer.parts))
            withTimeout(280_000) { confirm(MoveState.Confirm(offer, availableSpace())) }
            wire.writeValue(true)
            val destination = files.Destination()
            val backup = File(context.cacheDir, "receive-${UUID.randomUUID()}.tachibk")
            val conflictPaths = mutableListOf<String>()
            var conflicts = 0
            var errors = 0
            var done = 0L
            try {
                repeat(offer.count) { index ->
                    val entry = wire.readValue<MigrationEntry>()
                    require(entry.size <= offer.bytes - done)
                    val target = if (offer.backupNeeded && index == offer.count - 1) {
                        require(entry.path == BACKUP && backup.createNewFile())
                        MigrationFiles.Target(checkNotNull(UniFile.fromFile(backup)))
                    } else {
                        destination.target(entry, offer.parts)
                    }
                    if (target.conflict) {
                        conflicts++
                        if (conflictPaths.size < 10) conflictPaths.add(entry.path)
                    }
                    val file = target.file
                    val offset = file?.length() ?: entry.size
                    require(offset in 0..entry.size)
                    if (offset < entry.size) {
                        val free = if (entry.path == BACKUP) {
                            DiskUtil.getAvailableStorageSpace(context.cacheDir)
                        } else {
                            availableSpace()
                        }
                        if (free >= 0 && free < entry.size - offset) throw NotEnoughSpace(entry.path)
                    }
                    wire.writeValue(offset)
                    done += offset
                    update(MoveState.Progress(index + 1, done, offer))
                    if (file != null) {
                        var left = entry.size - offset
                        if (left > 0) {
                            file.openOutputStream(offset > 0).use { output ->
                                while (left > 0) {
                                    currentCoroutineContext().ensureActive()
                                    val block = wire.receive()
                                    require(block.isNotEmpty() && block.size <= left)
                                    output.write(block)
                                    left -= block.size
                                    done += block.size
                                    update(MoveState.Progress(index + 1, done, offer))
                                }
                            }
                        }
                        target.finish(entry)
                    }
                }
                check(done == offer.bytes)
                update(MoveState.Restoring)
                destination.publish()
                if (offer.backupNeeded) {
                    val library = MigrationPart.LIBRARY in offer.parts
                    val options = RestoreOptions(
                        libraryEntries = library,
                        categories = library,
                        appSettings = MigrationPart.SETTINGS in offer.parts,
                        extensionStores = false,
                        sourceSettings = false,
                    )
                    val restore = restorer.create(notifier, false)
                    restore.restore(backup.toUri(), options)
                    errors = restore.errorCount
                }
                wire.writeValue(listOf(conflicts, errors))
                update(MoveState.Done(conflicts, errors, conflictPaths))
            } finally {
                backup.delete()
                if (MigrationPart.DOWNLOADS in offer.parts) downloads.invalidateCache()
            }
        }
    }

    companion object {
        private val CODE = Regex("""yiman-move-v1:([0-9]{1,3}(?:\.[0-9]{1,3}){3}):([0-9]{1,5}):([a-zA-Z0-9_-]{43})""")
    }
}

private inline fun <reified T> LanSyncWire.Transfer.writeValue(value: T) =
    send(Json.encodeToString(value).encodeToByteArray())

private inline fun <reified T> LanSyncWire.Transfer.readValue(): T = Json.decodeFromString(receive().decodeToString())

private fun InputStream.advance(offset: Long) {
    var left = offset
    while (left > 0) {
        val skipped = skip(left)
        if (skipped > 0) {
            left -= skipped
        } else if (read() == -1) {
            throw EOFException()
        } else {
            left--
        }
    }
}

// Close a blocked accept/read immediately when the screen's transfer job is cancelled.
private suspend fun <T : Closeable> T.during(block: suspend T.() -> Unit) = use {
    coroutineScope {
        val closer = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                this@during.close()
            }
        }
        try {
            block()
        } finally {
            closer.cancel()
        }
    }
}
