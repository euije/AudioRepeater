package com.a2m.audiorepeater

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.io.FileNotFoundException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TestTokenScreen(
    padding: PaddingValues,
    tokenText: String,
    onTokenChange: (String) -> Unit,
    filters: Map<Int, DoubleArray>,
    onFiltersLoaded: (Map<Int, DoubleArray>) -> Unit,
    selectedLength: Int,
    onLengthChange: (Int) -> Unit,
    canAdd: Boolean,
    onAdd: (String, Int, DoubleArray, Double) -> Unit,
    showError: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var campaignExpanded by remember { mutableStateOf(false) }
    var lengthExpanded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var loadingToken by remember { mutableStateOf(false) }
    var realScenarioStatus by remember { mutableStateOf<String?>(null) }
    var realScenarioDeadlineAt by remember { mutableStateOf<Long?>(null) }
    var realScenarioRemainingSeconds by remember { mutableStateOf<Double?>(null) }
    var maxNormText by rememberSaveable { mutableStateOf("1.0") }
    val track2 = TestTokenSignal.parseTrack2(tokenText)
    val maxNorm = TestTokenSignal.parseMaxNorm(maxNormText)
    val selectedFilter = filters[selectedLength]

    LaunchedEffect(realScenarioDeadlineAt) {
        val deadlineAt = realScenarioDeadlineAt ?: return@LaunchedEffect
        do {
            realScenarioRemainingSeconds = RealScenarioTokenClient.remainingSeconds(
                deadlineAt,
                System.currentTimeMillis()
            )
            if (realScenarioRemainingSeconds == 0.0) break
            delay(100)
        } while (true)
    }

    LaunchedEffect(Unit) {
        if (filters.isNotEmpty()) return@LaunchedEffect
        loading = true
        try {
            onFiltersLoaded(withContext(Dispatchers.IO) {
                context.assets.open(TestTokenSignal.ASSET).use(TestTokenSignal::readFilters)
            })
        } catch (_: FileNotFoundException) {
            // Portable builds load the report through Android's file picker.
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            showError("Could not load the bundled c0240 filter report")
        } finally {
            loading = false
        }
    }
    val reportPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            loading = true
            scope.launch {
                try {
                    onFiltersLoaded(withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openInputStream(uri)).use(TestTokenSignal::readFilters)
                    })
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    showError("Select a valid c0240 final filter report (filter_responses.json)")
                } finally {
                    loading = false
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ExposedDropdownMenuBox(campaignExpanded, { campaignExpanded = it }) {
            OutlinedTextField(
                value = TestTokenSignal.CAMPAIGN,
                onValueChange = {},
                modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                readOnly = true,
                label = { Text("Campaign") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(campaignExpanded) }
            )
            ExposedDropdownMenu(campaignExpanded, { campaignExpanded = false }) {
                DropdownMenuItem(text = { Text(TestTokenSignal.CAMPAIGN) }, onClick = { campaignExpanded = false })
            }
        }
        if (filters.isEmpty()) {
            OutlinedButton(onClick = { reportPicker.launch(arrayOf("application/json", "text/plain")) }, enabled = !loading) {
                Text(if (loading) "Loading filters…" else "Import c0240 filter report")
            }
        }
        ExposedDropdownMenuBox(lengthExpanded, { lengthExpanded = it && !loading && filters.isNotEmpty() }) {
            OutlinedTextField(
                value = if (selectedFilter != null) "G$selectedLength" else "",
                onValueChange = {},
                modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = !loading && filters.isNotEmpty())
                    .fillMaxWidth(),
                readOnly = true,
                enabled = !loading && filters.isNotEmpty(),
                label = { Text("Filter length") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(lengthExpanded) }
            )
            ExposedDropdownMenu(lengthExpanded, { lengthExpanded = false }) {
                filters.keys.forEach { length ->
                    DropdownMenuItem(text = { Text("G$length") }, onClick = {
                        onLengthChange(length)
                        lengthExpanded = false
                    })
                }
            }
        }
        OutlinedButton(
            onClick = {
                loadingToken = true
                realScenarioStatus = "Waiting for Wallet authentication..."
                realScenarioDeadlineAt = null
                realScenarioRemainingSeconds = null
                scope.launch {
                    try {
                        val fetchedToken = RealScenarioTokenClient().fetchTrack2 { deadlineAt ->
                            realScenarioDeadlineAt = deadlineAt
                            realScenarioStatus = "Wallet authenticated. Waiting for Track 2 token..."
                        }
                        onTokenChange(fetchedToken)
                        realScenarioStatus = "Loaded Track 2 token."
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        realScenarioStatus = null
                        showError(error.message ?: "Could not load the test token")
                    } finally {
                        loadingToken = false
                    }
                }
            },
            enabled = !loadingToken,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (loadingToken) "Waiting for Track 2 token..." else "Get token from Real-Scenario")
        }
        realScenarioStatus?.let { message -> Text(message) }
        realScenarioRemainingSeconds?.let { remaining ->
            Text("Remaining time: ${String.format(Locale.US, "%.1f", remaining)} s")
        }
        OutlinedTextField(
            value = tokenText,
            onValueChange = { value ->
                if (value.length <= 80 && value.all(TestTokenSignal::isTrack2Character)) onTokenChange(value)
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Track 2 token") },
            isError = tokenText.isNotEmpty() && track2 == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            singleLine = true
        )
        OutlinedTextField(
            value = maxNormText,
            onValueChange = { value ->
                val normalized = value.replace(',', '.')
                if (normalized.length <= 8 && normalized.count { it == '.' } <= 1 &&
                    normalized.all { it.isDigit() || it == '.' }) maxNormText = normalized
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Max norm") },
            isError = maxNormText.isNotEmpty() && maxNorm == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true
        )
        Button(
            onClick = { onAdd(checkNotNull(track2), selectedLength, checkNotNull(selectedFilter), checkNotNull(maxNorm)) },
            enabled = canAdd && track2 != null && selectedFilter != null && maxNorm != null && !loading
        ) {
            Text("Generate and add to playlist")
        }
    }
}
