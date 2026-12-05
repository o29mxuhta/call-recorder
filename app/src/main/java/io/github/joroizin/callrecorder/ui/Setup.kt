package io.github.joroizin.callrecorder.ui

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.joroizin.callrecorder.R
import io.github.joroizin.callrecorder.app
import io.github.joroizin.callrecorder.service.RecorderAccessibilityService

data class SetupStatus(
    val microphone: Boolean,
    val accessibility: Boolean,
    val callDetails: Boolean,
    val notifications: Boolean,
    /** All-files access, needed to write into a folder outside the app. */
    val storage: Boolean = true,
    /** A recordings folder has been chosen. */
    val folder: Boolean = true,
) {
    /** Enough to record calls at all. */
    val ready: Boolean get() = microphone && accessibility
    val complete: Boolean get() = ready && callDetails && notifications && storage && folder
}

private val CALL_DETAIL_PERMISSIONS = arrayOf(
    Manifest.permission.READ_PHONE_STATE,
    Manifest.permission.READ_CALL_LOG,
    Manifest.permission.READ_CONTACTS,
)

fun readSetupStatus(context: Context): SetupStatus {
    fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    return SetupStatus(
        microphone = granted(Manifest.permission.RECORD_AUDIO),
        accessibility = isAccessibilityServiceEnabled(context),
        callDetails = CALL_DETAIL_PERMISSIONS.all(::granted),
        notifications = granted(Manifest.permission.POST_NOTIFICATIONS),
        storage = Environment.isExternalStorageManager(),
        folder = context.app.settings.flow.value.recordingsDir != null,
    )
}

private fun isAccessibilityServiceEnabled(context: Context): Boolean {
    val me = ComponentName(context, RecorderAccessibilityService::class.java)
    val enabled = Settings.Secure.getString(
        context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ) ?: return false
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun openAppSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    )
}

/** Turns the tree URI from the folder picker into a file path, e.g. primary:Recordings -> /storage/emulated/0/Recordings. */
fun treeUriToPath(uri: Uri): String? {
    val id = runCatching { android.provider.DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
    val volume = id.substringBefore(':')
    val rest = id.substringAfter(':', "")
    val root = if (volume == "primary") "/storage/emulated/0" else "/storage/$volume"
    return if (rest.isEmpty()) root else "$root/$rest"
}

private fun openAllFilesAccess(context: Context) {
    val own = Uri.fromParts("package", context.packageName, null)
    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, own)
    runCatching { context.startActivity(intent) }.onFailure {
        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }
}

/** Returns a function that opens the folder picker and saves the chosen folder as the recordings folder. */
@Composable
fun rememberFolderPicker(onChosen: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val path = uri?.let(::treeUriToPath)
        if (path != null) {
            context.app.settings.update { it.copy(recordingsDir = path) }
            onChosen()
        }
    }
    return { launcher.launch(null) }
}

/**
 * The setup checklist. With [showCompleted] it lists every item (settings screen); without it,
 * only what still needs attention (home screen).
 */
