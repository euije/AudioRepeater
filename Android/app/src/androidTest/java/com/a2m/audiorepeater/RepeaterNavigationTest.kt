package com.a2m.audiorepeater

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.a2m.audiorepeater.ui.theme.AudioRepeaterTheme
import org.junit.Rule
import org.junit.Test

class RepeaterNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun menuOpensFromBothScreens() {
        compose.setContent {
            AudioRepeaterTheme {
                var screen by remember { mutableStateOf(RepeaterScreen.PLAYBACK) }
                val snackbar = remember { SnackbarHostState() }
                RepeaterNavigation(screen, { screen = it }, snackbar) {
                    Text(if (screen == RepeaterScreen.PLAYBACK) "Queue content" else "Test token form")
                }
            }
        }

        compose.onNodeWithContentDescription("Open navigation menu").performClick()
        compose.onNodeWithText("Apply Test Token").assertIsDisplayed().performClick()
        compose.onNodeWithText("Test token form").assertIsDisplayed()

        compose.onNodeWithContentDescription("Open navigation menu").performClick()
        compose.onNodeWithText("Playback").assertIsDisplayed().performClick()
        compose.onNodeWithText("Queue content").assertIsDisplayed()
    }
}
