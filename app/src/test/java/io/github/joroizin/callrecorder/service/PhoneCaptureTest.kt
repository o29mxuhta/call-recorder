package io.github.joroizin.callrecorder.service

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneCaptureTest {

    private fun step(
        state: PhoneCapture,
        audio: CallAudio,
        method: CaptureMethod = CaptureMethod.TELEPHONY,
        microphone: Boolean = true,
        maySwitch: Boolean = true,
    ) = phoneCaptureStep(state, method, audio, microphone, maySwitch)

    @Test
    fun `an ordinary phone call is captured from the telephony audio from the start`() {
        assertEquals(PhoneCaptureStep.OPEN, step(PhoneCapture.IDLE, CallAudio.TELEPHONY))
        // The audio mode can lag behind the call state; the telephony audio is the best guess.
        assertEquals(PhoneCaptureStep.OPEN, step(PhoneCapture.IDLE, CallAudio.NEITHER))
        assertEquals(PhoneCaptureStep.NOTHING, step(PhoneCapture.OPENING, CallAudio.TELEPHONY))
        assertEquals(PhoneCaptureStep.NOTHING, step(PhoneCapture.RUNNING, CallAudio.TELEPHONY))
    }

    @Test
    fun `a call the phone handles like an internet call is captured like one`() {
        assertEquals(PhoneCaptureStep.OPEN_INTERNET, step(PhoneCapture.IDLE, CallAudio.INTERNET))
        assertEquals(
            PhoneCaptureStep.NOTHING,
            step(PhoneCapture.OPENING, CallAudio.INTERNET, CaptureMethod.INTERNET),
        )
        assertEquals(
            PhoneCaptureStep.NOTHING,
            step(PhoneCapture.RUNNING, CallAudio.INTERNET, CaptureMethod.INTERNET),
        )
    }

    @Test
    fun `a young capture starts over when the call changes its audio`() {
        // Wi-Fi calling on a Galaxy S23 Ultra starts "in call" and switches about a second later.
        assertEquals(PhoneCaptureStep.SWITCH, step(PhoneCapture.RUNNING, CallAudio.INTERNET))
        // The switch can also come while the capture is still being opened.
        assertEquals(PhoneCaptureStep.SWITCH, step(PhoneCapture.OPENING, CallAudio.INTERNET))
        // And the other way round.
        assertEquals(
            PhoneCaptureStep.SWITCH,
            step(PhoneCapture.RUNNING, CallAudio.TELEPHONY, CaptureMethod.INTERNET),
        )
        assertEquals(
            PhoneCaptureStep.SWITCH,
            step(PhoneCapture.OPENING, CallAudio.TELEPHONY, CaptureMethod.INTERNET),
        )
    }

    @Test
    fun `a capture with something to lose is stopped and kept instead`() {
        assertEquals(
            PhoneCaptureStep.RELEASE,
            step(PhoneCapture.RUNNING, CallAudio.INTERNET, maySwitch = false),
        )
        assertEquals(
            PhoneCaptureStep.RELEASE,
            step(PhoneCapture.RUNNING, CallAudio.TELEPHONY, CaptureMethod.INTERNET, maySwitch = false),
        )
    }

    @Test
    fun `when the internet-call method did not open the call waits for the telephony audio`() {
        assertEquals(PhoneCaptureStep.NOTHING, step(PhoneCapture.HELD, CallAudio.INTERNET))
        assertEquals(PhoneCaptureStep.OPEN, step(PhoneCapture.HELD, CallAudio.TELEPHONY))
        // The call ending is not a reason to open it.
        assertEquals(PhoneCaptureStep.NOTHING, step(PhoneCapture.HELD, CallAudio.NEITHER))
    }

    @Test
    fun `the end of the call leaves a capture alone`() {
        for (method in CaptureMethod.entries) {
            assertEquals(PhoneCaptureStep.NOTHING, step(PhoneCapture.RUNNING, CallAudio.NEITHER, method))
            assertEquals(PhoneCaptureStep.NOTHING, step(PhoneCapture.OPENING, CallAudio.NEITHER, method))
            assertEquals(
                PhoneCaptureStep.NOTHING,
                step(PhoneCapture.RUNNING, CallAudio.NEITHER, method, maySwitch = false),
            )
        }
    }

    @Test
    fun `a capture that is over stays over`() {
        for (audio in CallAudio.entries) {
            for (method in CaptureMethod.entries) {
                assertEquals(PhoneCaptureStep.NOTHING, step(PhoneCapture.OVER, audio, method))
                assertEquals(PhoneCaptureStep.NOTHING, step(PhoneCapture.OVER, audio, method, microphone = false))
            }
        }
    }

    @Test
    fun `without a microphone recording the telephony audio is opened and left alone`() {
        assertEquals(PhoneCaptureStep.OPEN, step(PhoneCapture.IDLE, CallAudio.INTERNET, microphone = false))
        assertEquals(PhoneCaptureStep.NOTHING, step(PhoneCapture.RUNNING, CallAudio.INTERNET, microphone = false))
        assertEquals(PhoneCaptureStep.NOTHING, step(PhoneCapture.OPENING, CallAudio.INTERNET, microphone = false))
    }
}
