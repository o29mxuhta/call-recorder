package io.github.joroizin.callrecorder

import android.app.Application
import android.content.Context
import io.github.joroizin.callrecorder.data.DiagLog
import io.github.joroizin.callrecorder.data.RecordingStore
import io.github.joroizin.callrecorder.data.SettingsStore
import io.github.joroizin.callrecorder.service.Notifications
import io.github.joroizin.callrecorder.service.ShizukuAccess

class App : Application() {
    lateinit var settings: SettingsStore
        private set
    lateinit var store: RecordingStore
        private set

    override fun onCreate() {
        super.onCreate()
        DiagLog.init(this)
        settings = SettingsStore(this)
        store = RecordingStore(this) { settings.flow.value.recordingsDir }
        // The process has just started, so nothing can be recording: any row still marked
        // in-progress belongs to a recording that was cut off (crash / reboot) and is unplayable.
        store.removeUnfinished()
        purgeExpired()
        Notifications.createChannels(this)
        ShizukuAccess.init()
    }

    /**
     * Deletes recordings older than the retention setting. Cheap when nothing has expired, so it
     * is simply called whenever that might have changed: on start, after every recording, a few
     * times a day while the service runs, and when the user opens the app or changes the setting.
     */
    fun purgeExpired() {
        val cutoff = settings.flow.value.retention.cutoff(System.currentTimeMillis()) ?: return
        val deleted = store.deleteOlderThan(cutoff)
        if (deleted > 0) DiagLog.log("retention: deleted $deleted expired recording(s)")
    }
}

val Context.app: App get() = applicationContext as App
