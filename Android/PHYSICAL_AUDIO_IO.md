# Physical speaker and microphone selection

Android AudioRepeater provides independent **Physical speaker** and **Microphone** selectors. Enable microphone recording, select `Bottom` or `Top`, and choose `Android API` or `ALSA(root)` for the microphone. The speaker and microphone selections may differ.

Physical speaker isolation currently requires `ALSA(root)` playback and the `DEFAULT` playback location. Microphone backend selection is independent of playback backend selection. Existing default playback and default Android API recording remain available.

The qualified physical mapping is Pixel 4 `flame`, Android 13. Other devices expose the controls as unavailable until a device-specific mapping is qualified. `Top` selects the front upper microphone, not the rear microphone.

| Selection | Pixel 4 route |
|---|---|
| Bottom speaker | `AMP Enable Switch=0`, `R AMP Enable Switch=1` |
| Top speaker | `AMP Enable Switch=1`, `R AMP Enable Switch=0` |
| Bottom microphone | `builtin_mic_1`, raw channel 2 |
| Top microphone | `builtin_mic_3`, raw channel 0 |
| ALSA capture | Card 0, PCM 0, 48 kHz, S16, three input channels |

The channel map comes from `/vendor/etc/audio_platform_info_iaxxx_flame.xml` and `/vendor/etc/mixer_paths_iaxxx_flame.xml`. Android API recording requests an unprocessed three-channel stream and selects the channel reported by `getActiveMicrophones()`. If the HAL returns only a logical device, the app requires the qualified live vendor mixer mapping. It fails when neither proof is available.

ALSA recording uses the bundled `mic_capture/arm64-v8a/capture` helper. The app opens the vendor microphone path, captures the three-channel stream, and saves only the selected channel as mono PCM16 WAV. The helper watches the app PID and finalizes the WAV when stopped. A root-shell exit trap restores the captured mixer settings; the app also restores and verifies their values. Root access must already exist.

`playback-capabilities.json` adds `audio_io`. `debugPlaybackProcessing` accepts:

```json
{
  "audioIo": {
    "speaker": "BOTTOM",
    "microphone": "TOP",
    "microphoneBackend": "ANDROID_API"
  }
}
```

This object is nested in the existing full processing object. Omission preserves the previous defaults. `debugRecordUnprocessed=true` enables recording for either microphone backend.

`A2M_MIC_CAPTURE` records the requested side, actual microphone ID, selected channel, raw channel count, backend, sample rate, mapping evidence and output path. `A2M_PHYSICAL_SPEAKER_RESTORED true` confirms speaker-state restoration. A successful recording receipt does not establish equality of the upper and lower acoustic frequency responses.

Build and test on Windows with the Android Studio JBR configured as `JAVA_HOME`:

```powershell
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Temp'
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --no-daemon
```
