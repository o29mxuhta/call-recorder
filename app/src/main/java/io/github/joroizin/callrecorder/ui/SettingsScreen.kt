package io.github.joroizin.callrecorder.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.joroizin.callrecorder.R
import io.github.joroizin.callrecorder.app
import io.github.joroizin.callrecorder.data.Boost
import io.github.joroizin.callrecorder.data.DiagLog
import io.github.joroizin.callrecorder.data.Retention
import io.github.joroizin.callrecorder.service.AppCallAccess

@Composable
fun SettingsScreen(
    status: SetupStatus,
    onStatusChanged: () -> Unit,
    onBack: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenVoipApps: () -> Unit = {},
) {
    val app = LocalContext.current.app
    val store = app.settings
    val settings by store.flow.collectAsStateWithLifecycle()
    val recordings by app.store.recordings.collectAsStateWithLifecycle()

    Scaffold(topBar = { ScreenTopBar("Settings", onBack) }) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp)
        ) {
            SectionLabel("Record automatically")
            GroupCard {
                SwitchRow(
                    title = "Phone calls",
                    description = "Start when a call connects, stop when it ends.",
                    checked = settings.recordPhoneCalls,
                ) { v -> store.update { it.copy(recordPhoneCalls = v) } }
                SwitchRow(
                    title = "Internet calls",
                    description = "WhatsApp, Telegram, Signal and similar. Detected by the phone's audio mode, " +
                        "so anything that opens a voice-call audio session is recorded, including video meetings.",
                    checked = settings.recordVoipCalls,
                ) { v -> store.update { it.copy(recordVoipCalls = v) } }
                if (settings.recordVoipCalls) {
                    val off = settings.voipDisabledApps.size
                    ValueRow(
                        title = "Choose apps",
                        description = "Pick which apps' internet calls are recorded.",
                        value = if (off == 0) "All apps" else "$off off",
                        onClick = onOpenVoipApps,
                    )
                    AppCallNamesRow()
                }
            }

            SectionLabel("Sound")
            GroupCard {
                ChoiceRow(
                    title = "Volume boost",
                    description = "In standard quality the other person is picked up through the microphone and is " +
                        "much quieter than you. Boost raises quiet speech automatically; higher levels also " +
                        "raise background noise.",
                    options = Boost.entries.map { it.label },
                    selected = settings.boost.ordinal,
                ) { i -> store.update { it.copy(boost = Boost.entries[i]) } }
                SwitchRow(
                    title = "Maximize call volume while recording",
                    description = "Standard quality only. Turns the earpiece up for the duration of the call so the " +
                        "other person is captured more clearly, then restores your volume.",
                    checked = settings.maximizeCallVolume,
                ) { v -> store.update { it.copy(maximizeCallVolume = v) } }
                ChoiceRow(
                    title = "Audio quality",
                    description = "AAC bitrate. 64 kbps is plenty for speech (about 30 MB per hour).",
                    options = BITRATES.map { "$it kbps" },
                    selected = BITRATES.indexOf(settings.bitrateKbps).coerceAtLeast(0),
                ) { i -> store.update { it.copy(bitrateKbps = BITRATES[i]) } }
            }

            SectionLabel("Recording quality")
            SectionText(
                "Myna can record a call in two ways. It always works in standard quality; high quality " +
                    "is an optional upgrade.",
                Modifier.padding(bottom = 12.dp),
            )
            QualityExplainer(Modifier.padding(horizontal = CARD_MARGIN))
            Spacer(Modifier.height(12.dp))
            GroupCard {
                SwitchRow(
                    title = "High quality recording",
                    description = "Record phone calls and internet calls in high quality whenever Shizuku is " +
                        "running. A call is still recorded in standard quality when it is not.",
                    checked = settings.directCapture,
                ) { v -> store.update { it.copy(directCapture = v) } }
                if (settings.directCapture) {
                    SwitchRow(
                        title = "Keep the two sides separate",
                        description = "Saves high quality recordings in stereo: you on the left, the other person " +
                            "on the right. Off mixes both into one channel, which sounds right on every player.",
                        checked = settings.separateChannels,
                    ) { v -> store.update { it.copy(separateChannels = v) } }
                }
            }
            if (settings.directCapture) {
                HighQualitySetupCard(Modifier.padding(start = CARD_MARGIN, end = CARD_MARGIN, top = 12.dp))
            }

            SectionLabel("Storage")
            val pickFolder = rememberFolderPicker()
            GroupCard {
                ValueRow(
                    title = "Recordings folder",
                    description = treeLabel(settings.recordingsTree) ?: "Private app storage",
                    value = "Change",
                    onClick = pickFolder,
                )
                if (settings.recordingsTree != null) {
                    TextButton(
                        onClick = { store.setRecordingsFolder(null) },
                        modifier = Modifier.padding(horizontal = 4.dp),
                    ) { Text("Use private storage for new recordings", color = appColors.accentText) }
                }
                RetentionRow(
                    current = settings.retention,
                    startTimes = recordings.map { it.startedAt },
                ) { choice ->
                    store.update { it.copy(retention = choice) }
                    app.requestRetentionPurge()
                }
            }

            SectionLabel("Setup")
            SetupCard(
                status = status,
                onStatusChanged = onStatusChanged,
                showCompleted = true,
                modifier = Modifier.padding(horizontal = CARD_MARGIN),
            )

            SectionLabel(stringResource(R.string.updater_title))
            GroupCard { ForkUpdateSettings() }

            SectionLabel("Privacy")
            SectionText(
                "Recordings are private by default. A folder you choose may be on removable " +
                    "storage or managed by a cloud provider that can sync its contents. The app contacts GitHub " +
                    "only when you check for or download an update, and sends no recordings or call details. " +
                    "Its private storage is excluded from cloud backup. " +
                    "Uninstalling deletes recordings in private storage, not recordings in a folder " +
                    "you chose.",
            )

            SectionLabel("Troubleshooting")
            SectionText(
                "In standard quality, use the speakerphone for the clearest recording of the other person; " +
                    "Bluetooth and wired headsets keep their voice out of the phone's microphone entirely. " +
                    "High quality recording does not have this limit.",
                Modifier.padding(bottom = 12.dp),
            )
            GroupCard {
                ValueRow(
                    title = "Diagnostic log",
                    description = "Technical events only. No phone numbers or names.",
                    value = "Open",
                    onClick = onOpenDiagnostics,
                )
            }
        }
    }
}

