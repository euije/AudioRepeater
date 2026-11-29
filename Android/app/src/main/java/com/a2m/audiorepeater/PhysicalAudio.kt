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
    val bottomMic: String, val topMic: String, val bottomChannel: Int, val topChannel: Int,
    val modernMixer: Boolean = false,
    val nativePaths: List<String> = listOf("unprocessed-three-mic","audio-record"),
    val nativeControls: List<Pair<String,String>> = emptyList(),
    val captureTrigger: Pair<Int,Int>? = null,
    val capturePeriod: Int = 1024,
    val apiPaths: List<String> = emptyList(),
    val apiControls: List<Pair<String,String>> = emptyList(),
    val apiVerification: List<Pair<String,String>> = emptyList(),
    val apiCaptureChannels: Int = captureChannels,
    val apiSides: List<PhysicalSide> = listOf(PhysicalSide.DEFAULT,PhysicalSide.BOTTOM,PhysicalSide.TOP,PhysicalSide.BOTH),
    val bottomSpeaker: List<Pair<String,String>> = listOf("AMP Enable Switch" to "0","R AMP Enable Switch" to "1"),
    val topSpeaker: List<Pair<String,String>> = listOf("AMP Enable Switch" to "1","R AMP Enable Switch" to "0"),
    val extraPlaybackPaths: Map<PhysicalSide,List<String>> = emptyMap(),
    val extraPlaybackControls: Map<PhysicalSide,List<Pair<String,String>>> = emptyMap()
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
        PhysicalSide.TOP -> topSpeaker
        PhysicalSide.BOTTOM -> bottomSpeaker
        else -> emptyList()
    }
    fun speakerCommand(side: PhysicalSide) = speakerValues(side).joinToString("\n") { (name,value) ->
        mixerWrite(name,value)
    }
    fun mixerRead(name: String) = ioQuote(mixer)+" -D 0 "+(if(modernMixer) "get " else "")+ioQuote(name)
    fun mixerWrite(name: String,value: String): String {
        // Lavender's codec driver reverses the EAR gain enum on write; use the
        // observed readback coordinate for configuration and restoration.
        val wireValue=if(id=="lavender-physical-io-v1" && name=="EAR PA Gain")
            mapOf("POS_1P5_DB" to "POS_6_DB","POS_3_DB" to "POS_4P5_DB","POS_4P5_DB" to "POS_3_DB","POS_6_DB" to "POS_1P5_DB").getValue(value) else value
        val parts=wireValue.split(Regex("\\s+"))
        // This tinymix build classifies a leading minus as enum text. Its numeric
        // setter accepts the signed 32-bit bit pattern as an unsigned decimal.
        val argument=if(parts.all { it.matches(Regex("-?\\d+")) }) parts.mapIndexed { index,part ->
            if(modernMixer && index==0 && part.startsWith("-")) (part.toInt().toLong() and 0xffffffffL).toString() else part
        }.joinToString(" ") else ioQuote(wireValue)
        return ioQuote(mixer)+" -D 0 "+(if(modernMixer) "set " else "")+ioQuote(name)+" "+argument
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
    else additionalPhysicalAudioProfile(Build.DEVICE,Build.VERSION.SDK_INT)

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
    if(Regex(">\\s*Zero Fill(?=\\s|,|$)").containsMatchIn(value))return "Zero Fill"
    val selected = Regex(if(value.contains(',')) ">\\s*([^,]+)" else ">\\s*([^,\\s]+)").find(value)?.groupValues?.get(1)?.trim()
    return selected ?: value.replace("On", "1").replace("Off", "0").replace(","," ").trim().replace(Regex("\\s+")," ")
}

internal fun mixerValuesMatch(actual: String,expected: String,frameLengthAlias: Boolean = false): Boolean {
    val normalized=expected.split(Regex("\\s+")).joinToString(" ") { if(it=="On") "1" else if(it=="Off") "0" else it }
    if(actual==expected||actual==normalized)return true
    if(frameLengthAlias) {
        fun samples(value: String) = Regex("(\\d+(?:\\.\\d+)?)K_(\\d+)MS").matchEntire(value)?.let {
            it.groupValues[1].toBigDecimal().multiply(it.groupValues[2].toBigDecimal())
        }
        val wanted=samples(expected)
        val observed=samples(actual)
        // IAXXX frame length stores a sample count. Its readback may use a
        // different rate/duration alias; Format Sr is verified separately.
        if(wanted!=null&&observed!=null&&wanted.compareTo(observed)==0)return true
    }
    // Tinyalsa broadcasts a single numeric value to every element of a control.
    return normalized.matches(Regex("-?\\d+")) && actual.split(Regex("\\s+")).all { it==normalized }
}

