package org.ivanivorontsov.launcher.stop

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import org.ivanivorontsov.launcher.LauncherApp
import org.ivanivorontsov.launcher.stop.core.DnsLockPolicy
import org.ivanivorontsov.launcher.stop.core.HistoryEntry
import org.ivanivorontsov.launcher.ui.DnsVpnService
import org.ivanivorontsov.launcher.ui.LauncherTheme
import org.ivanivorontsov.launcher.ui.MainActivity
import org.ivanivorontsov.launcher.ui.collectAsStateCompat

/**
 * The parental-control stop screen for VPN / DNS events. Shown over SuperSmart after the offending
 * window was closed. Restoring AdGuard Family needs no password (it only tightens protection);
 * opening the system DNS settings or the parental settings does.
 */
class GuardBlockActivity : ComponentActivity() {
    private var reason by mutableStateOf(REASON_VPN_WORD)
    private var detail by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        read(intent)
        setContent {
            val spec by LauncherApp.instance.store.theme.collectAsStateCompat()
            WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !spec.dark
            LauncherTheme(spec) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                    BlockScreen(reason, detail, goHome = { goHome() })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        read(intent)
    }

    private fun read(i: Intent?) {
        reason = i?.getStringExtra(EXTRA_REASON) ?: REASON_VPN_WORD
        detail = i?.getStringExtra(EXTRA_DETAIL)
    }

