package local.hengdu.reader.sync

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.GeneralSecurityException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class DeviceMigrationTest {
    @Test
    fun `accept comic paths only in the requested storage root`() {
        val local = setOf(MigrationPart.LOCAL)
        comicPath("LOCAL/漫畫/第 2 卷.7z", local).last() shouldBe "第 2 卷.7z"
        for (path in listOf(
            "LOCAL/../file.zip",
            "LOCAL/title/../file.zip",
            "LOCAL/title/other\\file.zip",
            "LOCAL/title/.file.zip",
            "LOCAL/title/other.apk",
            "DOWNLOADS/title/file.cbz",
            "LIBRARY/title/file.zip",
            "LOCAL//file.cbz",
        )) {
            assertThrows<IllegalArgumentException> { comicPath(path, local) }
        }
    }

    @Test
    fun `migration transfers several encrypted blocks and replies on the same socket`() {
        val key = ByteArray(32) { it.toByte() }
        val block = ByteArray(LanSyncWire.MAX_BLOCK) { it.toByte() }
        paired({ socket ->
            val sender = LanSyncWire(key, "a").transfer(socket, false)
            sender.send(block)
            sender.send(byteArrayOf(7))
            sender.receive().single().toInt() shouldBe 3
        }) { socket ->
            val receiver = LanSyncWire(key, "b").transfer(socket, true)
            receiver.receive().contentEquals(block) shouldBe true
            receiver.receive().single().toInt() shouldBe 7
            receiver.send(byteArrayOf(3))
        }
    }

    @Test
    fun `a different pairing key cannot receive data`() {
        paired({ socket ->
            assertThrows<java.io.IOException> { LanSyncWire(ByteArray(32), "a").transfer(socket, false) }
        }) { socket ->
            assertThrows<GeneralSecurityException> { LanSyncWire(ByteArray(32) { 1 }, "b").transfer(socket, true) }
        }
    }

    @Test
    fun `ordinary reading sync still exchanges snapshots`() {
        fun sync(socket: Socket, client: Boolean) {
            val wire = LanSyncWire(ByteArray(32), client.toString())
            val result = wire.exchange(socket, client, { client.toString().encodeToByteArray() }, { null })
            result?.payload?.decodeToString() shouldBe (!client).toString()
        }
        paired({ sync(it, false) }) { sync(it, true) }
    }

    private fun paired(server: (Socket) -> Unit, client: (Socket) -> Unit) {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 5000
            val task = CompletableFuture.runAsync {
                listener.accept().use {
                    it.soTimeout = 5000
                    server(it)
                }
            }
            Socket(listener.inetAddress, listener.localPort).use {
                it.soTimeout = 5000
                client(it)
            }
            task.get(6, TimeUnit.SECONDS)
        }
    }
}
