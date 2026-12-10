package io.github.joroizin.callrecorder.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How hard the recorder may amplify quiet audio (the other party is only heard acoustically). */
enum class Boost(val label: String, val maxGainDb: Float) {
    OFF("Off", 0f),
    LOW("Low", 15f),
    MEDIUM("Medium", 30f),
    HIGH("High", 42f),
}

/** How long a recording is kept before it is deleted automatically. */
enum class Retention(val label: String, val days: Int?) {
    DAY_1("1 day", 1),
    DAYS_3("3 days", 3),
    DAYS_7("7 days", 7),
    DAYS_30("30 days", 30),
    DAYS_90("90 days", 90),
    MONTHS_6("6 months", 180),
    YEAR_1("1 year", 365),
    YEARS_2("2 years", 730),
    FOREVER("Forever", null);

    /** Recordings that started before this moment have expired; null when nothing ever does. */
    fun cutoff(now: Long): Long? = days?.let { now - it * DAY_MS }

    private companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}

data class AppSettings(
    val recordPhoneCalls: Boolean = true,
    val recordVoipCalls: Boolean = false,
    val boost: Boost = Boost.MEDIUM,
    val maximizeCallVolume: Boolean = false,
    val bitrateKbps: Int = 64,
    val retention: Retention = Retention.DAYS_90,
    /** Also capture phone calls from the call audio itself, through Shizuku, when it is running. */
    val directCapture: Boolean = false,
    /** Direct captures only: keep the two sides apart as a stereo file instead of mixing them. */
    val separateChannels: Boolean = false,
    /** The user chose "Not now" for the optional setup items on the home screen. */
    val hideSetupHints: Boolean = false,
    /** Tree URI of the folder new recordings are saved to; null keeps them in private storage. */
    val recordingsTree: String? = null,
    /** Folders used before the current one. Their grants are still held, so recordings made
     *  there stay reachable after switching folders. */
    val recordingsPastTrees: Set<String> = emptySet(),
    /** Internet calls from these apps are not recorded. Empty: every app's calls are recorded. */
    val voipDisabledApps: Set<String> = emptySet(),
    /** Apps that have been seen making an internet call, listed in Settings for selection. */
    val voipSeenApps: Set<String> = emptySet(),
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<AppSettings> = _flow

    private fun load(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            recordPhoneCalls = prefs.getBoolean("recordPhoneCalls", d.recordPhoneCalls),
            recordVoipCalls = prefs.getBoolean("recordVoipCalls", d.recordVoipCalls),
            boost = Boost.entries.firstOrNull { it.name == prefs.getString("boost", null) } ?: d.boost,
            maximizeCallVolume = prefs.getBoolean("maximizeCallVolume", d.maximizeCallVolume),
            bitrateKbps = prefs.getInt("bitrateKbps", d.bitrateKbps),
            retention = Retention.entries.firstOrNull { it.name == prefs.getString("retention", null) }
                ?: d.retention,
            directCapture = prefs.getBoolean("directCapture", d.directCapture),
            separateChannels = prefs.getBoolean("separateChannels", d.separateChannels),
            hideSetupHints = prefs.getBoolean("hideSetupHints", d.hideSetupHints),
            recordingsTree = prefs.getString("recordingsTree", null),
            recordingsPastTrees = prefs.getStringSet("recordingsPastTrees", null)?.toSet() ?: d.recordingsPastTrees,
            voipDisabledApps = prefs.getStringSet("voipDisabledApps", null)?.toSet() ?: d.voipDisabledApps,
            voipSeenApps = prefs.getStringSet("voipSeenApps", null)?.toSet() ?: d.voipSeenApps,
        )
    }

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val v = transform(_flow.value)
        prefs.edit()
            .putBoolean("recordPhoneCalls", v.recordPhoneCalls)
            .putBoolean("recordVoipCalls", v.recordVoipCalls)
            .putString("boost", v.boost.name)
            .putBoolean("maximizeCallVolume", v.maximizeCallVolume)
            .putInt("bitrateKbps", v.bitrateKbps)
            .putString("retention", v.retention.name)
            .putBoolean("directCapture", v.directCapture)
            .putBoolean("separateChannels", v.separateChannels)
            .putBoolean("hideSetupHints", v.hideSetupHints)
            .putString("recordingsTree", v.recordingsTree)
            .putStringSet("recordingsPastTrees", v.recordingsPastTrees)
            .putStringSet("voipDisabledApps", v.voipDisabledApps)
            .putStringSet("voipSeenApps", v.voipSeenApps)
            .apply()
        _flow.value = v
    }

    /** Keep grants for files already saved there when switching folders or returning to private. */
    fun setRecordingsFolder(tree: String?) = update { current ->
        val old = current.recordingsTree
        current.copy(
            recordingsTree = tree,
            recordingsPastTrees = if (old != null && old != tree) current.recordingsPastTrees + old
            else current.recordingsPastTrees,
        )
    }

    /** Remembers an app that made an internet call so Settings can offer it for selection. */
    fun addVoipSeenApp(packageName: String) {
        if (packageName.isBlank() || packageName in _flow.value.voipSeenApps) return
        update { it.copy(voipSeenApps = it.voipSeenApps + packageName) }
    }

    /** Turns internet-call recording for one app on or off. */
    fun setVoipAppEnabled(packageName: String, enabled: Boolean) {
        update {
            it.copy(
                voipDisabledApps =
                    if (enabled) it.voipDisabledApps - packageName else it.voipDisabledApps + packageName,
            )
        }
    }
}
