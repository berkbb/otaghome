package com.berkbb.otaghome

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Environment
import androidx.annotation.StringRes
import org.json.JSONObject
import java.io.File

/** The two built-in tabs stored by legacy preferences. */
enum class LauncherTab {
    FAVORITES, ALL_APPS;

    fun other(): LauncherTab = if (this == FAVORITES) ALL_APPS else FAVORITES
}

/** Active tab on the home screen: Favorites, All apps or a user-defined category. */
sealed interface HomeTab {
    data object Favorites : HomeTab
    data object AllApps : HomeTab
    data class Category(val id: String) : HomeTab
}

/** Opacity of unfocused launcher cards and top-bar pills over the backdrop. */
enum class CardOpacity(@param:StringRes val labelRes: Int, val alpha: Float) {
    SOLID(R.string.opacity_solid, 1f),
    TRANSLUCENT(R.string.opacity_translucent, 0.72f),
    GLASS(R.string.opacity_glass, 0.45f);

    fun next(): CardOpacity = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromName(name: String?): CardOpacity = entries.firstOrNull { it.name == name } ?: SOLID
    }
}

/** Clock format: the TV's own setting, or always 24-hour or 12-hour. */
enum class ClockFormat(@param:StringRes val labelRes: Int) {
    SYSTEM(R.string.clock_system),
    H24(R.string.clock_24),
    H12(R.string.clock_12);

    fun next(): ClockFormat = entries[(ordinal + 1) % entries.size]

    fun is24Hour(tvIs24Hour: Boolean): Boolean = when (this) {
        SYSTEM -> tvIs24Hour
        H24 -> true
        H12 -> false
    }

    companion object {
        fun fromName(name: String?): ClockFormat = entries.firstOrNull { it.name == name } ?: SYSTEM
    }
}

/** How big the app cards are, as the number of columns in each tab. */
enum class CardSize(@param:StringRes val labelRes: Int, val allAppsColumns: Int, val favoriteColumns: Int) {
    SMALL(R.string.size_small, 6, 5),
    NORMAL(R.string.size_normal, 5, 4),
    LARGE(R.string.size_large, 4, 3);

    fun next(): CardSize = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromName(name: String?): CardSize = entries.firstOrNull { it.name == name } ?: NORMAL
    }
}

/** Which tab the home screen opens on. */
enum class StartTab(@param:StringRes val labelRes: Int) {
    /** Favorites when there are any, otherwise All apps. */
    AUTO(R.string.start_auto),
    FAVORITES(R.string.tab_favorites),
    ALL_APPS(R.string.tab_all_apps),
    LAST(R.string.start_last);

    fun next(): StartTab = entries[(ordinal + 1) % entries.size]

    fun resolve(lastTab: LauncherTab?, hasFavorites: Boolean): LauncherTab = when (this) {
        FAVORITES -> LauncherTab.FAVORITES
        ALL_APPS -> LauncherTab.ALL_APPS
        LAST -> lastTab ?: auto(hasFavorites)
        AUTO -> auto(hasFavorites)
    }

    private fun auto(hasFavorites: Boolean) = if (hasFavorites) LauncherTab.FAVORITES else LauncherTab.ALL_APPS

    companion object {
        fun fromName(name: String?): StartTab = entries.firstOrNull { it.name == name } ?: AUTO
    }
}

/**
 * A backup of every OtagHome setting as one JSON file, to carry them to another TV. The weather
 * reading is left out (it is fetched again), and so is a picture of the user's own: its
 * permission belongs to this TV.
 */
object Backup {
    private const val FORMAT = "otaghome-backup"
    private const val VERSION = 1
    /** The PIN lock belongs to this TV: it is in no backup, and restoring one leaves it as it is. */
    const val KEY_PIN_HASH = "pin_hash"
    const val KEY_PIN_SALT = "pin_salt"
    const val KEY_LOCK_SETTINGS = "lock_settings"
    const val KEY_LOCKED_APPS = "locked_apps"
    const val KEY_PIN_FAILURES = "pin_failures"
    const val KEY_PIN_LOCKED_UNTIL = "pin_locked_until"
    /** Every preference of the PIN lock; the ViewModel reads and writes them by these same names. */
    private val LOCK_KEYS = setOf(
        KEY_PIN_HASH, KEY_PIN_SALT, KEY_LOCK_SETTINGS, KEY_LOCKED_APPS, KEY_PIN_FAILURES, KEY_PIN_LOCKED_UNTIL
    )
    private val SKIPPED_KEYS = LOCK_KEYS + setOf(
        "weather_cache", "last_launched", "bg_rotation_day",
        "custom_art", "update_last_checked", "update_last_notified"
    )

