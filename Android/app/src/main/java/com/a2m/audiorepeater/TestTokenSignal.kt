package com.a2m.audiorepeater

import java.io.ByteArrayOutputStream
import java.io.InputStream
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

internal object TestTokenSignal {
    const val CAMPAIGN = "c0240"
    const val SAMPLE_RATE = 48_000
    const val ASSET = "c0240-filter-responses.json"
    private const val JOB_ID = "opt-20261112-873a18a7e81f"
    private const val ROUND = 5
    private const val MAX_REPORT_BYTES = 256 * 1024
    private const val FRONT_ZERO_BITS = 25
    private const val BACK_ZERO_BITS = 25
    private const val SAMPLES_PER_BIT = 6
    private val lengths = listOf(64, 128, 256, 512, 1024)

    fun parseTrack2(value: String): String? = value.takeIf {
        it.length in 3..80 && it.first() == ';' && it.last() == '?' &&
            it.drop(1).dropLast(1).isNotEmpty() && it.all(::isTrack2Character)
    }

    fun parseMaxNorm(value: String): Double? = value.toDoubleOrNull()?.takeIf {
        it.isFinite() && it > 0.0 && it <= 1.0
    }

    fun isTrack2Character(character: Char): Boolean = character.code in '0'.code..'?'.code

    internal fun funcTokenToBits(track: String): IntArray {
        val normalizedTrack = requireNotNull(parseTrack2(track)) { "Enter a valid Track 2 token" }
        val rows = normalizedTrack.map { character ->
            val value = character.code - '0'.code
            val data = IntArray(4) { column -> (value shr column) and 1 }
            data + (1 - data.sum() % 2)
        }
        val lrcData = IntArray(4) { column -> rows.sumOf { row -> row[column] } % 2 }
        val lrc = lrcData + (1 - lrcData.sum() % 2)
        return (rows + listOf(lrc)).flatMap(IntArray::asIterable).toIntArray()
    }

    private fun sourceWaveform(track: String): DoubleArray {
        val core = funcTokenToBits(track)
        val bits = IntArray(FRONT_ZERO_BITS + core.size + BACK_ZERO_BITS)
        core.copyInto(bits, FRONT_ZERO_BITS)
        val values = DoubleArray(bits.size * SAMPLES_PER_BIT + 1)
        var sign = 1.0
        var offset = 0
        bits.forEach { bit ->
            repeat(SAMPLES_PER_BIT) { sample ->
                val phase = PI * (1 + bit) * sample / SAMPLES_PER_BIT
                values[offset++] = 0.5 * sign * cos(phase)
            }
            if (bit == 0) sign = -sign
        }
        values[offset] = 0.5 * sign
        return values
    }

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

    fun render(track: String, coefficients: DoubleArray, maxNorm: Double): ShortArray {
        requireNotNull(parseTrack2(track)) { "Enter a valid Track 2 token" }
        require(maxNorm > 0.0 && maxNorm <= 1.0 && maxNorm.isFinite()) { "Max norm must be greater than 0 and at most 1" }
        require(coefficients.size in lengths && coefficients.all { it.isFinite() })
        val source = sourceWaveform(track)
        val filtered = DoubleArray(source.size + coefficients.size - 1)
        for (frame in source.indices) {
            for (tap in coefficients.indices) {
                filtered[frame + tap] += source[frame] * coefficients[tap]
            }
        }
        val peak = filtered.maxOf { abs(it) }
        require(peak.isFinite() && peak > 0.0) { "The filtered signal has no finite amplitude" }
        val gain = maxNorm / peak
        return ShortArray(filtered.size) { frame ->
            (filtered[frame] * gain * 32768).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }
}
