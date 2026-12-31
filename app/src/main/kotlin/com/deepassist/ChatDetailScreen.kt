package com.deepassist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.deepassist.data.ChatHistoryStore
import com.deepassist.data.ChatMessage
import com.deepassist.service.AssistantForegroundService
import com.deepassist.service.VoiceActivity
import com.deepassist.ui.AnswerText
import com.deepassist.ui.AppIcons
import com.deepassist.ui.PrimaryButton
import com.deepassist.ui.ScreenHeader
import com.deepassist.ui.ScreenPadding
import com.deepassist.ui.UserBubble
import com.deepassist.ui.VoiceBars
import com.deepassist.ui.fadingEdges
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatDetailScreen(chatId: String, onBack: () -> Unit, onDeleted: () -> Unit) {
    val context = LocalContext.current
    val store = remember { ChatHistoryStore.get(context) }
    val record by remember { mutableStateOf(store.load(chatId)) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val messages = record?.messages.orEmpty()
    val listState = rememberLazyListState()

    // Open at the latest message, like a chat app
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.scrollToItem(messages.size - 1)
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            title = record?.title?.ifBlank { null } ?: "Sohbet",
            onBack = onBack,
            actions = {
                IconButton(onClick = { showDeleteConfirm = true }) {
                    Icon(AppIcons.Trash, contentDescription = "Sohbeti sil", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        )

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .fadingEdges(listState, bottom = 24.dp),
            state = listState,
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, top = 4.dp, bottom = 20.dp)
        ) {
            itemsIndexed(messages) { i, msg ->
                val earlier = messages.getOrNull(i - 1)
                Column {
                    // The time only where the conversation paused, not under every line
                    if (earlier == null || msg.ts - earlier.ts > PAUSE_MS) PauseTime(msg.ts)
                    Message(msg, afterOther = earlier != null && earlier.role != msg.role)
                }
            }
        }

        PrimaryButton(
            text = "Sohbete devam et",
            onClick = { AssistantForegroundService.resumeChat(context, chatId) },
            modifier = Modifier
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 12.dp),
            leading = {
                VoiceBars(VoiceActivity.Phase.IDLE, 0f, height = 24.dp, color = MaterialTheme.colorScheme.onPrimary)
            }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            title = { Text("Sohbet silinsin mi?", style = MaterialTheme.typography.headlineSmall) },
            text = { Text("Bu sohbet kalıcı olarak silinir.", style = MaterialTheme.typography.bodyLarge) },
            confirmButton = {
                TextButton(onClick = {
                    store.delete(chatId)
                    showDeleteConfirm = false
                    onDeleted()
                }) { Text("Sil", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Vazgeç") }
            }
        )
    }
}

@Composable
private fun PauseTime(ts: Long) {
    Text(
        SimpleDateFormat("d MMMM, HH:mm", Locale("tr", "TR")).format(Date(ts)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 2.dp)
    )
}

@Composable
private fun Message(msg: ChatMessage, afterOther: Boolean) {
    SelectionContainer(Modifier.padding(top = if (afterOther) 16.dp else 8.dp)) {
        if (msg.role == "user") UserBubble(msg.text) else AnswerText(msg.text)
    }
}

/** A gap this long starts a new part of the conversation. */
private const val PAUSE_MS = 10 * 60 * 1000L
