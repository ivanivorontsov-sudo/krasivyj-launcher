package org.ivanivorontsov.launcher.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.ivanivorontsov.launcher.data.AppInfo
import org.ivanivorontsov.launcher.core.TileItem

/** Drawer position 0..1 driven directly by the finger, settled with physics (time-based → same at any Hz). */
@Stable
class DrawerController(private val scope: CoroutineScope) {
    var progress by mutableFloatStateOf(0f); private set
    var animationsEnabled = true
    /** After the open animation, focus the search field and show the keyboard. */
    var wantSearchFocus by mutableStateOf(false)
    private var job: Job? = null
    val isOpen get() = progress > 0.5f

    fun dragBy(delta: Float) { job?.cancel(); progress = (progress + delta).coerceIn(0f, 1f) }

    /** velocity in progress-units per second, positive = opening. */
    fun settle(velocity: Float) {
        val target = when { velocity > 1.2f -> 1f; velocity < -1.2f -> 0f; progress > 0.45f -> 1f; else -> 0f }
        animateTo(target, velocity)
    }

    fun open(focusSearch: Boolean = false) {
        if (focusSearch) wantSearchFocus = true
        animateTo(1f, 0f)
    }

    fun close(animated: Boolean = true) { if (!animated || !animationsEnabled) { job?.cancel(); progress = 0f } else animateTo(0f, 0f) }

    private fun animateTo(target: Float, velocity: Float) {
        job?.cancel()
        if (!animationsEnabled) { progress = target; return }
        job = scope.launch {
            animate(progress, target, velocity, spring(dampingRatio = 0.92f, stiffness = org.ivanivorontsov.launcher.core.MotionPace.drawerStiffness())) { v, _ -> progress = v.coerceIn(0f, 1f) }
        }
    }
}

data class MenuEntry(val label: String, val danger: Boolean = false, val onClick: () -> Unit)

data class MenuState(val anchor: Rect, val app: AppInfo? = null, val tile: TileItem? = null, val title: String? = null, val entries: List<MenuEntry> = emptyList())

data class SnackAction(val text: String, val action: String? = null, val durationMs: Long = 5000L, val onAction: () -> Unit = {})

@Stable
class UiState(val scope: CoroutineScope) {
    val drawer = DrawerController(scope)
    var menu by mutableStateOf<MenuState?>(null)
    var renameTarget by mutableStateOf<AppInfo?>(null)
    var widgetPicker by mutableStateOf(false)
    var homePresses by mutableIntStateOf(0)
    var permissionsVersion by mutableIntStateOf(0)
    var resumed by mutableStateOf(true)
    /**
     * Home icons fade in only once per activity: the first time the home screen is shown
     * after a cold start (or after the activity is really recreated). Resume and HOME
     * intents must not clear this — that replay is the empty-wallpaper glitch.
     */
    var hasAnimatedIn by mutableStateOf(false)
    /** 0 = icons not yet presented, 1 = settled. Stays at 1 after [hasAnimatedIn]. */
    // 1.4.29: starts settled (1). A new UiState means the activity was (re)created — cold start, or
    // realme/ColorOS killed the background launcher. Starting at 0 drew bare wallpaper and then faded
    // the icons in (spring ≈ 0.45 s) right after the system's Home transition. The unlock animation
    // still hides the grid itself (armUnlock / playUnlock) while the screen is off.
    val enter = Animatable(1f)
    var widgetEdit by mutableStateOf(false)
    /** 1.3.9: home-page widget currently in edit mode (frame with resize handles), or null. */
    var homeWidgetEdit by mutableStateOf<String?>(null)
    /** 1.3.9: app page (0-based, without «Сегодня») shown now; set by the grid home, used to place new widgets. */
    var currentAppPage: () -> Int = { 0 }
    /** 1.3.9: true while the widget picker adds to «Сегодня» instead of the current home page. */
    var widgetPickerToToday by mutableStateOf(false)
    /** Short undoable notice at the bottom of the home screen (e.g. «Экран убран»). */
    var snackbar by mutableStateOf<SnackAction?>(null)
    var tileEdit by mutableStateOf<String?>(null)
    /** 0 = tiles in place, 1 = swung away (turnstile). */
    val turnstile = Animatable(0f)
    var launchedApp = false
    var actions: LauncherActions? = null
    /** System "animator duration scale" > 0; refreshed on resume, read by the whole tree. */
    var animations by mutableStateOf(true)
    /** Id of the theme whose arrangement is on screen (layouts are stored per theme). */
    var themeId: String = ""

    // ---- drag and drop ----
    val drag = DragState()
    /** Icon (not cell) bounds of everything on the home screen, by app key / folder id / tile id. */
    val iconBounds = HashMap<String, BoundsRef>()
    /** Icons drawn inside the open folder. Separate so they don't overwrite the grid folder icon. */
    val folderIconBounds = HashMap<String, BoundsRef>()
    var openFolder by mutableStateOf<String?>(null)
    var renameFolder by mutableStateOf<String?>(null)
    /** Set by the tiles home: bring the start screen forward when a drag starts in the app list. */
    var showStartPage: (() -> Unit)? = null
    /** Pager page to reveal before answering the home-gesture contract (0 = widgets). */
    var revealPage by mutableStateOf<Int?>(null)
    /** Pager index to restore when rotating between portrait (horizontal) and landscape (vertical). */
    var lastPagerPage: Int? = null
    var revealFolder by mutableStateOf<String?>(null)

    // ---- return-into-icon animation ----
    var lastLaunch: LaunchRecord? = null
    var returning by mutableStateOf<ReturnAnim?>(null)
    val returnProgress = Animatable(1f)
    /** 1.3.6: 0..1 after the card has landed (ripples, drop bounce). */
    val returnTail = Animatable(0f)
    /** 1.3.6: style of the current [enter] when it is an unlock replay (null = cold-start fade). */
    var unlockStyle: org.ivanivorontsov.launcher.core.UnlockAnim? = null
    /** 1.3.6: per-icon start delay 0..1 for wave / stagger unlock, filled once when the unlock starts. */
    val unlockDelay = HashMap<String, Float>()
    /** 0..1 while the "fold into icon" plays: the icon grid zooms in from 94 % (Pixel-like). */
    val homeZoom = Animatable(1f)
    /** 1.3: which style the current return uses (decides the grid transform and whether the card is drawn). */
    var returnStyle by mutableStateOf(org.ivanivorontsov.launcher.core.ReturnStyle.ICON)
    /** Icon that gets a small "landing" pop (after the system flew the window into it). */
    var popKey by mutableStateOf<String?>(null)
    /** 1.3.7: icon (app key or folder id) currently playing the after-return effect, its style and progress. */
    var iconFxKey by mutableStateOf<String?>(null)
    var iconFxStyle = org.ivanivorontsov.launcher.core.IconFx.RINGS
    val iconFx = Animatable(0f)
    val pop = Animatable(0f)
    var hint by mutableStateOf<String?>(null)
    var fingers = 0
    /** Haptic tick when a folder target lights up (set by the root). */
    var onFolderHover: (() -> Unit)? = null
}

/** What was launched and from where, for the return animation and the gesture-nav contract. */
class LaunchRecord(val key: String, val bounds: Rect?, val time: Long, val folderId: String? = null)

/** [folderId]: the app was opened from inside that folder; the return should land on the inner icon. */
class ReturnAnim(val key: String, val color: Int?, val fallback: Rect?, val fromBack: Boolean = false, val folderId: String? = null)
