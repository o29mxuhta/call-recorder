package io.github.joroizin.callrecorder.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.joroizin.callrecorder.R
import io.github.joroizin.callrecorder.app
import io.github.joroizin.callrecorder.data.Boost
import io.github.joroizin.callrecorder.data.DiagLog
import io.github.joroizin.callrecorder.data.Retention

@OptIn(ExperimentalMaterial3Api::class)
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_back), contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp)
        ) {
            SectionTitle("Record automatically")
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
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenVoipApps)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 16.dp)) {
                        Text("Choose apps", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Pick which apps' internet calls are recorded.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val off = settings.voipDisabledApps.size
                    Text(
                        if (off == 0) "All apps" else "$off off",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            SectionTitle("Sound")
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

            SectionTitle("Recording quality")
            Text(
                "Call Recorder can record a call in two ways. It always works in standard quality; high quality " +
                    "is an optional upgrade.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
            QualityExplainer(Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(4.dp))
            SwitchRow(
                title = "High quality recording",
                description = "Record phone calls and internet calls in high quality whenever Shizuku is " +
                    "running. A call is still recorded in standard quality when it is not.",
                checked = settings.directCapture,
            ) { v -> store.update { it.copy(directCapture = v) } }
            if (settings.directCapture) {
                HighQualitySetupCard(Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                SwitchRow(
                    title = "Keep the two sides separate",
                    description = "Saves high quality recordings in stereo: you on the left, the other person " +
                        "on the right. Off mixes both into one channel, which sounds right on every player.",
                    checked = settings.separateChannels,
                ) { v -> store.update { it.copy(separateChannels = v) } }
            }

            SectionTitle("Storage")
            val pickFolder = rememberFolderPicker()
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClick = pickFolder)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 16.dp)) {
                    Text("Recordings folder", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        treeLabel(settings.recordingsTree) ?: "Private app storage",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("Change", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
            }
            if (settings.recordingsTree != null) {
                TextButton(
                    onClick = { store.setRecordingsFolder(null) },
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) { Text("Use private storage for new recordings") }
            }
            RetentionRow(
                current = settings.retention,
                startTimes = recordings.map { it.startedAt },
            ) { choice ->
                store.update { it.copy(retention = choice) }
                app.requestRetentionPurge()
            }

            SectionTitle("Setup")
            SetupCard(
                status = status,
                onStatusChanged = onStatusChanged,
                showCompleted = true,
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            SectionTitle(stringResource(R.string.updater_title))
            ForkUpdateSettings()

            SectionTitle("Privacy")
            Text(
                "Recordings are private by default. A folder you choose may be on removable " +
                    "storage or managed by a cloud provider that can sync its contents. The app contacts GitHub only when you " +
                    "check for or download an update. It does not send recordings or call details. Private storage " +
                    "is excluded from cloud backup. " +
                    "Uninstalling deletes recordings in private storage, not recordings in a folder " +
                    "you chose.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            SectionTitle("Troubleshooting")
            Text(
                "In standard quality, use the speakerphone for the clearest recording of the other person; " +
                    "Bluetooth and wired headsets keep their voice out of the phone's microphone entirely. " +
                    "High quality recording does not have this limit.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Text(
                "Diagnostic log",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenDiagnostics)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            )
        }
    }
}

private val BITRATES = listOf(32, 64, 128)

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun SwitchRow(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceRow(
    title: String,
    description: String,
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, label ->
                SegmentedButton(
                    selected = index == selected,
                    onClick = { onSelect(index) },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    icon = {},
                ) { Text(label, maxLines = 1) }
            }
        }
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

    Row(
        Modifier
            .fillMaxWidth()
            .clickable { choosing = true }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text("Keep recordings for", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (current.days == null) "Recordings are kept until you delete them."
                else "Older recordings are deleted automatically. Copies you saved or shared elsewhere " +
                    "are not affected.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            current.label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf(DiagLog.read()) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Diagnostic log") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_back), contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Call Recorder log", text))
                        Toast.makeText(context, "Log copied", Toast.LENGTH_SHORT).show()
                    }) { Text("Copy") }
                    TextButton(onClick = {
                        DiagLog.clear()
                        text = ""
                    }) { Text("Clear") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Text(
                "Technical events only: audio modes, call states and recorder results. " +
                    "No phone numbers or names.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            HorizontalDivider()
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
