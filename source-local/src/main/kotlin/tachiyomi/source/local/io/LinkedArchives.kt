package tachiyomi.source.local.io

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.CancellationException
import mihon.core.archive.archiveReader
import org.json.JSONObject
import tachiyomi.core.common.preference.commitChecked
import tachiyomi.core.common.util.system.ImageUtil
import java.io.IOException

@Inject
@SingleIn(AppScope::class)
class LinkedArchives(private val context: Context) {
    // URI grants belong to this installation. Keep them out of shared folders and synced chapter URLs.
    private val preferences = context.getSharedPreferences("local_archive_links", Context.MODE_PRIVATE)

    fun filename(name: String): String {
        val stem = DiskUtil.buildValidFilename(name.substringBeforeLast('.'), maxBytes = 225)
        return "$stem.${name.substringAfterLast('.').lowercase()}"
    }

    fun list(folder: UniFile): List<UniFile> = folder.listFiles().orEmpty().filter {
        it.isFile && !it.name.orEmpty().startsWith('.') && Archive.isSupported(it)
    }

    fun hasReadablePage(file: UniFile): Boolean = file.archiveReader(context).use { reader ->
        val page = reader.getImagePages().firstOrNull() ?: return@use false
        val image = reader.getInputStream(page)?.use { ImageUtil.findImageType(it) }
        if (image == null) throw IOException("Unreadable comic page")
        true
    }

    private fun read(directory: UniFile): JSONObject {
        val saved = preferences.getString(directory.uri.toString(), null)
        return if (saved == null) JSONObject() else JSONObject(saved)
    }

    @Synchronized
    fun link(directory: UniFile, volumes: Map<String, Uri>, tree: Uri?) {
        val index = read(directory)
        val files = index.optJSONObject("files") ?: JSONObject()
        volumes.forEach { (name, uri) -> files.put(name, uri.toString()) }
        index.put("files", files)
        if (tree != null) {
            val folders = index.optJSONObject("folders") ?: JSONObject()
            folders.put(tree.toString(), true)
            index.put("folders", folders)
        }
        preferences.commitChecked(onFailure = { IOException("Could not save local comic links") }) {
            putString(directory.uri.toString(), index.toString())
        }
    }

    fun resolve(directory: UniFile, name: String): UniFile? {
        val files = read(directory).optJSONObject("files") ?: return null
        if (!files.has(name)) return null
        return UniFile.fromUri(context, Uri.parse(files.getString(name)))?.takeIf { it.exists() }
    }

    fun entries(directory: UniFile, refresh: Boolean = false): Map<String, UniFile> {
        val index = read(directory)
        val files = index.optJSONObject("files") ?: return emptyMap()
        if (refresh) {
            val additions = mutableMapOf<String, Uri>()
            index.optJSONObject("folders")?.keys()?.forEach { tree ->
                val folder = UniFile.fromUri(context, Uri.parse(tree)) ?: return@forEach
                for (file in list(folder)) {
                    val key = filename(file.name.orEmpty())
                    if (files.has(key) || key in additions) continue
                    // A new volume may still be transferring. Retry it on the next refresh.
                    try {
                        if (hasReadablePage(file)) additions[key] = file.uri
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        continue
                    }
                }
            }
            if (additions.isNotEmpty()) {
                addNewVolumes(directory, additions)
                return entries(directory)
            }
        }
        return buildMap {
            for (name in files.keys()) {
                val uri = Uri.parse(files.getString(name))
                UniFile.fromUri(context, uri)?.let { put(name, it) }
            }
        }
    }

    @Synchronized
    private fun addNewVolumes(directory: UniFile, additions: Map<String, Uri>) {
        val current = read(directory).getJSONObject("files")
        link(directory, additions.filterKeys { !current.has(it) }, null)
    }
}
