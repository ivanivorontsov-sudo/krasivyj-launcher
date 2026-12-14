package org.ivanivorontsov.launcher.stop

import android.content.Intent
import android.app.Activity
import android.net.VpnService
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import org.ivanivorontsov.launcher.LauncherApp
import org.ivanivorontsov.launcher.core.SettingsAnchors
import org.ivanivorontsov.launcher.ui.SettingsAnchor
import org.ivanivorontsov.launcher.ui.SettingsFocusController
import org.ivanivorontsov.launcher.ui.LocalSettingsFocus
import org.ivanivorontsov.launcher.core.SettingsIndex
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import org.ivanivorontsov.launcher.service.LockService
import org.ivanivorontsov.launcher.stop.core.Backup
import org.ivanivorontsov.launcher.stop.core.ExitChoice
import org.ivanivorontsov.launcher.stop.core.HistoryEntry
import org.ivanivorontsov.launcher.stop.core.Passcode
import org.ivanivorontsov.launcher.stop.core.Settings
import org.ivanivorontsov.launcher.stop.core.SettingsPolicy
import org.ivanivorontsov.launcher.ui.LauncherTheme
import org.ivanivorontsov.launcher.ui.DnsVpnService
import org.ivanivorontsov.launcher.ui.collectAsStateCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * «Стоп-экран» settings inside Уют. Changing settings is protected by the same password as ScreenLimit
 * (if one is set). Screen time and history stay readable without it. Themes stay freely editable elsewhere.
 */
class StopActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContent {
            val spec by LauncherApp.instance.store.theme.collectAsStateCompat()
            WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !spec.dark
            LauncherTheme(spec) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                    StopRoot { finish() }
                }
            }
        }
    }

    private var displayRefresh: android.hardware.display.DisplayManager.DisplayListener? = null

    override fun onStart() {
        super.onStart()
        if (displayRefresh == null) {
            displayRefresh = org.ivanivorontsov.launcher.data.Device.registerDisplayRefresh(this) {
                org.ivanivorontsov.launcher.LauncherApp.instance.store.config.value.highRefreshRate
            }
        }
    }

    override fun onResume() {
        super.onResume()
        tick++
        StopGuard.tick(forceUsageRefresh = true)
        org.ivanivorontsov.launcher.data.Device.applyRefreshRate(window, org.ivanivorontsov.launcher.LauncherApp.instance.store.config.value.highRefreshRate)
    }
    /** Leaving Stop Screen settings ends the one-password editing session. */
    override fun onStop() {
        org.ivanivorontsov.launcher.data.Device.unregisterDisplayRefresh(this, displayRefresh)
        displayRefresh = null
        super.onStop()
        // Android's VPN consent screen temporarily backgrounds this activity. Keep the
        // one-password editing session for that system dialog only.
        if (!isChangingConfigurations && !keepEditingUnlockedForExternalActivity) editingUnlocked = false
    }

    companion object {
        var tick by mutableIntStateOf(0)
        @Volatile var editingUnlocked = false
        @Volatile var keepEditingUnlockedForExternalActivity = false
    }
}

private enum class Page(val title: String) { MAIN("Стоп-экран"), BLOCKED("Запрещённые приложения"), ALLOWED("Разрешено во время паузы"), HISTORY("История") }

