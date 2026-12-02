package com.berkbb.otaghome

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TypeSafePrefsTest {

    /** Reads as Android's own preferences do: a value of another type is a ClassCastException. */
    private class StoredPrefs(private val values: Map<String, Any>) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = (values[key] ?: defValue) as String?
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (values[key] ?: defValues) as MutableSet<String>?
        override fun getInt(key: String?, defValue: Int): Int = (values[key] ?: defValue) as Int
        override fun getLong(key: String?, defValue: Long): Long = (values[key] ?: defValue) as Long
        override fun getFloat(key: String?, defValue: Float): Float = (values[key] ?: defValue) as Float
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (values[key] ?: defValue) as Boolean
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    @Test
    fun aValueOfAnotherTypeReadsAsTheDefaultInsteadOfStoppingTheApp() {
        val stored = StoredPrefs(
            mapOf("favorites" to true, "show_names" to "yes", "notice_seconds" to "8", "bg_rotation_day" to 3, "ratio" to 1L)
        )
        // What the launcher did before: the first read of a wrong type threw at start
        assertThrows(ClassCastException::class.java) { stored.getString("favorites", null) }
        assertThrows(ClassCastException::class.java) { stored.getBoolean("show_names", true) }

        val prefs = TypeSafePrefs(stored)
        assertNull(prefs.getString("favorites", null))
        assertTrue(prefs.getBoolean("show_names", true))
        assertEquals(5, prefs.getInt("notice_seconds", 5))
        assertEquals(-1L, prefs.getLong("bg_rotation_day", -1L))
        assertEquals(0.5f, prefs.getFloat("ratio", 0.5f))
        assertNull(prefs.getStringSet("favorites", null))
    }

    @Test
    fun valuesOfTheRightTypeAreReadAsStored() {
        val prefs = TypeSafePrefs(
            StoredPrefs(mapOf("favorites" to "com.a", "show_names" to false, "notice_seconds" to 8, "bg_rotation_day" to 20_000L, "pin_hash" to "abc"))
        )
        assertEquals("com.a", prefs.getString("favorites", null))
        assertFalse(prefs.getBoolean("show_names", true))
        assertEquals(8, prefs.getInt("notice_seconds", 5))
        assertEquals(20_000L, prefs.getLong("bg_rotation_day", -1L))
        assertEquals("abc", prefs.getString("pin_hash", null))
        assertTrue(prefs.contains("pin_hash"))
        assertFalse(prefs.contains("pin_salt"))
        assertEquals(5, prefs.all.size)
    }
}
