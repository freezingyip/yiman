package eu.kanade.tachiyomi.ui.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.core.graphics.createBitmap
import androidx.lifecycle.lifecycleScope
import eu.kanade.tachiyomi.data.download.DebugImageDownloadTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.AppGraph
import mihon.core.archive.ArchiveReader
import mihon.core.metro.metroGraph
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.getImagePages
import java.io.File

/** Isolated smoke test, present only in the temporary debug build. */
class DebugReaderTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            try {
                if (intent.getBooleanExtra("download_test", false)) {
                    withContext(Dispatchers.IO) { DebugImageDownloadTest.run(this@DebugReaderTestActivity) }
                    Log.i("DownloadSmokeTest", "PASS resume, changed response, invalid range, no validator, pause")
                    finish()
                    return@launch
                }
                val archiveFile = intent.getStringExtra("archive_path")?.let(::File)
                if (archiveFile != null) {
                    withContext(Dispatchers.IO) { verifyArchive(archiveFile) }
                    Log.i("ArchiveSmokeTest", "PASS ${archiveFile.extension}")
                    if (!intent.getBooleanExtra("open_archive", false)) {
                        finish()
                        return@launch
                    }
                }
                val graph = metroGraph<AppGraph>()
                val dual = intent.getBooleanExtra("dual", false)
                val wide = intent.getBooleanExtra("wide", false)
                val bookName = if (archiveFile != null) {
                    "Archive smoke test ${archiveFile.extension}"
                } else if (wide) {
                    "Wide pager prototype"
                } else if (dual) {
                    "Dual pager prototype"
                } else {
                    "Test Manga"
                }
                if (dual) graph.basePreferences.highQualityRenderer.set(false)
                val base = File(getExternalFilesDir(null), "reader-smoke-test").apply { mkdirs() }
                val bookDir = File(base, "local/$bookName").apply { mkdirs() }
                val chapterFile = if (archiveFile != null) {
                    File(bookDir, "Chapter 1.${archiveFile.extension}")
                } else {
                    File(bookDir, "Chapter 1").apply { mkdirs() }
                }
                withContext(Dispatchers.IO) {
                    if (archiveFile != null) {
                        archiveFile.copyTo(chapterFile, overwrite = true)
                        return@withContext
                    }
                    for (page in 1..3) {
                        val bitmap = createBitmap(
                            if (wide &&
                                page == 2
                            ) {
                                1200
                            } else {
                                800
                            },
                            if (wide && page == 2) 800 else 1200,
                            Bitmap.Config.ARGB_8888,
                        )
                        val canvas = Canvas(bitmap)
                        canvas.drawColor(if (page % 2 == 0) Color.rgb(245, 235, 220) else Color.WHITE)
                        val paint = Paint().apply {
                            color = Color.BLACK
                            textSize = 90f
                            isAntiAlias = true
                        }
                        canvas.drawText("Test page $page", 100f, 250f, paint)
                        File(chapterFile, "%03d.png".format(page)).outputStream().use {
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                        bitmap.recycle()
                    }
                }
                graph.storagePreferences.baseStorageDirectory.set(Uri.fromFile(base).toString())
                val manga = graph.testMangaRepository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = LocalSource.ID,
                            url = bookName,
                            title = bookName,
                            initialized = true,
                            viewerFlags = if (dual) 1L else 0L,
                        ),
                    ),
                ).single()
                val chapter = Chapter.create().copy(
                    mangaId = manga.id,
                    url = "$bookName/${chapterFile.name}",
                    name = "Chapter 1",
                    chapterNumber = 1.0,
                )
                val stored = graph.testChapterRepository.updateFromRemote(emptyList(), listOf(chapter), emptyList())
                val chapterId = stored.firstOrNull()?.id
                    ?: graph.testChapterRepository.getChapterByUrlAndMangaId(chapter.url, manga.id)!!.id
                Log.i("ReaderSmokeTest", "Launching manga=${manga.id} chapter=$chapterId")
                startActivity(
                    ReaderActivity.newIntent(this@DebugReaderTestActivity, manga.id, chapterId)
                        .putExtra("hengdu_experimental_dual", intent.getBooleanExtra("dual", false))
                        .putExtra("page_index", intent.getIntExtra("page", 0)),
                )
                finish()
            } catch (e: Exception) {
                Log.e("ReaderSmokeTest", "Smoke test failed", e)
            }
        }
    }

    private fun verifyArchive(file: File) {
        val fixtures = File(file.parentFile, "pages").listFiles().orEmpty().sortedBy { it.name }
        check(fixtures.size >= 4)
        val expected = fixtures.associate { it.name to it.readBytes() }
        val names = expected.keys.toList()
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use(::ArchiveReader).use { reader ->
            check(reader.getImagePages() == names)

            // Reuse the cursor after a partial read, then seek backwards and reopen the same page.
            reader.getInputStream(names.first())!!.use { stream ->
                check(stream.read() == expected.getValue(names.first()).first().toUByte().toInt())
            }
            for (index in (1 until names.size).toList() + listOf(3, 1, 1, 0, 3)) {
                val name = names[index]
                reader.getInputStream(name)!!.use { stream ->
                    check(stream.readBytes().contentEquals(expected.getValue(name)))
                }
            }

            // Two page holders can read concurrently. Closing a chapter must leave their streams valid.
            reader.getInputStream(names[1])!!.use { first ->
                reader.getInputStream(names[2])!!.use { second ->
                    reader.close()
                    check(first.readBytes().contentEquals(expected.getValue(names[1])))
                    check(second.readBytes().contentEquals(expected.getValue(names[2])))
                }
            }
        }
    }
}
