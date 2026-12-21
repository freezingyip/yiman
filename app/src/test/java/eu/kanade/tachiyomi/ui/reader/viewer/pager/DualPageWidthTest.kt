package eu.kanade.tachiyomi.ui.reader.viewer.pager

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DualPageWidthTest {
    @Test
    fun `uses the smaller of the height fitted width and half the viewport`() {
        assertEquals(600, dualPageWidth(2400, 900, 800 to 1200))
        assertEquals(350, dualPageWidth(701, 900, 800 to 1200))
    }

    @Test
    fun `missing or invalid dimensions use half the viewport`() {
        assertEquals(540, dualPageWidth(1080, 720, null))
        assertEquals(540, dualPageWidth(1080, 720, 100 to 0))
    }

    @Test
    fun `handles tiny viewports and large image dimensions without overflow`() {
        assertEquals(0, dualPageWidth(1, 600, 100 to 200))
        assertEquals(0, dualPageWidth(1080, 0, 100 to 200))
        assertEquals(1, dualPageWidth(1080, 600, 1 to 50000))
        assertEquals(540, dualPageWidth(1080, 900, Int.MAX_VALUE to 1))
    }
}
