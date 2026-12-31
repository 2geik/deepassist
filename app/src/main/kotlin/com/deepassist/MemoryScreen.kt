package com.deepassist

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.deepassist.agent.ShortcutStore
import com.deepassist.data.MemoryEntry
import com.deepassist.data.MemoryStore
import com.deepassist.ui.AppIcons
import com.deepassist.ui.EmptyState
import com.deepassist.ui.GroupTitle
import com.deepassist.ui.ScreenHeader
import com.deepassist.ui.ScreenPadding
import com.deepassist.ui.fadingEdges
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Something the user is about to delete, asked about first. */
private class Deletion(val title: String, val text: String, val confirm: String, val run: () -> Unit)

/** What the assistant knows about the user, grouped by the extractor's [Kategori] prefix. */
@Composable
fun MemoryScreen() {
    val context = LocalContext.current
    val store = remember { MemoryStore.get(context) }
    var entries by remember { mutableStateOf(store.list()) }
    var filter by remember { mutableStateOf<String?>(null) }
    var deletion by remember { mutableStateOf<Deletion?>(null) }
    val shortcutStore = remember { ShortcutStore.get(context) }
    var shortcuts by remember { mutableStateOf(shortcutStore.list()) }
    val listState = rememberLazyListState()

    val categories = remember(entries) { entries.mapNotNull { categoryOf(it.text) }.distinct().sortedWith(BY_NAME) }
    val groups = remember(entries, filter) {
        entries
            .filter { filter == null || categoryOf(it.text) == filter }
            .sortedByDescending { maxOf(it.createdAt, it.updatedAt) }
            .groupBy { categoryOf(it.text) ?: OTHER }
            .toSortedMap(compareBy<String> { it == OTHER }.thenComparing(BY_NAME))
    }

    LazyColumn(Modifier.fillMaxSize().fadingEdges(listState, bottom = 28.dp), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "header") {
            ScreenHeader(title = "Hafıza", subtitle = "Asistanın konuşmalardan öğrendikleri")
        }
        if (categories.size > 1) {
            item(key = "filter") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = ScreenPadding, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CategoryChip("Hepsi", filter == null) { filter = null }
                    categories.forEach { category ->
                        CategoryChip(category, filter == category) { filter = if (filter == category) null else category }
                    }
                }
            }
        }
        if (entries.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    title = "Henüz bir şey öğrenmedi",
                    body = "Yakınların, ilgi alanların ve tercihlerin konuştukça burada birikir."
                )
            }
        }
        groups.forEach { (category, facts) ->
            item(key = "c-$category") { GroupTitle(category) }
            items(facts, key = { it.id }) { entry ->
                val body = factOf(entry)
                Fact(
                    text = body,
                    detail = SimpleDateFormat("d MMMM yyyy", Locale("tr", "TR"))
                        .format(Date(maxOf(entry.createdAt, entry.updatedAt))),
                    deleteLabel = "Bu bilgiyi sil",
                    onDelete = {
                        deletion = Deletion("Bu bilgi silinsin mi?", body, "Sil") {
                            store.remove(entry.id)
                            entries = store.list()
                        }
                    }
                )
            }
        }
        if (shortcuts.isNotEmpty()) {
            item(key = "shortcuts") {
                Column {
                    GroupTitle("Öğrendiği yollar")
                    Text(
                        "Telefonda bir kez yaptığı işin yolunu hatırlar, sonrakinde daha hızlı bitirir.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = ScreenPadding).padding(bottom = 4.dp)
                    )
                }
            }
            items(shortcuts, key = { "s-" + it.id }) { shortcut ->
                Fact(
                    text = shortcut.goal,
                    detail = "${shortcut.steps.size} adım, ${shortcut.uses} kez kullanıldı",
                    deleteLabel = "Bu yolu sil",
                    onDelete = {
                        deletion = Deletion("Bu yol silinsin mi?", shortcut.goal, "Sil") {
                            shortcutStore.remove(shortcut.id)
                            shortcuts = shortcutStore.list()
                        }
                    }
                )
            }
        }
        if (entries.isNotEmpty()) {
            item(key = "clear") {
                TextButton(
                    onClick = {
                        deletion = Deletion(
                            "Tüm hafıza silinsin mi?",
                            "Asistan senin hakkında öğrendiği her şeyi unutur. Bu geri alınamaz.",
                            "Hepsini sil"
                        ) {
                            store.clear()
                            entries = emptyList()
                        }
                    },
                    modifier = Modifier.padding(start = 8.dp, top = 24.dp)
                ) {
                    Text("Tüm hafızayı sil", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    deletion?.let { asked ->
        AlertDialog(
            onDismissRequest = { deletion = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            title = { Text(asked.title, style = MaterialTheme.typography.headlineSmall) },
            text = { Text(asked.text, style = MaterialTheme.typography.bodyLarge) },
            confirmButton = {
                TextButton(onClick = {
                    asked.run()
                    deletion = null
                }) { Text(asked.confirm, color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deletion = null }) { Text("Vazgeç") } }
        )
    }
}

@Composable
private fun CategoryChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(vertical = 8.dp)) },
        shape = CircleShape,
        border = null,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary
        )
    )
}

@Composable
private fun Fact(text: String, detail: String, deleteLabel: String, onDelete: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = ScreenPadding, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onDelete) {
            Icon(AppIcons.Trash, contentDescription = deleteLabel, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private const val OTHER = "Diğer"

/** Turkish order: "İlgi alanı" before "Tercih". */
private val BY_NAME: Comparator<String> = Collator.getInstance(Locale("tr", "TR")).let { c -> Comparator { a, b -> c.compare(a, b) } }

private fun factOf(entry: MemoryEntry): String {
    val category = categoryOf(entry.text) ?: return entry.text
    return entry.text.trim().removePrefix("[$category]").trim()
}

private fun categoryOf(text: String): String? =
    Regex("^\\[([^\\]]{2,30})]").find(text.trim())?.groupValues?.get(1)
