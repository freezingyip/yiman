package local.hengdu.reader.sync

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import tachiyomi.presentation.core.components.material.Scaffold

object DeviceMigrationScreen : Screen {
    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val migration = remember { context.appGraph.deviceMigration }
        val scope = rememberCoroutineScope()
        val states = remember { MutableStateFlow<MoveState?>(null) }
        val state by states.collectAsStateWithLifecycle()
        var parts by remember { mutableStateOf(setOf(MigrationPart.LIBRARY, MigrationPart.SETTINGS)) }
        var error by remember { mutableStateOf<Int?>(null) }
        var detail by remember { mutableStateOf<String?>(null) }
        var job by remember { mutableStateOf<Job?>(null) }
        var approval by remember { mutableStateOf(CompletableDeferred<Unit>()) }

        fun start(block: suspend () -> Unit) {
            if (job != null) return
            states.value = MoveState.Preparing
            error = null
            detail = null
            job = scope.launch {
                try {
                    block()
                } catch (_: TimeoutCancellationException) {
                    error = R.string.move_failed
                } catch (e: CancellationException) {
                    throw e
                } catch (_: NoWifi) {
                    error = R.string.move_wifi
                } catch (e: UnavailableComic) {
                    error = R.string.move_unavailable
                    detail = e.path
                } catch (e: NotEnoughSpace) {
                    error = R.string.move_no_space
                    detail = e.path
                } catch (_: EmptyTransfer) {
                    error = R.string.move_empty
                } catch (_: Exception) {
                    ensureActive()
                    error = R.string.move_failed
                } finally {
                    if (states.value !is MoveState.Done && states.value !is MoveState.Cleaned) states.value = null
                    job = null
                }
            }
        }

