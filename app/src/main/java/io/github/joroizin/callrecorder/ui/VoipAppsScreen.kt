package io.github.joroizin.callrecorder.ui

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.joroizin.callrecorder.R
import io.github.joroizin.callrecorder.app

/** Well-known internet-calling apps, offered for selection when installed. */
private val KNOWN_VOIP_APPS = linkedMapOf(
    "com.whatsapp" to "WhatsApp",
    "com.whatsapp.w4b" to "WhatsApp Business",
    "org.thoughtcrime.securesms" to "Signal",
    "org.telegram.messenger" to "Telegram",
    "org.telegram.messenger.web" to "Telegram",
    "com.facebook.orca" to "Messenger",
    "com.instagram.android" to "Instagram",
    "com.viber.voip" to "Viber",
    "jp.naver.line.android" to "LINE",
    "com.tencent.mm" to "WeChat",
    "com.discord" to "Discord",
    "com.skype.raider" to "Skype",
    "com.google.android.apps.meetings" to "Google Meet",
    "us.zoom.videomeetings" to "Zoom",
    "com.microsoft.teams" to "Microsoft Teams",
    "com.Slack" to "Slack",
)

private val PHONE_PERMISSIONS = listOf(
    // Any app that carries a call (also a browser page) is allowed to record audio.
    "android.permission.RECORD_AUDIO",
    "android.permission.READ_PHONE_STATE",
    "android.permission.CALL_PHONE",
    "android.permission.READ_CALL_LOG",
    "android.permission.ANSWER_PHONE_CALLS",
    "android.permission.READ_PHONE_NUMBERS",
)

/** Whether the app has been granted a permission a calling app needs: the microphone or the Phone group. */
fun hasPhonePermission(pm: PackageManager, pkg: String): Boolean =
    PHONE_PERMISSIONS.any { pm.checkPermission(it, pkg) == PackageManager.PERMISSION_GRANTED }

private data class VoipAppEntry(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap?,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoipAppsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = context.app.settings
    val settings by store.flow.collectAsStateWithLifecycle()
    // Rebuilt when a new app has been seen making a call while this screen is open.
    val entries = remember(settings.voipSeenApps) { loadVoipApps(context, settings.voipSeenApps) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Internet calls: choose apps") },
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
            Text(
                "Calls from apps you turn off are not recorded. An app that is not listed is " +
                    "recorded. Only apps that have the Phone permission are listed: installed " +
                    "calling apps, and any other app after its first internet call.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            )
            if (entries.isEmpty()) {
                Text(
                    "No calling apps found yet.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                )
            }
            entries.forEach { entry ->
                VoipAppRow(
                    entry = entry,
                    enabled = entry.packageName !in settings.voipDisabledApps,
                ) { enabled -> store.setVoipAppEnabled(entry.packageName, enabled) }
            }
        }
    }
}

@Composable
private fun VoipAppRow(entry: VoipAppEntry, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!enabled) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entry.icon != null) {
            Image(entry.icon, contentDescription = null, modifier = Modifier.size(40.dp))
        } else {
            Spacer(Modifier.size(40.dp))
        }
        Column(Modifier.weight(1f).padding(start = 16.dp, end = 16.dp)) {
            Text(entry.label, style = MaterialTheme.typography.bodyLarge)
            Text(
                entry.packageName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = enabled, onCheckedChange = onChange)
    }
}

/**
 * The installed known calling apps, plus every app the service has seen making an internet call.
 * Apps seen but not visible to the package manager (not in the manifest's <queries>) still get a
 * working switch; they are shown by their package name and without an icon.
 */
private fun loadVoipApps(context: Context, seenApps: Set<String>): List<VoipAppEntry> {
    val pm = context.packageManager
    val entries = LinkedHashMap<String, VoipAppEntry>()
    for ((pkg, fallback) in KNOWN_VOIP_APPS) {
        if (!hasPhonePermission(pm, pkg)) continue
        try {
            val info = pm.getApplicationInfo(pkg, 0)
            entries[pkg] = VoipAppEntry(
                packageName = pkg,
                label = pm.getApplicationLabel(info).toString().ifBlank { fallback },
                icon = runCatching { pm.getApplicationIcon(info).toBitmap(120, 120).asImageBitmap() }.getOrNull(),
            )
        } catch (_: PackageManager.NameNotFoundException) {
            // Not installed.
        }
    }
    for (pkg in seenApps.sorted()) {
        if (pkg in entries || !hasPhonePermission(pm, pkg)) continue
        val label = try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().ifBlank { pkg }
        } catch (_: PackageManager.NameNotFoundException) {
            pkg
        }
        entries[pkg] = VoipAppEntry(
            packageName = pkg,
            label = label,
            icon = runCatching { pm.getApplicationIcon(pkg).toBitmap(120, 120).asImageBitmap() }.getOrNull(),
        )
    }
    return entries.values.sortedBy { it.label.lowercase() }
}
