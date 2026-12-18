package eu.kanade.tachiyomi.data.updater

import android.net.NetworkCapabilities
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.UUID
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class UpdatePolicyTest {
    @Test
    fun wifiOnlyExcludesCellularAndLocalNetworks() {
        val capabilities = mockk<NetworkCapabilities>()
        every { capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) } returns true
        every { capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } returns false
        capabilities.permitsUpdate(wifiOnly = true) shouldBe false
        capabilities.permitsUpdate(wifiOnly = false) shouldBe true
        every { capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } returns true
        capabilities.permitsUpdate(wifiOnly = true) shouldBe true
        every { capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) } returns false
        capabilities.permitsUpdate(wifiOnly = true) shouldBe false
        capabilities.permitsUpdate(wifiOnly = false) shouldBe false
    }

    @Test
    fun retriesSlowDownAndResetAfterSuccess() {
        nextUpdateDelay(1) shouldBe 5.minutes
        nextUpdateDelay(2) shouldBe 15.minutes
        nextUpdateDelay(3) shouldBe 1.hours
        nextUpdateDelay(100) shouldBe 1.hours
        nextUpdateDelay(0) shouldBe 6.hours
    }

    @Test
    fun onlyStaleUpdaterApksAreRemoved(@TempDir cache: File) {
        val now = System.currentTimeMillis()
        fun create(name: String, age: Long): File = cache.resolve(name).apply {
            writeText("test")
            check(setLastModified(now - age))
        }
        val stale = create("yiman-update-${UUID.randomUUID()}.apk", 2.days.inWholeMilliseconds)
        val recent = create("yiman-update-${UUID.randomUUID()}.apk", 1.hours.inWholeMilliseconds)
        val other = create("yiman-update-personal.apk", 2.days.inWholeMilliseconds)
        val backup = create("yiman-update-${UUID.randomUUID()}.tachibk", 2.days.inWholeMilliseconds)
        val folder = cache.resolve("yiman-update-${UUID.randomUUID()}.apk").apply { mkdir() }
        cleanStaleUpdates(cache, now)
        stale.exists() shouldBe false
        recent.exists() shouldBe true
        other.exists() shouldBe true
        backup.exists() shouldBe true
        folder.exists() shouldBe true
    }
}