@Composable
private fun StopRoot(close: () -> Unit) {
    val ctx = LocalContext.current
    val hasUsageAccess = ScreenUsageTracker.hasAccess(ctx)
    var showUsageAccessPrompt by remember { mutableStateOf(!hasUsageAccess) }
    var waitingForUsageAccess by remember { mutableStateOf(false) }
    val focus = remember { SettingsFocusController() }
    val focusId = (androidx.compose.ui.platform.LocalContext.current as? android.app.Activity)?.intent?.getStringExtra(SettingsAnchors.EXTRA_FOCUS)
    LaunchedEffect(focusId) {
        if (focusId == "stop") {
            SettingsIndex.all().firstOrNull { it.id == "stop" }?.let { focus.focus(it) }
        }
    }
    val store = StopGuard.store
    var editingUnlocked by remember { mutableStateOf(!store.hasPassword || StopActivity.editingUnlocked) }
    var showPasswordPrompt by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(Page.MAIN) }
    var pendingLoosen by remember { mutableStateOf<PendingWeakening?>(null) }
    fun gate(loose: Boolean, title: String, action: () -> Unit) {
        if (!loose || editingUnlocked) action() else pendingLoosen = PendingWeakening(title, action)
    }
    val resumeTick = StopActivity.tick
    LaunchedEffect(resumeTick) {
        editingUnlocked = !store.hasPassword || StopActivity.editingUnlocked
        showPasswordPrompt = false

        val accessNowGranted = ScreenUsageTracker.hasAccess(ctx)
        if (accessNowGranted) {
            waitingForUsageAccess = false
            showUsageAccessPrompt = false
            StopGuard.tick(forceUsageRefresh = true)
        } else if (waitingForUsageAccess) {
            // The user returned from Android's special-access page without enabling the switch.
            waitingForUsageAccess = false
            showUsageAccessPrompt = true
        }
    }
    BackHandler {
        if (showPasswordPrompt) showPasswordPrompt = false
        else if (page == Page.MAIN) close()
        else page = Page.MAIN
    }
    CompositionLocalProvider(LocalSettingsFocus provides focus) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹", fontSize = 34.sp, modifier = Modifier.clickable {
                if (showPasswordPrompt) showPasswordPrompt = false
                else if (page == Page.MAIN) close()
                else page = Page.MAIN
            }.padding(horizontal = 14.dp))
            SettingsAnchor("stop", modifier = Modifier.weight(1f)) { Text(page.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, modifier = Modifier.fillMaxWidth()) }
            if (!editingUnlocked && store.hasPassword) {
                Button(onClick = { showPasswordPrompt = true }) { Text("Пароль для ослабления") }
            } else if (editingUnlocked && store.hasPassword) {
                Text("Ослабление открыто ✓", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (page) {
                Page.MAIN -> MainPage(::gate) { page = it }
                Page.BLOCKED -> AppChecklist(
                    info = "Отмеченные приложения исчезают с главного экрана, из меню, поиска, папок и дока. Если открыть их иначе (уведомление, «Недавние», другое приложение), СуперСмарт сразу вернёт на главный экран. Снять запрет можно только с паролем.",
                    selected = { StopGuard.store.blocked }, protectedPkgs = StopGuard.protectedPackages(),
                ) { pkg, on ->
                    gate(!on, "Разрешить «$pkg»?") { StopGuard.update { blocked = if (on) blocked + pkg else blocked - pkg } }
                }
                Page.ALLOWED -> AppChecklist(
                    info = "Во время паузы (лимит исчерпан или по расписанию) остаются только эти приложения, телефон и SMS. Добавить приложение в этот список можно только с паролем.",
                    selected = { StopGuard.store.settings.whitelist }, protectedPkgs = emptySet(),
                ) { pkg, on ->
                    val old = StopGuard.store.settings
                    val next = old.copy(whitelist = if (on) old.whitelist + pkg else old.whitelist - pkg)
                    gate(on, "Разрешить «$pkg» во время паузы?") { StopGuard.update { settings = next } }
                }
                Page.HISTORY -> HistoryPage()
            }
        }
    }
    if (showPasswordPrompt) UnlockSettingsDialog(
        store = store,
        onDismiss = { showPasswordPrompt = false },
        onUnlocked = {
            StopActivity.editingUnlocked = true
            editingUnlocked = true
            store.log(HistoryEntry.SETTINGS, "Ослабление защиты открыто на время сеанса")
            showPasswordPrompt = false
            pendingLoosen?.let { pending -> pendingLoosen = null; pending.action() }
        }
    )
    pendingLoosen?.let { pending ->
        WeakeningDialog(pending.title, store, onCancel = { pendingLoosen = null }) {
            StopActivity.editingUnlocked = true
            editingUnlocked = true
            pendingLoosen = null
            store.log(HistoryEntry.SETTINGS, "Ослабление подтверждено: ${pending.title}")
            pending.action()
        }
    }
    if (showUsageAccessPrompt) {
        AlertDialog(
            onDismissRequest = {
                waitingForUsageAccess = false
                showUsageAccessPrompt = false
            },
            title = { Text("Нужно разрешение на статистику") },
            text = {
                Text(
                    "Чтобы правильно считать всё время, когда телефон включён и разблокирован, " +
                        "СуперСмарту нужен отдельный доступ Android «Доступ к статистике использования». " +
                        "Без него система может задерживать фоновые проверки, и счётчик будет занижать время. " +
                        "Нажмите «Открыть настройки», найдите СуперСмарт и включите разрешение."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    waitingForUsageAccess = true
                    LockService.grantUntil = SystemClock.uptimeMillis() + 300_000L
                    runCatching {
                        ctx.startActivity(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    }.onFailure {
                        waitingForUsageAccess = false
                        showUsageAccessPrompt = true
                        Toast.makeText(
                            ctx,
                            "Не удалось открыть настройки доступа к статистике использования Android",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    if (waitingForUsageAccess) showUsageAccessPrompt = false
                }) { Text("Открыть настройки") }
            },
            dismissButton = {
                TextButton(onClick = {
                    waitingForUsageAccess = false
                    showUsageAccessPrompt = false
                }) { Text("Пока нет") }
            }
        )
    }
    }
}

@Composable
private fun UnlockSettingsDialog(store: StopStore, onDismiss: () -> Unit, onUnlocked: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var recovery by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Снять блокировку") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (recovery) "Введите код восстановления. Пароль будет сброшен." else "Введите пароль один раз. До выхода из настроек любые изменения будут применяться без дополнительных паролей и подтверждений.")
                OutlinedTextField(
                    value = pw,
                    onValueChange = { pw = it; msg = "" },
                    singleLine = true,
                    label = { Text(if (recovery) "Код восстановления" else "Пароль") },
                    visualTransformation = if (recovery) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = if (recovery) KeyboardType.Ascii else KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                if (msg.isNotEmpty()) Text(msg, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { recovery = !recovery; msg = ""; pw = "" }) {
                    Text(if (recovery) "Ввести пароль" else "Забыли пароль? Код восстановления")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when (val result = if (recovery) store.recover(pw) else store.check(pw)) {
                    StopStore.Check.Ok -> {
                        if (recovery) store.log(HistoryEntry.SETTINGS, "Пароль сброшен кодом восстановления")
                        onUnlocked()
                    }
                    StopStore.Check.Wrong -> msg = "Неверный пароль или код"
                    is StopStore.Check.Wait -> msg = "Слишком много попыток. Подождите ${(result.ms + 999) / 1000} с"
                }
                pw = ""
            }) { Text(if (recovery) "Сбросить и снять блокировку" else "Снять блокировку") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 6.dp))
        content()
    }
}

@Composable
private fun Info(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f), modifier = Modifier.padding(vertical = 4.dp))

@Composable
private fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked, onChange)
    }
}

