package io.github.joroizin.callrecorder.service

/** How the phone is carrying the call right now, as told by Android's audio mode. */
enum class CallAudio {
    /** "In call": the sound runs through the phone's telephony audio. */
    TELEPHONY,

    /** "In communication": the phone handles the call the way it handles an internet call. */
    INTERNET,

    /** Any other mode, such as the moments before and after a call. */
    NEITHER,
}

/** The two ways the capture process can record a call. */
enum class CaptureMethod {
    /** Both sides from the phone's telephony audio. */
    TELEPHONY,

    /** Your side from the microphone, the other side from what the phone plays. */
    INTERNET,
}

/** Where the high quality capture of a phone call stands. */
enum class PhoneCapture {
    /** Not started yet, or about to start over with the other method. */
    IDLE,

    /** The internet-call method did not open; waiting for the call to be on the telephony audio. */
    HELD,

    /** Being opened in the capture process. */
    OPENING,

    /** Recording. */
    RUNNING,

    /** Finished for this call: it failed, was never possible, or was let go after it had run. */
    OVER,
}

enum class PhoneCaptureStep {
    NOTHING,

    /** Open the telephony audio. */
    OPEN,

    /** Open the internet-call method. */
    OPEN_INTERNET,

    /** Drop the capture and start over with the method that fits the call now. */
    SWITCH,

    /** Stop the capture and keep what it recorded so far. */
    RELEASE,
}

/**
 * What to do with the high quality capture of a phone call.
 *
 * High quality reads a phone call from the phone's telephony audio. Some calls that arrive as
 * phone calls are not there: Wi-Fi calling on some phones (Samsung, for one) and calls that an
 * app such as WhatsApp hands to the system's call handling. The phone runs those in the
 * "in communication" audio mode, often switching to it a moment after the call has started, and
 * its telephony audio stays silent.
 *
 * Reading it anyway is worse than useless. On a Galaxy S23 Ultra (Android 17) the microphone
 * recording that runs alongside as the safety net delivers silence for as long as the telephony
 * audio is open, so the call is lost altogether. Hence the rule: each method is used only while
 * the call is in the audio mode it fits. A phone call in the "in communication" mode is recorded
 * the way internet calls are ([CaptureMethod.INTERNET]), and one in any other mode from the
 * telephony audio.
 *
 * When the mode changes under a capture, the capture no longer fits. If nothing worth keeping
 * would be lost ([maySwitch]) it is dropped and started over with the other method; this is what
 * happens in the first second of a Wi-Fi call on the phone above. Otherwise it is stopped, what
 * it recorded is kept, and the microphone records the rest.
 *
 * Without a microphone recording there is no safety net to protect or to fall back on: the
 * telephony audio is opened and left alone, as it always was.
 *
 * No Android types, so it runs in unit tests (PhoneCaptureTest).
 *
 * @param method what the capture reads; only looked at while it is opening or running
 * @param maySwitch the capture is young enough to be thrown away, and the call has not gone
 *   back and forth too often
 */
fun phoneCaptureStep(
    state: PhoneCapture,
    method: CaptureMethod,
    audio: CallAudio,
    microphoneRecording: Boolean,
    maySwitch: Boolean,
): PhoneCaptureStep = when (state) {
    PhoneCapture.IDLE ->
        if (audio == CallAudio.INTERNET && microphoneRecording) PhoneCaptureStep.OPEN_INTERNET
        else PhoneCaptureStep.OPEN
    PhoneCapture.HELD -> if (audio == CallAudio.TELEPHONY) PhoneCaptureStep.OPEN else PhoneCaptureStep.NOTHING
    PhoneCapture.OPENING, PhoneCapture.RUNNING -> {
        val fits = when (method) {
            CaptureMethod.TELEPHONY -> audio != CallAudio.INTERNET
            CaptureMethod.INTERNET -> audio != CallAudio.TELEPHONY
        }
        when {
            fits || !microphoneRecording -> PhoneCaptureStep.NOTHING
            maySwitch -> PhoneCaptureStep.SWITCH
            else -> PhoneCaptureStep.RELEASE
        }
    }
    PhoneCapture.OVER -> PhoneCaptureStep.NOTHING
}
