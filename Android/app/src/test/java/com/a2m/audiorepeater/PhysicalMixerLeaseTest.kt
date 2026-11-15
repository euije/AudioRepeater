package com.a2m.audiorepeater

import org.junit.Assert.*
import org.junit.Test

class PhysicalMixerLeaseTest {
    private class Mixer(var failB: Boolean = false,var ignoreB: Boolean = false) {
        val profile=PhysicalAudioProfile("fixture","/mixer","/unused",0,0,2,"bottom","top",0,1)
        val values=linkedMapOf("A" to "0","B" to "0")
        val calls=mutableListOf<String>()
        fun run(command: String,seconds: Long): String {
            assertTrue(seconds>0);calls.add(command)
            val output=mutableListOf<String>()
            for(raw in command.lines()) {
                val line=raw.substringBefore(" ||")
                if(line=="failed=0" || line.startsWith("[ "))continue
                val read=values.keys.find { profile.mixerRead(it)==line }
                if(read!=null){output.add("$read: ${values.getValue(read)}");continue}
                val write=values.keys.flatMap { name -> listOf("0","1").map { value -> name to value } }
                    .find { (name,value) -> profile.mixerWrite(name,value)==line }
                check(write!=null) { "Unexpected command: $line" }
                val (name,value)=write
                if(name=="B" && value=="1" && failB){failB=false;error("write failed after A")}
                if(!(name=="B" && value=="1" && ignoreB))values[name]=value
            }
            return output.joinToString("\n")
        }
    }
    @Test fun batchedConfigurationRestoresEveryControlAfterAPartialWrite() {
        val mixer=Mixer(failB=true);val lease=AudioMixerLease(mixer.profile,mixer::run)
        assertThrows(IllegalStateException::class.java) { lease.applyValues(linkedMapOf("A" to "1","B" to "1")) }
        assertEquals("1",mixer.values["A"])
        lease.close()
        assertEquals(mapOf("A" to "0","B" to "0"),mixer.values)
    }
    @Test fun unchangedReadbackChecksRejectAnIgnoredControlWrite() {
        val mixer=Mixer(ignoreB=true);val lease=AudioMixerLease(mixer.profile,mixer::run)
        lease.applyValues(linkedMapOf("A" to "1","B" to "1"))
        assertThrows(IllegalStateException::class.java) { lease.verifyConfigured() }
        lease.close();assertEquals(mapOf("A" to "0","B" to "0"),mixer.values)
    }
    @Test fun configurationSnapshotsOriginalValuesBeforeOneBatchedWrite() {
        val mixer=Mixer();val lease=AudioMixerLease(mixer.profile,mixer::run)
        lease.applyValues(linkedMapOf("A" to "1","B" to "1"));lease.verifyConfigured()
        assertTrue(mixer.calls.first().contains(mixer.profile.mixerRead("A")))
        assertTrue(mixer.calls.first().contains(mixer.profile.mixerRead("B")))
        assertEquals(1,mixer.calls.count { it.contains(mixer.profile.mixerWrite("A","1")) && it.contains(mixer.profile.mixerWrite("B","1")) })
        lease.close();assertEquals(mapOf("A" to "0","B" to "0"),mixer.values)
    }
}
