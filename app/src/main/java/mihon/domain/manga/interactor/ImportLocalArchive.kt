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
import eu.kanade.tachiyomi.util.chapter.lastReadChapterId
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mihon.core.archive.archiveReader
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.io.getImagePages
import tachiyomi.source.local.io.localVolume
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
    private val historyRepository: HistoryRepository,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val updateFromSource: UpdateMangaFromRemote,
    private val updateManga: UpdateManga,
) {
    private val mutex = Mutex()

    private data class Volume(val uri: Uri, val filename: String) {
        val stem = filename.substringBeforeLast('.')
        val numbering = localVolume(stem)
    }

    suspend operator fun invoke(files: List<Uri>, isFolder: Boolean): Chapter = withContext(Dispatchers.IO) {
        mutex.withLock {
            val folder = if (isFolder) {
                UniFile.fromUri(context, files.single()) ?: fail(R.string.archive_import_storage)
            } else {
                null
            }
            val volumes = if (folder != null) {
                folder.listFiles().orEmpty()
                    .filter { it.isFile && !it.name.orEmpty().startsWith('.') && Archive.isSupported(it) }
                    .map { volume(it.uri, it.name.orEmpty()) }
            } else {
                files.distinct().map { volume(it, documentName(it)) }
            }.let { selected ->
                if (selected.all { it.numbering != null }) {
                    selected.sortedBy { it.numbering?.number }
                } else {
                    selected.sortedWith { a, b -> a.stem.compareToCaseInsensitiveNaturalOrder(b.stem) }
                }
            }
            if (volumes.isEmpty()) fail(R.string.archive_import_format)
            if (volumes.distinctBy { it.filename.lowercase() }.size != volumes.size) {
                fail(R.string.archive_import_duplicate)
            }

            val first = volumes.first()
            val series = first.numbering?.series?.takeIf { it.isNotBlank() }
            val title = DiskUtil.buildValidFilename(series ?: folder?.name ?: first.stem)
            val root = fileSystem.getBaseDirectory() ?: fail(R.string.archive_import_storage)
            val target = findTarget(root, title, volumes)
            val destination = copyVolumes(root, target, volumes)
            registerChapters(destination, volumes)
        }
    }

    private fun volume(uri: Uri, name: String): Volume {
        if (!Archive.isSupported(name)) fail(R.string.archive_import_format)
        val stem = DiskUtil.buildValidFilename(name.substringBeforeLast('.'), maxBytes = 225)
        return Volume(uri, "$stem.${name.substringAfterLast('.').lowercase()}")
    }

    private fun documentName(uri: Uri): String {
        val projection = arrayOf(OpenableColumns.DISPLAY_NAME)
        return context.contentResolver.query(uri, projection, null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: fail(R.string.archive_import_format)
    }

    private suspend fun findTarget(root: UniFile, title: String, volumes: List<Volume>): String {
        val named = root.findFile(title)
        if (named != null && accepts(named, volumes)) return title

        // Folder imports use the folder name, while older books and file selections can use a volume name.
        val books = mangaRepository.getFavoritesBySourceId(LocalSource.ID).first()
        val filenames = volumes.mapTo(mutableSetOf()) { it.filename }
        for (batch in books.chunked(500)) {
            val chapters = chapterRepository.getChaptersByMangaIds(batch.map { it.id })
            for (book in batch) {
                if (book.url == title) continue
                val stored = chapters[book.id].orEmpty()
                if (stored.none { it.url.substringAfter('/') in filenames }) continue
                val previous = root.findFile(book.url) ?: continue
                if (accepts(previous, volumes, requireMatch = true)) return book.url
            }
        }

        if (named == null) return title
        var number = 2
        while (true) {
            val candidate = "$title ($number)"
            val directory = root.findFile(candidate) ?: return candidate
            if (accepts(directory, volumes, requireMatch = true)) return candidate
            number++
        }
    }

    private suspend fun accepts(directory: UniFile, volumes: List<Volume>, requireMatch: Boolean = false): Boolean {
        val existing = directory.listFiles().orEmpty()
            .filter { it.isFile && Archive.isSupported(it) }
            .associateBy { it.name.orEmpty().lowercase() }
        if (existing.isEmpty()) return false
        var matched = false
        for (volume in volumes) {
            val file = existing[volume.filename.lowercase()] ?: continue
            if (file.name != volume.filename || !matches(file, volume.uri)) return false
            matched = true
        }
        if (matched || requireMatch) return matched
        val series = volumes.first().numbering?.series?.takeIf { it.isNotBlank() } ?: return false
        return existing.values.all { localVolume(it.name.orEmpty().substringBeforeLast('.'))?.series == series }
    }

    private suspend fun matches(file: UniFile, uri: Uri): Boolean {
        if (file.uri == uri) return true
        val digest = context.contentResolver.openInputStream(uri)?.use { it.digestAndCopy() }
            ?: fail(R.string.archive_import_read)
        return file.openInputStream().use { it.digestAndCopy().contentEquals(digest) }
    }

    private suspend fun copyVolumes(root: UniFile, target: String, volumes: List<Volume>): String {
        val existing = root.findFile(target)
        val directory = existing ?: root.createDirectory(".yiman-import-${UUID.randomUUID()}")
            ?: fail(R.string.archive_import_storage)
        val present = existing?.listFiles().orEmpty().mapTo(mutableSetOf()) { it.name }
        val pending = mutableListOf<Pair<UniFile, String>>()
        var published = false
        try {
            for (volume in volumes) {
                currentCoroutineContext().ensureActive()
                if (volume.filename in present) continue
                val file = directory.createFile(".yiman-${UUID.randomUUID()}.tmp")
                    ?: fail(R.string.archive_import_storage)
                pending.add(file to volume.filename)
                context.contentResolver.openInputStream(volume.uri)?.use { input ->
                    file.openOutputStream().use { input.digestAndCopy(it) }
                } ?: fail(R.string.archive_import_read)
                validate(file)
            }
            currentCoroutineContext().ensureActive()
            for ((file, name) in pending) {
                if (directory.findFile(name) != null || !file.renameTo(name) || file.name != name) {
                    fail(R.string.archive_import_storage)
                }
            }
            if (existing == null && !directory.renameTo(target)) fail(R.string.archive_import_storage)
            published = true
            return directory.name ?: fail(R.string.archive_import_storage)
        } finally {
            if (!published) {
                if (existing == null) directory.delete() else pending.forEach { it.first.delete() }
            }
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

    private suspend fun registerChapters(folder: String, volumes: List<Volume>): Chapter {
        val manga = mangaRepository.getMangaByUrlAndSourceId(folder, LocalSource.ID)
            ?: mangaRepository.insertNetworkManga(
                listOf(Manga.create().copy(url = folder, title = folder, source = LocalSource.ID)),
            ).single()
        updateFromSource(localSource, manga, fetchDetails = true, fetchChapters = true).getOrThrow()
        val byUrl = chapterRepository.getChapterByMangaId(manga.id).associateBy { it.url }
        val chapters = volumes.map { byUrl["$folder/${it.filename}"] ?: fail(R.string.archive_import_read) }
        if (!manga.favorite && !updateManga.awaitUpdateFavorite(manga.id, true)) fail(R.string.archive_import_read)
        val last = historyRepository.getHistoryByMangaId(manga.id).asSequence().lastReadChapterId()
        return chapters.find { it.id == last } ?: chapters.first()
    }

    private fun fail(message: Int): Nothing = throw IOException(context.getString(message))
}
