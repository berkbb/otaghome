package com.berkbb.otaghome

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SHEET_SHAPE = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp)

private enum class SettingsPage {
    MAIN, BACKGROUND, PRESETS, DEVICE_IMAGES, COLORS, WEATHER,
    DISPLAY, TOP_BAR, PIN_LOCK, APPS, CATEGORIES, BACKUP
}

/**
 * Side panel opened by the gear, like Google TV's quick settings: the launcher's theme, background,
 * colours, which system apps it lists and the tabs' order, then shortcuts into the system's language, network and full settings screens.
 * Back on subpages returns to the row that opened them.
 */
@Composable
internal fun SettingsPanel(
    themeMode: ThemeMode,
    background: BackgroundSpec,
    bgRotation: PresetRotation,
    onCycleBgRotation: () -> Unit,
    network: NetworkStatus,
    customColors: Map<ColorRole, Int>,
    onColorChange: (ColorRole, Int?) -> Unit,
    onResetColors: () -> Unit,
    systemApps: SystemAppsMode,
    favoritesSort: SortMode,
    appsSort: SortMode,
    onToggleTheme: () -> Unit,
    onBackgroundChange: (BackgroundSpec) -> Unit,
    onCycleSystemApps: () -> Unit,
    onCycleFavoritesSort: () -> Unit,
    onCycleAppsSort: () -> Unit,
    veil: VeilLevel,
    onCycleVeil: () -> Unit,
    noticeSeconds: Int,
    onNoticeSecondsChange: (Int) -> Unit,
    weatherSettings: WeatherSettings,
    onWeatherEnabled: (Boolean) -> Unit,
    onWeatherPlace: (Place?) -> Unit,
    onWeatherConsent: (Boolean) -> Unit,
    onCycleWeatherInterval: () -> Unit,
    searchCities: suspend (String, String) -> List<Place>?,
    /** Opens straight on the weather page, as "Pick a city" in the consent dialog does. */
    openOnWeather: Boolean = false,
    viewModel: LauncherViewModel,
    /** Shows the full-screen ring inside the panel while a change redraws the screen. */
    busy: Boolean,
    onBackupRestored: () -> Unit,
    onResetAll: () -> Unit,
    onClose: () -> Unit
) {
    val palette = LocalPalette.current
    var page by remember { mutableStateOf(if (openOnWeather) SettingsPage.WEATHER else SettingsPage.MAIN) }
    var showAbout by remember { mutableStateOf(false) }
    val firstRowFocus = remember { FocusRequester() }
    // Back from a page lands on the row that opened it, not on the first row of the settings
    val openerFocus = remember { SettingsPage.entries.associateWith { FocusRequester() } }
    var returnFrom by remember { mutableStateOf<SettingsPage?>(null) }
    fun open(target: SettingsPage) = openerFocus.getValue(target)

    Dialog(
        // Back steps out one page at a time: leaf → parent page → settings → closed
        onDismissRequest = {
            page = when (page) {
                SettingsPage.PRESETS -> SettingsPage.BACKGROUND
                SettingsPage.DEVICE_IMAGES -> SettingsPage.BACKGROUND.also { returnFrom = page }
                SettingsPage.TOP_BAR, SettingsPage.PIN_LOCK -> SettingsPage.DISPLAY.also { returnFrom = page }
                SettingsPage.CATEGORIES -> SettingsPage.APPS.also { returnFrom = page }
                SettingsPage.BACKGROUND, SettingsPage.COLORS, SettingsPage.WEATHER,
                SettingsPage.DISPLAY, SettingsPage.APPS, SettingsPage.BACKUP -> SettingsPage.MAIN.also { returnFrom = page }
                SettingsPage.MAIN -> SettingsPage.MAIN.also { onClose() }
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        LaunchedEffect(page) {
            val restoreParent = page == SettingsPage.MAIN || page == SettingsPage.BACKGROUND ||
                page == SettingsPage.DISPLAY || page == SettingsPage.APPS
            val target = returnFrom?.takeIf { restoreParent }?.let(::open) ?: firstRowFocus
            returnFrom = null
            runCatching { target.requestFocus() }
        }
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
            val panel = Modifier
                .fillMaxHeight()
                .width(400.dp)
                // A soft shadow along the panel's edge lifts it off the screen behind; M3 side sheets
                // round the corners that face the screen
                .shadow(16.dp, SHEET_SHAPE)
                .clip(SHEET_SHAPE)
                .background(palette.background)
            if (page == SettingsPage.PRESETS) {
                // A lazy grid draws only the pictures on screen, however many there are
                Column(modifier = panel.padding(horizontal = 24.dp, vertical = 32.dp)) {
                    PanelTitle(stringResource(R.string.bg_presets))
                    Spacer(modifier = Modifier.height(20.dp))
                    PresetsGrid(background, firstRowFocus, onBackgroundChange)
                }
                return@Box
            }
            if (page == SettingsPage.DEVICE_IMAGES) {
                Column(modifier = panel.padding(horizontal = 24.dp, vertical = 32.dp)) {
                    PanelTitle(stringResource(R.string.bg_device_images_title))
                    Spacer(modifier = Modifier.height(16.dp))
                    DeviceImagesPage(
                        selectedUri = (background as? BackgroundSpec.Image)?.uri,
                        firstFocus = firstRowFocus,
                        onPickUri = { uri -> onBackgroundChange(BackgroundSpec.Image(uri)) }
                    )
                }
                return@Box
            }
            if (showAbout) AboutWindow(viewModel = viewModel, noticeSeconds = noticeSeconds, onClose = { showAbout = false })
            Column(
                modifier = panel
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PanelTitle(
                    stringResource(
                        when (page) {
                            SettingsPage.BACKGROUND -> R.string.settings_background
                            SettingsPage.COLORS -> R.string.settings_colors
                            SettingsPage.WEATHER -> R.string.settings_weather
                            SettingsPage.DISPLAY -> R.string.settings_display
                            SettingsPage.TOP_BAR -> R.string.settings_top_bar
                            SettingsPage.PIN_LOCK -> R.string.settings_pin_lock
                            SettingsPage.APPS -> R.string.settings_apps
                            SettingsPage.CATEGORIES -> R.string.settings_categories
                            SettingsPage.BACKUP -> R.string.settings_backup
                            else -> R.string.settings_title
                        }
                    )
                )
                Spacer(modifier = Modifier.height(12.dp))
                when (page) {
                    SettingsPage.MAIN -> {
                        MainPage(themeMode, background, firstRowFocus, open(SettingsPage.BACKGROUND), onToggleTheme) {
                            page = SettingsPage.BACKGROUND
                        }
                        SettingsRow(
                            iconRes = R.drawable.ic_palette,
                            title = stringResource(R.string.settings_colors),
                            value = stringResource(if (customColors.isEmpty()) R.string.btn_default else R.string.colors_customised),
                            modifier = Modifier.focusRequester(open(SettingsPage.COLORS)),
                            onClick = { page = SettingsPage.COLORS }
                        )
                        SettingsRow(
                            iconRes = R.drawable.ic_view_module,
                            title = stringResource(R.string.settings_display),
                            value = null,
                            modifier = Modifier.focusRequester(open(SettingsPage.DISPLAY)),
                            onClick = { page = SettingsPage.DISPLAY }
                        )
                        SettingsRow(
                            iconRes = R.drawable.ic_apps,
                            title = stringResource(R.string.settings_apps),
                            value = null,
                            modifier = Modifier.focusRequester(open(SettingsPage.APPS)),
                            onClick = { page = SettingsPage.APPS }
                        )
                        SettingsRow(
                            iconRes = R.drawable.ic_w_partly,
                            title = stringResource(R.string.settings_weather),
                            value = stringResource(if (weatherSettings.enabled) R.string.state_on else R.string.state_off),
                            modifier = Modifier.focusRequester(open(SettingsPage.WEATHER)),
                            onClick = { page = SettingsPage.WEATHER }
                        )
                        SettingsRow(
                            iconRes = R.drawable.ic_backup,
                            title = stringResource(R.string.settings_backup),
                            value = null,
                            modifier = Modifier.focusRequester(open(SettingsPage.BACKUP)),
                            onClick = { page = SettingsPage.BACKUP }
                        )
                        SystemRows(network)
                        SettingsRow(
                            iconRes = R.drawable.ic_info,
                            title = stringResource(R.string.settings_about),
                            value = "v${BuildConfig.VERSION_NAME}",
                            onClick = { showAbout = true }
                        )
                    }
                    SettingsPage.BACKGROUND -> BackgroundPage(
                        background = background,
                        bgRotation = bgRotation,
                        onCycleBgRotation = onCycleBgRotation,
                        veil = veil,
                        onCycleVeil = onCycleVeil,
                        firstRowFocus = firstRowFocus,
                        chooseImageFocus = open(SettingsPage.DEVICE_IMAGES),
                        onBackgroundChange = onBackgroundChange,
                        onOpenPresets = { page = SettingsPage.PRESETS },
                        onOpenDeviceImages = { page = SettingsPage.DEVICE_IMAGES }
                    )
                    SettingsPage.COLORS -> ColorsPage(customColors, firstRowFocus, onColorChange, onResetColors)
                    SettingsPage.WEATHER -> WeatherPage(
                        settings = weatherSettings,
                        firstRowFocus = firstRowFocus,
                        onEnabledChange = onWeatherEnabled,
                        onPlaceChange = onWeatherPlace,
                        onConsentChange = onWeatherConsent,
                        onCycleInterval = onCycleWeatherInterval,
                        onCycleUnit = viewModel::cycleTempUnit,
                        search = searchCities
                    )
                    SettingsPage.DISPLAY -> DisplayPage(
                        viewModel = viewModel,
                        noticeSeconds = noticeSeconds,
                        onNoticeSecondsChange = onNoticeSecondsChange,
                        firstRowFocus = firstRowFocus,
                        topBarFocus = open(SettingsPage.TOP_BAR),
                        pinLockFocus = open(SettingsPage.PIN_LOCK),
                        onOpenTopBar = { page = SettingsPage.TOP_BAR },
                        onOpenPinLock = { page = SettingsPage.PIN_LOCK }
                    )
                    SettingsPage.TOP_BAR -> TopBarPage(viewModel, firstRowFocus)
                    SettingsPage.PIN_LOCK -> PinLockPage(viewModel, firstRowFocus)
                    SettingsPage.APPS -> AppsPage(
                        viewModel = viewModel,
                        systemApps = systemApps,
                        favoritesSort = favoritesSort,
                        appsSort = appsSort,
                        onCycleSystemApps = onCycleSystemApps,
                        onCycleFavoritesSort = onCycleFavoritesSort,
                        onCycleAppsSort = onCycleAppsSort,
                        firstRowFocus = firstRowFocus,
                        categoriesFocus = open(SettingsPage.CATEGORIES),
                        onOpenCategories = { page = SettingsPage.CATEGORIES }
                    )
                    SettingsPage.CATEGORIES -> CategoriesPage(viewModel, firstRowFocus)
                    SettingsPage.BACKUP -> BackupPage(viewModel, firstRowFocus, onBackupRestored, onResetAll)
                    SettingsPage.PRESETS, SettingsPage.DEVICE_IMAGES -> Unit
                }
            }
            BusyOverlay(visible = busy)
        }
    }
}

@Composable
private fun PanelTitle(text: String) {
    val palette = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .width(6.dp)
                .height(28.dp)
                .background(palette.accent, RoundedCornerShape(3.dp))
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(text = text, color = palette.textPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun MainPage(
    themeMode: ThemeMode,
    background: BackgroundSpec,
    firstRowFocus: FocusRequester,
    backgroundFocus: FocusRequester,
    onToggleTheme: () -> Unit,
    onOpenBackground: () -> Unit
) {
    val palette = LocalPalette.current

    SettingsRow(
        iconRes = if (palette.isDark) R.drawable.ic_dark_mode else R.drawable.ic_light_mode,
        title = stringResource(R.string.settings_theme),
        value = stringResource(themeMode.labelRes),
        modifier = Modifier.focusRequester(firstRowFocus),
        onClick = onToggleTheme
    )
    SettingsRow(
        iconRes = R.drawable.ic_wallpaper,
        title = stringResource(R.string.settings_background),
        value = backgroundLabel(background),
        modifier = Modifier.focusRequester(backgroundFocus),
        onClick = onOpenBackground
    )
}

/** How the home screen looks and opens: clock, cards, top bar buttons, PIN lock, shortcuts and auto-updates. */
@Composable
private fun DisplayPage(
    viewModel: LauncherViewModel,
    noticeSeconds: Int,
    onNoticeSecondsChange: (Int) -> Unit,
    firstRowFocus: FocusRequester,
    topBarFocus: FocusRequester,
    pinLockFocus: FocusRequester,
    onOpenTopBar: () -> Unit,
    onOpenPinLock: () -> Unit
) {
    val display by viewModel.display.collectAsState()
    val lock by viewModel.lockSettings.collectAsState()
    var pickNoticeSeconds by remember { mutableStateOf(false) }
    val busy = LocalBusy.current
    val visibleTopBar = listOf(display.showSearch, display.showVoiceSearch, display.showInputs, display.showNetwork).count { it }
    SettingsRow(
        iconRes = R.drawable.ic_timer,
        title = stringResource(R.string.settings_clock_format),
        value = stringResource(display.clockFormat.labelRes),
        modifier = Modifier.focusRequester(firstRowFocus),
        onClick = viewModel::cycleClockFormat
    )
    SettingsRow(
        iconRes = R.drawable.ic_view_module,
        title = stringResource(R.string.settings_card_size),
        value = stringResource(display.cardSize.labelRes),
        // The grid is laid out again; the ring covers it
        onClick = { busy(); viewModel.cycleCardSize() }
    )
    SettingsRow(
        iconRes = R.drawable.ic_layers,
        title = stringResource(R.string.settings_card_opacity),
        value = stringResource(display.cardOpacity.labelRes),
        onClick = viewModel::cycleCardOpacity
    )
    SettingsRow(
        iconRes = if (display.showNames) R.drawable.ic_visibility else R.drawable.ic_visibility_off,
        title = stringResource(R.string.settings_show_names),
        value = stringResource(if (display.showNames) R.string.state_on else R.string.state_off),
        onClick = viewModel::toggleShowNames
    )
    SettingsRow(
        iconRes = R.drawable.ic_apps,
        title = stringResource(R.string.settings_start_tab),
        value = stringResource(display.startTab.labelRes),
        onClick = viewModel::cycleStartTab
    )
    SettingsRow(
        iconRes = R.drawable.ic_view_module,
        title = stringResource(R.string.settings_top_bar),
        value = stringResource(R.string.top_bar_visible_count, visibleTopBar, 4),
        modifier = Modifier.focusRequester(topBarFocus),
        onClick = onOpenTopBar
    )
    SettingsRow(
        iconRes = R.drawable.ic_apps,
        title = stringResource(R.string.settings_number_shortcuts),
        value = stringResource(if (display.numberShortcuts) R.string.state_on else R.string.state_off),
        onClick = viewModel::toggleNumberShortcuts
    )
    HomeOverrideRow()
    MediaControlsRow(viewModel)
    SettingsRow(
        iconRes = if (lock.hasPin) R.drawable.ic_lock else R.drawable.ic_lock_open,
        title = stringResource(R.string.settings_pin_lock),
        value = stringResource(if (lock.hasPin) R.string.state_on else R.string.state_off),
        modifier = Modifier.focusRequester(pinLockFocus),
        onClick = onOpenPinLock
    )
    SettingsRow(
        iconRes = R.drawable.ic_update,
        title = stringResource(R.string.settings_auto_update),
        value = stringResource(display.autoUpdateInterval.labelRes),
        onClick = viewModel::cycleAutoUpdateInterval
    )
    SettingsRow(
        iconRes = R.drawable.ic_timer,
        title = stringResource(R.string.settings_notice_time),
        value = stringResource(R.string.notice_seconds, noticeSeconds),
        // A list rather than a cycle: stepping past the wanted time would wrap round to the shortest
        onClick = { pickNoticeSeconds = true }
    )
    if (pickNoticeSeconds) {
        ChoiceDialog(
            title = stringResource(R.string.settings_notice_time),
            options = NoticeTimer.OPTIONS.map { stringResource(R.string.notice_seconds, it) },
            selected = NoticeTimer.OPTIONS.indexOf(noticeSeconds),
            onPick = { onNoticeSecondsChange(NoticeTimer.OPTIONS[it]) },
            onDismiss = { pickNoticeSeconds = false }
        )
    }
}

/** Toggles for optional buttons in the top-right bar; Settings stays visible. */
@Composable
private fun TopBarPage(viewModel: LauncherViewModel, firstRowFocus: FocusRequester) {
    val display by viewModel.display.collectAsState()
    val on = stringResource(R.string.state_on)
    val off = stringResource(R.string.state_off)
    SettingsRow(
        iconRes = R.drawable.ic_search,
        title = stringResource(R.string.cd_search),
        value = if (display.showSearch) on else off,
        modifier = Modifier.focusRequester(firstRowFocus),
        onClick = viewModel::toggleShowSearch
    )
    SettingsRow(
        iconRes = R.drawable.ic_mic,
        title = stringResource(R.string.cd_voice_search),
        value = if (display.showVoiceSearch) on else off,
        onClick = viewModel::toggleShowVoiceSearch
    )
    SettingsRow(
        iconRes = R.drawable.ic_input,
        title = stringResource(R.string.cd_inputs),
        value = if (display.showInputs) on else off,
        onClick = viewModel::toggleShowInputs
    )
    SettingsRow(
        iconRes = R.drawable.ic_wifi_4,
        title = stringResource(R.string.settings_network),
        value = if (display.showNetwork) on else off,
        onClick = viewModel::toggleShowNetwork
    )
}

private enum class PinPageAction { SET_NEW, VERIFY_CHANGE, SET_AFTER_VERIFY, VERIFY_TOGGLE_SETTINGS, VERIFY_REMOVE }

/** Optional 4-digit PIN lock for Settings and individual apps. */
@Composable
private fun PinLockPage(viewModel: LauncherViewModel, firstRowFocus: FocusRequester) {
    val lock by viewModel.lockSettings.collectAsState()
    val context = LocalContext.current
    val notify = LocalNotice.current
    var action by remember { mutableStateOf<PinPageAction?>(null) }
    // Setting or removing the PIN swaps the rows, and the row that had focus is gone with them:
    // without this the page is left with nothing focused until an arrow is pressed
    var hadPin by remember { mutableStateOf(lock.hasPin) }
    LaunchedEffect(lock.hasPin) {
        if (hadPin != lock.hasPin) {
            hadPin = lock.hasPin
            // Asked more than once: the closing PIN dialog can still take the first request with it
            repeat(3) {
                delay(150)
                runCatching { firstRowFocus.requestFocus() }
            }
        }
    }

    if (!lock.hasPin) {
        SettingsRow(
            iconRes = R.drawable.ic_lock,
            title = stringResource(R.string.pin_set),
            value = null,
            modifier = Modifier.focusRequester(firstRowFocus),
            onClick = { action = PinPageAction.SET_NEW }
        )
    } else {
        SettingsRow(
            iconRes = R.drawable.ic_lock,
            title = stringResource(R.string.pin_lock_settings),
            value = stringResource(if (lock.lockSettings) R.string.state_on else R.string.state_off),
            modifier = Modifier.focusRequester(firstRowFocus),
            onClick = { action = PinPageAction.VERIFY_TOGGLE_SETTINGS }
        )
        SettingsRow(
            iconRes = R.drawable.ic_edit,
            title = stringResource(R.string.pin_change),
            value = null,
            onClick = { action = PinPageAction.VERIFY_CHANGE }
        )
        SettingsRow(
            iconRes = R.drawable.ic_lock_open,
            title = stringResource(R.string.pin_remove),
            value = null,
            onClick = { action = PinPageAction.VERIFY_REMOVE }
        )
    }

    when (action) {
        PinPageAction.SET_NEW, PinPageAction.SET_AFTER_VERIFY -> PinDialog(
            title = stringResource(R.string.settings_pin_lock),
            mode = PinDialogMode.SET,
            onSuccess = { pin ->
                viewModel.setPin(pin)
                notify(Notice(context.getString(R.string.msg_pin_saved), R.drawable.ic_lock))
            },
            onDismiss = { action = null }
        )
        PinPageAction.VERIFY_CHANGE -> VerifyPinDialog(
            viewModel = viewModel,
            title = stringResource(R.string.pin_enter_current),
            onSuccess = { action = PinPageAction.SET_AFTER_VERIFY },
            onDismiss = { action = null }
        )
        PinPageAction.VERIFY_TOGGLE_SETTINGS -> VerifyPinDialog(
            viewModel = viewModel,
            title = stringResource(R.string.settings_pin_lock),
            onSuccess = { viewModel.toggleLockSettings() },
            onDismiss = { action = null }
        )
        PinPageAction.VERIFY_REMOVE -> VerifyPinDialog(
            viewModel = viewModel,
            title = stringResource(R.string.pin_remove),
            onSuccess = {
                viewModel.removePin()
                notify(Notice(context.getString(R.string.msg_pin_removed), R.drawable.ic_lock_open))
            },
            onDismiss = { action = null }
        )
        null -> Unit
    }
}

/**
 * The Home override, for TVs that never let another app be the home screen: OtagHome's
 * accessibility service opens it whenever the TV's own home screen comes up. Turning it on
 * explains it first, then switches the service on directly when OtagHome was allowed to over
 * adb, otherwise opens Accessibility; a TV without a real Accessibility screen gets the adb line
 * instead. Turning it off stops the service at once.
 */
@Composable
private fun HomeOverrideRow() {
    val on by HomeOverrideService.active.collectAsState()
    var explaining by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val notify = LocalNotice.current
    val accessibilityLabel = stringResource(R.string.settings_accessibility)
    val failed = stringResource(R.string.msg_home_override_failed)
    val open = rememberOpener()
    val openAccessibility = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), accessibilityLabel) }
    SettingsRow(
        iconRes = R.drawable.ic_home,
        title = stringResource(R.string.settings_home_override),
        value = stringResource(if (on) R.string.state_on else R.string.state_off),
        onClick = {
            when {
                !on -> explaining = true
                !HomeOverrideService.turnOff() -> openAccessibility()
            }
        }
    )
    if (explaining) {
        val turnOn: (() -> Unit)? = when {
            context.canSwitchHomeOverride() -> {
                {
                    if (!context.turnOnHomeOverride()) notify(Notice(failed, R.drawable.ic_error))
                }
            }
            context.accessibilityScreen() != null -> openAccessibility
            else -> null
        }
        HomeOverrideDialog(
            direct = context.canSwitchHomeOverride(),
            grantCommand = context.homeOverrideGrantCommand(),
            onTurnOn = turnOn?.let { action -> { explaining = false; action() } },
            onDismiss = { explaining = false }
        )
    }
}