        val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
            val code = result.contents ?: return@rememberLauncherForActivityResult
            approval = CompletableDeferred()
            start {
                migration.receive(code, { confirmation ->
                    states.value = confirmation
                    approval.await()
                }) { states.value = it }
            }
        }
        val view = LocalView.current
        DisposableEffect(job, view) {
            val original = view.keepScreenOn
            if (job != null) view.keepScreenOn = true
            onDispose { view.keepScreenOn = original }
        }
        val stop = {
            job?.cancel()
            Unit
        }
        BackHandler(enabled = job != null) { if (state != MoveState.Restoring) stop() }
        Scaffold(topBar = {
            AppBar(title = stringResource(R.string.move_title), navigateUp = {
                if (job == null) {
                    navigator.pop()
                } else if (state != MoveState.Restoring) {
                    stop()
                }
            })
        }) { padding ->
            Column(
                modifier = Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.move_intro), style = MaterialTheme.typography.bodyMedium)
                HorizontalDivider()
                when (val current = state) {
                    null -> {
                        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                        detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        Text(stringResource(R.string.move_old), style = MaterialTheme.typography.titleMedium)
                        MigrationPart.entries.forEach { part ->
                            val selected = part in parts
                            Row(
                                Modifier.fillMaxWidth().toggleable(selected, role = Role.Checkbox) {
                                    parts = if (selected) parts - part else parts + part
                                },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = selected, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                                Text(stringResource(part.label))
                            }
                        }
                        Button(
                            onClick = { start { migration.send(parts) { states.value = it } } },
                            enabled = parts.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.move_send)) }
                        HorizontalDivider()
                        val scanPrompt = stringResource(R.string.move_scan)
                        Text(stringResource(R.string.move_new), style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(
                            onClick = {
                                scanner.launch(
                                    ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                        .setPrompt(scanPrompt)
                                        .setBeepEnabled(false).setOrientationLocked(false),
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.move_receive)) }
                        Text(stringResource(R.string.move_retry), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = {
                            approval = CompletableDeferred()
                            start {
                                states.value = MoveState.Scanning
                                val entries = migration.temporaryFiles()
                                if (entries.isNotEmpty()) {
                                    val bytes = withContext(Dispatchers.IO) { entries.sumOf { it.length() } }
                                    states.value = MoveState.Cleanup(entries.size, bytes)
                                    approval.await()
                                    val failures = withContext(Dispatchers.IO) {
                                        entries.count {
                                            ensureActive()
                                            !it.isFile || !it.delete()
                                        }
                                    }
                                    states.value = MoveState.Cleaned(failures)
                                } else {
                                    states.value = MoveState.Cleaned(0)
                                }
                            }
                        }) { Text(stringResource(R.string.move_inspect)) }
                    }
                    MoveState.Scanning -> {
                        Text(stringResource(R.string.move_inspect))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    is MoveState.Cleanup -> {
                        val size = Formatter.formatFileSize(context, current.bytes)
                        Text(stringResource(R.string.move_size, current.count, size))
                        Text(stringResource(R.string.move_discard_warning))
                        Button(onClick = {
                            states.value = MoveState.Scanning
                            approval.complete(Unit)
                        }) { Text(stringResource(R.string.move_discard)) }
                    }
                    is MoveState.Cleaned -> {
                        Text(
                            if (current.failures == 0) {
                                stringResource(R.string.move_clean)
                            } else {
                                stringResource(R.string.move_cleanup_failed, current.failures)
                            },
                        )
                        Button(onClick = { states.value = null }) { Text(stringResource(android.R.string.ok)) }
                    }
                    MoveState.Preparing -> {
                        Text(stringResource(R.string.move_preparing))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    is MoveState.Ready -> {
                        val image = remember(current.code) { ReadingSyncScreen.pairingImage(current.code) }
                        AlertDialog(
                            onDismissRequest = stop,
                            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
                            title = { Text(stringResource(R.string.move_send)) },
                            text = {
                                Column(Modifier.verticalScroll(rememberScrollState())) {
                                    OfferSummary(current.offer)
                                    Image(
                                        image.asImageBitmap(),
                                        stringResource(R.string.move_scan),
                                        Modifier.fillMaxWidth().sizeIn(maxWidth = 288.dp),
                                    )
                                    Text(stringResource(R.string.move_qr))
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = stop) { Text(stringResource(android.R.string.cancel)) }
                            },
                        )
                    }
                    is MoveState.Confirm -> {
                        OfferSummary(current.offer)
                        if (current.available >= 0) {
                            val free = Formatter.formatFileSize(context, current.available)
                            Text(stringResource(R.string.move_free, free))
                            if (current.offer.bytes > current.available) Text(stringResource(R.string.move_low))
                        } else {
                            Text(stringResource(R.string.move_unknown))
                        }
                        Text(stringResource(R.string.move_confirm))
                        Button(onClick = { approval.complete(Unit) }) { Text(stringResource(R.string.move_accept)) }
                    }
                    is MoveState.Progress -> {
                        val fraction = current.bytes.toFloat() / current.offer.bytes
                        Text(stringResource(R.string.move_progress, current.index, current.offer.count))
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        Text(
                            "${Formatter.formatFileSize(
                                context,
                                current.bytes,
                            )} / ${Formatter.formatFileSize(context, current.offer.bytes)}",
                        )
                    }
                    MoveState.Restoring -> {
                        Text(stringResource(R.string.move_restoring))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    is MoveState.Done -> {
                        val message = if (current.conflicts == 0 && current.errors == 0) {
                            stringResource(R.string.move_done)
                        } else {
                            stringResource(R.string.move_partial, current.conflicts, current.errors)
                        }
                        Text(message, style = MaterialTheme.typography.titleMedium)
                        current.paths.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                        if (current.paths.isNotEmpty() && current.conflicts > current.paths.size) {
                            Text(stringResource(R.string.move_more, current.conflicts - current.paths.size))
                        }
                        Button(onClick = { navigator.pop() }) { Text(stringResource(android.R.string.ok)) }
                    }
                }
                if (job != null && state != MoveState.Restoring && state !is MoveState.Ready) {
                    TextButton(onClick = stop) { Text(stringResource(android.R.string.cancel)) }
                }
            }
        }
    }
}

@Composable
private fun OfferSummary(offer: MigrationOffer) {
    val context = LocalContext.current
    Text(offer.parts.map { stringResource(it.label) }.joinToString(" · "))
    Text(stringResource(R.string.move_size, offer.count, Formatter.formatFileSize(context, offer.bytes)))
}

private val MigrationPart.label get() = when (this) {
    MigrationPart.LIBRARY -> R.string.move_library
    MigrationPart.SETTINGS -> R.string.move_settings
    MigrationPart.DOWNLOADS -> R.string.move_downloads
    MigrationPart.LOCAL -> R.string.move_local
}
