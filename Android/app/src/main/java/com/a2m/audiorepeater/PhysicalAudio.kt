package com.a2m.audiorepeater

import android.media.MicrophoneInfo
import android.os.Build
import android.util.Log
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.Closeable
import java.io.File
import java.io.Serializable
import java.util.concurrent.TimeUnit

internal enum class PhysicalSide(val label: String) { DEFAULT("Default"), BOTTOM("Bottom"), TOP("Top"), BOTH("Both mics") }

internal fun microphoneSides(side: PhysicalSide): List<PhysicalSide> =
    if (side == PhysicalSide.BOTH) listOf(PhysicalSide.BOTTOM, PhysicalSide.TOP) else listOf(side)
internal enum class MicrophoneBackend(val label: String) { ANDROID_API("Android API"), ALSA_ROOT("ALSA(root)") }

internal data class AudioIoSettings(
    val speaker: PhysicalSide = PhysicalSide.DEFAULT,
    val microphone: PhysicalSide = PhysicalSide.DEFAULT,
    val microphoneBackend: MicrophoneBackend = MicrophoneBackend.ANDROID_API
) : Serializable

internal fun audioIoJson(value: AudioIoSettings) = JSONObject()
    .put("speaker", value.speaker.name).put("microphone", value.microphone.name)
    .put("microphoneBackend", value.microphoneBackend.name)

internal fun parseAudioIo(value: JSONObject?) = if (value == null) AudioIoSettings() else AudioIoSettings(
    PhysicalSide.valueOf(value.getString("speaker")),
    PhysicalSide.valueOf(value.getString("microphone")),
    MicrophoneBackend.valueOf(value.getString("microphoneBackend")))

internal data class PhysicalAudioProfile(
    val id: String, val mixer: String, val mixerXml: String,
    val captureCard: Int, val capturePcm: Int, val captureChannels: Int,
    val bottomMic: String, val topMic: String, val bottomChannel: Int, val topChannel: Int
) {
    fun microphoneId(side: PhysicalSide) = when (side) {
        PhysicalSide.BOTTOM -> bottomMic
        PhysicalSide.TOP -> topMic
        else -> error("Select Top or Bottom for the native microphone")
    }
    fun channel(side: PhysicalSide) = when (side) {
        PhysicalSide.BOTTOM -> bottomChannel
        PhysicalSide.TOP -> topChannel
        else -> error("Select Top or Bottom for the native microphone")
    }
    fun speakerValues(side: PhysicalSide): List<Pair<String,String>> = when (side) {
        PhysicalSide.TOP -> listOf("AMP Enable Switch" to "1", "R AMP Enable Switch" to "0")
        PhysicalSide.BOTTOM -> listOf("AMP Enable Switch" to "0", "R AMP Enable Switch" to "1")
        else -> emptyList()
    }
    fun speakerCommand(side: PhysicalSide) = speakerValues(side).joinToString("\n") { (name,value) ->
        "${ioQuote(mixer)} -D 0 ${ioQuote(name)} ${ioQuote(value)}"
    }
}

/** Only mappings established from the device vendor configuration are enabled. */
internal fun physicalAudioProfile(): PhysicalAudioProfile? =
    if (Build.DEVICE == "flame" && Build.VERSION.SDK_INT == 33 &&
        runCatching { File("/vendor/etc/audio_platform_info_iaxxx_flame.xml").readText().let {
            it.contains("builtin_mic_3") && it.contains("SND_DEVICE_IN_UNPROCESSED_THREE_MIC")
        } }.getOrDefault(false))
        PhysicalAudioProfile("flame-physical-io-v1", "/data/local/tmp/pixel4_alsa/tinymix",
            "/vendor/etc/mixer_paths_iaxxx_flame.xml", 0, 0, 3,
            "builtin_mic_1", "builtin_mic_3", 2, 0)
    else null

internal fun requirePhysicalAudioProfile(): PhysicalAudioProfile =
    physicalAudioProfile() ?: error("Physical top/bottom routing is not qualified for ${Build.DEVICE}. No default route was substituted.")