/**
 * What the Home override does and how to turn it on: directly when [direct], through
 * Accessibility when there is an [onTurnOn] otherwise, or with [grantCommand] over adb when there
 * is no way on the TV. Focus starts on the button that turns it on, or on Close when there is none.
 */
@Composable
private fun HomeOverrideDialog(direct: Boolean, grantCommand: String, onTurnOn: (() -> Unit)?, onDismiss: () -> Unit) {
    val palette = LocalPalette.current
    val firstFocus = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        LaunchedEffect(Unit) {
            delay(50)
            runCatching { firstFocus.requestFocus() }
        }
        Column(
            modifier = Modifier
                .width(560.dp)
                .shadow(16.dp, Corners.extraLarge)
                .clip(Corners.extraLarge)
                .background(palette.background)
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.size(44.dp).background(palette.accent, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(painter = painterResource(R.drawable.ic_home), contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
                }
                Spacer(modifier = Modifier.width(16.dp))
                Text(text = stringResource(R.string.home_override_title), color = palette.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            Text(text = stringResource(R.string.home_override_text), color = palette.textSecondary, fontSize = 16.sp, lineHeight = 23.sp)
            when {
                direct -> Unit
                onTurnOn != null -> Text(text = stringResource(R.string.home_override_steps_screen), color = palette.textPrimary, fontSize = 16.sp, lineHeight = 23.sp)
                else -> {
                    Text(text = stringResource(R.string.home_override_steps_adb), color = palette.textPrimary, fontSize = 16.sp, lineHeight = 23.sp)
                    Text(
                        text = grantCommand,
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.fillMaxWidth().clip(Corners.medium).background(palette.card).padding(12.dp)
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                PillButton(
                    stringResource(if (onTurnOn != null) R.string.btn_cancel else R.string.btn_close),
                    primary = false,
                    modifier = if (onTurnOn == null) Modifier.focusRequester(firstFocus) else Modifier,
                    onClick = onDismiss
                )
                if (onTurnOn != null) {
                    PillButton(
                        stringResource(if (direct) R.string.home_override_turn_on else R.string.home_override_open),
                        primary = true,
                        modifier = Modifier.focusRequester(firstFocus),
                        onClick = onTurnOn
                    )
                }
            }
        }
    }
}

/** Which apps show, custom categories and order, and apps the user hid (OK shows one again). */
@Composable
private fun AppsPage(
    viewModel: LauncherViewModel,
    systemApps: SystemAppsMode,
    favoritesSort: SortMode,
    appsSort: SortMode,
    onCycleSystemApps: () -> Unit,
    onCycleFavoritesSort: () -> Unit,
    onCycleAppsSort: () -> Unit,
    firstRowFocus: FocusRequester,
    categoriesFocus: FocusRequester,
    onOpenCategories: () -> Unit
) {
    val ui by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val notify = LocalNotice.current
    SettingsRow(
        iconRes = R.drawable.ic_apps,
        title = stringResource(R.string.settings_system_apps),
        value = stringResource(systemApps.labelRes),
        modifier = Modifier.focusRequester(firstRowFocus),
        onClick = onCycleSystemApps
    )
    SortRows(favoritesSort, appsSort, onCycleFavoritesSort, onCycleAppsSort)
    SettingsRow(
        iconRes = R.drawable.ic_folder,
        title = stringResource(R.string.settings_categories),
        value = if (ui.categories.isEmpty()) stringResource(R.string.categories_none) else ui.categories.size.toString(),
        modifier = Modifier.focusRequester(categoriesFocus),
        onClick = onOpenCategories
    )
    val hidden = ui.hidden.mapNotNull { pkg -> ui.apps.firstOrNull { it.packageName == pkg } }
    SectionLabel(stringResource(R.string.settings_hidden_apps), selected = false)
    if (hidden.isEmpty()) {
        Text(text = stringResource(R.string.hidden_none), color = LocalPalette.current.textSecondary, fontSize = 14.sp)
    }
    hidden.forEach { entry ->
        SettingsRow(
            iconRes = R.drawable.ic_visibility,
            title = entry.label,
            value = stringResource(R.string.hidden_show_again),
            onClick = {
                viewModel.toggleHidden(entry.packageName)
                notify(Notice(context.getString(R.string.msg_shown, entry.label), R.drawable.ic_visibility))
            }
        )
    }
}

/** Create, rename or delete user category tabs (up to 6). */
@Composable
private fun CategoriesPage(viewModel: LauncherViewModel, firstRowFocus: FocusRequester) {
    val ui by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val notify = LocalNotice.current
    var adding by remember { mutableStateOf(false) }
    var actingOn by remember { mutableStateOf<AppCategory?>(null) }
    var renaming by remember { mutableStateOf<AppCategory?>(null) }
    var deleting by remember { mutableStateOf<AppCategory?>(null) }

    SettingsRow(
        iconRes = R.drawable.ic_folder,
        title = stringResource(R.string.categories_add),
        value = null,
        modifier = Modifier.focusRequester(firstRowFocus),
        onClick = {
            if (ui.categories.size >= AppCatalog.MAX_CATEGORIES) {
                notify(Notice(context.getString(R.string.msg_category_limit), R.drawable.ic_folder))
            } else {
                adding = true
            }
        }
    )
    if (ui.categories.isEmpty()) {
        Text(text = stringResource(R.string.categories_none), color = LocalPalette.current.textSecondary, fontSize = 14.sp)
    }
    ui.categories.forEach { category ->
        SettingsRow(
            iconRes = R.drawable.ic_folder,
            title = category.name,
            value = category.packages.size.toString(),
            onClick = { actingOn = category }
        )
    }

    if (adding) {
        CategoryNameDialog(
            title = stringResource(R.string.category_name_title),
            initial = "",
            onSave = { name -> viewModel.addCategory(name) },
            onDismiss = { adding = false }
        )
    }
    actingOn?.let { category ->
        ChoiceDialog(
            title = category.name,
            options = listOf(stringResource(R.string.menu_rename), stringResource(R.string.category_delete)),
            selected = -1,
            onPick = { idx -> if (idx == 0) renaming = category else deleting = category },
            onDismiss = { actingOn = null }
        )
    }
    renaming?.let { category ->
        CategoryNameDialog(
            title = stringResource(R.string.category_rename_title),
            initial = category.name,
            onSave = { name -> viewModel.renameCategory(category.id, name) },
            onDismiss = { renaming = null }
        )
    }
    deleting?.let { category ->
        ConfirmDialog(
            title = stringResource(R.string.category_delete),
            message = stringResource(R.string.category_delete_confirm, category.name),
            confirmLabel = stringResource(R.string.category_delete),
            onConfirm = { viewModel.deleteCategory(category.id) },
            onDismiss = { deleting = null }
        )
    }
}

/** Back up every setting to a file, restore them from one, or reset everything to defaults. */
@Composable
private fun BackupPage(
    viewModel: LauncherViewModel,
    firstRowFocus: FocusRequester,
    onRestored: () -> Unit,
    onResetAll: () -> Unit
) {
    val context = LocalContext.current
    val notify = LocalNotice.current
    val busy = LocalBusy.current
    val saveLabel = stringResource(R.string.backup_save)
    val restoreLabel = stringResource(R.string.backup_restore)
    val hasSavePicker = remember(context) { context.hasDocumentPicker(Intent.ACTION_CREATE_DOCUMENT, "application/json") }
    val hasOpenPicker = remember(context) { context.hasDocumentPicker(Intent.ACTION_OPEN_DOCUMENT, "application/json") }
    val localFile = remember(context) { context.localBackupFile() }
    var confirmingReset by remember { mutableStateOf(false) }
    // Resetting removes the PIN and the app locks with everything else, so it asks for the PIN
    val lock by viewModel.lockSettings.collectAsState()
    var verifyingReset by remember { mutableStateOf(false) }
    // Restoring replaces every setting but the lock itself, so it asks for the PIN as well
    var verifyingRestore by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val written = runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(viewModel.exportBackup().toByteArray()) } != null
        }.getOrDefault(false)
        notify(
            if (written) Notice(context.getString(R.string.msg_backup_saved), R.drawable.ic_backup)
            else Notice(context.getString(R.string.msg_backup_failed), R.drawable.ic_error)
        )
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching { context.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() } }.getOrNull()
        if (text != null && viewModel.importBackup(text)) {
            busy()
            onRestored()
        } else {
            notify(Notice(context.getString(R.string.msg_backup_invalid), R.drawable.ic_error))
        }
    }
    SettingsRow(
        iconRes = R.drawable.ic_backup,
        title = saveLabel,
        value = if (hasSavePicker) stringResource(R.string.backup_save_hint)
        else stringResource(R.string.backup_save_local_hint, localFile.absolutePath),
        modifier = Modifier.focusRequester(firstRowFocus),
        onClick = {
            if (hasSavePicker) {
                if (runCatching { save.launch("otaghome-backup.json") }.isFailure) {
                    notify(Notice(context.getString(R.string.msg_launch_failed, saveLabel), R.drawable.ic_error))
                }
            } else {
                val written = runCatching {
                    localFile.parentFile?.mkdirs()
                    localFile.writeText(viewModel.exportBackup())
                    true
                }.getOrDefault(false)
                notify(
                    if (written) Notice(context.getString(R.string.msg_backup_saved_local, localFile.absolutePath), R.drawable.ic_backup)
                    else Notice(context.getString(R.string.msg_backup_failed), R.drawable.ic_error)
                )
            }
        }
    )
    val startRestore = {
        if (hasOpenPicker) {
            if (runCatching { restore.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }.isFailure) {
                notify(Notice(context.getString(R.string.msg_launch_failed, restoreLabel), R.drawable.ic_error))
            }
        } else if (!localFile.isFile) {
            notify(Notice(context.getString(R.string.msg_backup_local_missing, localFile.absolutePath), R.drawable.ic_error))
        } else {
            val text = runCatching { localFile.readText() }.getOrNull()
            if (text != null && viewModel.importBackup(text)) {
                busy()
                onRestored()
            } else {
                notify(Notice(context.getString(R.string.msg_backup_invalid), R.drawable.ic_error))
            }
        }
    }
    SettingsRow(
        iconRes = R.drawable.ic_restore,
        title = restoreLabel,
        value = if (hasOpenPicker) stringResource(R.string.backup_restore_hint)
        else stringResource(R.string.backup_restore_local_hint, localFile.absolutePath),
        onClick = { if (lock.hasPin) verifyingRestore = true else startRestore() }
    )
    SettingsRow(
        iconRes = R.drawable.ic_delete,
        title = stringResource(R.string.settings_reset_all),
        value = stringResource(R.string.settings_reset_all_hint),
        onClick = { confirmingReset = true }
    )
    if (confirmingReset) {
        ConfirmDialog(
            title = stringResource(R.string.reset_confirm_title),
            message = stringResource(R.string.reset_confirm_text),
            confirmLabel = stringResource(R.string.btn_reset),
            onConfirm = {
                if (lock.hasPin) verifyingReset = true
                else {
                    busy()
                    onResetAll()
                }
            },
            onDismiss = { confirmingReset = false }
        )
    }
    if (verifyingRestore) {
        VerifyPinDialog(
            viewModel = viewModel,
            title = restoreLabel,
            onSuccess = { startRestore() },
            onDismiss = { verifyingRestore = false }
        )
    }
    if (verifyingReset) {
        VerifyPinDialog(
            viewModel = viewModel,
            title = stringResource(R.string.settings_reset_all),
            onSuccess = {
                busy()
                onResetAll()
            },
            onDismiss = { verifyingReset = false }
        )
    }
}