private fun hm(min: Int) = "%02d:%02d".format(min / 60, min % 60)

@Composable
private fun MainPage(gate: (Boolean, String, () -> Unit) -> Unit, go: (Page) -> Unit) {
    val ctx = LocalContext.current as ComponentActivity
    val store = StopGuard.store
    val view by StopGuard.view.collectAsStateCompat()
    val tick = StopActivity.tick
    var ver by remember { mutableIntStateOf(0) }
    val s = remember(ver, view) { store.settings }
    val a11y = remember(tick) { LockService.isEnabled }
    val adminActive = remember(tick) {
        val manager = ctx.getSystemService(android.app.admin.DevicePolicyManager::class.java)
        manager?.isAdminActive(android.content.ComponentName(ctx, StopAdminReceiver::class.java)) == true
    }
    var recoveryCode by remember { mutableStateOf<String?>(null) }
    var setPw by remember { mutableStateOf(false) }
    fun upd(f: StopStore.() -> Unit) { StopGuard.update(f); ver++ }
    fun changeSettings(next: Settings, title: String) {
        gate(SettingsPolicy.isLoosening(store.settings, next), title) { upd { settings = next } }
    }
    var pendingDnsFamily by remember { mutableStateOf(false) }
    var pgVer by remember { mutableIntStateOf(0) }
    val pg = remember(pgVer, tick) { ParentShield.settings }
    val dnsPrefs = remember { ctx.getSharedPreferences(DnsVpnService.PREFS, android.content.Context.MODE_PRIVATE) }
    var dnsEnabled by remember(tick) { mutableStateOf(dnsPrefs.getBoolean(DnsVpnService.KEY_ENABLED, false)) }
    var dnsError by remember(tick) { mutableStateOf(dnsPrefs.getBoolean(DnsVpnService.KEY_ERROR, false)) }
    var dnsUpstreamError by remember(tick) { mutableStateOf(dnsPrefs.getBoolean(DnsVpnService.KEY_UPSTREAM_ERROR, false)) }
    LaunchedEffect(dnsPrefs) {
        while (true) {
            dnsEnabled = dnsPrefs.getBoolean(DnsVpnService.KEY_ENABLED, false)
            dnsError = dnsPrefs.getBoolean(DnsVpnService.KEY_ERROR, false)
            dnsUpstreamError = dnsPrefs.getBoolean(DnsVpnService.KEY_UPSTREAM_ERROR, false)
            kotlinx.coroutines.delay(400)
        }
    }
    val dnsPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        StopActivity.keepEditingUnlockedForExternalActivity = false
        if (result.resultCode == Activity.RESULT_OK) {
            val intent = Intent(ctx, DnsVpnService::class.java).putExtra(DnsVpnService.EXTRA_FAMILY, pendingDnsFamily)
            runCatching { androidx.core.content.ContextCompat.startForegroundService(ctx, intent) }
                .onFailure { dnsError = true }
        }
    }
    fun connectDns(family: Boolean) {
        pendingDnsFamily = family
        val permissionIntent = VpnService.prepare(ctx)
        if (permissionIntent == null) {
            androidx.core.content.ContextCompat.startForegroundService(ctx, Intent(ctx, DnsVpnService::class.java).putExtra(DnsVpnService.EXTRA_FAMILY, family))
        } else {
            StopActivity.keepEditingUnlockedForExternalActivity = true
            ParentShield.allowVpnConsentFor(60_000)
            dnsPermission.launch(permissionIntent)
        }
    }
    fun disconnectDns() {
        // Authorized: this screen is only editable after the Stop Screen password.
        ctx.startService(Intent(ctx, DnsVpnService::class.java).setAction(DnsVpnService.ACTION_STOP).putExtra(DnsVpnService.EXTRA_AUTHORIZED, true))
        dnsEnabled = false
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val r = runCatching {
            val text = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            val parsed = Backup.parse(text, store.settings)
            parsed.settings?.let { ns ->
                val loose = SettingsPolicy.isLoosening(store.settings, ns)
                gate(loose, "Импорт ослабляет защиту") { upd { settings = ns } }
                if (loose) return@rememberLauncherForActivityResult
            }
            store.mergeHistory(parsed.history)
            store.log(HistoryEntry.IMPORT, "Настройки перенесены из «Стоп-экран»")
            "Перенесено: лимит ${parsed.settings?.limitMinutes ?: "—"} мин, расписание ${parsed.settings?.let { hm(it.scheduleStartMin) + "–" + hm(it.scheduleEndMin) } ?: "—"}, разрешённых приложений ${parsed.settings?.whitelist?.size ?: 0}"
        }.getOrElse { "Не удалось прочитать файл: ${it.message}" }
        Toast.makeText(ctx, r, Toast.LENGTH_LONG).show()
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        item { Section("Режим") {
            SwitchRow("Стоп-экран включён", view.enabled) { v ->
                val apply = { upd { enabled = v; log(HistoryEntry.SETTINGS, if (v) "Режим включён" else "Режим выключен") } }
                gate(!v, "Выключить «Стоп-экран»?", apply)
            }
            Info("Включить защиту и сделать её строже можно без пароля. Ослабить — только с паролем.")
            Info(when {
                !view.enabled -> "Выключен: все приложения на месте."
                view.paused -> "Пауза" + (if (view.pauseUntil > 0) " до " + SimpleDateFormat("HH:mm", Locale("ru")).format(Date(view.pauseUntil)) else "") + ". На экране только разрешённые приложения, телефон и SMS."
                view.remainingMs != null -> "Сегодня за экраном: ${StopGuard.fmt(view.usedMs)}, осталось ${StopGuard.fmt(view.remainingMs!!)}. Скрыто приложений: ${view.hidden.size}."
                else -> "Сегодня за экраном: ${StopGuard.fmt(view.usedMs)}. Скрыто приложений: ${view.hidden.size}. Лимит и расписание выключены."
            })
            Info("Все темы, шрифты, эффекты и расстановка работают как обычно — просто запрещённых приложений нет ни на экране, ни в меню, ни в поиске.")
        } }
        if (view.paused) item { Section("Выйти из паузы") {
            Info("После подтверждения доступ вернётся на выбранное время. Каждый выход записывается в историю.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15, 30, 60).forEach { m -> OutlinedButton(onClick = { gate(true, "Добавить $m мин к паузе?") { StopGuard.grantExit(ExitChoice.Extra(m * 60_000L)); ver++ } }) { Text("+$m мин") } }
            }
            OutlinedButton(onClick = { gate(true, "Открыть доступ до конца суток?") { StopGuard.grantExit(ExitChoice.RestOfDay); ver++ } }) { Text("До конца суток") }
        } }
        item { Section("Приложения") {
            Row(Modifier.fillMaxWidth().clickable { go(Page.BLOCKED) }.padding(vertical = 10.dp)) { Text("Запрещённые приложения: ${store.blocked.size}", style = MaterialTheme.typography.bodyLarge) }
            Row(Modifier.fillMaxWidth().clickable { go(Page.ALLOWED) }.padding(vertical = 10.dp)) { Text("Разрешено во время паузы: ${s.whitelist.size}", style = MaterialTheme.typography.bodyLarge) }
        } }
        item { Section("DNS и защита сайтов") {
            Info("СуперСмарт создаёт локальный DNS-only VPN. Через него идут только DNS-запросы к виртуальному адресу; обычный интернет-трафик остаётся в исходной сети.")
            Info(
                when {
                    DnsVpnService.privateDnsStrict(ctx) -> "В Android включён «Частный DNS» с именем хоста: он сам отправляет все запросы выбранному провайдеру, поэтому встроенный DNS-VPN не нужен и не запускается (вместе они оставили бы телефон без интернета). Лучший вариант — имя хоста family.adguard-dns.com."
                    dnsError -> "DNS не запустился или туннель завершился с ошибкой. Интернет-трафик не должен блокироваться этим VPN; проверьте разрешение VPN и повторите запуск."
                    dnsUpstreamError -> "VPN работает, но оба DNS-узла AdGuard не ответили на последний запрос. Временный SERVFAIL показан вместо бесконечного ожидания."
                    dnsEnabled -> "DNS включён ✓. Android VPN активен; обычные соединения идут напрямую."
                    else -> "DNS выключен."
                }
            )
            val dnsLocked = pg.dnsLock && view.enabled
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Under the parental DNS lock only AdGuard Family is offered.
                if (!dnsLocked) OutlinedButton(enabled = !dnsEnabled, onClick = { dnsError = false; dnsUpstreamError = false; connectDns(false) }) { Text("AdGuard DNS") }
                OutlinedButton(enabled = !dnsEnabled, onClick = { dnsError = false; dnsUpstreamError = false; connectDns(true) }) { Text("Family DNS") }
            }
            if (dnsEnabled && !dnsLocked) OutlinedButton(onClick = { gate(true, "Выключить DNS?") { disconnectDns() } }) { Text("Выключить DNS") }
            if (dnsLocked) Info("🔒 Замок DNS включён: доступен только AdGuard Family. Чтобы выключить DNS, сначала выключите замок ниже.")
            Info("Обычный AdGuard: 94.140.14.14 и резервный 94.140.15.15. Family: 94.140.14.15 и резервный 94.140.15.16. Запросы идут по IPv4 UDP/53; приложения со встроенным DoH/DoT могут использовать собственный DNS.")
        } }
        item { ParentGuardSection(pg, view.enabled, gate = gate, onChange = { next ->
            gate(pg.isLoosening(next), "Ослабить родительский контроль?") { ParentShield.update(next); pgVer++ }
        }, ensureFamily = {
            if (!ParentShield.restoreFamilyPrivateDns()) {
                if (!dnsEnabled || !DnsVpnService.tunnelFamily) connectDns(true)
            }
        }) }
        item { Section("Дневной лимит") {
            SwitchRow("Лимит экранного времени", s.limitEnabled) { v ->
                changeSettings(s.copy(limitEnabled = v), if (v) "Включить лимит" else "Отключить дневной лимит")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { changeSettings(s.copy(limitMinutes = (s.limitMinutes - 15).coerceAtLeast(15)), "Уменьшить дневной лимит") }) { Text("−15") }
                Text(StopGuard.fmt(s.limitMinutes * 60_000L), Modifier.width(110.dp).padding(horizontal = 12.dp), style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = { changeSettings(s.copy(limitMinutes = (s.limitMinutes + 15).coerceAtMost(24 * 60)), "Увеличить дневной лимит") }) { Text("+15") }
            }
            Info("Считается время, когда экран включён и разблокирован. Системные события позволяют восстановить точную длительность даже после сна телефона или перезапуска лаунчера. Сброс в заданное время суток.")
            if (ScreenUsageTracker.hasAccess(ctx)) {
                Info("Разрешение Android на статистику использования выдано ✓. СуперСмарт восстанавливает экранные и разблокированные интервалы после сна и перезапуска.")
            } else {
                Info("Для точного учёта разрешите отдельный доступ Android к статистике использования. Без него остаётся резервный подсчёт, который может отставать, если система задерживает работу приложения в фоне.")
                OutlinedButton(onClick = {
                    LockService.grantUntil = SystemClock.uptimeMillis() + 300_000L
                    runCatching {
                        ctx.startActivity(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    }.onFailure {
                        Toast.makeText(ctx, "Откройте настройки доступа к статистике использования Android вручную", Toast.LENGTH_LONG).show()
                    }
                }) { Text("Разрешить доступ к статистике использования") }
            }
        } }
        item { Section("Пауза по расписанию") {
            SwitchRow("Расписание", s.scheduleEnabled) { v ->
                changeSettings(s.copy(scheduleEnabled = v), if (v) "Включить расписание" else "Отключить паузу по расписанию")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { android.app.TimePickerDialog(ctx, { _, h, m -> changeSettings(store.settings.copy(scheduleStartMin = h * 60 + m), "Изменить время начала паузы") }, s.scheduleStartMin / 60, s.scheduleStartMin % 60, true).show() }) { Text("с ${hm(s.scheduleStartMin)}") }
                OutlinedButton(onClick = { android.app.TimePickerDialog(ctx, { _, h, m -> changeSettings(store.settings.copy(scheduleEndMin = h * 60 + m), "Изменить время окончания паузы") }, s.scheduleEndMin / 60, s.scheduleEndMin % 60, true).show() }) { Text("до ${hm(s.scheduleEndMin)}") }
            }
        } }
        item { Section("Защита") {
            SwitchRow("Перехват запрещённых приложений", a11y) {
                LockService.grantUntil = SystemClock.uptimeMillis() + 300_000L
                runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }
            Info(if (a11y) "Служба спец. возможностей СуперСмарта включена ✓ — запрещённое приложение, открытое из уведомления или «Недавних», сразу закрывается."
                 else "Без службы специальных возможностей запрещённые приложения только скрыты: перехват открытия не работает.")
            Button(onClick = {
                LockService.grantUntil = SystemClock.uptimeMillis() + 300_000L
                runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }) { Text("Настроить специальные возможности") }
            OutlinedButton(onClick = {
                LockService.grantUntil = SystemClock.uptimeMillis() + 300_000L
                runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${ctx.packageName}"))) }
            }) { Text("О приложении · разрешить ограниченные настройки") }
            Info("Смена домашнего приложения блокируется, пока включён Стоп-экран. Если системный экран выбора лаунчера открыт через другой путь, СуперСмарт закроет его; запрещённые приложения будут возвращать вас в СуперСмарт даже при изменённом приложении «Домой». Для смены лаунчера сначала выключите Стоп-экран штатно.")
            Info(if (adminActive) "Администратор устройства включён ✓. Android запросит отключить его перед удалением приложения. Это дополнительная защита удаления; запрет экрана выбора лаунчера обеспечивает активная служба специальных возможностей."
                 else "Администратор устройства добавляет системное подтверждение перед удалением СуперСмарта. Это дополнительный барьер, а не замена пароля и строгого режима.")
            if (!adminActive) {
                Button(onClick = {
                    LockService.grantUntil = SystemClock.uptimeMillis() + 300_000L
                    val component = android.content.ComponentName(ctx, StopAdminReceiver::class.java)
                    val request = Intent(android.app.admin.DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                        .putExtra(android.app.admin.DevicePolicyManager.EXTRA_DEVICE_ADMIN, component)
                        .putExtra(android.app.admin.DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                            "Для снятия защиты «Стоп-экрана» сначала потребуется отключить администратора устройства в настройках Android.")
                    runCatching { ctx.startActivity(request) }
                        .onFailure { Toast.makeText(ctx, "Не удалось открыть активацию администратора", Toast.LENGTH_LONG).show() }
                }) { Text("Включить администратора устройства") }
            } else {
                OutlinedButton(onClick = {
                    runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)) }
                        .onFailure { Toast.makeText(ctx, "Откройте настройки безопасности Android вручную", Toast.LENGTH_LONG).show() }
                }) { Text("Управление администратором устройства") }
            }
            SwitchRow("Строгий режим", s.strictMode) { v ->
                changeSettings(s.copy(strictMode = v), if (v) "Включить строгий режим" else "Отключить строгий режим")
            }
            Info("Закрывает страницы настроек, через которые можно отключить защиту: «О приложении» СуперСмарта, спец. возможности, выбор лаунчера по умолчанию, «Для разработчиков».")
            Info("СуперСмарт должен быть лаунчером по умолчанию: тогда «Домой» всегда ведёт в СуперСмарт и никаких окон блокировки не появляется.")
        } }
        item { Section("Пароль") {
            Info(if (store.hasPassword) "🔑 Пароль задан. Включить «Стоп-экран» и сделать правила строже можно сразу. Ослабить, выключить или выйти из паузы — только с паролем." else "Пароля ещё нет. Включить защиту и ужесточить её можно сразу. Ослабить получится только после того, как пароль будет задан.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { if (store.hasPassword) gate(true, "Сменить пароль?") { setPw = true } else setPw = true }) { Text(if (store.hasPassword) "Сменить пароль" else "Задать пароль") }
                if (store.hasPassword) OutlinedButton(onClick = {
                    gate(true, "Удалить пароль защиты?") { upd { clearPassword(); log(HistoryEntry.SETTINGS, "Пароль удалён") } }
                }) { Text("Убрать") }
            }
        } }
        item { Section("Перенос из приложения «Стоп-экран»") {
            Info("В старом «Стоп-экран»: Экспорт → сохраните JSON. Здесь: «Импорт» — перенесутся лимит, расписание, разрешённые приложения, строгий режим и история. Пароль переносится вручную: задайте его заново.")
            OutlinedButton(onClick = { importer.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text("Импорт JSON") }
        } }
        item { Section("Предупреждения") {
            SwitchRow("Предупреждать о скором окончании лимита", s.warningsEnabled) { v ->
                changeSettings(s.copy(warningsEnabled = v), if (v) "Включить предупреждения" else "Отключить предупреждения")
            }
            SwitchRow("Финальное предупреждение перед паузой", s.finalWarning) { v ->
                changeSettings(s.copy(finalWarning = v), if (v) "Включить финальное предупреждение" else "Отключить финальное предупреждение")
            }
            Info("Предупреждения показываются перед автоматической паузой. Их отключение считается ослаблением защиты.")
        } }
        item { Section("История") { Row(Modifier.fillMaxWidth().clickable { go(Page.HISTORY) }.padding(vertical = 10.dp)) { Text("Открыть историю (${store.history.size})") } } }
    }

    if (setPw) PasswordDialog(onDismiss = { setPw = false }) { pw ->
        setPw = false
        recoveryCode = store.setPassword(pw); store.log(HistoryEntry.SETTINGS, "Пароль задан"); ver++
    }
    recoveryCode?.let { code ->
        AlertDialog(onDismissRequest = {}, confirmButton = { TextButton(onClick = { recoveryCode = null }) { Text("Записал") } },
            title = { Text("Код восстановления") },
            text = { Column { Text(code, style = MaterialTheme.typography.headlineSmall); Spacer(Modifier.padding(4.dp)); Text("Покажется только один раз. Он сбрасывает забытый пароль — спрячьте его.") } })
    }
}