private val BITRATES = listOf(32, 64, 128)

/**
 * "Names for internet calls". The switch shows whether it works, not only what was chosen: if
 * Android has taken the access back, it reads off and can be turned on again. Why it could not
 * be turned on is said in the row itself.
 */
@Composable
private fun AppCallNamesRow() {
    val context = LocalContext.current
    val settings by context.app.settings.flow.collectAsStateWithLifecycle()
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose { }
    }
    val on = remember(settings.appCallNames, resumes) { AppCallAccess.working(context) }
    var problem by remember { mutableStateOf<String?>(null) }
    SwitchRow(
        title = "Names for internet calls",
        description = problem
            ?: "Label a WhatsApp-style call with the name, number and direction that Android has for it. " +
            "For apps that hand their calls to Android. Turning this on needs Shizuku to be running, once.",
        checked = on,
    ) { v ->
        problem = null
        if (v) AppCallAccess.turnOn(context) { problem = it } else AppCallAccess.turnOff(context)
    }
}

/**
 * Shortening the period deletes recordings on the spot, so that choice is confirmed first with
 * the number of recordings it is about to remove.
 */
@Composable
private fun RetentionRow(current: Retention, startTimes: List<Long>, onChange: (Retention) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Retention?>(null) }

    fun expiring(option: Retention): Int {
        val cutoff = option.cutoff(System.currentTimeMillis()) ?: return 0
        return startTimes.count { it < cutoff }
    }

    ValueRow(
        title = "Keep recordings for",
        description = if (current.days == null) "Recordings are kept until you delete them."
        else "Older recordings are deleted automatically. Copies you saved or shared elsewhere " +
            "are not affected.",
        value = current.label,
        onClick = { choosing = true },
    )

    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Keep recordings for") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Retention.entries.forEach { option ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = option == current,
                                    role = Role.RadioButton,
                                    onClick = {
                                        choosing = false
                                        when {
                                            option == current -> Unit
                                            expiring(option) > 0 -> pending = option
                                            else -> onChange(option)
                                        }
                                    },
                                )
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == current, onClick = null)
                            Text(
                                option.label,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(start = 16.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("Cancel") } },
        )
    }

    pending?.let { option ->
        val count = expiring(option)
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(if (count == 1) "Delete 1 recording?" else "Delete $count recordings?") },
            text = {
                Text(
                    (if (count == 1) "1 recording is" else "$count recordings are") +
                        " older than ${option.label} and will be permanently deleted now. " +
                        "Copies you saved or shared elsewhere are not affected."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    onChange(option)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}

@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf(DiagLog.read()) }
    Scaffold(
        topBar = {
            ScreenTopBar("Diagnostic log", onBack) {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Myna log", text))
                    Toast.makeText(context, "Log copied", Toast.LENGTH_SHORT).show()
                }) { Text("Copy", color = appColors.accentText) }
                TextButton(onClick = {
                    DiagLog.clear()
                    text = ""
                }) { Text("Clear", color = appColors.accentText) }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SectionText(
                "Technical events only: audio modes, call states and recorder results. " +
                    "No phone numbers or names.",
                Modifier.padding(bottom = 12.dp),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                text = text.ifEmpty { "Nothing logged yet." },
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                softWrap = false,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState())
                    .padding(16.dp),
            )
        }
    }
}
