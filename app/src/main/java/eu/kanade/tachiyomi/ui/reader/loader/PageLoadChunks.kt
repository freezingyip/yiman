package eu.kanade.tachiyomi.ui.reader.loader

private const val LIMITED_PAGES_AHEAD = 4

/**
 * Prioritizes the current page and its neighbours, then the remaining pages in reading order.
 * Chunks are generated as needed, so abandoning a preload does not walk the rest of the chapter.
 */
internal fun pageLoadChunks(
    pageCount: Int,
    index: Int,
    chunkStartSize: Int,
    chunkEndSize: Int,
    canLoadAhead: Boolean,
): Sequence<List<Int>> {
    require(chunkStartSize > 0)
    if (index !in 0 until pageCount) return emptySequence()

    val end = if (canLoadAhead) {
        pageCount - 1
    } else {
        index + minOf(pageCount - 1 - index, LIMITED_PAGES_AHEAD)
    }
    val orderedPages = sequence {
        yield(index)
        if (index > 0) yield(index - 1)
        yieldAll(index + 1..end)
        if (canLoadAhead && index > 1) yieldAll(index - 2 downTo 0)
    }

    return sequence {
        val pages = orderedPages.iterator()
        var chunkSize = chunkStartSize
        while (pages.hasNext()) {
            val chunk = ArrayList<Int>(chunkSize)
            while (chunk.size < chunkSize && pages.hasNext()) {
                chunk.add(pages.next())
            }
            yield(chunk)
            if (chunkSize < chunkEndSize) chunkSize++
        }
    }
}
