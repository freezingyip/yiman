package eu.kanade.tachiyomi.ui.reader.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException

class DownloadStreamTest {
    @Test
    fun `a page within the memory limit streams all its bytes`() {
        val stream = DownloadStream(maxBufferBytes = 8)
        stream.reserve(8)
        val bytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        stream.append(bytes, 0, 3)
        stream.append(bytes, 3, 5)
        stream.finish()

        stream.reader().use {
            it.readBytes().toList() shouldBe bytes.toList()
            it.ended shouldBe true
        }
    }

    @Test
    fun `an oversized content length abandons only streaming`() {
        val stream = DownloadStream(maxBufferBytes = 8)
        stream.reserve(9)
        stream.append(ByteArray(9), 0, 9)
        stream.finish()

        stream.reader().use {
            it.available() shouldBe 0
            assertThrows(IOException::class.java) { it.read() }
        }
    }

    @Test
    fun `an unknown content length stops buffering when the limit is exceeded`() {
        val stream = DownloadStream(maxBufferBytes = 8)
        stream.reserve(-1)
        stream.append(ByteArray(8), 0, 8)
        stream.append(ByteArray(1), 0, 1)
        stream.finish()

        stream.reader().use {
            it.available() shouldBe 0
            assertThrows(IOException::class.java) { it.ended }
        }
    }
}
