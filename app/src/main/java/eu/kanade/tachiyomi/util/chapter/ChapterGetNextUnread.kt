package eu.kanade.tachiyomi.util.chapter

import eu.kanade.domain.chapter.model.applyFilters
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.manga.ChapterList
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.model.History
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.isLocal

internal fun Sequence<History>.lastReadChapterId(): Long? = filter { it.readAt != null }
    .maxWithOrNull(compareBy(History::readAt).thenBy(History::id))
    ?.chapterId

internal fun List<Chapter>.getChapterToResume(
    manga: Manga,
    downloadedOnly: Boolean,
    downloadManager: DownloadManager,
    history: List<History>,
    inferLegacyProgress: Boolean,
): Chapter? {
    val available = if (downloadedOnly && !manga.isLocal()) {
        filter { downloadManager.isChapterDownloaded(it.name, it.scanlator, it.url, manga.title, manga.source) }
    } else {
        this
    }
    return available.getChapterToResume(history, manga.sortDescending(), inferLegacyProgress) {
        applyFilters(manga, downloadedOnly, downloadManager)
    }
}

internal fun List<ChapterList.Item>.getChapterToResume(
    manga: Manga,
    downloadedOnly: Boolean,
    history: List<History>,
    inferLegacyProgress: Boolean,
): Chapter? {
    val available = if (downloadedOnly && !manga.isLocal()) filter { it.isDownloaded } else this
    return available.map { it.chapter }.getChapterToResume(history, manga.sortDescending(), inferLegacyProgress) {
        applyFilters(manga, downloadedOnly).map { it.chapter }.toList()
    }
}

internal fun List<Chapter>.getChapterToResume(
    history: List<History>,
    sortDescending: Boolean,
    inferLegacyProgress: Boolean,
    unreadCandidates: () -> List<Chapter> = { this },
): Chapter? {
    val recordedHistory = history.filter { it.readAt != null }
    if (recordedHistory.isNotEmpty()) {
        val chaptersById = associateBy(Chapter::id)
        recordedHistory.asSequence()
            .filter { it.chapterId in chaptersById }
            .lastReadChapterId()
            ?.let { return chaptersById.getValue(it) }
    } else if (inferLegacyProgress) {
        // Some imported snapshots have a page position but no history.
        singleOrNull { it.lastPageRead > 0 && !it.read }?.let { return it }
    }
    val chapters = unreadCandidates()
    return if (sortDescending) chapters.findLast { !it.read } else chapters.find { !it.read }
}
