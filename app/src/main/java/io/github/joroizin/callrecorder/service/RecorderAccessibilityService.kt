package io.github.joroizin.callrecorder.service

import io.github.joroizin.callrecorder.ui.hasPhonePermission
import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.accessibility.AccessibilityEvent
import io.github.joroizin.callrecorder.app
import io.github.joroizin.callrecorder.audio.CallRecorder
import io.github.joroizin.callrecorder.audio.DirectRecorder
import io.github.joroizin.callrecorder.audio.chooseRecording
import io.github.joroizin.callrecorder.data.AppSettings
import io.github.joroizin.callrecorder.data.Boost
import io.github.joroizin.callrecorder.data.CallKind
import io.github.joroizin.callrecorder.data.DiagLog
import io.github.joroizin.callrecorder.data.Source
import io.github.joroizin.callrecorder.shell.CaptureStream
import io.github.joroizin.callrecorder.shell.IShellCapture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

data class ActiveRecording(
    val kind: CallKind,
    val startedAt: Long,
    /** True while the call audio itself is being captured, false while only the microphone is. */
    val highQuality: Boolean = false,
)

/**
 * The recorder. It is an accessibility service for one reason only: while a call is active,
 * Android silences microphone capture for every normal app, but exempts an enabled accessibility
 * service that is in a foreground(-service) process state and captures with VOICE_RECOGNITION.
 *
 * The only accessibility events it receives are window-state changes: the package name of the
 * app that moves to the foreground, never any content. That tells it which app is making an
 * internet call, so the user can choose per app whether such calls are recorded. Everything else
 * it watches is the telephony call state and the audio mode, recording while a call is active.
 *
 * With "high quality recording" turned on and Shizuku running, a call is additionally captured
 * from the call audio itself (in the code: the "direct" take). The microphone recording still
 * runs alongside as a safety net and is dropped at the end of the call once the direct one is
 * known to be good, so turning the option on can never cost a recording.
 */
class RecorderAccessibilityService : AccessibilityService() {

    /** A direct capture in progress: its row in the store, its encoder and the capture service. */
    private class DirectTake(
        val id: Long,
        val recorder: DirectRecorder,
        val service: IShellCapture,
        /** How long after the microphone recording this one was up. */
        val startDelayMs: Long,
    )

