package org.ivanivorontsov.launcher.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.ivanivorontsov.launcher.stop.StopGuard

/**
 * Optional accessibility service of Уют:
 *  • double-tap to lock and opening the notification shade;
 *  • «Стоп-экран» (1.2): when a forbidden app comes to the front by any route (notification, recents, another app,
 *    a shortcut), it is sent HOME — and home is Уют itself, so there is no pause pop-up and no other launcher;
 *  • strict mode: closes the system settings pages that could switch the protection off (Уют's app info,
 *    accessibility, default-home picker, developer options) — the same check ScreenLimit uses.
 * It reads only the package name of the front window, plus page text of the system Settings in strict mode.
 */
class LockService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastHome = 0L
    private val ime by lazy { runCatching { getSystemService(android.view.inputmethod.InputMethodManager::class.java).inputMethodList.map { it.packageName }.toSet() }.getOrDefault(emptySet()) }

    override fun onServiceConnected() {
        instance = this
        refreshEventSubscription()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    /**
     * Android keeps an enabled AccessibilityService alive even when its feature is switched off.
     * Change the event subscription itself, not just the callback's early-return condition:
     * while Stop Screen is off, we need no global window/content event stream unless the optional
     * per-app digit counter is enabled.
     */
    private fun refreshEventSubscription() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { refreshEventSubscription() }
            return
        }
        val stopEnabled = runCatching { StopGuard.view.value.enabled }.getOrDefault(false)
        val strict = stopEnabled && runCatching { StopGuard.store.settings.strictMode }.getOrDefault(false)
        val config = runCatching { org.ivanivorontsov.launcher.LauncherApp.instance.store.config.value }.getOrNull()
        val trackForeground = config?.digitOverlay == true &&
            config.digitMode == org.ivanivorontsov.launcher.core.DigitMode.APP
        val events = LockServicePolicy.eventTypes(stopEnabled, strict, trackForeground)
        val packages = LockServicePolicy.packageNames(stopEnabled, trackForeground)
        val info = runCatching { serviceInfo }.getOrNull() ?: return
        val samePackages = if (events == 0) {
            info.packageNames.isNullOrEmpty()
        } else {
            info.packageNames?.toSet() == packages?.toSet()
        }
        // Window-change notifications are enough for foreground interception and strict-page checks.
        // 250 ms coalescing avoids an IPC callback for every transient focus event.
        val timeout = NORMAL_NOTIFICATION_TIMEOUT_MS
        if (info.eventTypes == events && samePackages && info.notificationTimeout == timeout) return

        info.eventTypes = events
        info.packageNames = packages
        info.notificationTimeout = timeout
        runCatching { setServiceInfo(info) }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        e ?: return
        // Never subscribe to, or process, the high-volume global content-change stream.
        // A window-state event is sufficient to detect foreground apps and protected Settings pages.
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return

        val state = StopGuard.view.value
        val config = runCatching { org.ivanivorontsov.launcher.LauncherApp.instance.store.config.value }.getOrNull()
        val trackForeground = config?.digitOverlay == true &&
            config.digitMode == org.ivanivorontsov.launcher.core.DigitMode.APP
        if (!state.enabled && !trackForeground) return

        val pkg = e.packageName?.toString() ?: return

        if (pkg != "com.android.systemui" && pkg !in ime) {
            if (state.enabled) StopGuard.lastForeground = pkg
            if (trackForeground) ForegroundClock.note(pkg)
        }

        if (!state.enabled) return

        // Fast path: forbidden apps are handled without touching the accessibility node tree.
        if (StopGuard.isForbidden(pkg)) {
            val now = SystemClock.uptimeMillis()
            if (now - lastHome > 400) {
                lastHome = now
                performGlobalAction(GLOBAL_ACTION_HOME)
                StopGuard.onIntercepted(pkg)
            }
            return
        }

        if (!StopGuard.store.settings.strictMode || pkg !in GUARDED_PKGS) return

        val now = SystemClock.uptimeMillis()

        // Permission/device-admin flows are explicitly opened by the user. Do no node-tree work
        // while this grace window is active; this also allows the Device Admin confirmation page.
        if (now <= grantUntil) return

        // A class-name hit needs no view-tree traversal.
        if (isSettingsDeviceAdminPage(pkg, e.className, "")) {
            kickToHome("Попытка открыть управление администратором устройства")
            return
        }

        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return
        val signals = inspectPage(root)

        if (pkg == "com.android.settings" && signals.deviceAdmin) {
            kickToHome("Попытка открыть управление администратором устройства")
            return
        }

        if (signals.sensitive) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            StopGuard.store.log(
                org.ivanivorontsov.launcher.stop.core.HistoryEntry.TAMPER,
                "Попытка открыть защищённую страницу настроек"
            )
        }
    }

    private fun kickToHome(detail: String) {
        performGlobalAction(GLOBAL_ACTION_HOME)
        StopGuard.store.log(org.ivanivorontsov.launcher.stop.core.HistoryEntry.TAMPER, detail)
    }

    private data class PageSignals(
        var deviceAdmin: Boolean = false,
        var sensitive: Boolean = false
    )

    /** One bounded pass over the page, instead of walking the same tree twice per event. */
    private fun inspectPage(root: AccessibilityNodeInfo): PageSignals {
        val label = runCatching { getString(applicationInfo.labelRes) }.getOrDefault("СуперСмарт")
        val signals = PageSignals()
        var visited = 0

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > MAX_NODE_DEPTH || visited >= MAX_PAGE_NODES ||
                (signals.deviceAdmin && signals.sensitive)
            ) return

            visited++
            val text = ((node.text?.toString() ?: "") + " " +
                (node.contentDescription?.toString() ?: "")).trim()

            if (text.isNotEmpty()) {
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
                if ((signals.deviceAdmin && signals.sensitive) || visited >= MAX_PAGE_NODES) break
            }
        }

        visit(root, 0)
        return signals
    }

    override fun onInterrupt() {}

    companion object {
        @Volatile private var instance: LockService? = null
        val isEnabled: Boolean get() = instance != null
        /** Until then (uptime) strict mode leaves the settings pages open: the user is granting a permission. */
        @Volatile var grantUntil = 0L
        private const val NORMAL_NOTIFICATION_TIMEOUT_MS = 250L
        private const val MAX_PAGE_NODES = 180
        private const val MAX_NODE_DEPTH = 18
        fun lock(): Boolean = Build.VERSION.SDK_INT >= 28 && instance?.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) == true
        fun notifications(): Boolean = instance?.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS) == true
        /** Rebuilds the OS event subscription after Stop Screen or the optional app timer changes. */
        fun refreshEventSubscription() { instance?.refreshEventSubscription() }

        val GUARDED_PKGS = setOf(
            "com.android.settings", "com.google.android.packageinstaller", "com.android.packageinstaller",
            "com.samsung.android.packageinstaller", "com.miui.securitycenter", "com.miui.packageinstaller",
            "com.huawei.systemmanager", "com.coloros.safecenter", "com.oplus.safecenter", "com.android.permissioncontroller",
            "com.google.android.permissioncontroller", "com.samsung.accessibility", "com.google.android.accessibility.suite",
            "com.oplus.securitypermission", "com.coloros.securitypermission",
        )
        val DEV_TITLES = listOf("Для разработчиков", "Параметры разработчика", "Developer options", "Режим разработчика")
        val DEVICE_ADMIN_TITLES = listOf(
            "Администраторы устройства", "Администратор устройства", "Администрирование устройства",
            "Приложения-администраторы", "Управление администраторами",
            "Device admin apps", "Device administrators", "Device admin", "Manage device admins",
        )
    }
}

