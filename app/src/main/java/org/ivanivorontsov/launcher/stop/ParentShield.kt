package org.ivanivorontsov.launcher.stop

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings as SysSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.ivanivorontsov.launcher.BuildConfig
import org.ivanivorontsov.launcher.LauncherApp
import org.ivanivorontsov.launcher.stop.core.DnsLockPolicy
import org.ivanivorontsov.launcher.stop.core.HistoryEntry
import org.ivanivorontsov.launcher.stop.core.ParentGuardSettings
import org.ivanivorontsov.launcher.stop.core.VpnWordDetector
import org.ivanivorontsov.launcher.ui.DnsVpnService

/**
 * Parental-control extras of «Стоп-экран» (1.4.23): VPN interception and the AdGuard Family DNS lock.
 *
 * Works only while «Стоп-экран» is on AND the matching switch is on (both are changed only after the
 * Stop Screen password). Never active in the Google Play build.
 *
 * Layers, strongest first:
 *  1. Device Owner (only if the parent provisioned it via adb): DevicePolicyManager pins Private DNS to
 *     family.adguard-dns.com and sets DISALLOW_CONFIG_PRIVATE_DNS / DISALLOW_CONFIG_VPN.
 *  2. WRITE_SECURE_SETTINGS granted via adb: Private DNS is silently put back to AdGuard Family
 *     (technique from PrivateDNSAndroid by karasevm, MIT).
 *  3. Without those: Accessibility closes Settings → VPN / Private DNS, screens that mention VPN,
 *     VPN-capable apps are hidden and intercepted, an active foreign VPN or a non-Family DNS shows the
 *     block screen, and the launcher's own DNS-only VPN provides AdGuard Family filtering.
 */
object ParentShield {
    enum class Violation { VPN_ACTIVE, DNS_OTHER, DNS_OFF }

    private val h = Handler(Looper.getMainLooper())
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var ctx: Context

    @Volatile private var cached: ParentGuardSettings = ParentGuardSettings.DEFAULTS
    @Volatile var terms: List<VpnWordDetector.Term> = VpnWordDetector.compile(ParentGuardSettings.DEFAULTS.words); private set
    @Volatile var vpnApps: Set<String> = emptySet(); private set
    @Volatile var violation: Violation? = null; private set
    /** Short window after the password (or after our own VPN consent) in which settings/consent pages stay open. */
    @Volatile var allowUntil = 0L
    @Volatile private var lastBlockShown = 0L
    @Volatile private var lastFamilyAutostart = 0L
    private var vpnCallbackRegistered = false

    val settings: ParentGuardSettings get() = cached

    private fun stopOn(): Boolean = runCatching { StopGuard.view.value.enabled }.getOrDefault(false)
    fun vpnBlockActive(): Boolean = !BuildConfig.PLAY && ::ctx.isInitialized && cached.vpnBlock && stopOn()
    fun dnsLockActive(): Boolean = !BuildConfig.PLAY && ::ctx.isInitialized && cached.dnsLock && stopOn()
    fun anyActive(): Boolean = vpnBlockActive() || dnsLockActive()
    fun allowedNow(): Boolean = SystemClock.uptimeMillis() <= allowUntil
    fun allowFor(ms: Long) { allowUntil = SystemClock.uptimeMillis() + ms }
    /** Android's VPN consent dialog for the launcher's own Family DNS (a tightening action: no password). */
    @Volatile private var vpnConsentUntil = 0L
    fun allowVpnConsentFor(ms: Long) { vpnConsentUntil = SystemClock.uptimeMillis() + ms }
    fun vpnConsentAllowed(): Boolean = SystemClock.uptimeMillis() <= vpnConsentUntil

