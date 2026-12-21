package eu.kanade.tachiyomi.data.download

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import okhttp3.Response
import okio.ByteString.Companion.encodeUtf8
import tachiyomi.core.common.util.system.ImageUtil
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import kotlin.time.Duration.Companion.seconds

internal data class PartialImage(val identity: String, val validator: String) {
    fun encode(): String = "$identity\n$validator"

    companion object {
        fun forResponse(imageUrl: String, etag: String?): PartialImage? {
            if (etag == null || !strongEtag.matches(etag) || etag.length > 512) return null
            return PartialImage(imageUrl.encodeUtf8().sha256().hex(), etag)
        }

        fun decode(imageUrl: String, value: String): PartialImage? {
            val parts = value.split('\n', limit = 2)
            if (parts.size != 2) return null
            return forResponse(imageUrl, parts[1])?.takeIf { it.identity == parts[0] }
        }

        private val strongEtag = Regex("\"[!#-~]*\"")
    }
}

internal data class ImageDownloadRange(
    val append: Boolean,
    val expectedLength: Long?,
    val complete: Boolean,
)

internal class InvalidImageRange(message: String) : IOException(message)

internal fun imageDownloadRange(
    status: Int,
    contentRange: String?,
    contentLength: Long,
    existingSize: Long,
    contentEncoding: String? = null,
): ImageDownloadRange {
    if (status == 200) {
        if (contentEncoding != null && !contentEncoding.equals("identity", ignoreCase = true)) {
            throw InvalidImageRange("Unexpected image content encoding")
        }
        return ImageDownloadRange(false, contentLength.takeIf { it >= 0 }, true)
    }
    if (status != 206 ||
        (contentEncoding != null && !contentEncoding.equals("identity", ignoreCase = true))
    ) {
        throw InvalidImageRange("Unexpected image response")
    }

    val match = contentRange?.let { rangePattern.matchEntire(it) }
        ?: throw InvalidImageRange("Invalid Content-Range")
    val start = match.groupValues[1].toLongOrNull() ?: throw InvalidImageRange("Invalid range start")
    val end = match.groupValues[2].toLongOrNull() ?: throw InvalidImageRange("Invalid range end")
    val total = match.groupValues[3].toLongOrNull() ?: throw InvalidImageRange("Unknown image length")
    if (start != existingSize || end < start || end >= total ||
        (contentLength >= 0 && contentLength != end - start + 1)
    ) {
        throw InvalidImageRange("Image range does not match the partial file")
    }
    return ImageDownloadRange(existingSize > 0, end + 1, end + 1 == total)
}

internal fun imageRetryDelaySeconds(error: Throwable, attempt: Long): Long? {
    if (attempt >= 3) return null
    val backoff = 2L shl attempt.toInt()
    return when (error) {
        is HttpException -> {
            if (error.code != 416 && error.code != 408 && error.code != 429 && error.code !in 500..599) return null
            val seconds = maxOf(backoff, error.retryAfterSeconds ?: 0)
            seconds.takeIf { it <= 60 }
        }
        is IOException -> backoff
        else -> null
    }
}

internal fun downloadedPagePrefix(fileName: String): String? {
    if (fileName.endsWith(".tmp") || '.' !in fileName) return null
    val prefix = fileName.substringBefore('.').removeSuffix("__001")
    return prefix.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
}

internal fun downloadedImageType(input: InputStream): ImageUtil.ImageType? = input.buffered().use { buffer ->
    val header = ByteArray(12)
    buffer.mark(header.size)
    try {
        DataInputStream(buffer).readFully(header)
    } catch (_: EOFException) {
        return@use null
    }
    buffer.reset()
    imageTypeFromHeader(header) ?: ImageUtil.findImageType(buffer)
}

