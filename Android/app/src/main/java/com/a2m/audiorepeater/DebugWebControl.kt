package com.a2m.audiorepeater

import android.os.Process
import android.os.FileObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** ADB-only private mailbox. File events dispatch commands without a polling delay. */
@Composable
internal fun DebugWebControl(ready: Boolean, enabled: Boolean = true, onCommand: (JSONObject) -> Unit, status: () -> JSONObject) {
    if (!BuildConfig.DEBUG || !enabled) return
    val context = LocalContext.current.applicationContext
    val latestCommand = rememberUpdatedState(onCommand)
    val latestStatus = rememberUpdatedState(status)
    val latestReady = rememberUpdatedState(ready)
    val wake = remember { Channel<Unit>(Channel.CONFLATED) }
    SideEffect { wake.trySend(Unit) }
    LaunchedEffect(Unit) {
        val preferences = context.getSharedPreferences("web-control", 0)
        val sessions = WebSessionGate(preferences.getStringSet("cancelled-sessions", emptySet()).orEmpty())
        val appUpdate = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        var lastId = preferences.getString("last-id", "") ?: ""
        var lastStopId = preferences.getString("last-stop-id", "") ?: ""
        var acknowledgement = JSONObject().put("id", lastId)
        var stopAcknowledgement = JSONObject().put("id", lastStopId)
        fun valid(value: JSONObject?) = value != null && value.optString("id").matches(Regex("[a-f0-9-]{36}"))
        val observer = object : FileObserver(context.filesDir.path, MOVED_TO or CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                if (path == "web-control.json" || path == "web-stop.json") wake.trySend(Unit)
            }
        }
        observer.startWatching()
        try {
            while (isActive) {
                val commands = withContext(Dispatchers.IO) {
                    listOf("web-stop.json", "web-control.json").map { name ->
                        runCatching { JSONObject(File(context.filesDir, name).readText()) }.getOrNull()
                    }
                }
                val stop = commands[0]
                if (valid(stop) && stop!!.getString("id") != lastStopId) {
                    lastStopId = stop.getString("id")
                    stopAcknowledgement = JSONObject().put("id", lastStopId).put("session_id", stop.optString("session_id"))
                    runCatching {
                        val session = stop.getString("session_id")
                        require(session.matches(Regex("[a-f0-9-]{36}")))
                        val stopActive = sessions.stop(session, latestStatus.value().optInt("playback_generation"))
                        // Stop audio before persisting the cancellation receipt.
                        if (stopActive) latestCommand.value(JSONObject().put("action", "stop"))
                        withContext(Dispatchers.IO) {
                            check(preferences.edit().putString("last-stop-id", lastStopId)
                                .putStringSet("cancelled-sessions", sessions.cancelled.toSet()).commit())
                        }
                    }.onSuccess { stopAcknowledgement.put("ok", true) }
                        .onFailure { stopAcknowledgement.put("ok", false).put("error", it.message) }
                }
                val command = commands[1]
                if (latestReady.value && valid(command) && command!!.getString("id") != lastId) {
                    lastId = command.getString("id")
                    acknowledgement = JSONObject().put("id", lastId)
                    runCatching {
                        // Consume before Play so a process restart never replays it.
                        withContext(Dispatchers.IO) { check(preferences.edit().putString("last-id", lastId).commit()) }
                        require(kotlin.math.abs(System.currentTimeMillis() - command.getLong("created_at")) < 30000) { "Web command expired; retry from the viewer." }
                        if (command.optString("action") == "play") {
                            val session = command.optString("session_id", lastId)
                            if (session in sessions.cancelled) acknowledgement.put("cancelled", true)
                            sessions.start(session)
                        }
                        if (command.optString("action") != "ping") latestCommand.value(command)
                        if (command.optString("action") == "play") sessions.bindGeneration(latestStatus.value().optInt("playback_generation"))
                    }.onSuccess { acknowledgement.put("ok", true) }
                        .onFailure { acknowledgement.put("ok", false).put("error", it.message ?: "Web command failed") }
                }
                val snapshot = latestStatus.value().put("protocol_version", 1).put("control_version", 2)
                    .put("app_update_time", appUpdate).put("pid", Process.myPid())
                    .put("session_id", sessions.active ?: JSONObject.NULL).put("last_stop", stopAcknowledgement)
                    .put("ready", latestReady.value).put("updated_at", System.currentTimeMillis()).put("last_command", acknowledgement)
                withContext(Dispatchers.IO) {
                    val temporary = File(context.filesDir, "web-status.tmp")
                    temporary.writeText(snapshot.toString())
                    check(temporary.renameTo(File(context.filesDir, "web-status.json")))
                }
                // File events and UI state changes wake immediately; this is only a heartbeat.
                withTimeoutOrNull(1000) { wake.receive() }
            }
        } finally { observer.stopWatching() }
    }
}
