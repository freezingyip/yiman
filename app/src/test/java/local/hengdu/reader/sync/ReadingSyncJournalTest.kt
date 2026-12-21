package local.hengdu.reader.sync

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.sync.SyncLibrary

class ReadingSyncJournalTest {
    private class Device {
        val records = mutableMapOf<String, String>()
        private var stored: String? = null
        private val library = mockk<SyncLibrary>()
        val journal = ReadingSyncJournal(library)

        init {
            coEvery { library.transact<Any?>(any()) } coAnswers {
                firstArg<suspend SyncLibrary.() -> Any?>().invoke(library)
            }
            coEvery { library.read() } answers { records.toMap() }
            coEvery { library.loadSyncState() } answers { stored }
            coEvery { library.saveSyncState(any()) } answers { stored = firstArg() }
            coEvery { library.apply(any()) } answers {
                firstArg<Map<String, String?>>().forEach { (key, value) ->
                    if (value == null) records.remove(key) else records[key] = value
                }
            }
        }
    }

    @Test
    fun unchangedStateReusesPayloadAndChangesReachOtherDevice() = runBlocking<Unit> {
        val first = Device()
        val second = Device()
        val key = """["progress","1","book","chapter"]"""
        val original = first.journal.capture()
        (first.journal.capture(original) === original) shouldBe true
        first.records[key] = """{"page":17,"readAt":1000}"""
        val changed = first.journal.capture(original)
        (changed === original) shouldBe false
        val merged = second.journal.merge(listOf(changed.payload))
        second.records shouldBe first.records
        (second.journal.capture(merged) === merged) shouldBe true
        second.records[key] = """{"page":2,"readAt":2000}"""
        first.journal.merge(listOf(second.journal.capture(merged).payload))
        first.records[key] shouldBe second.records[key]
    }

    @Test
    fun duplicateOrOlderSnapshotsReuseTheExistingPayload() = runBlocking<Unit> {
        val first = Device()
        val second = Device()
        val key = """["progress","1","book","chapter"]"""
        first.records[key] = """{"page":3,"readAt":1000}"""
        val original = first.journal.capture()
        val merged = second.journal.merge(listOf(original.payload))
        (second.journal.merge(listOf(original.payload), merged) === merged) shouldBe true

        first.records[key] = """{"page":8,"readAt":2000}"""
        val newer = first.journal.capture(original)
        val received = second.journal.merge(listOf(newer.payload), merged)
        second.records[key] shouldBe first.records[key]
        (second.journal.merge(listOf(original.payload), received) === received) shouldBe true
    }

    @Test
    fun removedCategoryPropagatesAfterAnIdlePeriod() = runBlocking<Unit> {
        val first = Device()
        val second = Device()
        val key = """["category","Favorites"]"""
        first.records[key] = "true"
        val original = first.journal.capture()
        second.journal.merge(listOf(original.payload))
        second.records[key] shouldBe "true"
        first.records.clear()
        second.journal.merge(listOf(first.journal.capture(original).payload))
        second.records.isEmpty() shouldBe true
    }
}
