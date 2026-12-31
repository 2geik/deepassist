package com.deepassist

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.deepassist.data.SecureStore
import com.deepassist.llm.LlmSlot
import com.deepassist.service.AccessibilitySvc
import com.deepassist.service.MessageListenerService
import com.deepassist.ui.AppIcons
import com.deepassist.ui.GroupSheet
import com.deepassist.ui.GroupTitle
import com.deepassist.ui.ScreenHeader
import com.deepassist.ui.ScreenPadding
import com.deepassist.ui.fadingEdges
import com.deepassist.ui.theme.LocalExtraColors
import com.deepassist.util.PermissionsHelper
import com.deepassist.util.Readiness

/** One permission: [granted] is null when the phone doesn't let an app read it. */
private class Permission(val title: String, val why: String, val granted: Boolean?, val open: () -> Unit)

@Composable
fun SettingsScreen(
    secureStore: SecureStore,
    refreshTick: Int,
    onOpenAi: (LlmSlot) -> Unit,
    onRequestRuntimePermissions: () -> Unit,
    onRequestCallLogPermission: () -> Unit
) {
    val context = LocalContext.current
    var voiceEnabled by remember { mutableStateOf(secureStore.voiceResponseEnabled) }
    var framingGuide by remember { mutableStateOf(secureStore.framingGuideEnabled) }
    val permissions = remember(refreshTick) {
        permissionsOf(context, onRequestRuntimePermissions, onRequestCallLogPermission)
    }
    val scroll = rememberScrollState()
    val main = remember(refreshTick) { secureStore.userPreset(LlmSlot.MAIN) }
    val backup = remember(refreshTick) { secureStore.userPreset(LlmSlot.BACKUP) }
    val missing = permissions.filter { it.granted == false }.let { rest ->
        if (secureStore.hasLlmKey()) rest
        else listOf(Permission("Yapay zekâ anahtarı", "Cevap verebilmesi için bir sağlayıcının API anahtarı gerekli", false) { onOpenAi(LlmSlot.MAIN) }) + rest
    }
    val unknown = permissions.filter { it.granted == null }
    val granted = permissions.filter { it.granted == true }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .fadingEdges(scroll, bottom = 28.dp)
            .verticalScroll(scroll)
    ) {
        ScreenHeader(title = "Ayarlar")

        // What needs doing comes first; what already works is a short list at the end
        if (missing.isNotEmpty()) {
            GroupSheet(color = MaterialTheme.colorScheme.primaryContainer) {
                Text(
                    "Tamamlanması gerekenler",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 2.dp)
                )
                missing.forEach { MissingRow(it) }
            }
        }

        GroupTitle("Yapay zekâ")
        GroupSheet {
            LinkRow(
                title = "Ana model",
                detail = when {
                    main != null -> "${main.label}, ${secureStore.savedModel(LlmSlot.MAIN, main)}"
                    secureStore.hasMetaKey() -> "Geliştirici anahtarı kullanılıyor"
                    else -> "Sağlayıcı ve API anahtarı gir"
                },
                onClick = { onOpenAi(LlmSlot.MAIN) }
            )
            LinkRow(
                title = "Yedek model",
                detail = when {
                    backup != null -> "${backup.label}, ${secureStore.savedModel(LlmSlot.BACKUP, backup)}"
                    main == null && secureStore.hasDeepSeekKey() -> "Geliştirici anahtarı kullanılıyor"
                    else -> "İsteğe bağlı; ana model cevap vermezse devreye girer"
                },
                onClick = { onOpenAi(LlmSlot.BACKUP) }
            )
        }

        GroupTitle("Tercihler")
        GroupSheet {
            SwitchRow(
                title = "Sesli yanıt",
                detail = "Cevaplar yüksek sesle okunur",
                checked = voiceEnabled,
                onChange = {
                    voiceEnabled = it
                    secureStore.voiceResponseEnabled = it
                }
            )
            SwitchRow(
                title = "Okurken yönlendir",
                detail = "Kamerayla belge okurken “biraz sola çevir, yaklaştır” diye tarif eder",
                checked = framingGuide,
                onChange = {
                    framingGuide = it
                    secureStore.framingGuideEnabled = it
                }
            )
        }

        GroupTitle("Asistanı açmak")
        Text(
            "Güç tuşuna iki kez bas, ana ekran tuşunu basılı tut ya da bildirimlerdeki deepAssist satırına dokun. " +
                "Tınıyı duyunca konuş.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = ScreenPadding)
        )

        GroupTitle("İzinler")
        GroupSheet {
            granted.forEach { GrantedRow(it) }
            unknown.forEach { UnknownRow(it) }
        }

        Text(
            "deepAssist ${BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 20.dp)
        )
    }
}

