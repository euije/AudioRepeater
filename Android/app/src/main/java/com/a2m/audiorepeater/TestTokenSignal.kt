package com.a2m.audiorepeater

import java.io.ByteArrayOutputStream
import java.io.InputStream
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal object TestTokenSignal {
    const val CAMPAIGN = "c0240"
    const val SAMPLE_RATE = 48_000
    const val ASSET = "c0240-filter-responses.json"
    private const val JOB_ID = "opt-20261112-873a18a7e81f"
    private const val ROUND = 5
    private const val MAX_REPORT_BYTES = 256 * 1024
    private const val TONE_FRAMES = 3_840
    private val lengths = listOf(64, 128, 256, 512, 1024)

    fun parseToken(value: String): Int? = value.takeIf {
        it.length in 1..3 && it.all { digit -> digit in '0'..'9' }
    }?.toIntOrNull()?.takeIf { it in 0..255 }

    fun readFilters(input: InputStream): Map<Int, DoubleArray> {
        val payload = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(payload.size() + count <= MAX_REPORT_BYTES) { "Filter report is too large" }
            payload.write(buffer, 0, count)
        }
        val report = JSONObject(payload.toString(Charsets.UTF_8.name()).removePrefix("\uFEFF"))
        require(report.getString("algorithm") == "G_IMON" && report.getInt("sample_rate_hz") == SAMPLE_RATE) {
            "Select the c0240 final filter report"
        }
        require(report.getJSONArray("pending").length() == 0) { "The filter report is incomplete" }
        val models = report.getJSONArray("models")
        require(models.length() == lengths.size) { "The c0240 report must contain all five final filters" }
        val filters = mutableMapOf<Int, DoubleArray>()
        for (index in 0 until models.length()) {
            val model = models.getJSONObject(index)
            val length = model.getInt("length")
            val branch = "G$length"
            val source = model.getString("source").replace('\\', '/')
            require(length in lengths && length !in filters && model.getString("branch") == branch &&
                model.getInt("round") == ROUND && source.endsWith("/$JOB_ID/G/branches/$branch/G_final.json")) {
                "Select the c0240 final filter report"
            }
            val coefficients = model.getJSONArray("coefficients")
            require(coefficients.length() == length) { "$branch has the wrong number of coefficients" }
            filters[length] = DoubleArray(length) { tap ->
                coefficients.getDouble(tap).also { require(it.isFinite()) { "$branch contains an invalid coefficient" } }
            }
        }
        return filters.toSortedMap()
    }

    fun render(token: Int, coefficients: DoubleArray): ShortArray {
        require(token in 0..255 && coefficients.size in lengths && coefficients.all { it.isFinite() })
        val cyclesPerFrame = (400.0 + 5.0 * token) / SAMPLE_RATE
        val filtered = DoubleArray(TONE_FRAMES + coefficients.size - 1)
        for (frame in 0 until TONE_FRAMES) {
            val window = 0.5 - 0.5 * cos(2 * PI * frame / (TONE_FRAMES - 1))
            val sample = 0.5 * window * sin(2 * PI * cyclesPerFrame * frame)
            for (tap in coefficients.indices) {
                filtered[frame + tap] += sample * coefficients[tap]
            }
        }
        val peak = filtered.maxOf { abs(it) }
        require(peak.isFinite()) { "The filtered signal is out of range" }
        val gain = if (peak > 0.5) 0.5 / peak else 1.0
        return ShortArray(filtered.size) { frame -> (filtered[frame] * gain * 32768).roundToInt().toShort() }
    }
}
