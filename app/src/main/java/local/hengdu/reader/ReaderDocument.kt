package local.hengdu.reader

internal object ReaderDocument {
    const val HOME = "https://reader.local/"

    @JvmStatic
    fun accepts(url: String?): Boolean = url == HOME || url == "${HOME}index.html"
}
