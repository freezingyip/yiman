package eu.kanade.tachiyomi.data.updater

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import eu.kanade.tachiyomi.util.system.connectivityManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

internal fun nextUpdateDelay(failures: Int) = when (failures) {
    0 -> 6.hours
    1 -> 5.minutes
    2 -> 15.minutes
    else -> 1.hours
}

internal fun Context.updateNetwork(wifiOnly: Boolean): Network? {
    val manager = connectivityManager
    val network = manager.activeNetwork ?: return null
    val capabilities = manager.getNetworkCapabilities(network) ?: return null
    return network.takeIf { capabilities.permitsUpdate(wifiOnly) }
}

internal fun NetworkCapabilities.permitsUpdate(wifiOnly: Boolean): Boolean =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        (!wifiOnly || hasTransport(NetworkCapabilities.TRANSPORT_WIFI))

internal suspend fun Context.awaitUpdateNetwork(wifiOnly: Boolean) {
    if (updateNetwork(wifiOnly) != null) return
    val manager = connectivityManager
    callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(Unit)
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        trySend(Unit)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.first { updateNetwork(wifiOnly) != null }
}

internal fun OkHttpClient.forUpdate(context: Context, wifiOnly: Boolean): OkHttpClient {
    if (!wifiOnly) return this
    // Keep redirects and connection retries on the same Wi-Fi network, even if cellular takes over.
    val wifi = context.updateNetwork(wifiOnly = true) ?: throw IOException("Wi-Fi disconnected")
    return newBuilder().socketFactory(wifi.socketFactory).build()
}

private val updateApk = Regex("""yiman-update-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}[.]apk""")

internal fun cleanStaleUpdates(directory: File, now: Long = System.currentTimeMillis()) {
    val cutoff = now - 1.days.inWholeMilliseconds
    directory.listFiles().orEmpty().forEach { file ->
        if (updateApk.matches(file.name) && file.isFile && file.lastModified() in 1..cutoff) {
            file.delete()
        }
    }
}
