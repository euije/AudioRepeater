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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
    onAdd: (Int, Int, DoubleArray) -> Unit,
    showError: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var campaignExpanded by remember { mutableStateOf(false) }
    var lengthExpanded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var loadingToken by remember { mutableStateOf(false) }
    var realScenarioStatus by remember { mutableStateOf<String?>(null) }
    val token = TestTokenSignal.parseToken(tokenText)
    val selectedFilter = filters[selectedLength]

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
                realScenarioStatus = "Connecting to Real-Scenario..."
                scope.launch {
                    try {
                        val fetchedToken = RealScenarioTokenClient().fetchToken { message ->
                            realScenarioStatus = message
                        }
                        onTokenChange(fetchedToken.toString())
                        realScenarioStatus = "Loaded test token $fetchedToken."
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
            Text(if (loadingToken) "Waiting for test token..." else "Get token from Real-Scenario")
        }
        realScenarioStatus?.let { message -> Text(message) }
        OutlinedTextField(
            value = tokenText,
            onValueChange = { value ->
                if (value.length <= 3 && value.all { it in '0'..'9' }) onTokenChange(value)
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Test token") },
            supportingText = { Text("Enter a lab token from 0 to 255. Odd parity and LRC are added before F2F synthesis.") },
            isError = tokenText.isNotEmpty() && token == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true
        )
        Button(
            onClick = { onAdd(checkNotNull(token), selectedLength, checkNotNull(selectedFilter)) },
            enabled = canAdd && token != null && selectedFilter != null && !loading
        ) {
            Text("Generate and add to playlist")
        }
    }
}
