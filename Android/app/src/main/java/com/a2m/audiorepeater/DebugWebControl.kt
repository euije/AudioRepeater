package com.a2m.audiorepeater

import android.os.Process
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** App-private, debug-only mailbox. ADB run-as is required; no network listener. */
@Composable
internal fun DebugWebControl(ready: Boolean, enabled: Boolean = true, onCommand: (JSONObject) -> Unit, status: () -> JSONObject) {
    if (!BuildConfig.DEBUG || !enabled) return
    val context = LocalContext.current.applicationContext
    val latestCommand = rememberUpdatedState(onCommand)
    val latestStatus = rememberUpdatedState(status)
    val latestReady = rememberUpdatedState(ready)
    LaunchedEffect(Unit) {
        val preferences = context.getSharedPreferences("web-control", 0)
        var lastId = preferences.getString("last-id", "") ?: ""
        var acknowledgement = JSONObject().put("id", lastId)
        val commandFile = File(context.filesDir, "web-control.json")
        while (isActive) {
            if (latestReady.value) {
                val command = withContext(Dispatchers.IO) {
                    runCatching { JSONObject(commandFile.readText()) }.getOrNull()
                }
                if (command != null && command.optString("id").matches(Regex("[a-f0-9-]{36}")) && command.optString("id") != lastId) {
                    lastId = command.getString("id")
                    // Consume before dispatch so a process restart never repeats Play.
                    withContext(Dispatchers.IO) { check(preferences.edit().putString("last-id", lastId).commit()) }
                    acknowledgement = JSONObject().put("id", lastId)
                    runCatching {
                        require(kotlin.math.abs(System.currentTimeMillis() - command.getLong("created_at")) < 30000) { "Web command expired; retry from the viewer." }
                        latestCommand.value(command)
                    }.onSuccess { acknowledgement.put("ok", true) }
                        .onFailure { acknowledgement.put("ok", false).put("error", it.message ?: "Web command failed") }
                }
            }
            val snapshot = latestStatus.value().put("protocol_version", 1).put("pid", Process.myPid())
                .put("ready", latestReady.value).put("updated_at", System.currentTimeMillis()).put("last_command", acknowledgement)
            withContext(Dispatchers.IO) {
                val temporary = File(context.filesDir, "web-status.tmp")
                temporary.writeText(snapshot.toString())
                check(temporary.renameTo(File(context.filesDir, "web-status.json")))
            }
            delay(250)
        }
    }
}