/** Order of the Favorites and All apps tabs: the user's own, or by name either way. */
@Composable
private fun SortRows(
    favoritesSort: SortMode,
    appsSort: SortMode,
    onCycleFavoritesSort: () -> Unit,
    onCycleAppsSort: () -> Unit
) {
    SettingsRow(
        iconRes = R.drawable.ic_sort,
        title = stringResource(R.string.settings_sort_favorites),
        value = stringResource(favoritesSort.labelRes),
        onClick = onCycleFavoritesSort
    )
    SettingsRow(
        iconRes = R.drawable.ic_sort,
        title = stringResource(R.string.settings_sort_apps),
        value = stringResource(appsSort.labelRes),
        onClick = onCycleAppsSort
    )
}

/** Shortcuts into the system's language, network and full settings screens. */
@Composable
private fun SystemRows(network: NetworkStatus) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val languageLabel = stringResource(R.string.settings_language)
    val networkLabel = stringResource(R.string.settings_network)
    val systemLabel = stringResource(R.string.settings_system)
    val open = rememberOpener()

    SettingsRow(
        iconRes = R.drawable.ic_language,
        title = languageLabel,
        value = locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) },
        onClick = { open(Intent(Settings.ACTION_LOCALE_SETTINGS), languageLabel) }
    )
    SettingsRow(
        iconRes = network.iconRes,
        title = networkLabel,
        value = networkDescription(network),
        onClick = { open(context.wifiSettingsIntent(), networkLabel) }
    )
    SettingsRow(
        iconRes = R.drawable.ic_settings,
        title = systemLabel,
        value = null,
        onClick = { open(Intent(Settings.ACTION_SETTINGS), systemLabel) }
    )
}

