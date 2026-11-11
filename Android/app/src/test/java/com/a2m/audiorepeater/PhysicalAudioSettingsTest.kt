package com.a2m.audiorepeater

import org.junit.Assert.*
import org.junit.Test

class PhysicalAudioSettingsTest {
    @Test fun modernMixerListsAndMultiwordEnumsKeepTheirValues() {
        assertEquals("0 3 2 -1",mixerSelectedValue("0, 3, 2, -1 (range -1->3)"))
        assertEquals("1 0",mixerSelectedValue("On, Off"))
        assertEquals("Zero Fill",mixerSelectedValue("Source: >Zero Fill ASPRX1 VMON IMON"))
        assertEquals("Raw",mixerSelectedValue("> Raw, Spatial,"))
        val p=PhysicalAudioProfile("fixture","/mixer","/paths",0,8,3,"bottom","top",0,2,modernMixer=true)
        assertEquals("'/mixer' -D 0 get 'MIC LIST'",p.mixerRead("MIC LIST"))
        assertEquals("'/mixer' -D 0 set 'MIC LIST' 0 3 2 -1",p.mixerWrite("MIC LIST","0 3 2 -1"))
        assertEquals("-40",mixerSelectedValue("-40 (range -40->30)"))
        assertEquals("'/mixer' -D 0 set 'GAIN' 4294967256",p.mixerWrite("GAIN","-40"))
        assertTrue(mixerValuesMatch("1 1","1"))
        assertTrue(mixerValuesMatch("1","On"))
        assertFalse(mixerValuesMatch("1 0","1"))
    }
    @Test fun lavenderEarGainWritesRestoreTheReadbackCoordinate() {
        val p=PhysicalAudioProfile("lavender-physical-io-v1","/mixer","/paths",0,0,2,"bottom","top",0,1)
        assertEquals("'/mixer' -D 0 'EAR PA Gain' 'POS_6_DB'",p.mixerWrite("EAR PA Gain","POS_1P5_DB"))
        assertEquals("'/mixer' -D 0 'EAR PA Gain' 'POS_3_DB'",p.mixerWrite("EAR PA Gain","POS_4P5_DB"))
    }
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
