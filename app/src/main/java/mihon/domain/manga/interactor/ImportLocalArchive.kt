package mihon.domain.manga.interactor

import android.content.Context
import android.content.Intent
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
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.LinkedArchives
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.io.localVolume
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

@Inject
@SingleIn(AppScope::class)
class ImportLocalArchive(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
    private val linkedArchives: LinkedArchives,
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
                linkedArchives.list(folder)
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
            for (volume in volumes) {
                currentCoroutineContext().ensureActive()
                validate(UniFile.fromUri(context, volume.uri) ?: fail(R.string.archive_import_read))
            }
            val target = findTarget(root, title, volumes)
            currentCoroutineContext().ensureActive()
            val destination = linkVolumes(root, target, files, volumes, isFolder)
            registerChapters(destination, volumes)
        }
    }

    private fun volume(uri: Uri, name: String): Volume {
        if (!Archive.isSupported(name)) fail(R.string.archive_import_format)
        return Volume(uri, linkedArchives.filename(name))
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
        val existing = linkedArchives.list(directory).associateBy { it.name.orEmpty() } +
            linkedArchives.entries(directory)
        if (existing.isEmpty()) return false
        var matched = false
        for (volume in volumes) {
            val file = existing[volume.filename] ?: continue
            if (file.exists() && !matches(file, volume.uri)) return false
            matched = true
        }
        if (matched || requireMatch) return matched
        val series = volumes.first().numbering?.series?.takeIf { it.isNotBlank() } ?: return false
        return existing.keys.all { localVolume(it.substringBeforeLast('.'))?.series == series }
    }

    private suspend fun matches(file: UniFile, uri: Uri): Boolean {
        if (file.uri == uri) return true
        val digest = context.contentResolver.openInputStream(uri)?.use { it.digest() }
            ?: fail(R.string.archive_import_read)
        return file.openInputStream().use { it.digest().contentEquals(digest) }
    }

    private fun linkVolumes(
        root: UniFile,
        target: String,
        files: List<Uri>,
        volumes: List<Volume>,
        isFolder: Boolean,
    ): String {
        val resolver = context.contentResolver
        val granted = resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(mutableSetOf()) { it.uri }
        val acquired = mutableListOf<Uri>()
        var saved = false
        try {
            // One tree permission covers all volumes, including files added later.
            for (uri in files.distinct()) {
                if (uri in granted) continue
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                acquired.add(uri)
            }
            val directory = root.findFile(target) ?: root.createDirectory(target)
                ?: fail(R.string.archive_import_storage)
            linkedArchives.link(
                directory,
                volumes.associate { it.filename to it.uri },
                if (isFolder) files.single() else null,
            )
            saved = true
            return directory.name ?: fail(R.string.archive_import_storage)
        } catch (e: SecurityException) {
            throw IOException(context.getString(R.string.archive_import_permission), e)
        } finally {
            if (!saved) {
                acquired.forEach { uri ->
                    runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                }
            }
        }
    }

    private suspend fun InputStream.digest(): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        val coroutine = currentCoroutineContext()
        while (true) {
            coroutine.ensureActive()
            val count = read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        return digest.digest()
    }

    private fun validate(file: UniFile) {
        val hasPage = try {
            linkedArchives.hasReadablePage(file)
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
