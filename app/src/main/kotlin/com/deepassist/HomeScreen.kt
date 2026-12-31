package com.deepassist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.deepassist.data.ChatSummary
import com.deepassist.data.WhatsNew
import com.deepassist.service.AssistantForegroundService
import com.deepassist.service.VoiceActivity
import com.deepassist.ui.EmptyState
import com.deepassist.ui.GroupSheet
import com.deepassist.ui.GroupTitle
import com.deepassist.ui.ReadinessNote
import com.deepassist.ui.ScreenHeader
import com.deepassist.ui.ScreenPadding
import com.deepassist.ui.TalkButton
import com.deepassist.ui.fadingEdges
import com.deepassist.util.Readiness
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** The talk button, then past conversations by day. [chats] is null until they are read. */
@Composable
fun HomeScreen(
    chats: List<ChatSummary>?,
    listState: LazyListState,
    refreshTick: Int,
    onOpenChat: (String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val problems = remember(refreshTick) { Readiness.problems(context) }
    var showWhatsNew by remember { mutableStateOf(WhatsNew.shouldShowCard(context)) }
    val groups = remember(chats) { chats.orEmpty().sortedByDescending { it.updatedAt }.groupBy { dayLabel(it.updatedAt) } }
    val phase by VoiceActivity.phase.collectAsState()
    val level by VoiceActivity.level.collectAsState()

    LazyColumn(Modifier.fillMaxSize().fadingEdges(listState, bottom = 28.dp), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "header") { ScreenHeader(title = "deepAssist") }
        item(key = "talk") {
            TalkButton(phase = phase, level = level, onClick = {
                AssistantForegroundService.trigger(context, AssistantForegroundService.ACTION_TAP_TRIGGER)
            })
        }
        item(key = "ready") { ReadinessNote(problems = problems, onFix = onOpenSettings) }
        if (showWhatsNew) {
            item(key = "news") {
                WhatsNewSheet(onDismiss = {
                    WhatsNew.dismissCard(context)
                    showWhatsNew = false
                })
            }
        }

        if (chats != null && chats.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    title = "Henüz sohbet yok",
                    body = "Konuştukların burada gün gün listelenir. Birine dokunup kaldığın yerden devam edebilirsin."
                )
            }
        }
        groups.forEach { (day, dayChats) ->
            item(key = "h-$day") { GroupTitle(day) }
            items(dayChats, key = { it.id }) { chat -> ChatRow(chat = chat, onClick = { onOpenChat(chat.id) }) }
        }
    }
}

@Composable
private fun WhatsNewSheet(onDismiss: () -> Unit) {
    GroupSheet {
        Column(
            Modifier.padding(start = 18.dp, end = 10.dp, top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Yenilikler", style = MaterialTheme.typography.titleLarge)
            WhatsNew.items.forEach { Text(it, style = MaterialTheme.typography.bodyLarge) }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Tamam") }
        }
    }
}

/** What was asked, then when and what the assistant answered. */
@Composable
private fun ChatRow(chat: ChatSummary, onClick: () -> Unit) {
    val time = remember(chat.updatedAt) { SimpleDateFormat("HH:mm", TURKISH).format(Date(chat.updatedAt)) }
    // Ink, not terracotta: the phone's high contrast text puts a black outline around mid tones
    val timeColor = MaterialTheme.colorScheme.onSurface
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = ScreenPadding, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            chat.title.ifBlank { "Sohbet" },
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = timeColor, fontWeight = FontWeight.SemiBold)) { append(time) }
                if (chat.answer.isNotBlank()) append("   " + chat.answer)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private val TURKISH = Locale("tr", "TR")

private fun dayLabel(timestamp: Long): String {
    val day = Calendar.getInstance().apply { timeInMillis = timestamp }
    val today = Calendar.getInstance()
    val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    fun Calendar.sameDay(other: Calendar) =
        get(Calendar.YEAR) == other.get(Calendar.YEAR) && get(Calendar.DAY_OF_YEAR) == other.get(Calendar.DAY_OF_YEAR)
    return when {
        day.sameDay(today) -> "Bugün"
        day.sameDay(yesterday) -> "Dün"
        else -> SimpleDateFormat("d MMMM EEEE", TURKISH).format(Date(timestamp))
    }
}
