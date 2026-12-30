package com.bookwatch.desktop

import me.friwi.jcefmaven.CefAppBuilder
import org.cef.CefApp
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.callback.CefBeforeDownloadCallback
import org.cef.callback.CefDownloadItem
import org.cef.callback.CefJSDialogCallback
import org.cef.handler.CefDownloadHandlerAdapter
import org.cef.handler.CefJSDialogHandlerAdapter
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.network.CefRequest
import org.slf4j.LoggerFactory
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Desktop
import java.awt.Dimension
import java.awt.Font
import java.awt.Frame
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.util.Properties
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.UIManager
import kotlin.system.exitProcess

fun main() {
    System.setProperty("apple.awt.application.appearance", "system") // The same for the bar on a Mac.
    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) } // Questions look like those of other programs.
    val folder = homeFolder().apply { mkdirs() }
    System.setProperty("bookwatch.log", File(folder, "bookwatch.log").absolutePath)
    val portFile = File(folder, "port")
    // Two of them on the same books would get in each other's way, so a second start only brings up the first.
    val lock = RandomAccessFile(File(folder, "lock"), "rw").channel.tryLock()
    if (lock == null) {
        runCatching { (URI("http://127.0.0.1:${portFile.readText().trim()}/show").toURL().openConnection() as HttpURLConnection).apply { connectTimeout = 3_000; readTimeout = 3_000 }.responseCode }
        exitProcess(0)
    }
    try { Window(folder, portFile).open() } catch (e: Throwable) {
        LoggerFactory.getLogger("bookwatch").error("BookWatch couldn't start", e)
        JOptionPane.showMessageDialog(null, "BookWatch couldn't start.\n${e.message ?: e}\n\nThe file bookwatch.log in $folder says more. Your books are not affected.", "BookWatch", JOptionPane.ERROR_MESSAGE)
        exitProcess(1)
    }
}

private class Window(private val folder: File, portFile: File) {
    private var browser: CefBrowser? = null
    private var closing = false
    private val frame = JFrame("BookWatch")
    private val program = Program(folder, if (System.getProperty("os.name").startsWith("Windows")) WindowsSecrets(File(folder, "logins")) else ForgetfulSecrets()) { browser?.let { it.executeJavaScript("dispatchEvent(new Event('news'))", it.url, 0) } }
    private val service = Service(program) { SwingUtilities.invokeLater { if (frame.extendedState and Frame.ICONIFIED != 0) frame.extendedState = Frame.NORMAL; frame.isVisible = true; frame.toFront() } }
    private val placeFile = File(folder, "window.properties")

    init { portFile.writeText("${service.port}") }

    fun open() {
        SwingUtilities.invokeAndWait {
            frame.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
            frame.iconImages = listOf(16, 32, 48, 128, 256).map(::icon)
            frame.minimumSize = Dimension(480, 400)
            place()
            TitleBar.follow(frame)
            frame.contentPane.background = if (TitleBar.dark) Color(0x0B, 0x0B, 0x0B) else Color(0xF1, 0xF3, 0xF4)
            frame.contentPane.add(JLabel("Opening BookWatch…", SwingConstants.CENTER).apply { foreground = if (TitleBar.dark) Color.WHITE else Color(0x19, 0x19, 0x19); font = Font(Font.SANS_SERIF, Font.PLAIN, 18) }, BorderLayout.CENTER)
            frame.addWindowListener(object : WindowAdapter() {
                override fun windowClosing(e: WindowEvent) = close()
                override fun windowActivated(e: WindowEvent) = program.syncer.opened()
            })
            frame.isVisible = true
        }
        program.start()
        service.start()

        val packed = System.getProperty("bookwatch.browser")?.let(::File)?.takeIf { File(it, "install.lock").exists() }
        val builder = CefAppBuilder()
        builder.setInstallDir(packed ?: File(folder, "browser"))
        builder.cefSettings.windowless_rendering_enabled = false
        builder.cefSettings.root_cache_path = File(folder, "browser-data").absolutePath
        builder.cefSettings.cache_path = File(folder, "browser-data/main").absolutePath
        // For testing the window: lets a program on this computer look into it. Off unless it is asked for at the start.
        System.getProperty("bookwatch.debug")?.toIntOrNull()?.let { builder.addJcefArgs("--remote-debugging-port=$it", "--remote-allow-origins=*") }
        val client = builder.build().createClient()
        client.addLifeSpanHandler(object : CefLifeSpanHandlerAdapter() {
            // Links to other sites belong in the person's own browser; pictures and PDFs may open a window here.
            override fun onBeforePopup(b: CefBrowser, f: CefFrame, url: String, name: String?): Boolean = if (ours(url)) false else { outside(url); true }
        })
        client.addJSDialogHandler(object : CefJSDialogHandlerAdapter() {
            override fun onBeforeUnloadDialog(b: CefBrowser, text: String?, reload: Boolean, answer: CefJSDialogCallback): Boolean {
                SwingUtilities.invokeLater {
                    val choices = arrayOf(if (reload) "Leave without saving" else "Close without saving", "Go back")
                    val go = JOptionPane.showOptionDialog(frame, "Something on this page isn't saved yet.", "BookWatch", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, choices, choices[1]) == 0
                    if (!go) closing = false
                    answer.Continue(go, "")
                }
                return true
            }
        })
        client.addRequestHandler(object : CefRequestHandlerAdapter() {
            override fun onBeforeBrowse(b: CefBrowser, f: CefFrame, r: CefRequest, gesture: Boolean, redirect: Boolean): Boolean = if (ours(r.url)) false else { outside(r.url); true }
        })
        client.addDownloadHandler(object : CefDownloadHandlerAdapter() {
            override fun onBeforeDownload(b: CefBrowser, item: CefDownloadItem, name: String, go: CefBeforeDownloadCallback): Boolean { go.Continue(File(File(System.getProperty("user.home"), "Downloads"), name).absolutePath, true); return true }
        })
        val b = client.createBrowser(service.door, false, false)
        browser = b
        SwingUtilities.invokeLater {
            frame.contentPane.removeAll(); frame.contentPane.add(b.uiComponent, BorderLayout.CENTER); frame.contentPane.validate()
        }
    }