@Composable
fun SetupCard(
    status: SetupStatus,
    onStatusChanged: () -> Unit,
    showCompleted: Boolean,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var requestedAt by remember { mutableLongStateOf(0L) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // If Android answered "denied" instantly it never showed a dialog (the user chose
        // "don't allow" before), so the only way forward is the app's settings page.
        val instantDenial = result.values.any { !it } && SystemClock.elapsedRealtime() - requestedAt < 350
        if (instantDenial) openAppSettings(context)
        RecorderAccessibilityService.instance?.refreshCallbacks()
        onStatusChanged()
    }
    val pickFolder = rememberFolderPicker(onStatusChanged)
    val request = { permissions: Array<String> ->
        requestedAt = SystemClock.elapsedRealtime()
        launcher.launch(permissions)
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (status.ready) MaterialTheme.colorScheme.surfaceContainerHigh
            else MaterialTheme.colorScheme.errorContainer
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(
                text = when {
                    !status.ready -> "Finish setup to start recording"
                    !status.complete -> "Optional setup"
                    else -> "Setup complete"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            if (showCompleted || !status.microphone) {
                SetupRow(
                    done = status.microphone,
                    required = true,
                    title = "Microphone",
                    description = "Required. Calls are recorded through the phone's microphone. " +
                        "Choose “While using the app” — “Only this time” stops working as soon as you leave.",
                    action = "Allow",
                    onAction = { request(arrayOf(Manifest.permission.RECORD_AUDIO)) },
                )
            }
            if (showCompleted || !status.accessibility) {
                SetupRow(
                    done = status.accessibility,
                    required = true,
                    title = "Accessibility service",
                    description = "Required. Android blocks the microphone during calls for every app " +
                        "except accessibility services. Find “Call Recorder” in the list and turn it on. " +
                        "The service is declared without screen access: it cannot read or control anything.",
                    action = "Open settings",
                    onAction = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    note = "If the switch is greyed out (“restricted setting”): open App info, tap ⋮ in the " +
                        "top corner, choose “Allow restricted settings”, then try again.",
                    secondaryAction = "App info",
                    onSecondaryAction = { openAppSettings(context) },
                )
            }
            if (showCompleted || !status.callDetails) {
                SetupRow(
                    done = status.callDetails,
                    required = false,
                    title = "Call details",
                    description = "Optional. Phone state, call log and contacts are used to label each " +
                        "recording with the number, name and direction of the call.",
                    action = "Allow",
                    onAction = { request(CALL_DETAIL_PERMISSIONS) },
                )
            }
            if (showCompleted || !status.notifications) {
                SetupRow(
                    done = status.notifications,
                    required = false,
                    title = "Notifications",
                    description = "Optional. Shows a notification with a stop button while recording, " +
                        "and warns you if a call could not be recorded.",
                    action = "Allow",
                    onAction = { request(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) },
                )
            }
            if (showCompleted || !status.storage) {
                SetupRow(
                    done = status.storage,
                    required = false,
                    title = "Storage access",
                    description = "Optional. Lets recordings be saved in a folder you can open from other " +
                        "apps and from a computer. Turn on “Allow access to manage all files”. " +
                        "Until then recordings stay in the app's private storage.",
                    action = "Allow",
                    onAction = { openAllFilesAccess(context) },
                )
            }
            if (showCompleted || !status.folder) {
                SetupRow(
                    done = status.folder,
                    required = false,
                    title = "Recordings folder",
                    description = "Optional. Choose where new recordings are saved" +
                        (context.app.settings.flow.value.recordingsDir?.let { " (now: $it)" } ?: "") + ".",
                    action = "Choose folder",
                    onAction = pickFolder,
                )
            }
            if (onDismiss != null && status.ready && !status.complete) {
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Not now") }
            }
        }
    }
}

@Composable
private fun SetupRow(
    done: Boolean,
    required: Boolean,
    title: String,
    description: String,
    action: String,
    onAction: () -> Unit,
    note: String? = null,
    secondaryAction: String? = null,
    onSecondaryAction: () -> Unit = {},
) {
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 2.dp).size(20.dp), contentAlignment = Alignment.Center) {
            when {
                done -> Icon(
                    painterResource(R.drawable.ic_check),
                    contentDescription = "Done",
                    tint = MaterialTheme.colorScheme.primary,
                )
                required -> Icon(
                    painterResource(R.drawable.ic_warning),
                    contentDescription = "Required",
                    tint = MaterialTheme.colorScheme.error,
                )
                else -> Box(
                    Modifier.size(16.dp).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(description, style = MaterialTheme.typography.bodySmall)
            if (!done) {
                if (note != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(note, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = onAction) { Text(action) }
                    if (secondaryAction != null) {
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = onSecondaryAction) { Text(secondaryAction) }
                    }
                }
            }
        }
    }
}
