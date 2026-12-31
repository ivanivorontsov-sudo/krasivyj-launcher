package org.ivanivorontsov.launcher.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ivanivorontsov.launcher.BuildConfig
import org.ivanivorontsov.launcher.LauncherApp
import org.ivanivorontsov.launcher.core.AccentPalette
import org.ivanivorontsov.launcher.core.SettingsAnchors
import org.ivanivorontsov.launcher.core.SettingsIndex
import androidx.compose.runtime.CompositionLocalProvider
import org.ivanivorontsov.launcher.core.HomeCategories
import org.ivanivorontsov.launcher.core.ClockStyle
import org.ivanivorontsov.launcher.core.DigitAnchor
import org.ivanivorontsov.launcher.core.DigitMode
import org.ivanivorontsov.launcher.core.DockStyle
import org.ivanivorontsov.launcher.core.DrawerStyle
import org.ivanivorontsov.launcher.core.FontCategory
import org.ivanivorontsov.launcher.core.GestureAction
import org.ivanivorontsov.launcher.core.HomeLayout
import org.ivanivorontsov.launcher.core.IconShape
import org.ivanivorontsov.launcher.core.Motion
import org.ivanivorontsov.launcher.core.Overlay
import org.ivanivorontsov.launcher.core.PageIndicator
import org.ivanivorontsov.launcher.core.Presets
import org.ivanivorontsov.launcher.core.TextCase
import org.ivanivorontsov.launcher.core.ThemeSpec
import org.ivanivorontsov.launcher.core.TileItem
import org.ivanivorontsov.launcher.core.TileKind
import org.ivanivorontsov.launcher.core.TileSize
import org.ivanivorontsov.launcher.core.TileFill
import org.ivanivorontsov.launcher.core.WallpaperStyle
import org.ivanivorontsov.launcher.data.AppInfo
import org.ivanivorontsov.launcher.data.Device
import org.ivanivorontsov.launcher.service.LockService
import org.ivanivorontsov.launcher.service.NotificationCounter
import java.io.File

class SettingsActivity : ComponentActivity() {
    private fun closeAnim(): Pair<Int, Int>? = when (LauncherApp.instance.store.config.value.backAnim) {
        org.ivanivorontsov.launcher.core.BackAnim.SYSTEM -> null
        org.ivanivorontsov.launcher.core.BackAnim.SLIDE -> org.ivanivorontsov.launcher.R.anim.uyut_back_enter_slide to org.ivanivorontsov.launcher.R.anim.uyut_back_exit_slide
        org.ivanivorontsov.launcher.core.BackAnim.FADE -> org.ivanivorontsov.launcher.R.anim.uyut_back_enter_fade to org.ivanivorontsov.launcher.R.anim.uyut_back_exit_fade
        else -> org.ivanivorontsov.launcher.R.anim.uyut_back_enter_zoom to org.ivanivorontsov.launcher.R.anim.uyut_back_exit_zoom
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 34) closeAnim()?.let { (enter, exit) -> overridePendingTransition(enter, exit) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        org.ivanivorontsov.launcher.data.OrientationLock.apply(this)
        enableEdgeToEdge(SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        // 1.3: Back out of settings uses the chosen «Назад» style (gesture and button alike).
        if (Build.VERSION.SDK_INT >= 34) closeAnim()?.let { (enter, exit) -> overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, enter, exit) }
        val start = intent.getStringExtra("section")
        setContent {
            val spec by LauncherApp.instance.store.theme.collectAsStateCompat()
            WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !spec.dark
            LauncherTheme(spec) {
                androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) { SettingsRoot(start) { finish() } }
            }
        }
    }

    private var displayRefresh: android.hardware.display.DisplayManager.DisplayListener? = null

    override fun onStart() {
        super.onStart()
        if (displayRefresh == null) {
            displayRefresh = Device.registerDisplayRefresh(this) { LauncherApp.instance.store.config.value.highRefreshRate }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
        Device.applyRefreshRate(window, LauncherApp.instance.store.config.value.highRefreshRate)
    }

    override fun onStop() {
        Device.unregisterDisplayRefresh(this, displayRefresh)
        displayRefresh = null
        super.onStop()
    }

    companion object { var resumeTick by mutableIntStateOf(0) }
}

private enum class Screen(val title: String) {
    MAIN("СуперСмарт"), HOME("Главный экран"), THEMES("Темы"), EDITOR("Свой стиль"), FONTS("Шрифты"), GESTURES("Жесты"), HIDDEN("Скрытые приложения"),
    ICONS("Набор иконок"), LIVE("Живые плитки и разрешения"), DIGITS("Цифры поверх приложений"), SYSTEM("Системный шрифт и обои"), SMOOTH("Плавность и батарея"), ABOUT("О приложении"), LICENSES("Лицензии")
}

@Composable
private fun SettingsRoot(start: String?, close: () -> Unit) {
    val focus = remember { SettingsFocusController() }
    var screen by remember { mutableStateOf(when (start) { "themes" -> Screen.THEMES; "home" -> Screen.HOME; else -> Screen.MAIN }) }
    var fontTarget by remember { mutableStateOf("all") }
    var licText by remember { mutableStateOf<String?>(null) }
    val back: () -> Unit = {
        when {
            screen == Screen.MAIN -> close()
            screen == Screen.LICENSES && licText != null -> licText = null
            else -> screen = when (screen) { Screen.FONTS -> Screen.EDITOR; Screen.LICENSES -> Screen.ABOUT; else -> Screen.MAIN }
        }
        Unit
    }
    var searchQuery by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    val showSearchField = screen == Screen.MAIN || searchOpen || searchQuery.isNotBlank()
    fun openEntry(entry: SettingsIndex.Entry) {
        searchQuery = ""
        searchOpen = false
        focus.focus(entry)
        when (entry.screen) {
            SettingsIndex.Screens.STOP -> { /* opened from SettingsSearchResults */ }
            SettingsIndex.Screens.THEMES -> screen = Screen.THEMES
            SettingsIndex.Screens.HOME -> screen = Screen.HOME
            SettingsIndex.Screens.EDITOR -> screen = Screen.EDITOR
            SettingsIndex.Screens.FONTS -> screen = Screen.FONTS
            SettingsIndex.Screens.GESTURES -> screen = Screen.GESTURES
            SettingsIndex.Screens.HIDDEN -> screen = Screen.HIDDEN
            SettingsIndex.Screens.ICONS -> screen = Screen.ICONS
            SettingsIndex.Screens.LIVE -> screen = Screen.LIVE
            SettingsIndex.Screens.DIGITS -> if (!BuildConfig.PLAY) screen = Screen.DIGITS
            SettingsIndex.Screens.SYSTEM -> screen = Screen.SYSTEM
            SettingsIndex.Screens.SMOOTH -> screen = Screen.SMOOTH
            SettingsIndex.Screens.ABOUT -> screen = Screen.ABOUT
            SettingsIndex.Screens.LICENSES -> screen = Screen.LICENSES
            else -> screen = Screen.MAIN
        }
    }
    BackHandler { if (searchQuery.isNotBlank() || searchOpen) { searchQuery = ""; searchOpen = false } else back() }
    CompositionLocalProvider(LocalSettingsFocus provides focus) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹", fontSize = 34.sp, modifier = Modifier.clickable { if (searchQuery.isNotBlank() || searchOpen) { searchQuery = ""; searchOpen = false } else back() }.padding(horizontal = 14.dp))
            Text(if (showSearchField && searchQuery.isNotBlank()) "Поиск" else screen.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            // Keep the action after the weighted title so a long title cannot push search off the screen (1.4.6 overflow fix).
            if (!showSearchField) {
                Text("Найти", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { searchOpen = true }.padding(horizontal = 14.dp, vertical = 8.dp))
            }
        }
        if (showSearchField) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                placeholder = { Text("Поиск настроек") },
                singleLine = true,
            )
        }
        Box(Modifier.weight(1f).navigationBarsPadding()) {
            if (searchQuery.isNotBlank()) {
                SettingsSearchResults(searchQuery) { entry ->
                    if (entry.screen == SettingsIndex.Screens.STOP) {
                        // opened below via LocalContext in the results composable
                    }
                    openEntry(entry)
                }
            } else when (screen) {
                Screen.MAIN -> MainScreen { screen = it }
                Screen.HOME -> HomeScreenSettings()
                Screen.THEMES -> ThemesScreen { screen = Screen.EDITOR }
                Screen.EDITOR -> EditorScreen(openFonts = { fontTarget = it; screen = Screen.FONTS })
                Screen.FONTS -> FontsScreen(fontTarget)
                Screen.GESTURES -> GesturesScreen()
                Screen.HIDDEN -> HiddenScreen()
                Screen.ICONS -> IconPacksScreen()
                Screen.LIVE -> LiveScreen()
                Screen.DIGITS -> DigitsScreen()
                Screen.SYSTEM -> SystemScreen()
                Screen.ABOUT -> AboutScreen(openLicenses = { licText = null; screen = Screen.LICENSES })
                Screen.LICENSES -> SettingsAnchor("licenses") { LicensesScreen(licText) { licText = it } }
                Screen.SMOOTH -> SmoothScreen()
            }
        }
    }
    }
}