    fun init(context: Context) {
        if (BuildConfig.PLAY) return
        ctx = context.applicationContext
        cached = StopGuard.store.parentGuard
        terms = VpnWordDetector.compile(cached.words)
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REPLACED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(ctx, object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val pkg = i.data?.schemeSpecificPart
                    refreshVpnApps { added ->
                        if (i.action == Intent.ACTION_PACKAGE_ADDED && pkg != null && pkg in added && vpnBlockActive()) {
                            StopGuard.store.log(HistoryEntry.TAMPER, "Установлено VPN-приложение: $pkg")
                            showBlock(GuardBlockActivity.REASON_VPN_APP, pkg)
                        }
                    }
                }
            }, f, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        registerVpnCallback()
        refreshVpnApps()
        h.postDelayed({ applyAll() }, 1_500)
    }

    /** Called only from the password-unlocked Stop Screen settings. */
    fun update(next: ParentGuardSettings) {
        if (BuildConfig.PLAY) return
        val prev = cached
        StopGuard.store.parentGuard = next
        cached = next
        terms = VpnWordDetector.compile(next.words)
        if (prev.vpnBlock != next.vpnBlock) StopGuard.store.log(HistoryEntry.SETTINGS, if (next.vpnBlock) "Перехват VPN включён" else "Перехват VPN выключен")
        if (prev.dnsLock != next.dnsLock) StopGuard.store.log(HistoryEntry.SETTINGS, if (next.dnsLock) "Замок DNS (AdGuard Family) включён" else "Замок DNS выключен")
        if (prev.words != next.words) StopGuard.store.log(HistoryEntry.SETTINGS, "Изменён список слов перехвата VPN")
        if (prev.exceptions != next.exceptions) StopGuard.store.log(HistoryEntry.SETTINGS, "Изменены исключения перехвата VPN")
        refreshVpnApps()
        applyAll()
    }

    /** Stop Screen on/off or settings changed: device policies, DNS self-heal, accessibility subscription. */
    fun applyAll() {
        if (BuildConfig.PLAY || !::ctx.isInitialized) return
        io.launch { applyDevicePolicies() }
        org.ivanivorontsov.launcher.service.LockService.refreshEventSubscription()
        StopGuard.publish()
        check(fromTick = false)
    }

    /** «Стоп-экран» switched on/off: apply or lift device policies and recheck. */
    fun onStopToggled() {
        if (BuildConfig.PLAY || !::ctx.isInitialized) return
        io.launch { applyDevicePolicies() }
        refreshVpnApps()
        check(fromTick = false)
    }

    // ---------------- VPN-capable apps ----------------

    /** Every app that declares an `android.net.VpnService`, plus well-known VPN packages among the visible apps. */
    fun refreshVpnApps(onDone: ((Set<String>) -> Unit)? = null) {
        if (BuildConfig.PLAY || !::ctx.isInitialized) return
        io.launch {
            val own = ctx.packageName
            val pm = ctx.packageManager
            val found = HashSet<String>()
            runCatching {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(Intent(VpnService.SERVICE_INTERFACE), PackageManager.GET_META_DATA)
                    .mapNotNullTo(found) { it.serviceInfo?.packageName }
            }
            runCatching { LauncherApp.instance.apps.apps.value.map { it.pkg }.filterTo(found) { VpnWordDetector.isKnownVpnPackage(it) } }
            found.remove(own)
            val next = found - cached.exceptions
            val changed = next != vpnApps
            vpnApps = next
            h.post {
                if (changed) StopGuard.publish()
                onDone?.invoke(next)
            }
        }
    }

    /** Extra packages hidden/intercepted by «Стоп-экран» while VPN interception is on. */
    fun hiddenVpnApps(stopEnabled: Boolean): Set<String> =
        if (!BuildConfig.PLAY && ::ctx.isInitialized && cached.vpnBlock && stopEnabled) vpnApps else emptySet()

    // ---------------- Foreign VPN ----------------

    private fun registerVpnCallback() {
        if (vpnCallbackRegistered) return
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                // Our own tunnel needs a moment to mark itself as running: re-check after it settles.
                override fun onAvailable(network: Network) { h.postDelayed({ check(fromTick = false) }, 1_500) }
                override fun onLost(network: Network) { h.postDelayed({ check(fromTick = false) }, 800) }
            })
            vpnCallbackRegistered = true
        }
    }

    fun vpnTransportActive(): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        return runCatching {
            @Suppress("DEPRECATION")
            cm.allNetworks.any { n -> cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
        }.getOrDefault(false)
    }

    private fun ownVpnRunning(): Boolean =
        DnsVpnService.tunnelUp || SystemClock.elapsedRealtime() - DnsVpnService.startedAt < 6_000

    /** Our tunnel was revoked (another VPN took the slot, or it was switched off in Android). */
    fun onOwnVpnRevoked() {
        if (!anyActive()) return
        h.postDelayed({ check(fromTick = false) }, 1_500)
    }

    // ---------------- DNS ----------------

    fun privateDnsMode(): String? = runCatching { SysSettings.Global.getString(ctx.contentResolver, "private_dns_mode") }.getOrNull()
    fun privateDnsHost(): String? = runCatching { SysSettings.Global.getString(ctx.contentResolver, "private_dns_specifier") }.getOrNull()

    fun dnsVerdict(): DnsLockPolicy.Verdict {
        val ownFamily = DnsVpnService.tunnelUp && DnsVpnService.tunnelFamily
        var mode = privateDnsMode()
        var host = privateDnsHost()
        if (mode == null && Build.VERSION.SDK_INT >= 28) {
            // Settings.Global not readable on this firmware: ask the network stack (public API).
            val strictHost = runCatching {
                val cm = ctx.getSystemService(ConnectivityManager::class.java)
                @Suppress("DEPRECATION")
                cm.allNetworks.firstNotNullOfOrNull { n ->
                    val caps = cm.getNetworkCapabilities(n)
                    if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) null
                    else cm.getLinkProperties(n)?.privateDnsServerName
                }
            }.getOrNull()
            if (strictHost != null) { mode = DnsLockPolicy.MODE_HOSTNAME; host = strictHost }
        }
        return DnsLockPolicy.evaluate(mode, host, ownFamily)
    }

    fun canWriteSecureSettings(): Boolean =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun admin() = ComponentName(ctx, StopAdminReceiver::class.java)
    fun isDeviceOwner(): Boolean = runCatching {
        ctx.getSystemService(DevicePolicyManager::class.java)?.isDeviceOwnerApp(ctx.packageName) == true
    }.getOrDefault(false)

    /** Puts AdGuard Family back as Private DNS if the app is allowed to; returns true on success. */
    fun restoreFamilyPrivateDns(): Boolean {
        if (isDeviceOwner() && Build.VERSION.SDK_INT >= 29) {
            io.launch { applyDevicePolicies() }
            return true
        }
        if (!canWriteSecureSettings()) return false
        return runCatching {
            // Same keys/values as AOSP and PrivateDNSAndroid (MIT): hostname mode + specifier.
            SysSettings.Global.putString(ctx.contentResolver, "private_dns_specifier", DnsLockPolicy.FAMILY_HOST)
            SysSettings.Global.putString(ctx.contentResolver, "private_dns_mode", DnsLockPolicy.MODE_HOSTNAME)
        }.getOrDefault(false)
    }

    /** Starts the launcher's own DNS-only VPN in Family mode if Android already allowed it (no dialog needed). */
    fun startFamilyVpnIfPermitted(): Boolean {
        if (DnsVpnService.privateDnsStrict(ctx)) return false
        if (runCatching { VpnService.prepare(ctx) }.getOrNull() != null) return false
        return runCatching {
            androidx.core.content.ContextCompat.startForegroundService(
                ctx, Intent(ctx, DnsVpnService::class.java).putExtra(DnsVpnService.EXTRA_FAMILY, true)
            )
            true
        }.getOrDefault(false)
    }

    private fun applyDevicePolicies() {
        if (!isDeviceOwner()) return
        val dpm = ctx.getSystemService(DevicePolicyManager::class.java) ?: return
        val a = admin()
        val dns = dnsLockActive(); val vpn = vpnBlockActive()
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                if (dns) {
                    // May block for a few seconds (it validates the resolver): always on a worker thread.
                    dpm.setGlobalPrivateDnsModeSpecifiedHost(a, DnsLockPolicy.FAMILY_HOST)
                    dpm.addUserRestriction(a, UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
                } else {
                    dpm.clearUserRestriction(a, UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
                }
            }
        }
        runCatching {
            // Opt-in and broad: no Wi-Fi settings at all (also no connecting to a new network).
            if (dns && cached.lockWifi) dpm.addUserRestriction(a, UserManager.DISALLOW_CONFIG_WIFI)
            else dpm.clearUserRestriction(a, UserManager.DISALLOW_CONFIG_WIFI)
        }
        runCatching {
            if (vpn) dpm.addUserRestriction(a, UserManager.DISALLOW_CONFIG_VPN)
            else dpm.clearUserRestriction(a, UserManager.DISALLOW_CONFIG_VPN)
        }
    }

    // ---------------- periodic / event check ----------------

    /** Recomputes [violation]; heals what can be healed silently; shows the block screen for new violations. */
    fun check(fromTick: Boolean) {
        if (BuildConfig.PLAY || !::ctx.isInitialized) return
        if (!anyActive()) { violation = null; return }
        // Strict Private DNS + our DNS tunnel = no DNS at all (Android cannot reach the DoT resolver through the
        // tunnel's routes). Strict family DNS already filters, so the tunnel is shut down instead.
        if (DnsVpnService.tunnelUp && DnsVpnService.privateDnsStrict(ctx)) {
            StopGuard.store.log(HistoryEntry.SETTINGS, "DNS-VPN выключен: включён «Частный DNS» с именем хоста")
            ctx.startService(Intent(ctx, DnsVpnService::class.java).setAction(DnsVpnService.ACTION_STOP).putExtra(DnsVpnService.EXTRA_AUTHORIZED, true))
            h.postDelayed({ check(fromTick = false) }, 1_500)
            return
        }
        var v: Violation? = null
        if (vpnBlockActive() && DnsLockPolicy.isForeignVpn(vpnTransportActive(), ownVpnRunning())) v = Violation.VPN_ACTIVE
        if (v == null && dnsLockActive()) {
            var verdict = dnsVerdict()
            if (DnsLockPolicy.isViolation(verdict) && (canWriteSecureSettings() || isDeviceOwner())) {
                if (restoreFamilyPrivateDns()) {
                    StopGuard.store.log(HistoryEntry.TAMPER, "Частный DNS возвращён на AdGuard Family")
                    verdict = dnsVerdict()
                }
            }
            if (verdict == DnsLockPolicy.Verdict.UNPROTECTED && !vpnTransportActive()) {
                // Our Family VPN dropped (reboot, killed): bring it back if Android still allows it silently.
                val now = SystemClock.elapsedRealtime()
                if (now - lastFamilyAutostart > 30_000) {
                    lastFamilyAutostart = now
                    if (startFamilyVpnIfPermitted()) return
                }
            }
            v = when (verdict) {
                DnsLockPolicy.Verdict.OTHER_PRIVATE_DNS -> Violation.DNS_OTHER
                DnsLockPolicy.Verdict.UNPROTECTED -> if (ownVpnRunning()) null else Violation.DNS_OFF
                else -> null
            }
        }
        val prev = violation
        violation = v
        if (v != null && v != prev) {
            StopGuard.store.log(HistoryEntry.TAMPER, when (v) {
                Violation.VPN_ACTIVE -> "Обнаружен включённый VPN"
                Violation.DNS_OTHER -> "Частный DNS изменён: ${privateDnsHost() ?: "другой сервер"}"
                Violation.DNS_OFF -> "AdGuard Family DNS выключен"
            })
            // Not while the parent is in the unlocked settings or Android's VPN consent for our Family DNS is pending.
            val parentBusy = StopActivity.editingUnlocked || vpnConsentAllowed()
            if (!parentBusy && ctx.getSystemService(PowerManager::class.java)?.isInteractive == true) showBlock(reasonFor(v), StopGuard.lastForeground)
        }
    }

    fun reasonFor(v: Violation) = when (v) {
        Violation.VPN_ACTIVE -> GuardBlockActivity.REASON_VPN_ACTIVE
        Violation.DNS_OTHER -> GuardBlockActivity.REASON_DNS_OTHER
        Violation.DNS_OFF -> GuardBlockActivity.REASON_DNS_OFF
    }

    /** While a violation lasts every ordinary app is sent to the block screen (like a pause). */
    fun shouldBlockForeground(pkg: String): Boolean {
        val v = violation ?: return false
        if (!anyActive() || allowedNow()) return false
        if (v == Violation.VPN_ACTIVE && !vpnBlockActive()) return false
        return pkg != ctx.packageName && pkg !in StopGuard.protectedPackages()
    }

    // ---------------- block screen ----------------

    fun showBlock(reason: String, detail: String?) {
        if (!::ctx.isInitialized) return
        val now = SystemClock.uptimeMillis()
        if (now - lastBlockShown < 800) return
        lastBlockShown = now
        val intent = Intent(ctx, GuardBlockActivity::class.java)
            .putExtra(GuardBlockActivity.EXTRA_REASON, reason)
            .putExtra(GuardBlockActivity.EXTRA_DETAIL, detail)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        // The accessibility service may start activities from the background; fall back to the app context.
        val started = org.ivanivorontsov.launcher.service.LockService.startFromService(intent)
        if (!started) runCatching { ctx.startActivity(intent) }
    }
}
