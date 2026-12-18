package local.hengdu.reader

import android.content.Context
import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.metadata.comicinfo.getComicInfo
import tachiyomi.source.local.io.ArchiveMetadataCache
import java.io.File
import java.io.IOException

class ArchiveMetadataCacheTest {
    @TempDir
    lateinit var root: File

    private fun cache(): ArchiveMetadataCache {
        val context = mockk<Context>()
        every { context.cacheDir } returns root
        return ArchiveMetadataCache(context)
    }

    @Test
    fun unchangedArchivesKeepMetadataAndMissingXmlAcrossRestarts() {
        val info = SManga.create().apply { title = "Book" }.getComicInfo()
        val scan = cache().scan("folder")
        scan.lookup("1.zip", 30, 10) { info }
        scan.lookup("2.rar", 40, 10) { null }
        scan.finish()
        val again = cache().scan("folder")
        again.lookup("1.zip", 30, 10) { error("unexpected read") } shouldBe info
        again.lookup("2.rar", 40, 10) { error("unexpected read") } shouldBe null
    }

    @Test
    fun changedOrUnreliableFilesAreReopened() {
        val cache = cache()
        val scan = cache.scan("folder")
        scan.lookup("1.7z", 30, 10) { null }
        scan.lookup("2.zip", 30, 0) { null }
        scan.finish()
        var reads = 0
        val again = cache.scan("folder")
        again.lookup("1.7z", 31, 10) {
            reads++
            null
        }
        again.lookup("1.7z", 30, 11) {
            reads++
            null
        }
        again.lookup("2.zip", 30, 0) {
            reads++
            null
        }
        again.lookup("3.zip", 30, 10) {
            reads++
            null
        }
        reads shouldBe 4
    }

    @Test
    fun clearKeepsOriginalsAndInvalidatesInFlightScans() {
        val original = root.resolve("original.zip").apply { writeText("original") }
        val cache = cache()
        val scan = cache.scan("folder")
        scan.lookup("1.zip", 20, 10) { null }
        scan.finish()
        val other = cache.scan("other")
        other.lookup("2.zip", 20, 10) { null }
        cache.clear() shouldBe 1
        other.finish()
        cache.size() shouldBe 0L
        original.readText() shouldBe "original"
    }

    @Test
    fun failedReadsAreRetried() {
        val cache = cache()
        val scan = cache.scan("folder")
        assertThrows<IOException> { scan.lookup("1.rar", 50, 10) { throw IOException() } }
        scan.finish()
        assertThrows<IOException> { cache.scan("folder").lookup("1.rar", 50, 10) { throw IOException() } }
    }
}