/**
 * Strict-mode device-admin kick. Only `com.android.settings`, and only when the window class
 * contains `DeviceAdmin` or the page text is an admin-management title. Any other package is ignored.
 */
internal fun isSettingsDeviceAdminPage(packageName: String, className: CharSequence?, pageText: String): Boolean {
    if (packageName != "com.android.settings") return false
    if (className?.toString()?.contains("DeviceAdmin", ignoreCase = true) == true) return true
    if (pageText.isEmpty()) return false
    return LockService.DEVICE_ADMIN_TITLES.any { pageText.contains(it, ignoreCase = true) }
}

/** The least expensive accessibility event stream that still supports the enabled features. */
internal object LockServicePolicy {
    @Suppress("UNUSED_PARAMETER")
    fun eventTypes(stopEnabled: Boolean, strictMode: Boolean, trackForeground: Boolean): Int {
        // Strict protection inspects the active page on each window transition.
        // TYPE_WINDOW_CONTENT_CHANGED is intentionally never requested: it creates a global,
        // high-frequency event stream unrelated to the user's page-swipe animation.
        if (!stopEnabled && !trackForeground) return 0
        return AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
    }

    fun packageNames(stopEnabled: Boolean, trackForeground: Boolean): Array<String>? {
        // Stop Screen must observe foreground changes for every app (pause whitelist and call detection).
        // Filtering to blocked packages would leave lastForeground stale while another app is open.
        // The per-app digit counter likewise needs every foreground package.
        return if (trackForeground || stopEnabled) null else emptyArray()
    }
}
