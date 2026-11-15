package com.a2m.audiorepeater

import android.content.Context
import android.os.Environment
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.TimeUnit

internal interface MicrophoneRecorder {
    val outputFile: File
    val sampleRate: Int
    val channelCount: Int
    val actualAudioSource: Int
    val platformReportsUnprocessedSupport: Boolean?
    val requestedSourceLabel: String
    fun start()
    fun requestStop()
    fun finish(): MicRecordingResult
}

internal fun createMicrophoneRecorder(context: Context, settings: AudioIoSettings): MicrophoneRecorder =
    when (settings.microphoneBackend) {
        MicrophoneBackend.ANDROID_API -> UnprocessedMicRecorder.create(context, settings.microphone)
        MicrophoneBackend.ALSA_ROOT -> AlsaMicRecorder(context, settings.microphone)
    }

internal class AlsaMicRecorder(private val context: Context, private val side: PhysicalSide) : MicrophoneRecorder {
    private val profile = requirePhysicalAudioProfile()
    private val lease = AudioMixerLease(profile)
    private val directory = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC),
        "AudioRepeater/recordings").apply { mkdirs() }
    override val outputFile = File(directory, "audiorepeater_alsa_" + UUID.randomUUID() + ".wav")
    private val stopFile = File(outputFile.path + ".stop")
    private val readyFile = File(outputFile.path + ".ready")
    private val logFile = File(outputFile.path + ".log")
    private var process: Process? = null
    private var helper = ""
    private var started = 0L
    private var completed: MicRecordingResult? = null
    override val sampleRate = 48000
    private val selectedChannels = microphoneSides(side).map { profile.channel(it) }
    private val microphoneIds = microphoneSides(side).map { profile.microphoneId(it) }
    override val channelCount = selectedChannels.size
    override val actualAudioSource = -1
    override val requestedSourceLabel = "ALSA_NATIVE"
    override val platformReportsUnprocessedSupport: Boolean? = null

    override fun start() {
        require(side != PhysicalSide.DEFAULT) { "ALSA microphone requires Top or Bottom." }
        check(hasRootAccess()) { "ALSA microphone requires existing root access." }
        verifyIdleAudioPcm(profile.captureCard,profile.capturePcm,"c")
        profile.captureTrigger?.let { verifyIdleAudioPcm(it.first,it.second,"c") }
        val asset = File(context.filesDir, "a2m_mic_capture")
        context.assets.open("mic_capture/arm64-v8a/capture").use { input ->
            asset.outputStream().use { input.copyTo(it) }
        }
        helper = "/data/local/tmp/a2m_mic_capture_" + android.os.Process.myUid()
        audioRoot("cp " + ioQuote(asset.path) + " " + ioQuote(helper) + " && chmod 700 " + ioQuote(helper))
        outputFile.writeBytes(ByteArray(44))
        started = SystemClock.elapsedRealtime()
        try {
            for(attempt in 0..1) {
                lease.applyXml(*profile.nativePaths.toTypedArray())
                profile.nativeControls.forEach { (name,value) -> lease.set(name,value) }
                try { lease.verifyConfigured();break }
                catch(error: IllegalStateException) {
                    // Configuration is still before the native recorder and playback.
                    // Reapply once if the Pixel 4 DSP reset a control during setup.
                    if(attempt!=0 || profile.id!="flame-physical-io-v1" ||
                        error.message?.startsWith("Physical route readback differs:")!=true)throw error
                    android.util.Log.w("AudioRepeater","A2M_MIC_NATIVE_ROUTE_REAPPLY before_capture=true cause=${error.message}")
                    Thread.sleep(50)
                }
            }
            android.util.Log.i("AudioRepeater","A2M_MIC_NATIVE_ROUTE profile=${profile.id} card=${profile.captureCard} pcm=${profile.capturePcm} channels=${profile.captureChannels} period=${profile.capturePeriod} trigger=${profile.captureTrigger} controls=${profile.nativeControls}")
            val restore=File(outputFile.path+".restore.sh").apply {
                writeText("#!/system/bin/sh\nset -e\n"+lease.restoreCommand()+"\n")
            }
            val command = listOf(helper, outputFile.path, stopFile.path, readyFile.path,
                profile.captureCard.toString(), profile.capturePcm.toString(),
                profile.captureChannels.toString(), selectedChannels.joinToString(","),
                android.os.Process.myPid().toString(),
                (profile.captureTrigger?.first ?: -1).toString(),
                (profile.captureTrigger?.second ?: -1).toString(),profile.capturePeriod.toString()).joinToString(" ") { ioQuote(it) }
            process = ProcessBuilder(resolveRootShell(), "-c",
                "trap " + ioQuote("/system/bin/sh "+ioQuote(restore.path)) + " EXIT; " + command)
                .redirectErrorStream(true).redirectOutput(logFile).start()
            val deadline = SystemClock.elapsedRealtime() + 8000
            while (!readyFile.exists() && process!!.isAlive && SystemClock.elapsedRealtime() < deadline) Thread.sleep(25)
            check(readyFile.exists() && process!!.isAlive) { "ALSA microphone did not start: " + logFile.readText().takeLast(1600) }
        } catch (e: Throwable) {
            runCatching { finish() }.exceptionOrNull()?.let { e.addSuppressed(it) }
            throw e
        }
    }

    override fun requestStop() {
        stopFile.writeText("stop")
        if (readyFile.exists()) {
            val pid = audioRoot("cat "+ioQuote(readyFile.path)).trim().toIntOrNull()
            if (pid != null && pid > 1) runCatching {
                audioRoot("if [ \"$(readlink /proc/" + pid + "/exe)\" = " + ioQuote(helper) +
                    " ]; then kill -TERM " + pid + "; fi")
            }
        }
    }

    @Synchronized
    override fun finish(): MicRecordingResult {
        completed?.let { return it }
        var failure: Throwable? = null
        var restored = false
        var result: MicRecordingResult? = null
        try {
            requestStop()
            process?.let { p ->
                check(p.waitFor(8, TimeUnit.SECONDS)) { "ALSA microphone did not stop; inspect owned helper " + readyFile.path }
                check(p.exitValue() == 0) { "ALSA capture failed: " + logFile.readText().takeLast(1600) }
            }
            check(outputFile.length() > 44) { "ALSA microphone recorded no PCM." }
            val bytes = RandomAccessFile(outputFile, "r").use { wav ->
                wav.seek(40); Integer.reverseBytes(wav.readInt()).toLong() and 0xffffffffL
            }
            check(bytes == outputFile.length()-44 && bytes % (2L*channelCount) == 0L) { "ALSA WAV size mismatch" }
            result = MicRecordingResult(outputFile, bytes, SystemClock.elapsedRealtime()-started,
                sampleRate, channelCount, -1, null, "ALSA_ROOT", side.name, microphoneIds.joinToString(","),
                profile.captureChannels, selectedChannels.first(), "VENDOR_PROFILE_ALSA_ROUTE",selectedChannels,microphoneIds)
        } catch (e: Throwable) { failure=e }
        try { lease.close(); restored=true } catch (e: Throwable) { if (failure==null) failure=e else failure.addSuppressed(e) }
        File(outputFile.path + ".capture.json").writeText(JSONObject().apply {
            put("backend","ALSA_ROOT");put("side",side.name);put("profile_id",profile.id)
            put("microphone_id",microphoneIds.joinToString(","));put("capture_channels",profile.captureChannels)
            put("selected_channel",selectedChannels.first());put("sample_rate",sampleRate)
            put("selected_channels",org.json.JSONArray(selectedChannels));put("microphone_ids",org.json.JSONArray(microphoneIds))
            put("restored",restored);put("error",failure?.message ?: JSONObject.NULL)
        }.toString(2))
        failure?.let { throw it }
        return checkNotNull(result).also { completed=it }
    }
}
