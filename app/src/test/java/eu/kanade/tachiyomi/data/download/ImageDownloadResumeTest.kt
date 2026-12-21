package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.network.HttpException
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.core.common.util.system.ImageUtil
import java.io.IOException
import java.util.concurrent.CancellationException

class ImageDownloadResumeTest {
    @Test
    fun `only resume the same image with a strong HTTP validator`() {
        val url = "https://example.invalid/page.png"
        val partial = PartialImage.forResponse(url, "\"revision1\"")!!
        PartialImage.decode(url, partial.encode()) shouldBe partial
        PartialImage.decode("$url?different", partial.encode()) shouldBe null
        PartialImage.forResponse(url, "W/\"revision1\"") shouldBe null
        PartialImage.forResponse(url, null) shouldBe null
        PartialImage.forResponse(url, "\"bad\nheader\"") shouldBe null
    }

    @Test
    fun `a normal response replaces an interrupted download`() {
        imageDownloadRange(200, null, 1024, 512) shouldBe ImageDownloadRange(false, 1024, true)
        imageDownloadRange(200, null, -1, 512) shouldBe ImageDownloadRange(false, null, true)
    }

    @Test
    fun `partial content must match the existing bytes and known total`() {
        imageDownloadRange(206, "bytes 512-1023/1024", 512, 512) shouldBe
            ImageDownloadRange(true, 1024, true)
        imageDownloadRange(206, "bytes 512-767/1024", 256, 512) shouldBe
            ImageDownloadRange(true, 768, false)
        imageDownloadRange(206, "bytes 0-511/1024", 512, 0) shouldBe
            ImageDownloadRange(false, 512, false)
    }

    @Test
    fun `reject malformed or incompatible partial responses`() {
        for (range in listOf(
            null,
            "bytes 0-511/1024",
            "bytes 512-1024/1024",
            "bytes 512-1023/*",
            "bytes 512-511/1024",
        )) {
            assertThrows(InvalidImageRange::class.java) { imageDownloadRange(206, range, -1, 512) }
        }
        assertThrows(InvalidImageRange::class.java) {
            imageDownloadRange(206, "bytes 512-1023/1024", 500, 512)
        }
        assertThrows(InvalidImageRange::class.java) {
            imageDownloadRange(206, "bytes 512-1023/1024", 512, 512, "gzip")
        }
    }

    @Test
    fun `only retry recoverable errors and honour rate limit delays`() {
        imageRetryDelaySeconds(IOException(), 0) shouldBe 2
        imageRetryDelaySeconds(IOException(), 2) shouldBe 8
        imageRetryDelaySeconds(IOException(), 3) shouldBe null
        imageRetryDelaySeconds(HttpException(416), 0) shouldBe 2
        imageRetryDelaySeconds(HttpException(503), 0) shouldBe 2
        imageRetryDelaySeconds(HttpException(429, 25), 0) shouldBe 25
        imageRetryDelaySeconds(HttpException(429, 120), 0) shouldBe null
        imageRetryDelaySeconds(HttpException(403), 0) shouldBe null
        imageRetryDelaySeconds(HttpException(404), 0) shouldBe null
        imageRetryDelaySeconds(CancellationException(), 0) shouldBe null
    }

    @Test
    fun `download index excludes incomplete files and additional split halves`() {
        downloadedPagePrefix("001.jpg") shouldBe "001"
        downloadedPagePrefix("0001__001.jpg") shouldBe "0001"
        downloadedPagePrefix("001__002.jpg") shouldBe null
        downloadedPagePrefix("001.tmp") shouldBe null
        downloadedPagePrefix("001.resume.tmp") shouldBe null
        downloadedPagePrefix("ComicInfo.xml") shouldBe null
    }

    @Test
    fun `recognizes common image headers without treating a website as an image`() {
        val jpeg = ByteArray(12).apply {
            this[0] = 0xff.toByte()
            this[1] = 0xd8.toByte()
            this[2] = 0xff.toByte()
        }
        imageTypeFromHeader(jpeg) shouldBe ImageUtil.ImageType.JPEG
        imageTypeFromHeader("RIFF0000WEBP".encodeToByteArray()) shouldBe ImageUtil.ImageType.WEBP
        imageTypeFromHeader("GIF89a000000".encodeToByteArray()) shouldBe ImageUtil.ImageType.GIF
        imageTypeFromHeader("<html>Denied".encodeToByteArray()) shouldBe null
    }
}
