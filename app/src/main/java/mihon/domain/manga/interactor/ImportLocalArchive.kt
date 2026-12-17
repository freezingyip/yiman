package mihon.domain.manga.interactor

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mihon.core.archive.archiveReader
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.io.getImagePages
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

@Inject
@SingleIn(AppScope::class)
class ImportLocalArchive(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
    private val localSource: LocalSource,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val updateFromSource: UpdateMangaFromRemote,
    private val updateManga: UpdateManga,
) {
    private val mutex = Mutex()

    suspend operator fun invoke(uri: Uri): Chapter = withContext(Dispatchers.IO) {
        mutex.withLock {
            val name = documentName(uri)
            if (!Archive.isSupported(name)) fail(R.string.archive_import_format)

            val title = DiskUtil.buildValidFilename(name.substringBeforeLast('.'))
            val filename = "$title.${name.substringAfterLast('.').lowercase()}"
            val root = fileSystem.getBaseDirectory() ?: fail(R.string.archive_import_storage)
            val folder = copyArchive(uri, root, title, filename)
            registerChapter(folder, filename)
        }
    }

    private fun documentName(uri: Uri): String {
        val projection = arrayOf(OpenableColumns.DISPLAY_NAME)
        return context.contentResolver.query(uri, projection, null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: fail(R.string.archive_import_format)
    }

    private suspend fun copyArchive(uri: Uri, root: UniFile, title: String, filename: String): String {
        val staging = root.createDirectory(".yiman-import-${UUID.randomUUID()}")
            ?: fail(R.string.archive_import_storage)
        var published = false
        try {
            val archive = staging.createFile(filename) ?: fail(R.string.archive_import_storage)
            if (archive.name != filename && !archive.renameTo(filename)) fail(R.string.archive_import_storage)
            val digest = context.contentResolver.openInputStream(uri)?.use { input ->
                archive.openOutputStream().use { input.digestAndCopy(it) }
            } ?: fail(R.string.archive_import_read)
            validate(archive)
            currentCoroutineContext().ensureActive()

            var candidate = title
            var number = 1
            while (true) {
                val directory = root.findFile(candidate) ?: break
                val existing = directory.findFile(filename)
                if (existing?.isFile == true && existing.length() == archive.length()) {
                    val same = existing.openInputStream().use { it.digestAndCopy().contentEquals(digest) }
                    if (same) return directory.name ?: fail(R.string.archive_import_storage)
                }
                number++
                candidate = "$title ($number)"
            }

            if (!staging.renameTo(candidate)) fail(R.string.archive_import_storage)
            published = true
            return staging.name ?: fail(R.string.archive_import_storage)
        } finally {
            if (!published) staging.delete()
        }
    }

    private suspend fun InputStream.digestAndCopy(output: OutputStream? = null): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        val coroutine = currentCoroutineContext()
        while (true) {
            coroutine.ensureActive()
            val count = read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
            output?.write(buffer, 0, count)
        }
        return digest.digest()
    }

    private fun validate(file: UniFile) {
        val hasPage = try {
            file.archiveReader(context).use { reader ->
                val page = reader.getImagePages().firstOrNull()
                if (page == null) return@use false
                val image = reader.getInputStream(page)?.use { ImageUtil.findImageType(it) }
                if (image == null) fail(R.string.archive_import_read)
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException(context.getString(R.string.archive_import_read), e)
        }
        if (!hasPage) fail(R.string.archive_import_no_images)
    }

    private suspend fun registerChapter(folder: String, filename: String): Chapter {
        val manga = mangaRepository.getMangaByUrlAndSourceId(folder, LocalSource.ID)
            ?: mangaRepository.insertNetworkManga(
                listOf(Manga.create().copy(url = folder, title = folder, source = LocalSource.ID)),
            ).single()
        val url = "$folder/$filename"
        val chapter = chapterRepository.getChapterByUrlAndMangaId(url, manga.id) ?: run {
            updateFromSource(localSource, manga, fetchDetails = true, fetchChapters = true).getOrThrow()
            chapterRepository.getChapterByUrlAndMangaId(url, manga.id) ?: fail(R.string.archive_import_read)
        }
        if (!manga.favorite && !updateManga.awaitUpdateFavorite(manga.id, true)) fail(R.string.archive_import_read)
        return chapter
    }

    private fun fail(message: Int): Nothing = throw IOException(context.getString(message))
}
