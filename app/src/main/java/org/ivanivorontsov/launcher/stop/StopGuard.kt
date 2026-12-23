package org.ivanivorontsov.launcher.stop

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings as SysSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.ivanivorontsov.launcher.LauncherApp
import org.ivanivorontsov.launcher.stop.core.Engine
import org.ivanivorontsov.launcher.stop.core.EngineEvent
import org.ivanivorontsov.launcher.stop.core.ExitChoice
import org.ivanivorontsov.launcher.stop.core.HistoryEntry
import org.ivanivorontsov.launcher.stop.core.Settings
import org.ivanivorontsov.launcher.stop.core.TickInput
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** What the launcher needs to know about «Стоп-экран» right now. */
data class StopView(
    val enabled: Boolean = false,
    /** Limit used up or inside the schedule window: only the allowed apps stay. */
    val paused: Boolean = false,
    val reason: String = "",
    val usedMs: Long = 0,
    val remainingMs: Long? = null,
    val pauseUntil: Long = 0,
    /** Packages removed from home, drawer, search, folders, dock — and intercepted if opened another way. */
    val hidden: Set<String> = emptySet(),
)

/**
 * «Стоп-экран» as a mode of the launcher (1.2). The ScreenLimit engine (limit, schedule, trusted clock,
 * exits) is reused unchanged; instead of a separate pause screen the launcher itself keeps working in any theme
 * and simply drops the forbidden apps. Because Уют IS the home screen, going home never shows a pop-up or
 * another launcher: the accessibility part only sends forbidden apps home (= to Уют).
 */
object StopGuard {
    private val h = Handler(Looper.getMainLooper())
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var store: StopStore; private set
    private lateinit var ctx: Context
    private val _view = MutableStateFlow(StopView())
    val view: StateFlow<StopView> = _view
    private val _hiddenPackages = MutableStateFlow<Set<String>>(emptySet())
    /** Only emits when the set of hidden packages actually changes, avoiding 10 s home recompositions. */
    val hiddenPackages: StateFlow<Set<String>> = _hiddenPackages
    @Volatile private var cachedProtected: Set<String>? = null
    private val _intercepted = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Label of an app that was just sent back home. */
    val intercepted: SharedFlow<String> = _intercepted
    @Volatile var lastForeground: String? = null
    const val TICK_MS = 10_000L
    private const val USAGE_REFRESH_MS = 15_000L
    private val usageRefreshRunning = AtomicBoolean(false)
    private val lastUsageRefresh = AtomicLong(0L)
    @Volatile private var cachedUsageMs: Long? = null
    @Volatile private var cachedUsagePeriodStart: Long = 0L

