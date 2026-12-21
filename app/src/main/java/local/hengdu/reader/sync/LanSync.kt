package local.hengdu.reader.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.RouteInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.AtomicFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface LanSyncStatus {
    data object Idle : LanSyncStatus
    data object Searching : LanSyncStatus
    data object Unavailable : LanSyncStatus
    data class Synced(val atMillis: Long) : LanSyncStatus
}

class LanSync(context: Context) {
    private val app = context.applicationContext
    private val pairingFile = AtomicFile(File(app.noBackupFilesDir, "reading-sync-wifi-key"))
    private val secret = MutableStateFlow(readPairing())
    private val pairedState = MutableStateFlow(secret.value != null)
    private val syncStatus = MutableStateFlow<LanSyncStatus>(LanSyncStatus.Idle)

    val paired: StateFlow<Boolean> = pairedState.asStateFlow()
    val status: StateFlow<LanSyncStatus> = syncStatus.asStateFlow()

    @Synchronized
    fun pairingCode(): String {
        val key = secret.value ?: ByteArray(KEY_SIZE).also {
            SecureRandom().nextBytes(it)
            savePairing(it)
        }
        return CODE_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(key)
    }

    @Synchronized
    fun pair(code: String): Boolean {
        val text = code.trim()
        if (!text.startsWith(CODE_PREFIX) || text.length != CODE_PREFIX.length + ENCODED_KEY_SIZE) return false
        val key = try {
            Base64.getUrlDecoder().decode(text.removePrefix(CODE_PREFIX))
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (key.size != KEY_SIZE) return false
        if (!key.contentEquals(secret.value)) savePairing(key)
        return true
    }

    @Synchronized
    fun forget() {
        pairingFile.delete()
        secret.value = null
        pairedState.value = false
        syncStatus.value = LanSyncStatus.Idle
    }

    suspend fun run(deviceId: String, currentPayload: () -> ByteArray, onReceive: suspend (ByteArray) -> Unit) {
        try {
            secret.collectLatest { key ->
                if (key == null) {
                    syncStatus.value = LanSyncStatus.Idle
                    return@collectLatest
                }

                val wire = LanSyncWire(key, deviceId)
                // Keep acknowledged snapshots across Wi-Fi reconnects in the same paired session.
                val received = ReceivedSnapshots()
                wifiLinks().collectLatest { link ->
                    if (link == null) {
                        syncStatus.value = LanSyncStatus.Unavailable
                        return@collectLatest
                    }
                    while (currentCoroutineContext().isActive) {
                        syncStatus.value = LanSyncStatus.Searching
                        try {
                            runOnWifi(link, wire, received, currentPayload, onReceive)
                        } catch (_: IOException) {
                            // Wi-Fi may change while awaiting the network callback.
                        } catch (_: SecurityException) {
                        }
                        syncStatus.value = LanSyncStatus.Unavailable
                        delay(EXCHANGE_INTERVAL_MILLIS)
                    }
                }
            }
        } finally {
            syncStatus.value = LanSyncStatus.Idle
        }
    }

    private suspend fun runOnWifi(
        link: WifiLink,
        wire: LanSyncWire,
        received: ReceivedSnapshots,
        currentPayload: () -> ByteArray,
        onReceive: suspend (ByteArray) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val wifiManager = app.getSystemService(WifiManager::class.java) ?: throw IOException("Wi-Fi unavailable")
        val nsd = app.getSystemService(NsdManager::class.java) ?: throw IOException("Wi-Fi discovery unavailable")
        val multicastLock = wifiManager.createMulticastLock("yiman-reading-sync").apply { acquire() }
        try {
            ServerSocket(0).use { server ->
                server.soTimeout = ACCEPT_TIMEOUT_MILLIS
                val discovery = Discovery(nsd, wire)
                try {
                    discovery.start(server.localPort, link.network)
                    suspend fun exchange(socket: Socket, initiated: Boolean, address: InetSocketAddress? = null) {
                        val completed = withTimeoutOrNull(CONNECTION_TIMEOUT_MILLIS) {
                            val message = useSocket(socket) {
                                if (address != null) it.connect(address, CONNECT_TIMEOUT_MILLIS)
                                it.soTimeout = READ_TIMEOUT_MILLIS
                                wire.exchange(it, initiated, currentPayload, received::knownDigest)
                            }
                            if (message != null) received.applyOnce(message, onReceive)
                            true
                        }
                        if (completed == null) throw SocketTimeoutException("Wi-Fi sync connection timed out")
                        syncStatus.value = LanSyncStatus.Synced(System.currentTimeMillis())
                    }

                    coroutineScope {
                        val inbound = launch {
                            while (isActive) {
                                val socket = try {
                                    server.accept()
                                } catch (_: SocketTimeoutException) {
                                    continue
                                }
                                socket.use {
                                    if (!link.includes(it.inetAddress)) return@use
                                    attemptExchange { exchange(it, initiated = false) }
                                }
                            }
                        }
                        val outbound = launch {
                            while (isActive) {
                                discovery.exchangeWithPeers(link) { address ->
                                    val socket = link.network.socketFactory.createSocket()
                                    exchange(socket, initiated = true, address)
                                }
                                delay(EXCHANGE_INTERVAL_MILLIS)
                            }
                        }
                        try {
                            discovery.failure.await()
                        } finally {
                            inbound.cancel()
                            outbound.cancel()
                        }
                    }
                } finally {
                    discovery.close()
                }
            }
        } finally {
            multicastLock.release()
        }
    }

    internal class ReceivedSnapshots {
        private val mutex = Mutex()
        private val digests = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean =
                size > MAX_PEERS
        }

        fun knownDigest(peer: String): ByteArray? = synchronized(digests) { digests[peer] }

        suspend fun applyOnce(message: LanSyncWire.Received, onReceive: suspend (ByteArray) -> Unit) {
            mutex.withLock {
                if (knownDigest(message.peerId)?.let { MessageDigest.isEqual(it, message.digest) } == true) return
                onReceive(message.payload)
                synchronized(digests) { digests[message.peerId] = message.digest }
            }
        }
    }

