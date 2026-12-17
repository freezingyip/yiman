package eu.kanade.tachiyomi.ui.library

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.toast
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
internal fun rememberOpenLocalComic(viewModel: LibraryViewModel): () -> Unit {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.openLocalComic(uri)
    }

    val state by viewModel.archiveImport.collectAsStateWithLifecycle()
    when (val result = state) {
        LibraryViewModel.ArchiveImport.Loading -> AlertDialog(
            onDismissRequest = viewModel::dismissArchiveImport,
            title = { Text(stringResource(MR.strings.importing_local_comic)) },
            text = { LinearProgressIndicator() },
            confirmButton = {
                TextButton(onClick = viewModel::dismissArchiveImport) {
                    Text(stringResource(MR.strings.action_cancel))
                }
            },
        )
        is LibraryViewModel.ArchiveImport.Failed -> AlertDialog(
            onDismissRequest = viewModel::dismissArchiveImport,
            title = { Text(stringResource(MR.strings.open_local_comic_error)) },
            text = { result.reason?.let { Text(it) } },
            confirmButton = {
                TextButton(onClick = viewModel::dismissArchiveImport) {
                    Text(stringResource(MR.strings.action_ok))
                }
            },
        )
        is LibraryViewModel.ArchiveImport.Ready -> LaunchedEffect(result) {
            val chapter = result.chapter
            context.startActivity(
                ReaderActivity.newIntent(context, chapter.mangaId, chapter.id)
                    .putExtra("page_index", chapter.lastPageRead.coerceAtLeast(0)),
            )
            viewModel.dismissArchiveImport()
        }
        null -> Unit
    }

    return {
        try {
            // Some document providers label CBR and CBZ as application/octet-stream or omit the MIME type.
            picker.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            context.toast(MR.strings.file_picker_error)
        }
    }
}
