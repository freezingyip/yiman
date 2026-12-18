package eu.kanade.presentation.browse.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.R
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowForward
import mihon.icons.materialsymbols.roundedfilled.Error
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@Composable
fun GlobalSearchResultItem(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .padding(
                    start = MaterialTheme.padding.medium,
                    end = MaterialTheme.padding.extraSmall,
                )
                .fillMaxWidth()
                .clickable(onClick = onClick),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(text = subtitle)
            }
            IconButton(onClick = onClick) {
                Icon(imageVector = MaterialSymbols.AutoMirroredRounded.ArrowForward, contentDescription = null)
            }
        }
        content()
    }
}

@Composable
fun GlobalSearchLoadingResultItem() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = MaterialTheme.padding.medium),
    ) {
        CircularProgressIndicator(
            modifier = Modifier
                .size(16.dp)
                .align(Alignment.Center),
            strokeWidth = 2.dp,
        )
    }
}

internal enum class SearchFailure {
    VERIFICATION,
    TIMEOUT,
    CONNECTION,
    OTHER,
}

internal fun searchFailure(error: Throwable): SearchFailure {
    for (cause in generateSequence(error) { it.cause }.take(8)) {
        val message = cause.message.orEmpty()
        when {
            cause is SocketTimeoutException -> return SearchFailure.TIMEOUT
            cause is UnknownHostException || cause is ConnectException || cause is NoRouteToHostException ->
                return SearchFailure.CONNECTION
            message.contains("完成驗證") || message.contains("網站驗證") ||
                message.contains("verify you are human", ignoreCase = true) ||
                cause.javaClass.simpleName == "CloudflareBypassException" -> return SearchFailure.VERIFICATION
        }
    }
    return SearchFailure.OTHER
}

@Composable
fun GlobalSearchErrorResultItem(
    error: Throwable,
    onRetry: (() -> Unit)?,
    onOpenWebsite: (() -> Unit)?,
) {
    val reason = searchFailure(error)
    val message = when (reason) {
        SearchFailure.VERIFICATION -> stringResource(R.string.search_verification)
        SearchFailure.TIMEOUT -> stringResource(R.string.search_timeout)
        SearchFailure.CONNECTION -> stringResource(R.string.search_connection)
        SearchFailure.OTHER -> error.message ?: stringResource(MR.strings.unknown_error)
    }
    Column(
        modifier = Modifier
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            )
            .fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = MaterialSymbols.RoundedFilled.Error,
            tint = MaterialTheme.colorScheme.error,
            contentDescription = null,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = message,
            textAlign = TextAlign.Center,
        )
        Row {
            if (onOpenWebsite != null && reason in listOf(SearchFailure.VERIFICATION, SearchFailure.OTHER)) {
                TextButton(onClick = onOpenWebsite) { Text(stringResource(MR.strings.action_open_in_web_view)) }
            }
            if (onRetry != null) {
                TextButton(onClick = onRetry) { Text(stringResource(MR.strings.action_retry)) }
            }
        }
    }
}
