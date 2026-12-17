package tachiyomi.source.local.io

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import mihon.core.archive.ArchiveReader
import tachiyomi.core.common.util.system.ImageUtil

object Archive {

    private val SUPPORTED_ARCHIVE_TYPES = setOf("zip", "cbz", "rar", "cbr", "7z", "cb7", "tar", "cbt")

    fun isSupported(file: UniFile): Boolean = isSupported(file.name.orEmpty())

    fun isSupported(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in SUPPORTED_ARCHIVE_TYPES
}

fun ArchiveReader.getImagePages(): List<String> = useEntries { entries ->
    entries.filter { it.isFile }.map { it.name }
        .filterNot { name ->
            name.split('/', '\\').any { it == "__MACOSX" || (it.startsWith('.') && it != ".") }
        }
        .filter { name -> ImageUtil.isImage(name.lowercase()) { getInputStream(name)!! } }
        .sortedWith(String::compareToCaseInsensitiveNaturalOrder)
        .toList()
}