@Composable
private fun SettingsSearchResults(query: String, onPick: (SettingsIndex.Entry) -> Unit) {
    val ctx = LocalContext.current
    val hits = remember(query) { SettingsIndex.search(query, includePlayRestricted = !BuildConfig.PLAY) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        if (hits.isEmpty()) {
            item { Text("Ничего не найдено", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.padding(20.dp)) }
        } else items(hits, key = { it.id }) { entry ->
            NavRow(entry.title, entry.subtitle.ifBlank { null }) {
                if (entry.screen == SettingsIndex.Screens.STOP) {
                    ctx.startActivity(android.content.Intent(ctx, org.ivanivorontsov.launcher.stop.StopActivity::class.java).putExtra(SettingsAnchors.EXTRA_FOCUS, "stop"))
                }
                onPick(entry)
            }
        }
    }
}

@Composable
private fun Section(title: String, group: String? = null, anchors: List<String> = listOfNotNull(group), content: @Composable () -> Unit) {
    val focus = LocalSettingsFocus.current
    var open by remember(group) { mutableStateOf(true) }
    val expanded = group == null || open || (group != null && focus.isGroupExpanded(group))
    SettingsAnchor(*anchors.toTypedArray()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().then(if (group != null) Modifier.clickable { open = !open } else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f).padding(bottom = 6.dp), softWrap = true)
                if (group != null) Text(if (expanded) "▾" else "▸", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
            }
            if (expanded) content()
        }
    }
}

@Composable
private fun NavRow(title: String, subtitle: String? = null, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable { onClick() }.padding(horizontal = 20.dp, vertical = 14.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f), maxLines = 3, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun Info(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), softWrap = true)

@Composable
private fun MainScreen(go: (Screen) -> Unit) {
    val ctx = LocalContext.current as ComponentActivity
    val tick = SettingsActivity.resumeTick
    val isDefault = remember(tick) { Device.isDefaultLauncher(ctx) }
    val spec by LauncherApp.instance.store.theme.collectAsStateCompat()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        item {
            Column(Modifier.padding(16.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)).padding(16.dp)) {
                Text(if (isDefault) "СуперСмарт — ваш лаунчер ✓" else "Сделайте СуперСмарт лаунчером по умолчанию", style = MaterialTheme.typography.titleMedium)
                Info(if (isDefault) "Ярлыки приложений, жесты и кнопка «Домой» работают." else "Тогда кнопка «Домой» откроет СуперСмарт, и заработают ярлыки приложений по долгому нажатию.")
                if (!isDefault) Button(onClick = { Device.openDefaultLauncherChooser(ctx) }) { Text("Выбрать СуперСмарт") }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Presets.all.take(8).forEach { t -> ThemePreview(t, t.id == spec.id, Modifier.width(118.dp)) { LauncherApp.instance.store.setTheme(t) } }
            }
        }
        item { NavRow("Все темы", "${Presets.all.size} готовых тем с живым предпросмотром") { go(Screen.THEMES) } }
        item { NavRow("Главный экран", "Перетаскивание и папки, эффекты перелистывания, новые приложения, анимация возврата к иконке") { go(Screen.HOME) } }
        if (!BuildConfig.PLAY) item { NavRow("Стоп-экран", "Лимит экранного времени, расписание, запрещённые приложения, пароль") { ctx.startActivity(android.content.Intent(ctx, org.ivanivorontsov.launcher.stop.StopActivity::class.java).putExtra(SettingsAnchors.EXTRA_FOCUS, "stop")) } }
        item { NavRow("Свой стиль", "Шрифты, цвета, форма иконок, сетка, анимации, обои") { go(Screen.EDITOR) } }
        item { NavRow("Шрифты", "${org.ivanivorontsov.launcher.ui.FontCatalog.all.size} шрифтов с кириллицей, в том числе рукописные") { go(Screen.FONTS) } }
        item { NavRow("Системный шрифт и обои", "Что можно поменять во всём телефоне") { go(Screen.SYSTEM) } }
        item { NavRow("Жесты", if (BuildConfig.PLAY) "Свайпы и двойное касание" else "Свайпы, двойное касание для блокировки") { go(Screen.GESTURES) } }
        item { NavRow("Живые плитки и разрешения", "Фото, календарь, счётчики уведомлений") { go(Screen.LIVE) } }
        if (!BuildConfig.PLAY) item { NavRow("Цифры поверх приложений", "Крупный чёрный счётчик времени. Выключен, пока сами не включите") { go(Screen.DIGITS) } }
        item { NavRow("Скрытые приложения") { go(Screen.HIDDEN) } }
        item { NavRow("Набор иконок") { go(Screen.ICONS) } }
        item { NavRow("Плавность и батарея", "Частота экрана, фоновая работа (${Device.oemName()})") { go(Screen.SMOOTH) } }
        item { NavRow("О приложении", "Версия ${BuildConfig.VERSION_NAME}, лицензии") { go(Screen.ABOUT) } }
        item { NavRow("Лицензии", "Шрифты и библиотеки с полными текстами лицензий") { go(Screen.LICENSES) } }
    }
}

@Composable
private fun ThemesScreen(openEditor: () -> Unit) {
    val store = LauncherApp.instance.store
    val spec by store.theme.collectAsStateCompat()
    val custom by store.custom.collectAsStateCompat()
    val all = remember(custom) { (listOfNotNull(custom) + Presets.all) }
    val themesList = rememberAnchoredListState(SettingsIndex.Screens.THEMES)
    LazyColumn(Modifier.fillMaxSize(), state = themesList, contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 40.dp)) {
        item(key = "themes") { SettingsAnchor("themes") {
            Text("Готовые темы", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 8.dp))
            Info("СуперСмарт, «Лёгкий» и «без Мудрости» делят оформление: тема, обои и раскладка переносятся сами, когда открываете другую сборку.")
        } }
        items(all.chunked(2)) { pair ->
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                pair.forEach { t -> ThemePreview(t, t.id == spec.id, Modifier.weight(1f)) { store.setTheme(t) } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        item { OutlinedButton(onClick = openEditor, modifier = Modifier.fillMaxWidth()) { Text("Настроить текущую тему…") } }
    }
}