private data class PendingWeakening(val title: String, val action: () -> Unit)

@Composable
private fun WeakeningDialog(title: String, store: StopStore, onCancel: () -> Unit, onConfirm: () -> Unit) {
    var password by remember { mutableStateOf("") }
    var phrase by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var seconds by remember { mutableIntStateOf(10) }
    LaunchedEffect(title) { seconds = 10; while (seconds > 0) { delay(1000); seconds-- } }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Это ослабит защиту «Стоп-экрана». Подтвердите действие вручную. Для продолжения нужно выждать 10 секунд и ввести фразу подтверждения.")
                if (store.hasPassword) {
                    OutlinedTextField(password, { password = it }, singleLine = true, label = { Text("Пароль защиты") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                } else Text("Чтобы ослабить защиту, сначала задайте пароль в разделе «Пароль», затем повторите действие.")
                OutlinedTextField(phrase, { phrase = it }, singleLine = true, label = { Text("Введите ОСЛАБИТЬ ЗАЩИТУ") }, modifier = Modifier.fillMaxWidth())
                if (seconds > 0) Text("Кнопка станет активна через $seconds с.")
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = store.hasPassword && seconds == 0 && phrase.trim() == "ОСЛАБИТЬ ЗАЩИТУ", onClick = {
                if (store.hasPassword) {
                    when (val result = store.check(password)) {
                        StopStore.Check.Ok -> onConfirm()
                        StopStore.Check.Wrong -> message = "Неверный пароль"
                        is StopStore.Check.Wait -> message = "Слишком много попыток. Подождите ${(result.ms + 999) / 1000} с"
                    }
                }
            }) { Text("Ослабить защиту") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Отмена") } }
    )
}

@Composable
private fun PasswordDialog(onDismiss: () -> Unit, onSet: (String) -> Unit) {
    var a by remember { mutableStateOf("") }; var b by remember { mutableStateOf("") }
    val ok = Passcode.isAcceptablePassword(a) && a == b
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Пароль «Стоп-экрана»") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(a, { a = it }, singleLine = true, label = { Text("Пароль (от ${Passcode.MIN_PASSWORD_LEN} символов)") }, visualTransformation = PasswordVisualTransformation())
            OutlinedTextField(b, { b = it }, singleLine = true, label = { Text("Ещё раз") }, visualTransformation = PasswordVisualTransformation())
        } },
        confirmButton = { TextButton(onClick = { onSet(a) }, enabled = ok) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } })
}