@Composable
private fun LinkRow(title: String, detail: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(14.dp))
        Icon(AppIcons.Forward, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(14.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun MissingRow(permission: Permission) {
    Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
        Text(permission.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
        Text(permission.why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
        Spacer(Modifier.height(8.dp))
        Button(onClick = permission.open) { Text("Ayarla", style = MaterialTheme.typography.labelLarge) }
    }
}

@Composable
private fun GrantedRow(permission: Permission) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(permission.title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Icon(AppIcons.Check, contentDescription = "Verildi", tint = LocalExtraColors.current.success)
    }
}

@Composable
private fun UnknownRow(permission: Permission) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(permission.title, style = MaterialTheme.typography.bodyLarge)
            Text(permission.why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = permission.open) { Text("Bak", style = MaterialTheme.typography.labelLarge) }
    }
}

private fun permissionsOf(
    context: Context,
    requestRuntime: () -> Unit,
    requestCallLog: () -> Unit
): List<Permission> = buildList {
    val ownPage = Uri.parse("package:${context.packageName}")
    add(
        Permission(
            "Temel izinler", "Mikrofon, rehber, arama, SMS, kamera, konum ve bildirim",
            PermissionsHelper.hasAllRuntimePermissions(context), requestRuntime
        )
    )
    add(
        Permission(
            "Arama kayıtları", "Gelen, giden ve cevapsız aramaları okumak için",
            PermissionsHelper.hasCallLog(context), requestCallLog
        )
    )
    add(
        Permission(
            "Ekran üstü gösterim", "Sohbetin başka uygulamaların üstünde açılması için",
            PermissionsHelper.hasOverlay(context)
        ) { context.open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, ownPage)) }
    )
    val stalled = AccessibilitySvc.isStalled(context)
    add(
        Permission(
            "Erişilebilirlik servisi",
            if (stalled) "Servis durmuş: açılan listede deepAssist'i kapatıp yeniden aç"
            else "Güç tuşuyla açılması ve telefonu senin yerine kullanması için",
            PermissionsHelper.isAccessibilityEnabled(context) && !stalled
        ) { context.open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    )
    add(
        Permission(
            "Bildirim erişimi", "WhatsApp mesajlarını okuyup bildirimden cevap vermek için",
            PermissionsHelper.isNotificationListenerEnabled(context)
        ) {
            val listener = ComponentName(context, MessageListenerService::class.java).flattenToString()
            val opened = Build.VERSION.SDK_INT >= 30 && context.open(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listener)
            )
            if (!opened) context.open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    )
    val unrestricted = PermissionsHelper.isIgnoringBatteryOptimizations(context)
    add(
        Permission(
            if (unrestricted) "Pil kısıtlaması kapalı" else "Pil kısıtlamasını kapat",
            "Arka planda sürekli hazır beklemesi için",
            unrestricted
        ) {
            val opened = context.open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, ownPage))
            if (!opened) context.open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    )
    if (Build.VERSION.SDK_INT >= 34) {
        add(
            Permission(
                "Tam ekran bildirim", "Kilit ekranında açılabilmesi için",
                PermissionsHelper.canUseFullScreenIntent(context)
            ) { context.open(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, ownPage)) }
        )
    }
    add(
        Permission(
            "Varsayılan asistan", "Ana ekran tuşunu basılı tutunca açılması için",
            Readiness.isDefaultAssistant(context)
        ) { context.open(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
    )
    if (Build.MANUFACTURER.equals("xiaomi", ignoreCase = true)) {
        add(
            Permission(
                "Xiaomi izinleri",
                "“Kilit ekranında göster” ve “Arka planda açılır pencere” açık olmalı; deepAssist bunları göremiyor",
                granted = null
            ) {
                val opened = context.open(
                    Intent("miui.intent.action.APP_PERM_EDITOR")
                        .setClassName(
                            "com.miui.securitycenter",
                            "com.miui.permcenter.permissions.PermissionsEditorActivity"
                        )
                        .putExtra("extra_pkgname", context.packageName)
                )
                if (!opened) context.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, ownPage))
            }
        )
    }
}

/** @return false when this phone has no such settings page. */
private fun Context.open(intent: Intent): Boolean = runCatching { startActivity(intent) }.isSuccess
