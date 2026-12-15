# Myna Call Recorder

[![CI](https://github.com/joroizin/myna-call-recorder/actions/workflows/ci.yml/badge.svg)](https://github.com/joroizin/myna-call-recorder/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/o29mxuhta/call-recorder?include_prereleases)](https://github.com/o29mxuhta/call-recorder/releases)

**Myna is an open-source Android call recorder that works with no root and no extra app.**
Install the APK, switch on one accessibility service, and phone calls are recorded automatically.
The best-known open-source recorders need root ([BCR](https://github.com/chenxiaolong/BCR)) or
the Shizuku app ([ShizuCallRecorder](https://github.com/kitsumed/ShizuCallRecorder)); here Shizuku
is an optional upgrade for clearer audio, not a requirement.

Myna was formerly called Call Recorder. Releases up to 1.5 still carry that name, in the app and
in the APK file name. The app ID has not changed, so newer versions install over them as updates.

Recordings are saved to private storage by default. The app uses the network only when you
check for or download an update. A folder you choose in Settings may be on removable storage
or synced by a cloud provider.

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="18%" alt="The list of recordings, grouped by day">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="18%" alt="The “Recording call” banner during a call">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="18%" alt="A recording being played">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="18%" alt="Settings, in the dark theme">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width="18%" alt="The setup checklist on first start">
</p>

## Quick start

1. Download **Myna-*version*.apk** from the
   [latest release](https://github.com/o29mxuhta/call-recorder/releases).
2. Install it. The most reliable way is from a computer: `adb install -r Myna-1.9-fork.5.apk`.
   Installing on the phone itself also works on many devices ([details](#install)).
3. Open the app and follow the setup checklist. It turns on the accessibility service and asks
   for the microphone.

Needs Android 12 or later. Whether it records depends on the phone: see
[Tested devices](#tested-devices). Not on Google Play, because Play policy does not allow the
accessibility API to be used for call recording ([why](#how-it-works)).

## Features

- No root needed; Android 12 or later
- Starts when a call connects and stops when it ends
- Labels each recording with the number, contact name and call direction
- Built-in player, search, share and "save a copy"
- Optional recording of internet calls (WhatsApp, Signal, Telegram and similar)
- Optional names for internet calls: the name, number and direction of a WhatsApp-style call,
  for apps that hand their calls to Android
- Automatic volume levelling so the quieter side of the call is audible
- Optional **high quality recording**: with the free Shizuku app, calls are recorded from the
  call audio itself, so both sides are equally clear, also on a headset
- Shows during every call whether it is being recorded in high or standard quality
- Old recordings are deleted automatically after 90 days (configurable, from 1 day to forever)
- No ads, no analytics, no background update checks. The only third-party code is the small open-source
  Shizuku client library, used for high quality recording and idle unless you turn that on

> [!IMPORTANT]
> **Recording calls is regulated, and the rules differ by country and state.** Many places
> require the consent of everyone on the call. This app does not play a notice or ask for
> consent on your behalf. You are responsible for knowing and following the law where you and
> the other party are. Nothing in this repository is legal advice.

> [!WARNING]
> **The code in this project was written by an AI coding assistant.** I have read parts of it,
> and so have others, but it has not had a full code review or a security audit. I test every
> release by hand before I publish it. Still, treat it as unaudited software: read the source
> before you trust it with anything that matters to you. That applies most of all to high
> quality recording, the one part that runs with more rights than an ordinary app.

## Status

This is a personal project that I maintain in my spare time. It was developed and tested on a
Pixel 10 Pro. It relies on behaviour of the Android audio policy that is in AOSP but
that device makers can change, so it may not work on every phone. Reports from other devices,
working or not, are very welcome: see [Contributing](#contributing).

High quality recording is new and experimental. It works on the Pixel 10 Pro (Android 17) it
was developed on, but it depends on what the phone's audio hardware exposes to the adb shell
user, which varies even more between devices than the default technique.

The app is not on Google Play and cannot be: Play policy does not allow the accessibility API to
be used for call recording. [Download the APK](#download) from the Releases page or
[build it from source](#build).

## Tested devices

A phone that is not in this table has simply not been tested yet. Try it with the five-minute
checklist in [TESTING.md](TESTING.md) and send a
[device report](https://github.com/joroizin/myna-call-recorder/issues/new?template=device_report.yml),
working or not, and it will be added here.

| Device | Android | Standard quality | High quality | Report |
| --- | --- | --- | --- | --- |
| Google Pixel 10 Pro | 17 | Works | Works | The developer's phone |
| Redmagic 12 Pro | 17 | Works, for phone and internet calls | Not tested | [#16](https://github.com/joroizin/myna-call-recorder/issues/16) |
| Samsung Galaxy S23 Ultra | 17 | Works, for phone, Wi-Fi and WhatsApp calls | Works, for phone, Wi-Fi and WhatsApp calls | [#4](https://github.com/joroizin/myna-call-recorder/pull/4) |

"Works" means calls were recorded and both sides can be heard. In standard quality the other
person is quieter than you ([why](#two-ways-to-record-standard-and-high-quality)).

## Two ways to record: standard and high quality

The app can record a call in two ways. Standard quality always works and needs nothing but the app.
High quality is an optional upgrade that needs one more app, Shizuku.

| | Standard quality | High quality |
| --- | --- | --- |
| What is recorded | The phone's microphone | The call audio inside the phone |
| You | Clear | Clear |
| The other person | Faint: only what the microphone picks up from the earpiece | Clear |
| On a headset | The other person is almost missing | Both sides clear |
| On speakerphone | Best case for this method | Both sides clear |
| Needs | Nothing extra | [Shizuku](#high-quality-recording-optional), started again after every restart |

**Standard quality.** The other person's voice has to leave the earpiece and travel through the air
to the microphone, and most of it is lost on the way:

```mermaid
flowchart LR
    other([Other person]) --> ear[Earpiece]
    ear -. through the air .-> mic[Microphone]
    you([You]) --> mic
    mic --> rec[("Recording<br/>you: clear, other person: faint")]
```

**High quality.** Both voices are taken from the call audio inside the phone, before the other
person's voice ever becomes sound:

```mermaid
flowchart LR
    other([Other person]) --> audio[Call audio inside the phone]
    you([You]) --> audio
    audio --> rec[("Recording<br/>both sides clear")]
```

While a call is being recorded, the banner in the app and the recording notification say which
of the two is in use: **High quality** or **Standard quality (microphone)**. In the list, recordings
made from the call audio are marked **High quality**. The same explanation, with the same
pictures, is in the app under **Settings → Recording quality**.

## How it works

The sections below explain the two methods in technical terms: first the default, standard quality
one, then high quality recording.

Since Android 10, the system silences microphone capture for every ordinary app while a call is
active. Capturing the real call audio (`VOICE_CALL` / `VOICE_DOWNLINK`) needs
`CAPTURE_AUDIO_OUTPUT`, a permission only system apps can hold.

There is one exemption that a sideloaded app can use, in `AudioPolicyService::updateUidStates_l`
(AOSP `frameworks/av`):

```cpp
} else if (mUidPolicy->isA11yUid(currentUid)) {
    ...
    if (isA11yOnTop) {
        if (source == AUDIO_SOURCE_VOICE_RECOGNITION || source == AUDIO_SOURCE_HOTWORD) {
            allowCapture = true;
        }
    }
}
```

`isA11yOnTop` is true when the UID of an enabled accessibility service has a process state
between `TOP` and `BOUND_FOREGROUND_SERVICE`. So the recipe is:

1. Be an **enabled accessibility service**.
2. Keep that process in a **foreground-service** state for the duration of the call.
3. Capture with the **`VOICE_RECOGNITION`** audio source.

Commercial recorders such as Cube ACR rely on the same accessibility-service approach on modern
Android. This project is an independent implementation written against the AOSP source.

### What that means for sound

The recording is the **microphone**, not the call stream. Your voice is clear; the other person
is whatever the microphone picks up from the earpiece. `GainProcessor` compensates with an
automatic leveller, but physics still applies:

- Speakerphone gives the best recording of the other person.
- Bluetooth or wired headsets keep their voice out of the microphone almost entirely.

High quality recording, described next, does not have this limit.

### High quality recording

The real call audio is reserved for apps holding `CAPTURE_AUDIO_OUTPUT`. No sideloaded app can
hold it, but the **adb shell user** does: it is how a computer records a phone's audio over a
USB cable. [Shizuku](https://github.com/RikkaApps/Shizuku) is an open-source app that, once you
have started it through Android's wireless debugging, lets an app you approve run code as that
shell user without a computer.

Myna uses that for one small class,
[ShellCaptureService](app/src/main/java/io/github/joroizin/callrecorder/shell/ShellCaptureService.kt).
During a phone call it opens the `VOICE_UPLINK` and `VOICE_DOWNLINK` audio sources (your side and
the other side, separately) and streams the raw audio to the app through a pipe. Levelling,
mixing, encoding and storage happen in the app as usual.

Internet calls do not use the telephony audio, so there is nothing to read there. For those the
service records your side from the microphone and the other side from what the calling app
plays: it registers an audio policy that routes a copy of everything played as "voice
communication" into a recorder while the sound still reaches your ear
([PlaybackCapture](app/src/main/java/io/github/joroizin/callrecorder/shell/PlaybackCapture.kt)).
This uses system APIs that are not part of the public SDK, and Android limits it to 16 kHz mono.

The microphone (standard quality) recording still runs alongside as a safety net. When the call ends
the app keeps the high quality recording if it is complete and contains the other person: a short
"hello" from them is enough. If their side of it is pure digital silence, the capture did not
work and the standard quality recording is kept instead. If the app cannot tell, it keeps both,
so turning high quality on cannot cost you a recording.

Some calls arrive as phone calls but are not on the telephony audio, such as Wi-Fi calling on
some phones. Android runs those in the "in communication" audio mode. Myna leaves the telephony
audio alone for as long as a phone call is in that mode: on at least one phone (a Galaxy S23
Ultra) opening it then also silences the microphone recording. Such a call is recorded the way
internet calls are, and in standard quality if that does not work.

In the source code the high quality path is called "direct" (`DirectRecorder`, `Source.DIRECT`),
the name it had before it was renamed in the app.

The technique of capturing audio as the shell user comes from
[scrcpy](https://github.com/Genymobile/scrcpy), and
[ShizuCallRecorder](https://github.com/kitsumed/ShizuCallRecorder) showed that it works for
calls through Shizuku. The code here is an independent implementation written against the
Android APIs; none of theirs is included.

### Names for internet calls

A calling app can hand its calls to Android's call service (a "self-managed" call), and WhatsApp
does. Android keeps such a call out of the call log, so its recording has nothing to say who it
was with. The call service itself knows: the app gives it the other person's number and name.

Android passes those details to an app that is allowed to follow the calls in progress. That
takes the app-op `MANAGE_ONGOING_CALLS`, which an app cannot give itself and which has no screen
in Android's settings. The adb shell user can set it, so **Settings → Record automatically →
Names for internet calls** asks Shizuku to do that, once; Shizuku is not needed afterwards. From
a computer, `adb shell appops set io.github.joroizin.callrecorder MANAGE_ONGOING_CALLS allow`
does the same, and the setting can then be turned on without Shizuku.

With the setting on, Android connects to
[AppCallService](app/src/main/java/io/github/joroizin/callrecorder/service/AppCallService.kt)
for as long as a call lasts. When the recording of an internet call ends, the number, name and
direction of the call it was made of are put on it. If Android has no name for the number, it is
looked up in your contacts, as for phone calls.

It works for apps that hand their calls to Android, on phones where they do. It has been tried
with WhatsApp on a Pixel 10 Pro (Android 17). Recordings of other internet calls stay listed as
"Internet call".

## Privacy

- **Manual updates.** The app requests `android.permission.INTERNET` to check [this fork's GitHub releases](https://github.com/o29mxuhta/call-recorder/releases) or download a verified APK, only when
  you tap the relevant button in Settings. No recordings, call details, contact names, diagnostic
  logs, or device identifiers are sent. GitHub receives ordinary connection data such as your IP
  address. There are no background checks, uploads, or analytics.
- **The accessibility service reads no screen content.** It only receives window-state events
  (the package name of the foreground app, used for per-app internet-call selection) and
  `canRetrieveWindowContent="false"`
  ([accessibility_service.xml](app/src/main/res/xml/accessibility_service.xml)), so Android gives
  it no window content. It exists only to qualify for the audio-policy
  exemption above.
- **Recordings are app-private unless you choose a folder.** They live in internal storage, are
  excluded from backups, and release builds are not debuggable, so they cannot be pulled over
  adb. In Settings you can instead pick a folder for new recordings: the system folder picker
  grants access to that folder alone, with no broad storage permission. The picker may also
  show cloud providers and removable storage. You can switch back to private storage at any
  time; that only changes where new recordings go. The app captures privately and moves the
  finished file to the chosen folder. If the folder cannot be written to, it keeps the private
  recording.
- **The diagnostic log has no numbers or names.** It records audio modes, call states and
  recorder results, and for an internet call the app that made it.
- **Names for internet calls is off unless you turn it on.** Until then its service is disabled
  and Android cannot connect to it. With it on, Android reports every call on the phone to the
  service while the call lasts. The service looks only at calls that a calling app handed to
  Android, only while **Internet calls** is on, and only reads them; it never answers, ends or
  changes a call. It keeps the app, number, name and direction of such a call in memory until
  a minute after the call, and they are saved only on a recording of that call. Turning the
  setting off disables the service again.
- **High quality recording is off unless you turn it on, and its privileged part is tiny.** The
  process
  that runs as the shell user only exists during a call. It reads call audio and writes it into
  a pipe to the app; it opens no files and no network connections. The app talks to Shizuku
  over Android's local binder IPC, so it still needs no internet permission. The same class
  does one other thing: when you turn **Names for internet calls** on or off, it runs for a
  moment to set that app-op for Myna.

### Permissions

| Permission | Needed for | Required? |
| --- | --- | --- |
| Microphone ("While using the app") | Recording | Yes |
| Accessibility service | Recording while a call is active | Yes |
| Phone state, call log, contacts | Number, name and direction on each recording | No |
| Notifications | "Recording" notification with a stop button, and failure alerts | No |
| Shizuku | High quality recording from the call audio | No |
| Manage ongoing calls (app-op, set through Shizuku or adb) | Name, number and direction on recordings of internet calls | No |
| Internet | Manual checks and APK downloads from GitHub | Used only for manual updates |
| Install unknown apps | Ask Android to install an update after APK verification | No |

## Download

Get the latest APK from the
[Releases page](https://github.com/o29mxuhta/call-recorder/releases). There is nothing to
compile. See [Install](#install) for how to get it onto the phone.

Compatible fork releases are signed by the fixed fork key; upstream uses a separate key. To check that an APK really comes from this project,
compare its signing certificate with the fingerprint below:

```sh
apksigner verify --print-certs Myna-1.9.apk
```

```
SHA-256: 53ee8243abbaa9618581e7b8ceb39bb51cfe7c3f99f43b217af257f05e29004a
```

## Install

### Over USB or Wi-Fi with adb (recommended)

This is the most reliable route. You need a computer with
[Android platform tools](https://developer.android.com/tools/releases/platform-tools) and
**USB debugging** (or **Wireless debugging**) switched on in the phone's developer options.

```sh
adb install -r Myna-1.9.apk
```

Apps installed this way are normally exempt from Android's "restricted settings" block, and in
testing adb also got past the Play Protect block described below.

### Directly on the phone

Open the downloaded APK and allow your browser or file manager to install apps when Android asks.
Because the app was not installed from an app store, Android then greys out its accessibility
toggle as a "restricted setting". To unlock it:

1. Tap the greyed-out toggle once and close the "Restricted setting" message. The menu in the
   next step only appears after you have done this.
2. Open **App info → ⋮ → Allow restricted settings**.
3. Go back and turn the accessibility service on.

> [!NOTE]
> **If you see "App blocked to protect your device"**, you have hit Google Play Protect's enhanced
> fraud protection. In a growing list of countries it refuses to install any app that declares an
> accessibility service when the APK comes from a browser, a messaging app or a file manager,
> whatever the app does. The dialog has no "install anyway" option. Install with adb instead.

Then open the app and follow the setup checklist. It walks through each permission in the table
above.

## High quality recording (optional)

Out of the box the app records in standard quality, through the microphone, and needs nothing else.
High quality recording is an extra you can add later for clear recordings of the other person
([what the difference is](#two-ways-to-record-standard-and-high-quality)). It takes three steps,
which **Settings → Recording quality → High quality recording** walks you through:

1. **Install Shizuku** from [its website](https://shizuku.rikka.app/download/) or Google Play.
2. **Start Shizuku**: open it and follow "Start via Wireless debugging". This needs Wi-Fi and
   Android's developer options.
3. **Allow Myna** when Shizuku asks.

Things to know before you rely on it:

- **Shizuku stops whenever the phone restarts** and has to be started again (step 2). Until
  then calls are recorded in standard quality as before, and the app tells you once.
- During a call the app and its notification show **High quality** or **Standard quality
  (microphone)**, so you can tell at a glance which one you are getting.
- Recordings made this way are marked **High quality** in the list.
- It covers phone calls and, when **Record automatically → Internet calls** is on, internet
  calls. Internet calls are captured at 16 kHz, a limit set by Android.
- By default both sides are mixed into one channel. **Keep the two sides separate** saves a
  stereo file instead, with you on the left and the other person on the right.
- Shizuku needs USB or wireless debugging to be switched on, and any app you approve in Shizuku
  gets far-reaching access to the phone. Approve only apps you trust, keep the phone's security
  updates current, and expect that some banking apps refuse to run while debugging is enabled.

## Build

You need JDK 21 and the Android SDK (Android Studio installs both). Then:

```sh
./gradlew :app:assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`.

### Signing

Out of the box, builds are signed with the Android debug key, which is fine for trying the app
out. A build signed with any key other than the project's cannot update an APK installed from
the Releases page, and the other way round. For a copy you intend to keep, sign with your own key so that later builds install as
updates. Create a keystore and add this to `local.properties` (which is git-ignored):

```properties
signing.storeFile=keystore/release.jks
signing.storePassword=...
signing.keyAlias=...
signing.keyPassword=...
```

**Keep that keystore safe.** An APK signed with a different key cannot update the installed app,
and uninstalling the app deletes its recordings.

## Project layout

```
app/src/main/java/io/github/joroizin/callrecorder/
  service/RecorderAccessibilityService.kt  call detection, foreground state, session lifecycle
  service/CallInfoResolver.kt              number / name / direction from the call log
  service/AppCallService.kt                names for internet calls: what Android says about an app's call
  service/AppCallDetails.kt                names for internet calls: which call a recording belongs to
  service/ShizukuAccess.kt                 high quality: Shizuku state and the capture process
  shell/ShellCaptureService.kt             high quality: the part that runs as the shell user
  shell/PlaybackCapture.kt                 high quality: the other side of an internet call
  audio/CallRecorder.kt                    AudioRecord(VOICE_RECOGNITION) capture loop
  audio/DirectRecorder.kt                  high quality: reads the pipe, encodes the file
  audio/DirectMixer.kt                     high quality: levelling, mixing, which take to keep
  audio/GainProcessor.kt                   automatic gain (pure Kotlin, unit-tested)
  audio/M4aWriter.kt                       AAC-LC encoder + .m4a muxer
  data/                                    SQLite index, settings and retention, diagnostic log
  ui/                                      Compose UI: setup checklist, list + player, settings
```

## Troubleshooting

**Settings → Diagnostic log** records audio modes, call states and the result of every recording
(duration, raw input level, and whether Android reported the capture as silenced). Over USB the
same lines are in `adb logcat -s CallRec`.

A recording flagged as silent means the exemption was not in effect: check that the accessibility
service is still enabled (Android turns it off if the app is force-stopped).

**A call was recorded in standard quality although high quality is on.** The log says why on the
lines starting with `high quality:` — Shizuku not running, the call audio could not be opened,
the call was not on the phone's call audio (`on hold` or `stopped` in the log: some call types,
such as Wi-Fi calling on certain phones, are not routed where the shell user can read them), or
the capture never heard the other person. In all of these cases the low quality recording is
kept. The line `high quality: finished` shows what the capture contained: for how long each side
was heard, and for how long the other person's side carried any sound at all (0 ms means the
capture was dead).

To check whether a phone exposes call audio at all, without installing Shizuku, a debug build
contains a probe that runs the capture service over adb. Start it during a call:

```sh
adb push app/build/outputs/apk/debug/app-debug.apk /data/local/tmp/callrec.apk
adb shell CLASSPATH=/data/local/tmp/callrec.apk app_process /system/bin \
    io.github.joroizin.callrecorder.shell.CaptureProbe 20 phone
adb shell rm /data/local/tmp/callrec.apk
```

It captures for 20 seconds, stores nothing, and prints the level of each side of the call. Use
`internet` instead of `phone` during a WhatsApp-style call. `internet tone` needs no call at all:
it plays a faint tone the way a calling app would and checks that the capture hears it.

## Known limits

- In standard quality, the other person is recorded through the microphone, so they are quieter than
  you, and barely audible when you use a headset.
- High quality recording needs Shizuku to be started again after every restart of the phone and
  has been tried on very few devices. For internet calls it depends on how the calling app
  plays its audio, so it may work with some apps and not with others.
- With high quality on, a call can end up with two recordings: when the high quality one
  started late or dropped out, or the other person was barely heard in it, the complete standard
  quality recording is kept next to it.
- The quality shown during a call is what is being captured at that moment. If the high quality
  capture turns out to have missed the other person, the standard quality recording is the one kept.
- A recording interrupted by a crash or reboot is lost (the .m4a index is written at the end).
- Internet-call recording (off by default) is triggered by the audio mode and the call state, not
  by the calling app, so it also fires for video meetings and anything else that opens a
  voice-call audio session.
- Names for internet calls (off by default) needs Shizuku or a computer once, to turn it on. It
  only knows the calls of apps that hand them to Android, and has been tried with WhatsApp
  alone. If Android takes the access back, the switch reads off and can be turned on again.
- Recordings live in internal storage unless a folder is chosen in Settings → Storage; use
  **Save copy** or **Share** to keep one elsewhere.
- Automatic deletion is on by default: recordings older than 90 days are removed unless you
  change **Settings → Keep recordings for**. Saved copies are not affected.
- The interface is English only for now.

## Thanks

Myna works on more phones because people try it on theirs and report back.

- [@darkpassenger56](https://github.com/darkpassenger56) found the silent recordings of Wi-Fi and
  WhatsApp calls on a Galaxy S23 Ultra, sent detailed logs and tested three builds until it was
  fixed in 1.7.
- [@d1stru3t0r](https://github.com/d1stru3t0r) sent the first device report, from a Redmagic 12
  Pro.
- [@o29mxuhta](https://github.com/o29mxuhta) wrote the choice of which apps' internet calls are
  recorded and the option to save recordings to a folder you choose.

Your name can be next. Test Myna on your phone with the five-minute checklist in
[TESTING.md](TESTING.md) and send a device report.

## Contributing

Bug reports, device compatibility reports and pull requests are welcome. To test the app on your
phone, follow the five-minute checklist in [TESTING.md](TESTING.md). Before a pull request, please
read [CONTRIBUTING.md](CONTRIBUTING.md). To report a security or privacy problem, follow
[SECURITY.md](SECURITY.md) instead of opening a public issue.

## License

[MIT](LICENSE) © Jonathan Roizin

The app's typeface, Figtree, is bundled in the APK and is not downloaded at any point. It is
licensed under the [SIL Open Font License](third_party/figtree/OFL.txt).
