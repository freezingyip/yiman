package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import eu.kanade.tachiyomi.ui.reader.model.ChapterTransition
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.util.system.createReaderThemeContext
import eu.kanade.tachiyomi.widget.ViewPagerAdapter
import tachiyomi.core.common.util.system.logcat

/**
 * Pager adapter used by this [viewer] to where [ViewerChapters] updates are posted.
 */
class PagerViewerAdapter(
    private val viewer: PagerViewer,
    private val pagerItems: PagerItems,
) : ViewPagerAdapter() {

    /**
     * List of currently set items.
     */
    val items: List<Any>
        get() = pagerItems.items

    /**
     * Context that has been wrapped to use the correct theme values based on the
     * current app theme and reader background color
     */
    private var readerThemedContext = viewer.activity.createReaderThemeContext()

    /**
     * Updates this adapter with the given [chapters]. It handles setting a few pages of the
     * next/previous chapter to allow seamless transitions and inverting the pages if the viewer
     * has R2L direction.
     */
    fun setChapters(chapters: ViewerChapters, forceTransition: Boolean) {
        val update = pagerItems.setChapters(chapters, forceTransition, viewer.pager.currentItem)
        notifyDataSetChanged()

        update.position?.let { viewer.pager.setCurrentItem(it, false) }

        // Will skip insert page otherwise
        update.insertPage?.let(viewer::moveToPage)
    }

    /**
     * Returns the amount of items of the adapter.
     */
    override fun getCount(): Int {
        return items.size
    }

    /**
     * Creates a new view for the item at the given [position].
     */
    override fun createView(container: ViewGroup, position: Int): View {
        return when (val item = items[position]) {
            is ReaderPage -> pagerItems.partner(item)?.let { partner ->
                DualPageHolder(readerThemedContext).apply {
                    addPage(PagerPageHolder(context, viewer, item), pagerItems.dimensions(item))
                    addPage(
                        PagerPageHolder(context, viewer, partner),
                        pagerItems.dimensions(partner),
                        viewer is R2LPagerViewer,
                    )
                }
            } ?: PagerPageHolder(readerThemedContext, viewer, item)
            is ChapterTransition -> PagerTransitionHolder(readerThemedContext, viewer, item)
            else -> throw NotImplementedError("Holder for ${item.javaClass} not implemented")
        }
    }

    /**
     * Returns the current position of the given [view] on the adapter.
     */
    override fun getItemPosition(view: Any): Int {
        if (view is PositionableView) {
            val position = items.indexOf(view.item)
            if (position != -1) {
                val page = view.item as? ReaderPage
                val expected = page?.let(pagerItems::partner)
                if (view is DualPageHolder && view.second != expected) return POSITION_NONE
                if (view is PagerPageHolder && expected != null) return POSITION_NONE
                return position
            } else {
                logcat { "Position for ${view.item} not found" }
            }
        }
        return POSITION_NONE
    }

    fun onPageSplit(currentPage: Any?, newPage: InsertPage) {
        if (pagerItems.onPageSplit(currentPage, newPage)) {
            notifyDataSetChanged()
        }
    }

    fun cleanupPageSplit() {
        pagerItems.cleanupPageSplit()
        notifyDataSetChanged()
    }

    fun refresh() {
        readerThemedContext = viewer.activity.createReaderThemeContext()
    }
}

private class DualPageHolder(context: Context) : LinearLayout(context), ViewPagerAdapter.PositionableView {
    private var firstIndex = 0
    override val item: ReaderPage get() = (getChildAt(firstIndex) as PagerPageHolder).page
    val second: ReaderPage get() = (getChildAt(1 - firstIndex) as PagerPageHolder).page

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
    }

    fun addPage(holder: PagerPageHolder, size: Pair<Int, Int>?, prepend: Boolean = false) {
        if (prepend) firstIndex = 1
        addView(holder, if (prepend) 0 else childCount, PageParams(size))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        for (index in 0 until childCount) {
            val params = getChildAt(index).layoutParams as PageParams
            params.width = dualPageWidth(width, height, params.size)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private class PageParams(val size: Pair<Int, Int>?) : LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)
}

internal fun dualPageWidth(width: Int, height: Int, size: Pair<Int, Int>?): Int {
    val available = (width / 2).coerceAtLeast(0)
    if (available == 0 || height <= 0) return 0
    if (size == null || size.first <= 0 || size.second <= 0) return available
    return (height.toLong() * size.first / size.second).coerceIn(1L, available.toLong()).toInt()
}
