package mihon.core.archive

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.IOException
import java.io.InputStream

class ArchiveReader(pfd: ParcelFileDescriptor) : Closeable {
    private val size = pfd.statSize
    private val address = Os.mmap(0, size, OsConstants.PROT_READ, OsConstants.MAP_PRIVATE, pfd.fileDescriptor, 0)

    private val lock = Any()
    private val entryPositions = HashMap<String, Int>()
    private var idleCursor: Cursor? = null
    private var activeCursors = 0
    private var closed = false

    fun <T> useEntries(block: (Sequence<ArchiveEntry>) -> T): T {
        val cursor = acquireCursor()
        return try {
            block(generateSequence { advance(cursor) })
        } finally {
            releaseCursor(cursor, reusable = false)
        }
    }

    fun getInputStream(entryName: String): InputStream? {
        val cursor = acquireCursor(entryName)
        var handedOff = false
        try {
            while (true) {
                val entry = advance(cursor) ?: return null
                if (entry.name == entryName) {
                    val stream = EntryStream(cursor)
                    handedOff = true
                    return stream
                }
            }
        } finally {
            if (!handedOff) releaseCursor(cursor, reusable = false)
        }
    }

    private class Cursor(val archive: ArchiveInputStream) {
        var position = -1
    }

    private fun acquireCursor(entryName: String? = null): Cursor = synchronized(lock) {
        check(!closed) { "Archive is closed" }

        // A sequential read can resume decompression after the previous entry.
        // Only borrow a cursor if the requested entry is known to come later.
        val previous = idleCursor
        val position = entryName?.let(entryPositions::get)
        val cursor = if (previous != null && position != null && previous.position < position) {
            idleCursor = null
            previous
        } else {
            Cursor(ArchiveInputStream(address, size))
        }
        activeCursors++
        cursor
    }

    private fun advance(cursor: Cursor): ArchiveEntry? {
        val entry = cursor.archive.getNextEntry() ?: return null
        cursor.position++
        synchronized(lock) {
            entryPositions.putIfAbsent(entry.name, cursor.position)
        }
        return entry
    }

    private fun releaseCursor(cursor: Cursor, reusable: Boolean) = synchronized(lock) {
        try {
            if (reusable && !closed) {
                val previous = idleCursor
                idleCursor = cursor
                previous?.archive?.close()
            } else {
                cursor.archive.close()
            }
        } finally {
            activeCursors--
            if (closed && activeCursors == 0) Os.munmap(address, size)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            try {
                idleCursor?.archive?.close()
            } finally {
                idleCursor = null
                // A page decoder may still be reading the mapped archive on another thread.
                if (activeCursors == 0) Os.munmap(address, size)
            }
        }
    }

    private inner class EntryStream(private val cursor: Cursor) : InputStream() {
        private var finished = false
        private var failed = false

        @Synchronized
        override fun read(): Int = readFromArchive { cursor.archive.read() }

        @Synchronized
        override fun read(b: ByteArray, off: Int, len: Int): Int = readFromArchive {
            cursor.archive.read(b, off, len)
        }

        private inline fun readFromArchive(read: () -> Int): Int {
            if (finished) throw IOException("Archive entry is closed")
            return try {
                read()
            } catch (e: Throwable) {
                failed = true
                throw e
            }
        }

        @Synchronized
        override fun close() {
            if (finished) return
            finished = true
            releaseCursor(cursor, reusable = !failed)
        }
    }
}
