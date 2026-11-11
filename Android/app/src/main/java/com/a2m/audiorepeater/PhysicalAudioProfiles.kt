package com.a2m.audiorepeater

import java.io.File

/** Device-specific physical routes. No microphone FR values are taken from vendor metadata. */
internal fun additionalPhysicalAudioProfile(device: String, sdk: Int): PhysicalAudioProfile? {
    fun exists(path: String)=File(path).isFile
    fun first(vararg paths: String)=paths.firstOrNull { exists(it) }
    fun has(path: String, value: String)=runCatching { File(path).readText().contains(value) }.getOrDefault(false)
    return when(device) {
        "panther", "frankel" -> {
            val xml=first("/vendor/etc/audio/config/mixer_paths.xml","/vendor/etc/mixer_paths.xml") ?: return null
            val modern=sdk>=37 && has(xml,"microphones -> primary-capture-0")
            val count=3
            val list=if(device=="panther") "0 3 2 -1" else "0 1 2 -1"
            val paths=if(modern) listOf("microphones (UNPROCESSED)","microphones -> primary-capture-0")
                else listOf("unprocessed-triple-mic","unprocessed-triple-mic-post","audio-recordC")
            if(paths.any { !has(xml,"name=\""+it+"\"") })return null
            PhysicalAudioProfile(device+"-physical-io-v1","/data/local/tmp/a2m_tinyalsa/tinymix",xml,0,8,count,
                "builtin_mic_1",if(device=="panther") "builtin_mic_3" else "builtin_mic_2",0,if(device=="panther") 2 else 1,
                modernMixer=true,nativePaths=paths,
                nativeControls=listOf("BUILDIN MIC ID CAPTURE LIST" to list,"BUILTIN MIC Process Mode" to "Raw","Audio Capture Mic Source" to "Builtin_MIC",
                    "INTERNAL_MIC_TX Chan" to "Three","INTERNAL_MIC_TX Format" to "S16_LE","INTERNAL_MIC_TX Sample Rate" to "SR_48K"),
                apiVerification=listOf("BUILDIN MIC ID CAPTURE LIST" to list,"BUILTIN MIC Process Mode" to "Raw"),
                bottomSpeaker=listOf("Main AMP Enable Switch" to "0","R Main AMP Enable Switch" to "1"),
                topSpeaker=listOf("Main AMP Enable Switch" to "1","R Main AMP Enable Switch" to "0"))
        }
        "beyond1" -> {
            val xml="/vendor/etc/mixer_paths.xml"
            if(!has(xml,"dev-dual-mic")||!exists("/vendor/etc/audio_board_info.xml"))return null
            PhysicalAudioProfile("beyond1-physical-io-v1","/data/local/tmp/a2m_tinyalsa_s10/tinymix",xml,1,20,2,
                "builtin_mic1","builtin_mic2",0,1,modernMixer=true,
                nativePaths=listOf("dev-dual-mic","route-ap-record"),captureTrigger=0 to 13,capturePeriod=960,
                apiCaptureChannels=1,apiSides=listOf(PhysicalSide.DEFAULT,PhysicalSide.BOTTOM),
                apiVerification=listOf("AIF1TX1 Input 1" to "ISRC1INT1","DMIC1 Switch" to "1"),
                bottomSpeaker=listOf("Left AMP Enable Switch" to "0","Left AMP Mute" to "Muted","Right AMP Enable Switch" to "1","Right AMP Mute" to "Unmuted"),
                topSpeaker=listOf("Right AMP Enable Switch" to "0","Right AMP Mute" to "Muted","Left AMP Enable Switch" to "1","Left AMP Mute" to "Unmuted"))
        }
        "lavender" -> {
            val xml="/vendor/etc/mixer_paths.xml"
            if(!has(xml,"handset-dmic-endfire"))return null
            PhysicalAudioProfile("lavender-physical-io-v1","/system/bin/tinymix",xml,0,0,2,
                "lavender-adc1","lavender-adc3",0,1,
                nativePaths=listOf("handset-dmic-endfire","audio-record"),
                apiCaptureChannels=1,apiSides=listOf(PhysicalSide.DEFAULT,PhysicalSide.BOTTOM),
                apiVerification=listOf("DEC1 MUX" to "ADC1","ADC1_INP1 Switch" to "1"),
                bottomSpeaker=listOf("Left Channel Enable" to "1","Right Channel Enable" to "0","EAR_S" to "ZERO"),
                topSpeaker=listOf("Left Channel Enable" to "0","Right Channel Enable" to "0","EAR_S" to "Switch"),
                extraPlaybackPaths=mapOf(PhysicalSide.TOP to listOf("handset")),
                extraPlaybackControls=mapOf(PhysicalSide.TOP to listOf("PRI_MI2S_RX Audio Mixer MultiMedia5" to "0","INT0_MI2S_RX Audio Mixer MultiMedia5" to "1")))
        }
        "ASUS_I005_1" -> {
            val xml=first("/vendor/etc/audio/ZS673KS/mixer_paths_ZS673KS.xml","/vendor/etc/audio/sku_lahaina/mixer_paths.xml","/vendor/etc/mixer_paths.xml") ?: return null
            if(!has(xml,"unprocessed-three-mic"))return null
            PhysicalAudioProfile("rog5s-physical-io-v1","/system/bin/tinymix",xml,0,0,3,
                "builtin_mic_1","builtin_mic_3",0,2,
                nativePaths=listOf("unprocessed-three-mic","audio-record"),
                nativeControls=listOf("MultiMedia1 Mixer TX_CDC_DMA_TX_3" to "1 0"),
                bottomSpeaker=listOf("RCV AMP Enable Switch" to "0","RCV AMP PWR Enable Switch" to "0","SPK AMP PWR Enable Switch" to "1","SPK AMP Enable Switch" to "1"),
                topSpeaker=listOf("SPK AMP Enable Switch" to "0","SPK AMP PWR Enable Switch" to "0","RCV AMP PWR Enable Switch" to "1","RCV AMP Enable Switch" to "1"))
        }
        else -> null
    }
}

internal fun verifyIdleAudioPcm(card: Int,pcm: Int,direction: String) {
    val node="/dev/snd/pcmC"+card+"D"+pcm+direction
    val status="/proc/asound/card"+card+"/pcm"+pcm+direction+"/sub0/status"
    val command="if [ -e "+ioQuote(status)+" ]; then cat "+ioQuote(status)+"; else test -c "+ioQuote(node)+" || exit 1; lsof -t "+ioQuote(node)+"; fi"
    val state=audioRoot(command).trim()
    check(state=="closed"||state.isEmpty()) { "Audio PCM is in use: "+node+" "+state }
}
