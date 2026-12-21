package local.hengdu.reader

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderDocumentTest {
    @Test
    fun `accepts only the two bundled document URLs`() {
        assertTrue(ReaderDocument.accepts("https://reader.local/"))
        assertTrue(ReaderDocument.accepts("https://reader.local/index.html"))
    }

    @Test
    fun `other pages cannot receive progress or start chapter transfers`() {
        listOf(
            null,
            "about:blank",
            "http://reader.local/",
            "https://reader.local:8443/",
            "https://reader.local.example/",
            "https://reader.local/proxy",
            "https://reader.local/index.html?source=other",
            "https://reader.local/other.html",
        ).forEach { url -> assertFalse(ReaderDocument.accepts(url), url) }
    }
}