@Composable
private fun backgroundLabel(spec: BackgroundSpec): String = when (spec) {
    is BackgroundSpec.Preset -> stringResource(spec.image.labelRes)
    is BackgroundSpec.Image -> stringResource(R.string.bg_image)
    is BackgroundSpec.Solid -> "${stringResource(R.string.bg_solid)} · ${HexColor.format(spec.color)}"
    is BackgroundSpec.Gradient -> "${stringResource(R.string.bg_gradient)} · ${HexColor.format(spec.start)} → ${HexColor.format(spec.end)}"
}

/** Which colour the picker on the Background page is choosing. */
private enum class PickTarget { SOLID, START, END }

/**
 * Background choices: OtagHome's own pictures, the user's picture, a solid colour or a gradient.
 * Colours open the colour picker; every choice applies at once.
 */
@Composable
private fun BackgroundPage(
    background: BackgroundSpec,
    bgRotation: PresetRotation,
    onCycleBgRotation: () -> Unit,
    veil: VeilLevel,
    onCycleVeil: () -> Unit,
    firstRowFocus: FocusRequester,
    chooseImageFocus: FocusRequester,
    onBackgroundChange: (BackgroundSpec) -> Unit,
    onOpenPresets: () -> Unit,
    onOpenDeviceImages: () -> Unit
) {
    val context = LocalContext.current
    val inUse = stringResource(R.string.bg_in_use)
    val chooseLabel = stringResource(R.string.bg_choose_image)
    val hasImagePicker = remember(context) { context.hasDocumentPicker(Intent.ACTION_OPEN_DOCUMENT, "image/*") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            // Keep the right to read the picture after a reboot
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            onBackgroundChange(BackgroundSpec.Image(uri.toString()))
        }
    }

    // The colours shown in the rows: the current ones, or sensible starting points
    val solidColor = (background as? BackgroundSpec.Solid)?.color ?: Palette.Dark.card.toArgb()
    val gradient = background as? BackgroundSpec.Gradient ?: BackgroundSpec.DEFAULT_GRADIENT
    var picking by remember { mutableStateOf<PickTarget?>(null) }

    SettingsRow(
        iconRes = R.drawable.ic_wallpaper,
        title = stringResource(R.string.bg_presets),
        value = (background as? BackgroundSpec.Preset)?.let { stringResource(it.image.labelRes) },
        modifier = Modifier.focusRequester(firstRowFocus),
        onClick = onOpenPresets
    )
    if (background is BackgroundSpec.Preset || background is BackgroundSpec.Image) {
        SettingsRow(
            iconRes = R.drawable.ic_autorenew,
            title = stringResource(R.string.settings_bg_rotation),
            value = stringResource(bgRotation.labelRes),
            onClick = onCycleBgRotation
        )
    }
    SettingsRow(
        iconRes = R.drawable.ic_image,
        title = chooseLabel,
        value = when {
            background is BackgroundSpec.Image -> inUse
            !hasImagePicker -> stringResource(R.string.bg_choose_image_local_hint)
            else -> null
        },
        modifier = if (hasImagePicker) Modifier else Modifier.focusRequester(chooseImageFocus),
        onClick = {
            if (hasImagePicker) {
                if (runCatching { picker.launch(arrayOf("image/*")) }.isFailure) onOpenDeviceImages()
            } else {
                onOpenDeviceImages()
            }
        }
    )
    if (hasImagePicker) {
        SettingsRow(
            iconRes = R.drawable.ic_folder,
            title = stringResource(R.string.bg_device_images_title),
            value = stringResource(R.string.bg_choose_image_local_hint),
            modifier = Modifier.focusRequester(chooseImageFocus),
            onClick = onOpenDeviceImages
        )
    }
    // Only pictures are veiled, so the choice shows while one is the background
    if (background is BackgroundSpec.Preset || background is BackgroundSpec.Image) {
        SettingsRow(
            iconRes = R.drawable.ic_layers,
            title = stringResource(R.string.bg_veil),
            value = stringResource(veil.labelRes),
            onClick = onCycleVeil
        )
    }

    SectionLabel(stringResource(R.string.bg_solid), selected = background is BackgroundSpec.Solid)
    ColorRow(title = stringResource(R.string.bg_color), color = solidColor) { picking = PickTarget.SOLID }

    SectionLabel(stringResource(R.string.bg_gradient), selected = background is BackgroundSpec.Gradient)
    ColorRow(title = stringResource(R.string.bg_gradient_start), color = gradient.start) { picking = PickTarget.START }
    ColorRow(title = stringResource(R.string.bg_gradient_end), color = gradient.end) { picking = PickTarget.END }
    GradientPreview(gradient.start, gradient.end)
    SettingsRow(
        iconRes = R.drawable.ic_gradient,
        title = stringResource(R.string.bg_direction, stringResource(gradient.direction.labelRes)),
        value = null,
        onClick = { onBackgroundChange(gradient.copy(direction = gradient.direction.next())) }
    )

    picking?.let { target ->
        val (titleRes, initial) = when (target) {
            PickTarget.SOLID -> R.string.bg_color to solidColor
            PickTarget.START -> R.string.bg_gradient_start to gradient.start
            PickTarget.END -> R.string.bg_gradient_end to gradient.end
        }
        ColorPickerDialog(
            title = stringResource(titleRes),
            initial = initial,
            onPick = { color ->
                onBackgroundChange(
                    when (target) {
                        PickTarget.SOLID -> BackgroundSpec.Solid(color)
                        PickTarget.START -> gradient.copy(start = color)
                        PickTarget.END -> gradient.copy(end = color)
                    }
                )
            },
            onDismiss = { picking = null }
        )
    }
}

