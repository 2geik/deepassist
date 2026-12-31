package com.deepassist

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.deepassist.data.SecureStore
import com.deepassist.llm.LlmPreset
import com.deepassist.llm.LlmSetup
import com.deepassist.llm.LlmSlot
import com.deepassist.ui.GroupSheet
import com.deepassist.ui.GroupTitle
import com.deepassist.ui.PrimaryButton
import com.deepassist.ui.ScreenHeader
import com.deepassist.ui.ScreenPadding
import com.deepassist.ui.fadingEdges
import com.deepassist.util.CreditWatch
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Pick a provider, paste its key, choose a model, try it: one key runs the whole app. The same page sets up the backup. */
@Composable
fun AiSettingsScreen(secureStore: SecureStore, slot: LlmSlot, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()

    var saved by remember { mutableStateOf(secureStore.userPreset(slot)) }
    var preset by remember { mutableStateOf(saved) }
    var picking by remember { mutableStateOf(saved == null) }
    var key by remember { mutableStateOf(saved?.let { secureStore.savedKey(slot, it) }.orEmpty()) }
    var model by remember { mutableStateOf(saved?.let { secureStore.savedModel(slot, it) }.orEmpty()) }
    var url by remember { mutableStateOf(secureStore.customUrl(slot)) }
    var keyVisible by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf<List<String>?>(null) }
    var search by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var canSaveAnyway by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    // What was found out belongs to the values it was found out with
    fun changed() {
        job?.cancel()
        busy = null
        message = null
        canSaveAnyway = false
    }

    fun choose(chosen: LlmPreset) {
        changed()
        preset = chosen
        key = secureStore.savedKey(slot, chosen)
        model = secureStore.savedModel(slot, chosen)
        models = null
        keyVisible = false
        picking = false
    }

    fun save(chosen: LlmPreset) {
        secureStore.saveLlm(slot, chosen, key.trim(), model.trim(), url.trim())
        CreditWatch.forget(slot.account)
        saved = chosen
        canSaveAnyway = false
    }

    /** The other slot already holds just this model. */
    fun isOther(chosen: LlmPreset): Boolean {
        val other = LlmSlot.entries.first { it != slot }
        if (secureStore.userPreset(other) != chosen || secureStore.savedModel(other, chosen) != model.trim()) return false
        return chosen != LlmPreset.CUSTOM || LlmPreset.baseOf(secureStore.customUrl(other)) == LlmPreset.baseOf(url)
    }

    /** What is still missing before anything can be asked of the provider. */
    fun missing(chosen: LlmPreset, needsModel: Boolean): String? = when {
        chosen == LlmPreset.CUSTOM && LlmPreset.baseOf(url) == null -> "Adres https:// ile başlamalı, örneğin https://ornek.com/v1"
        key.isBlank() -> "Önce API anahtarını yapıştır."
        key.trim().any { it.isWhitespace() || it.code > 126 } -> "Anahtarda boşluk ya da geçersiz bir harf var. Yeniden kopyala."
        needsModel && model.isBlank() -> "Bir model adı yaz ya da listeden seç."
        needsModel && isOther(chosen) -> "Ana ve yedek aynı model olamaz. Başka bir model seç."
        else -> null
    }

    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .fadingEdges(scroll, bottom = 28.dp)
            .verticalScroll(scroll)
    ) {
        ScreenHeader(title = if (slot == LlmSlot.MAIN) "Ana model" else "Yedek model", onBack = onBack)
        Text(
            if (slot == LlmSlot.MAIN) {
                "Bir sağlayıcı seç ve kendi API anahtarını gir. Tek anahtar bütün uygulama için yeterli. " +
                    "Ücreti sağlayıcı senin hesabından alır."
            } else {
                "Ana model hata verirse, cevap vermezse ya da bakiyesi biterse bu model devreye girer. " +
                    "Başka bir sağlayıcıdan ya da aynı sağlayıcının başka bir modeli olabilir."
            },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = ScreenPadding)
        )

        GroupTitle("Sağlayıcı")
        val current = preset
        GroupSheet {
            if (picking || current == null) {
                Column(Modifier.selectableGroup()) {
                    LlmPreset.entries.forEach { ProviderRow(it, selected = it == current) { choose(it) } }
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(current.label, style = MaterialTheme.typography.titleMedium)
                        if (saved == current) Muted("Şu an kullanılıyor")
                    }
                    TextButton(onClick = { picking = true }) { Text("Değiştir", style = MaterialTheme.typography.labelLarge) }
                }
            }
        }
        if (current == null || picking) {
            Spacer(Modifier.padding(bottom = 24.dp))
            return@Column
        }

        if (current == LlmPreset.CUSTOM) {
            GroupTitle("Adres")
            Field(
                value = url,
                onChange = { url = it; changed() },
                label = "Servisin adresi",
                help = "OpenAI uyumlu olmalı, örneğin https://ornek.com/v1",
                keyboard = KeyboardType.Uri
            )
        }

        GroupTitle("API anahtarı")
        Field(
            value = key,
            onChange = { key = it; changed() },
            label = "${if (current == LlmPreset.CUSTOM) "Sağlayıcı" else current.label} anahtarı",
            help = "Anahtar bu telefonda saklanır ve yalnızca seçtiğin sağlayıcıya gönderilir.",
            keyboard = KeyboardType.Password,
            hidden = !keyVisible
        )
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { keyVisible = !keyVisible }) { Text(if (keyVisible) "Anahtarı gizle" else "Anahtarı göster") }
            if (current.keyPage.isNotEmpty()) {
                TextButton(onClick = {
                    val opened = runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(current.keyPage)))
                    }.isSuccess
                    if (!opened) message = "Tarayıcı açılamadı. Adres: ${current.keyPage}"
                }) { Text("Anahtar al") }
            }
        }

        GroupTitle("Model")
        Field(
            value = model,
            onChange = { model = it; changed() },
            label = "Model adı",
            help = "Araç kullanabilen ve resim görebilen bir model olmalı.",
            keyboard = KeyboardType.Ascii
        )
        val list = models
        if (list == null) {
            TextButton(
                enabled = busy == null,
                onClick = {
                    changed()
                    message = missing(current, needsModel = false)
                    if (message == null) {
                        busy = "Modeller getiriliyor"
                        job = scope.launch {
                            LlmSetup.models(current.build(model, url), key.trim())
                                .onSuccess {
                                    search = ""
                                    if (it.isEmpty()) message = "Sağlayıcı model listesi vermedi. Model adını elle yaz." else models = it
                                }
                                .onFailure { message = it.message }
                            busy = null
                        }
                    }
                },
                modifier = Modifier.padding(horizontal = 12.dp)
            ) { Text("Listeden seç") }
        } else {
            Field(value = search, onChange = { search = it }, label = "${list.size} modelde ara", keyboard = KeyboardType.Ascii)
            val found = list.filter { search.trim().lowercase() in it.lowercase() }
            GroupSheet {
                found.take(SHOWN).forEach { id ->
                    Text(
                        id,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) {
                                changed()
                                model = id
                                models = null
                            }
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 18.dp, vertical = 12.dp)
                    )
                }
                if (found.size != list.size || found.size > SHOWN) {
                    Muted(
                        when {
                            found.isEmpty() -> "Bu adla model yok"
                            found.size > SHOWN -> "${found.size - SHOWN} model daha var, aramayı daralt"
                            else -> "${found.size} model"
                        },
                        Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                    )
                }
            }
            TextButton(onClick = { models = null }, modifier = Modifier.padding(horizontal = 12.dp)) { Text("Listeyi kapat") }
        }

        // Read out by TalkBack as it changes: the result of the test is all this page is about
        val status = busy ?: message
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = ScreenPadding, vertical = 10.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (busy != null) {
                CircularProgressIndicator(Modifier.padding(end = 14.dp).width(22.dp).heightIn(max = 22.dp), strokeWidth = 2.5.dp)
            }
            if (status != null) Text(status, style = MaterialTheme.typography.titleMedium)
        }

        PrimaryButton(
            text = "Dene ve kaydet",
            onClick = {
                if (busy != null) return@PrimaryButton
                changed()
                message = missing(current, needsModel = true)
                if (message == null) {
                    busy = "Deneniyor, birkaç saniye sürebilir"
                    job = scope.launch {
                        val result = LlmSetup.test(current.build(model.trim(), url), key.trim(), redSquare())
                        busy = null
                        message = result.message
                        if (result.ok) save(current) else canSaveAnyway = true
                    }
                }
            },
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            if (canSaveAnyway) {
                TextButton(onClick = {
                    save(current)
                    message = "Kaydedildi, ama deneme başarısız olmuştu."
                }) { Text("Yine de kaydet") }
            }
            if (slot == LlmSlot.BACKUP && saved != null) {
                TextButton(onClick = {
                    changed()
                    secureStore.clearLlm(slot)
                    saved = null
                    message = "Yedek model kapatıldı."
                }) { Text("Yedek kullanma") }
            }
            if (secureStore.savedKey(slot, current).isNotBlank()) {
                TextButton(onClick = {
                    changed()
                    val sharesKey = current != LlmPreset.CUSTOM && LlmSlot.entries.all { secureStore.userPreset(it) == current }
                    secureStore.forgetKey(slot, current)
                    key = ""
                    if (saved == current) saved = null
                    message = if (sharesKey) "Anahtar silindi. Ana ve yedek model aynı anahtarı kullanıyordu, ikisi de kapandı."
                    else "Anahtar bu telefondan silindi."
                }) { Text("Anahtarı sil", color = MaterialTheme.colorScheme.error) }
            }
        }
        Text(
            "Konuşman telefonda yazıya çevrilir. Yazı, sorduğun fotoğraf ve ekran görüntüleri, işin gerektirdiği kişi ve mesaj " +
                "bilgileri cevap için bu sağlayıcıya gönderilir.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = ScreenPadding, end = ScreenPadding, top = 8.dp, bottom = 28.dp)
        )
    }
}

@Composable
private fun ProviderRow(preset: LlmPreset, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(preset.label, style = MaterialTheme.typography.titleMedium)
            Muted(preset.detail)
        }
        Spacer(Modifier.width(14.dp))
        RadioButton(selected = selected, onClick = null)
    }
}

@Composable
private fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    keyboard: KeyboardType,
    help: String? = null,
    hidden: Boolean = false
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        supportingText = help?.let { { Text(it, style = MaterialTheme.typography.bodyMedium) } },
        singleLine = true,
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        // Keys and model names: the keyboard must neither correct nor learn them
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = keyboard
        ),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenPadding)
    )
}

@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}

/** Shown to a model to find out whether it sees: it has to answer "kırmızı". */
private fun redSquare(): ByteArray {
    val bitmap = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
    return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
}

private const val SHOWN = 40
