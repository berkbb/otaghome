package com.berkbb.otaghome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayTest {

    @Test
    fun clockFormatFollowsOrOverridesTheTv() {
        assertTrue(ClockFormat.SYSTEM.is24Hour(tvIs24Hour = true))
        assertFalse(ClockFormat.SYSTEM.is24Hour(tvIs24Hour = false))
        assertTrue(ClockFormat.H24.is24Hour(tvIs24Hour = false))
        assertFalse(ClockFormat.H12.is24Hour(tvIs24Hour = true))
        assertEquals(ClockFormat.SYSTEM, ClockFormat.H12.next())
    }

    @Test
    fun largerCardsMeanFewerColumns() {
        assertEquals(listOf(6, 5, 4), CardSize.entries.map { it.allAppsColumns })
        assertEquals(listOf(5, 4, 3), CardSize.entries.map { it.favoriteColumns })
        assertEquals(CardSize.NORMAL, CardSize.fromName(null))
    }

    @Test
    fun startTabResolvesFromTheChoiceTheLastTabAndTheFavorites() {
        assertEquals(LauncherTab.FAVORITES, StartTab.AUTO.resolve(null, hasFavorites = true))
        assertEquals(LauncherTab.ALL_APPS, StartTab.AUTO.resolve(LauncherTab.FAVORITES, hasFavorites = false))
        assertEquals(LauncherTab.ALL_APPS, StartTab.ALL_APPS.resolve(LauncherTab.FAVORITES, hasFavorites = true))
        assertEquals(LauncherTab.ALL_APPS, StartTab.LAST.resolve(LauncherTab.ALL_APPS, hasFavorites = true))
        // Nothing remembered yet: the automatic choice
        assertEquals(LauncherTab.FAVORITES, StartTab.LAST.resolve(null, hasFavorites = true))
    }

    @Test
    fun backupRoundTripsEveryTypeAndLeavesOutWhatCannotTravel() {
        val prefs = mapOf<String, Any>(
            "favorites" to "com.a\ncom.b",
            "notice_seconds" to 8,
            "weather_enabled" to false,
            "veil" to "LIGHT",
            "big" to 1_700_000_000_000L,
            "ratio" to 0.5f,
            "weather_cache" to "12|3|1|Ankara|0",
            "background" to "image|content://pictures/42",
            "last_launched" to "com.a=1700000000000",
            "bg_rotation_day" to 20_000L,
            "custom_labels" to "com.a\tMy App",
            "bg_rotation" to "DAILY",
            "categories" to """[{"id":"c1","name":"Video","packages":["com.a"]}]""",
            "card_opacity" to "TRANSLUCENT",
            "number_shortcuts" to true,
            "auto_update_interval" to "WEEKLY",
            "custom_art" to "com.a\tfile:///local/cover.img",
            "pin_hash" to "deadbeef",
            "pin_salt" to "cafebabe",
            "lock_settings" to true,
            "locked_apps" to "com.a",
            "update_last_checked" to 1_700_000_000_000L,
            "update_last_notified" to "1.1.0"
        )
        val restored = Backup.decode(Backup.encode(prefs))!!
        assertEquals(
            prefs - "weather_cache" - "background" - "last_launched" - "bg_rotation_day" -
                "custom_art" - "pin_hash" - "pin_salt" - "lock_settings" - "locked_apps" -
                "update_last_checked" - "update_last_notified" - "big" - "ratio",
            restored
        )
        // A name OtagHome does not know is in the file but is not restored
        assertTrue(Backup.encode(prefs).contains("\"big\""))
        // A ready-made picture travels fine
        assertEquals("preset|OCEAN", Backup.decode(Backup.encode(mapOf("background" to "preset|OCEAN")))!!["background"])
    }

    @Test
    fun cardOpacityDigitShortcutsAndHomeTabCyclingWorkCleanly() {
        assertEquals(CardOpacity.TRANSLUCENT, CardOpacity.SOLID.next())
        assertEquals(CardOpacity.GLASS, CardOpacity.TRANSLUCENT.next())
        assertEquals(CardOpacity.SOLID, CardOpacity.GLASS.next())
        assertEquals(CardOpacity.SOLID, CardOpacity.fromName("UNKNOWN"))

        assertEquals(0, RemoteNavigation.favoriteIndexForDigit(1, favoriteCount = 3))
        assertEquals(2, RemoteNavigation.favoriteIndexForDigit(3, favoriteCount = 3))
        assertEquals(-1, RemoteNavigation.favoriteIndexForDigit(4, favoriteCount = 3))
        assertEquals(-1, RemoteNavigation.favoriteIndexForDigit(0, favoriteCount = 5))

        val cats = listOf("vid", "mus")
        assertEquals(HomeTab.AllApps, RemoteNavigation.nextTab(HomeTab.Favorites, cats, forward = true))
        assertEquals(HomeTab.Category("vid"), RemoteNavigation.nextTab(HomeTab.AllApps, cats, forward = true))
        assertEquals(HomeTab.Category("mus"), RemoteNavigation.nextTab(HomeTab.Category("vid"), cats, forward = true))
        assertEquals(HomeTab.Favorites, RemoteNavigation.nextTab(HomeTab.Category("mus"), cats, forward = true))
        assertEquals(HomeTab.Category("mus"), RemoteNavigation.nextTab(HomeTab.Favorites, cats, forward = false))
    }

    @Test
    fun tabSwitchesAndRemotePageJumpsClampToBounds() {
        assertEquals(LauncherTab.ALL_APPS, LauncherTab.FAVORITES.other())
        assertEquals(LauncherTab.FAVORITES, LauncherTab.ALL_APPS.other())

        assertEquals(-1, RemoteNavigation.pageJumpIndex(0, totalCount = 0, columns = 5, forward = true))
        assertEquals(10, RemoteNavigation.pageJumpIndex(0, totalCount = 24, columns = 5, forward = true))
        assertEquals(23, RemoteNavigation.pageJumpIndex(18, totalCount = 24, columns = 5, forward = true))
        assertEquals(2, RemoteNavigation.pageJumpIndex(12, totalCount = 24, columns = 5, forward = false))
        assertEquals(0, RemoteNavigation.pageJumpIndex(3, totalCount = 24, columns = 5, forward = false))
    }

    @Test
    fun foreignFilesAreNotBackups() {
        assertNull(Backup.decode("""{"format":"something-else","prefs":{}}"""))
        assertNull(Backup.decode("not json"))
    }

    @Test
    fun pinLockStaysOnThisTvWhenABackupIsRestored() {
        val prefs = mapOf<String, Any>(
            "pin_hash" to "abc", "pin_salt" to "def", "lock_settings" to true,
            "locked_apps" to "com.example.video", "pin_failures" to 3, "pin_locked_until" to 99L,
            "card_size" to "LARGE"
        )
        assertEquals(prefs - "card_size", Backup.lockEntries(prefs))
        assertTrue(Backup.lockEntries(mapOf("card_size" to "LARGE")).isEmpty())
        // None of it travels in a backup, and a hand-made backup cannot bring a lock of its own
        assertEquals(mapOf<String, Any>("card_size" to "LARGE"), Backup.decode(Backup.encode(prefs)))
        val forged = """{"format":"otaghome-backup","version":1,"prefs":{"pin_failures":{"t":"i","v":0},"locked_apps":{"t":"s","v":""}}}"""
        assertTrue(Backup.decode(forged)!!.isEmpty())
    }

    @Test
    fun aBackupValueOfTheWrongTypeIsLeftOut() {
        fun backup(entries: String) = """{"format":"otaghome-backup","version":1,"prefs":{$entries}}"""
        // A text setting given as a switch, a switch as text, a number as text: reading any of
        // them back as what it should be would stop OtagHome on every start
        val wrong = backup(
            """"favorites":{"t":"b","v":true},"show_names":{"t":"s","v":"yes"},"notice_seconds":{"t":"s","v":"8"},""" +
                """"weather_interval":{"t":"l","v":30},"accent":{"t":"i","v":255},"theme_mode":{"t":"f","v":1.5},""" +
                """"card_size":{"t":"s","v":"LARGE"}"""
        )
        assertEquals(mapOf<String, Any>("card_size" to "LARGE"), Backup.decode(wrong))
        // Every setting that travels is known by its type, the colours of both themes among them
        val settings = mapOf<String, Any>(
            "favorites" to "com.a", "app_order" to "com.a", "system_apps" to "ALL", "favorites_sort" to "NAME",
            "apps_sort" to "NAME", "weather_enabled" to true, "weather_place" to "Ankara|39.9|32.8|Ankara",
            "weather_ip_consent" to false, "weather_interval" to 30, "weather_unit" to "CELSIUS",
            "hidden_apps" to "com.b", "clock_format" to "H24", "card_size" to "SMALL", "show_names" to false,
            "start_tab" to "LAST", "last_tab" to "ALL_APPS", "media_controls" to false, "card_opacity" to "GLASS",
            "number_shortcuts" to false, "show_search" to false, "show_voice_search" to false, "show_inputs" to false,
            "show_network" to false, "auto_update_interval" to "DAILY", "custom_labels" to "com.a\tA",
            "categories" to "[]", "theme_mode" to "DARK", "background" to "solid|#FF000000", "bg_rotation" to "DAILY",
            "notice_seconds" to 8, "veil" to "LIGHT"
        ) + ColorRole.entries.flatMap { listOf(it.prefKey(true), it.prefKey(false)) }.associateWith { "#FF112233" }
        assertEquals(settings, Backup.decode(Backup.encode(settings)))
    }
}
