package org.ivanivorontsov.launcher.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.ivanivorontsov.launcher.stop.StopGuard
import org.ivanivorontsov.launcher.ui.MainActivity

/**
 * Accessibility protection for Stop Screen.
 * Blocked apps are sent back to SuperSmart itself, not blindly to the system HOME target:
 * that remains reliable even if the device's default launcher was changed outside SuperSmart.
 */
class LockService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastHome = 0L
    private var lastAppliedEvents = Int.MIN_VALUE
    private var lastAppliedTimeout = Long.MIN_VALUE
    private var lastAppliedAllPackages: Boolean? = null
    private val ime by lazy {
        runCatching {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .inputMethodList.map { it.packageName }.toSet()
        }.getOrDefault(emptySet())
    }

    override fun onServiceConnected() {
        instance = this
        refreshEventSubscription()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    private fun refreshEventSubscription() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { refreshEventSubscription() }
            return
        }
        val stopEnabled = runCatching { StopGuard.view.value.enabled }.getOrDefault(false)
        val config = runCatching { org.ivanivorontsov.launcher.LauncherApp.instance.store.config.value }.getOrNull()
        val trackForeground = config?.digitOverlay == true &&
            config.digitMode == org.ivanivorontsov.launcher.core.DigitMode.APP
        val guardScan = stopEnabled && org.ivanivorontsov.launcher.stop.ParentShield.anyActive()
        val events = LockServicePolicy.eventTypes(stopEnabled, trackForeground, guardScan, launcherInForeground)
        val packages = LockServicePolicy.packageNames(stopEnabled, trackForeground)
        // While Stop Screen is active, deliver every foreground transition immediately.
        val timeout = LockServicePolicy.notificationTimeoutMs(stopEnabled, trackForeground)
        val allPackages = packages == null
        if (lastAppliedEvents == events && lastAppliedTimeout == timeout && lastAppliedAllPackages == allPackages) return

        val info = runCatching { serviceInfo }.getOrNull() ?: return
        val samePackages = if (events == 0) {
            info.packageNames.isNullOrEmpty()
        } else {
            info.packageNames?.toSet() == packages?.toSet()
        }
        if (info.eventTypes == events && samePackages && info.notificationTimeout == timeout) {
            lastAppliedEvents = events
            lastAppliedTimeout = timeout
            lastAppliedAllPackages = allPackages
            return
        }

        info.eventTypes = events
        info.packageNames = packages
        info.notificationTimeout = timeout
        if (runCatching { setServiceInfo(info) }.isSuccess) {
            lastAppliedEvents = events
            lastAppliedTimeout = timeout
            lastAppliedAllPackages = allPackages
        }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        e ?: return
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            e.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        ) {
            onGuardContentEvent(e)
            return
        }
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return

        val state = StopGuard.view.value
        val config = runCatching { org.ivanivorontsov.launcher.LauncherApp.instance.store.config.value }.getOrNull()
        val trackForeground = config?.digitOverlay == true &&
            config.digitMode == org.ivanivorontsov.launcher.core.DigitMode.APP
        if (!state.enabled && !trackForeground) return

        val pkg = e.packageName?.toString() ?: return
        if (pkg != "com.android.systemui" && pkg !in ime) {
            val ownNow = (pkg == packageName)
            if (ownNow != launcherInForeground) {
                launcherInForeground = ownNow
                refreshEventSubscription()
            }
            if (state.enabled) StopGuard.lastForeground = pkg
            if (trackForeground) ForegroundClock.note(pkg)
        }
        if (!state.enabled) return

        if (closeTranslatorAlice(pkg, e.className, e.text?.joinToString("\n"), walkTree = true)) return

        // Fast path: no view-tree traversal for ordinary blocked applications.
        if (StopGuard.isForbidden(pkg)) {
            returnToSuperSmart(pkg)
            return
        }

        // Parental control: VPN interception and the AdGuard Family DNS lock.
        if (guardWindow(pkg, e.className, null)) return

        val strictMode = runCatching { StopGuard.store.settings.strictMode }.getOrDefault(false)
        val homePickerCandidate = HomePickerPolicy.isCandidatePackage(pkg)
        if (!homePickerCandidate && (!strictMode || pkg !in GUARDED_PKGS)) return

        val now = SystemClock.uptimeMillis()
        // The launcher picker is blocked for the entire time Stop Screen is enabled.
        // The permission grace window does not apply to a default-home selector.
        if (!homePickerCandidate && now <= grantUntil) return

        // Class-name hits avoid walking the tree. Other pages get one bounded traversal.
        if (isSettingsDeviceAdminPage(pkg, e.className, "")) {
            kickToHome("Попытка открыть управление администратором устройства")
            return
        }

        val root = runCatching { rootInActiveWindow }.getOrNull()
        val signals = inspectPage(root, pkg, e.className)

        if (signals.homePicker) {
            kickToHome("Заблокирована попытка сменить лаунчер во время Стоп-экрана")
            return
        }

        if (pkg == "com.android.settings" && signals.deviceAdmin) {
            kickToHome("Попытка открыть управление администратором устройства")
            return
        }

        if (strictMode && signals.sensitive) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            StopGuard.store.log(
                org.ivanivorontsov.launcher.stop.core.HistoryEntry.TAMPER,
                "Попытка открыть защищённую страницу настроек"
            )
        }
    }

    // ---------------- parental control: VPN / DNS (1.4.23) ----------------

    private var guardScanPending = false
    private var lastGuardScan = 0L
    private var lastGuardAction = 0L

    private fun guardSkips(pkg: String): Boolean =
        pkg == packageName || pkg == "com.android.systemui" || pkg in ime ||
            pkg in org.ivanivorontsov.launcher.stop.ParentShield.settings.exceptions ||
            pkg in StopGuard.protectedPackages()

    private fun searchLike(pkg: String): Boolean = rootInActiveWindow?.packageName?.toString()?.endsWith("settings.intelligence") == true

    /** Content/typing events: throttled re-scan of the active window (Play Market search results etc.). */
    private var lastAliceBack = 0L

    /**
     * Yandex Translator (ru.yandex.translate) gained an Alice AI chat in 2025 and a fuller one
     * on 11 Dec 2026. Translation stays; the chat is sent back. No extra global content stream:
     * that stream was what made Realme UI hitch. A window change is enough for a new screen,
     * and a content event is used only when the parental scanner is already subscribed.
     */
    private fun closeTranslatorAlice(pkg: String, className: CharSequence?, text: String?, walkTree: Boolean): Boolean {
        if (!org.ivanivorontsov.launcher.stop.core.TranslatorAlice.isTranslator(pkg)) return false
        val hit = org.ivanivorontsov.launcher.stop.core.TranslatorAlice.isAliceScreen(pkg, className, text) ||
            (walkTree && runCatching { rootInActiveWindow }.getOrNull()?.let { root ->
                org.ivanivorontsov.launcher.stop.core.TranslatorAlice.isAliceScreen(pkg, className, collectText(root))
            } == true)
        if (!hit) return false
        val now = SystemClock.uptimeMillis()
        if (now - lastAliceBack < 800L) return true
        lastAliceBack = now
        performGlobalAction(GLOBAL_ACTION_BACK)
        StopGuard.store.log(
            org.ivanivorontsov.launcher.stop.core.HistoryEntry.TAMPER,
            "Закрыт чат Алисы в Яндекс Переводчике"
        )
        return true
    }

    private fun onGuardContentEvent(e: AccessibilityEvent) {
        val earlyPkg = e.packageName?.toString()
        if (StopGuard.view.value.enabled && earlyPkg != null &&
            closeTranslatorAlice(earlyPkg, e.className, e.text?.joinToString("\n"), walkTree = false)
        ) return
        val shield = org.ivanivorontsov.launcher.stop.ParentShield
        if (!StopGuard.view.value.enabled || !shield.anyActive()) return
        val pkg = e.packageName?.toString() ?: return
        if (guardSkips(pkg)) return
        if (e.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && !shield.allowedNow()) {
            val policy = org.ivanivorontsov.launcher.stop.core.DnsLockPolicy
            val typed = e.text?.joinToString(" ").orEmpty()
            // Settings search: «DNS» / «VPN» typed there leads straight to the protected pages.
            if (policy.isSearchPage(pkg, e.className) || (policy.isSettingsPackage(pkg) && typed.isNotEmpty() && e.className?.contains("EditText") == true && searchLike(pkg))) {
                if (shield.dnsLockActive() && policy.mentionsDns(typed)) {
                    closeWindow(pkg, org.ivanivorontsov.launcher.stop.GuardBlockActivity.REASON_DNS_SETTINGS, null, back = true); return
                }
                if (shield.vpnBlockActive()) {
                    org.ivanivorontsov.launcher.stop.core.VpnWordDetector.find(typed, shield.terms)?.let { closeForWord(pkg, it); return }
                }
            } else if (shield.vpnBlockActive() && !policy.isSettingsPackage(pkg)) {
                // Typing «vpn» in a search field: react on the typed text itself, no tree walk.
                org.ivanivorontsov.launcher.stop.core.VpnWordDetector.find(typed, shield.terms)?.let { closeForWord(pkg, it); return }
            }
        }
        if (guardScanPending) return
        guardScanPending = true
        val delay = (lastGuardScan + GUARD_SCAN_INTERVAL_MS - SystemClock.uptimeMillis()).coerceIn(0L, GUARD_SCAN_INTERVAL_MS)
        mainHandler.postDelayed({
            guardScanPending = false
            lastGuardScan = SystemClock.uptimeMillis()
            val root = runCatching { rootInActiveWindow }.getOrNull() ?: return@postDelayed
            val rootPkg = root.packageName?.toString() ?: return@postDelayed
            if (!guardSkips(rootPkg)) guardWindow(rootPkg, null, root)
        }, delay)
    }

    /**
     * Returns true when the window was closed. Settings get page-specific checks (VPN page, Private DNS
     * chooser); every other app gets the configurable word search.
     */
    private fun guardWindow(pkg: String, className: CharSequence?, knownRoot: AccessibilityNodeInfo?): Boolean {
        val shield = org.ivanivorontsov.launcher.stop.ParentShield
        if (!shield.anyActive() || guardSkips(pkg)) return false
        val policy = org.ivanivorontsov.launcher.stop.core.DnsLockPolicy
        val block = org.ivanivorontsov.launcher.stop.GuardBlockActivity

        if (pkg == "com.android.vpndialogs" && shield.vpnConsentAllowed()) return false
        if (shield.shouldBlockForeground(pkg)) {
            closeWindow(pkg, shield.violation?.let { shield.reasonFor(it) } ?: block.REASON_VPN_ACTIVE, pkg, back = false)
            return true
        }
        if (shield.allowedNow()) return false

        val settingsPkg = policy.isSettingsPackage(pkg)
        if (settingsPkg && shield.vpnBlockActive() && policy.isVpnSettingsPage(pkg, className, "")) {
            closeWindow(pkg, block.REASON_VPN_SETTINGS, null, back = true); return true
        }
        if (settingsPkg && shield.dnsLockActive() && (policy.isPrivateDnsPage(pkg, className, "") || policy.isWifiDnsEditor(pkg, className, ""))) {
            closeWindow(pkg, block.REASON_DNS_SETTINGS, null, back = true); return true
        }
        if (settingsPkg && !shield.anyActive()) return false
        if (!settingsPkg && !shield.vpnBlockActive()) return false

        val root = knownRoot ?: runCatching { rootInActiveWindow }.getOrNull() ?: return false
        val text = collectText(root)
        if (settingsPkg) {
            if (shield.vpnBlockActive() && policy.isVpnSettingsPage(pkg, className, text)) {
                closeWindow(pkg, block.REASON_VPN_SETTINGS, null, back = true); return true
            }
            if (shield.dnsLockActive() && (policy.isPrivateDnsPage(pkg, className, text) || policy.isWifiDnsEditor(pkg, className, text))) {
                closeWindow(pkg, block.REASON_DNS_SETTINGS, null, back = true); return true
            }
            if (policy.isSearchPage(pkg, className)) {
                // Settings search results/query mentioning DNS or VPN.
                if (shield.dnsLockActive() && policy.mentionsDns(text)) {
                    closeWindow(pkg, block.REASON_DNS_SETTINGS, null, back = true); return true
                }
                if (shield.vpnBlockActive()) {
                    org.ivanivorontsov.launcher.stop.core.VpnWordDetector.find(text, shield.terms)?.let { closeForWord(pkg, it); return true }
                }
            }
            return false
        }
        val word = org.ivanivorontsov.launcher.stop.core.VpnWordDetector.find(text, shield.terms) ?: return false
        closeForWord(pkg, word)
        return true
    }

    private fun closeForWord(pkg: String, word: String) {
        val label = org.ivanivorontsov.launcher.LauncherApp.instance.apps.apps.value.firstOrNull { it.pkg == pkg }?.label ?: pkg
        closeWindow(pkg, org.ivanivorontsov.launcher.stop.GuardBlockActivity.REASON_VPN_WORD, "$word\u0000$label", back = true)
    }

    private fun closeWindow(pkg: String, reason: String, detail: String?, back: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (now - lastGuardAction < GUARD_ACTION_COOLDOWN_MS) return
        lastGuardAction = now
        // BACK first leaves the offending page (e.g. Play search results), then SuperSmart + the block screen.
        if (back) performGlobalAction(GLOBAL_ACTION_BACK)
        mainHandler.postDelayed({
            performGlobalAction(GLOBAL_ACTION_HOME)
            org.ivanivorontsov.launcher.stop.ParentShield.showBlock(reason, detail)
        }, if (back) 120L else 0L)
        StopGuard.store.log(org.ivanivorontsov.launcher.stop.core.HistoryEntry.TAMPER,
            org.ivanivorontsov.launcher.stop.GuardBlockActivity.logText(reason, detail, pkg))
    }

    private fun collectText(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        var visited = 0
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_NODE_DEPTH || visited >= GUARD_MAX_NODES || sb.length >= GUARD_MAX_CHARS) return
            visited++
            node.text?.let { sb.append(' ').append(it) }
            node.contentDescription?.let { sb.append(' ').append(it) }
            for (i in 0 until node.childCount) {
                visit(node.getChild(i), depth + 1)
                if (visited >= GUARD_MAX_NODES || sb.length >= GUARD_MAX_CHARS) break
            }
        }
        visit(root, 0)
        return sb.toString()
    }

    private fun returnToSuperSmart(blockedPackage: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastHome < INTERCEPT_COOLDOWN_MS) return
        lastHome = now

        val defaultHome = currentDefaultHomePackage()
        val returned = if (defaultHome == packageName) {
            performGlobalAction(GLOBAL_ACTION_HOME)
        } else {
            runCatching {
                startActivity(
                    Intent(this, MainActivity::class.java).apply {
                        action = Intent.ACTION_MAIN
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                )
                true
            }.getOrDefault(false)
        }
        if (!returned) performGlobalAction(GLOBAL_ACTION_HOME)
        StopGuard.onIntercepted(blockedPackage)
    }

    private fun currentDefaultHomePackage(): String? {
        // Resolve the system HOME intent. This works on API 26+ and avoids depending on
        // RoleManager APIs that are not exposed consistently by all Android SDK stubs.
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return runCatching {
            packageManager.resolveActivity(
                intent,
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
            )?.activityInfo?.packageName
        }.getOrNull()
    }

    private fun kickToHome(detail: String) {
        performGlobalAction(GLOBAL_ACTION_HOME)
        StopGuard.store.log(org.ivanivorontsov.launcher.stop.core.HistoryEntry.TAMPER, detail)
    }

    private data class PageSignals(
        var deviceAdmin: Boolean = false,
        var sensitive: Boolean = false,
        var homePicker: Boolean = false
    )

    private fun inspectPage(
        root: AccessibilityNodeInfo?,
        packageName: String,
        className: CharSequence?
    ): PageSignals {
        val label = runCatching { getString(applicationInfo.labelRes) }.getOrDefault("СуперСмарт")
        val signals = PageSignals()
        val pageText = StringBuilder()
        var visited = 0

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_NODE_DEPTH || visited >= MAX_PAGE_NODES ||
                (signals.deviceAdmin && signals.sensitive && signals.homePicker)
            ) return

            visited++
            val text = ((node.text?.toString() ?: "") + " " +
                (node.contentDescription?.toString() ?: "")).trim()

            if (text.isNotEmpty()) {
                if (pageText.length < MAX_PAGE_TEXT_CHARS) {
                    pageText.append(' ').append(text.take(MAX_PAGE_TEXT_CHARS - pageText.length))
                }
                if (!signals.deviceAdmin) {
                    signals.deviceAdmin = DEVICE_ADMIN_TITLES.any { text.contains(it, ignoreCase = true) }
                }
                if (!signals.sensitive) {
                    signals.sensitive = text.contains(label, ignoreCase = true) ||
                        text.contains("Стоп-экран", ignoreCase = true) ||
                        DEV_TITLES.any { text.equals(it, ignoreCase = true) }
                }
            }

            for (i in 0 until node.childCount) {
                visit(node.getChild(i), depth + 1)
                if (visited >= MAX_PAGE_NODES) break
            }
        }

        if (root != null) visit(root, 0)
        signals.homePicker = HomePickerPolicy.isHomePickerPage(packageName, className, pageText.toString())
        return signals
    }

    override fun onInterrupt() {}

    companion object {
        @Volatile private var instance: LockService? = null
        val isEnabled: Boolean get() = instance != null
        /** Permission/admin setup grace window; launcher selection remains blocked during Stop Screen. */
        @Volatile var grantUntil = 0L

        private const val INTERCEPT_COOLDOWN_MS = 250L
        private const val NORMAL_NOTIFICATION_TIMEOUT_MS = 250L
        private const val MAX_PAGE_NODES = 280
        private const val MAX_NODE_DEPTH = 20
        private const val MAX_PAGE_TEXT_CHARS = 8_000

        private const val GUARD_SCAN_INTERVAL_MS = 300L
        private const val GUARD_ACTION_COOLDOWN_MS = 1_200L
        private const val GUARD_MAX_NODES = 400
        private const val GUARD_MAX_CHARS = 12_000

        /** Starts an activity from the accessibility service (allowed from the background). */
        fun startFromService(intent: Intent): Boolean {
            val s = instance ?: return false
            return runCatching { s.startActivity(intent); true }.getOrDefault(false)
        }

        fun lock(): Boolean =
            Build.VERSION.SDK_INT >= 28 && instance?.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) == true

        fun notifications(): Boolean = instance?.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS) == true
        @Volatile var launcherInForeground: Boolean = false
        fun onLauncherForegroundChanged(inForeground: Boolean) {
            if (launcherInForeground == inForeground) return
            launcherInForeground = inForeground
            instance?.refreshEventSubscription()
        }
        fun refreshEventSubscription() { instance?.refreshEventSubscription() }

        val HOME_PICKER_PKGS = setOf(
            "com.android.settings",
            "com.android.intentresolver",
            "com.google.android.intentresolver",
            "com.coloros.settings",
            "com.oplus.settings"
        )

        val GUARDED_PKGS = setOf(
            "com.android.settings", "com.android.intentresolver", "com.google.android.intentresolver",
            "com.coloros.settings", "com.oplus.settings",
            "com.google.android.packageinstaller", "com.android.packageinstaller",
            "com.samsung.android.packageinstaller", "com.miui.securitycenter", "com.miui.packageinstaller",
            "com.huawei.systemmanager", "com.coloros.safecenter", "com.oplus.safecenter",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.samsung.accessibility", "com.google.android.accessibility.suite",
            "com.oplus.securitypermission", "com.coloros.securitypermission"
        )

        val DEV_TITLES = listOf(
            "Для разработчиков", "Параметры разработчика", "Developer options", "Режим разработчика"
        )
        val DEVICE_ADMIN_TITLES = listOf(
            "Администраторы устройства", "Администратор устройства", "Администрирование устройства",
            "Приложения-администраторы", "Управление администраторами",
            "Device admin apps", "Device administrators", "Device admin", "Manage device admins"
        )
    }
}

