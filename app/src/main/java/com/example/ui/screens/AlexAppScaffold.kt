package com.example.ui.screens

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.ui.components.AlexAtmosphericBackground
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.ui.AlexViewModel

const val ROUTE_ASSISTANT = "assistant"
const val ROUTE_ACTIONS = "actions"
const val ROUTE_CONTROL = "control"

private data class NavDestinationItem(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

@Composable
fun AlexAppScaffold(viewModel: AlexViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshSystemStatus()
    }

    LaunchedEffect(uiState.snackbarMessage) {
        val msg = uiState.snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    LaunchedEffect(uiState.voiceState.voiceError) {
        val err = uiState.voiceState.voiceError
        if (!err.isNullOrBlank()) {
            snackbarHostState.showSnackbar(err)
            viewModel.dismissVoiceError()
        }
    }

    val destinations = remember {
        listOf(
            NavDestinationItem(
                route = ROUTE_ASSISTANT,
                labelRes = R.string.nav_assistant,
                selectedIcon = Icons.Rounded.AutoAwesome,
                unselectedIcon = Icons.Outlined.AutoAwesome,
                testTag = "nav_tab_assistant"
            ),
            NavDestinationItem(
                route = ROUTE_ACTIONS,
                labelRes = R.string.nav_actions,
                selectedIcon = Icons.Rounded.Bolt,
                unselectedIcon = Icons.Outlined.Bolt,
                testTag = "nav_tab_actions"
            ),
            NavDestinationItem(
                route = ROUTE_CONTROL,
                labelRes = R.string.nav_settings,
                selectedIcon = Icons.Rounded.Tune,
                unselectedIcon = Icons.Outlined.Tune,
                testTag = "nav_tab_control"
            )
        )
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: ROUTE_ASSISTANT

    fun navigateTo(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    AlexAtmosphericBackground(
        isDark = uiState.settings.darkThemeEnabled,
        isActive = uiState.isProcessing || uiState.voiceState.isListening || uiState.voiceState.isSpeaking
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp

            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                bottomBar = {
                    if (!useRail) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
                            windowInsets = WindowInsets.navigationBars
                        ) {
                            destinations.forEach { dest ->
                                val selected = currentRoute == dest.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTo(dest.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(dest.labelRes)) },
                                    modifier = Modifier.testTag(dest.testTag)
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (useRail) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f)
                        ) {
                        destinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = ROUTE_ASSISTANT,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(ROUTE_ASSISTANT) {
                        AssistantScreen(
                            uiState = uiState,
                            onInputChanged = viewModel::updateInputDraft,
                            onSendCommand = { cmd -> viewModel.sendCommand(cmd) },
                            onStartVoice = viewModel::startVoiceListening,
                            onStopVoice = viewModel::stopVoiceListening,
                            onToggleSpeakReplies = viewModel::setSpeakReplies,
                            onClearChat = viewModel::clearChat,
                            onReRunAction = viewModel::reRunAction,
                            onSpeakText = viewModel::speakMessage,
                            onPlayIntro = viewModel::playIntroGreeting,
                            onStopSpeaking = viewModel::stopSpeaking,
                            onCopyText = viewModel::copyText,
                            onOpenAccessibilitySettings = viewModel::openAccessibilitySettings,
                            onContactsPermissionResult = viewModel::refreshSystemStatus,
                            onMicDenied = {
                                viewModel.showSnackbar("Microphone permission is needed for voice commands.")
                            }
                        )
                    }
                    composable(ROUTE_ACTIONS) {
                        CapabilitiesScreen(
                            routines = uiState.routines,
                            installedAppsCount = uiState.systemStatus.installedAppsCount,
                            onRunCommand = { cmd ->
                                navigateTo(ROUTE_ASSISTANT)
                                viewModel.sendCommand(cmd)
                            },
                            onAddRoutine = viewModel::addRoutine,
                            onDeleteRoutine = viewModel::deleteRoutine
                        )
                    }
                    composable(ROUTE_CONTROL) {
                        ControlScreen(
                            uiState = uiState,
                            onOpenAccessibilitySettings = viewModel::openAccessibilitySettings,
                            onToggleAutoSend = viewModel::setAutoSendAccessibility,
                            onToggleSpeakReplies = viewModel::setSpeakReplies,
                            onPlayIntroVoice = viewModel::playIntroGreeting,
                            onSaveElevenLabsConfig = viewModel::saveElevenLabsConfig,
                            onSelectVoiceLocale = viewModel::setVoiceLanguageTag,
                            onToggleDarkTheme = viewModel::setDarkThemeEnabled,
                            onPermissionsChanged = viewModel::refreshSystemStatus
                        )
                    }
                }
            }
        }
    }
    }
}
