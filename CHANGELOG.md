# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## Unreleased

### Added

- Settings → App updates: check for or download a newer release after an explicit tap.
  This adds Internet and install-request permissions. No background checks, uploads,
  recordings or call details are sent. Android confirms installation.

### Changed

- The setup checklist and the README now say that "Allow restricted settings" only appears in
  App info after you have tapped the greyed-out accessibility switch once.

### Fixed

- **Silent recordings of some calls with high quality on.** Some phones carry certain phone
  calls the way they carry internet calls, Wi-Fi calling on a Galaxy S23 Ultra for example. The
  sound of such a call is not on the phone's call audio, and on that phone reading the call
  audio anyway also silenced the microphone recording that was meant as the fallback. Myna now
  leaves the call audio alone while a phone call is in that mode and records it the way it
  records internet calls, or in standard quality where that does not work. Ordinary phone calls
  are recorded in high quality as before.
- **High quality for internet calls did not start when the app asked for it.** Android refused
  the recorder for what the calling app plays, so such calls were kept in standard quality. The
  capture is now opened in a way Android accepts, and it records the microphone next to the
  calling app instead of competing with it. The microphone recording is kept as well whenever
  your voice is not in the high quality one.

## 1.6 - 2026-12-12

### Changed

- **The app is now called Myna** (formerly Call Recorder). Only the name changed: the app ID is
  the same, so the update installs over the old version and keeps recordings and settings. If
  you turn the accessibility service on again, look for "Myna" in the list.
- **New launcher icon**: a myna cut out of the red record button, on the same navy background as
  before. How calls are recorded has not changed.

## 1.5 - 2026-12-12

### Changed

- **New look.** The app has its own design in light and dark, instead of taking its colours from
  the phone's wallpaper. Recordings are grouped into one card per day with the call's length at
  the end of each row, the player is slimmer, and settings are grouped into cards. How calls are
  recorded has not changed.
- The app's text is set in Figtree, an open typeface (SIL Open Font License) that is bundled in
  the APK. Nothing is downloaded: the app still has no internet permission.

### Fixed

- The "Recording call" banner is brought into view when a call starts while the list is open.
  Before, it could be added above the top of the list, out of sight.

## 1.4 - 2026-12-12

### Added

- **Settings → Storage → Recordings folder**: save new recordings in a folder you choose, so
  other apps and a computer can reach them. No storage permission is needed: the system folder
  picker grants the app access to just that folder, and the grant is kept across restarts. Until a
  folder is chosen, recordings stay in the app's private storage. Switching folders or going back
  to private storage only affects new recordings. Still no internet permission.
- App store metadata in `fastlane/metadata/android/` (title, descriptions, changelog), the
  format F-Droid reads.

### Changed

- Release APKs no longer carry the encrypted dependency metadata block that the Android Gradle
  plugin adds for Google Play and that only Google can read.
- The README opens with a short summary and a quick start.

## 1.3 - 2026-12-08

### Added

- **Settings → Internet calls → Choose apps**: turn recording on or off per calling app. Apps
  that are off are not recorded; every other app is recorded as before, also one that is not
  listed. Known calling apps show when installed, any other app appears after its first internet
  call.

### Changed

- An app turned off stays off for the whole call even if you switch to another app. A call whose
  app is not known is still recorded.
- An internet call that is interrupted by a phone call and then resumes keeps the app it had, so a
  turned-off app is not recorded after the phone call ends.
- The home screen and the dialer no longer count as the app of an internet call, so a call that
  resumes after a phone call is not credited to the launcher.
- The accessibility service now receives window-state events, only to learn which app is in the
  foreground (package name, no content). Still no internet permission.

## 1.2 - 2026-12-02

### Added

- **Settings → Recording quality → High quality recording** (optional, off by default). With the
  free [Shizuku](https://github.com/RikkaApps/Shizuku) app installed and running, phone calls
  and internet calls are recorded from the call audio itself instead of the microphone, so the
  other person is as clear as you are, also on a headset. The setting explains the three setup
  steps. The microphone recording keeps running as a safety net and is used whenever the high
  quality one is missing, incomplete or silent, so nothing changes when Shizuku is not running.
- **Keep the two sides separate**: saves high quality recordings in stereo, with you on the left
  and the other person on the right.
- The app and the recording notification show during a call whether it is being recorded in
  **High quality** or **Standard quality (microphone)**, and recordings taken from the call audio
  are marked "High quality" in the list.
- **Settings → Recording quality** explains the two ways of recording, each with a diagram of
  how the sound reaches the recording.
- Debug builds contain `CaptureProbe`, which tests over adb whether a phone exposes call audio.

### Changed

- The app now bundles the Shizuku client library (MIT licence) and declares Shizuku's
  permission and provider. They do nothing unless high quality recording is turned on. The app still
  has no internet permission.

## 1.1 - 2026-12-02

### Added

- **Settings → Keep recordings for**: recordings older than the chosen period are deleted
  automatically. Choices are 1, 3, 7, 30 or 90 days, 6 months, 1 year, 2 years, or forever.
  Shortening the period asks for confirmation when it would delete existing recordings.

### Changed

- The default retention is **90 days**. After updating from 1.0, recordings older than that are
  deleted the first time the app runs. Choose "Forever" to keep the old behaviour.

## 1.0

First public version.

### Added

- Automatic recording of phone calls on unrooted Android 12+, using an accessibility service
  and the `VOICE_RECOGNITION` audio source.
- Optional recording of internet calls, detected through the audio mode.
- Recordings list with search, playback, share, save a copy and delete.
- Call details (number, contact name, direction) taken from the call log.
- Automatic gain to lift the quieter side of the call, with selectable strength.
- Option to raise the call volume while recording.
- Setup checklist for permissions, and an on-device diagnostic log.
