package com.a2m.audiorepeater

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal enum class RepeaterScreen(val label: String) {
    PLAYBACK("Playback"),
    TEST_TOKEN("Apply Test Token")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RepeaterNavigation(
    screen: RepeaterScreen,
    onNavigate: (RepeaterScreen) -> Unit,
    snackbar: SnackbarHostState,
    content: @Composable (PaddingValues) -> Unit
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    BackHandler(enabled = !drawer.isOpen && screen != RepeaterScreen.PLAYBACK) {
        onNavigate(RepeaterScreen.PLAYBACK)
    }
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            ModalDrawerSheet(drawerState = drawer) {
                if (drawer.isOpen || drawer.targetValue == DrawerValue.Open) {
                    Spacer(Modifier.height(12.dp))
                    RepeaterScreen.entries.forEach { destination ->
                        NavigationDrawerItem(
                            label = { Text(destination.label) },
                            selected = screen == destination,
                            onClick = {
                                onNavigate(destination)
                                scope.launch { drawer.close() }
                            },
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
            }
        }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (screen == RepeaterScreen.PLAYBACK) "AudioRepeater" else screen.label) },
                    actions = {
                        IconButton(onClick = { scope.launch { drawer.open() } }) {
                            Icon(Icons.Default.Menu, contentDescription = "Open navigation menu")
                        }
                    }
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
            content = content
        )
    }
}
