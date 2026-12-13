package io.github.joroizin.callrecorder.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.joroizin.callrecorder.R
import io.github.joroizin.callrecorder.service.RecorderAccessibilityService
import io.github.joroizin.callrecorder.update.BadUpdate
import io.github.joroizin.callrecorder.update.Candidate
import io.github.joroizin.callrecorder.update.FORK_REPO
import io.github.joroizin.callrecorder.update.ForkUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONException
import java.io.File

@Composable
internal fun ForkUpdateSettings() {
    val context = LocalContext.current
    val updater = remember(context) { ForkUpdater(context) }
    val scope = rememberCoroutineScope()
    val active by RecorderAccessibilityService.active.collectAsStateWithLifecycle()
    var message by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingApk by rememberSaveable { mutableStateOf<String?>(null) }
    var candidate by remember { mutableStateOf<Candidate?>(null) }
    var busy by remember { mutableStateOf(false) }
    val install = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        pendingApk?.let { File(it).delete() }
        pendingApk = null
        message = if (result.resultCode == Activity.RESULT_OK) R.string.updater_installed else R.string.updater_not_installed
    }
    val allowSource = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        message = if (context.packageManager.canRequestPackageInstalls()) R.string.updater_source_enabled
            else R.string.updater_source_denied
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(stringResource(R.string.updater_current, updater.installedName), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.updater_privacy), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(enabled = !busy && pendingApk == null, onClick = {
            candidate = null
            busy = true
            message = R.string.updater_checking
            scope.launch {
                try {
                    candidate = updater.check()
                    message = if (candidate == null) R.string.updater_current_latest else null
                } catch (e: CancellationException) { throw e }
                catch (_: BadUpdate) { message = R.string.updater_bad_metadata }
                catch (_: JSONException) { message = R.string.updater_bad_metadata }
                catch (_: Exception) { message = R.string.updater_check_failed }
                finally { busy = false }
            }
        }) { Text(stringResource(R.string.updater_check)) }
        candidate?.let { next ->
            Text(stringResource(R.string.updater_available, next.name, Formatter.formatShortFileSize(context, next.size)),
                style = MaterialTheme.typography.bodyMedium)
            TextButton(enabled = !busy && pendingApk == null && active == null, onClick = {
                if (RecorderAccessibilityService.active.value != null) return@TextButton
                if (!context.packageManager.canRequestPackageInstalls()) {
                    try {
                        allowSource.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                    } catch (_: ActivityNotFoundException) { message = R.string.updater_source_denied }
                    catch (_: SecurityException) { message = R.string.updater_source_denied }
                    return@TextButton
                }
                busy = true
                message = R.string.updater_downloading
                scope.launch {
                    var held: File? = null
                    try {
                        val file = updater.download(next)
                        held = file
                        if (RecorderAccessibilityService.active.value != null) {
                            message = R.string.updater_recording
                            return@launch
                        }
                        val apk = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                        @Suppress("DEPRECATION") // Use Android's interactive installer; never install silently.
                        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE, apk)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            .putExtra(Intent.EXTRA_RETURN_RESULT, true)
                        pendingApk = file.absolutePath
                        install.launch(intent)
                        held = null // Installer result callback owns cleanup from here.
                        message = null
                    } catch (e: CancellationException) { throw e }
                    catch (_: BadUpdate) { message = R.string.updater_bad_apk }
                    catch (_: ActivityNotFoundException) { message = R.string.updater_not_installed }
                    catch (_: SecurityException) { message = R.string.updater_not_installed }
                    catch (_: Exception) { message = R.string.updater_download_failed }
                    finally {
                        if (held != null) {
                            held.delete()
                            pendingApk = null
                        }
                        busy = false
                    }
                }
            }) { Text(stringResource(R.string.updater_download)) }
            if (active != null) Text(stringResource(R.string.updater_recording), style = MaterialTheme.typography.bodySmall)
        }
        message?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
        if (message in setOf(R.string.updater_check_failed, R.string.updater_download_failed, R.string.updater_not_installed,
                R.string.updater_source_denied)) {
            TextButton(onClick = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$FORK_REPO/releases")))
                } catch (_: ActivityNotFoundException) { message = R.string.updater_no_browser }
            }) { Text(stringResource(R.string.updater_manual)) }
        }
    }
}
