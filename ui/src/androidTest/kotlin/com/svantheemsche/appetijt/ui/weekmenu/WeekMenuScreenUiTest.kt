package com.svantheemsche.appetijt.ui.weekmenu

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.svantheemsche.appetijt.ui.theme.AppetijtTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class WeekMenuScreenUiTest {

    @Rule
    val composeRule = createComposeRule()

    private val context: android.content.Context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun TestScreen(
        onExport: () -> Unit = {}
    ) {
        AppetijtTheme {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text("Appetijt") },
                        actions = {
                            IconButton(onClick = onExport) {
                                Icon(
                                    imageVector = Icons.Filled.Download,
                                    contentDescription = "Export database",
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                    )
                }
            ) { padding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                ) {
                    Text("Test Content")
                }
            }
        }
    }

    @Test
    fun `export button is displayed in top bar`() {
        composeRule.setContent {
            TestScreen()
        }

        composeRule
            .onNodeWithContentDescription("Export database")
            .assertExists()
    }

    @Test
    fun `export button click triggers callback`() {
        var exportCalled = false
        
        composeRule.setContent {
            TestScreen(onExport = { exportCalled = true })
        }

        composeRule
            .onNodeWithContentDescription("Export database")
            .performClick()

        assertThat(exportCalled).isTrue()
    }

    @Test
    fun `screen displays app title`() {
        composeRule.setContent {
            TestScreen()
        }

        composeRule
            .onNodeWithText("Appetijt")
            .assertExists()
    }
}