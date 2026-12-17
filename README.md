# AudioRepeater

AudioRepeater queues WAV files with per-file repeat counts and configurable
repeat and file delays. The repository contains an Android app and an iOS app.
App labels, status messages, and errors use English.

## Android

<img src="docs/images/android-playback.png" alt="AudioRepeater on Android with playback paths, effects, output modes, and recording controls" width="360">

Open `Android` in Android Studio. The app requires Android 9 (API 28) or later.
Use JDK 17 and the Android SDK/NDK versions requested by Gradle. A local
`Android/local.properties` can specify your SDK path; this file is ignored.

```powershell
cd Android
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The debug APK is written to `Android/app/build/outputs/apk/debug/app-debug.apk`.
Install it on a selected device with `adb -s DEVICE_SERIAL install -r APK_PATH`.
Debug APKs retain ADB playback controls for local experiments. Release builds
ignore those controls and do not scan the debug audio directory.

The A2M viewer's `/audiorepeater` page can configure and play the Android queue,
including per-file repeats and microphone recording. Install a debug APK with
`DebugWebControl`, open the app, and approve USB debugging. The viewer uses
app-private `web-control.json` and `web-status.json` files through ADB `run-as`;
the app opens no network port for this control. It acknowledges each command
once and retains the last command ID across restarts. Opening the page does not
start playback. Grant microphone permission in the app before web recording.

Control version 2 dispatches commands on file events. The viewer reuses verified
WAVs and updates the queue without restarting the app. Stop has a separate
priority mailbox and cancels its session even if Play arrives later. State
changes wake the viewer immediately; playback cleanup still finishes before
the next session starts.

The screen contains Playback, Playback effects, Playback output, and Recording:

- Select one playback path: ALSA(root), ALSA(init), AAudio, or AudioTrack.
- ALSA(root) requires root access. ALSA(init) appears only for the supported
  Pixel 4 build and kernel. See [Direct ALSA](Android/DIRECT_ALSA.md).
- AudioTrack supports Equalizer or Dynamics Processing, output selection,
  Usage, and ContentType. Communication mode offers receiver and speaker output.
- Record the microphone alongside playback with the UNPROCESSED input source.
- Adjust repeats and delays in the horizontal controls row.

Open the top-right menu and select **Apply Test Token** to add a filtered test
tone to the playback queue. The campaign list contains c0240, with final G64,
G128, G256, G512, and G1024 filters. Enter a lab token from 0 to 255 and select
**Generate and add to playlist**. The app encodes the value as the short test
track `;NNN?` with LSB-first data bits, odd parity, and LRC. It generates the
same 4 kHz and 8 kHz F2F cosine basis used by c0240, applies the selected FIR,
and adds a 48 kHz mono PCM16 WAV without starting playback. The field does not
accept payment-card Track 2 data. Generated files follow the same queue
lifetime as WAV files imported through Android's file picker.

If the build has no bundled filters, use **Import c0240 filter report** to open
`filter_responses.json` from the c0240 Optimize report. To bundle a local copy
in the APK, save it as `c0240-filter-responses.json` in an assets directory and
pass that directory to Gradle as `-Pc0240FilterAssets=...`.

App audio and settings are excluded from Android cloud backup and device
transfer. Export recordings manually before removing the app or replacing a
phone. Updates installed with `adb install -r` retain existing app data.

## iOS

<img src="docs/images/ios-equalizer.png" alt="AudioRepeater iOS five-band equalizer" width="240"> <img src="docs/images/ios-dynamics.png" alt="AudioRepeater iOS native dynamics and peak limiter" width="240">

See [iOS setup](iOS/README.md) for Xcode builds, signing, remote playback, and
the optional IOAudio2 bridge. Device identifiers, SSH configuration, and Apple
team identifiers must be supplied locally.

The iOS app offers AVAudioEngine and RemoteIO, five-band EQ, native dynamics
processing, System/Speaker/Receiver output, microphone recording during
playback, and a persistent queue. See the [Windows installation guide](iOS/WINDOWS_INSTALL.md)
to build and install an IPA without a local Mac.
