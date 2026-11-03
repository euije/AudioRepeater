package com.a2m.audiorepeater

import org.junit.Assert.*
import org.junit.Test

class PhysicalAudioSettingsTest {
    @Test fun bothMicrophonesKeepBottomTopOrder() {
        assertEquals(listOf(PhysicalSide.BOTTOM,PhysicalSide.TOP),microphoneSides(PhysicalSide.BOTH))
        PlaybackProcessing(audioIo=AudioIoSettings(microphone=PhysicalSide.BOTH)).validateFor(PlaybackBackend.ALSA_ROOT)
    }
    @Test fun bothMicrophonesCannotSelectBothSpeakers() {
        assertThrows(IllegalArgumentException::class.java) {
            PlaybackProcessing(audioIo=AudioIoSettings(speaker=PhysicalSide.BOTH)).validateFor(PlaybackBackend.ALSA_ROOT)
        }
    }
    @Test fun nativePlaybackKeepsIndependentMicrophoneChoice() {
        val io=AudioIoSettings(PhysicalSide.TOP,PhysicalSide.BOTTOM,MicrophoneBackend.ALSA_ROOT)
        val processing=PlaybackProcessing(audioIo=io)
        assertEquals(io,processing.forBackend(PlaybackBackend.ALSA_ROOT).audioIo)
        processing.validateFor(PlaybackBackend.ALSA_ROOT)
    }

    @Test fun physicalSpeakerCannotSilentlyUseCommunicationOrOtherBackend() {
        val io=AudioIoSettings(speaker=PhysicalSide.TOP)
        assertThrows(IllegalArgumentException::class.java) {
            PlaybackProcessing(audioIo=io).validateFor(PlaybackBackend.AUDIO_TRACK)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PlaybackProcessing(location=PlaybackLocation.RECEIVER,audioIo=io).validateFor(PlaybackBackend.ALSA_ROOT)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PlaybackProcessing(audioIo=io).validateFor(PlaybackBackend.ALSA_INIT)
        }
    }

    @Test fun mixerReadbackRetainsEnumAndMultichannelValues() {
        assertEquals("1 0",mixerSelectedValue("Route: On Off"))
        assertEquals("5",mixerSelectedValue("Gain: 5 (range 0->31)"))
        assertEquals("Three",mixerSelectedValue("Channels: One, Two, >Three"))
        assertEquals("Three",mixerSelectedValue("Channels: One Two >Three Four"))
        assertEquals("STEP_0",mixerSelectedValue("Ramp: >STEP_0 STEP_300 STEP_600"))
        assertEquals("1",mixerSelectedValue("AMP Enable Switch: On"))
    }
}