    private class Session(
        /** Row of the microphone recording; null if the microphone could not be opened. */
        val id: Long?,
        val kind: CallKind,
        /** Best guess of when the call was created, used to find it in the call log. */
        val anchor: Long,
        val recorder: CallRecorder?,
        /** The user asked for direct capture for this kind of call. */
        val directWanted: Boolean,
    ) {
        val startedAt: Long = SystemClock.elapsedRealtime()

        var savedCallVolume: Int? = null

        /** Set on the main thread once the direct capture is running. */
        @Volatile
        var direct: DirectTake? = null

        /** Why direct capture was wanted but not used, in words for the user. */
        @Volatile
        var directProblem: String? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private var io: ExecutorService = Executors.newSingleThreadExecutor()
    private var scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()

    private lateinit var audioManager: AudioManager
    private lateinit var telephony: TelephonyManager
    private var telephonyCallback: CallStateCallback? = null
    private var modeListenerRegistered = false

    /** The app in the foreground, from window-state events; null until the first event arrives. */
    @Volatile
    private var foregroundPackage: String? = null

    /**
     * The app that was in the foreground when the current internet call was first detected. It is
     * fixed for the whole call: the user may switch apps afterwards and the call keeps going.
     */
    private var voipEpisodePackage: String? = null

    /** The app of the last internet call, kept when a phone call interrupts it and it resumes. */
    private var lastVoipPackage: String? = null

    /** The turned-off internet call is skipped for as long as it lasts; phone calls are unaffected. */
    private var voipSkipped = false

    /**
     * A phone call came in during an internet call. The audio mode then bounces through several
     * values, so the internet call's app and decision are kept until nothing has been going on
     * for a while, instead of being dropped the moment the mode changes.
     */
    private var holdEpisode = false

    private val episodeResetRunnable = Runnable {
        if (!callActive()) {
            DiagLog.log("internet call episode over (app=$voipEpisodePackage)")
            voipEpisodePackage = null
            voipSkipped = false
            holdEpisode = false
        }
    }

    private var phoneWasActive = false
    private var phoneEndedAt = 0L

    private var callState = TelephonyManager.CALL_STATE_IDLE
    private var ringStartedAt = 0L
    private var session: Session? = null
    private var pendingKind: CallKind? = null

    /** Recordings that ended while their call was still going; labelled once it is over. */
    private class AwaitingCallEnd(val id: Long, val anchor: Long)

    private val awaitingCallEnd = ArrayList<AwaitingCallEnd>()

    /** Set when the user stops a recording by hand; cleared once the call is over. */
    private var suppressedForThisCall = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var purgeTask: ScheduledFuture<*>? = null

    /** Connection to the Shizuku capture process; only ever up around a call. */
    private var link: ShellLink? = null

    /** Recordings that have stopped but are still being finalized on the io thread. */
    private var finalizing = 0

    /** So that a direct-capture outage is reported once per kind of call, not after every call. */
    private val directProblemNotified = java.util.concurrent.ConcurrentHashMap.newKeySet<CallKind>()

    private val modeListener = AudioManager.OnModeChangedListener { mode ->
        DiagLog.log("audio mode -> ${modeName(mode)}")
        evaluate()
    }

    private inner class CallStateCallback : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) {
            DiagLog.log("call state -> ${callStateName(state)}")
            if (state == TelephonyManager.CALL_STATE_RINGING && callState == TelephonyManager.CALL_STATE_IDLE) {
                ringStartedAt = System.currentTimeMillis()
            }
            callState = state
            // Starting the capture process takes a moment; the ringing phase is free time for it.
            if (state == TelephonyManager.CALL_STATE_RINGING && app.settings.flow.value.recordPhoneCalls) prewarmDirect()
            evaluate()
            if (state == TelephonyManager.CALL_STATE_IDLE) ringStartedAt = 0L
        }
    }

    private val startRunnable = Runnable {
        val kind = pendingKind ?: return@Runnable
        pendingKind = null
        if (session == null && wantedKind() == kind) {
            if (kind == CallKind.VOIP) {
                val pkg = voipEpisodePackage ?: foregroundPackage
                DiagLog.log(
                    "internet call: app=$pkg (episode=$voipEpisodePackage, foreground=$foregroundPackage, " +
                        "last=$lastVoipPackage, skipped=$voipSkipped, turnedOff=${app.settings.flow.value.voipDisabledApps})"
                )
                if (pkg != null) {
                    // Offer apps that make a call for selection in Settings, even a turned-off
                    // one, so it can be turned back on there. Only apps with the Phone
                    // permission are offered.
                    if (!hasPhonePermission(packageManager, pkg)) {
                        // Not a calling app (a browser page, a video app): never offered in
                        // Settings, so it cannot be chosen and is not recorded.
                        DiagLog.log("internet call not recorded: $pkg has no Phone permission")
                        voipSkipped = true
                        return@Runnable
                    }
                    app.settings.addVoipSeenApp(pkg)
                    if (pkg in app.settings.flow.value.voipDisabledApps) {
                        DiagLog.log("internet call not recorded: $pkg is turned off in Settings")
                        // Decided for the whole call, so a later app switch cannot change it.
                        voipSkipped = true
                        return@Runnable
                    }
                }
                // When no window event has arrived yet the calling app is unknown and the call
                // is recorded, the behaviour before per-app selection existed.
            }
            startSession(kind)
        }
    }

    private val stopRunnable = Runnable {
        if (!callActive()) stopSession("call ended")
    }

    // ---- lifecycle -------------------------------------------------------------------------

    override fun onServiceConnected() {
        super.onServiceConnected()
        audioManager = getSystemService(AudioManager::class.java)
        telephony = getSystemService(TelephonyManager::class.java)
        // A service instance can be unbound and bound again; shutDown() retires the executors.
        if (io.isShutdown) io = Executors.newSingleThreadExecutor()
        if (scheduler.isShutdown) scheduler = Executors.newSingleThreadScheduledExecutor()
        instance = this
        link = ShellLink(this)
        _connected.value = true
        DiagLog.log("accessibility service connected")
        // This process stays alive for as long as the service is enabled, so it is the natural
        // place to enforce retention even when no call comes in and the app is never opened.
        purgeTask?.cancel(false)
        purgeTask = scheduler.scheduleWithFixedDelay(
            { purgeExpired() }, PURGE_INTERVAL_HOURS, PURGE_INTERVAL_HOURS, TimeUnit.HOURS
        )
        refreshCallbacks()
        evaluate()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only TYPE_WINDOW_STATE_CHANGED is requested (see res/xml/accessibility_service.xml):
        // the package name of the app moving to the foreground, never any content. That is how
        // per-app internet-call selection knows which app a call belongs to.
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            // System UI, the keyboard and similar windows are not the calling app.
            if (!pkg.isNullOrEmpty() && pkg != packageName && pkg != "android" &&
                pkg != "com.android.systemui" && !pkg.contains("inputmethod") &&
                !isHomeOrDialer(pkg)
            ) {
                foregroundPackage = pkg
            }
        }
    }

    /**
     * The home screen and the dialer are where the user lands after leaving an app or ending a
     * phone call, never the app of an internet call, so they must not take over its attribution.
     */
    private fun isHomeOrDialer(pkg: String): Boolean {
        if (pkg.contains("dialer") || pkg.contains("incallui") || pkg == "com.android.server.telecom") {
            return true
        }
        return try {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            packageManager.queryIntentActivities(home, 0).any { it.activityInfo?.packageName == pkg }
        } catch (_: Exception) {
            false
        }
    }

    override fun onInterrupt() = Unit

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) stopByUser()
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onUnbind(intent: Intent?): Boolean {
        shutDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutDown()
        super.onDestroy()
    }

    private fun shutDown() {
        if (instance !== this) return
        DiagLog.log("accessibility service disconnected")
        instance = null
        _connected.value = false
        main.removeCallbacksAndMessages(null)
        if (modeListenerRegistered) {
            audioManager.removeOnModeChangedListener(modeListener)
            modeListenerRegistered = false
        }
        telephonyCallback?.let { telephony.unregisterTelephonyCallback(it) }
        telephonyCallback = null
        stopSession("service disabled")
        link?.disconnect()
        link = null
        io.shutdown()
        try {
            io.awaitTermination(5, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
        }
        scheduler.shutdownNow()
    }

    /** (Re-)registers the listeners; called again from the UI after permissions were granted. */
    fun refreshCallbacks() {
        if (!modeListenerRegistered) {
            audioManager.addOnModeChangedListener(mainExecutor, modeListener)
            modeListenerRegistered = true
        }
        if (telephonyCallback == null &&
            checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        ) {
            try {
                val callback = CallStateCallback()
                telephony.registerTelephonyCallback(mainExecutor, callback)
                telephonyCallback = callback
                DiagLog.log("telephony callback registered")
            } catch (e: Exception) {
                DiagLog.log("telephony callback unavailable: $e")
            }
        }
    }

    // ---- call tracking ---------------------------------------------------------------------

    /**
     * The telephony call state is authoritative when we are allowed to observe it. Without the
     * phone permission we fall back to the audio mode, which lags a little behind the call.
     */
    private fun phoneCallActive(): Boolean =
        if (telephonyCallback != null) callState == TelephonyManager.CALL_STATE_OFFHOOK
        else audioManager.mode == AudioManager.MODE_IN_CALL

    private fun voipCallActive(): Boolean =
        !phoneCallActive() && audioManager.mode == AudioManager.MODE_IN_COMMUNICATION

    private fun callActive(): Boolean = phoneCallActive() || voipCallActive()

    private fun wantedKind(): CallKind? {
        val settings = app.settings.flow.value
        return when {
            phoneCallActive() -> CallKind.PHONE.takeIf { settings.recordPhoneCalls }
            voipCallActive() -> CallKind.VOIP.takeIf { settings.recordVoipCalls }
            else -> null
        }
    }

    /** Decides, after every state change, whether a recording should start or stop. */
    private fun evaluate() {
        val active = callActive()
        val phoneNow = phoneCallActive()
        if (phoneWasActive && !phoneNow) phoneEndedAt = System.currentTimeMillis()
        phoneWasActive = phoneNow
        if (phoneNow && (voipEpisodePackage != null || voipSkipped)) holdEpisode = true
        if (active) {
            main.removeCallbacks(episodeResetRunnable)
        } else {
            suppressedForThisCall = false
            if (holdEpisode) {
                main.removeCallbacks(episodeResetRunnable)
                main.postDelayed(episodeResetRunnable, RESUME_WINDOW_MS)
            } else {
                voipEpisodePackage = null
                voipSkipped = false
            }
        }
        if (!phoneCallActive() && awaitingCallEnd.isNotEmpty()) {
            val now = System.currentTimeMillis()
            awaitingCallEnd.forEach { resolveCallInfo(it.id, it.anchor, now, attempt = 0) }
            awaitingCallEnd.clear()
        }
        main.removeCallbacks(startRunnable)
        main.removeCallbacks(stopRunnable)
        pendingKind = null
        if (session == null) {
            val kind = wantedKind()
            if (kind != null && !suppressedForThisCall && !(kind == CallKind.VOIP && voipSkipped)) {
                // The capture process takes a moment to start; begin as soon as a call is likely.
                prewarmDirect()
                if (kind == CallKind.VOIP && voipEpisodePackage == null) {
                    // A phone call that interrupts an internet call ends with the dialer in front,
                    // while the internet call resumes in the background: it is the same call, so
                    // it keeps the app it had before.
                    val resumed = System.currentTimeMillis() - phoneEndedAt < RESUME_WINDOW_MS
                    voipEpisodePackage = (if (resumed) lastVoipPackage else null) ?: foregroundPackage
                    voipEpisodePackage?.let { lastVoipPackage = it }
                }
                pendingKind = kind
                // Internet calls are detected through the audio mode alone, which some apps flip
                // briefly for other reasons, so wait a little longer before trusting it.
                main.postDelayed(startRunnable, if (kind == CallKind.PHONE) 200L else 1000L)
            }
        } else if (!active) {
            main.postDelayed(stopRunnable, 700L)
        }
        releaseLinkIfIdle()
    }

    fun stopByUser() {
        DiagLog.log("stop requested by user")
        suppressedForThisCall = callActive()
        main.removeCallbacks(startRunnable)
        pendingKind = null
        stopSession("stopped by user")
    }

    // ---- recording -------------------------------------------------------------------------

    private fun startSession(kind: CallKind) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            DiagLog.log("cannot record: RECORD_AUDIO not granted")
            suppressedForThisCall = true
            Notifications.alert(this, "Call not recorded", "Microphone permission is missing. Open Call Recorder to grant it.")
            return
        }
        val now = System.currentTimeMillis()
        val settings = app.settings.flow.value
        val directWanted = settings.directCapture
        val shizuku = if (directWanted) ShizukuAccess.state(this) else null
        DiagLog.log(
            "starting $kind recording (mode=${modeName(audioManager.mode)}, state=${callStateName(callState)}" +
                (if (shizuku != null) ", shizuku=$shizuku" else "") + ")"
        )

        enterForeground(kind, now)
        acquireWakeLock()

        val (id, file) = app.store.begin(now, kind)
        val recorder = CallRecorder(this, file, settings.boost, settings.bitrateKbps * 1000)
        val micStarted = recorder.start()
        if (!micStarted) app.store.delete(id)
        val useDirect = shizuku == ShizukuAccess.State.READY
        if (!micStarted && !useDirect) {
            leaveForeground()
            releaseWakeLock()
            suppressedForThisCall = true
            Notifications.alert(this, "Call not recorded", "The microphone could not be opened.")
            return
        }

        val anchor = if (kind == CallKind.PHONE && ringStartedAt > 0) ringStartedAt else now
        val s = Session(id.takeIf { micStarted }, kind, anchor, recorder.takeIf { micStarted }, directWanted)
        session = s
        _active.value = ActiveRecording(kind, now)
        if (useDirect) {
            startDirect(s, settings)
        } else {
            s.directProblem = when (shizuku) {
                ShizukuAccess.State.NOT_INSTALLED -> "Shizuku is not installed"
                ShizukuAccess.State.NOT_RUNNING ->
                    "Shizuku is not running. It has to be started again every time the phone restarts"
                ShizukuAccess.State.NOT_ALLOWED -> "Shizuku has not been allowed to work for Call Recorder"
                else -> null
            }
            raiseCallVolume(s, settings)
        }
    }

    /** A louder earpiece only helps the microphone; a working direct capture has no use for it. */
    private fun raiseCallVolume(s: Session, settings: AppSettings) {
        if (s.kind == CallKind.PHONE && settings.maximizeCallVolume && s.recorder != null && s.savedCallVolume == null) {
            s.savedCallVolume = maximizeCallVolume()
        }
    }

    private fun prewarmDirect() {
        if (app.settings.flow.value.directCapture && ShizukuAccess.state(this) == ShizukuAccess.State.READY) {
            link?.connect()
        }
    }

    /** The capture process only lives for the length of a call. */
    private fun releaseLinkIfIdle() {
        if (session == null && finalizing == 0 && !callActive() && callState != TelephonyManager.CALL_STATE_RINGING) {
            link?.disconnect()
        }
    }

    /**
     * Brings up the capture process and starts a second recording from the call audio. All of it
     * happens in the background while the microphone recording is already running.
     */
    private fun startDirect(s: Session, settings: AppSettings) {
        val link = link
        if (link == null || !link.connect()) {
            directFailed(s, settings, "Shizuku could not be reached")
            return
        }
        link.whenConnected(DIRECT_CONNECT_TIMEOUT_MS) { service ->
            if (session !== s) return@whenConnected
            if (service == null) {
                directFailed(s, settings, "the capture service did not start")
                return@whenConnected
            }
            try {
                // Opening the call audio is a blocking call into the other process. It gets a
                // thread of its own: the io thread finishes the microphone recording and must
                // never be held up by a capture process that does not answer.
                Thread({
                    var detail: String? = null
                    val mode = if (s.kind == CallKind.VOIP) CaptureStream.MODE_INTERNET else CaptureStream.MODE_PHONE
                    val pipe = try {
                        service.start(mode).also { if (it == null) detail = service.lastError() }
                    } catch (e: Exception) {
                        detail = e.toString()
                        null
                    }
                    main.post {
                        when {
                            pipe == null -> {
                                DiagLog.log("high quality: could not open the call audio: $detail")
                                if (session === s) directFailed(s, settings, "the call audio could not be opened")
                            }
                            // The call ended in the meantime; the capture process is shut down with the link.
                            session !== s -> runCatching { pipe.close() }
                            else -> {
                                val (id, file) = app.store.begin(System.currentTimeMillis(), s.kind, Source.DIRECT)
                                val recorder = DirectRecorder(
                                    file = file,
                                    bitratePerChannel = settings.bitrateKbps * 1000,
                                    separateChannels = settings.separateChannels,
                                    maxGainDb = if (settings.boost == Boost.OFF) 0f else DIRECT_MAX_GAIN_DB,
                                    onLost = { main.post { showQuality(s, highQuality = false) } },
                                )
                                recorder.start(pipe)
                                val delay = SystemClock.elapsedRealtime() - s.startedAt
                                s.direct = DirectTake(id, recorder, service, delay)
                                DiagLog.log("high quality: recording ($delay ms after the microphone)")
                                showQuality(s, highQuality = true)
                            }
                        }
                    }
                }, "DirectStart").apply { isDaemon = true }.start()
            } catch (e: RuntimeException) {
                directFailed(s, settings, "the capture could not be started")
            }
        }
    }

    /** Updates what the app and the notification say about the recording in progress. */
    private fun showQuality(s: Session, highQuality: Boolean) {
        if (session !== s) return
        val current = _active.value ?: return
        if (current.highQuality == highQuality) return
        _active.value = current.copy(highQuality = highQuality)
        try {
            Notifications.updateRecording(this, s.kind, current.startedAt, highQuality)
        } catch (e: Exception) {
            DiagLog.log("could not update the notification: $e")
        }
    }

    private fun directFailed(s: Session, settings: AppSettings, problem: String) {
        DiagLog.log("high quality: not available: $problem")
        s.directProblem = problem
        if (s.recorder == null) {
            // Neither the microphone nor the call audio: there is nothing to record with.
            suppressedForThisCall = true
            stopSession("no audio source")
            Notifications.alert(this, "Call not recorded", "The microphone could not be opened.")
        } else {
            raiseCallVolume(s, settings)
        }
    }

    private fun stopSession(reason: String) {
        val s = session ?: return
        session = null
        _active.value = null
        s.savedCallVolume?.let { restoreCallVolume(it) }
        val endedAt = System.currentTimeMillis()
        finalizing++
        io.execute {
            val mic = s.recorder?.stop()
            if (mic != null) {
                DiagLog.log(
                    "recording finished ($reason): ${mic.durationMs} ms, input ${"%.1f".format(mic.inputLevelDb)} dBFS, " +
                        "silenced ${mic.silencedPercent}%, error=${mic.error}"
                )
            }
            val take = s.direct
            val direct = take?.recorder?.stop { take.service.stop() }
            val stats = direct?.stats
            if (direct != null) {
                DiagLog.log(
                    "high quality: finished: ${direct.format?.describe}, ${stats?.durationMs} ms, " +
                        "you ${"%.1f".format(stats?.nearLevelDb)} dBFS, other party ${"%.1f".format(stats?.farLevelDb)} dBFS " +
                        "(heard for ${stats?.farEndActiveMs} ms), complete=${stats?.completed}, " +
                        "longest stall ${stats?.longestStallMs} ms, error=${direct.error}"
                )
            }

            val micMs = mic?.durationMs?.takeIf { it >= MIN_DURATION_MS }
            val directStats = stats?.takeIf { it.durationMs >= MIN_DURATION_MS }
            val keep = chooseRecording(micMs, directStats, take?.startDelayMs ?: 0)
            if (take != null) DiagLog.log("high quality: keeping ${keep.label}")

            val kept = ArrayList<Long>()
            if (s.id != null) {
                if (keep.mic && mic != null) {
                    app.store.finish(s.id, mic.durationMs, mic.silencedPercent)
                    kept += s.id
                } else {
                    app.store.delete(s.id)
                }
            }
            if (take != null) {
                if (keep.direct && directStats != null) {
                    app.store.finish(take.id, directStats.durationMs, 0)
                    kept += take.id
                } else {
                    app.store.delete(take.id)
                }
            }

            if (keep.direct) directProblemNotified -= s.kind
            when {
                keep.mic && !keep.direct && mic != null && mic.silencedPercent >= 50 -> Notifications.alert(
                    this,
                    "Recording is silent",
                    "Android blocked the microphone during this call. Check that the Call Recorder accessibility service is still enabled.",
                )
                s.directWanted && keep.mic && !keep.direct && directProblemNotified.add(s.kind) -> {
                    val problem = s.directProblem
                        ?: if (take != null) "the call audio did not carry the other person's voice" else "it was not ready in time"
                    Notifications.alert(
                        this,
                        "Recorded in standard quality",
                        "High quality recording was not available: $problem. The call was recorded through the microphone instead.",
                    )
                }
            }
            purgeExpired()
            main.post {
                finalizing--
                if (s.kind == CallKind.PHONE) {
                    for (id in kept) {
                        // The call log entry only exists once the call itself has ended.
                        if (phoneCallActive()) awaitingCallEnd += AwaitingCallEnd(id, s.anchor)
                        else resolveCallInfo(id, s.anchor, endedAt, attempt = 0)
                    }
                }
                if (session == null) {
                    leaveForeground()
                    releaseWakeLock()
                }
                releaseLinkIfIdle()
            }
        }
    }

    private fun purgeExpired() {
        try {
            app.purgeExpired()
        } catch (e: Exception) {
            DiagLog.log("retention purge failed: $e")
        }
    }

    /** The call log entry is written a moment after the call ends, so retry a few times. */
    private fun resolveCallInfo(id: Long, anchor: Long, endedAt: Long, attempt: Int) {
        if (attempt >= CALL_LOG_DELAYS_MS.size || scheduler.isShutdown) return
        scheduler.schedule({
            val info = try {
                CallInfoResolver.lookup(this, anchor, endedAt)
            } catch (e: Exception) {
                DiagLog.log("call log lookup failed: $e")
                null
            }
            if (info != null) {
                app.store.setCallInfo(id, info.direction, info.number, info.name)
                DiagLog.log("call details attached (attempt ${attempt + 1})")
            } else {
                resolveCallInfo(id, anchor, endedAt, attempt + 1)
            }
        }, CALL_LOG_DELAYS_MS[attempt], TimeUnit.MILLISECONDS)
    }

    /**
     * A foreground service keeps this process in a state the audio policy counts as "on top"
     * even when the screen turns off mid-call. The accessibility binding alone only guarantees
     * that while the device is awake, so a failure here is logged but not fatal.
     */
    private fun enterForeground(kind: CallKind, startedAt: Long) {
        try {
            startForeground(
                Notifications.ID_RECORDING,
                Notifications.recording(this, kind, startedAt),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (e: Exception) {
            DiagLog.log("startForeground failed: $e")
        }
    }

    private fun leaveForeground() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            DiagLog.log("stopForeground failed: $e")
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "callrecorder:recording")
                .apply { setReferenceCounted(false) }
        }
        wakeLock?.acquire(MAX_CALL_MS)
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
    }

    /** A louder earpiece leaks more of the other party into the microphone. */
    private fun maximizeCallVolume(): Int? = try {
        val stream = AudioManager.STREAM_VOICE_CALL
        val saved = audioManager.getStreamVolume(stream)
        audioManager.setStreamVolume(stream, audioManager.getStreamMaxVolume(stream), 0)
        saved
    } catch (e: Exception) {
        DiagLog.log("could not raise call volume: $e")
        null
    }

    private fun restoreCallVolume(volume: Int) {
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, volume, 0)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val ACTION_STOP = "io.github.joroizin.callrecorder.action.STOP"
        private const val MIN_DURATION_MS = 1_000L
        private const val MAX_CALL_MS = 6 * 60 * 60 * 1000L
        private const val PURGE_INTERVAL_HOURS = 6L
        private const val RESUME_WINDOW_MS = 120_000L
        private const val DIRECT_CONNECT_TIMEOUT_MS = 8_000L

        /** The call audio is already at a sensible level; this only evens out quiet speakers. */
        private const val DIRECT_MAX_GAIN_DB = 12f
        private val CALL_LOG_DELAYS_MS = longArrayOf(1_500, 3_000, 6_000, 12_000)

        @Volatile
        var instance: RecorderAccessibilityService? = null
            private set

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected

        private val _active = MutableStateFlow<ActiveRecording?>(null)
        val active: StateFlow<ActiveRecording?> = _active

        private fun modeName(mode: Int) = when (mode) {
            AudioManager.MODE_NORMAL -> "NORMAL"
            AudioManager.MODE_RINGTONE -> "RINGTONE"
            AudioManager.MODE_IN_CALL -> "IN_CALL"
            AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
            AudioManager.MODE_CALL_SCREENING -> "CALL_SCREENING"
            else -> "mode $mode"
        }

        private fun callStateName(state: Int) = when (state) {
            TelephonyManager.CALL_STATE_IDLE -> "IDLE"
            TelephonyManager.CALL_STATE_RINGING -> "RINGING"
            TelephonyManager.CALL_STATE_OFFHOOK -> "OFFHOOK"
            else -> "state $state"
        }
    }
}
