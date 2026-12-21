package eu.kanade.tachiyomi.ui.reader.loader

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PageLoadChunksTest {
    @Test
    fun `preload current and adjacent pages before the rest of the chapter`() {
        pageLoadChunks(10, 4, 3, 5, true).toList() shouldBe listOf(
            listOf(4, 3, 5),
            listOf(6, 7, 8, 9),
            listOf(2, 1, 0),
        )
    }

    @Test
    fun `limited preloading only visits adjacent and four following pages`() {
        pageLoadChunks(100_000, 50_000, 3, 5, false).flatten().toList() shouldBe
            listOf(50_000, 49_999, 50_001, 50_002, 50_003, 50_004)
        pageLoadChunks(100_000, 0, 1, 1, false).flatten().toList() shouldBe listOf(0, 1, 2, 3, 4)
    }

    @Test
    fun `preload at either chapter boundary never duplicates or exceeds the list`() {
        pageLoadChunks(5, 0, 1, 1, true).flatten().toList() shouldBe listOf(0, 1, 2, 3, 4)
        pageLoadChunks(5, 4, 3, 5, true).flatten().toList() shouldBe listOf(4, 3, 2, 1, 0)
        pageLoadChunks(5, 4, 3, 5, false).flatten().toList() shouldBe listOf(4, 3)
        pageLoadChunks(0, 0, 1, 1, true).toList() shouldBe emptyList()
    }

    @Test
    fun `only generate the requested chunks of a very large chapter`() {
        pageLoadChunks(Int.MAX_VALUE, 1_000, 3, 5, true).take(2).toList() shouldBe listOf(
            listOf(1_000, 999, 1_001),
            listOf(1_002, 1_003, 1_004, 1_005),
        )
    }
}
