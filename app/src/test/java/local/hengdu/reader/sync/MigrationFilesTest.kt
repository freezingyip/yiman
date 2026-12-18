package local.hengdu.reader.sync

import android.text.TextUtils
import com.hippo.unifile.UniFile
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.storage.service.StorageManager
import java.io.File
import java.io.IOException

class MigrationFilesTest {
    @TempDir
    lateinit var root: File
    private val parts = setOf(MigrationPart.DOWNLOADS)
    private lateinit var files: MigrationFiles
    private val chapter get() = root.resolve("source/book/chapter")

    @BeforeEach
    fun setup() {
        mockkStatic(TextUtils::class)
        every { TextUtils.isEmpty(any()) } answers { firstArg<CharSequence?>().isNullOrEmpty() }
        val downloads = UniFile.fromFile(root)
        val storage = mockk<StorageManager>()
        every { storage.getDownloadsDirectory() } returns downloads
        every { storage.getLocalSourceDirectory() } returns null
        files = MigrationFiles(storage, mockk())
    }

    @AfterEach
    fun teardown() {
        unmockkStatic(TextUtils::class)
    }

    private suspend fun page(name: String, value: String): MigrationEntry {
        val file = root.resolve("test-input").apply { writeText(value) }
        return MigrationEntry(
            "DOWNLOADS/source/book/chapter/$name.jpg",
            file.length(),
            UniFile.fromFile(file)!!.checksum(),
        )
    }

    private suspend fun MigrationFiles.Destination.write(entry: MigrationEntry, text: String) {
        val target = target(entry, parts)
        target.file!!.openOutputStream().use { it.write(text.encodeToByteArray()) }
        target.finish(entry)
    }

    @Test
    fun interruptedChapterStaysHiddenAndResumes() = runBlocking<Unit> {
        val first = page("1", "one")
        val second = page("2", "two")
        val interrupted = files.Destination()
        interrupted.write(first, "one")
        interrupted.target(second, parts).file!!.openOutputStream().use { it.write('t'.code) }
        chapter.exists() shouldBe false
        val retry = files.Destination()
        retry.target(first, parts).file shouldBe null
        val partial = retry.target(second, parts)
        partial.file!!.length() shouldBe 1L
        partial.file.openOutputStream(true).use { it.write("wo".encodeToByteArray()) }
        partial.finish(second)
        retry.publish()
        chapter.resolve("1.jpg").readText() shouldBe "one"
        chapter.resolve("2.jpg").readText() shouldBe "two"
        files.temporaryFiles().size shouldBe 0
    }

    @Test
    fun cleanupOnlySelectsMigrationData() = runBlocking<Unit> {
        val attempt = files.Destination()
        attempt.write(page("1", "one"), "one")
        attempt.target(page("2", "two"), parts)
        val other = chapter.parentFile!!.resolve("other_tmp").apply { mkdirs() }
        other.resolve("1.jpg").writeText("download")
        other.resolve("other.part").writeText("original")
        chapter.parentFile!!.resolve("done.cbz").writeText("done")
        val pending = files.temporaryFiles()
        pending.map { it.length() }.sorted() shouldBe listOf(0L, 3L)
        pending.forEach { it.delete() shouldBe true }
        other.resolve("1.jpg").readText() shouldBe "download"
        other.resolve("other.part").readText() shouldBe "original"
        chapter.parentFile!!.resolve("done.cbz").readText() shouldBe "done"
    }

    @Test
    fun corruptPageCannotBePublished() {
        assertThrows<IOException> {
            runBlocking { files.Destination().write(page("1", "abc"), "xyz") }
        }
        chapter.exists() shouldBe false
    }

    @Test
    fun stalePagesBlockPublication() {
        assertThrows<UnavailableComic> {
            runBlocking {
                files.Destination().write(page("old", "old"), "old")
                val retry = files.Destination()
                retry.write(page("new", "new"), "new")
                retry.publish()
            }
        }
        chapter.exists() shouldBe false
    }

    @Test
    fun existingPageIsNotOverwritten() = runBlocking<Unit> {
        chapter.mkdirs()
        chapter.resolve("1.jpg").writeText("original")
        val attempt = files.Destination()
        attempt.target(page("1", "other"), parts).conflict shouldBe true
        attempt.publish()
        chapter.resolve("1.jpg").readText() shouldBe "original"
    }
}
