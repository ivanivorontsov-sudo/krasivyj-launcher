package org.ivanivorontsov.launcher.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.ivanivorontsov.launcher.core.ConfigCodec
import org.ivanivorontsov.launcher.core.FlavorSnapshot
import org.ivanivorontsov.launcher.core.LauncherConfig
import org.ivanivorontsov.launcher.core.Presets
import org.ivanivorontsov.launcher.core.ThemeCodec
import org.ivanivorontsov.launcher.core.ThemeSpec

/** Small JSON-in-SharedPreferences store. Writes are debounced and done off the main thread. */
@OptIn(FlowPreview::class)
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("uyut", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _theme = MutableStateFlow(ThemeCodec.decode(prefs.getString(K_THEME, null)) ?: Presets.cupertino)
    val theme: StateFlow<ThemeSpec> = _theme
    private val _custom = MutableStateFlow(ThemeCodec.decode(prefs.getString(K_CUSTOM, null)))
    val custom: StateFlow<ThemeSpec?> = _custom
    private val _config = MutableStateFlow(ConfigCodec.decode(prefs.getString(K_CONFIG, null)))
    val config: StateFlow<LauncherConfig> = _config
    /** Raw pref text last applied to memory, so resume can skip a JSON decode of an unchanged theme. */
    private var seenTheme: String? = prefs.getString(K_THEME, null)
    private var seenCustom: String? = prefs.getString(K_CUSTOM, null)
    /** Later edit wins when another SuperSmart package is opened. Monotonic, roughly wall-clock. */
    @Volatile var revision: Long = prefs.getLong(K_REV, 0L)
        private set
    private var applyingRemote = false

    init {
        scope.launch {
            _config.drop(1).debounce(350).collect {
                prefs.edit().putString(K_CONFIG, ConfigCodec.encode(it)).putLong(K_REV, revision).apply()
            }
        }
    }

    /** An install from before revisions existed keeps its theme, ordered by when those prefs were last written. */
    fun adoptLegacyRevision(stamp: Long) {
        if (revision != 0L || !prefs.contains(K_THEME)) return
        revision = stamp.coerceAtLeast(1L)
        prefs.edit().putLong(K_REV, revision).apply()
    }

    fun snapshot(): FlavorSnapshot = FlavorSnapshot(
        revision = revision,
        themeJson = ThemeCodec.encode(_theme.value),
        customJson = _custom.value?.let { ThemeCodec.encode(it) },
        configJson = ConfigCodec.encode(_config.value),
        hasWallpaper = !_theme.value.customWallpaperPath.isNullOrBlank(),
    )

    /** Applies a snapshot from another package. [wallpaperPath] is a local copy, never the other app's file. */
    fun applyRemote(snap: FlavorSnapshot, wallpaperPath: String?): Boolean {
        val theme = ThemeCodec.decode(snap.themeJson)?.copy(customWallpaperPath = wallpaperPath) ?: return false
        val custom = snap.customJson?.let { ThemeCodec.decode(it)?.copy(customWallpaperPath = wallpaperPath) }
        val config = ConfigCodec.decode(snap.configJson)
        applyingRemote = true
        try {
            val encoded = ThemeCodec.encode(theme.sanitized())
            seenTheme = encoded
            seenCustom = custom?.let { ThemeCodec.encode(it) }
            revision = snap.revision
            prefs.edit()
                .putString(K_THEME, encoded)
                .putString(K_CUSTOM, seenCustom)
                .putString(K_CONFIG, ConfigCodec.encode(config))
                .putLong(K_REV, snap.revision)
                .commit()
            _custom.value = custom
            _config.value = config
            _theme.value = theme.sanitized()
        } finally {
            applyingRemote = false
        }
        return true
    }

    private fun bumpRevision() {
        if (applyingRemote) return
        val now = System.currentTimeMillis()
        revision = maxOf(now, revision + 1)
    }

    // Persist theme edits immediately: the launcher activity may resume before a debounced
    // write runs, and must never reload an older theme after SettingsActivity closes.
    fun setTheme(t: ThemeSpec) {
        val s = t.sanitized()
        val encoded = ThemeCodec.encode(s)
        seenTheme = encoded
        bumpRevision()
        prefs.edit().putString(K_THEME, encoded).putLong(K_REV, revision).apply()
        _theme.value = s
    }

    fun setCustom(t: ThemeSpec) {
        val s = t.sanitized().copy(id = "custom")
        val encoded = ThemeCodec.encode(s)
        seenTheme = encoded
        seenCustom = encoded
        bumpRevision()
        prefs.edit()
            .putString(K_CUSTOM, encoded)
            .putString(K_THEME, encoded)
            .putLong(K_REV, revision)
            .apply()
        _custom.value = s
        _theme.value = s
    }

    /**
     * Re-read theme preferences when the home activity becomes visible again.
     * Returns true when the active theme actually changed.
     *
     * The common path (coming back from an app) compares the raw pref strings and does
     * no JSON work. A pref write that this process already applied is also ignored if
     * `apply()` has not flushed yet, so resume cannot reload a stale theme.
     */
    fun refreshThemeFromPreferences(): Boolean {
        val raw = prefs.getString(K_THEME, null)
        val customRaw = prefs.getString(K_CUSTOM, null)
        if (raw == seenTheme && customRaw == seenCustom) return false
        if (seenTheme != null && ThemeCodec.encode(_theme.value) == seenTheme) return false
        val saved = ThemeCodec.decode(raw) ?: Presets.cupertino
        val custom = ThemeCodec.decode(customRaw)
        seenTheme = raw
        seenCustom = customRaw
        val changed = _theme.value != saved
        _custom.value = custom
        if (changed) _theme.value = saved
        return changed
    }

    fun update(f: (LauncherConfig) -> LauncherConfig) {
        var changed = false
        _config.update { old ->
            val next = f(old)
            changed = next != old
            next
        }
        if (changed) bumpRevision()
    }

    companion object {
        private const val K_THEME = "theme"; private const val K_CUSTOM = "custom"; private const val K_CONFIG = "config"
        private const val K_REV = "sync_revision"
    }
}