internal fun mixerXmlScalarValue(current: String,value: String): String {
    val values=current.split(Regex("\\s+"))
    return if(value.matches(Regex("-?\\d+")) && values.size>1 && values.all { it.matches(Regex("-?\\d+")) })
        (listOf(value)+values.drop(1)).joinToString(" ") else value
}

internal class AudioMixerLease(private val profile: PhysicalAudioProfile,
    private val root: (String,Long) -> String = { command,seconds -> audioRoot(command,seconds) }) : Closeable {
    private val before = linkedMapOf<String,String>()
    private val changed = mutableListOf<String>()
    private val applied = linkedMapOf<String,String>()
    private fun matches(name: String,actual: String,expected: String) = mixerValuesMatch(actual,expected,
        profile.id=="flame-physical-io-v1" && Regex("strm\\d+ Format FrLn").matches(name))
    fun get(name: String) = mixerSelectedValue(root(profile.mixerRead(name),10))
    fun remember(name: String) { if(!before.containsKey(name))before[name]=get(name) }
    private fun rememberAll(names: Collection<String>) {
        val missing=names.filterNot { before.containsKey(it) }
        if(missing.isEmpty())return
        val rows=root(missing.joinToString("\n") { profile.mixerRead(it)+" || exit 1" },30).lines()
        check(rows.size==missing.size) { "Incomplete original mixer snapshot" }
        missing.zip(rows).forEach { (name,row) -> before[name]=mixerSelectedValue(row) }
    }
    private fun write(name: String, value: String) {
        root(profile.mixerWrite(name,value),10)
    }
    fun set(name: String, value: String) {
        if (!before.containsKey(name)) before[name] = get(name)
        if (!changed.contains(name)) changed.add(name)
        write(name, value)
        applied[name]=value
    }
    fun xmlValues(vararg names: String): Map<String,String> {
        val paths = readMixerPaths(File(profile.mixerXml))
        val flattened = linkedMapOf<String,String>()
        fun visit(name: String, stack: Set<String>) {
            check(!stack.contains(name)) { "Circular mixer path: $name" }
            val entries = paths[name] ?: error("Missing microphone mixer path: $name")
            entries.forEach { (kind,key,value) ->
                if (kind == "path") visit(key, stack + name)
                else if(kind.startsWith("ctl:")) {
                    val index=kind.substringAfter(':').toInt()
                    val values=(flattened[key] ?: get(key)).split(Regex("\\s+")).toMutableList()
                    check(index in values.indices) { "Indexed mixer control differs: $key[$index]" }
                    values[index]=value;flattened[key]=values.joinToString(" ")
                } else flattened[key] = value
            }
        }
        names.forEach { visit(it, emptySet()) }
        if(profile.id=="flame-physical-io-v1") {
            val scalarNames=flattened.filterValues { it.matches(Regex("-?\\d+")) }.keys.toList()
            if(scalarNames.isNotEmpty()) {
                val rows=root(scalarNames.joinToString("\n") { profile.mixerRead(it)+" || exit 1" },30).lines()
                check(rows.size==scalarNames.size) { "Incomplete XML control snapshot" }
                scalarNames.zip(rows).forEach { (name,row) ->
                    // This mixer writes a single numeric XML value to element 0.
                    // Spell out the untouched elements so verification is exact.
                    flattened[name]=mixerXmlScalarValue(mixerSelectedValue(row),flattened.getValue(name))
                }
            }
        }
        return flattened
    }
    fun prepareXml(vararg names: String) { rememberAll(xmlValues(*names).keys) }
    fun applyValues(values: Map<String,String>) {
        if(values.isEmpty())return
        rememberAll(values.keys)
        // Register every potentially changed control before a partial write can fail.
        values.forEach { (name,value) -> if(!changed.contains(name))changed.add(name);applied[name]=value }
        root(values.entries.joinToString("\n") { (name,value) -> profile.mixerWrite(name,value)+" || exit 1" },30)
    }
    fun applyXml(vararg names: String) { applyValues(xmlValues(*names)) }
    fun verifyConfigured() {
        if(applied.isEmpty())return
        val names=applied.keys.toList()
        val rows=root(names.joinToString("\n") { profile.mixerRead(it)+" || exit 1" },30).lines()
        check(rows.size==names.size) { "Incomplete physical route readback" }
        names.zip(rows).forEach { (name,row) ->
            val expected=applied.getValue(name)
            val actual=mixerSelectedValue(row)
            check(matches(name,actual,expected)) { "Physical route readback differs: "+name+" = "+actual }
        }
    }
    fun snapshotJson() = JSONObject(before as Map<*,*>)
    fun restoreCommand(): String = "failed=0\n" + changed.asReversed().joinToString("\n") { name ->
        val value=before.getValue(name)
        profile.mixerWrite(name,value)+" || failed=1"
    } + "\n[ \"\$failed\" -eq 0 ]"
    override fun close() {
        val errors = mutableListOf<String>()
        runCatching { root(restoreCommand(), 30) }.onFailure { errors.add("Restore: ${it.message}") }
        // One root process avoids a separate privilege-shell startup per control.
        runCatching {
            val names=changed.toList()
            val command=names.joinToString("\n") { name ->
                profile.mixerRead(name)+" || exit 1"
            }
            val rows=if(names.isEmpty()) emptyList() else root(command,30).lines()
            check(rows.size==names.size) { "Incomplete mixer readback" }
            names.zip(rows).forEach { (name,row) ->
                check(matches(name,mixerSelectedValue(row),before.getValue(name))) { "$name: readback differs" }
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
                result.getValue(path).add(Triple(parser.getAttributeValue(null,"id")?.let { "ctl:"+it } ?: "ctl",parser.getAttributeValue(null,"name"),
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
    private val selected=linkedMapOf<String,String>()
    init {
        check(hasRootAccess()) { "Physical speaker selection requires existing root access." }
        selected.putAll(lease.xmlValues(*(profile.extraPlaybackPaths[side] ?: emptyList()).toTypedArray()))
        selected.putAll(profile.extraPlaybackControls[side] ?: emptyList())
        selected.putAll(profile.speakerValues(side))
        selected.keys.forEach { lease.remember(it) }
    }
    // Lavender's HAL starts the smart amp when route assist starts.
    val applyAfterRouteAssist: Boolean
        get() = profile.id == "lavender-physical-io-v1" && side == PhysicalSide.BOTTOM

    fun apply() {
        if (applyAfterRouteAssist) {
            lease.applyValues(selected)
        } else {
            selected.forEach { (name,value) -> lease.set(name,value) }
        }
        lease.verifyConfigured()
        Log.i("AudioRepeater","A2M_PHYSICAL_SPEAKER side=${side.name} profile=${profile.id} verified=true")
    }
    fun patch(profile: RootAlsaProfile) = profile.copy(
        routeQueryCommand=if(this.profile.id.startsWith("lavender-") && side==PhysicalSide.TOP) this.profile.mixerRead("INT0_MI2S_RX Audio Mixer MultiMedia5") else profile.routeQueryCommand,
        routeEnableCommand=profile.routeEnableCommand+"\n"+selected.entries.joinToString("\n") { this.profile.mixerWrite(it.key,it.value) },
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
        if(mapping.size == 1 && mapping[0].first in 0 until channels) {
            return PhysicalMicChannel(expected,mapping[0].first,"ANDROID_ACTIVE_MICROPHONES")
        }
    }
    // Android may expose only the logical fallback input when the HAL omits
    // get_active_microphones. Never guess: qualify the raw vendor route live.
    check(channels==profile.apiCaptureChannels && hasRootAccess()) {
        "Physical microphone mapping unavailable. Actual: ${active.map { it.description }}"
    }
    val required=if(profile.id=="flame-physical-io-v1") listOf("QUAT_TDM_TX_0 Channels" to "Three", "strm8 CH Mask En" to "7",
        "strm0 CH Mask En" to "13", "strm0 Phy logical Ch Map" to "35",
        "Rx0Ch EpGain" to "5", "Rx2Ch EpGain" to "5", "Rx3Ch EpGain" to "5") else profile.apiVerification
    check(required.isNotEmpty()) { "Physical microphone channel mapping is unavailable" }
    val readback=AudioMixerLease(profile)
    val values=required.associate { (name,_) -> name to readback.get(name) }
    check(required.all { (name,value) -> values[name]==value }) {
        "Android API did not select the qualified unprocessed three-microphone route: $values"
    }
    Log.i("AudioRepeater","A2M_MIC_ROUTE source=VENDOR_PROFILE_LIVE_MIXER microphone=$expected values=$values")
    check(profile.channel(side)<channels) { "Physical channel is outside the recorded stream" }
    return PhysicalMicChannel(expected,profile.channel(side),"VENDOR_PROFILE_LIVE_MIXER")
}
