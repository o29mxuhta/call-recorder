package io.github.joroizin.callrecorder.service

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.MediaRecorder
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
 * internet call, so the user can choose per app whether such calls are recorded; the choosing
 * itself is in [VoipAppSelection]. Everything else it watches is the telephony call state and
 * the audio mode, recording while a call is active.
 *
 * With "high quality recording" turned on and Shizuku running, a call is additionally captured
 * from the call audio itself (in the code: the "direct" take). The microphone recording still
 * runs alongside as a safety net and is dropped at the end of the call once the direct one is
 * known to be good, so that turning the option on does not cost a recording.
 *
 * The safety net is not independent of the direct capture on every phone: on some, the
 * microphone goes silent while the phone's telephony audio is open. So the telephony audio is
 * not read during a phone call that the phone carries some other way. Such a call is captured
 * the way internet calls are; see [phoneCaptureStep].
 */
class RecorderAccessibilityService : AccessibilityService() {

    /** A direct capture in progress: its row in the store, its encoder and the capture service. */
    private class DirectTake(
        val id: Long,
        val recorder: DirectRecorder,
        val service: IShellCapture,
        /** How long after the microphone recording this one was up. */
        val startDelayMs: Long,
        /** Taken the way internet calls are: your side from a microphone, not from the call audio. */
        val internet: Boolean,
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
        /** The settings the recording started with. */
        val settings: AppSettings,
    ) {
        val startedAt: Long = SystemClock.elapsedRealtime()

        /** Where the direct capture stands; only acted on for phone calls. Main thread only. */
        var capture = PhoneCapture.IDLE

        /** What the capture of a phone call reads while it is opening or running. Main thread only. */
        var method = CaptureMethod.TELEPHONY

        /** How often the capture of this call was dropped to start over with the other method. */
        var switches = 0

        /** The capture process was asked to let go of the call audio and has not answered yet. */
        var releasing = false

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

    /** Which app an internet call belongs to, and whether that app's calls are recorded. */
    private val voipApps = VoipAppSelection()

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
        session?.let { steerPhoneCapture(it) }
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
                val decision = voipApps.decide(app.settings.flow.value.voipDisabledApps)
                DiagLog.log("internet call: $voipApps")
                // Offer every app that makes a call in Settings, also one that is turned off, so
                // it can be turned back on there.
                decision.app?.let { app.settings.addVoipSeenApp(it) }
                if (!decision.record) {
                    DiagLog.log("internet call not recorded: ${decision.app} is turned off in Settings")
                    return@Runnable
                }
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
            { app.requestRetentionPurge() }, PURGE_INTERVAL_HOURS, PURGE_INTERVAL_HOURS, TimeUnit.HOURS
        )
        refreshCallbacks()
        evaluate()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only TYPE_WINDOW_STATE_CHANGED is requested (see res/xml/accessibility_service.xml):
        // the package name of the app moving to the foreground, never any content. That is how
        // per-app internet-call selection knows which app a call belongs to.
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()
        // Most events are further windows of the app that is already in front.
        if (pkg == null || pkg == voipApps.foregroundApp) return
        if (VoipAppSelection.canBeCallingApp(pkg, packageName) && !isHomeScreen(pkg)) {
            voipApps.onForegroundApp(pkg)
        }
    }

    /**
     * The home screen is where the user lands after leaving an app or ending a phone call, never
     * the app of an internet call, so it must not take over a call. Home apps are visible to
     * this app through the HOME intent in the manifest's <queries>.
     */
    private fun isHomeScreen(pkg: String): Boolean = try {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        packageManager.queryIntentActivities(home, 0).any { it.activityInfo?.packageName == pkg }
    } catch (_: Exception) {
        false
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
        voipApps.onCallState(phoneCallActive(), voipCallActive(), SystemClock.elapsedRealtime())
        if (!active) suppressedForThisCall = false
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
            if (kind != null && !suppressedForThisCall && !(kind == CallKind.VOIP && voipApps.skipped)) {
                // The capture process takes a moment to start; begin as soon as a call is likely.
                prewarmDirect()
                if (kind == CallKind.VOIP) voipApps.onVoipDetected(SystemClock.elapsedRealtime())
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
            Notifications.alert(this, "Call not recorded", "Microphone permission is missing. Open Myna to grant it.")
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
        if (!micStarted) app.store.discardCapture(id)
        val useDirect = shizuku == ShizukuAccess.State.READY
        if (!micStarted && !useDirect) {
            leaveForeground()
            releaseWakeLock()
            suppressedForThisCall = true
            Notifications.alert(this, "Call not recorded", "The microphone could not be opened.")
            return
        }

        val anchor = if (kind == CallKind.PHONE && ringStartedAt > 0) ringStartedAt else now
        val s = Session(id.takeIf { micStarted }, kind, anchor, recorder.takeIf { micStarted }, directWanted, settings)
        session = s
        _active.value = ActiveRecording(kind, now)
        if (useDirect) {
            if (kind == CallKind.PHONE) steerPhoneCapture(s) else startDirect(s, settings)
        } else {
            s.capture = PhoneCapture.OVER
            s.directProblem = when (shizuku) {
                ShizukuAccess.State.NOT_INSTALLED -> "Shizuku is not installed"
                ShizukuAccess.State.NOT_RUNNING ->
                    "Shizuku is not running. It has to be started again every time the phone restarts"
                ShizukuAccess.State.NOT_ALLOWED -> "Shizuku has not been allowed to work for Myna"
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
    private fun startDirect(s: Session, settings: AppSettings, method: CaptureMethod = CaptureMethod.TELEPHONY) {
        s.capture = PhoneCapture.OPENING
        s.method = method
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
            // The capture process can take seconds to come up, and the call may have changed
            // its audio in the meantime. Nothing is open yet, so start over with what fits now.
            if (noLongerFits(s)) {
                DiagLog.log("high quality: the call changed its audio before the capture was open")
                s.capture = PhoneCapture.IDLE
                steerPhoneCapture(s)
                return@whenConnected
            }
            try {
                // Opening the call audio is a blocking call into the other process. It gets a
                // thread of its own: the io thread finishes the microphone recording and must
                // never be held up by a capture process that does not answer.
                Thread({
                    var detail: String? = null
                    val internet = s.kind == CallKind.VOIP || method == CaptureMethod.INTERNET
                    val mode = if (internet) CaptureStream.MODE_INTERNET else CaptureStream.MODE_PHONE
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
                                if (session === s) {
                                    if (s.kind == CallKind.PHONE && method == CaptureMethod.INTERNET) holdDirect(s)
                                    else directFailed(s, settings, "the call audio could not be opened")
                                }
                            }
                            // The call ended in the meantime; the capture process is shut down with the link.
                            session !== s -> runCatching { pipe.close() }
                            // The call changed its audio while the capture was being opened:
                            // close it again, then start over with what fits now.
                            noLongerFits(s) -> {
                                DiagLog.log("high quality: the call changed its audio while the capture was being opened")
                                runCatching { pipe.close() }
                                s.capture = PhoneCapture.IDLE
                                requestRelease(s, service)
                            }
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
                                s.direct = DirectTake(id, recorder, service, delay, internet)
                                s.capture = PhoneCapture.RUNNING
                                DiagLog.log("high quality: recording ($delay ms after the microphone)")
                                showQuality(s, highQuality = true)
                                if (internet) watchCallMicrophones(s, id)
                                if (s.kind == CallKind.PHONE && method == CaptureMethod.INTERNET) {
                                    // The capture process records the microphone too. Whether
                                    // the app's own microphone recording keeps working next to
                                    // it differs by phone: put it in the log.
                                    main.postDelayed({
                                        if (session === s && s.direct?.id == id) {
                                            DiagLog.log(
                                                "microphone $MIC_CHECK_DELAY_MS ms after the internet-call method started: " +
                                                    micLevel(s)
                                            )
                                        }
                                    }, MIC_CHECK_DELAY_MS)
                                }
                            }
                        }
                    }
                }, "DirectStart").apply { isDaemon = true }.start()
            } catch (e: RuntimeException) {
                directFailed(s, settings, "the capture could not be started")
            }
        }
    }

    // ---- phone calls that are not on the telephony audio --------------------------------------

    private fun callAudio(): CallAudio = when (audioManager.mode) {
        AudioManager.MODE_IN_CALL -> CallAudio.TELEPHONY
        AudioManager.MODE_IN_COMMUNICATION -> CallAudio.INTERNET
        else -> CallAudio.NEITHER
    }

    /** A capture can be dropped to start over while it holds less than the microphone would cover. */
    private fun maySwitch(s: Session): Boolean {
        if (s.switches >= MAX_SWITCHES) return false
        val take = s.direct ?: return true
        return SystemClock.elapsedRealtime() - s.startedAt - take.startDelayMs < SWITCH_WINDOW_MS
    }

    private fun phoneStep(s: Session, state: PhoneCapture = s.capture): PhoneCaptureStep =
        phoneCaptureStep(state, s.method, callAudio(), s.recorder != null, maySwitch(s))

    /**
     * True if a capture of [s] that is being opened should not be used after all. Nothing has
     * been recorded at that point, so it is started over whatever the answer says to do with a
     * capture that has.
     */
    private fun noLongerFits(s: Session): Boolean =
        s.kind == CallKind.PHONE && phoneStep(s, PhoneCapture.OPENING) != PhoneCaptureStep.NOTHING

    /**
     * Applies [phoneCaptureStep] to a phone call: called when its recording starts, after every
     * change of the audio mode, and once the capture process has let go of the call audio.
     */
    private fun steerPhoneCapture(s: Session) {
        if (session !== s || s.kind != CallKind.PHONE) return
        // Both end in a call back here, or in a check of their own (see startDirect).
        if (s.releasing || s.capture == PhoneCapture.OPENING) return
        when (phoneStep(s)) {
            PhoneCaptureStep.OPEN -> {
                if (s.capture == PhoneCapture.HELD) {
                    DiagLog.log("high quality: the call is on the phone's call audio now")
                    s.directProblem = null
                }
                startDirect(s, s.settings)
            }
            PhoneCaptureStep.OPEN_INTERNET -> {
                DiagLog.log(
                    "high quality: this phone call is not on the phone's call audio, trying the " +
                        "internet-call method (audio mode ${modeName(audioManager.mode)}, microphone at ${micLevel(s)})"
                )
                s.directProblem = null
                startDirect(s, s.settings, CaptureMethod.INTERNET)
            }
            PhoneCaptureStep.SWITCH -> {
                val take = s.direct ?: return
                s.direct = null
                s.switches++
                s.capture = PhoneCapture.IDLE
                s.releasing = true
                DiagLog.log(
                    "high quality: starting over, the call changed its audio " +
                        "(audio mode ${modeName(audioManager.mode)}, microphone at ${micLevel(s)})"
                )
                showQuality(s, highQuality = false)
                // Finishing the take waits for the capture process, so it gets a thread of its
                // own. What it holds is at most a few seconds that the microphone has as well.
                Thread({
                    try {
                        take.recorder.stop { take.service.stop() }
                        app.store.discardCapture(take.id)
                    } catch (e: Exception) {
                        DiagLog.log("high quality: could not drop the first capture: $e")
                    }
                    main.post {
                        s.releasing = false
                        steerPhoneCapture(s)
                    }
                }, "DirectSwitch").apply { isDaemon = true }.start()
            }
            PhoneCaptureStep.RELEASE -> {
                val take = s.direct ?: return
                s.capture = PhoneCapture.OVER
                val toInternet = s.method == CaptureMethod.TELEPHONY
                s.directProblem = if (toInternet) OFF_TELEPHONY_AUDIO else CHANGED_AUDIO
                DiagLog.log(
                    "high quality: stopped, the call " +
                        (if (toInternet) "left the phone's call audio" else "moved to the phone's call audio") +
                        " (audio mode ${modeName(audioManager.mode)}, microphone at ${micLevel(s)})"
                )
                // The stream ends without having been asked to, which the recorder reports as
                // lost: the app and the notification go back to "standard quality", and what was
                // captured so far is judged at the end of the call like any broken-off capture.
                requestRelease(s, take.service)
                raiseCallVolume(s, s.settings)
            }
            PhoneCaptureStep.NOTHING -> Unit
        }
    }

    /**
     * The internet-call method did not open. The call is recorded through the microphone, and
     * from the telephony audio if it moves there later.
     */
    private fun holdDirect(s: Session) {
        s.capture = PhoneCapture.HELD
        s.directProblem = OFF_TELEPHONY_AUDIO
        DiagLog.log(
            "high quality: on hold, the internet-call method did not open " +
                "(audio mode ${modeName(audioManager.mode)})"
        )
        raiseCallVolume(s, s.settings)
        steerPhoneCapture(s)
    }

    /**
     * Makes the capture process let go of the call audio in the middle of a call. That is a
     * blocking call into the other process, so it gets a thread of its own.
     */
    private fun requestRelease(s: Session, service: IShellCapture) {
        s.releasing = true
        Thread({
            try {
                service.stop()
            } catch (e: Exception) {
                DiagLog.log("high quality: stop request failed: $e")
            }
            main.post {
                s.releasing = false
                if (session !== s) return@post
                // Whether the microphone comes back once the telephony audio is closed decides
                // if the rest of the call is recorded, and differs by phone: put it in the log.
                main.postDelayed({
                    if (session === s) {
                        DiagLog.log("microphone $MIC_CHECK_DELAY_MS ms after the call audio was let go: ${micLevel(s)}")
                    }
                }, MIC_CHECK_DELAY_MS)
                steerPhoneCapture(s)
            }
        }, "DirectRelease").apply { isDaemon = true }.start()
    }

    /**
     * For an internet call the capture process records the microphone next to the calling app.
     * Android decides which recorders really hear the microphone, and one that loses is fed
     * silence: if that were the calling app, the other person would stop hearing you. Android
     * reports a recorder it has silenced, so while such a capture runs this looks once a second,
     * and gives the capture up for the rest of the call when a call microphone stays silenced,
     * be it the calling app's or the capture process's own (then you would be missing from the
     * recording). The call comes before its recording, which goes on in standard quality.
     */
    private fun watchCallMicrophones(s: Session, id: Long, silencedLooks: Int = 0, seen: String? = null) {
        main.postDelayed({
            val take = s.direct
            if (session !== s || take == null || take.id != id) return@postDelayed
            if (s.capture != PhoneCapture.RUNNING || s.releasing) return@postDelayed
            val recorders = recorders()
            val now = recorders.joinToString { (source, silenced) -> sourceName(source) + if (silenced) " (silenced)" else "" }
            if (now != seen) DiagLog.log("high quality: microphones in use: ${now.ifEmpty { "none" }}")
            val looks = if (recorders.any { (source, silenced) -> silenced && source == CALL_MICROPHONE }) silencedLooks + 1 else 0
            if (looks < MAX_SILENCED_LOOKS) {
                watchCallMicrophones(s, id, looks, now)
                return@postDelayed
            }
            DiagLog.log(
                "high quality: stopped, a call microphone stayed silenced while the capture ran " +
                    "(audio mode ${modeName(audioManager.mode)}, microphone at ${micLevel(s)})"
            )
            s.capture = PhoneCapture.OVER
            s.directProblem = MICROPHONE_NOT_SHARED
            raiseCallVolume(s, s.settings)
            if (SystemClock.elapsedRealtime() - s.startedAt - take.startDelayMs >= SWITCH_WINDOW_MS) {
                // As when a call leaves the audio its capture reads: the stream ends, the app
                // and the notification go back to "standard quality", and the microphone
                // recording is kept next to what was captured so far.
                requestRelease(s, take.service)
                return@postDelayed
            }
            // A few seconds, which the microphone recording has as well: not worth a file.
            s.direct = null
            s.releasing = true
            showQuality(s, highQuality = false)
            Thread({
                try {
                    take.recorder.stop { take.service.stop() }
                    app.store.discardCapture(take.id)
                } catch (e: Exception) {
                    DiagLog.log("high quality: could not drop the capture: $e")
                }
                main.post {
                    s.releasing = false
                    steerPhoneCapture(s)
                }
            }, "DirectDrop").apply { isDaemon = true }.start()
        }, MIC_WATCH_INTERVAL_MS)
    }

    /** Every recorder on the phone right now: its audio source and whether Android silenced it. */
    private fun recorders(): List<Pair<Int, Boolean>> = try {
        audioManager.activeRecordingConfigurations.map { it.clientAudioSource to it.isClientSilenced }
    } catch (_: RuntimeException) {
        emptyList()
    }

    private fun sourceName(source: Int): String = when (source) {
        MediaRecorder.AudioSource.MIC -> "MIC"
        MediaRecorder.AudioSource.CAMCORDER -> "CAMCORDER"
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
        MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED"
        MediaRecorder.AudioSource.VOICE_PERFORMANCE -> "VOICE_PERFORMANCE"
        else -> "source $source"
    }

    private fun micLevel(s: Session): String =
        s.recorder?.recentLevelDb?.takeUnless { it.isNaN() }?.let { "%.1f dBFS".format(it) } ?: "unknown"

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
        s.capture = PhoneCapture.OVER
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
                        "you ${"%.1f".format(stats?.nearLevelDb)} dBFS (heard for ${stats?.nearEndActiveMs} ms), " +
                        "other party ${"%.1f".format(stats?.farLevelDb)} dBFS " +
                        "(heard for ${stats?.farEndActiveMs} ms), complete=${stats?.completed}, " +
                        "longest stall ${stats?.longestStallMs} ms, error=${direct.error}"
                )
            }

            val micMs = mic?.durationMs?.takeIf { it >= MIN_DURATION_MS }
            val directStats = stats?.takeIf { it.durationMs >= MIN_DURATION_MS }
            val keep = chooseRecording(micMs, directStats, take?.startDelayMs ?: 0, take?.internet == true)
            if (take != null) DiagLog.log("high quality: keeping ${keep.label}")

            val kept = ArrayList<Long>()
            if (s.id != null) {
                if (keep.mic && mic != null) {
                    app.store.finish(s.id, mic.durationMs, mic.silencedPercent)
                    kept += s.id
                } else {
                    app.store.discardCapture(s.id)
                }
            }
            if (take != null) {
                if (keep.direct && directStats != null) {
                    app.store.finish(take.id, directStats.durationMs, 0)
                    kept += take.id
                } else {
                    app.store.discardCapture(take.id)
                }
            }

            if (keep.direct) directProblemNotified -= s.kind
            when {
                keep.mic && !keep.direct && mic != null && mic.silencedPercent >= 50 -> Notifications.alert(
                    this,
                    "Recording is silent",
                    "Android blocked the microphone during this call. Check that the Myna accessibility service is still enabled.",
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
            app.requestRetentionPurge()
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
        private const val DIRECT_CONNECT_TIMEOUT_MS = 8_000L
        private const val MIC_CHECK_DELAY_MS = 3_000L
        private const val MIC_WATCH_INTERVAL_MS = 1_000L

        /**
         * The source calling apps record your voice with, and the capture process's first
         * choice. The app's own microphone recording uses another one, so it is never counted.
         */
        private const val CALL_MICROPHONE = MediaRecorder.AudioSource.VOICE_COMMUNICATION

        /**
         * Looks in a row at which a call microphone may be found silenced. One look can catch
         * the moment Android is still sorting out a recorder that has just started.
         */
        private const val MAX_SILENCED_LOOKS = 3

        /**
         * A capture younger than this is dropped when the call changes its audio. It has to be
         * longer than the moment a Wi-Fi call spends "in call" before it switches (up to 1.5 s
         * seen), and short enough that nobody misses what is thrown away: the microphone
         * recording is kept as well whenever the capture that follows starts late.
         */
        private const val SWITCH_WINDOW_MS = 10_000L
        private const val MAX_SWITCHES = 2

        /** Completes "High quality recording was not available: ..." in the notification. */
        private const val OFF_TELEPHONY_AUDIO =
            "this call did not go through the phone's call audio (as with Wi-Fi calling on some phones)"
        private const val CHANGED_AUDIO = "the call changed the way its audio is carried part of the way through"
        private const val MICROPHONE_NOT_SHARED =
            "this phone did not let it use the microphone at the same time as the call"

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
