package eu.kanade.presentation.library.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.library.LibraryItem
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.Badge
import tachiyomi.presentation.core.components.BadgeGroup
import tachiyomi.presentation.core.i18n.stringResource

@Composable
internal fun NewUpdateBadge() {
    Image(
        painter = painterResource(R.drawable.library_new_update_badge),
        contentDescription = stringResource(MR.strings.notification_new_chapters),
    )
}

@Composable
internal fun DownloadsBadge(count: Int) {
    if (count > 0) {
        Badge(
            text = "$count",
            color = MaterialTheme.colorScheme.tertiary,
            textColor = MaterialTheme.colorScheme.onTertiary,
        )
    }
}

@Composable
internal fun UnreadBadge(count: Long) {
    if (count > 0) {
        Badge(text = "$count")
    }
}

@Composable
internal fun LibraryGridBadges(badges: LibraryItem.Badges) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (badges.downloadCount > 0 || badges.unreadCount > 0) {
            BadgeGroup {
                DownloadsBadge(badges.downloadCount)
                UnreadBadge(badges.unreadCount)
            }
        }
        if (badges.isLocal) LocalBadge()
    }
}

@Composable
internal fun LocalBadge() {
    Badge(
        text = androidx.compose.ui.res.stringResource(R.string.library_local_badge),
        color = MaterialTheme.colorScheme.tertiary,
        textColor = MaterialTheme.colorScheme.onTertiary,
        shape = MaterialTheme.shapes.extraSmall,
    )
}

@Composable
internal fun LibraryUpdateOrLanguageBadge(badges: LibraryItem.Badges) {
    if (badges.hasUnseenUpdate) {
        NewUpdateBadge()
    } else if (!badges.isLocal && badges.sourceLanguage.isNotEmpty()) {
        Badge(
            text = badges.sourceLanguage.uppercase(),
            color = MaterialTheme.colorScheme.tertiary,
            textColor = MaterialTheme.colorScheme.onTertiary,
        )
    }
}

@PreviewLightDark
@Composable
private fun BadgePreview() {
    TachiyomiPreviewTheme {
        Column {
            DownloadsBadge(count = 10)
            UnreadBadge(count = 10)
            NewUpdateBadge()
            LocalBadge()
        }
    }
}