/** In-app picture browser shared by Background settings (pickerless TVs or browsing local folders) and custom app covers. */
@Composable
internal fun DeviceImagesPage(
    selectedUri: String?,
    firstFocus: FocusRequester,
    onPickUri: (String) -> Unit,
    onOpenSystemPicker: (() -> Unit)? = null,
    onReset: (() -> Unit)? = null,
    importContentPicker: Boolean = true
) {
    val context = LocalContext.current
    val palette = LocalPalette.current
    val notify = LocalNotice.current
    val scope = rememberCoroutineScope()
    val appFolderLabel = stringResource(R.string.bg_folder_app)
    val deviceFolderLabel = stringResource(R.string.bg_folder_device)
    val appFolderPath = remember(context) { context.localPicturesDir().absolutePath }
    var hasPermission by remember { mutableStateOf(context.hasStorageImagePermission()) }
    val hasContentPicker = remember(context) { context.hasImageContentPicker() }
    var refreshTick by remember { mutableIntStateOf(0) }
    var images by remember { mutableStateOf<List<DeviceImage>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted || context.hasStorageImagePermission()
        if (!hasPermission) {
            notify(Notice(context.getString(R.string.bg_device_permission_denied), R.drawable.ic_image))
        }
    }
    val getContent = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (!importContentPicker) {
            onPickUri(uri.toString())
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val localUri = withContext(Dispatchers.IO) { context.importBackgroundImage(uri) }
            if (localUri != null) {
                onPickUri(localUri)
            } else {
                notify(Notice(context.getString(R.string.msg_image_failed), R.drawable.ic_image))
            }
        }
    }

    LaunchedEffect(hasPermission, refreshTick, appFolderLabel, deviceFolderLabel) {
        loading = true
        images = withContext(Dispatchers.IO) {
            context.loadDeviceImages(appFolderLabel, deviceFolderLabel)
        }
        loading = false
    }

    val focusTarget = when {
        onOpenSystemPicker != null -> "system"
        onReset != null -> "reset"
        !hasPermission -> "grant"
        hasContentPicker -> "content"
        images.isNotEmpty() -> "firstImage"
        else -> "refresh"
    }
    LaunchedEffect(loading, focusTarget) {
        if (!loading) runCatching { firstFocus.requestFocus() }
    }

    val grouped = remember(images) { images.groupBy { it.folder } }
    val firstUri = images.firstOrNull()?.uri
    val refreshLabel = stringResource(R.string.bg_device_refresh)
    val otherAppLabel = stringResource(R.string.bg_choose_other_app)

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        if (onOpenSystemPicker != null) {
            item(key = "system", span = { GridItemSpan(maxLineSpan) }) {
                SettingsRow(
                    iconRes = R.drawable.ic_image,
                    title = stringResource(R.string.bg_choose_system),
                    value = null,
                    modifier = if (focusTarget == "system") Modifier.focusRequester(firstFocus) else Modifier,
                    onClick = onOpenSystemPicker
                )
            }
        }
        if (onReset != null) {
            item(key = "reset", span = { GridItemSpan(maxLineSpan) }) {
                SettingsRow(
                    iconRes = R.drawable.ic_close,
                    title = stringResource(R.string.bg_cover_reset),
                    value = null,
                    modifier = if (focusTarget == "reset") Modifier.focusRequester(firstFocus) else Modifier,
                    onClick = onReset
                )
            }
        }
        if (!hasPermission) {
            item(key = "grant", span = { GridItemSpan(maxLineSpan) }) {
                SettingsRow(
                    iconRes = R.drawable.ic_image,
                    title = stringResource(R.string.bg_device_grant),
                    value = stringResource(R.string.bg_device_grant_hint),
                    modifier = if (focusTarget == "grant") Modifier.focusRequester(firstFocus) else Modifier,
                    onClick = { permissionLauncher.launch(DeviceImageCatalog.storageImagePermission(Build.VERSION.SDK_INT)) }
                )
            }
        }
        if (hasContentPicker) {
            item(key = "content", span = { GridItemSpan(maxLineSpan) }) {
                SettingsRow(
                    iconRes = R.drawable.ic_wallpaper,
                    title = otherAppLabel,
                    value = null,
                    modifier = if (focusTarget == "content") Modifier.focusRequester(firstFocus) else Modifier,
                    onClick = {
                        if (runCatching { getContent.launch("image/*") }.isFailure) {
                            notify(Notice(context.getString(R.string.msg_launch_failed, otherAppLabel), R.drawable.ic_error))
                        }
                    }
                )
            }
        }
        if (!loading && images.isEmpty()) {
            item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(Corners.medium)
                        .background(palette.card)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.bg_device_empty),
                        color = palette.textSecondary,
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    )
                    Text(
                        text = appFolderPath,
                        color = palette.textPrimary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(Corners.small)
                            .background(palette.background)
                            .padding(10.dp)
                    )
                }
            }
            item(key = "refresh", span = { GridItemSpan(maxLineSpan) }) {
                SettingsRow(
                    iconRes = R.drawable.ic_autorenew,
                    title = refreshLabel,
                    value = null,
                    modifier = if (focusTarget == "refresh") Modifier.focusRequester(firstFocus) else Modifier,
                    onClick = { refreshTick++ }
                )
            }
        } else if (images.isNotEmpty()) {
            grouped.forEach { (folder, folderImages) ->
                item(key = "header:$folder", span = { GridItemSpan(maxLineSpan) }) {
                    SectionLabel(
                        text = folder,
                        selected = folderImages.any { it.uri == selectedUri }
                    )
                }
                items(folderImages, key = { it.uri }) { image ->
                    DeviceImageThumb(
                        image = image,
                        selected = image.uri == selectedUri,
                        modifier = if (focusTarget == "firstImage" && image.uri == firstUri) {
                            Modifier.focusRequester(firstFocus)
                        } else Modifier,
                        onClick = { onPickUri(image.uri) }
                    )
                }
            }
            item(key = "folder-hint", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    text = stringResource(R.string.bg_device_folder_hint, appFolderPath),
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            item(key = "refresh", span = { GridItemSpan(maxLineSpan) }) {
                SettingsRow(
                    iconRes = R.drawable.ic_autorenew,
                    title = refreshLabel,
                    value = null,
                    onClick = { refreshTick++ }
                )
            }
        }
    }
}

