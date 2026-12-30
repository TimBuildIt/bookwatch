package com.bookwatch.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.platform.win32.Advapi32
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.ptr.IntByReference
import org.slf4j.LoggerFactory
import java.awt.Window
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

/** Makes the window's own bar dark or light like the rest of the system. The page inside does that by itself. */
object TitleBar {
    private interface Dwm : Library { fun DwmSetWindowAttribute(window: WinDef.HWND, attribute: Int, value: IntByReference, size: Int): Int }

    private const val KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize"
    private const val VALUE = "AppsUseLightTheme"
    private val windows = System.getProperty("os.name").startsWith("Windows")
    private val log = LoggerFactory.getLogger("bookwatch.window")

    val dark: Boolean get() = windows && runCatching { Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER, KEY, VALUE) == 0 }.getOrDefault(false)

    /** Call before [window] is shown, so that it doesn't flash in the other color. */
    fun follow(window: Window) {
        if (!windows) return
        if (!window.isDisplayable) window.addNotify()
        paint(window)
        thread(name = "title-bar", isDaemon = true) { runCatching { watch(window) }.onFailure { log.info("Can't follow the Windows colors: {}", it.toString()) } }
    }

    private fun paint(window: Window) = runCatching {
        val h = WinDef.HWND(Native.getWindowPointer(window)); val on = IntByReference(if (dark) 1 else 0)
        val dwm = Native.load("dwmapi", Dwm::class.java)
        // 20 since Windows 10 of 2020; the ones just before it used 19.
        if (dwm.DwmSetWindowAttribute(h, 20, on, 4) != 0) dwm.DwmSetWindowAttribute(h, 19, on, 4)
        // Windows 10 only draws the bar again when the window becomes active or not.
        if (window.isVisible) {
            val active = window.isActive
            listOf(!active, active).forEach { User32.INSTANCE.SendMessage(h, 0x0086, WinDef.WPARAM(if (it) 1 else 0), WinDef.LPARAM(0)) }
        }
    }.onFailure { log.info("Can't color the title bar: {}", it.toString()) }

    /** Sleeps until Windows says the setting was changed. */
    private fun watch(window: Window) {
        val key = Advapi32Util.registryGetKey(WinReg.HKEY_CURRENT_USER, KEY, WinNT.KEY_READ).value
        var was = dark
        while (Advapi32.INSTANCE.RegNotifyChangeKeyValue(key, false, WinNT.REG_NOTIFY_CHANGE_LAST_SET, null, false) == 0) {
            if (dark != was) { was = dark; SwingUtilities.invokeLater { paint(window) } }
        }
    }
}