    fun init(context: Context) {
        ctx = context.applicationContext
        store = StopStore(ctx)
        val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT); addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED) }
        androidx.core.content.ContextCompat.registerReceiver(ctx, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val action = i.action
                val forceRefresh = action == Intent.ACTION_SCREEN_ON ||
                    action == Intent.ACTION_SCREEN_OFF || action == Intent.ACTION_USER_PRESENT
                tick(forceUsageRefresh = forceRefresh)
                if (action != Intent.ACTION_SCREEN_OFF) schedule()
            }
        }, f, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        io.launch { LauncherApp.instance.apps.apps.collect { refreshProtectedPackages(); publish(); ParentShield.refreshVpnApps() } }
        ParentShield.init(ctx)
        tick(forceUsageRefresh = true); schedule()
    }

    private val loop = Runnable { tick(); schedule() }
    private fun schedule() {
        h.removeCallbacks(loop)
        // Screen-time statistics are independent of the protection switch. The read-only
        // statistics page remains useful when Stop Screen itself is disabled.
        if (ctx.getSystemService(PowerManager::class.java).isInteractive) {
            h.postDelayed(loop, TICK_MS)
        }
    }

    /**
     * Query Android's aggregate screen/keyguard events off the main thread. This survives a
     * suspended or killed launcher process and avoids counting the screen-off interval as usage.
     */
    private fun maybeRefreshUsage(force: Boolean) {
        if (!ScreenUsageTracker.hasAccess(ctx)) {
            cachedUsageMs = null
            cachedUsagePeriodStart = 0L
            return
        }

        val nowElapsed = SystemClock.elapsedRealtime()
        if (!force && nowElapsed - lastUsageRefresh.get() < USAGE_REFRESH_MS) return
        if (!usageRefreshRunning.compareAndSet(false, true)) return

        val periodStart = store.state.periodStart
        if (periodStart <= 0L) {
            usageRefreshRunning.set(false)
            return
        }
        val endWall = System.currentTimeMillis()
        val fallbackInteractive = ctx.getSystemService(PowerManager::class.java).isInteractive
        val fallbackLocked = ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        lastUsageRefresh.set(nowElapsed)

        io.launch {
            val value = ScreenUsageTracker.readUnlockedScreenMs(
                context = ctx,
                begin = periodStart,
                end = endWall,
                fallbackInteractive = fallbackInteractive,
                fallbackKeyguardLocked = fallbackLocked
            )
            if (value != null && store.state.periodStart == periodStart) {
                cachedUsageMs = value
                cachedUsagePeriodStart = periodStart
            } else if (store.state.periodStart == periodStart) {
                // Never keep an old absolute total after Android failed to supply a fresh
                // event stream: that would freeze the counter at an outdated value.
                cachedUsageMs = null
                cachedUsagePeriodStart = 0L
            }
            usageRefreshRunning.set(false)
            // Publish the exact system total immediately when the async query completes.
            if (value != null) h.post { tick() }
        }
    }

    @Synchronized
    fun tick(forceUsageRefresh: Boolean = false) {
        if (!::store.isInitialized) return
        val enabled = store.enabled
        val s = store.settings
        val pm = ctx.getSystemService(PowerManager::class.java)
        val km = ctx.getSystemService(KeyguardManager::class.java)
        // This is a device screen-time counter, not an app-foreground timer:
        // every unlocked, interactive interval counts, including the dialer/call UI.
        val counting = pm.isInteractive && !km.isKeyguardLocked
        val previousState = store.state
        val zone = ZoneId.systemDefault()
        val nowWall = System.currentTimeMillis()
        val absoluteUsage = cachedUsageMs.takeIf {
            previousState.periodStart > 0L && cachedUsagePeriodStart == previousState.periodStart
        }
        val autoTime = runCatching { SysSettings.Global.getInt(ctx.contentResolver, SysSettings.Global.AUTO_TIME) == 1 }.getOrDefault(true)
        val r = Engine.step(
            s,
            previousState,
            TickInput(
                SystemClock.elapsedRealtime(), nowWall, zone, autoTime, counting,
                absoluteUsageMs = absoluteUsage,
                absoluteUsagePeriodStart = cachedUsagePeriodStart.takeIf { absoluteUsage != null }
            ),
            enforceProtection = enabled
        )
        store.state = r.state
        if (r.state.periodStart != previousState.periodStart) {
            cachedUsageMs = null
            cachedUsagePeriodStart = 0L
            maybeRefreshUsage(force = true)
        } else {
            maybeRefreshUsage(force = forceUsageRefresh)
        }
        for (e in r.events) when (e) {
            is EngineEvent.Locked -> store.log(HistoryEntry.LOCK, if (e.reason == Engine.REASON_SCHEDULE) "Пауза по расписанию" else "Лимит исчерпан (${fmt(r.state.usedMs)})")
            is EngineEvent.Unlocked -> store.log(HistoryEntry.EXIT, "Пауза закончилась")
            is EngineEvent.PeriodReset -> store.log(HistoryEntry.RESET, "Новые сутки — счётчик обнулён")
            is EngineEvent.Warning -> h.post { android.widget.Toast.makeText(ctx, "Стоп-экран: через ${e.minutesLeft} мин — пауза", android.widget.Toast.LENGTH_LONG).show() }
            else -> {}
        }
        publish()
        ParentShield.check(fromTick = true)
    }

    /** Recomputes the hidden set (also when the app list or settings change). */
    fun publish() {
        if (!::store.isInitialized) return
        val enabled = store.enabled
        val s = store.settings
        val st = store.state
        val paused = enabled && st.locked
        val own = ctx.packageName
        val keep = protectedPackages()
        val hidden = if (!enabled) emptySet() else {
            val base = store.blocked + ParentShield.hiddenVpnApps(enabled) - keep
            if (!paused) base else {
                val allowed = s.whitelist + keep
                base + LauncherApp.instance.apps.apps.value.map { it.pkg }.filter { it !in allowed }
            }
        } - own
        val until = if (!paused) 0L else if (st.lockReason == Engine.REASON_SCHEDULE)
            Engine.windowEnd(System.currentTimeMillis(), ZoneId.systemDefault(), s.scheduleStartMin, s.scheduleEndMin) else st.periodEnd
        val wasEnabled = _view.value.enabled
        _view.value = StopView(enabled, paused, st.lockReason, st.usedMs,
            if (enabled && s.limitEnabled) Engine.remainingMs(s, st, org.ivanivorontsov.launcher.stop.core.EngineConfig()).coerceAtLeast(0) else null,
            until, hidden)
        if (_hiddenPackages.value != hidden) _hiddenPackages.value = hidden
        // The system accessibility service remains enabled for other gestures, but it should not
        // receive global window events while Stop Screen is off.
        org.ivanivorontsov.launcher.service.LockService.refreshEventSubscription()
        if (wasEnabled != enabled) h.post { ParentShield.onStopToggled() }
        schedule()
    }

    private fun refreshProtectedPackages() {
        val out = HashSet<String>()
        out += ctx.packageName
        runCatching { ctx.getSystemService(android.telecom.TelecomManager::class.java)?.defaultDialerPackage }.getOrNull()?.let { out += it }
        runCatching { android.provider.Telephony.Sms.getDefaultSmsPackage(ctx) }.getOrNull()?.let { out += it }
        cachedProtected = out
    }

    /** Never hidden: Уют itself, the phone (calls, 112) and SMS apps. Cached off-main-thread to avoid Binder IPC on ticks. */
    fun protectedPackages(): Set<String> = cachedProtected ?: setOf(ctx.packageName).also {
        io.launch { refreshProtectedPackages() }
    }

    fun isForbidden(pkg: String?): Boolean = pkg != null && pkg in _view.value.hidden

    fun onIntercepted(pkg: String) {
        val label = LauncherApp.instance.apps.apps.value.firstOrNull { it.pkg == pkg }?.label ?: pkg
        _intercepted.tryEmit(label)
    }

    // ---------------- changes from the settings screen ----------------
    fun update(f: StopStore.() -> Unit) { store.f(); tick() }

    fun grantExit(choice: ExitChoice) {
        synchronized(this) {
            val st = store.state
            val now = maxOf(System.currentTimeMillis(), st.lastTrusted)
            store.state = Engine.grantExit(store.settings, st, choice, now, ZoneId.systemDefault())
            store.log(HistoryEntry.EXIT, "Выход из паузы: " + when (choice) { ExitChoice.RestOfDay -> "до конца суток"; is ExitChoice.Extra -> "+${choice.ms / 60_000} мин" })
        }
        tick()
    }

    /** Settings change that makes protection weaker (needs the password, like in ScreenLimit). */
    fun isLoosening(old: Settings, new: Settings) = org.ivanivorontsov.launcher.stop.core.SettingsPolicy.isLoosening(old, new)

    fun fmt(ms: Long): String {
        val m = (ms / 60_000).coerceAtLeast(0); val hh = m / 60; val mm = m % 60
        return when { hh > 0 && mm > 0 -> "$hh ч $mm мин"; hh > 0 -> "$hh ч"; else -> "$mm мин" }
    }
}
