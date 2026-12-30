package com.a2m.audiorepeater

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootAlsaSchedulerTest {
    private fun profile(device: String, mmap: Boolean = false) = RootAlsaProfile(
        label = "fixture", expectedDevice = device, card = 0, pcmDevice = 1,
        pcmNode = "/dev/snd/pcmC0D1p", periodSize = 192, periodCount = 4,
        tinymixPath = "/fixture/tinymix", routeQueryCommand = "echo On",
        routeEnableCommand = "true", routeDisableCommand = "true", usesMmap = mmap
    )

    @Test
    fun s10SchedulesTheHelperBeforePcmOpenAndRetainsPcmParameters() {
        val command = profile("beyond1").playbackCommand("/fixture/input.wav")
        assertTrue(command.contains("chrt -r 10 \"\$helper\" \"\$input\" -D 0 -d 1 -p 192 -n 4"))
        assertTrue(command.indexOf("chrt -r 10") < command.indexOf("pcm_pid=\$!"))
        assertTrue(command.contains("A2M_ALSA_PCM_SCHED"))
        assertTrue(command.contains("chrt -p \"\$pcm_pid\""))
        assertTrue(command.contains("trap cleanup EXIT HUP INT TERM"))
    }

    @Test
    fun mmapKeepsItsRealtimeSchedulingAndArguments() {
        val command = profile("frankel", mmap = true).playbackCommand("/fixture/input.wav")
        assertTrue(command.contains("chrt -r 10 \"\$helper\" \"\$input\" 0 1 192 4 7200"))
    }

    @Test
    fun otherPcmWriteProfilesKeepTheirScheduler() {
        val command = profile("lavender").playbackCommand("/fixture/input.wav")
        assertFalse(command.contains("chrt -r 10"))
        assertFalse(command.contains("A2M_ALSA_PCM_SCHED"))
    }
}
