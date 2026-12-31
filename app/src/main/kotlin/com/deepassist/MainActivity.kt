package com.deepassist

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deepassist.data.ChatHistoryStore
import com.deepassist.data.ChatSummary
import com.deepassist.data.SecureStore
import com.deepassist.llm.LlmSlot
import com.deepassist.service.AssistantForegroundService
import com.deepassist.ui.AppIcons
import com.deepassist.ui.theme.DeepAssistTheme
import com.deepassist.util.PermissionsHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    // Simple state-based navigation — no nav library needed
    sealed interface Screen {
        data object Home : Screen
        data object Settings : Screen
        data object Memory : Screen
        data class Ai(val slot: LlmSlot) : Screen
        data class Detail(val chatId: String) : Screen

        /** Opened on top of a tab, without the bar at the bottom. */
        val isPage: Boolean get() = this is Detail || this is Ai
    }

    private lateinit var secureStore: SecureStore

    private val currentScreen = mutableStateOf<Screen>(Screen.Home)

    // Bumped on resume / permission results so screens re-read state
    private val refreshTick = mutableIntStateOf(0)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshTick.intValue++
            AssistantForegroundService.start(this)
        }

    private val callLogPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshTick.intValue++
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        secureStore = SecureStore(this)
        AssistantForegroundService.start(this)
        if (!PermissionsHelper.hasAllRuntimePermissions(this)) {
            permissionLauncher.launch(PermissionsHelper.runtimePermissions)
        }
        enableEdgeToEdge()
        setContent {
            DeepAssistTheme {
                // System back goes to Home from any other screen, and to the settings from inside them
                BackHandler(enabled = currentScreen.value != Screen.Home) {
                    currentScreen.value = if (currentScreen.value is Screen.Ai) Screen.Settings else Screen.Home
                    refreshTick.intValue++
                }
                AppScaffold()
            }
        }
    }

    @Composable
    private fun AppScaffold() {
        val screen = currentScreen.value
        val tick = refreshTick.intValue
        val goTo: (Screen) -> Unit = {
            currentScreen.value = it
            refreshTick.intValue++
        }
        // Kept here, so coming back from a chat finds the list where it was left
        var chats by remember { mutableStateOf<List<ChatSummary>?>(null) }
        val chatListState = rememberLazyListState()
        LaunchedEffect(tick) {
            chats = withContext(Dispatchers.IO) {
                runCatching { ChatHistoryStore.get(this@MainActivity).list() }.getOrDefault(emptyList())
            }
        }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                // A chat opened from the list is a full screen of its own, and so is a settings page
                if (!screen.isPage) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.background, tonalElevation = 0.dp) {
                        NavItem("Sohbetler", AppIcons.Chats, screen == Screen.Home) { goTo(Screen.Home) }
                        NavItem("Hafıza", AppIcons.Memory, screen == Screen.Memory) { goTo(Screen.Memory) }
                        NavItem("Ayarlar", AppIcons.Settings, screen == Screen.Settings) { goTo(Screen.Settings) }
                    }
                }
            }
        ) { padding ->
            AnimatedContent(
                targetState = screen,
                modifier = Modifier
                    .padding(padding)
                    .consumeWindowInsets(padding),
                transitionSpec = {
                    // Tabs trade places; a chat comes in from the side it goes back to
                    val opening = targetState.isPage
                    val closing = initialState.isPage
                    if (opening || closing) {
                        val way = if (opening) 1 else -1
                        (fadeIn(tween(220)) + slideInHorizontally(tween(260)) { way * it / 8 }) togetherWith
                            (fadeOut(tween(120)) + slideOutHorizontally(tween(260)) { -way * it / 8 })
                    } else {
                        fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                    }
                },
                label = "screen"
            ) { target ->
                when (target) {
                    is Screen.Home -> HomeScreen(
                        chats = chats,
                        listState = chatListState,
                        refreshTick = tick,
                        onOpenChat = { goTo(Screen.Detail(it)) },
                        onOpenSettings = { goTo(Screen.Settings) }
                    )
                    is Screen.Settings -> SettingsScreen(
                        secureStore = secureStore,
                        refreshTick = tick,
                        onOpenAi = { goTo(Screen.Ai(it)) },
                        onRequestRuntimePermissions = {
                            permissionLauncher.launch(PermissionsHelper.runtimePermissions)
                        },
                        onRequestCallLogPermission = {
                            callLogPermissionLauncher.launch(android.Manifest.permission.READ_CALL_LOG)
                        }
                    )
                    is Screen.Memory -> MemoryScreen()
                    is Screen.Ai -> AiSettingsScreen(secureStore, target.slot, onBack = { goTo(Screen.Settings) })
                    is Screen.Detail -> ChatDetailScreen(
                        chatId = target.chatId,
                        onBack = { goTo(Screen.Home) },
                        onDeleted = { goTo(Screen.Home) }
                    )
                }
            }
        }
    }

    @Composable
    private fun RowScope.NavItem(label: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
        NavigationBarItem(
            selected = selected,
            onClick = onClick,
            icon = { Icon(icon, contentDescription = null) },
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            colors = NavigationBarItemDefaults.colors(
                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                selectedTextColor = MaterialTheme.colorScheme.onSurface,
                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        )
    }

    override fun onResume() {
        super.onResume()
        refreshTick.intValue++
        AssistantForegroundService.start(this)
    }
}