internal fun ioQuote(value: String) = "'" + value.replace("'", "'\"'\"'") + "'"

internal fun audioRoot(command: String, timeoutSeconds: Long = 10): String {
    val output = File.createTempFile("a2m-io-", ".log")
    try {
        val process = ProcessBuilder(resolveRootShell(), "-c", command)
            .redirectErrorStream(true).redirectOutput(output).start()
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("Physical audio command timed out")
        }
        val text = output.readText()
        check(process.exitValue() == 0) { "Physical audio command failed: ${text.takeLast(1200)}" }
        return text.trim()
    } finally { output.delete() }
}

internal fun mixerSelectedValue(text: String): String {
    val value = text.substringAfter(": ", text).substringBefore(" (").trim()
    val selected = Regex(">\\s*([^,\\s]+)").find(value)?.groupValues?.get(1)?.trim()
    return selected ?: value.replace("On", "1").replace("Off", "0")
}

internal class AudioMixerLease(private val profile: PhysicalAudioProfile) : Closeable {
    private val before = linkedMapOf<String,String>()
    private val changed = mutableListOf<String>()
    fun get(name: String) = mixerSelectedValue(audioRoot("${ioQuote(profile.mixer)} -D 0 ${ioQuote(name)}"))
    private fun write(name: String, value: String) {
        val pieces = value.split(Regex("\\s+"))
        val argument = if (pieces.all { it.matches(Regex("-?\\d+")) }) pieces.joinToString(" ") else ioQuote(value)
        audioRoot("${ioQuote(profile.mixer)} -D 0 ${ioQuote(name)} $argument")
    }
    fun set(name: String, value: String) {
        if (!before.containsKey(name)) before[name] = get(name)
        if (!changed.contains(name)) changed.add(name)
        write(name, value)
    }
    fun applyXml(vararg names: String) {
        val paths = readMixerPaths(File(profile.mixerXml))
        val flattened = linkedMapOf<String,String>()
        fun visit(name: String, stack: Set<String>) {
            check(!stack.contains(name)) { "Circular mixer path: $name" }
            val entries = paths[name] ?: error("Missing microphone mixer path: $name")
            entries.forEach { (kind,key,value) ->
                if (kind == "path") visit(key, stack + name) else flattened[key] = value
            }
        }
        names.forEach { visit(it, emptySet()) }
        flattened.forEach { (name,value) -> set(name,value) }
    }
    fun snapshotJson() = JSONObject(before as Map<*,*>)
    fun restoreCommand(): String = "failed=0\n" + changed.asReversed().joinToString("\n") { name ->
        val value=before.getValue(name)
        val parts=value.split(Regex("\\s+"))
        val argument=if(parts.all { it.matches(Regex("-?\\d+")) }) parts.joinToString(" ") else ioQuote(value)
        ioQuote(profile.mixer)+" -D 0 "+ioQuote(name)+" "+argument+" || failed=1"
    } + "\n[ \"\$failed\" -eq 0 ]"
    override fun close() {
        val errors = mutableListOf<String>()
        runCatching { audioRoot(restoreCommand(), 30) }.onFailure { errors.add("Restore: ${it.message}") }
        // One root process avoids a separate privilege-shell startup per control.
        runCatching {
            val names=changed.toList()
            val command=names.joinToString("\n") { name ->
                ioQuote(profile.mixer)+" -D 0 "+ioQuote(name)+" || exit 1"
            }
            val rows=if(names.isEmpty()) emptyList() else audioRoot(command,30).lines()
            check(rows.size==names.size) { "Incomplete mixer readback" }
            names.zip(rows).forEach { (name,row) ->
                check(mixerSelectedValue(row)==before.getValue(name)) { "$name: readback differs" }
            }
        }.onFailure { errors.add("Verify: ${it.message}") }
        changed.clear()
        check(errors.isEmpty()) { "Physical audio restoration failed: ${errors.joinToString("; ")}" }
    }
}