/** Strict-mode device-admin kick. */
internal fun isSettingsDeviceAdminPage(packageName: String, className: CharSequence?, pageText: String): Boolean {
    if (packageName != "com.android.settings") return false
    if (className?.toString()?.contains("DeviceAdmin", ignoreCase = true) == true) return true
    if (pageText.isEmpty()) return false
    return LockService.DEVICE_ADMIN_TITLES.any { pageText.contains(it, ignoreCase = true) }
}

internal object HomePickerPolicy {
    private val markers = listOf(
        "домашнее приложение",
        "приложение главного экрана",
        "приложение для главного экрана",
        "приложение «домой»",
        "выбор домашнего приложения",
        "приложения по умолчанию",
        "default home app",
        "home app",
        "home application",
        "default apps",
        "choose home app",
        "select home app",
        "use as home",
        "system launcher",
        "системный лаунчер"
    )

    private val classMarkers = listOf("homeapp", "defaulthome", "homepicker", "homesettings", "defaultapps")

    fun isCandidatePackage(packageName: String): Boolean =
        packageName in LockService.HOME_PICKER_PKGS

    fun isHomePickerPage(packageName: String, className: CharSequence?, pageText: String): Boolean {
        if (!isCandidatePackage(packageName)) return false
        val klass = className?.toString()?.lowercase().orEmpty()
        if (classMarkers.any { klass.contains(it) }) return true
        val text = pageText.lowercase()
        return markers.any { text.contains(it) }
    }
}

/** The least expensive accessibility event stream that still supports the enabled features. */
internal object LockServicePolicy {
    fun eventTypes(
        stopEnabled: Boolean,
        trackForeground: Boolean,
        guardScan: Boolean = false,
        launcherInForeground: Boolean = false,
    ): Int {
        if (!stopEnabled && !trackForeground) return 0
        // While our own launcher is in the foreground, skip global content/text events so Compose's
        // accessibility delegate does not rebuild semantics on every 144 Hz swipe frame (Issue 288352484).
        // TYPE_WINDOW_STATE_CHANGED stays active at 0 ms delay, so opening any external app immediately
        // re-enables content/text scanning for VPN/DNS protection.
        if (stopEnabled && guardScan && !launcherInForeground) return AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        return AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
    }

    fun packageNames(stopEnabled: Boolean, trackForeground: Boolean): Array<String>? =
        if (trackForeground || stopEnabled) null else emptyArray()

    fun notificationTimeoutMs(stopEnabled: Boolean, trackForeground: Boolean): Long =
        if (stopEnabled) 0L else NORMAL_NOTIFICATION_TIMEOUT_MS

    private const val NORMAL_NOTIFICATION_TIMEOUT_MS = 250L
}
