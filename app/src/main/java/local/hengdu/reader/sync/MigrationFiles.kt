package local.hengdu.reader.sync

import com.hippo.unifile.UniFile
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.source.local.io.Archive
import tachiyomi.source.local.io.LinkedArchives
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

@Serializable
internal enum class MigrationPart { LIBRARY, SETTINGS, DOWNLOADS, LOCAL }

@Serializable
internal data class MigrationOffer(val parts: Set<MigrationPart>, val count: Int, val bytes: Long) {
    init {
        require(parts.isNotEmpty() && count in 1..1_000_000 && bytes > 0)
    }

    val backupNeeded get() = MigrationPart.LIBRARY in parts || MigrationPart.SETTINGS in parts
}

internal data class MigrationSource(val path: String, val file: UniFile, val size: Long = file.length())

@Serializable
internal data class MigrationEntry(val path: String, val size: Long, val hash: String) {
    init {
        require(size > 0 && hash.matches(Regex("[a-zA-Z0-9_-]{43}")))
    }
}

internal const val BACKUP = "reading.tachibk"

private val media = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "heic", "heif", "bmp", "jxl", "epub")

internal fun comicPath(path: String, parts: Set<MigrationPart>): List<String> {
    val names = path.split('/')
    require(names.size in 3..16 && path.length <= 4096)
    require(names.all { it.isNotBlank() && !it.startsWith('.') && '\\' !in it && it.none(Char::isISOControl) })
    val part = MigrationPart.valueOf(names.first())
    require(part in parts && (part == MigrationPart.LOCAL || part == MigrationPart.DOWNLOADS))
    require(isComic(names.last()))
    return names
}

private fun isComic(name: String) = Archive.isSupported(name) ||
    name.substringAfterLast('.').lowercase() in media || name.equals("ComicInfo.xml", true)

internal suspend fun UniFile.checksum(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    openInputStream().use { input ->
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest())
}

@Inject
class MigrationFiles(private val storage: StorageManager, private val links: LinkedArchives) {
    private fun root(part: MigrationPart) = checkNotNull(
        when (part) {
            MigrationPart.LOCAL -> storage.getLocalSourceDirectory()
            MigrationPart.DOWNLOADS -> storage.getDownloadsDirectory()
            else -> error("Invalid storage root")
        },
    )

    internal suspend fun collect(parts: Set<MigrationPart>): List<MigrationSource> {
        val files = mutableListOf<MigrationSource>()
        suspend fun visit(dir: UniFile, prefix: String, depth: Int) {
            require(depth < 16)
            val children = checkNotNull(dir.listFiles()).associateBy { it.name.orEmpty() }.toMutableMap()
            if (depth == 2 && prefix.startsWith("LOCAL/")) {
                children.putAll(links.entries(dir, refresh = true))
            }
            for ((name, child) in children) {
                currentCoroutineContext().ensureActive()
                if (name.startsWith('.') || name.endsWith("_tmp")) continue
                val path = "$prefix/$name"
                if (child.isDirectory) {
                    visit(child, path, depth + 1)
                } else if (depth >= 2 && isComic(name)) {
                    comicPath(path, parts)
                    if (!child.isFile || child.length() <= 0) throw IOException("Unavailable comic")
                    files.add(MigrationSource(path, child))
                }
            }
        }
        for (part in parts) {
            if (part == MigrationPart.LOCAL || part == MigrationPart.DOWNLOADS) visit(root(part), part.name, 1)
        }
        return files
    }

    internal inner class Destination {
        private val dirs = mutableMapOf<String, UniFile>()
        private val archives = mutableMapOf<String, Map<String, UniFile>>()

        suspend fun target(entry: MigrationEntry, parts: Set<MigrationPart>): Target {
            val names = comicPath(entry.path, parts)
            val part = MigrationPart.valueOf(names.first())
            var prefix = part.name
            var directory = dirs.getOrPut(prefix) { root(part) }
            for (name in names.drop(1).dropLast(1)) {
                prefix += "/$name"
                directory = dirs.getOrPut(prefix) {
                    checkNotNull(directory.findFile(name) ?: directory.createDirectory(name)).also {
                        check(it.isDirectory && it.name == name)
                    }
                }
            }
            val name = names.last()
            val linked = if (part == MigrationPart.LOCAL && names.size == 3) {
                archives.getOrPut(prefix) { links.entries(directory) }[name]
            } else {
                null
            }
            val existing = linked ?: directory.findFile(name)
            if (existing != null) {
                val same = existing.isFile && existing.length() == entry.size && existing.checksum() == entry.hash
                return Target(null, conflict = !same)
            }
            val partial = ".yiman-${entry.hash}.part"
            val file = checkNotNull(directory.findFile(partial) ?: directory.createFile(partial))
            check(file.name == partial && file.isFile)
            return Target(file, directory = directory)
        }
    }

    internal class Target(val file: UniFile?, val conflict: Boolean = false, val directory: UniFile? = null) {
        suspend fun finish(entry: MigrationEntry) {
            val temp = checkNotNull(file)
            if (temp.length() != entry.size || temp.checksum() != entry.hash) {
                if (directory != null) temp.delete()
                throw IOException("Transfer verification failed")
            }
            if (directory != null) {
                val name = entry.path.substringAfterLast('/')
                check(directory.findFile(name) == null && temp.renameTo(name))
            }
        }
    }
}
