package org.ivanivorontsov.launcher.ui

import android.app.ActivityOptions
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.graphics.Color as AColor
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.ivanivorontsov.launcher.JankMonitor
import org.ivanivorontsov.launcher.LauncherApp
import org.ivanivorontsov.launcher.core.GestureAction
import org.ivanivorontsov.launcher.core.HomeLayout
import org.ivanivorontsov.launcher.core.Motion
import org.ivanivorontsov.launcher.core.TileItem
import org.ivanivorontsov.launcher.core.TileKind
import org.ivanivorontsov.launcher.core.TileSize
import org.ivanivorontsov.launcher.core.WidgetItem
import org.ivanivorontsov.launcher.core.addWidget
import org.ivanivorontsov.launcher.core.packPages
import org.ivanivorontsov.launcher.core.withClockWidget
import org.ivanivorontsov.launcher.data.AppInfo
import org.ivanivorontsov.launcher.data.Device
import org.ivanivorontsov.launcher.service.LockService

class MainActivity : ComponentActivity(), LauncherActions, WidgetBinder {
    private val app get() = LauncherApp.instance
    private lateinit var ui: UiState
    private var wasResumed = false
    private var displayRefresh: DisplayManager.DisplayListener? = null
    /** System close animation owns the first frames; our in-window flight starts after it. */
    private var returnArmed = false
    /** 1.3: a HOME intent arrived since onStop → the user pressed/swiped Home; otherwise it was Back. */
    private var homeIntentSinceStop = false
    /** 1.3.1: app key whose icon rect we gave to the system through GestureNavContract (null = not asked). */
    private var contractKey: String? = null
    private fun fromBackGuess() = !homeIntentSinceStop
    private val contractFinish = android.os.Messenger(android.os.Handler(android.os.Looper.getMainLooper()) { m ->
        // The system says its fly-into-icon animation is over: reveal the real icon.
        if (m.what == 0) revealContractIcon()
        true
    })

    private fun revealContractIcon() {
        if (ui.returnStyle != org.ivanivorontsov.launcher.core.ReturnStyle.CONTRACT || ui.returning == null) return
        returnArmed = true
        ui.scope.launch {
            ui.returnProgress.animateTo(1f, tween((app.store.config.value.returnDurationMs / 2).coerceIn(70, 300), easing = androidx.compose.animation.core.LinearOutSlowInEasing))
            ui.returning = null
            contractKey = null
        }
    }
    private var resumeUptime = 0L
    /** 1.3.9: uptime when the current return overlay began (0 = none) — for the hard timeout. */
    private var returnStartedAt = 0L

    /**
     * 1.3.9: removes the return overlay immediately and shows the grid at full size. Called by the hard
     * timeout ([ReturnGuard]) and on any interruption, so a half-transparent card can never stay on screen.
     */
    private fun forceEndReturn(reason: String) {
        returnStartedAt = 0L
        if (ui.returning == null) return
        JankMonitor.mark("return", "force-end " + reason)
        ui.returning = null
        contractKey = null
        returnArmed = true
        ui.scope.launch { ui.returnProgress.snapTo(1f); ui.homeZoom.snapTo(1f); ui.returnTail.snapTo(0f) }
    }