/** "Are you sure?" with a 10-second countdown — the impulse brake of ScreenLimit, in one dialog. */
@Composable
private fun HoldConfirm(onCancel: () -> Unit, onConfirm: () -> Unit) {
    var left by remember { mutableIntStateOf(10) }
    LaunchedEffect(Unit) { while (left > 0) { delay(1000); left-- } }
    AlertDialog(onDismissRequest = onCancel, title = { Text("Точно выйти из паузы?") },
        text = { Text("Подумайте ещё раз: пауза нужна именно сейчас. Кнопка станет активной через $left с.") },
        confirmButton = { TextButton(onClick = onConfirm, enabled = left == 0) { Text(if (left == 0) "Выйти" else "$left") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Остаться на паузе") } })
}

@Composable
private fun AppChecklist(info: String, selected: () -> Set<String>, protectedPkgs: Set<String>, onToggle: (String, Boolean) -> Unit) {
    val apps by LauncherApp.instance.apps.apps.collectAsStateCompat()
    val list = remember(apps) { apps.distinctBy { it.pkg }.sortedBy { it.label.lowercase() } }
    var sel by remember { mutableStateOf(selected()) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        item { Column(Modifier.padding(horizontal = 16.dp)) { Info(info) } }
        items(list, key = { it.pkg }) { a ->
            val locked = a.pkg in protectedPkgs
            Row(Modifier.fillMaxWidth().clickable(enabled = !locked) { val on = a.pkg !in sel; onToggle(a.pkg, on); sel = selected() }
                .padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(a.pkg in sel, { on -> if (!locked) { onToggle(a.pkg, on); sel = selected() } }, enabled = !locked)
                Column(Modifier.weight(1f)) {
                    Text(a.label, style = MaterialTheme.typography.bodyLarge)
                    if (locked) Text("телефон, SMS и сам СуперСмарт не запрещаются", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ReadOnlyStats(onHistory: () -> Unit, onUnlock: () -> Unit) {
    val ctx = LocalContext.current
    val view by StopGuard.view.collectAsStateCompat()
    val historyCount = StopGuard.store.history.size
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        item { Section("Статистика") {
            Info(when {
                !view.enabled -> "Стоп-экран выключен. Сегодня за экраном: ${StopGuard.fmt(view.usedMs)}."
                view.paused -> "Пауза" + (if (view.pauseUntil > 0) " до " + SimpleDateFormat("HH:mm", Locale("ru")).format(Date(view.pauseUntil)) else "") + ". Сегодня за экраном: ${StopGuard.fmt(view.usedMs)}."
                view.remainingMs != null -> "Сегодня за экраном: ${StopGuard.fmt(view.usedMs)}. Осталось ${StopGuard.fmt(view.remainingMs!!)}."
                else -> "Сегодня за экраном: ${StopGuard.fmt(view.usedMs)}."
            })
            Info("Это только просмотр. Лимит, список приложений, строгий режим и пароль по-прежнему меняются после снятия блокировки.")
            if (ScreenUsageTracker.hasAccess(ctx)) {
                Info("Системный доступ к статистике использования Android выдан ✓")
            } else {
                Info("Без отдельного доступа Android к статистике резервный счётчик может отставать, если система задерживает работу приложения в фоне.")
                OutlinedButton(onClick = {
                    LockService.grantUntil = SystemClock.uptimeMillis() + 300_000L
                    runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                        .onFailure { Toast.makeText(ctx, "Не удалось открыть настройки доступа к статистике Android", Toast.LENGTH_LONG).show() }
                }) { Text("Разрешить доступ к статистике использования") }
            }
        } }
        item { Section("История") {
            Row(Modifier.fillMaxWidth().clickable { onHistory() }.padding(vertical = 10.dp)) {
                Text("Открыть историю ($historyCount)", style = MaterialTheme.typography.bodyLarge)
            }
        } }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Button(onClick = onUnlock) { Text("Снять блокировку и изменить настройки") }
            }
        }
    }
}

@Composable
private fun HistoryPage() {
    val h = remember { StopGuard.store.history }
    val f = remember { SimpleDateFormat("d MMM HH:mm", Locale("ru")) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        if (h.isEmpty()) item { Info("Пока пусто.") }
        items(h) { e -> Text("${f.format(Date(e.ts))} — ${e.detail}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 4.dp)) }
    }
}

/** Parental control: VPN interception + AdGuard Family DNS lock (1.4.23). Visible only after the password. */
@Composable
private fun ParentGuardSection(
    pg: org.ivanivorontsov.launcher.stop.core.ParentGuardSettings,
    stopEnabled: Boolean,
    gate: (Boolean, String, () -> Unit) -> Unit,
    onChange: (org.ivanivorontsov.launcher.stop.core.ParentGuardSettings) -> Unit,
    ensureFamily: () -> Unit,
) {
    val ctx = LocalContext.current
    val detector = org.ivanivorontsov.launcher.stop.core.VpnWordDetector
    val policy = org.ivanivorontsov.launcher.stop.core.DnsLockPolicy
    var wordsText by remember(pg.words) { mutableStateOf(pg.words.joinToString("\n")) }
    var exceptionsText by remember(pg.exceptions) { mutableStateOf(pg.exceptions.sorted().joinToString("\n")) }
    var statusTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(2_000); statusTick++ } }
    val verdict = remember(statusTick, pg) { ParentShield.dnsVerdict() }
    val deviceOwner = remember(statusTick) { ParentShield.isDeviceOwner() }
    val secureSettings = remember(statusTick) { ParentShield.canWriteSecureSettings() }
    val foreignVpn = remember(statusTick) { ParentShield.violation == ParentShield.Violation.VPN_ACTIVE }

    Section("Родительский контроль: VPN и DNS") {
        if (!stopEnabled) Info("Работает только когда «Стоп-экран» включён. Сейчас он выключен.")
        if (!LockService.isEnabled) Info("⚠ Нужна служба специальных возможностей СуперСмарта (раздел «Защита»): без неё экран не проверяется.")

        SwitchRow("Перехватывать VPN", pg.vpnBlock) { v -> onChange(pg.copy(vpnBlock = v)) }
        Info("Если на экране любого приложения (Play Маркет, браузер, установщик) появляется слово из списка ниже — например «VPN», «ВПН», «прокси», Psiphon, WireGuard, — окно сразу закрывается и показывается стоп-экран. Приложения, которые умеют включать VPN, скрываются и не запускаются. Если VPN всё-таки включён, все приложения закрываются, пока его не отключат. Закрываются и системные настройки VPN. Не проверяются: сам СуперСмарт, клавиатура, телефон, SMS и исключения.")
        if (pg.vpnBlock && stopEnabled) Info(
            (if (foreignVpn) "⚠ Сейчас включён чужой VPN. " else "Чужой VPN не обнаружен ✓. ") +
                "Скрыто VPN-приложений: ${ParentShield.hiddenVpnApps(true).size}."
        )

        SwitchRow("Замок DNS: только AdGuard Family", pg.dnsLock) { v ->
            onChange(pg.copy(dnsLock = v))
            if (v) ensureFamily()
        }
        Info("Пока замок включён, «Частный DNS», DNS и «Настройки IP» в параметрах Wi-Fi и поиск «DNS» в настройках Android закрываются, обычный AdGuard и выключение DNS недоступны. Если DNS всё же сменили или выключили — стоп-экран с кнопкой «Вернуть AdGuard Family».")
        if (pg.dnsLock) Info(
            "Сейчас: " + when (verdict) {
                org.ivanivorontsov.launcher.stop.core.DnsLockPolicy.Verdict.FAMILY_PRIVATE_DNS -> "Частный DNS = ${policy.FAMILY_HOST} ✓"
                org.ivanivorontsov.launcher.stop.core.DnsLockPolicy.Verdict.FAMILY_VPN -> "AdGuard Family через DNS СуперСмарта ✓"
                org.ivanivorontsov.launcher.stop.core.DnsLockPolicy.Verdict.OTHER_PRIVATE_DNS -> "⚠ Частный DNS указывает на другой сервер (${ParentShield.privateDnsHost() ?: "?"})"
                org.ivanivorontsov.launcher.stop.core.DnsLockPolicy.Verdict.UNPROTECTED -> "⚠ AdGuard Family не включён"
            }
        )
        if (pg.dnsLock) OutlinedButton(onClick = ensureFamily) { Text("Вернуть AdGuard Family сейчас") }

        Spacer(Modifier.padding(4.dp))
        Text("Слова для перехвата (по одному в строке)", style = MaterialTheme.typography.bodyLarge)
        Info("Без звёздочек слово ищется целиком («прокси», Psiphon3). «*» в начале или в конце разрешает любые буквы с этой стороны: «*vpn*» найдёт ExpressVPN и VPNhub, «v2ray*» — v2rayNG. Регистр и «ё» не важны.")
        OutlinedTextField(wordsText, { wordsText = it }, modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 10)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val list = detector.parseWordList(wordsText)
                if (list.isEmpty()) Toast.makeText(ctx, "Список пуст — оставлен прежний", Toast.LENGTH_SHORT).show()
                else { onChange(pg.copy(words = list)); Toast.makeText(ctx, "Сохранено слов: ${list.size}", Toast.LENGTH_SHORT).show() }
            }) { Text("Сохранить слова") }
            OutlinedButton(onClick = { onChange(pg.copy(words = detector.DEFAULT_WORDS)) }) { Text("Стандартные") }
        }

        Spacer(Modifier.padding(4.dp))
        Text("Исключения (имена пакетов)", style = MaterialTheme.typography.bodyLarge)
        Info("Здесь слова не проверяются, и эти приложения не скрываются как VPN. Например, банк, который пишет «обнаружен VPN»: ru.sberbankmobile.")
        OutlinedTextField(exceptionsText, { exceptionsText = it }, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 6)
        Button(onClick = {
            val set = exceptionsText.split('\n', ',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            onChange(pg.copy(exceptions = set))
            Toast.makeText(ctx, "Исключений: ${set.size}", Toast.LENGTH_SHORT).show()
        }) { Text("Сохранить исключения") }

        Spacer(Modifier.padding(4.dp))
        Text("Усиленный режим (по желанию, через компьютер)", style = MaterialTheme.typography.bodyLarge)
        Info(
            "Права на изменение «Частного DNS»: " + (if (secureSettings) "есть ✓ — DNS возвращается на AdGuard Family сам." else "нет. Можно выдать один раз по USB: adb shell pm grant ${ctx.packageName} android.permission.WRITE_SECURE_SETTINGS") +
                "\nВладелец устройства (Device Owner): " + (if (deviceOwner) "да ✓ — Android сам запрещает менять VPN и «Частный DNS»." else "нет. Только на телефоне без аккаунтов: adb shell dpm set-device-owner ${ctx.packageName}/.stop.StopAdminReceiver")
        )
        if (deviceOwner) {
            SwitchRow("Запретить менять настройки Wi-Fi (владелец устройства)", pg.lockWifi) { v -> onChange(pg.copy(lockWifi = v)) }
            Info("Жёсткий вариант: Android закроет все настройки Wi-Fi, в том числе подключение к новым сетям. Без него DNS в параметрах Wi-Fi закрывается перехватом экрана.")
        }
        if (deviceOwner) OutlinedButton(onClick = {
            gate(true, "Снять права владельца устройства?") {
                runCatching {
                    val dpm = ctx.getSystemService(android.app.admin.DevicePolicyManager::class.java)
                    val admin = android.content.ComponentName(ctx, StopAdminReceiver::class.java)
                    dpm.clearUserRestriction(admin, android.os.UserManager.DISALLOW_CONFIG_VPN)
                    dpm.clearUserRestriction(admin, android.os.UserManager.DISALLOW_CONFIG_WIFI)
                    if (android.os.Build.VERSION.SDK_INT >= 29) dpm.clearUserRestriction(admin, android.os.UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
                    @Suppress("DEPRECATION") dpm.clearDeviceOwnerApp(ctx.packageName)
                }.onSuccess { StopGuard.store.log(HistoryEntry.SETTINGS, "Сняты права владельца устройства"); Toast.makeText(ctx, "Права владельца устройства сняты", Toast.LENGTH_LONG).show() }
                    .onFailure { Toast.makeText(ctx, "Не удалось: ${it.message}", Toast.LENGTH_LONG).show() }
            }
        }) { Text("Снять права владельца устройства") }
    }
}
