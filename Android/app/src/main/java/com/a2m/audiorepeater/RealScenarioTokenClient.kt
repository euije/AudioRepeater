package com.a2m.audiorepeater

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class RealScenarioTokenClient(
    private val endpoints: List<String> = DEFAULT_ENDPOINTS
) {
    suspend fun fetchToken(onStatus: (String) -> Unit): Int {
        val (endpoint, initialStatus) = findEndpoint()
        var status = initialStatus
        if (status.optString("phase") !in ACTIVE_PHASES) {
            onStatus("Starting Real-Scenario...")
            status = request(endpoint, "/api/real-scenario/start", "POST")
        }

        val deadline = System.currentTimeMillis() + TOKEN_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            tokenFromStatus(status)?.let { return it }
            val phase = status.optString("phase")
            if (phase == "error") {
                throw IOException(status.optString("error").ifBlank { "Real-Scenario failed." })
            }
            if (phase == "complete") {
                throw IOException("Real-Scenario finished without a test token.")
            }
            onStatus(statusText(phase))
            delay(POLL_INTERVAL_MS)
            status = request(endpoint, "/api/real-scenario/status", "GET")
        }
        throw IOException("Timed out while waiting for a test token.")
    }

    private suspend fun findEndpoint(): Pair<String, JSONObject> {
        var lastError: Exception? = null
        for (endpoint in endpoints) {
            try {
                return endpoint to request(endpoint, "/api/real-scenario/status", "GET")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                lastError = error
            }
        }
        throw IOException("Could not reach the Real-Scenario server.", lastError)
    }

    private suspend fun request(endpoint: String, path: String, method: String): JSONObject =
        withContext(Dispatchers.IO) {
            val connection = URL(endpoint + path).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = REQUEST_TIMEOUT_MS
                connection.readTimeout = REQUEST_TIMEOUT_MS
                connection.setRequestProperty("Accept", "application/json")
                if (method == "POST") {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.outputStream.use { output ->
                        output.write("{\"confirm\":\"RUN_REAL_SCENARIO\"}".toByteArray(Charsets.UTF_8))
                    }
                }
                val responseCode = connection.responseCode
                val stream = if (responseCode in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (responseCode !in 200..299) {
                    val message = runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty()
                    throw IOException(message.ifBlank { "Real-Scenario returned HTTP $responseCode." })
                }
                JSONObject(body)
            } finally {
                connection.disconnect()
            }
        }

    private fun statusText(phase: String): String = when (phase) {
        "starting" -> "Starting Real-Scenario..."
        "awaiting_pin" -> "Waiting for Wallet authentication..."
        "preparing" -> "Preparing Wallet..."
        "authenticated" -> "Waiting for the test token..."
        "closing" -> "Checking the last test token..."
        else -> "Waiting for Real-Scenario..."
    }

    companion object {
        internal val DEFAULT_ENDPOINTS = listOf(
            "http://100.109.99.54:8766",
            "http://165.194.27.186:8766"
        )
        private val ACTIVE_PHASES = setOf("starting", "awaiting_pin", "preparing", "authenticated", "closing")
        private const val REQUEST_TIMEOUT_MS = 10_000
        private const val POLL_INTERVAL_MS = 500L
        private const val TOKEN_TIMEOUT_MS = 180_000L

        internal fun tokenFromStatus(status: JSONObject): Int? {
            val records = status.optJSONArray("records") ?: return null
            val candidates = (0 until records.length()).mapNotNull { index ->
                records.optJSONObject(index)?.let { record ->
                    record.optInt("track", -1) to record.optString("value")
                }
            }
            return tokenFromRecords(candidates)
        }

        internal fun tokenFromRecords(records: List<Pair<Int, String>>): Int? {
            return records.asReversed().sortedBy { (track, _) -> if (track == 2) 0 else 1 }
                .firstNotNullOfOrNull { (_, value) -> parseTokenValue(value) }
        }

        internal fun parseTokenValue(value: String): Int? {
            val trimmed = value.trim()
            TestTokenSignal.parseToken(trimmed)?.let { return it }
            val trackToken = Regex("^;(\\d{1,3})\\?$").matchEntire(trimmed)?.groupValues?.get(1)
            return trackToken?.let(TestTokenSignal::parseToken)
        }
    }
}
