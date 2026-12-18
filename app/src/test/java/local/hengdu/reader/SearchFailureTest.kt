package local.hengdu.reader

import eu.kanade.presentation.browse.components.SearchFailure
import eu.kanade.presentation.browse.components.searchFailure
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class SearchFailureTest {
    @Test
    fun verificationInstructionsAreRecognizedButGenericForbiddenIsNot() {
        searchFailure(IOException("請在 WebView 中完成漫畫160網站驗證後重試")) shouldBe SearchFailure.VERIFICATION
        searchFailure(IOException("請完成驗證後重試")) shouldBe SearchFailure.VERIFICATION
        searchFailure(IOException("HTTP 403")) shouldBe SearchFailure.OTHER
        searchFailure(IOException("無法連線，或網站要求驗證")) shouldBe SearchFailure.OTHER
    }

    @Test
    fun connectionAndTimeoutAreDistinctEvenWhenWrapped() {
        searchFailure(IOException(UnknownHostException())) shouldBe SearchFailure.CONNECTION
        searchFailure(SocketTimeoutException()) shouldBe SearchFailure.TIMEOUT
        searchFailure(IOException("Parse error")) shouldBe SearchFailure.OTHER
    }
}