internal fun imageTypeFromHeader(header: ByteArray): ImageUtil.ImageType? {
    if (header.size < 12) return null
    val ascii = header.toString(Charsets.ISO_8859_1)
    val jpeg = header[0] == 0xff.toByte() && header[1] == 0xd8.toByte() && header[2] == 0xff.toByte()
    return when {
        jpeg -> ImageUtil.ImageType.JPEG
        header.copyOfRange(0, 8).contentEquals(pngSignature) -> ImageUtil.ImageType.PNG
        ascii.startsWith("GIF87a") || ascii.startsWith("GIF89a") -> ImageUtil.ImageType.GIF
        ascii.startsWith("RIFF") && ascii.substring(8, 12) == "WEBP" -> ImageUtil.ImageType.WEBP
        else -> null
    }
}

private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
private val rangePattern = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)

internal suspend fun downloadImageFile(
    tmpDir: UniFile,
    filename: String,
    imageUrl: String,
    fetch: suspend (Long, String?) -> Response,
): UniFile {
    return flow {
        val savedFile = tmpDir.findFile("$filename.tmp")
        var file = savedFile ?: tmpDir.createFile("$filename.tmp")!!
        val resumeName = "$filename.resume.tmp"
        val previous = tmpDir.findFile(resumeName)?.let { metadata ->
            if (file.length() > 0 && metadata.length() in 1L..1024L) {
                metadata.openInputStream().bufferedReader().use { PartialImage.decode(imageUrl, it.readText()) }
            } else {
                null
            }
        }
        val existingSize = if (previous != null) file.length() else 0L

        try {
            fetch(existingSize, previous?.validator).use { response ->
                val range = imageDownloadRange(
                    response.code,
                    response.header("Content-Range"),
                    response.body.contentLength(),
                    existingSize,
                    response.header("Content-Encoding"),
                )
                val validator = response.header("ETag")
                if (range.append && (previous == null || (validator != null && validator != previous.validator))) {
                    throw InvalidImageRange("Partial image has changed")
                }

                if (!range.append) {
                    tmpDir.findFile(resumeName)?.let(::deleteTemporaryFile)
                    // Some document providers do not reliably truncate an existing file on open.
                    if (savedFile != null) {
                        deleteTemporaryFile(file)
                        file = tmpDir.createFile("$filename.tmp") ?: throw IOException("Could not create image file")
                    }
                }
                file.openOutputStream(range.append).use { output ->
                    if (!range.append) {
                        PartialImage.forResponse(imageUrl, validator)?.let { metadata ->
                            val metadataFile = tmpDir.createFile(resumeName)
                                ?: throw IOException("Could not save image resume information")
                            metadataFile.openOutputStream().use { it.write(metadata.encode().encodeToByteArray()) }
                        }
                    }
                    val input = response.body.byteStream()
                    val buffer = ByteArray(16 * 1024)
                    val coroutine = currentCoroutineContext()
                    while (true) {
                        coroutine.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
                if (range.expectedLength != null && file.length() != range.expectedLength) {
                    throw InvalidImageRange("Image file length does not match the response")
                }
                if (!range.complete) throw IOException("Image response is incomplete")
                val type = downloadedImageType(file.openInputStream())
                    ?: throw InvalidImageRange("Downloaded response is not a readable image")
                tmpDir.findFile(resumeName)?.let(::deleteTemporaryFile)
                if (!file.renameTo("$filename.${type.extension}")) throw IOException("Could not finalize image")
            }
        } catch (e: InvalidImageRange) {
            deleteTemporaryFile(file)
            tmpDir.findFile(resumeName)?.let(::deleteTemporaryFile)
            throw e
        } catch (e: HttpException) {
            if (e.code == 416) {
                deleteTemporaryFile(file)
                tmpDir.findFile(resumeName)?.let(::deleteTemporaryFile)
            }
            throw e
        }
        emit(file)
    }
        .retryWhen { error, attempt ->
            val seconds = imageRetryDelaySeconds(error, attempt) ?: return@retryWhen false
            delay(seconds.seconds)
            true
        }
        .first()
}

internal fun deleteTemporaryFile(file: UniFile) {
    if (!file.delete() && file.exists()) throw IOException("Could not remove incomplete download file")
}
