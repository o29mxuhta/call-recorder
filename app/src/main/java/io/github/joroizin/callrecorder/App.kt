package io.github.joroizin.callrecorder

import android.app.Application
import android.content.Context
import io.github.joroizin.callrecorder.data.DiagLog
import io.github.joroizin.callrecorder.data.RecordingStore
import io.github.joroizin.callrecorder.data.SettingsStore
import io.github.joroizin.callrecorder.service.Notifications
import io.github.joroizin.callrecorder.service.ShizukuAccess
import java.util.concurrent.Executors

class App : Application() {
    lateinit var settings: SettingsStore
        private set
    lateinit var store: RecordingStore
        private set

    private val storageWorker = Executors.newSingleThreadExecutor()

    override fun onCreate() {
        super.onCreate()
        DiagLog.init(this)
        settings = SettingsStore(this)
        store = RecordingStore(
            this,
            { settings.flow.value.recordingsTree },
            { settings.flow.value.recordingsPastTrees },
            storageWorker,
        )
        storageWorker.execute {
            runCatching { store.removeUnfinished() }.onFailure { DiagLog.log("unfinished recording cleanup failed: $it") }
            purgeExpired()
        }
        Notifications.createChannels(this)
        ShizukuAccess.init()
    }

    fun requestRetentionPurge() {
        storageWorker.execute { purgeExpired() }
    }

    /**
     * Deletes recordings older than the retention setting. Cheap when nothing has expired, so it
     * is simply called whenever that might have changed: on start, after every recording, a few
     * times a day while the service runs, and when the user opens the app or changes the setting.
     */
    private fun purgeExpired() {
        val cutoff = settings.flow.value.retention.cutoff(System.currentTimeMillis()) ?: return
        runCatching { store.deleteOlderThan(cutoff) }
            .onSuccess { if (it > 0) DiagLog.log("retention: deleted $it expired recording(s)") }
            .onFailure { DiagLog.log("retention purge failed: $it") }
    }
}

val Context.app: App get() = applicationContext as App
