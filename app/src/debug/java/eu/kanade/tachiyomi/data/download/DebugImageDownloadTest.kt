package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import com.hippo.unifile.UniFile
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

internal object DebugImageDownloadTest {
    suspend fun run(context: Context) {
        val directory = File(context.cacheDir, "download-smoke-" + UUID.randomUUID()).apply { mkdirs() }
        val tmpDir = checkNotNull(UniFile.fromFile(directory))
        val first = png(0xffee6666.toInt())
        val second = png(0xff6666ee.toInt())
        val cutoff = first.size / 2
        val url = "https://example.invalid/page.png"
        try {
            var attempts = 0
            val resumed = downloadImageFile(tmpDir, "001", url) { offset, validator ->
                when (attempts++) {
                    0 -> {
                        check(offset == 0L && validator == null)
                        response(200, interrupted(first, cutoff), "\"v1\"")
                    }
                    1 -> {
                        check(offset == cutoff.toLong() && validator == "\"v1\"")
                        response(
                            206,
                            first.copyOfRange(cutoff, first.size).toResponseBody("image/png".toMediaType()),
                            "\"v1\"",
                            "bytes $cutoff-${first.lastIndex}/${first.size}",
                        )
                    }
                    else -> error("Unexpected attempt")
                }
            }
            check(resumed.openInputStream().use { it.readBytes().contentEquals(first) })
            check(resumed.name == "001.png")

            attempts = 0
            val replaced = downloadImageFile(tmpDir, "002", url) { offset, validator ->
                when (attempts++) {
                    0 -> response(200, interrupted(first, cutoff), "\"v1\"")
                    1 -> {
                        check(offset == cutoff.toLong() && validator == "\"v1\"")
                        response(200, second.toResponseBody("image/png".toMediaType()), "\"v2\"")
                    }
                    else -> error("Unexpected attempt")
                }
            }
            check(replaced.openInputStream().use { it.readBytes().contentEquals(second) })

            attempts = 0
            val wrongRange = downloadImageFile(tmpDir, "003", url) { offset, validator ->
                when (attempts++) {
                    0 -> response(200, interrupted(first, cutoff), "\"v1\"")
                    1 -> {
                        check(offset == cutoff.toLong() && validator == "\"v1\"")
                        response(
                            206,
                            first.toResponseBody("image/png".toMediaType()),
                            "\"v1\"",
                            "bytes 0-${first.lastIndex}/${first.size}",
                        )
                    }
                    2 -> {
                        check(offset == 0L && validator == null)
                        response(200, second.toResponseBody("image/png".toMediaType()), "\"v2\"")
                    }
                    else -> error("Unexpected attempt")
                }
            }
            check(wrongRange.openInputStream().use { it.readBytes().contentEquals(second) })

            attempts = 0
            val noValidator = downloadImageFile(tmpDir, "004", url) { offset, validator ->
                check(offset == 0L && validator == null)
                when (attempts++) {
                    0 -> response(200, interrupted(first, cutoff), null)
                    1 -> response(200, second.toResponseBody("image/png".toMediaType()), null)
                    else -> error("Unexpected attempt")
                }
            }
            check(noValidator.openInputStream().use { it.readBytes().contentEquals(second) })

            val paused = runCatching {
                downloadImageFile(tmpDir, "005", url) { offset, validator ->
                    check(offset == 0L && validator == null)
                    response(200, interrupted(first, cutoff, pause = true), "\"v1\"")
                }
            }.exceptionOrNull()
            check(paused is CancellationException)
            val restarted = downloadImageFile(tmpDir, "005", url) { offset, validator ->
                check(offset == cutoff.toLong() && validator == "\"v1\"")
                response(
                    206,
                    first.copyOfRange(cutoff, first.size).toResponseBody("image/png".toMediaType()),
                    "\"v1\"",
                    "bytes $cutoff-${first.lastIndex}/${first.size}",
                )
            }
            check(restarted.openInputStream().use { it.readBytes().contentEquals(first) })
            check(
                directory.listFiles().orEmpty().map { it.name }.sorted() ==
                    listOf("001.png", "002.png", "003.png", "004.png", "005.png"),
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun png(color: Int): ByteArray {
        val bitmap = createBitmap(160, 240)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun interrupted(
        bytes: ByteArray,
        cutoff: Int,
        pause: Boolean = false,
    ): ResponseBody = object : ResponseBody() {
        private val input = object : Source {
            private var position = 0
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (position >= cutoff) {
                    if (pause) throw CancellationException("Simulated pause")
                    throw IOException("Simulated interrupted network")
                }
                val count = minOf(byteCount, (cutoff - position).toLong()).toInt()
                sink.write(bytes, position, count)
                position += count
                return count.toLong()
            }
            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }.buffer()

        override fun contentType() = "image/png".toMediaType()
        override fun contentLength() = bytes.size.toLong()
        override fun source() = input
    }

    private fun response(code: Int, body: ResponseBody, validator: String?, range: String? = null): Response =
        Response.Builder()
            .request(Request.Builder().url("https://example.invalid/page.png").build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Test")
            .body(body)
            .apply {
                if (validator != null) header("ETag", validator)
                if (range != null) header("Content-Range", range)
            }
            .build()
}
