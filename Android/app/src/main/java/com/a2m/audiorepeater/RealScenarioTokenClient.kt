package com.a2m.audiorepeater

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class RealScenarioTokenClient(
    private val endpoints: List<String> = DEFAULT_ENDPOINTS
) {
    suspend fun fetchTrack2(onAuthenticated: (Long) -> Unit): String {
        val (endpoint, initialStatus) = findEndpoint()
        var status = initialStatus
        if (status.optString("phase") !in ACTIVE_PHASES) {
            status = request(endpoint, "/api/real-scenario/start", "POST")
        }

        val authenticationTimeout = System.currentTimeMillis() + AUTHENTICATION_TIMEOUT_MS
        var deadlineAt = parseDeadlineAt(status.optString("deadline_at"))
        while (deadlineAt == null && System.currentTimeMillis() < authenticationTimeout) {
            throwIfFailed(status)
            delay(POLL_INTERVAL_MS)
            status = request(endpoint, "/api/real-scenario/status", "GET")
            deadlineAt = parseDeadlineAt(status.optString("deadline_at"))
        }
        val authenticatedDeadline = deadlineAt
            ?: throw IOException("Timed out while waiting for Wallet authentication.")
        onAuthenticated(authenticatedDeadline)

        val tokenTimeout = authenticatedDeadline + TOKEN_GRACE_MS
        while (System.currentTimeMillis() <= tokenTimeout) {
            track2FromStatus(status)?.let { return it }
            throwIfFailed(status)
            delay(POLL_INTERVAL_MS)
            status = request(endpoint, "/api/real-scenario/status", "GET")
        }
        track2FromStatus(status)?.let { return it }
        throw IOException("No Track 2 token was available during the authenticated interval.")
    }

    private fun throwIfFailed(status: JSONObject) {
        if (status.optString("phase") == "error") {
            throw IOException(status.optString("error").ifBlank { "Real-Scenario failed." })
        }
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

    companion object {
        internal val DEFAULT_ENDPOINTS = listOf(
            "http://100.109.99.54:8766",
            "http://165.194.27.186:8766"
        )
        private val ACTIVE_PHASES = setOf("starting", "awaiting_pin", "preparing", "authenticated", "closing")
        private const val REQUEST_TIMEOUT_MS = 10_000
        private const val POLL_INTERVAL_MS = 500L
        private const val AUTHENTICATION_TIMEOUT_MS = 180_000L
        private const val TOKEN_GRACE_MS = 5_000L

        internal fun parseDeadlineAt(value: String): Long? =
            runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()

        internal fun remainingSeconds(deadlineAt: Long, now: Long): Double =
            ((deadlineAt - now).coerceAtLeast(0L)) / 1000.0

        internal fun track2FromStatus(status: JSONObject): String? {
            val records = status.optJSONArray("records") ?: return null
            val candidates = (0 until records.length()).mapNotNull { index ->
                records.optJSONObject(index)?.let { record ->
                    record.optInt("track", -1) to record.optString("value")
                }
            }
            return track2FromRecords(candidates)
        }

        internal fun track2FromRecords(records: List<Pair<Int, String>>): String? {
            return records.asReversed().firstNotNullOfOrNull { (track, value) ->
                if (track == 2) TestTokenSignal.parseTrack2(value.trim()) else null
            }
        }
    }
}
