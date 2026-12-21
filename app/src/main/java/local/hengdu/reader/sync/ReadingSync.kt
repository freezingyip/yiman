package local.hengdu.reader.sync

import android.content.Context
import androidx.core.content.edit
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mihon.app.di.appGraph
import tachiyomi.data.sync.SyncLibrary
import java.util.concurrent.atomic.AtomicReference

enum class ReadingSyncMode {
    OFF,
    WIFI,
}

@Inject
@SingleIn(AppScope::class)
class ReadingSync(context: Context, private val library: SyncLibrary) {
    val lan = LanSync(context)

    private val prefs = context.getSharedPreferences("reading_sync", Context.MODE_PRIVATE)
    private val journal = ReadingSyncJournal(library)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requested = Channel<Unit>(Channel.CONFLATED)
    private val journalLock = Mutex()
    private val _mode = MutableStateFlow(
        ReadingSyncMode.entries.firstOrNull { it.name == prefs.getString("method", null) } ?: ReadingSyncMode.OFF,
    )
    val mode = _mode.asStateFlow()
    val isEnabled: Boolean
        get() = mode.value == ReadingSyncMode.WIFI

    private var foregroundJob: Job? = null

    init {
        // Old test builds may still have cloud jobs and an encrypted connection saved.
        context.workManager.cancelUniqueWork("reading-sync-periodic")
        context.workManager.cancelUniqueWork("reading-sync-exit")
        context.getSharedPreferences("yiman_reading_sync_cloud", Context.MODE_PRIVATE).edit {
            remove("GOOGLE_DRIVE")
            remove("DROPBOX")
        }
    }

    fun select(method: ReadingSyncMode) {
        if (method == _mode.value) return
        prefs.edit { putString("method", method.name) }
        _mode.value = method
        requestSync()
    }

    fun requestSync() {
        if (isEnabled) requested.trySend(Unit)
    }

    fun onForeground() {
        if (foregroundJob?.isActive == true) return
        foregroundJob = scope.launch {
            combine(mode, lan.paired) { method, paired ->
                method == ReadingSyncMode.WIFI && paired
            }.distinctUntilChanged().collectLatest { active ->
                if (active) library.observeChanges(::requestSync).use { runLan() }
            }
        }
    }

    fun onBackground() {
        foregroundJob?.cancel()
        foregroundJob = null
    }

    private suspend fun runLan() {
        while (mode.value == ReadingSyncMode.WIFI && lan.paired.value) {
            try {
                requested.tryReceive()
                val initial = journalLock.withLock { journal.capture() }
                val shared = AtomicReference(initial)
                coroutineScope {
                    launch {
                        while (isActive) {
                            requested.receive()
                            delay(750)
                            journalLock.withLock {
                                requested.tryReceive()
                                shared.set(journal.capture(shared.get()))
                            }
                        }
                    }
                    lan.run(
                        deviceId = initial.deviceId,
                        currentPayload = { shared.get().payload },
                        onReceive = { payload ->
                            journalLock.withLock { shared.set(journal.merge(listOf(payload), shared.get())) }
                        },
                    )
                }
                return
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                delay(5_000)
            }
        }
    }

    companion object {
        fun get(context: Context): ReadingSync = context.appGraph.readingSync
    }
}