/** Every edit produces a “custom” theme that applies live to the home screen behind. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditorScreen(openFonts: (String) -> Unit) {
    val store = LauncherApp.instance.store
    val spec by store.theme.collectAsStateCompat()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    fun set(f: (ThemeSpec) -> ThemeSpec) = store.setCustom(f(spec).copy(name = "Мой стиль", description = "Собран в редакторе"))
    val wallpaperPick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val name = "launcher_wallpaper_${System.currentTimeMillis()}.jpg"
            val file = withContext(Dispatchers.IO) { copyDownscaled(ctx, uri, name) }
            if (file != null) set { it.copy(customWallpaperPath = file.absolutePath) }
            else Toast.makeText(ctx, "Не удалось прочитать выбранное фото", Toast.LENGTH_SHORT).show()
        }
    }
    val listState = rememberAnchoredListState(SettingsIndex.Screens.EDITOR)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 48.dp)) {
        item(key = "editor-preview") { SettingsAnchor("editor") { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { ThemePreview(spec, false, Modifier.width(150.dp).padding(8.dp)) } } }
        item(key = "layout-kind") { Section("Макет", group = "layout-kind") {
            Chips(HomeLayout.entries, spec.layout, { it.title }) { v -> set { it.copy(layout = v) } }
            Text("Меню приложений", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
            Chips(DrawerStyle.entries, spec.drawer, { it.title }) { v -> set { it.copy(drawer = v) } }
        } }
        item(key = "editor-fonts") { Section("Шрифты", group = "editor-fonts") {
            NavRow("Часы: " + (FontCatalog[spec.clockFont]?.name ?: "")) { openFonts("clock") }
            NavRow("Заголовки: " + (FontCatalog[spec.headingFont]?.name ?: "")) { openFonts("heading") }
            NavRow("Текст и подписи: " + (FontCatalog[spec.bodyFont]?.name ?: "")) { openFonts("body") }
            Labeled("Толщина часов: ${spec.clockWeight}") { Slider(spec.clockWeight.toFloat(), { v -> set { it.copy(clockWeight = (v / 100).toInt() * 100) } }, valueRange = 100f..900f, steps = 7) }
        } }
        item(key = "colors") { Section("Цвета", group = "colors") {
            SettingsAnchor("dynamic-color") {
                if (Build.VERSION.SDK_INT >= 31) SwitchRow("Цвета из обоев (Material You)", spec.dynamicColor) { v -> set { it.copy(dynamicColor = v) } }
                else Info("Цвета из обоев (Material You) — на Android 12 и новее.")
            }
            SettingsAnchor("dark-theme") { SwitchRow("Тёмная тема", spec.dark) { v -> set { it.copy(dark = v, background = if (v) 0xFF101114 else 0xFFF7F7F8, surface = if (v) 0xFF1B1D22 else 0xFFFFFFFF, onSurface = if (v) 0xFFF2F3F5 else 0xFF111827) } } }
            Text("Акцент", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                (AccentPalette.tiles.map { it.second } + AccentPalette.soft).forEach { c ->
                    Box(Modifier.size(34.dp).clip(CircleShape).background(c.c()).border(if (spec.accent == c) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape).clickable { set { it.copy(accent = c) } })
                }
            }
            SwitchRow("Светлый текст на обоях", spec.onWallpaper == 0xFFFFFFFF) { v -> set { it.copy(onWallpaper = if (v) 0xFFFFFFFF else 0xFF111827) } }
        } }
        item(key = "wallpaper") { Section("Обои", group = "wallpaper") {
            Chips(WallpaperStyle.entries, spec.wallpaper, { it.title }) { v -> set { it.copy(wallpaper = v, customWallpaperPath = null, wallpaperColors = Presets.all.firstOrNull { p -> p.wallpaper == v }?.wallpaperColors ?: it.wallpaperColors) } }
            Button(onClick = { wallpaperPick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                Text(if (spec.customWallpaperPath != null) "Выбрать другое фото" else "Выбрать фото из галереи")
            }
            if (spec.customWallpaperPath != null) {
                Info("Собственное фото используется как фон домашнего экрана.")
                OutlinedButton(onClick = { set { it.copy(customWallpaperPath = null) } }) { Text("Вернуть обои темы") }
            }
            Labeled("Затемнение: ${(spec.wallpaperDim * 100).toInt()}%") { Slider(spec.wallpaperDim, { v -> set { it.copy(wallpaperDim = v) } }, valueRange = 0f..0.7f) }
            Labeled("Непрозрачность меню: ${(spec.surfaceAlpha * 100).toInt()}%") { Slider(spec.surfaceAlpha, { v -> set { it.copy(surfaceAlpha = v) } }, valueRange = 0.3f..1f) }
            SettingsAnchor("blur") { SwitchRow("Матовое размытие", spec.blur) { v -> set { it.copy(blur = v) } } }
        } }
        item(key = "icon-shape") { Section("Иконки", group = "icon-shape") {
            Chips(IconShape.entries, spec.iconShape, { it.title }) { v -> set { it.copy(iconShape = v) } }
            Labeled("Размер: ${spec.iconSizeDp} dp") { Slider(spec.iconSizeDp.toFloat(), { v -> set { it.copy(iconSizeDp = v.toInt()) } }, valueRange = 40f..72f) }
            SettingsAnchor("labels") { SwitchRow("Подписи", spec.showLabels) { v -> set { it.copy(showLabels = v) } } }
            Labeled("Размер подписей: ${spec.labelSizeSp.toInt()} sp") { Slider(spec.labelSizeSp, { v -> set { it.copy(labelSizeSp = v) } }, valueRange = 9f..30f) }
            Chips(TextCase.entries, spec.textCase, { it.title }) { v -> set { it.copy(textCase = v) } }
            Labeled("Скругление карточек: ${spec.cornerDp} dp") { Slider(spec.cornerDp.toFloat(), { v -> set { it.copy(cornerDp = v.toInt()) } }, valueRange = 0f..40f) }
        } }
        item(key = "grid") { Section("Сетка", group = "grid") {
            Labeled("Столбцы: ${spec.columns}") { Slider(spec.columns.toFloat(), { v -> set { it.copy(columns = v.toInt()) } }, valueRange = 3f..6f, steps = 2) }
            Labeled("Ряды: ${spec.rows}") { Slider(spec.rows.toFloat(), { v -> set { it.copy(rows = v.toInt()) } }, valueRange = 4f..8f, steps = 3) }
            SettingsAnchor("dock-style") { Text("Док", style = MaterialTheme.typography.labelLarge); Chips(DockStyle.entries, spec.dockStyle, { it.title }) { v -> set { it.copy(dockStyle = v) } } }
            SettingsAnchor("clock-style") { Text("Часы", style = MaterialTheme.typography.labelLarge); Chips(ClockStyle.entries, spec.clockStyle, { it.title }) { v -> set { it.copy(clockStyle = v) } } }
            Text("Индикатор страниц", style = MaterialTheme.typography.labelLarge); Chips(PageIndicator.entries, spec.pageIndicator, { it.title }) { v -> set { it.copy(pageIndicator = v) } }
        } }
        item(key = "tiles") { Section("Плитки", group = "tiles") {
            Chips(TileFill.entries, spec.tileFill, { it.title }) { v -> set { it.copy(tileFill = v, wallpaper = if (v == TileFill.TRANSPARENT && it.wallpaper == WallpaperStyle.SOLID) WallpaperStyle.AURORA else it.wallpaper) } }
            SwitchRow("Больше плиток (6 в ряд)", spec.tileColumns == 6) { v -> set { it.copy(tileColumns = if (v) 6 else 4) } }
            Labeled("Промежутки: ${"%.0f".format(spec.tileGapDp * 2)} px") { Slider(spec.tileGapDp, { v -> set { it.copy(tileGapDp = v) } }, valueRange = 0f..12f) }
        } }
        item(key = "motion") { Section("Движение и эффекты", group = "motion") {
            Chips(Motion.entries, spec.motion, { it.title }) { v -> set { it.copy(motion = v) } }
            Text("Наложение", style = MaterialTheme.typography.labelLarge); Chips(Overlay.entries, spec.overlay, { it.title }) { v -> set { it.copy(overlay = v) } }
            SwitchRow("Неоновое свечение текста", spec.glow) { v -> set { it.copy(glow = v) } }
            SwitchRow("3D-наклон при нажатии", spec.iconTilt) { v -> set { it.copy(iconTilt = v) } }
        } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(values: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        values.forEach { v -> FilterChip(selected = v == selected, onClick = { onPick(v) }, label = { Text(label(v)) }) }
    }
}

@Composable
private fun Labeled(label: String, content: @Composable () -> Unit) { Column(Modifier.padding(top = 6.dp)) { Text(label, style = MaterialTheme.typography.labelLarge); content() } }

@Composable
private fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, softWrap = true)
        Switch(checked, onChange)
    }
}

private const val SAMPLE = "Съешь же ещё этих мягких французских булок, да выпей чаю. 0123456789"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FontsScreen(initialTarget: String) {
    val store = LauncherApp.instance.store
    val spec by store.theme.collectAsStateCompat()
    var target by remember { mutableStateOf(initialTarget) }
    val targets = listOf("all" to "Везде", "clock" to "Часы", "heading" to "Заголовки", "body" to "Текст")
    fun apply(id: String) = store.setCustom(when (target) {
        "clock" -> spec.copy(clockFont = id); "heading" -> spec.copy(headingFont = id); "body" -> spec.copy(bodyFont = id)
        else -> spec.copy(clockFont = id, headingFont = id, bodyFont = id)
    }.copy(name = "Мой стиль", description = "Собран в редакторе"))
    val current = when (target) { "clock" -> spec.clockFont; "heading" -> spec.headingFont; else -> spec.bodyFont }
    val listState = rememberAnchoredListState(SettingsIndex.Screens.FONTS)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 40.dp)) {
        item(key = "fonts") { SettingsAnchor("fonts") {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Info("Все шрифты проверены программно: в каждом есть все 66 букв русского алфавита. Лицензия SIL OFL — в разделе «О приложении».")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { targets.forEach { (k, l) -> FilterChip(target == k, { target = k }, { Text(l) }) } }
            }
        } }
        FontCategory.entries.forEach { cat ->
            val list = FontCatalog.all.filter { it.category == cat }
            if (list.isNotEmpty()) {
                item { Text(cat.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp)) }
                items(list, key = { it.id }) { f ->
                    val fam = FontRegistry.family(f.id)
                    Column(Modifier.fillMaxWidth().clickable { apply(f.id) }.background(if (f.id == current) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent).padding(horizontal = 20.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(f.name, fontFamily = fam, fontSize = 24.sp, modifier = Modifier.weight(1f))
                            if (f.id == current) Text("✓", color = MaterialTheme.colorScheme.primary, fontSize = 20.sp)
                        }
                        Text(SAMPLE, fontFamily = fam, fontSize = 17.sp, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f))
                        Text(f.designer, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                    }
                }
            }
        }
    }
}

@Composable
private fun GesturesScreen() {
    val ctx = LocalContext.current
    val store = LauncherApp.instance.store
    val cfg by store.config.collectAsStateCompat()
    val tick = SettingsActivity.resumeTick
    val lockOn = remember(tick) { LockService.isEnabled }
    val listState = rememberAnchoredListState(SettingsIndex.Screens.GESTURES)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 40.dp)) {
        item(key = "swipe-up") { Section("Свайп вверх", group = "swipe-up", anchors = listOf("swipe-up", "gestures")) { Chips(listOf(GestureAction.DRAWER, GestureAction.NOTIFICATIONS, GestureAction.SETTINGS, GestureAction.NONE), cfg.swipeUp, { it.title }) { v -> store.update { it.copy(swipeUp = v) } } } }
        item(key = "swipe-down") { Section("Свайп вниз", group = "swipe-down") { Chips(listOf(GestureAction.NOTIFICATIONS, GestureAction.DRAWER, GestureAction.SETTINGS, GestureAction.NONE), cfg.swipeDown, { it.title }) { v -> store.update { it.copy(swipeDown = v) } } } }
        item(key = "double-tap") { Section("Двойное касание", group = "double-tap") { Chips(listOfNotNull(GestureAction.LOCK.takeUnless { BuildConfig.PLAY }, GestureAction.NOTIFICATIONS, GestureAction.SETTINGS, GestureAction.NONE), cfg.doubleTap, { it.title }) { v -> store.update { it.copy(doubleTap = v) } } } }
        if (!BuildConfig.PLAY) item(key = "lock-double-tap") { Section("Блокировка двойным касанием", group = "lock-double-tap") {
            Info(if (lockOn) "Служба включена ✓" else "Для блокировки экрана нужна служба спец. возможностей «СуперСмарт: блокировка экрана». Она ничего не читает с экрана и умеет только заблокировать телефон и открыть шторку.")
            if (Build.VERSION.SDK_INT >= 33) Info("Android 13+: если переключатель серый — откройте «О приложении» СуперСмарт → ⋮ → «Разрешить ограниченные настройки».")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { Device.openAccessibilitySettings(ctx) }) { Text("Спец. возможности") }
                OutlinedButton(onClick = { Device.openAppDetails(ctx) }) { Text("О приложении") }
            }
        } }
        item(key = "auto-keyboard") { Section("Клавиатура", group = "auto-keyboard") { SwitchRow("Открывать клавиатуру в меню приложений", cfg.autoKeyboard) { v -> store.update { it.copy(autoKeyboard = v) } } } }
    }
}

@Composable
private fun HiddenScreen() {
    val store = LauncherApp.instance.store
    val cfg by store.config.collectAsStateCompat()
    val apps by LauncherApp.instance.apps.apps.collectAsStateCompat()
    val listState = rememberAnchoredListState(SettingsIndex.Screens.HIDDEN)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 40.dp)) {
        item(key = "hidden") { SettingsAnchor("hidden") { Info("  Скрытые приложения не видны в меню, но находятся поиском.") } }
        items(apps, key = { it.key }) { a ->
            Row(Modifier.fillMaxWidth().clickable { store.update { c -> c.copy(hidden = if (a.key in c.hidden) c.hidden - a.key else c.hidden + a.key) } }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                AppIcon(a, 36.dp); Spacer(Modifier.width(14.dp))
                Text(a.label, Modifier.weight(1f)); Switch(a.key in cfg.hidden, null)
            }
        }
    }
}

@Composable
private fun IconPacksScreen() {
    val store = LauncherApp.instance.store
    val cfg by store.config.collectAsStateCompat()
    val packs = remember { LauncherApp.instance.icons.packs.installed() }
    val listState = rememberAnchoredListState(SettingsIndex.Screens.ICONS)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 40.dp)) {
        item(key = "icons") { SettingsAnchor("icons") { NavRow((if (cfg.iconPack == null) "✓  " else "") + "Системные иконки") { store.update { it.copy(iconPack = null) } } } }
        items(packs, key = { it.pkg }) { p -> NavRow((if (cfg.iconPack == p.pkg) "✓  " else "") + p.label, p.pkg) { store.update { it.copy(iconPack = p.pkg) } } }
        if (packs.isEmpty()) item { Info("  Наборы иконок не найдены. Подходят любые наборы для Nova/ADW из магазина приложений.") }
    }
}

@Composable
private fun LiveScreen() {
    val ctx = LocalContext.current
    val store = LauncherApp.instance.store
    val live = LauncherApp.instance.live
    val tick = SettingsActivity.resumeTick
    var permTick by remember { mutableIntStateOf(0) }
    val photos = remember(tick, permTick) { live.hasPhotoAccess() }
    val calendar = remember(tick, permTick) { live.hasCalendarAccess() }
    val notif = remember(tick) { androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName) }
    val photoReq = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permTick++ }
    val calReq = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permTick++ }
    val pickMany = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(30)) { uris -> if (uris.isNotEmpty()) { live.setPickedPhotos(uris); permTick++ } }
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val f = withContext(Dispatchers.IO) { copyDownscaled(ctx, uri) }
            if (f != null) store.update { it.copy(tileBackgroundUri = Uri.fromFile(f).toString() + "?t=" + System.currentTimeMillis()) }
        }
    }
    val listState = rememberAnchoredListState(SettingsIndex.Screens.LIVE)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 40.dp)) {
        item(key = "badges") { Section("Счётчики уведомлений на плитках", group = "badges", anchors = listOf("badges", "live")) {
            Info(if (notif) "Включено ✓ (хранится только число уведомлений, текст не читается и не сохраняется)" else "Необязательно. Дайте СуперСмарт доступ к уведомлениям, чтобы плитки и иконки показывали число новых.")
            Button(onClick = { Device.openNotificationAccess(ctx) }) { Text(if (notif) "Настройки доступа" else "Разрешить") }
            @Suppress("UNUSED_EXPRESSION") NotificationCounter
        } }
        item(key = "photo-tile") { Section("Плитка «Фото»", group = "photo-tile") {
            if (BuildConfig.PLAY) {
                Info(if (photos) "Выбрано фото: ${live.pickedPhotos().size} ✓ Фото не покидают телефон." else "Показывает выбранные вами фото с плавным приближением. Доступ ко всей галерее не нужен.")
                Button(onClick = { pickMany.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text(if (photos) "Выбрать другие фото" else "Выбрать фото") }
            } else {
            Info(if (photos) "Доступ к фото есть ✓ Фото не покидают телефон." else "Показывает ваши фото с плавным приближением. Разрешение спрашивается только для этой плитки.")
            if (!photos) Button(onClick = { photoReq.launch(live.photoPermissions()) }) { Text("Разрешить фото") }
            }
        } }
        item(key = "calendar-tile") { Section("Плитка «Календарь»", group = "calendar-tile") {
            Info(if (calendar) "Доступ к календарю есть ✓" else "Показывает ближайшее событие. Необязательно.")
            if (!calendar) Button(onClick = { calReq.launch(android.Manifest.permission.READ_CALENDAR) }) { Text("Разрешить календарь") }
        } }
        item(key = "live-tile-bg") { Section("Фон прозрачных плиток", anchors = listOf("live-tile-bg")) {
            Info("Для темы «Плитки: окна» можно выбрать своё фото — оно будет видно только внутри плиток и плыть с параллаксом.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("Выбрать фото") }
                OutlinedButton(onClick = { store.update { it.copy(tileBackgroundUri = null) } }) { Text("Обои темы") }
            }
        } }
    }
}

private fun copyDownscaled(ctx: android.content.Context, uri: Uri, fileName: String = "tile_bg.jpg"): File? {
    return try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0 || o.outHeight <= 0) null else {
            val target = 1600
            var s = 1
            while (maxOf(o.outWidth / (s * 2), o.outHeight / (s * 2)) >= target) s *= 2
            val bitmap = ctx.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s })
            }
            bitmap?.let {
                val file = File(ctx.filesDir, fileName)
                try {
                    file.outputStream().use { os -> it.compress(Bitmap.CompressFormat.JPEG, 90, os) }
                    file
                } finally { it.recycle() }
            }
        }
    } catch (_: Exception) { null }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DigitsScreen() {
    val ctx = LocalContext.current as ComponentActivity
    val store = LauncherApp.instance.store
    val cfg by store.config.collectAsStateCompat()
    val tick = SettingsActivity.resumeTick
    var explain by remember { mutableStateOf(false) }
    var waitingForPermission by remember { mutableStateOf(false) }
    LaunchedEffect(tick) {
        if (!waitingForPermission) return@LaunchedEffect
        waitingForPermission = false
        if (android.provider.Settings.canDrawOverlays(ctx)) store.update { it.copy(digitOverlay = true) }
    }
    val listState = rememberAnchoredListState(SettingsIndex.Screens.DIGITS)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 40.dp)) {
        item(key = "digit-overlay") { Section("Показ", group = "digit-overlay", anchors = listOf("digit-overlay", "digits")) {
            SwitchRow("Показывать цифры", cfg.digitOverlay) { on ->
                if (!on) {
                    store.update { it.copy(digitOverlay = false) }
                    return@SwitchRow
                }
                if (android.provider.Settings.canDrawOverlays(ctx)) store.update { it.copy(digitOverlay = true) }
                else explain = true
            }
            Info("Выключено, пока сами не включите. Крупные чёрные цифры рисуются поверх других приложений и обновляются каждую секунду. Касания проходят сквозь них: кнопки под цифрами нажимаются как обычно.")
            if (cfg.digitOverlay && !android.provider.Settings.canDrawOverlays(ctx)) {
                Info("Разрешение «Поверх других приложений» не выдано, поэтому цифры сейчас не видны.")
                Button(onClick = { explain = true }) { Text("Выдать разрешение") }
            }
        } }
        item(key = "digit-mode") { Section("Что показывать", group = "digit-mode") {
            Chips(DigitMode.entries, cfg.digitMode, { it.title }) { v -> store.update { it.copy(digitMode = v) } }
            Info(when (cfg.digitMode) {
                DigitMode.APP -> "Сколько это приложение на экране в текущий заход: мм:сс, после часа — ч:мм:сс. Считается, пока включена служба специальных возможностей СуперСмарта (та же, что для «Стоп-экрана»)."
                DigitMode.CLOCK -> "Текущее время, с секундами."
                DigitMode.TODAY -> "Сколько сегодня экран был включён, пока цифры включены. В полночь счётчик обнуляется."
            })
        } }
        item(key = "digit-look") { Section("Вид", anchors = listOf("digit-look")) {
            Text("Положение", style = MaterialTheme.typography.labelLarge)
            Chips(DigitAnchor.entries, cfg.digitAnchor, { it.title }) { v -> store.update { it.copy(digitAnchor = v) } }
            Labeled("Размер: ${cfg.digitSizeSp} sp") {
                Slider(cfg.digitSizeSp.toFloat(), { v -> store.update { it.copy(digitSizeSp = v.toInt()) } }, valueRange = 36f..140f)
            }
            Labeled("Непрозрачность: ${(cfg.digitAlpha * 100).toInt()}%") {
                Slider(cfg.digitAlpha, { v -> store.update { it.copy(digitAlpha = v) } }, valueRange = 0.25f..1f)
            }
            SwitchRow("Тонкая белая обводка", cfg.digitOutline) { v -> store.update { it.copy(digitOutline = v) } }
            Info("Цифры чёрные. Обводка помогает читать их на тёмном фоне.")
        } }
    }
    if (explain) AlertDialog(
        onDismissRequest = { explain = false },
        title = { Text("Цифры поверх приложений") },
        text = { Text("Чтобы показать цифры поверх других приложений, Android просит разрешение «Поверх других приложений». Без него переключатель останется выключенным. Цифры не перехватывают касания.") },
        confirmButton = {
            TextButton(onClick = {
                explain = false
                waitingForPermission = true
                val intent = android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:${ctx.packageName}"),
                )
                runCatching { ctx.startActivity(intent) }.onFailure {
                    waitingForPermission = false
                    Toast.makeText(ctx, "Не удалось открыть разрешение", Toast.LENGTH_LONG).show()
                }
            }) { Text("Открыть разрешение") }
        },
        dismissButton = { TextButton(onClick = { explain = false }) { Text("Не сейчас") } },
    )
}

@Composable
private fun SystemScreen() {
    val ctx = LocalContext.current
    val spec by LauncherApp.instance.store.theme.collectAsStateCompat()
    val scope = rememberCoroutineScope()
    val listState = rememberAnchoredListState(SettingsIndex.Screens.SYSTEM)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 40.dp)) {
        item(key = "system-font") { Section("Честно о системном шрифте", group = "system-font", anchors = listOf("system-font", "system")) {
            Info("Android не даёт обычным приложениям менять шрифт всей системы — для этого нужен root или фирменный магазин тем производителя. Поэтому СуперСмарт меняет шрифты везде, где рисует сам: часы, подписи, меню, виджеты и плитки.")
            Info("Кнопка ниже откроет экран шрифтов вашего телефона (${Device.oemName()}), если производитель его сделал; иначе — настройки экрана.")
            Button(onClick = { if (!Device.openSystemFontSettings(ctx)) Toast.makeText(ctx, "Не нашёл настройки шрифта", Toast.LENGTH_SHORT).show() }) { Text("Открыть настройки шрифта телефона") }
        } }
        item(key = "system-wallpaper") { Section("Обои темы — во всём телефоне", group = "system-wallpaper") {
            Info(if (spec.customWallpaperPath != null)
                "Можно поставить выбранное фото на рабочий стол и экран блокировки."
                else "Можно поставить нарисованные обои текущей темы «${spec.name}» на рабочий стол и экран блокировки. На Android 12+ система сама перекрасит акцентные цвета (Material You).")
            Button(enabled = spec.customWallpaperPath != null || spec.wallpaper != WallpaperStyle.SYSTEM, onClick = {
                scope.launch {
                    val dm = ctx.resources.displayMetrics
                    val ok = withContext(Dispatchers.IO) {
                        val w = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
                        val h = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
                        val bmp = spec.customWallpaperPath?.let { path ->
                            Wallpapers.loadPhoto(ctx, Uri.fromFile(File(path)), w, h)
                        } ?: if (spec.wallpaper != WallpaperStyle.SYSTEM) Wallpapers.render(spec, w, h, context = ctx) else null
                        bmp?.let {
                            try { Device.setSystemWallpaper(ctx, it) }
                            finally { if (!it.isRecycled) it.recycle() }
                        } ?: false
                    }
                    Toast.makeText(ctx, if (ok) "Обои установлены" else "Не получилось установить обои", Toast.LENGTH_SHORT).show()
                }
            }) { Text(if (spec.customWallpaperPath != null) "Установить фото на телефон" else "Установить обои темы") }
            if (spec.wallpaper == WallpaperStyle.SYSTEM && spec.customWallpaperPath == null) Info("В этой теме используются обои телефона.")
            OutlinedButton(onClick = { Device.openWallpaperPicker(ctx) }) { Text("Открыть системный выбор обоев") }
        } }
    }
}

@Composable
private fun HomeScreenSettings() {
    val launcher = LauncherApp.instance
    val store = launcher.store
    val cfg by store.config.collectAsStateCompat()
    val spec by store.theme.collectAsStateCompat()
    val installedApps by launcher.apps.apps.collectAsStateCompat()
    val own = cfg.hasOwnLayout(spec.id)
    val listState = rememberAnchoredListState(SettingsIndex.Screens.HOME)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 40.dp)) {
        item(key = "home-apps") { Section("Главный экран без меню приложений", group = "home-apps", anchors = listOf("home-apps", "home")) {
            SettingsAnchor("all-apps-on-home") {
                SwitchRow("Все приложения на главном экране", cfg.allAppsOnHome) { enabled ->
                    val keys = installedApps.filter { it.key !in cfg.hidden }.map { it.key }.distinct()
                    store.update { current ->
                        val base = current.copy(allAppsOnHome = enabled)
                        if (!enabled) base else base.editAllLayouts { layout ->
                            var next = layout
                            keys.forEach { key ->
                                next = next.appendHome(key)
                                next = next.pinTile(TileItem("t_$key", TileKind.APP, key, TileSize.SMALL))
                            }
                            next.copy(favorites = (next.favorites + keys).distinct()).normalized()
                        }
                    }
                }
                Info("Включите, чтобы убрать отдельное меню приложений и разместить установленные приложения на страницах главного экрана. В теме «Плитки» они появятся плитками; в минималистичной теме — текстовым списком. Новые приложения тоже будут добавляться автоматически.")
            }
            SettingsAnchor("sort-folders") { SortIntoFoldersButton(spec.id, installedApps) }
            val arrangeCtx = LocalContext.current
            Spacer(Modifier.height(8.dp))
            SettingsAnchor("ai-arrange") {
                Button(onClick = { arrangeCtx.startActivity(org.ivanivorontsov.launcher.ai.AiArrangeActivity.intent(arrangeCtx, spec.id)) }, modifier = Modifier.fillMaxWidth()) { Text("Расставить с ИИ") }
                Info("Опишите словами, как расставить приложения и что изменить в настройках: порядок и папки (папки — только если вы их просите), тема, анимация, сетка, иконки, док, жесты, пояса часов. Можно через тот же веб-чат, что и в клавиатуре (вход запоминается, без ключей API), или разобрать запрос прямо на телефоне. Изменения применяются только после подтверждения «было → станет».")
            }
            val undoStore = remember(arrangeCtx) { org.ivanivorontsov.launcher.ai.LayoutUndoStore(arrangeCtx) }
            SettingsAnchor("ai-undo") {
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        if (undoStore.restore(store, spec.id)) {
                            Toast.makeText(arrangeCtx, "Вернула предыдущую раскладку и настройки.", Toast.LENGTH_SHORT).show()
                        }
                    },
                    enabled = undoStore.hasAny(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Вернуть предыдущую раскладку") }
            }
            Spacer(Modifier.height(8.dp))
            SettingsAnchor("ai-repair") {
                Button(onClick = {
                    val keys = installedApps.filter { it.key !in cfg.hidden }.map { it.key }.distinct()
                    store.update { org.ivanivorontsov.launcher.core.AiLayout.enableAllAppsOnHome(it, spec.id, keys) }
                    Toast.makeText(arrangeCtx, "Все приложения снова на главном экране.", Toast.LENGTH_SHORT).show()
                }, modifier = Modifier.fillMaxWidth()) { Text("Показать все приложения на главном") }
                Info("Если после расстановки с ИИ пропали приложения, эта кнопка включит режим «все на главном» и допишет недостающие. «Вернуть предыдущую раскладку» откатывает и раскладку, и настройки (в том числе бэкап из 1.4.9).")
            }
        } }
        item(key = "today-page") { Section("Виджеты и экран «Сегодня»", group = "today-page") {
            var ask by remember { mutableStateOf(false) }
            val ctx = androidx.compose.ui.platform.LocalContext.current
            SwitchRow("Экран «Сегодня» слева от главного", cfg.todayPage) { on ->
                if (on) store.update { it.copy(todayPage = true) }
                else if (cfg.widgets.isEmpty()) store.update { it.disableTodayPage(spec.id, spec.columns, spec.rows, moveToHome = false) }
                else ask = true
            }
            Info("Виджеты Android и часы можно ставить прямо на страницы главного экрана: долгое нажатие на пустом месте → «Виджеты». Долгое нажатие на виджете — рамка: кружки меняют размер, сам виджет можно перетащить на другое место или страницу, там же «Удалить». Экран «Сегодня» можно совсем убрать.")
            if (ask) AlertDialog(onDismissRequest = { ask = false },
                title = { Text("Убрать экран «Сегодня»?") },
                text = { Text("На нём ${cfg.widgets.size} виджет(ов). Перенести их на главный экран (в конец страниц) или удалить?") },
                confirmButton = { TextButton(onClick = { ask = false; store.update { it.disableTodayPage(spec.id, spec.columns, spec.rows, moveToHome = true) } }) { Text("Перенести") } },
                dismissButton = { Row {
                    TextButton(onClick = { ask = false }) { Text("Отмена") }
                    TextButton(onClick = {
                        ask = false
                        val ids = cfg.widgets.map { it.widgetId }
                        store.update { it.disableTodayPage(spec.id, spec.columns, spec.rows, moveToHome = false) }
                        ids.forEach { id -> try { WidgetHostHolder.host(ctx).deleteAppWidgetId(id) } catch (_: Exception) {} }
                    }) { Text("Удалить") }
                } })
        } }
        item(key = "auto-add") { Section("Новые приложения", group = "auto-add") {
            SwitchRow("Добавлять новые приложения на главный экран", cfg.autoAddNew) { v -> store.update { it.copy(autoAddNew = v) } }
            Info("Только что установленное приложение встаёт в первую свободную ячейку (в «Плитках» — маленькой плиткой). Обновления, системные приложения и копии из рабочего профиля не добавляются.")
        } }
        item(key = "page-effects") { Section("Перелистывание страниц", group = "page-effects") {
            val cur = cfg.pageEffectFor(spec.id, spec.layout)
            PagePreview(cur, Modifier.fillMaxWidth().height(150.dp).padding(bottom = 8.dp))
            Chips(org.ivanivorontsov.launcher.core.PageEffect.entries, cur, { it.title }) { v -> store.update { it.copy(pageEffects = it.pageEffects + (spec.id to v)) } }
            Info("Эффект хранится отдельно для каждой темы (сейчас — «${spec.name}»). Если в системе отключена анимация, страницы листаются без эффекта. «Цилиндр» сворачивает страницы на объёмный барабан: в покое экран ровный, при листании края уходят вглубь, а соседняя страница видна с обратной стороны.")
        } }
        item(key = "multi-finger") { Section("Перетаскивание", group = "multi-finger") {
            SwitchRow("Перетаскивание двумя или тремя пальцами", cfg.multiFingerDrag) { v -> store.update { it.copy(multiFingerDrag = v) } }
            Info("Коснитесь иконки двумя или тремя пальцами — она сразу поднимется без долгого нажатия. Тяните: иконки расступаются и встают по сетке.")
            Info("Долгое нажатие поднимает иконку — тяните её: остальные иконки расступаются. Отпустите на другой иконке, чтобы сделать папку; у края экрана страница перелистнётся сама. Сверху появятся «Удалить с экрана», «О приложении» и «Удалить приложение».")
            Info("Из меню приложений можно вытащить иконку прямо на главный экран. В «Плитках» плитки двигаются так же, а размер меняется кнопкой в углу плитки.")
            Info(if (own) "У темы «${spec.name}» своя расстановка — у каждой темы она хранится отдельно." else "Тема «${spec.name}» пока использует общую расстановку. Как только вы что-то передвинете, у неё появится своя.")
            if (own) OutlinedButton(onClick = { store.update { it.resetLayout(spec.id) } }) { Text("Сбросить расстановку этой темы") }
        } }
        item(key = "home-anim") { Section("Анимации «Домой» и «Назад»", group = "home-anim") {
            Info("Работают и с жестами, и с кнопками навигации. «Домой» — свайп вверх от нижнего края или кнопка ○, «Назад» — свайп от края экрана или кнопка ◁.")
            Text("Домой (сворачивание приложения)", style = MaterialTheme.typography.titleSmall)
            Chips(org.ivanivorontsov.launcher.core.HomeAnim.entries, cfg.homeAnim, { it.title }) { v -> store.update { it.copy(homeAnim = v, returnAnimation = true) } }
            Text("Назад", style = MaterialTheme.typography.titleSmall)
            Chips(org.ivanivorontsov.launcher.core.BackAnim.entries, cfg.backAnim, { it.title }) { v -> store.update { it.copy(backAnim = v, returnAnimation = true) } }
            Text("Эффект на значке после возврата домой", style = MaterialTheme.typography.titleSmall)
            Chips(org.ivanivorontsov.launcher.core.IconFx.entries, cfg.homeIconFx, { it.title }) { v -> store.update { it.copy(homeIconFx = v) } }
            Info("Играет на значке закрытого приложения (или на его папке) сразу после того, как телефон свернул приложение. На realme/ColorOS жест «Домой» всегда рисует системное сворачивание — этот эффект доигрывает после него.")
            ReturnPreview(cfg.homeAnim, cfg.returnDurationMs, Modifier.padding(top = 8.dp))
            Labeled("Длительность: ${"%.2f".format(cfg.returnDurationMs / 1000f)} с (меньше — быстрее)") {
                Slider(cfg.returnDurationMs.toFloat(), { v -> store.update { it.copy(returnDurationMs = ((v / 10).toInt() * 10).coerceIn(150, 1000)) } }, valueRange = 150f..1000f)
            }
            Text("Скорость анимаций интерфейса", style = MaterialTheme.typography.titleSmall)
            Chips(listOf(0, 1), cfg.uiAnimPace.coerceIn(0, 1), { listOf("Быстро", "Обычно")[it] }) { v -> store.update { it.copy(uiAnimPace = v) } }
            Info("«Быстро» (по умолчанию): открытие папки, меню, появление после разблокировки, список приложений и доводка страницы после свайпа укладываются примерно в 0,2–0,3 с. «Обычно» — скорость как в 1.4.28. Сами эффекты перелистывания не меняются, а системная настройка «Длительность анимации» по-прежнему учитывается.")
            Text("Ускорить возврат жестом «Домой»", style = MaterialTheme.typography.titleSmall)
            Chips(listOf(0, 1, 2), cfg.gestureReturnSpeed.coerceIn(0, 2), { listOf("Обычная", "Быстрая", "Очень быстрая")[it] }) { v -> store.update { it.copy(gestureReturnSpeed = v) } }
            Info("Только для жеста и кнопки «Домой»; «Обычная» — как было. Быстрая — анимация лаунчера в 1,7 раза короче, очень быстрая — почти в 3 раза, и без ожидания системы перед стартом. Само системное сворачивание окна рисует realme UI — его скорость меняется в Настройках → Для разработчиков → «Длительность анимации перехода».")
            Info("Оптимизация после обновления: " + org.ivanivorontsov.launcher.data.UpdateWarmUp.status + ". Без компьютера Android компилирует профиль сам — обычно ночью на зарядке; до этого первые минуты возможны микрорывки.")
            Info("realme 15 5G (экран 144 Гц): для самых плавных кадров включите в Настройках телефона → Экран → Частота обновления «Высокая», а здесь, в разделе экрана, — «Максимальная частота». Если хочется ещё мягче — «Пружина» и длительность 0,4 с; быстрее всего — 0,15–0,2 с.")
        } }
        item(key = "clock-zones") { Section("Часы: часовые пояса", group = "clock-zones") {
            Info("Сколько времён показывать в виджете часов. Первое — главное, остальные — строкой под ним.")
            Chips(listOf(1, 2, 3), cfg.clockZoneCount.coerceIn(1, 3), { "$it" }) { v -> store.update { it.copy(clockZoneCount = v) } }
            var editing by remember { mutableIntStateOf(-1) }
            (0 until cfg.clockZoneCount.coerceIn(1, 3)).forEach { i ->
                val z = cfg.zone(i)
                NavRow("Время ${i + 1}: " + zoneCaption(z), (if (z.zoneId.isBlank()) "Текущий пояс телефона" else z.zoneId) + " · " + utcOffset(System.currentTimeMillis(), z) + " — нажмите, чтобы изменить") { editing = i }
            }
            if (editing >= 0) ZoneDialog(cfg.zone(editing), onDismiss = { editing = -1 }) { nz ->
                val i = editing
                store.update { c -> val l = (0 until maxOf(3, c.clockZones.size)).map { c.zone(it) }.toMutableList(); l[i] = nz; c.copy(clockZones = l) }
                editing = -1
            }
        } }
        item(key = "frame-meter") { Section("Диагностика фризов", group = "frame-meter") {
            Info("Включите «Счётчик кадров», сверните тяжёлое приложение домой 5–10 раз и нажмите «Скопировать отчёт» — пришлите текст разработчику. Переключатели ниже по одному отключают подозреваемых: включайте по одному и сравнивайте, пропал ли фриз.")
            SwitchRow("Счётчик кадров после возврата домой", cfg.frameMeter) { v -> store.update { it.copy(frameMeter = v) } }
            SwitchRow("Упрощённый дом: без обоев (сплошной фон)", cfg.diagNoWallpaper) { v -> store.update { it.copy(diagNoWallpaper = v) } }
            SwitchRow("Упрощённый дом: без размытия", cfg.diagNoBlur) { v -> store.update { it.copy(diagNoBlur = v) } }
            SwitchRow("Упрощённый дом: без живых плиток", cfg.diagNoLive) { v -> store.update { it.copy(diagNoLive = v) } }
            SwitchRow("Упрощённый дом: без виджетов", cfg.diagNoWidgets) { v -> store.update { it.copy(diagNoWidgets = v) } }
            SwitchRow("Упрощённый дом: без анимаций возврата", cfg.diagNoAnim) { v -> store.update { it.copy(diagNoAnim = v) } }
            SwitchRow("Старый слой страницы при перелистывании (как в 1.4.26)", cfg.diagLegacyPageLayer) { v -> store.update { it.copy(diagLegacyPageLayer = v) } }
            val ctx = androidx.compose.ui.platform.LocalContext.current
            OutlinedButton(onClick = {
                val extra = "Настройки: home=${cfg.homeAnim} back=${cfg.backAnim} длит=${cfg.returnDurationMs} эффект=${cfg.homeIconFx} тема=${spec.id} обои=${spec.wallpaper} блюр=${spec.blur} " +
                    "диаг: обои=${cfg.diagNoWallpaper} блюр=${cfg.diagNoBlur} плитки=${cfg.diagNoLive} виджеты=${cfg.diagNoWidgets} аним=${cfg.diagNoAnim} слой=${cfg.diagLegacyPageLayer}"
                val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("СуперСмарт отчёт", org.ivanivorontsov.launcher.JankMonitor.report(extra)))
                android.widget.Toast.makeText(ctx, "Отчёт скопирован", android.widget.Toast.LENGTH_SHORT).show()
            }) { Text("Скопировать отчёт") }
        } }
        item(key = "unlock-anim") { Section("Анимация при разблокировке", group = "unlock-anim") {
            Chips(org.ivanivorontsov.launcher.core.UnlockAnim.entries, cfg.unlockAnim, { it.title }) { v -> store.update { it.copy(unlockAnim = v) } }
            UnlockPreview(cfg.unlockAnim, Modifier.padding(top = 8.dp))
        } }
        item(key = "auto-rotate") { Section("Поворот экрана", group = "auto-rotate") {
            SwitchRow("Автоповорот лаунчера", cfg.autoRotate) { v -> store.update { it.copy(autoRotate = v) } }
            Info("Выключено — главный экран всегда вертикальный. Включено — следует системному автоповороту. В альбомной ориентации домашние страницы листаются вниз и вверх, как на планшете; шторка уведомлений и меню приложений открываются свайпом от верхнего или нижнего края, чтобы не пересекаться с листанием страниц.")
        } }
        item(key = "return-icon") { Section("Возврат на главный экран", group = "return-icon") {
            SwitchRow("Анимация «приложение сворачивается в иконку»", cfg.returnAnimation) { v -> store.update { it.copy(returnAnimation = v) } }
            SwitchRow("Своя анимация приземления в иконку (рекомендуется для realme/ColorOS)", cfg.ownLanding) { v -> store.update { it.copy(ownLanding = v, returnAnimation = if (v) true else it.returnAnimation) } }
            SwitchRow("Жест «домой» прилетает в иконку (Android 11+)", cfg.gestureContract) { v -> store.update { it.copy(gestureContract = v) } }
            Info("Окно чужого приложения сторонний лаунчер анимировать не может — это делает система. СуперСмарт сообщает системе, где лежит иконка (так же, как Lawnchair), и сам дорисовывает «сворачивание» карточки в иконку. На части прошивок (в том числе ColorOS / realme UI) система этот сигнал игнорирует — тогда работает только анимация СуперСмарта.")
            Info("realme UI / ColorOS с жестами: примерно секунду после жеста «Домой» система показывает только обои — так у всех сторонних лаунчеров (Nova, Lawnchair, Niagara, Smart Launcher), это не исправить без root. СуперСмарт начинает «сворачивание» ровно в момент, когда система его показала. С кнопочной навигацией задержки нет.")
        } }
    }
}

@Composable
private fun SortIntoFoldersButton(themeId: String, installedApps: List<AppInfo>) {
    val store = LauncherApp.instance.store
    val ctx = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    val finance = remember { HomeCategories.platformFinanceCategory() }
    Button(onClick = { confirm = true }, modifier = Modifier.padding(top = 8.dp)) { Text("Разложить по папкам") }
    Info("Автоматически по категориям. Док не меняется. Уже созданные папки остаются; если папка с таким названием уже есть на главном экране, приложения добавятся в неё.")
    if (!confirm) return
    AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Разложить по папкам?") },
        text = {
            Text("Свободные иконки главного экрана будут собраны в папки: Игры, Музыка, Видео, Фото, Общение, Новости, Карты, Продуктивность, Специальные возможности, Финансы и «Прочее». Док, плитки и ваши папки не разбираются. Одно приложение в категории останется иконкой.")
        },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                val byKey = installedApps.associateBy { it.key }
                var changed = false
                store.update { current ->
                    val cur = current.layoutFor(themeId)
                    val next = cur.groupHomeIntoFolders { key ->
                        val app = byKey[key]
                        if (app == null) HomeCategories.OTHER
                        else HomeCategories.folderName(app.pkg, app.originalLabel.ifEmpty { app.label }, app.androidCategory, finance)
                    }
                    changed = next != cur
                    if (!changed) current else current.copy(layouts = current.layouts + (themeId to next), lastEdited = themeId)
                }
                Toast.makeText(ctx, if (changed) "Готово: приложения разложены по папкам" else "На главном экране нечего собирать в папки", Toast.LENGTH_SHORT).show()
            }) { Text("Разложить") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Отмена") } },
    )
}

@Composable
private fun SmoothScreen() {
    val ctx = LocalContext.current as ComponentActivity
    val store = LauncherApp.instance.store
    val cfg by store.config.collectAsStateCompat()
    val tick = SettingsActivity.resumeTick
    val maxHz = remember { Device.maxRefreshRate(ctx.window).toInt() }
    val ignoring = remember(tick) { Device.isIgnoringBatteryOptimizations(ctx) }
    val anim = remember(tick) { Device.animationsEnabled() }
    val listState = rememberAnchoredListState(SettingsIndex.Screens.SMOOTH)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 40.dp)) {
        item(key = "refresh-rate") { Section("Частота экрана", group = "refresh-rate", anchors = listOf("refresh-rate", "smooth")) {
            val activeHz = remember(tick) { Device.activeRefreshRate(ctx.window) }
            var taps by remember { mutableIntStateOf(0) }
            Text(
                "Сейчас ${if (activeHz > 1f) "%.0f".format(activeHz) else "—"} Гц",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.clickable {
                    taps++
                    val now = Device.activeRefreshRate(ctx.window)
                    val line = "UyutHz: active ${"%.1f".format(now)}Hz"
                    android.util.Log.i("UyutHz", line)
                    if (taps >= 5) {
                        taps = 0
                        Toast.makeText(ctx, "Частота окна: ${"%.1f".format(now)} Гц (лог UyutHz)", Toast.LENGTH_LONG).show()
                    }
                },
            )
            SwitchRow("Максимальная частота (до $maxHz Гц)", cfg.highRefreshRate) { v -> store.update { it.copy(highRefreshRate = v) } }
            Info("Все анимации считаются по времени, а не по кадрам: на 60, 90, 120 и 144 Гц они одинаковые по длительности, просто плавнее. СуперСмарт просит самый высокий режим для текущего разрешения и не меняет разрешение.")
            Info("realme и ColorOS часто держат сторонние приложения на 60 Гц, даже если экран умеет 144. Если жест «Домой» всё равно дёргается: Настройки телефона → Экран → Частота обновления → высокая частота для приложений — добавьте СуперСмарт. Фактический режим пишется в logcat, тег UyutHz. Пять нажатий на строку «Сейчас» показывают его тостом.")
        } }
        item(key = "smooth-anim") { Section("Анимации", anchors = listOf("smooth-anim")) { Info(if (anim) "Системные анимации включены ✓" else "В настройках телефона отключены анимации — СуперСмарт работает без анимаций и не тратит на них энергию.") } }
        item(key = "background") { Section("Фоновая работа", group = "background") {
            Info(if (ignoring) "СуперСмарт исключён из оптимизации батареи ✓" else "Чтобы система не выгружала лаунчер (и он не «перезапускался» при возврате домой), исключите его из оптимизации батареи.")
            if (!ignoring && !BuildConfig.PLAY) Button(onClick = { Device.requestIgnoreBatteryOptimizations(ctx) }) { Text("Не выгружать СуперСмарт") }
            if (Device.oem == Device.Oem.REALME_OPPO_ONEPLUS) {
                Button(onClick = {
                    val tries = listOf(
                        android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", ctx.packageName, null)),
                    )
                    for (i in tries) { if (runCatching { ctx.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) break }
                }) { Text("Открыть настройки приложения (батарея, автозапуск)") }
                Info("realme / ColorOS: дополнительно откройте «Настройки → Приложения → СуперСмарт → Использование батареи» и разрешите фоновую активность; в «Недавних» потяните карточку СуперСмарта вниз, чтобы закрепить её замком.")
                Info("На realme UI системная анимация сторонних лаунчеров может начинаться с задержкой или идти на 60 Гц. Добавьте СуперСмарт в список приложений с высокой частотой обновления (Экран → Частота обновления). СуперСмарт дополнительно рисует собственную анимацию после системного перехода.")
            }
            if (Device.oem == Device.Oem.XIAOMI) Info("Xiaomi: «Безопасность → Приложения → СуперСмарт → Автозапуск» и «Контроль активности → Нет ограничений».")
            if (Device.oem == Device.Oem.SAMSUNG) Info("Samsung: «Батарея → Ограничения фонового использования → Никогда не переводить в спящий режим» → добавьте СуперСмарт.")
            if (Device.oem == Device.Oem.HUAWEI_HONOR) Info("Huawei/Honor: «Батарея → Запуск приложений → СуперСмарт → Управлять вручную» и включите все переключатели.")
            OutlinedButton(onClick = { Device.openAppDetails(ctx) }) { Text("О приложении СуперСмарт") }
        } }
    }
}

@Composable
private fun AboutScreen(openLicenses: () -> Unit) {
    val ctx = LocalContext.current
    var showOfl by remember { mutableStateOf(false) }
    val ofl = remember { try { ctx.assets.open("licenses/OFL-1.1.txt").bufferedReader().readText() } catch (_: Exception) { "" } }
    val listState = rememberAnchoredListState(SettingsIndex.Screens.ABOUT)
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 40.dp)) {
        item(key = "about-version") { SettingsAnchor("about", "about-version") {
            Text("СуперСмарт ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleLarge)
            Info("Без интернета (нет разрешения INTERNET), без рекламы и трекеров. Все данные — на телефоне.")
            Info("Идеи взяты из лучших лаунчеров: быстрый поиск и плавность Kvaesitso и Olauncher, алфавит-«волна» Niagara, формы иконок и шрифты Lawnchair, живые плитки SquareHome. Чужие логотипы, значки, обои и фирменные шрифты не используются.")
            Info(org.ivanivorontsov.launcher.core.Legal.DISCLAIMER)
            Button(onClick = openLicenses, modifier = Modifier.padding(top = 12.dp)) { Text("Лицензии шрифтов и библиотек") }
            Text("Шрифты", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
            Info("Все шрифты распространяются по лицензии SIL Open Font License 1.1. Шрифты с «зарезервированным именем» включены без изменений; остальные сокращены до латиницы и кириллицы (это разрешено лицензией).")
        } }
        items(FontCatalog.all, key = { it.id }) { f ->
            Column(Modifier.padding(vertical = 6.dp)) {
                Text(f.name + "  —  " + f.designer, fontFamily = FontRegistry.family(f.id), fontSize = 17.sp)
                Text(f.copyright.ifEmpty { "SIL OFL 1.1" } + (if (f.unmodified) "  ·  без изменений" else "  ·  подмножество: латиница + кириллица"), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
        }
        item(key = "about-ofl") {
            OutlinedButton(onClick = { showOfl = !showOfl }, modifier = Modifier.padding(top = 12.dp)) { Text(if (showOfl) "Скрыть текст лицензии" else "Текст лицензии SIL OFL 1.1") }
            if (showOfl) Text(ofl, fontSize = 11.sp, lineHeight = 14.sp, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(24.dp).navigationBarsPadding())
        }
    }
    @Suppress("UNUSED_EXPRESSION") FontWeight
}

@Composable
internal fun ZoneDialog(cur: org.ivanivorontsov.launcher.core.ClockZone, onDismiss: () -> Unit, onPick: (org.ivanivorontsov.launcher.core.ClockZone) -> Unit) {
    var q by remember { mutableStateOf("") }
    var label by remember { mutableStateOf(cur.label) }
    var zone by remember { mutableStateOf(cur.zoneId) }
    val found = remember(q) { Cities.search(q) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Часовой пояс") },
        text = { Column {
            androidx.compose.material3.OutlinedTextField(q, { q = it }, label = { Text("Поиск города") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            LazyColumn(Modifier.fillMaxWidth().height(260.dp)) {
                item { Text("Текущий пояс телефона", Modifier.fillMaxWidth().clickable { zone = ""; label = "" }.padding(vertical = 10.dp),
                    fontWeight = if (zone.isBlank()) FontWeight.Bold else FontWeight.Normal) }
                items(found, key = { it.first }) { (city, z) ->
                    val sel = zone == z && (label.isBlank() || label == city)
                    Text(city + "  ·  " + utcOffset(System.currentTimeMillis(), org.ivanivorontsov.launcher.core.ClockZone(z)),
                        Modifier.fillMaxWidth().clickable { zone = z; label = city }.padding(vertical = 10.dp),
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal, color = if (sel) MaterialTheme.colorScheme.primary else Color.Unspecified)
                }
            }
            androidx.compose.material3.OutlinedTextField(label, { label = it.take(24) }, label = { Text("Подпись (город)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        } },
        confirmButton = { TextButton(onClick = { onPick(org.ivanivorontsov.launcher.core.ClockZone(zone, label.trim())) }) { Text("Готово") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } })
}
