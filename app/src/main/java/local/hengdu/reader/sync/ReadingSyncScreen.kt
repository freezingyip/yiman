package local.hengdu.reader.sync

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import eu.kanade.presentation.components.AppBar
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import java.text.DateFormat
import java.util.Date

object ReadingSyncScreen : Screen {

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val sync = remember { ReadingSync.get(context) }
        val mode by sync.mode.collectAsStateWithLifecycle()
        val paired by sync.lan.paired.collectAsStateWithLifecycle()
        val lanStatus by sync.lan.status.collectAsStateWithLifecycle()
        val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        var pairingCode by remember { mutableStateOf<String?>(null) }
        var error by remember { mutableStateOf(false) }
        var showForgetConfirmation by remember { mutableStateOf(false) }

        val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
            val code = result.contents ?: return@rememberLauncherForActivityResult
            if (sync.lan.pair(code)) {
                error = false
                sync.select(ReadingSyncMode.WIFI)
                sync.requestSync()
            } else {
                error = true
            }
        }
        val scanPrompt = stringResource(MR.strings.reading_sync_scan_prompt)

        Scaffold(topBar = {
            AppBar(title = stringResource(MR.strings.reading_sync_title), navigateUp = navigator::pop)
        }) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(MR.strings.reading_sync_details),
                    style = MaterialTheme.typography.bodyMedium,
                )
                val selectedStatus = when (mode) {
                    ReadingSyncMode.OFF -> stringResource(MR.strings.reading_sync_paused)
                    ReadingSyncMode.WIFI -> when (val result = lanStatus) {
                        is LanSyncStatus.Synced -> stringResource(
                            MR.strings.reading_sync_last,
                            dateFormat.format(Date(result.atMillis)),
                        )
                        LanSyncStatus.Unavailable -> stringResource(MR.strings.reading_sync_wifi_unavailable)
                        else -> stringResource(MR.strings.reading_sync_waiting_peer)
                    }
                }
                Text(text = selectedStatus, style = MaterialTheme.typography.titleSmall)

                if (error) {
                    Text(
                        text = stringResource(MR.strings.reading_sync_connection_error),
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                HorizontalDivider()

                Column {
                    Text(stringResource(MR.strings.reading_sync_wifi), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(MR.strings.reading_sync_wifi_details),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = {
                            error = false
                            pairingCode = sync.lan.pairingCode()
                            sync.select(ReadingSyncMode.WIFI)
                        }) {
                            Text(stringResource(MR.strings.reading_sync_show_qr))
                        }
                        TextButton(onClick = {
                            scan.launch(
                                ScanOptions()
                                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    .setPrompt(scanPrompt)
                                    .setBeepEnabled(false)
                                    .setOrientationLocked(false),
                            )
                        }) {
                            Text(stringResource(MR.strings.reading_sync_scan_qr))
                        }
                    }
                    if (mode == ReadingSyncMode.WIFI || paired) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (mode == ReadingSyncMode.WIFI) {
                                TextButton(onClick = { sync.select(ReadingSyncMode.OFF) }) {
                                    Text(stringResource(MR.strings.reading_sync_pause))
                                }
                            } else {
                                TextButton(onClick = { sync.select(ReadingSyncMode.WIFI) }) {
                                    Text(stringResource(MR.strings.reading_sync_activate))
                                }
                            }
                            if (paired) {
                                TextButton(onClick = { showForgetConfirmation = true }) {
                                    Text(stringResource(MR.strings.reading_sync_forget))
                                }
                            }
                        }
                    }
                }
            }
        }

        pairingCode?.let { code ->
            val image = remember(code) { pairingImage(code) }
            AlertDialog(
                onDismissRequest = { pairingCode = null },
                properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
                title = { Text(stringResource(MR.strings.reading_sync_show_qr)) },
                text = {
                    Image(
                        bitmap = image.asImageBitmap(),
                        contentDescription = stringResource(MR.strings.reading_sync_scan_prompt),
                        modifier = Modifier.fillMaxWidth().sizeIn(maxWidth = 288.dp),
                    )
                },
                confirmButton = {
                    TextButton(onClick = { pairingCode = null }) { Text(stringResource(MR.strings.action_close)) }
                },
            )
        }

        if (showForgetConfirmation) {
            AlertDialog(
                onDismissRequest = { showForgetConfirmation = false },
                title = { Text(stringResource(MR.strings.reading_sync_forget)) },
                text = { Text(stringResource(MR.strings.reading_sync_forget_details)) },
                confirmButton = {
                    TextButton(onClick = {
                        sync.select(ReadingSyncMode.OFF)
                        sync.lan.forget()
                        showForgetConfirmation = false
                    }) { Text(stringResource(MR.strings.action_ok)) }
                },
                dismissButton = {
                    TextButton(onClick = { showForgetConfirmation = false }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }
    }

    internal fun pairingImage(code: String): Bitmap {
        val size = 768
        val matrix = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size) { offset ->
            if (matrix[offset % size, offset / size]) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }
}