    private fun ours(url: String) = url.startsWith(service.address + "/") || url.startsWith("blob:${service.address}/") || url == "about:blank"
    private fun outside(url: String) { if (Regex("(https?|mailto|tel):.*").matches(url)) runCatching { Desktop.getDesktop().browse(URI(url)) } }

    /** The page is asked first, because something on it may not be saved. When it agrees, the browser closes the window once more. */
    private fun close() {
        val b = browser ?: return finish()
        if (!closing) { closing = true; b.close(false); return }
        b.setCloseAllowed()
        b.close(true)
        finish()
    }

    private fun finish() {
        runCatching {
            Properties().apply { val r = frame.bounds; put("x", "${r.x}"); put("y", "${r.y}"); put("w", "${r.width}"); put("h", "${r.height}"); put("max", "${frame.extendedState and Frame.MAXIMIZED_BOTH == Frame.MAXIMIZED_BOTH}") }
                .also { p -> placeFile.outputStream().use { p.store(it, null) } }
        }
        frame.isVisible = false
        Thread {
            service.stop(); program.stop()
            runCatching { CefApp.getInstance().dispose() }
            exitProcess(0)
        }.start()
    }

    private fun place() {
        val p = Properties().apply { if (placeFile.isFile) runCatching { placeFile.inputStream().use(::load) } }
        fun n(k: String) = p.getProperty(k)?.toIntOrNull()
        val w = n("w") ?: 1280; val h = n("h") ?: 860; val x = n("x"); val y = n("y")
        frame.setSize(w, h)
        // A screen that was there last time may not be now.
        val there = x != null && y != null && java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.any { it.defaultConfiguration.bounds.contains(x + 40, y + 20) }
        if (there) frame.setLocation(x!!, y!!) else frame.setLocationRelativeTo(null)
        if (p.getProperty("max") == "true") frame.extendedState = Frame.MAXIMIZED_BOTH
    }
}

/** The same book as on the phone and the web page. */
fun icon(size: Int): java.awt.image.BufferedImage {
    val i = java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB); val g = i.createGraphics()
    g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
    g.scale(size / 24.0, size / 24.0)
    g.color = Color(0x2E, 0x7D, 0x32); g.fill(java.awt.geom.Rectangle2D.Double(0.0, 0.0, 24.0, 24.0))
    g.color = Color.WHITE; g.fill(java.awt.geom.Rectangle2D.Double(4.5, 5.0, 7.0, 14.0)); g.fill(java.awt.geom.Rectangle2D.Double(12.5, 5.0, 7.0, 14.0))
    g.color = Color(0x2E, 0x7D, 0x32); g.stroke = java.awt.BasicStroke(1.6f)
    g.draw(java.awt.geom.Path2D.Double().apply { moveTo(14.0, 12.0); lineTo(15.6, 13.8); lineTo(18.2, 10.2) })
    g.dispose(); return i
}
