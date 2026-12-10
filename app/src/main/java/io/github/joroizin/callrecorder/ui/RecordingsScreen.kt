package io.github.joroizin.callrecorder.ui

import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.joroizin.callrecorder.R
import io.github.joroizin.callrecorder.app
import io.github.joroizin.callrecorder.data.CallKind
import io.github.joroizin.callrecorder.data.Direction
import io.github.joroizin.callrecorder.data.Recording
import io.github.joroizin.callrecorder.data.Source
import io.github.joroizin.callrecorder.service.ActiveRecording
import io.github.joroizin.callrecorder.service.Notifications
import io.github.joroizin.callrecorder.service.RecorderAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingsScreen(status: SetupStatus, onStatusChanged: () -> Unit, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    val recordings by app.store.recordings.collectAsStateWithLifecycle()
    val settings by app.settings.flow.collectAsStateWithLifecycle()
    val active by RecorderAccessibilityService.active.collectAsStateWithLifecycle()

    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var expandedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingDelete by remember { mutableStateOf<Recording?>(null) }
    var pendingExport by remember { mutableStateOf<Recording?>(null) }

    val player = remember { PlayerController() }
    var playbackLoad by remember { mutableStateOf<Job?>(null) }
    val playRecording: (Recording) -> Unit = { recording ->
        playbackLoad?.cancel()
        if (!player.toggleCurrent(recording.id)) {
            playbackLoad = scope.launch {
                // Keep ownership in this coroutine even if the screen closes during provider I/O.
                var descriptor: android.os.ParcelFileDescriptor? = null
                try {
                    withContext(Dispatchers.IO) {
                        descriptor = runCatching { app.store.fileOf(recording)?.openForPlayback() }.getOrNull()
                    }
                    val opened = descriptor
                    if (opened != null) player.play(recording.id, opened)
                    else Toast.makeText(context, "Recording is unavailable", Toast.LENGTH_SHORT).show()
                } finally {
                    runCatching { descriptor?.close() }
                }
            }
        }
    }
    DisposableEffect(Unit) { onDispose { player.release() } }
    // A recording can disappear underneath the player when its retention period runs out.
    LaunchedEffect(recordings) {
        val playing = player.currentId
        if (playing != null && recordings.none { it.id == playing }) player.release()
    }
    LaunchedEffect(player.isPlaying) {
        while (player.isPlaying) {
            player.tick()
            delay(200)
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/mp4")
    ) { uri ->
        val recording = pendingExport
        pendingExport = null
        if (uri != null && recording != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri)!!.use { out ->
                            app.store.fileOf(recording)?.openInput()!!.use { it.copyTo(out) }
                        }
                    }.isSuccess
                }
                Toast.makeText(context, if (ok) "Copy saved" else "Could not save copy", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val filtered = remember(recordings, query) {
        val q = query.trim()
        if (q.isEmpty()) recordings
        else recordings.filter { it.title.contains(q, ignoreCase = true) || it.number?.contains(q) == true }
    }
    val grouped = remember(filtered) { filtered.groupBy { startOfDay(it.startedAt) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        val focus = remember { FocusRequester() }
                        LaunchedEffect(Unit) { focus.requestFocus() }
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Name or number") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                    } else {
                        Text("Call Recorder")
                    }
                },
                actions = {
                    if (searching) {
                        IconButton(onClick = { searching = false; query = "" }) {
                            Icon(painterResource(R.drawable.ic_close), contentDescription = "Close search")
                        }
                    } else {
                        if (recordings.isNotEmpty()) {
                            IconButton(onClick = { searching = true }) {
                                Icon(painterResource(R.drawable.ic_search), contentDescription = "Search")
                            }
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(painterResource(R.drawable.ic_settings), contentDescription = "Settings")
                        }
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize()) {
            active?.let { recording ->
                item(key = "active") {
                    ActiveBanner(recording, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
            }
            if (!status.ready || (!status.complete && !settings.hideSetupHints)) {
                item(key = "setup") {
                    SetupCard(
                        status = status,
                        onStatusChanged = onStatusChanged,
                        showCompleted = false,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        onDismiss = { app.settings.update { it.copy(hideSetupHints = true) } },
                    )
                }
            }
            if (filtered.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        when {
                            recordings.isNotEmpty() -> "No recordings match “${query.trim()}”."
                            !status.ready -> "Recordings will appear here once setup is finished."
                            !settings.recordPhoneCalls && !settings.recordVoipCalls ->
                                "Automatic recording is turned off in settings."
                            else -> "Ready. Your next call will be recorded automatically and appear here."
                        }
                    )
                }
            }
            grouped.forEach { (day, list) ->
                item(key = "day-$day") {
                    Text(
                        text = dayLabel(day),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
                    )
                }
                items(list, key = { it.id }) { recording ->
                    RecordingRow(
                        recording = recording,
                        expanded = expandedId == recording.id,
                        player = player,
                        onPlay = { playRecording(recording) },
                        onToggleExpanded = {
                            expandedId = if (expandedId == recording.id) null else recording.id
                        },
                        onShare = {
                            scope.launch {
                                val uri = withContext(Dispatchers.IO) {
                                    runCatching { app.store.fileOf(recording)?.shareUri() }.getOrNull()
                                }
                                if (uri != null) share(context, uri)
                                else Toast.makeText(context, "Recording is unavailable", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onExport = {
                            scope.launch {
                                val name = withContext(Dispatchers.IO) { app.store.fileOf(recording)?.displayName }
                                if (name != null) {
                                    pendingExport = recording
                                    exportLauncher.launch(name)
                                } else Toast.makeText(context, "Recording is unavailable", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onDelete = { pendingDelete = recording },
                    )
                }
            }
        }
    }

    pendingDelete?.let { recording ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete recording?") },
            text = { Text("The recording of ${recording.title} will be permanently deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    playbackLoad?.cancel()
                    if (player.currentId == recording.id) player.release()
                    pendingDelete = null
                    scope.launch {
                        val deleted = withContext(Dispatchers.IO) {
                            runCatching { app.store.delete(recording.id) }.getOrDefault(false)
                        }
                        if (!deleted) {
                            Toast.makeText(context, "Could not delete recording. Its entry was kept.", Toast.LENGTH_LONG).show()
                        }
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ActiveBanner(recording: ActiveRecording, modifier: Modifier = Modifier) {
    var elapsed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(recording) {
        while (true) {
            elapsed = System.currentTimeMillis() - recording.startedAt
            delay(500)
        }
    }
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (recording.kind == CallKind.VOIP) "Recording internet call" else "Recording call",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    formatDuration(elapsed) + "  ·  " + Notifications.qualityLabel(recording.highQuality),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            FilledTonalButton(onClick = { RecorderAccessibilityService.instance?.stopByUser() }) { Text("Stop") }
        }
    }
}

@Composable
private fun EmptyState(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
    )
}

@Composable
private fun RecordingRow(
    recording: Recording,
    expanded: Boolean,
    player: PlayerController,
    onPlay: () -> Unit,
    onToggleExpanded: () -> Unit,
    onShare: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val silent = recording.silencedPercent >= 50
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (expanded) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent)
    ) {
        ListItem(
            modifier = Modifier.clickable(onClick = onToggleExpanded),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = {
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(
                            when (recording.direction) {
                                Direction.INCOMING -> R.drawable.ic_call_in
                                Direction.OUTGOING -> R.drawable.ic_call_out
                                Direction.UNKNOWN -> R.drawable.ic_phone
                            }
                        ),
                        contentDescription = when (recording.direction) {
                            Direction.INCOMING -> "Incoming call"
                            Direction.OUTGOING -> "Outgoing call"
                            Direction.UNKNOWN -> "Call"
                        },
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                }
            },
            headlineContent = { Text(recording.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                val time = DateFormat.getTimeFormat(context).format(Date(recording.startedAt))
                val number = recording.number?.takeIf { recording.name != null }
                // Marks recordings taken from the call audio itself rather than the microphone.
                val direct = "High quality".takeIf { recording.source == Source.DIRECT }
                Text(
                    listOfNotNull(time, formatDuration(recording.durationMs), direct, number).joinToString("  ·  "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = {
                if (silent) {
                    Icon(
                        painterResource(R.drawable.ic_warning),
                        contentDescription = "Recording is silent",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            },
        )
        AnimatedVisibility(visible = expanded) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                if (silent) {
                    Text(
                        "Android silenced the microphone for ${recording.silencedPercent}% of this call, " +
                            "so there may be nothing to hear.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                PlayerBar(recording, player, onPlay)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onShare) {
                        Icon(painterResource(R.drawable.ic_share), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Share")
                    }
                    TextButton(onClick = onExport) {
                        Icon(painterResource(R.drawable.ic_save), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save copy")
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDelete) {
                        Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Delete")
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerBar(recording: Recording, player: PlayerController, onPlay: () -> Unit) {
    val isCurrent = player.currentId == recording.id
    val playing = isCurrent && player.isPlaying
    val duration = (if (isCurrent && player.durationMs > 0) player.durationMs.toLong() else recording.durationMs)
        .coerceAtLeast(1L)
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val position = when {
        dragging -> dragValue
        isCurrent -> player.positionMs.toFloat()
        else -> 0f
    }.coerceIn(0f, duration.toFloat())

    Row(verticalAlignment = Alignment.CenterVertically) {
        FilledIconButton(onClick = onPlay) {
            Icon(
                painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                contentDescription = if (playing) "Pause" else "Play",
            )
        }
        Spacer(Modifier.width(8.dp))
        Slider(
            value = position,
            valueRange = 0f..duration.toFloat(),
            enabled = isCurrent && player.durationMs > 0,
            onValueChange = {
                dragging = true
                dragValue = it
            },
            onValueChangeFinished = {
                player.seekTo(recording.id, dragValue.toInt())
                dragging = false
            },
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            "${formatDuration(position.toLong())} / ${formatDuration(duration)}",
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

private fun share(context: Context, uri: android.net.Uri) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("audio/mp4")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share recording"))
}

private fun formatDuration(ms: Long): String = DateUtils.formatElapsedTime(ms / 1000)

private fun startOfDay(time: Long): Long {
    val calendar = java.util.Calendar.getInstance()
    calendar.timeInMillis = time
    calendar.set(java.util.Calendar.HOUR_OF_DAY, 0)
    calendar.set(java.util.Calendar.MINUTE, 0)
    calendar.set(java.util.Calendar.SECOND, 0)
    calendar.set(java.util.Calendar.MILLISECOND, 0)
    return calendar.timeInMillis
}

private fun dayLabel(day: Long): String = when {
    DateUtils.isToday(day) -> "Today"
    DateUtils.isToday(day + DateUtils.DAY_IN_MILLIS) -> "Yesterday"
    else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.FULL).format(Date(day))
}
