package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.ProgressListener
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.newCachelessCallWithProgress
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

class ImageHttpTest {
    private val listener = object : ProgressListener {
        override fun update(bytesRead: Long, contentLength: Long, done: Boolean) = Unit
    }

    private suspend fun request(
        response: String,
        existingSize: Long,
        block: suspend (OkHttpClient, Request) -> Unit,
    ): Map<String, String> = coroutineScope {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = 3000
            val received = async(Dispatchers.IO) {
                server.accept().use { socket ->
                    socket.soTimeout = 3000
                    val reader = socket.getInputStream().bufferedReader()
                    reader.readLine()
                    val headers = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }
                        .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
                    socket.getOutputStream().apply {
                        write(response.encodeToByteArray())
                        flush()
                    }
                    headers
                }
            }

            val host = server.inetAddress.hostAddress.let { if (':' in it) "[$it]" else it }
            val request = Request.Builder().url("http://$host:${server.localPort}/page").apply {
                if (existingSize > 0) header("If-Range", "\"r1\"")
            }.build()
            val client = OkHttpClient.Builder().callTimeout(4, TimeUnit.SECONDS).build()
            block(client, request)
            received.await()
        }
    }

    @Test
    fun `range requests are sent before transparent compression is selected`() = runBlocking<Unit> {
        val headers = request(
            "HTTP/1.1 206 Partial Content\r\nContent-Length: 4\r\nContent-Range: bytes 4-7/8\r\nConnection: close\r\n\r\nlast",
            4,
        ) { client, request ->
            client.newCachelessCallWithProgress(request, listener, 4).awaitSuccess().use {
                it.body.string() shouldBe "last"
            }
        }
        headers["range"] shouldBe "bytes=4-"
        headers["if-range"] shouldBe "\"r1\""
        headers["accept-encoding"] shouldBe null
    }

    @Test
    fun `HTTP rate limit delay is passed to the downloader`() = runBlocking<Unit> {
        request(
            "HTTP/1.1 429 Too Many Requests\r\nRetry-After: 30\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
            0,
        ) { client, request ->
            val error = runCatching { client.newCachelessCallWithProgress(request, listener).awaitSuccess() }
                .exceptionOrNull() as HttpException
            error.code shouldBe 429
            error.retryAfterSeconds shouldBe 30
            imageRetryDelaySeconds(error, 0) shouldBe 30
        }
    }
}