/** A thumbnail tile for a device or app-folder picture, decoded asynchronously off the UI thread. */
@Composable
private fun DeviceImageThumb(
    image: DeviceImage,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val palette = LocalPalette.current
    val thumb by produceState<ImageBitmap?>(null, image.uri) {
        value = withContext(Dispatchers.IO) {
            context.decodeScaledBitmap(image.uri, 320, 180)?.asImageBitmap()
        }
    }
    ThumbCard(title = image.name, selected = selected, modifier = modifier, onClick = onClick) {
        val bitmap = thumb
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(
                modifier = Modifier.fillMaxSize().background(palette.background),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_image),
                    contentDescription = null,
                    tint = palette.textSecondary,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

/** Every ready-made picture in two columns, grouped under their section names; choosing one applies it. */
@Composable
private fun PresetsGrid(
    background: BackgroundSpec,
    firstFocus: FocusRequester,
    onBackgroundChange: (BackgroundSpec) -> Unit
) {
    val first = PresetImage.entries.first()
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        PresetGroup.entries.forEach { group ->
            val images = PresetImage.entries.filter { it.group == group }
            item(key = group.name, span = { GridItemSpan(maxLineSpan) }) {
                SectionLabel(
                    stringResource(group.labelRes),
                    selected = (background as? BackgroundSpec.Preset)?.image?.group == group
                )
            }
            items(images, key = { it.name }) { image ->
                PresetThumb(
                    image = image,
                    selected = background == BackgroundSpec.Preset(image),
                    modifier = if (image == first) Modifier.focusRequester(firstFocus) else Modifier,
                    onClick = { onBackgroundChange(BackgroundSpec.Preset(image)) }
                )
            }
        }
    }
}

/** A ready-made picture: its preview with its name; the one in use is framed in the accent. */
@Composable
private fun PresetThumb(image: PresetImage, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    ThumbCard(title = stringResource(image.labelRes), selected = selected, modifier = modifier, onClick = onClick) {
        Image(
            painter = painterResource(image.drawableRes),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}

/** Shared card container for thumbnail grids (16:9 preview, label, focus fill and active border). */
@Composable
private fun ThumbCard(
    title: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    preview: @Composable () -> Unit
) {
    val palette = LocalPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val shape = Corners.medium
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (isFocused) palette.focus else palette.card)
            .border(
                width = if (selected) 3.dp else 0.dp,
                color = if (selected) palette.accent else Color.Transparent,
                shape = shape
            )
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(6.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(Corners.small)
        ) {
            preview()
        }
        Text(
            text = title,
            color = if (isFocused) palette.onFocus else palette.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp)
        )
    }
}