    /**
     * 1.3.5: unlock animation. Before, the home "enter" animation was one-shot per activity
     * (ui.hasAnimatedIn), so it only replayed when Android had killed/recreated the launcher —
     * i.e. after the phone had stayed locked for a long time. Now every screen-off arms it and
     * every unlock (ACTION_USER_PRESENT, or resume with the keyguard gone) plays it again.
     */
    private var unlockArmed = false
    private var stoppedByScreenOff = false
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> armUnlock()
                Intent.ACTION_USER_PRESENT -> playUnlock()
            }
        }
    }
    private fun homeOnTop() = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) || stoppedByScreenOff
    private fun armUnlock() {
        if (!homeOnTop() || ui.launchedApp || ui.returning != null) return
        unlockArmed = true
        // Screen is off: hiding the grid now is invisible and avoids a full-grid first frame.
        if (Device.animationsEnabled()) ui.scope.launch { ui.enter.snapTo(0f) }
    }
    private fun keyguardLocked(): Boolean =
        (getSystemService(KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked
    private fun playUnlock() {
        if (!unlockArmed) return
        if (keyguardLocked()) return
        unlockArmed = false
        ui.hasAnimatedIn = true
        val style = app.store.config.value.unlockAnim
        if (!ui.animations || !Device.animationsEnabled() || style == org.ivanivorontsov.launcher.core.UnlockAnim.NONE) {
            ui.unlockStyle = null
            ui.scope.launch { ui.enter.snapTo(1f) }
            return
        }
        prepareUnlockDelays(style)
        ui.unlockStyle = style
        ui.scope.launch {
            ui.enter.snapTo(0f)
            when (style) {
                org.ivanivorontsov.launcher.core.UnlockAnim.SPRING ->
                    ui.enter.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = if (org.ivanivorontsov.launcher.core.MotionPace.fast) 800f else 380f, visibilityThreshold = 0.001f))
                org.ivanivorontsov.launcher.core.UnlockAnim.WAVE, org.ivanivorontsov.launcher.core.UnlockAnim.STAGGER ->
                    ui.enter.animateTo(1f, tween(org.ivanivorontsov.launcher.core.MotionPace.unlockWaveMs(), easing = androidx.compose.animation.core.LinearEasing))
                else -> ui.enter.animateTo(1f, tween(org.ivanivorontsov.launcher.core.MotionPace.unlockMs(), easing = MotionSpecs.fastOut))
            }
            ui.unlockStyle = null
        }
    }

    /** Snapshot icon positions once (not per frame): delay = distance from centre (wave) or reading order (stagger). */
    private fun prepareUnlockDelays(style: org.ivanivorontsov.launcher.core.UnlockAnim) {
        ui.unlockDelay.clear()
        val v = window.decorView
        val cx = v.width / 2f; val cy = v.height / 2f
        val pts = ui.iconBounds.mapNotNull { (k, ref) -> ref.bounds()?.let { k to it.center } }
        if (pts.isEmpty()) return
        if (style == org.ivanivorontsov.launcher.core.UnlockAnim.WAVE || style == org.ivanivorontsov.launcher.core.UnlockAnim.CENTER) {
            val maxD = pts.maxOf { kotlin.math.hypot(it.second.x - cx, it.second.y - cy) }.coerceAtLeast(1f)
            for ((k, c) in pts) ui.unlockDelay[k] = kotlin.math.hypot(c.x - cx, c.y - cy) / maxD
        } else {
            val sorted = pts.sortedWith(compareBy({ (it.second.y / 40f).toInt() }, { it.second.x }))
            val n = (sorted.size - 1).coerceAtLeast(1)
            sorted.forEachIndexed { i, (k, _) -> ui.unlockDelay[k] = i.toFloat() / n }
        }
    }
    private var pendingWidgetId = -1
    private var pendingWidgetInfo: AppWidgetProviderInfo? = null
    /** 1.3.9: where the widget being bound goes: home app page (0-based) or -1 = «Сегодня». */
    private var pendingWidgetPage = -1

    private val photoPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ui.permissionsVersion++ }
    private val calendarPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ui.permissionsVersion++ }
    private val bindWidget = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) configureOrAdd() else dropPendingWidget()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        org.ivanivorontsov.launcher.data.OrientationLock.apply(this)
        enableEdgeToEdge(SystemBarStyle.auto(AColor.TRANSPARENT, AColor.TRANSPARENT), SystemBarStyle.auto(AColor.TRANSPARENT, AColor.TRANSPARENT))
        super.onCreate(savedInstanceState)
        savedInstanceState?.let { b ->
            pendingWidgetId = b.getInt("pendingWidgetId", -1)
            pendingWidgetPage = b.getInt("pendingWidgetPage", -1)
            @Suppress("DEPRECATION") pendingWidgetInfo = b.getParcelable("pendingWidgetInfo")
        }
        if (savedInstanceState == null) window.decorView.postDelayed({ cleanupOrphanWidgets() }, 3000)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        // Animations need a MonotonicFrameClock: AndroidUiDispatcher.Main carries the Choreographer-backed one.
        ui = UiState(kotlinx.coroutines.CoroutineScope(lifecycleScope.coroutineContext + androidx.compose.ui.platform.AndroidUiDispatcher.Main))
        ui.actions = this
        android.util.Log.i("SuperSmartTiming", "onCreate t=" + android.os.SystemClock.uptimeMillis() + " saved=" + (savedInstanceState != null))
        ui.animations = Device.animationsEnabled()
        setContent {
            CompositionLocalProvider(LocalActions provides this) { LauncherRoot(ui) }
        }
        AnimGuardHost.attach(this, app.store)
        handleGestureContract(intent)
        androidx.core.content.ContextCompat.registerReceiver(this, screenReceiver, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT)
        }, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        lifecycleScope.launch {
            app.apps.autoAdded.collect { keys ->
                if (keys.isEmpty()) return@collect
                val names = keys.mapNotNull { k -> app.apps.find(k)?.label }
                if (names.isNotEmpty()) Toast.makeText(this@MainActivity, (if (names.size == 1) "«${names[0]}» добавлено" else "Добавлено: " + names.joinToString(", ") { "«$it»" }) + " на главный экран", Toast.LENGTH_SHORT).show()
                app.apps.autoAddedShown()
            }
        }
        lifecycleScope.launch {
            app.store.theme.collect { t ->
                val c = WindowCompat.getInsetsController(window, window.decorView)
                val lightBars = !t.dark
                c.isAppearanceLightStatusBars = lightBars; c.isAppearanceLightNavigationBars = lightBars
                // Hide the system wallpaper window when the theme paints its own (saves composition work).
                if (t.wallpaper == org.ivanivorontsov.launcher.core.WallpaperStyle.SYSTEM && t.customWallpaperPath == null && t.layout != HomeLayout.TILES && !app.store.config.value.diagNoWallpaper) window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
                WallpaperApplier.onTheme(this@MainActivity, t)
            }
        }
        lifecycleScope.launch { app.store.config.collect { app.icons.iconPack = it.iconPack; org.ivanivorontsov.launcher.core.MotionPace.apply(it.uiAnimPace); applyRefreshRate(it.highRefreshRate) } }
        // Cross-window blur behind the drawer when the phone wallpaper is visible (Android 12+, if the device supports it).
        if (Build.VERSION.SDK_INT >= 31) lifecycleScope.launch {
            combine(snapshotFlow { ui.drawer.progress > 0.5f }, app.store.theme) { open, t -> open && t.blur && t.wallpaper == org.ivanivorontsov.launcher.core.WallpaperStyle.SYSTEM && t.customWallpaperPath == null }
                .distinctUntilChanged().collect { on -> setBlurBehind(on) }
        }
        lifecycleScope.launch { app.store.config.collect { JankMonitor.setEnabled(this@MainActivity, it.frameMeter) } }
    }

    private fun setBlurBehind(on: Boolean) {
        if (Build.VERSION.SDK_INT < 31) return
        if (on && app.store.config.value.diagNoBlur) return
        try {
            if (!windowManager.isCrossWindowBlurEnabled) return
            val lp = window.attributes
            if (on) { lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND; lp.blurBehindRadius = 48 }
            else { lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv(); lp.blurBehindRadius = 0 }
            window.attributes = lp
        } catch (_: Exception) {}
    }

    override fun onStart() {
        super.onStart()
        android.util.Log.i("SuperSmartTiming", "onStart t=" + android.os.SystemClock.uptimeMillis() + " launchedApp=" + ui.launchedApp + " returning=" + (ui.returning != null) + " enter=" + ui.enter.value)
        // 1.3.7: coming back from an app, widget updates would land during the system close animation.
        if (app.store.config.value.diagNoWidgets) {}
        // 1.3.9: startListening makes the system re-send every widget's RemoteViews, which are re-applied
        // (inflated) on the main thread. At the old fixed 450 ms that landed inside the return flight on
        // longer durations; now it waits for the same "after landing" point as live tiles.
        else if (ui.launchedApp) window.decorView.postDelayed({ if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) try { WidgetHostHolder.host(this).startListening() } catch (_: Exception) {} },
            afterLandingMs())
        else try { WidgetHostHolder.host(this).startListening() } catch (_: Exception) {}
        if (displayRefresh == null) {
            displayRefresh = Device.registerDisplayRefresh(this, busy = { inTransition() }) { app.store.config.value.highRefreshRate }
        }
    }

    /**
     * 1.4.3: duration of the launcher's own return flight. «Обычная» (default) is exactly the old value
     * (returnDurationMs clamped to 150..1000). The faster modes apply only to the Home gesture/button path.
     */
    private fun returnMs(): Int {
        val cfg = app.store.config.value
        val d = cfg.returnDurationMs.coerceIn(150, 1000)
        if (!homeIntentSinceStop) return d
        return when (cfg.gestureReturnSpeed) {
            1 -> (d * 0.6f).toInt().coerceIn(90, 600)
            2 -> (d * 0.35f).toInt().coerceIn(60, 350)
            else -> d
        }
    }

    /** 1.3.9: one place for "the return flight has certainly landed" (used by widgets, live tiles, theme refresh). */
    private fun afterLandingMs(): Long {
        val cfg = app.store.config.value
        val style = org.ivanivorontsov.launcher.core.resolveReturn(cfg.homeAnim, cfg.backAnim, fromBack = !homeIntentSinceStop)
        return (org.ivanivorontsov.launcher.core.ReturnGuard.plannedMs(returnMs(), style) + 200L).coerceIn(480L, 1500L)
    }

    /** 1.3.9: true while a return-to-home transition is running — refresh-rate re-requests wait until it ends. */
    private fun inTransition(): Boolean = ui.returning != null || (resumeUptime != 0L && SystemClock.uptimeMillis() - resumeUptime < afterLandingMs())

    // Re-assert the preferred mode on every resume: Android/OEM task transitions can reset it.
    private fun syncWallpaperWindow() {
        val t = app.store.theme.value
        if (t.wallpaper == org.ivanivorontsov.launcher.core.WallpaperStyle.SYSTEM &&
            t.customWallpaperPath == null && t.layout != HomeLayout.TILES &&
            !app.store.config.value.diagNoWallpaper
        ) window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
    }

    private fun applyRefreshRate(high: Boolean) = Device.applyRefreshRate(window, high)

    /** Completed when our window is really on screen (enter transition done or window focused). */
    private var visible: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    override fun onResume() {
        super.onResume()
        LockService.onLauncherForegroundChanged(true)
        resumeUptime = SystemClock.uptimeMillis()
        android.util.Log.i("SuperSmartTiming", "onResume t=" + resumeUptime + " homeIntent=" + homeIntentSinceStop + " launchedApp=" + ui.launchedApp + " returning=" + (ui.returning != null) + " enter=" + ui.enter.value)
        stoppedByScreenOff = false
        // No secure lock screen (or USER_PRESENT missed by the OEM): play on resume / focus.
        if (unlockArmed) window.decorView.post { playUnlock() }
        // 1.3.7: true for every return from an app, also with «Системная» (before, that path cleared
        // `returning` first and then ran the full non-return resume work during the system close → hitch).
        val backFromApp = ui.returning != null || ui.launchedApp
        if (backFromApp) JankMonitor.begin(if (homeIntentSinceStop) "Домой" else "Назад")
        val fromHome = homeIntentSinceStop
        val fxKey = ui.returning?.let { fxTargetFor(it.key, it.folderId) }
        var fxNow = false
        ui.returning?.let { r ->
            val cfg = app.store.config.value
            val style = org.ivanivorontsov.launcher.core.resolveReturn(cfg.homeAnim, cfg.backAnim, fromBack = !homeIntentSinceStop)
            ui.returnStyle = style
            if (contractKey != null && contractKey == r.key && !fromBackGuess()) {
                // 1.3.1: the system already flies the window into our icon — draw nothing on top.
                ui.returnStyle = org.ivanivorontsov.launcher.core.ReturnStyle.CONTRACT
                ui.scope.launch { ui.homeZoom.snapTo(1f) }
            } else if (style == org.ivanivorontsov.launcher.core.ReturnStyle.NONE) {
                // "Системная": nothing of ours on top of the system transition.
                ui.returning = null
                ui.scope.launch { ui.homeZoom.snapTo(1f); ui.returnProgress.snapTo(1f) }
                fxNow = true
            }
            if (ui.returnStyle == org.ivanivorontsov.launcher.core.ReturnStyle.CONTRACT || !ui.returnStyle.card) fxNow = true
        }
        // Home gesture on realme/ColorOS: the system draws its own close; ours plays on the real icon on the first frame.
        // 1.3.9: hard timeout — the overlay is gone no later than planned duration + 400 ms (+ start slack).
        ui.returning?.let { r ->
            returnStartedAt = SystemClock.uptimeMillis()
            val started = returnStartedAt
            val limit = org.ivanivorontsov.launcher.core.ReturnGuard.deadlineMs(returnMs(), ui.returnStyle) + (if (waitForFocus()) FOCUS_WAIT_MS else 0L)
            window.decorView.postDelayed({ if (ui.returning === r && returnStartedAt == started) forceEndReturn("timeout") }, limit)
        }
        if (fxNow && fxKey != null && !app.store.config.value.diagNoAnim) android.view.Choreographer.getInstance().postFrameCallback { playIconFx(fxKey) }
        val comingHome = backFromApp
        // Cached mode id only: ColorOS drops a third-party launcher to 60 Hz for the
        // swipe-home transition unless this window has already asked for the high mode.
        applyRefreshRate(app.store.config.value.highRefreshRate)
        // Settings live in a separate task. Reconcile the persisted theme before the
        // first visible frame so wallpaper and shaped-icon caches cannot stay stale.
        // Skip it on the way back from an app: that path must stay as cheap as Back.
        if (!comingHome && app.store.refreshThemeFromPreferences()) app.icons.clear()
        syncWallpaperWindow()
        wasResumed = true
        // Live tiles pause while we are stopped. This flag is not an animation key:
        // the home grid must stay composed, and `enter` / hasAnimatedIn are not reset here.
        // While the system close animation is running, leave tiles paused.
        if (!comingHome && !app.store.config.value.diagNoLive) ui.resumed = true
        if (!comingHome) org.ivanivorontsov.launcher.data.FlavorSyncClient.pull(this)
        val anim = Device.animationsEnabled()
        if (ui.animations != anim) ui.animations = anim
        restoreTiles()
        if (comingHome) {
            if (window.decorView.hasWindowFocus()) visible?.complete(Unit)
            // onEnterAnimationComplete starts the in-window flight. If ColorOS never
            // sends it, start after the system transition would have finished.
            // 1.3: the old code only retried after 450 ms when the first callback came within the
            // 80 ms guard, which was the visible "home appears, then pauses, then animates" stutter.
            // 1.3.6: shorter fallbacks (was 90 / 260 ms) — that wait was added on top of the user's duration.
            if (waitForFocus()) {
                window.decorView.postDelayed({ beginReturnFlight(force = true) }, FOCUS_WAIT_MS)
            } else {
                window.decorView.postDelayed({ beginReturnFlight() }, 50)
                window.decorView.postDelayed({ beginReturnFlight() }, 180)
            }
        }
        ui.launchedApp = false
        // 1.3.6: live tiles / widgets refresh only after the flight has landed (at 450 ms it fired mid-flight
        // and recomposed the whole grid → the visible hitch).
        if (comingHome) {
            window.decorView.postDelayed({
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@postDelayed
                JankMonitor.mark("deferred", "theme+tiles+overlay")
                if (app.store.refreshThemeFromPreferences()) app.icons.clear()
                if (!app.store.config.value.diagNoLive) { ui.resumed = true; app.live.refreshNow() }
                DigitOverlay.poke(this)
            }, afterLandingMs())
        }
        else {
            window.decorView.post { window.decorView.post { app.live.refreshNow() } }
            DigitOverlay.poke(this)
        }
    }

    override fun onStop() {
        super.onStop()
        stoppedByScreenOff = !ui.launchedApp && !(getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive
        try { WidgetHostHolder.host(this).stopListening() } catch (_: Exception) {}
        resumeUptime = 0L
        Device.unregisterDisplayRefresh(this, displayRefresh)
        displayRefresh = null
        // Remember the return, but leave progress at 1 so the card stays invisible while the
        // system is still animating the closing app. Snapping to 0 here drew a full-screen
        // card on the first revealed frame and stuttered that transition.
        val rec = ui.lastLaunch
        if (ui.launchedApp && rec != null && Device.animationsEnabled() && app.store.config.value.returnAnimation && !app.store.config.value.diagNoAnim &&
            System.currentTimeMillis() - rec.time < 6 * 60 * 60_000L) {
            ui.returning = ReturnAnim(rec.key, app.icons.color(rec.key), rec.bounds, folderId = rec.folderId)
            returnArmed = false
            // 1.3: pre-shrink the grid while invisible. Before, it was drawn at 100 % on the first
            // revealed frame and then jumped to 94 % when the flight started — a one-frame "twitch".
            ui.scope.launch { ui.homeZoom.snapTo(0f) }
            // 1.3.6: pre-warm the icon the card lands on, off the main thread, while the app is closing.
            // Before, a cache miss loaded it during the first frames of the flight (icon popped in late).
            val spec = app.store.theme.value
            val info = app.apps.apps.value.firstOrNull { it.key == rec.key }
            if (info != null) lifecycleScope.launch {
                val px = (spec.iconSizeDp * resources.displayMetrics.density).let { kotlin.math.round(it).toInt() }
                app.icons.load(org.ivanivorontsov.launcher.data.IconCache.Req(info, spec.iconShape, px))
            }
        }
        homeIntentSinceStop = false
        contractKey = null
        visible = kotlinx.coroutines.CompletableDeferred()
    }

    /**
     * Play once the resumed home window is visible. If the OEM misses the focus/transition
     * callback, don't hold the Home gesture for 1.5 seconds: use a short 360 ms guard instead.
     * All progress is frame-clock based, not frame-count based, so 144 Hz gets every available frame.
     */
    private fun waitForFocus(): Boolean {
        // 1.4.29: never hold the flight for the focus callback. On ColorOS the Home-gesture window can get
        // focus late; the grid stayed pre-shrunk and the return card hidden for up to 900 ms, which read as
        // a ~1 s hang before the desktop appeared. The flight now starts on resume (50 / 180 ms fallbacks).
        return false
    }

    private fun beginReturnFlight(force: Boolean = false) {
        if (ui.returning == null || returnArmed || resumeUptime == 0L) return
        if (!window.decorView.isAttachedToWindow) return
        if (!force && homeIntentSinceStop && app.store.config.value.homeAnim != org.ivanivorontsov.launcher.core.HomeAnim.SYSTEM && !window.decorView.hasWindowFocus()) return
        if (SystemClock.uptimeMillis() - resumeUptime < 40) return
        returnArmed = true
        // 1.3.6: ui.resumed is not flipped here any more: it restarted live tiles during the flight.
        playReturn()
    }

    private fun playReturn() {
        if (ui.returnStyle == org.ivanivorontsov.launcher.core.ReturnStyle.CONTRACT) {
            // Older systems never send the finish callback: reveal once our window is visible.
            window.decorView.postDelayed({ revealContractIcon() }, 120)
            return
        }
        val gate = visible
        val key = ui.returning?.key
        val timeout = org.ivanivorontsov.launcher.core.ReturnGuard.flightTimeoutMs(returnMs(), ui.returnStyle)
        ui.scope.launch {
          var finished = false
          try { finished = kotlinx.coroutines.withTimeoutOrNull(timeout) {
            // onStop schedules a reset on the same scope; on fast realme/ColorOS task
            // transitions that reset can race with onResume and leave progress already at 1.
            // Reset here, in the animation coroutine, so every return starts at frame zero.
            ui.returnProgress.snapTo(0f)
            ui.homeZoom.snapTo(0f)
            if (window.decorView.hasWindowFocus()) gate?.complete(Unit)
            // Do not wait for the OEM's focus callback: the overlay is already composed with
            // the launch-time icon bounds fallback. The old focus hand-off left only wallpaper
            // visible while ColorOS delayed the launcher surface.
            // 1.3.6: the setting is a real duration (150..1000 ms). Before it was a 0.6..1.6× speed factor on
            // springs with a 0.001 threshold, so "0.6" was the SLOWEST setting and the springs crawled for
            // another ~200 ms below visible change. Now: fast-out tweens, springs only for "Пружина".
            val ms = returnMs()
            val st = ui.returnStyle
            ui.returnTail.snapTo(0f)
            kotlinx.coroutines.coroutineScope {
                launch {
                    if (st == org.ivanivorontsov.launcher.core.ReturnStyle.SPRING) ui.homeZoom.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = org.ivanivorontsov.launcher.core.springStiffness(ms), visibilityThreshold = 0.002f))
                    else ui.homeZoom.animateTo(1f, tween(ms, easing = MotionSpecs.fastOut))
                }
                when {
                    !st.card -> ui.returnProgress.snapTo(1f)
                    st == org.ivanivorontsov.launcher.core.ReturnStyle.SPRING ->
                        ui.returnProgress.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = org.ivanivorontsov.launcher.core.springStiffness(ms), visibilityThreshold = 0.005f))
                    else -> ui.returnProgress.animateTo(1f, tween(ms, easing = MotionSpecs.fastOut))
                }
            }
            if (st == org.ivanivorontsov.launcher.core.ReturnStyle.RINGS || st == org.ivanivorontsov.launcher.core.ReturnStyle.DROP)
                ui.returnTail.animateTo(1f, tween((ms * 1.2f).toInt().coerceIn(380, 700), easing = androidx.compose.animation.core.LinearOutSlowInEasing))
            ui.returning = null
            // 1.3.7: landed card styles keep playing on the real icon for ~300+ ms, whatever the duration.
            val k = key
            if (k != null) when (st) {
                org.ivanivorontsov.launcher.core.ReturnStyle.SPIN -> playIconFx(fxTargetFor(k, ui.lastLaunch?.folderId), org.ivanivorontsov.launcher.core.IconFx.SPIN)
                org.ivanivorontsov.launcher.core.ReturnStyle.SPRING -> playIconFx(fxTargetFor(k, ui.lastLaunch?.folderId), org.ivanivorontsov.launcher.core.IconFx.SPRING)
                else -> {}
            }
            // 1.3.1: no landing "pop" — the scale bump at the end read as a twitch.
            true } ?: false
          } finally {
            // 1.3.9: timed out or cancelled (activity stopped, another app opened mid-flight): never leave the card.
            if (!finished && key != null && ui.returning?.key == key) forceEndReturn("flight-timeout")
            else if (finished) returnStartedAt = 0L
          }
        }
    }

    /** App key when its icon is visible (grid or open folder), else the folder holding it. */
    private fun fxTargetFor(key: String, folderId: String?): String =
        if (folderId == null || ui.openFolder == folderId || ui.folderIconBounds[key] != null) key else folderId

    /** 1.3.7: after-return effect on the real icon; fixed lengths so it stays visible at the 0.15 s setting. */
    private fun playIconFx(key: String, forced: org.ivanivorontsov.launcher.core.IconFx? = null) {
        val fx = forced ?: app.store.config.value.homeIconFx
        if (fx == org.ivanivorontsov.launcher.core.IconFx.NONE || !Device.animationsEnabled()) return
        JankMonitor.mark("anim", "iconFx " + fx.name)
        ui.scope.launch {
            ui.iconFxStyle = fx
            ui.iconFx.snapTo(0f)
            ui.iconFxKey = key
            when (fx) {
                org.ivanivorontsov.launcher.core.IconFx.SPRING ->
                    ui.iconFx.animateTo(1f, spring(dampingRatio = 0.32f, stiffness = 520f, visibilityThreshold = 0.004f))
                org.ivanivorontsov.launcher.core.IconFx.SPIN ->
                    ui.iconFx.animateTo(1f, tween(460, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                else -> ui.iconFx.animateTo(1f, tween(700, easing = androidx.compose.animation.core.LinearEasing))
            }
            if (ui.iconFxKey == key) ui.iconFxKey = null
        }
    }

    private fun playPop(key: String) {
        ui.popKey = key
        ui.scope.launch {
            ui.homeZoom.snapTo(1f)
            ui.pop.snapTo(0f)
            ui.pop.animateTo(1f, tween(145, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            ui.pop.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 420f, visibilityThreshold = 0.001f))
            ui.popKey = null
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && unlockArmed) playUnlock()
        if (hasFocus) visible?.complete(Unit)
        if (hasFocus && homeIntentSinceStop) beginReturnFlight(force = true)
    }

    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        visible?.complete(Unit)
        beginReturnFlight()
    }

    override fun onDestroy() {
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onPause() {
        LockService.onLauncherForegroundChanged(false)
        super.onPause(); wasResumed = false; ui.resumed = false; ui.menu = null
        // 1.3.9: another app opened while the card was still flying — drop the overlay now.
        if (ui.returning != null && returnArmed) forceEndReturn("pause")
        if (ui.drag.item != null) ui.cancelDrag()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        android.util.Log.i("SuperSmartTiming", "onNewIntent t=" + android.os.SystemClock.uptimeMillis() + " action=" + intent.action + " home=" + intent.hasCategory(Intent.CATEGORY_HOME))
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
            homeIntentSinceStop = true
            // Ask for 144 Hz before the system starts compositing this window.
            applyRefreshRate(app.store.config.value.highRefreshRate)
            // homePresses only closes overlays or scrolls to the main page. It must not
            // restart the one-shot home enter animation (hasAnimatedIn / enter).
            // A swipe-up HOME while we are still marked resumed (resumeWhilePausing) is
            // still a return from an app: do not scroll the pager.
            val returning = ui.returning != null || ui.launchedApp
            if (wasResumed && !returning) ui.homePresses++
            else {
                ui.drawer.close(animated = false); ui.menu = null; ui.tileEdit = null; ui.cancelDrag()
                // An app opened from a folder must come back into that folder, not onto the grid.
                val folder = ui.lastLaunch?.folderId
                if (folder != null) ui.openFolder = folder
            }
            handleGestureContract(intent)
        }
    }

    /**
     * GestureNavContract (Android 11+, no permission): recents asks where the closing app's icon is,
     * then animates the window into that rectangle. Reply immediately with bounds we already have.
     * Waiting for a layout pass, or scrolling the pager to the icon's page, freezes the gesture
     * (Back does not send this contract, which is why Back felt fine).
     */
    private fun handleGestureContract(intent: Intent?) {
        val extras = intent?.getBundleExtra(EXTRA_GESTURE_CONTRACT) ?: return
        intent.removeExtra(EXTRA_GESTURE_CONTRACT)
        if (!app.store.config.value.gestureContract) return
        // 1.3.3: on ColorOS replying to the contract means the system skips its close animation and we
        // draw nothing either. With our own landing on, never reply: our card always plays.
        if (app.store.config.value.ownLanding) return
        @Suppress("DEPRECATION") val cn = extras.getParcelable<android.content.ComponentName>(Intent.EXTRA_COMPONENT_NAME)
        @Suppress("DEPRECATION") val cb = extras.getParcelable<android.os.Message>(EXTRA_REMOTE_CALLBACK) ?: return
        val replyTo = cb.replyTo ?: return
        // Same matching as Launcher3/Lawnchair getFirstMatchForAppClose: the launched item first,
        // then any visible icon of the same package (the closing activity is often not the
        // launcher activity, so an exact component match failed and we sent a fake centre rect).
        val pkg = cn?.packageName
        val recent = ui.lastLaunch?.takeIf { System.currentTimeMillis() - it.time < 6 * 60 * 60_000L }
        val screenW = window.decorView.width.toFloat(); val screenH = window.decorView.height.toFloat()
        fun ok(r: Rect?) = r != null && r.width >= 8f && r.height >= 8f && r.left >= 0f && r.top >= 0f && r.right <= screenW + 1f && r.bottom <= screenH + 1f
        var key: String? = null
        var rect: Rect? = null
        if (recent != null && (pkg == null || recent.key.substringBefore('/') == pkg)) {
            val r = if (recent.folderId != null) {
                ui.openFolder = recent.folderId
                ui.folderIconBounds[recent.key]?.bounds()?.takeIf(::ok) ?: ui.iconBounds[recent.folderId]?.bounds()?.takeIf(::ok)
            } else ui.iconBounds[recent.key]?.bounds()?.takeIf(::ok) ?: ui.iconBounds["t_" + recent.key]?.bounds()?.takeIf(::ok)
            if (r != null) { key = recent.key; rect = r } else if (ok(recent.bounds)) { key = recent.key; rect = recent.bounds }
        }
        if (rect == null && pkg != null) {
            for ((k, ref) in ui.iconBounds) {
                val ak = k.removePrefix("t_")
                if (ak.substringBefore('/') != pkg) continue
                val r = ref.bounds()?.takeIf(::ok) ?: continue
                key = ak; rect = r; break
            }
        }
        // No icon on screen: do not reply, so the system plays its own default close
        // (a fake rectangle made the window shrink into a meaningless spot).
        val r = rect ?: return
        val loc = IntArray(2)
        window.decorView.getLocationOnScreen(loc)
        val data = Bundle()
        data.putParcelable(EXTRA_ICON_POSITION, android.graphics.RectF(r.left + loc[0], r.top + loc[1], r.right + loc[0], r.bottom + loc[1]))
        data.putParcelable(EXTRA_ICON_SURFACE, null)
        data.putParcelable(EXTRA_ON_FINISH_CALLBACK, android.os.Message.obtain().apply { what = 0; this.replyTo = contractFinish })
        val msg = android.os.Message.obtain()
        msg.copyFrom(cb)
        msg.data = data
        try {
            replyTo.send(msg)
            contractKey = key
            // Hide the target icon right away: the incoming window lands on an empty slot,
            // then the real icon fades in (no scale/translation jump).
            if (key != null && ui.returning?.key != key) {
                ui.returning = ReturnAnim(key, app.icons.color(key), r)
            }
            ui.returnStyle = org.ivanivorontsov.launcher.core.ReturnStyle.CONTRACT
            ui.scope.launch { ui.returnProgress.snapTo(0f); ui.homeZoom.snapTo(1f) }
            returnArmed = false
        } catch (_: Exception) {}
    }

    private companion object {
        const val FOCUS_WAIT_MS = 900L
        const val EXTRA_GESTURE_CONTRACT = "gesture_nav_contract_v1"
        const val EXTRA_ICON_POSITION = "gesture_nav_contract_icon_position"
        const val EXTRA_ICON_SURFACE = "gesture_nav_contract_surface_control"
        const val EXTRA_REMOTE_CALLBACK = "android.intent.extra.REMOTE_CALLBACK"
        const val EXTRA_ON_FINISH_CALLBACK = "gesture_nav_contract_finish_callback"
    }

    // ---------------- LauncherActions ----------------
    private fun opts(bounds: Rect?): ActivityOptions? {
        val b = bounds ?: return null
        val v: View = window.decorView
        val spec = app.store.theme.value
        return ActivityOptions.makeScaleUpAnimation(v, b.left.toInt(), b.top.toInt(), b.width.toInt().coerceAtLeast(1), b.height.toInt().coerceAtLeast(1))
    }

    override fun launch(app: AppInfo, bounds: Rect?, folderId: String?) {
        val spec = this.app.store.theme.value
        val doLaunch = {
            try {
                this.app.apps.launcher.startMainActivity(app.component, app.user, bounds?.let { android.graphics.Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) }, opts(bounds)?.toBundle())
                ui.launchedApp = true
                ui.lastLaunch = LaunchRecord(app.key, bounds, System.currentTimeMillis(), folderId)
                this.app.store.update { it.bumpUsage(app.key) }
            } catch (e: Exception) { Toast.makeText(this, "Не удалось открыть «${app.label}»", Toast.LENGTH_SHORT).show() }
        }
        if (spec.layout == HomeLayout.TILES && Device.animationsEnabled() && ui.drawer.progress == 0f) {
            ui.scope.launch {
                ui.turnstile.animateTo(1f, tween(200, easing = MotionSpecs.turnstileEase))
                doLaunch()
                // The swing-out used to stay at 1 when the launch failed, so the tiles never came back.
                if (!ui.launchedApp) ui.turnstile.animateTo(0f, tween(200, easing = MotionSpecs.turnstileEase))
            }
        } else doLaunch()
    }

    /** Tiles swing away on launch. Coming home used to skip the return, so they stayed off-screen. */
    private fun restoreTiles() {
        if (ui.turnstile.value == 0f) return
        ui.scope.launch {
            if (ui.animations) ui.turnstile.animateTo(0f, tween(240, easing = MotionSpecs.turnstileEase))
            else ui.turnstile.snapTo(0f)
        }
    }

    override fun launchShortcut(app: AppInfo, info: ShortcutInfo, bounds: Rect?) {
        try {
            this.app.apps.launcher.startShortcut(info, null, opts(bounds)?.toBundle()); ui.launchedApp = true
        } catch (e: Exception) { Toast.makeText(this, "Ярлык недоступен", Toast.LENGTH_SHORT).show() }
    }

    override fun appInfo(app: AppInfo, bounds: Rect?) {
        try { this.app.apps.launcher.startAppDetailsActivity(app.component, app.user, null, opts(bounds)?.toBundle()) } catch (_: Exception) {}
    }

    override fun uninstall(app: AppInfo) = Device.uninstall(this, app.pkg)

    override fun openSettings(section: String?) {
        startActivity(Intent(this, SettingsActivity::class.java).apply { section?.let { putExtra("section", it) } })
    }

    override fun addWidget() { ui.widgetPicker = true }

    override fun requestPhotos() {
        if (org.ivanivorontsov.launcher.BuildConfig.PLAY) pickPhotos.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        else photoPerms.launch(app.live.photoPermissions())
    }
    /** Play flavor: system Photo Picker (no READ_MEDIA_IMAGES); chosen photos are remembered with persistable grants. */
    private val pickPhotos = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(30)) { uris ->
        if (uris.isNotEmpty()) { app.live.setPickedPhotos(uris); ui.permissionsVersion++ }
    }
    override fun requestCalendar() { calendarPerm.launch(android.Manifest.permission.READ_CALENDAR) }

    override fun gesture(action: GestureAction) {
        when (action) {
            GestureAction.NONE -> {}
            GestureAction.DRAWER -> ui.drawer.open()
            GestureAction.NOTIFICATIONS -> if (!Device.expandNotifications(this)) Toast.makeText(this, "Шторку открыть не удалось", Toast.LENGTH_SHORT).show()
            GestureAction.SEARCH -> ui.drawer.open()
            GestureAction.LOCK -> if (org.ivanivorontsov.launcher.BuildConfig.PLAY) {} else if (!LockService.lock()) {
                Toast.makeText(this, "Включите «СуперСмарт: блокировка экрана» в Спец. возможностях", Toast.LENGTH_LONG).show()
                Device.openAccessibilitySettings(this)
            }
            GestureAction.SETTINGS -> openSettings()
            GestureAction.WIDGETS -> {}
        }
    }

    override fun showMenu(app: AppInfo?, tile: TileItem?, anchor: Rect) {
        ui.menu = buildAppMenu(ui, app, tile, this.app.store.theme.value, this.app.store.config.value, this, anchor)
    }

    override fun homeMenu(anchor: Rect) {
        val spec = app.store.theme.value
        val e = ArrayList<MenuEntry>()
        e += MenuEntry("Поиск приложений") { ui.drawer.open(focusSearch = true) }
        e += MenuEntry("Расставить с ИИ") { startActivity(org.ivanivorontsov.launcher.ai.AiArrangeActivity.intent(this, spec.id)) }
        val undoStore = org.ivanivorontsov.launcher.ai.LayoutUndoStore(this)
        if (undoStore.hasAny()) {
            e += MenuEntry("Вернуть предыдущую раскладку") {
                if (undoStore.restore(app.store, spec.id)) {
                    Toast.makeText(this, "Вернула предыдущую раскладку и настройки.", Toast.LENGTH_SHORT).show()
                }
            }
        }
        e += MenuEntry("Показать все приложения на главном") {
            val keys = app.apps.apps.value.filter { it.key !in app.store.config.value.hidden }.map { it.key }
            app.store.update { org.ivanivorontsov.launcher.core.AiLayout.enableAllAppsOnHome(it, spec.id, keys) }
            Toast.makeText(this, "Все приложения снова на главном экране.", Toast.LENGTH_SHORT).show()
        }
        e += MenuEntry("Темы и стиль") { openSettings("themes") }
        if (spec.layout == HomeLayout.TILES) {
            e += MenuEntry("Плитка: часы") { pinSpecialTile(TileKind.CLOCK) }
            e += MenuEntry("Плитка: фото") { pinSpecialTile(TileKind.PHOTOS) }
            e += MenuEntry("Плитка: календарь") { pinSpecialTile(TileKind.CALENDAR) }
        } else e += MenuEntry("Виджеты") { ui.widgetPickerToToday = false; addWidget() }
        e += MenuEntry("Обои телефона") { Device.openWallpaperPicker(this) }
        e += MenuEntry("Модули СуперСмарт") { startActivity(Intent(this, ModulesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        e += MenuEntry("Настройки лаунчера") { openSettings() }
        ui.menu = MenuState(anchor, title = "СуперСмарт", entries = e)
    }

    override fun pinSpecialTile(kind: TileKind) {
        val size = if (kind == TileKind.CLOCK) TileSize.WIDE else TileSize.MEDIUM
        val theme = app.store.theme.value.id
        app.store.update { c -> c.editLayout(theme) { it.pinTile(TileItem(kind.name.lowercase(), kind, size = size)) } }
        // Permission is requested only when the live tile that needs it is pinned.
        if (kind == TileKind.PHOTOS && !app.live.hasPhotoAccess()) requestPhotos()
        if (kind == TileKind.CALENDAR && !app.live.hasCalendarAccess()) requestCalendar()
    }

    // ---------------- widgets ----------------
    override fun bindWidget(info: AppWidgetProviderInfo) {
        val host = WidgetHostHolder.host(this)
        val id = host.allocateAppWidgetId()
        pendingWidgetId = id; pendingWidgetInfo = info
        pendingWidgetPage = if (ui.widgetPickerToToday || !homeWidgetsSupported()) -1 else ui.currentAppPage().coerceAtLeast(0)
        val awm = AppWidgetManager.getInstance(this)
        val ok = try { awm.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null) } catch (_: Exception) { false }
        if (ok) configureOrAdd()
        else bindWidget.launch(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
        })
    }

    private fun configureOrAdd() {
        val info = pendingWidgetInfo ?: return
        if (info.configure != null) {
            try {
                // The host API handles cross-profile and non-exported configure activities (incl. Android 14+).
                WidgetHostHolder.host(this).startAppWidgetConfigureActivityForResult(this, pendingWidgetId, 0, 77, null); return
            } catch (_: Exception) { addPendingWidget(); return }
        }
        addPendingWidget()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 77) { if (resultCode == RESULT_OK) addPendingWidget() else dropPendingWidget() }
    }

    private fun addPendingWidget() {
        val info = pendingWidgetInfo ?: return
        val hDp = (info.minHeight / resources.displayMetrics.density).toInt().coerceIn(90, 420)
        val id = pendingWidgetId
        if (pendingWidgetPage >= 0) {
            // 1.3.9: straight onto the home page the user was looking at, sized from the widget's minimum size.
            val spec = app.store.theme.value
            val d = resources.displayMetrics.density
            val sx = org.ivanivorontsov.launcher.core.cellsFor((info.minWidth / d).toInt(), spec.columns)
            val sy = org.ivanivorontsov.launcher.core.cellsFor((info.minHeight / d).toInt(), spec.rows)
            placeOnHome(org.ivanivorontsov.launcher.core.HomeWidget(org.ivanivorontsov.launcher.core.systemWidgetKey(id), org.ivanivorontsov.launcher.core.HomeWidgetKind.SYSTEM, id, sx, sy), pendingWidgetPage)
        } else app.store.update { it.copy(widgets = it.widgets + WidgetItem(id, hDp)) }
        pendingWidgetId = -1; pendingWidgetInfo = null; pendingWidgetPage = -1
    }

    private fun homeWidgetsSupported() = app.store.theme.value.layout == HomeLayout.GRID

    /** Adds [w] at the end of app page [page] (first free place that fits; a new page if it does not fit). */
    private fun placeOnHome(w: org.ivanivorontsov.launcher.core.HomeWidget, page: Int) {
        val spec = app.store.theme.value
        app.store.update { c -> c.editLayout(spec.id) { l ->
            val packed = l.withClockWidget(spec.columns).packPages(spec.columns, spec.rows)
            val items = packed.page(page)
            val at = items.maxOfOrNull { it.index + 1 } ?: packed.indexAt(page, 0, 0)
            l.withClockWidget(spec.columns).addWidget(w, at)
        } }
        ui.homeWidgetEdit = w.id
    }

    override fun addBuiltInClock() {
        val spec = app.store.theme.value
        if (!homeWidgetsSupported()) { Toast.makeText(this, "Часы-виджет доступен в темах с сеткой иконок", Toast.LENGTH_SHORT).show(); return }
        val l = app.store.config.value.layoutFor(spec.id)
        if (org.ivanivorontsov.launcher.core.CLOCK_WIDGET in l.home) { Toast.makeText(this, "Часы уже на главном экране", Toast.LENGTH_SHORT).show(); return }
        placeOnHome(org.ivanivorontsov.launcher.core.HomeWidget(org.ivanivorontsov.launcher.core.CLOCK_WIDGET, org.ivanivorontsov.launcher.core.HomeWidgetKind.CLOCK, spanX = spec.columns, spanY = 2), ui.currentAppPage().coerceAtLeast(0))
    }

    override fun reconfigureWidget(appWidgetId: Int) {
        try { WidgetHostHolder.host(this).startAppWidgetConfigureActivityForResult(this, appWidgetId, 0, 78, null) } catch (_: Exception) {
            Toast.makeText(this, "У этого виджета нет настроек", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("pendingWidgetId", pendingWidgetId)
        outState.putInt("pendingWidgetPage", pendingWidgetPage)
        pendingWidgetInfo?.let { outState.putParcelable("pendingWidgetInfo", it) }
    }

    /** 1.3.8: ids left allocated by a crash / cancelled bind are released, so the host never leaks. */
    private fun cleanupOrphanWidgets() {
        try {
            val host = WidgetHostHolder.host(this)
            val keep = app.store.config.value.allAppWidgetIds() + pendingWidgetId
            host.appWidgetIds.filter { it !in keep }.forEach { host.deleteAppWidgetId(it) }
        } catch (_: Exception) {}
    }

    private fun dropPendingWidget() {
        if (pendingWidgetId != -1) try { WidgetHostHolder.host(this).deleteAppWidgetId(pendingWidgetId) } catch (_: Exception) {}
        pendingWidgetId = -1; pendingWidgetInfo = null
    }
}
