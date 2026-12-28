package com.bookwatch.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.DayOfWeek

enum class ColorSource(val label: String) { App("BookWatch colors"), Phone("Match phone (Material You)") }
enum class DarkMode(val label: String) { System("Follow phone"), Light("Light"), Dark("Dark") }
enum class ClockFormat(val label: String) { System("Follow phone"), H12("12-hour"), H24("24-hour") }

data class AppSettings(
    val colors: ColorSource = ColorSource.App,
    val darkMode: DarkMode = DarkMode.System,
    /** Dark mode uses true black (for OLED screens). */
    val pureBlack: Boolean = false,
    val holidayThemes: Boolean = true,
    val clock: ClockFormat = ClockFormat.System,
    val firstDayOfWeek: DayOfWeek = DayOfWeek.MONDAY,
    val timerNotification: Boolean = true,
    val reminders: Boolean = true,
    /** Ask GitHub once a day, when the app opens, whether a newer version is out. */
    val checkUpdates: Boolean = true,
    /** The company new things go to unless another is picked: the last one used. */
    val company: String? = null,
    /** The vehicle fuel was last added to. */
    val vehicle: String? = null,
    /** A folder on the phone whose pictures and PDFs are read as receipts, and the company they are for. */
    val receiptFolder: String? = null,
    val receiptCompany: String? = null,
)

/** Choices for this phone only, so they aren't in the synced database. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = state
    val now get() = state.value

    fun update(change: (AppSettings) -> AppSettings) {
        val s = change(state.value)
        prefs.edit().putString("colors", s.colors.name).putString("darkMode", s.darkMode.name).putBoolean("pureBlack", s.pureBlack).putBoolean("holidayThemes", s.holidayThemes)
            .putString("clock", s.clock.name).putString("firstDayOfWeek", s.firstDayOfWeek.name).putBoolean("timerNotification", s.timerNotification).putBoolean("reminders", s.reminders).putBoolean("checkUpdates", s.checkUpdates)
            .putString("company", s.company).putString("vehicle", s.vehicle).putString("receiptFolder", s.receiptFolder).putString("receiptCompany", s.receiptCompany).apply()
        state.value = s
    }

    private inline fun <reified T : Enum<T>> pick(key: String, default: T): T = enumValues<T>().firstOrNull { it.name == prefs.getString(key, null) } ?: default
    private fun read() = AppSettings(
        pick("colors", ColorSource.App), pick("darkMode", DarkMode.System), prefs.getBoolean("pureBlack", false), prefs.getBoolean("holidayThemes", true), pick("clock", ClockFormat.System),
        pick("firstDayOfWeek", DayOfWeek.MONDAY), prefs.getBoolean("timerNotification", true), prefs.getBoolean("reminders", true), prefs.getBoolean("checkUpdates", true),
        prefs.getString("company", null), prefs.getString("vehicle", null), prefs.getString("receiptFolder", null), prefs.getString("receiptCompany", null),
    )
}