/**
 * Every theme colour with its current value: the shared accent, then the current theme's own.
 * Each opens the colour picker, whose Default button goes back to the theme's colour.
 */
@Composable
private fun ColorsPage(
    customColors: Map<ColorRole, Int>,
    firstRowFocus: FocusRequester,
    onColorChange: (ColorRole, Int?) -> Unit,
    onResetColors: () -> Unit
) {
    val palette = LocalPalette.current
    var picking by remember { mutableStateOf<ColorRole?>(null) }
    SectionLabel(stringResource(if (palette.isDark) R.string.colors_for_dark else R.string.colors_for_light), selected = false)
    ColorRole.entries.forEachIndexed { index, role ->
        ColorRow(
            title = stringResource(role.labelRes),
            color = role.of(palette).toArgb(),
            modifier = if (index == 0) Modifier.focusRequester(firstRowFocus) else Modifier
        ) { picking = role }
    }
    SettingsRow(
        iconRes = R.drawable.ic_palette,
        title = stringResource(R.string.colors_reset),
        value = null,
        onClick = onResetColors
    )
    picking?.let { role ->
        ColorPickerDialog(
            title = stringResource(role.labelRes),
            initial = customColors[role] ?: role.of(palette).toArgb(),
            onPick = { onColorChange(role, it) },
            onDismiss = { picking = null },
            onReset = { onColorChange(role, null) }
        )
    }
}