    /**
     * The type each setting is stored as ("s" text, "b" switch, "i" number). A backup entry of
     * another type, or of a name not listed here, is not restored: reading it back as the type
     * the setting has would stop OtagHome on every start.
     */
    private val TYPES: Map<String, String> = mapOf(
        "favorites" to "s", "app_order" to "s", "system_apps" to "s", "favorites_sort" to "s", "apps_sort" to "s",
        "weather_enabled" to "b", "weather_place" to "s", "weather_ip_consent" to "b", "weather_interval" to "i",
        "weather_unit" to "s", "hidden_apps" to "s", "clock_format" to "s", "card_size" to "s", "show_names" to "b",
        "start_tab" to "s", "last_tab" to "s", "media_controls" to "b", "card_opacity" to "s",
        "number_shortcuts" to "b", "show_search" to "b", "show_voice_search" to "b", "show_inputs" to "b",
        "show_network" to "b", "auto_update_interval" to "s", "custom_labels" to "s", "categories" to "s",
        "theme_mode" to "s", "background" to "s", "bg_rotation" to "s", "notice_seconds" to "i", "veil" to "s"
    ) + ColorRole.entries.flatMap { listOf(it.prefKey(true), it.prefKey(false)) }.associateWith { "s" }

    /** The PIN lock's own entries in [prefs], to put back after a backup replaced everything else. */
    fun lockEntries(prefs: Map<String, *>): Map<String, Any> =
        prefs.mapNotNull { (key, value) -> if (key in LOCK_KEYS && value != null) key to value else null }.toMap()

    fun encode(prefs: Map<String, *>): String {
        val values = JSONObject()
        prefs.toSortedMap().forEach { (key, value) ->
            if (key in SKIPPED_KEYS || !portable(key, value)) return@forEach
            val (type, json) = when (value) {
                is String -> "s" to value
                is Int -> "i" to value
                is Long -> "l" to value
                is Boolean -> "b" to value
                is Float -> "f" to value.toDouble()
                else -> return@forEach
            }
            values.put(key, JSONObject().put("t", type).put("v", json))
        }
        return JSONObject().put("format", FORMAT).put("version", VERSION).put("prefs", values).toString(2)
    }

    /** The settings in [json], or null when it is not an OtagHome backup. */
    fun decode(json: String): Map<String, Any>? = runCatching {
        val root = JSONObject(json)
        if (root.optString("format") != FORMAT) return null
        val values = root.getJSONObject("prefs")
        values.keys().asSequence().mapNotNull { key ->
            val entry = values.getJSONObject(key)
            val type = entry.getString("t")
            if (TYPES[key] != type) return@mapNotNull null
            val value: Any = when (type) {
                "s" -> entry.getString("v")
                "i" -> entry.getInt("v")
                "l" -> entry.getLong("v")
                "b" -> entry.getBoolean("v")
                "f" -> entry.getDouble("v").toFloat()
                else -> return@mapNotNull null
            }
            if (key in SKIPPED_KEYS || !portable(key, value)) null else key to value
        }.toMap()
    }.getOrNull()

    /** A picture chosen on this TV cannot be opened on another one. */
    private fun portable(key: String, value: Any?): Boolean =
        !(key == "background" && value is String && value.startsWith("image|"))
}

/**
 * The preferences, read so that a value stored as another type than the one asked for gives the
 * default instead of a ClassCastException. OtagHome is the Home app: a setting that cannot be
 * read (from a backup restored by an older version) must not stop it on every start.
 */
internal class TypeSafePrefs(private val prefs: SharedPreferences) : SharedPreferences by prefs {
    private inline fun <T> read(default: T, get: () -> T): T =
        try { get() } catch (_: ClassCastException) { default }

    override fun getString(key: String?, defValue: String?): String? = read(defValue) { prefs.getString(key, defValue) }
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        read(defValues) { prefs.getStringSet(key, defValues) }
    override fun getInt(key: String?, defValue: Int): Int = read(defValue) { prefs.getInt(key, defValue) }
    override fun getLong(key: String?, defValue: Long): Long = read(defValue) { prefs.getLong(key, defValue) }
    override fun getFloat(key: String?, defValue: Float): Float = read(defValue) { prefs.getFloat(key, defValue) }
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = read(defValue) { prefs.getBoolean(key, defValue) }
}

/** Remote paging, digit-shortcut and tab-cycling helpers. */
object RemoteNavigation {
    fun pageJumpIndex(currentIndex: Int, totalCount: Int, columns: Int, forward: Boolean, pageRows: Int = 2): Int {
        if (totalCount <= 0) return -1
        val start = currentIndex.coerceIn(0, totalCount - 1)
        val step = maxOf(1, columns * pageRows)
        return (if (forward) start + step else start - step).coerceIn(0, totalCount - 1)
    }

    fun favoriteIndexForDigit(digit: Int, favoriteCount: Int): Int =
        if (digit in 1..9 && digit - 1 < favoriteCount) digit - 1 else -1

    fun nextTab(current: HomeTab, categoryIds: List<String>, forward: Boolean): HomeTab {
        val tabs = listOf(HomeTab.Favorites, HomeTab.AllApps) + categoryIds.map(HomeTab::Category)
        val index = tabs.indexOf(current).let { if (it < 0) 0 else it }
        val step = if (forward) 1 else -1
        return tabs[Math.floorMod(index + step, tabs.size)]
    }
}

/** True when this TV has a real SAF document picker (not Google's stub). */
internal fun Context.hasDocumentPicker(action: String, mimeType: String): Boolean =
    hasRealScreenFor(Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType(mimeType))

/** Local backup location for TVs without a SAF document picker. */
internal fun Context.localBackupFile(): File =
    File(getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: filesDir, "otaghome-backup.json")