    private fun goHome() {
        runCatching {
            startActivity(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }

    companion object {
        const val EXTRA_REASON = "reason"
        const val EXTRA_DETAIL = "detail"
        const val REASON_VPN_WORD = "vpn_word"
        const val REASON_VPN_APP = "vpn_app"
        const val REASON_VPN_ACTIVE = "vpn_active"
        const val REASON_VPN_SETTINGS = "vpn_settings"
        const val REASON_DNS_SETTINGS = "dns_settings"
        const val REASON_DNS_OTHER = "dns_other"
        const val REASON_DNS_OFF = "dns_off"

        private fun split(detail: String?): Pair<String?, String?> {
            if (detail == null) return null to null
            val i = detail.indexOf('\u0000')
            return if (i < 0) detail to null else detail.substring(0, i) to detail.substring(i + 1)
        }

        fun logText(reason: String, detail: String?, pkg: String): String {
            val (a, b) = split(detail)
            return when (reason) {
                REASON_VPN_WORD -> "Перехват VPN: «${a ?: "vpn"}» на экране ${b ?: pkg}"
                REASON_VPN_SETTINGS -> "Закрыты настройки VPN"
                REASON_DNS_SETTINGS -> "Закрыты настройки DNS (Частный DNS / Wi-Fi / поиск)"
                REASON_VPN_ACTIVE -> "Закрыто ${a ?: pkg}: включён VPN"
                REASON_DNS_OTHER, REASON_DNS_OFF -> "Закрыто ${a ?: pkg}: DNS не AdGuard Family"
                REASON_VPN_APP -> "Заблокировано VPN-приложение ${a ?: pkg}"
                else -> "Родительский контроль: $reason"
            }
        }

        fun title(reason: String) = when (reason) {
            REASON_VPN_WORD, REASON_VPN_APP, REASON_VPN_SETTINGS -> "VPN заблокирован"
            REASON_VPN_ACTIVE -> "Включён чужой VPN"
            REASON_DNS_SETTINGS -> "DNS закреплён"
            else -> "DNS изменён"
        }

        fun message(reason: String, detail: String?, label: (String) -> String): String {
            val (a, b) = split(detail)
            return when (reason) {
                REASON_VPN_WORD -> "На экране ${b?.let { "«$it»" } ?: "приложения"} упоминается «${a ?: "VPN"}». Приложения и страницы про VPN и прокси закрываются родительским контролем."
                REASON_VPN_APP -> "«${a?.let(label) ?: "Приложение"}» умеет включать VPN, поэтому оно скрыто и не запускается, пока работает родительский контроль."
                REASON_VPN_ACTIVE -> "На телефоне работает VPN другого приложения. Пока он включён, приложения закрываются. Нажмите «Отключить чужой VPN»: его место займёт защищённый DNS AdGuard Family."
                REASON_VPN_SETTINGS -> "Настройки VPN закрыты родительским контролем."
                REASON_DNS_SETTINGS -> "Настройки DNS закреплены родительским контролем: «Частный DNS», DNS в параметрах Wi-Fi и поиск по настройкам закрыты. Разрешён только AdGuard Family DNS (${DnsLockPolicy.FAMILY_HOST})."
                REASON_DNS_OTHER -> "«Частный DNS» сейчас указывает на другой сервер. Разрешён только AdGuard Family DNS (${DnsLockPolicy.FAMILY_HOST})."
                else -> "Защищённый DNS AdGuard Family выключен. Верните его, чтобы продолжить."
            }
        }
    }
}

@Composable
private fun BlockScreen(reason: String, detail: String?, goHome: () -> Unit) {
    val ctx = LocalContext.current as Activity
    var status by remember { mutableStateOf("") }
    var askPassword by remember { mutableStateOf<(() -> Unit)?>(null) }
    val isViolation = reason == GuardBlockActivity.REASON_VPN_ACTIVE || reason == GuardBlockActivity.REASON_DNS_OTHER ||
        reason == GuardBlockActivity.REASON_DNS_OFF
    val labelOf: (String) -> String = { p -> LauncherApp.instance.apps.apps.value.firstOrNull { it.pkg == p }?.label ?: p }

    BackHandler { goHome() }
    // A violation screen closes itself as soon as the problem is gone.
    if (isViolation) LaunchedEffect(reason) {
        while (true) {
            delay(1_500)
            ParentShield.check(fromTick = false)
            if (ParentShield.violation == null) { goHome(); break }
        }
    }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(ctx, Intent(ctx, DnsVpnService::class.java).putExtra(DnsVpnService.EXTRA_FAMILY, true))
            }.onSuccess { status = "AdGuard Family DNS включается…" }
                .onFailure { status = "Не удалось включить DNS: ${it.message}" }
        } else status = "Разрешение VPN не дано."
    }

    fun restoreFamily() {
        if (ParentShield.restoreFamilyPrivateDns()) {
            StopGuard.store.log(HistoryEntry.SETTINGS, "Частный DNS возвращён на AdGuard Family")
            status = "Частный DNS: ${DnsLockPolicy.FAMILY_HOST} ✓"
            return
        }
        if (reason == GuardBlockActivity.REASON_DNS_OTHER) {
            // Another Private DNS host bypasses any VPN-based filter: it has to be changed in Android settings.
            status = "Без особого разрешения СуперСмарт не может сам изменить «Частный DNS». Откройте его под паролем и выберите ${DnsLockPolicy.FAMILY_HOST} (имя уже скопировано)."
            copyHost(ctx)
            return
        }
        val prepare = runCatching { VpnService.prepare(ctx) }.getOrNull()
        if (prepare == null) {
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(ctx, Intent(ctx, DnsVpnService::class.java).putExtra(DnsVpnService.EXTRA_FAMILY, true))
            }
            status = "AdGuard Family DNS включается…"
        } else {
            ParentShield.allowVpnConsentFor(60_000)
            consent.launch(prepare)
        }
    }

    fun withPassword(action: () -> Unit) {
        if (!StopGuard.store.hasPassword) action() else askPassword = action
    }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Spacer(Modifier.height(32.dp))
        Text("⛔", fontSize = 64.sp)
        Text(GuardBlockActivity.title(reason), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(GuardBlockActivity.message(reason, detail, labelOf), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Text("Родительский контроль «Стоп-экран»", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        when (reason) {
            GuardBlockActivity.REASON_VPN_ACTIVE ->
                Button(onClick = { restoreFamily() }, modifier = Modifier.fillMaxWidth()) { Text("Отключить чужой VPN (включить AdGuard Family)") }
            GuardBlockActivity.REASON_DNS_OTHER, GuardBlockActivity.REASON_DNS_OFF -> {
                Button(onClick = { restoreFamily() }, modifier = Modifier.fillMaxWidth()) { Text("Вернуть AdGuard Family") }
                OutlinedButton(onClick = {
                    withPassword {
                        ParentShield.allowFor(180_000)
                        copyHost(ctx)
                        StopGuard.store.log(HistoryEntry.SETTINGS, "Открыта настройка «Частный DNS» по паролю")
                        runCatching { ctx.startActivity(Intent(if (Build.VERSION.SDK_INT >= 28) "android.settings.PRIVATE_DNS_SETTINGS" else android.provider.Settings.ACTION_WIRELESS_SETTINGS)) }
                            .onFailure { runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS)) } }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Открыть «Частный DNS» (пароль)") }
            }
            GuardBlockActivity.REASON_VPN_APP -> detail?.let { pkg ->
                OutlinedButton(onClick = {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))) }
                }, modifier = Modifier.fillMaxWidth()) { Text("Удалить это приложение") }
            }
        }
        OutlinedButton(onClick = {
            ctx.startActivity(Intent(ctx, StopActivity::class.java))
        }, modifier = Modifier.fillMaxWidth()) { Text("Настройки родительского контроля (пароль)") }
        TextButton(onClick = goHome) { Text("На главный экран") }
    }

    askPassword?.let { action ->
        var pw by remember { mutableStateOf("") }
        var msg by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { askPassword = null },
            title = { Text("Пароль родительского контроля") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(pw, { pw = it; msg = "" }, singleLine = true, label = { Text("Пароль") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                    if (msg.isNotEmpty()) Text(msg, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    when (val r = StopGuard.store.check(pw)) {
                        StopStore.Check.Ok -> { askPassword = null; action() }
                        StopStore.Check.Wrong -> msg = "Неверный пароль"
                        is StopStore.Check.Wait -> msg = "Подождите ${(r.ms + 999) / 1000} с"
                    }
                }) { Text("Открыть") }
            },
            dismissButton = { TextButton(onClick = { askPassword = null }) { Text("Отмена") } }
        )
    }
}

private fun copyHost(ctx: Activity) {
    runCatching {
        ctx.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Private DNS hostname", DnsLockPolicy.FAMILY_HOST))
    }
    Toast.makeText(ctx, "Скопировано: ${DnsLockPolicy.FAMILY_HOST}", Toast.LENGTH_SHORT).show()
}