@Composable
private fun SectionLabel(text: String, selected: Boolean) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier.padding(top = 14.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text.uppercase(LocalConfiguration.current.locales[0]),
            color = palette.textSecondary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp
        )
        if (selected) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = stringResource(R.string.bg_in_use), color = palette.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun GradientPreview(start: Int, end: Int) {
    val colors = listOf(Color(start), Color(end))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(Corners.medium)
            .background(Brush.horizontalGradient(colors))
    )
}

@Composable
internal fun SettingsRow(
    @DrawableRes iconRes: Int,
    title: String,
    value: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val palette = LocalPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    // Read from the focus system itself: a row that is focused the moment it appears (the only row
    // left after the others went) gets its focus before anything listens to the interaction
    // source, and stayed drawn as unfocused
    var isFocused by remember { mutableStateOf(false) }
    val primary = if (isFocused) palette.onFocus else palette.textPrimary
    val secondary = if (isFocused) palette.onFocus.copy(alpha = 0.75f) else palette.textSecondary
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(Corners.medium)
            .background(if (isFocused) palette.focus else palette.card)
            .onFocusChanged { isFocused = it.isFocused }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(painter = painterResource(iconRes), contentDescription = null, tint = primary, modifier = Modifier.size(24.dp))
        Spacer(modifier = Modifier.width(16.dp))
        Column {
            Text(text = title, color = primary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            if (value != null) {
                Text(text = value, color = secondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
