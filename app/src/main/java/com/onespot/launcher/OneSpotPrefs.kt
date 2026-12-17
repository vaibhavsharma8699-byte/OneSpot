package com.onespot.launcher

import android.content.Context
import android.content.SharedPreferences

enum class LockscreenContactsMode(val key: String, val label: String) {
    STARRED("starred", "Starred Only"),
    ALL("all", "All Contacts"),
    HIDDEN("hidden", "Hidden");

    companion object {
        fun fromKey(key: String?): LockscreenContactsMode =
            entries.firstOrNull { it.key == key } ?: STARRED
    }
}

enum class SurfaceStyle(val key: String, val label: String) {
    LIQUID_GLASS("glass", "Liquid Glass"),
    SOLID_ONEUI("solid", "Solid One UI");

    companion object {
        fun fromKey(key: String?): SurfaceStyle =
            entries.firstOrNull { it.key == key } ?: LIQUID_GLASS
    }
}

object OneSpotPrefs {
    private const val PREFS_NAME = "onespot_prefs"

    private const val KEY_ALLOW_LOCKSCREEN = "allow_on_lockscreen"
    private const val KEY_LOCK_DIRECT_CALL = "lockscreen_direct_call"
    private const val KEY_LOCK_CONTACTS = "lockscreen_contacts_mode"
    private const val KEY_LOCK_NUMERIC_DIAL = "lockscreen_numeric_dial"
    private const val KEY_LOCK_SHOW_APPS = "lockscreen_show_apps"
    private const val KEY_LOCK_SHOW_ACTIONS = "lockscreen_show_actions"
    private const val KEY_LOCK_UNSAFE_RADIOS = "lockscreen_allow_radio_off"
    private const val KEY_LOCK_CALCULATOR = "lockscreen_calculator"
    private const val KEY_LOCK_WEB_SEARCH = "lockscreen_web_search"
    private const val KEY_LOCK_SHOW_FILES = "lockscreen_show_files"

    private const val KEY_SURFACE_STYLE = "surface_style"
    private const val KEY_APP_COLUMNS = "app_grid_columns"
    private const val KEY_AUTO_KEYBOARD = "auto_open_keyboard"
    private const val KEY_SHOW_SUGGESTIONS = "show_empty_suggestions"
    private const val KEY_LAUNCHER_OPENS_SEARCH = "launcher_opens_search"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAllowOnLockscreen(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ALLOW_LOCKSCREEN, true)

    fun setAllowOnLockscreen(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_ALLOW_LOCKSCREEN, value).apply()
    }

    fun isLockscreenDirectCall(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCK_DIRECT_CALL, true)

    fun setLockscreenDirectCall(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCK_DIRECT_CALL, value).apply()
    }

    fun getLockscreenContactsMode(context: Context): LockscreenContactsMode =
        LockscreenContactsMode.fromKey(prefs(context).getString(KEY_LOCK_CONTACTS, LockscreenContactsMode.STARRED.key))

    fun setLockscreenContactsMode(context: Context, mode: LockscreenContactsMode) {
        prefs(context).edit().putString(KEY_LOCK_CONTACTS, mode.key).apply()
    }

    fun isLockscreenNumericDial(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCK_NUMERIC_DIAL, true)

    fun setLockscreenNumericDial(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCK_NUMERIC_DIAL, value).apply()
    }

    fun isLockscreenShowApps(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCK_SHOW_APPS, true)

    fun setLockscreenShowApps(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCK_SHOW_APPS, value).apply()
    }

    fun isLockscreenShowActions(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCK_SHOW_ACTIONS, true)

    fun setLockscreenShowActions(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCK_SHOW_ACTIONS, value).apply()
    }

    fun isLockscreenAllowRadioOff(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCK_UNSAFE_RADIOS, false)

    fun setLockscreenAllowRadioOff(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCK_UNSAFE_RADIOS, value).apply()
    }

    fun isLockscreenCalculator(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCK_CALCULATOR, true)

    fun setLockscreenCalculator(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCK_CALCULATOR, value).apply()
    }

    fun isLockscreenWebSearch(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCK_WEB_SEARCH, true)

    fun setLockscreenWebSearch(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCK_WEB_SEARCH, value).apply()
    }

    fun isLockscreenShowFiles(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCK_SHOW_FILES, false)

    fun setLockscreenShowFiles(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCK_SHOW_FILES, value).apply()
    }

    fun getSurfaceStyle(context: Context): SurfaceStyle =
        SurfaceStyle.fromKey(prefs(context).getString(KEY_SURFACE_STYLE, SurfaceStyle.LIQUID_GLASS.key))

    fun setSurfaceStyle(context: Context, style: SurfaceStyle) {
        prefs(context).edit().putString(KEY_SURFACE_STYLE, style.key).apply()
    }

    fun getAppColumns(context: Context): Int =
        prefs(context).getInt(KEY_APP_COLUMNS, 4).coerceIn(4, 5)

    fun setAppColumns(context: Context, columns: Int) {
        prefs(context).edit().putInt(KEY_APP_COLUMNS, columns.coerceIn(4, 5)).apply()
    }

    fun isAutoOpenKeyboard(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_KEYBOARD, true)

    fun setAutoOpenKeyboard(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_KEYBOARD, value).apply()
    }

    fun isShowSuggestions(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_SUGGESTIONS, true)

    fun setShowSuggestions(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW_SUGGESTIONS, value).apply()
    }

    fun isLauncherOpensSearch(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LAUNCHER_OPENS_SEARCH, false)

    fun setLauncherOpensSearch(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_LAUNCHER_OPENS_SEARCH, value).apply()
    }
}
