package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.configureAppCheck
import com.example.ui.AlexViewModel
import com.example.ui.screens.AlexAppScaffold
import com.example.ui.theme.AlexTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before any UI or ViewModel creation.
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            val alexViewModel: AlexViewModel = viewModel()
            val uiState by alexViewModel.uiState.collectAsStateWithLifecycle()

            AlexTheme(darkTheme = uiState.settings.darkThemeEnabled) {
                AlexAppScaffold(viewModel = alexViewModel)
            }
        }
    }
}
