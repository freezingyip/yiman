package local.hengdu.reader.sync

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

class LanSyncWireTest {
    private val key = ByteArray(32) { it.toByte() }
    private val firstWire = LanSyncWire(key, "first-device")
    private val secondWire = LanSyncWire(key, "second-device")

    private suspend fun exchange(
        first: ByteArray,
        second: ByteArray,
        firstKnown: LanSync.ReceivedSnapshots,
        secondKnown: LanSync.ReceivedSnapshots,
    ): Pair<LanSyncWire.Received?, LanSyncWire.Received?> = coroutineScope {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = 3000
            val serverResult = async(Dispatchers.IO) {
                server.accept().use { socket ->
                    socket.soTimeout = 3000
                    secondWire.exchange(socket, false, { second }, secondKnown::knownDigest)
                }
            }
            val clientResult = withContext(Dispatchers.IO) {
                Socket(InetAddress.getLoopbackAddress(), server.localPort).use { socket ->
                    socket.soTimeout = 3000
                    firstWire.exchange(socket, true, { first }, firstKnown::knownDigest)
                }
            }
            clientResult to serverResult.await()
        }
    }

    @Test
    fun `unchanged snapshots are not retransmitted and a changed device sends its new state`() = runBlocking<Unit> {
        val first = "first".encodeToByteArray()
        val second = "second".encodeToByteArray()
        val firstKnown = LanSync.ReceivedSnapshots()
        val secondKnown = LanSync.ReceivedSnapshots()
        val (receivedFirst, receivedSecond) = exchange(first, second, firstKnown, secondKnown)
        receivedFirst!!.payload.contentEquals(second) shouldBe true
        receivedSecond!!.payload.contentEquals(first) shouldBe true
        firstKnown.applyOnce(receivedFirst) {}
        secondKnown.applyOnce(receivedSecond) {}

        exchange(first, second, firstKnown, secondKnown) shouldBe (null to null)
        val updated = "first updated".encodeToByteArray()
        val (unchanged, changed) = exchange(updated, second, firstKnown, secondKnown)
        unchanged shouldBe null
        changed!!.payload.contentEquals(updated) shouldBe true
    }

    @Test
    fun `concurrent duplicate receptions are committed only once`() = runBlocking<Unit> {
        val known = LanSync.ReceivedSnapshots()
        val message = LanSyncWire.Received("peer", ByteArray(32) { 1 }, byteArrayOf(1))
        val counter = AtomicInteger()
        List(8) {
            async(Dispatchers.Default) {
                known.applyOnce(message) {
                    delay(10)
                    counter.incrementAndGet()
                }
            }
        }.awaitAll()
        counter.get() shouldBe 1
    }

    @Test
    fun `a failed merge is not acknowledged`() = runBlocking<Unit> {
        val known = LanSync.ReceivedSnapshots()
        val message = LanSyncWire.Received("peer", ByteArray(32) { 2 }, byteArrayOf(2))
        runCatching { known.applyOnce(message) { throw IOException("write interrupted") } }.isFailure shouldBe true
        known.knownDigest("peer") shouldBe null
        val counter = AtomicInteger()
        known.applyOnce(message) { counter.incrementAndGet() }
        counter.get() shouldBe 1
        known.knownDigest("peer")!!.contentEquals(message.digest) shouldBe true
    }
}