private fun readMixerPaths(file: File): Map<String,List<Triple<String,String,String>>> {
    val result = linkedMapOf<String,MutableList<Triple<String,String,String>>>()
    file.inputStream().use { stream ->
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(stream, "UTF-8")
        var path: String? = null
        var depth = 0
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.name == "path") {
                val name = parser.getAttributeValue(null,"name") ?: error("Unnamed mixer path")
                if (path == null) { path=name;depth=parser.depth;result[name]=mutableListOf() }
                else result.getValue(path).add(Triple("path",name,""))
            } else if (parser.eventType == XmlPullParser.START_TAG && parser.name == "ctl" && path != null) {
                result.getValue(path).add(Triple("ctl",parser.getAttributeValue(null,"name"),
                    parser.getAttributeValue(null,"value")))
            } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == "path" && parser.depth == depth) path=null
            parser.next()
        }
    }
    return result
}

internal class PhysicalSpeakerSession(private val side: PhysicalSide) : Closeable {
    private val profile = requirePhysicalAudioProfile()
    private val lease = AudioMixerLease(profile)
    init {
        check(hasRootAccess()) { "Physical speaker selection requires existing root access." }
        profile.speakerValues(side).forEach { (name,_) -> lease.set(name,lease.get(name)) }
    }
    fun apply() {
        profile.speakerValues(side).forEach { (name,value) -> lease.set(name,value) }
        check(profile.speakerValues(side).all { (name,value) -> lease.get(name)==value }) {
            "Physical speaker readback differs from $side"
        }
        Log.i("AudioRepeater","A2M_PHYSICAL_SPEAKER side=${side.name} profile=${profile.id} verified=true")
    }
    fun patch(profile: RootAlsaProfile) = profile.copy(
        routeEnableCommand=profile.routeEnableCommand+"\n"+this.profile.speakerCommand(side),
        routeDisableCommand=profile.routeDisableCommand+"\n"+lease.restoreCommand())
    override fun close() { lease.close() }
}

internal data class PhysicalMicChannel(val id: String, val channel: Int, val evidence: String)

internal fun microphoneChannel(active: List<MicrophoneInfo>, side: PhysicalSide, channels: Int): PhysicalMicChannel {
    val profile=requirePhysicalAudioProfile()
    val expected=profile.microphoneId(side)
    val microphone=active.singleOrNull { it.description == expected }
    if(microphone != null) {
        val mapping=microphone.channelMapping.filter { it.second == MicrophoneInfo.CHANNEL_MAPPING_DIRECT }
        check(mapping.size == 1 && mapping[0].first in 0 until channels) {
            "Requested microphone does not expose one direct PCM channel: $expected"
        }
        return PhysicalMicChannel(expected,mapping[0].first,"ANDROID_ACTIVE_MICROPHONES")
    }
    // Android may expose only the logical fallback input when the HAL omits
    // get_active_microphones. Never guess: qualify the raw vendor route live.
    check(profile.id=="flame-physical-io-v1" && channels==3 && hasRootAccess()) {
        "Physical microphone mapping unavailable. Actual: ${active.map { it.description }}"
    }
    val required=listOf("QUAT_TDM_TX_0 Channels" to "Three", "strm8 CH Mask En" to "7",
        "strm0 CH Mask En" to "13", "strm0 Phy logical Ch Map" to "35",
        "Rx0Ch EpGain" to "5", "Rx2Ch EpGain" to "5", "Rx3Ch EpGain" to "5")
    val readback=AudioMixerLease(profile)
    val values=required.associate { (name,_) -> name to readback.get(name) }
    check(required.all { (name,value) -> values[name]==value }) {
        "Android API did not select the qualified unprocessed three-microphone route: $values"
    }
    Log.i("AudioRepeater","A2M_MIC_ROUTE source=VENDOR_PROFILE_LIVE_MIXER microphone=$expected values=$values")
    return PhysicalMicChannel(expected,profile.channel(side),"VENDOR_PROFILE_LIVE_MIXER")
}