    internal fun wifiLinks() = callbackFlow {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        if (manager == null) {
            trySend(null)
            close()
            return@callbackFlow
        }
        val links = linkedMapOf<Network, WifiLink>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                val routes = properties.routes.filter { !it.isDefaultRoute && it.gateway?.isAnyLocalAddress != false }
                val address = properties.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>().firstOrNull()
                links[network] = WifiLink(network, routes, address)
                trySend(links.values.firstOrNull())
            }

            override fun onLost(network: Network) {
                links.remove(network)
                trySend(links.values.firstOrNull())
            }
        }
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        trySend(null)
        try {
            manager.registerNetworkCallback(request, callback)
        } catch (_: SecurityException) {
            close()
            return@callbackFlow
        }
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    private fun readPairing(): ByteArray? = try {
        DataInputStream(pairingFile.openRead()).use { input ->
            ByteArray(KEY_SIZE).also(input::readFully).takeIf { input.read() == -1 }
        }
    } catch (_: IOException) {
        null
    }

    private fun savePairing(key: ByteArray) {
        val output = pairingFile.startWrite()
        try {
            output.write(key)
            pairingFile.finishWrite(output)
        } catch (exception: IOException) {
            pairingFile.failWrite(output)
            throw exception
        }
        secret.value = key
        pairedState.value = true
    }

    internal data class WifiLink(val network: Network, val directRoutes: List<RouteInfo>, val address: Inet4Address?) {
        fun includes(address: InetAddress): Boolean =
            !address.isMulticastAddress && !address.isLoopbackAddress && !address.isAnyLocalAddress &&
                directRoutes.any { it.matches(address) }
    }

    @Suppress("DEPRECATION") // The listener API supports Android 8.1.
    private class Discovery(private val manager: NsdManager, private val wire: LanSyncWire) {
        val failure = CompletableDeferred<Unit>()
        private val peers = ConcurrentHashMap<String, NsdServiceInfo>()
        private val addresses = ConcurrentHashMap<String, List<InetSocketAddress>>()

        private val registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(service: NsdServiceInfo) = Unit
            override fun onServiceUnregistered(service: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(service: NsdServiceInfo, error: Int) = Unit
            override fun onRegistrationFailed(service: NsdServiceInfo, error: Int) {
                failure.complete(Unit)
            }
        }

        private val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) {
                failure.complete(Unit)
            }

            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit

            override fun onServiceFound(service: NsdServiceInfo) {
                val name = service.serviceName
                if (!name.startsWith(wire.servicePrefix, ignoreCase = true)) return
                if (name.startsWith(wire.serviceName, ignoreCase = true)) return
                if (peers.size < MAX_PEERS || name in peers.keys) peers[name] = service
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                peers.remove(service.serviceName)
                addresses.remove(service.serviceName)
            }
        }

        fun start(port: Int, network: Network) {
            val service = NsdServiceInfo().apply {
                serviceName = wire.serviceName
                serviceType = SERVICE_TYPE
                setPort(port)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setNetwork(network)
            }
            manager.registerService(service, NsdManager.PROTOCOL_DNS_SD, registration)
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }

        fun close() {
            runCatching { manager.stopServiceDiscovery(listener) }
            runCatching { manager.unregisterService(registration) }
        }

        suspend fun exchangeWithPeers(link: WifiLink, exchange: suspend (InetSocketAddress) -> Unit) {
            for ((name, service) in peers.entries.toList()) {
                val endpoints = addresses[name] ?: resolve(service, link) ?: continue
                var succeeded = false
                for (endpoint in endpoints) {
                    if (attemptExchange { exchange(endpoint) }) {
                        addresses[name] = endpoints
                        succeeded = true
                        break
                    }
                }
                if (!succeeded) addresses.remove(name)
            }
        }

        private suspend fun resolve(service: NsdServiceInfo, link: WifiLink): List<InetSocketAddress>? {
            val resolved = withTimeoutOrNull(RESOLVE_TIMEOUT_MILLIS) {
                suspendCancellableCoroutine<NsdServiceInfo?> { continuation ->
                    val callback = object : NsdManager.ResolveListener {
                        override fun onResolveFailed(service: NsdServiceInfo, error: Int) = continuation.resume(null)
                        override fun onServiceResolved(service: NsdServiceInfo) = continuation.resume(service)
                    }
                    try {
                        manager.resolveService(service, callback)
                    } catch (_: IllegalArgumentException) {
                        continuation.resume(null)
                    }
                }
            } ?: return null
            if (resolved.port !in 1..65535) return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val network = resolved.network
                if (network != null && network != link.network) return null
            }
            val hosts = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                resolved.hostAddresses
            } else {
                listOfNotNull(resolved.host)
            }
            return hosts.filter(link::includes).map { InetSocketAddress(it, resolved.port) }
        }
    }

    companion object {
        private const val CODE_PREFIX = "yiman-sync-v1:"
        private const val SERVICE_TYPE = "_yimansync._tcp."
        private const val KEY_SIZE = 32
        private const val ENCODED_KEY_SIZE = 43
        private const val MAX_PEERS = 16
        private const val EXCHANGE_INTERVAL_MILLIS = 8_000L
        private const val RESOLVE_TIMEOUT_MILLIS = 3_000L
        private const val ACCEPT_TIMEOUT_MILLIS = 750
        private const val CONNECT_TIMEOUT_MILLIS = 2_000
        private const val READ_TIMEOUT_MILLIS = 5_000
        private const val CONNECTION_TIMEOUT_MILLIS = 8_000L

        private suspend fun attemptExchange(exchange: suspend () -> Unit): Boolean = try {
            exchange()
            true
        } catch (_: IOException) {
            false
        } catch (_: GeneralSecurityException) {
            false
        }

        private suspend fun <T> useSocket(socket: Socket, operation: (Socket) -> T): T =
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { runCatching { socket.close() } }
                try {
                    continuation.resume(socket.use(operation))
                } catch (exception: Exception) {
                    continuation.resumeWithException(exception)
                }
            }
    }
}
