package app.fukreader.desktop

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.fukreader.engine.Engine
import app.fukreader.engine.GoogleDesktopAuth
import app.fukreader.engine.Keychain
import app.fukreader.engine.Windows
import app.fukreader.engine.WindowsVault
import app.fukreader.engine.desktopPlatform
import app.fukreader.engine.drive.SimulatedAuth
import app.fukreader.engine.driveHttp
import app.fukreader.engine.archive.isComicFile
import app.fukreader.engine.library.LocalFile
import app.fukreader.engine.library.LocalRoot
import app.fukreader.engine.onWindows
import app.fukreader.ui.app.App
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.Host
import app.fukreader.ui.app.LocalWindowDrag
import app.fukreader.ui.app.Screen
import app.fukreader.ui.design.Ink
import app.fukreader.ui.platform.shrinkImage
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.EventQueue
import java.awt.Frame
import java.awt.Image
import java.awt.MouseInfo
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetDropEvent
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.io.File
import java.net.URI
import java.util.Properties
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.UIManager

private const val APP = "app.fukreader"

// "./gradlew :desktopApp:run -Psimulate" points the app at the simulated Drive, with its own library.
private val simulated: String? = System.getProperty("fukreader.drive")
private val home = File(System.getProperty("user.home"))
private val folder = if (simulated != null) "$APP.simulated" else APP
private val local by lazy { File(System.getenv("LOCALAPPDATA") ?: "$home/AppData/Local", folder) }
private val data = if (onWindows) File(local, "data") else File(home, "Library/Application Support/$folder")
private val cache = if (onWindows) File(local, "cache") else File(home, "Library/Caches/$folder")

private fun createEngine(): Engine {
    val auth = if (simulated != null) SimulatedAuth(File(data, "library.db").exists()) else {
        val ids = Properties().apply { object {}.javaClass.getResourceAsStream("/oauth.properties")?.use { load(it) } }
        GoogleDesktopAuth(ids.getProperty("clientId", ""), ids.getProperty("clientSecret", ""), driveHttp(), if (onWindows) WindowsVault(File(data, "google-drive.key")) else Keychain(APP), { Desktop.getDesktop().browse(URI(it)) })
    }
    return Engine(desktopPlatform(data, cache, auth, { b, w -> shrinkImage(b, w) }, simulated ?: "https://www.googleapis.com"))
}

private fun comics(files: List<File>): List<LocalFile> = files.filter { it.isFile && isComicFile(it.name) }.map { LocalFile(it.name, it.absolutePath, it.absoluteFile.parentFile?.name, it.length(), it.lastModified()) }
private fun roots(files: List<File>): List<LocalRoot> = files.filter { it.isDirectory }.map { LocalRoot(it.absolutePath, it.name.ifEmpty { it.path }) } // a whole drive, such as D:, has no name

private class DesktopHost(private val window: () -> Frame?, private val state: WindowState) : Host {
    override val deviceName = if (onWindows) "this PC" else "this Mac"
    override val searchKeys = if (onWindows) "Ctrl F" else "⌘F"
    override val buttonsInBar = !onWindows
    override val fullscreen get() = state.placement == WindowPlacement.Fullscreen
    override fun toggleFullscreen() { state.placement = if (fullscreen) WindowPlacement.Floating else WindowPlacement.Fullscreen }
    override fun openUrl(url: String) = Desktop.getDesktop().browse(URI(url))
    override suspend fun pickComics(): List<LocalFile> {
        val dialog = FileDialog(window(), "Open comics", FileDialog.LOAD).apply { isMultipleMode = true; setFilenameFilter { _, n -> isComicFile(n) }; if (onWindows) file = "*.cbz;*.cbr"; isVisible = true } // Windows ignores the filter, but takes a pattern
        return comics(dialog.files.toList())
    }
    override suspend fun pickFolders(): List<LocalRoot> {
        if (onWindows) { // Java can't open Windows' own folder panel
            val chooser = JFileChooser().apply { dialogTitle = "Add folders"; fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; isMultiSelectionEnabled = true }
            return if (chooser.showDialog(window(), "Add") == JFileChooser.APPROVE_OPTION) roots(chooser.selectedFiles.toList()) else emptyList()
        }
        // The Mac's own panel; ⌘ or shift picks several folders.
        System.setProperty("apple.awt.fileDialogForDirectories", "true")
        try { return roots(FileDialog(window(), "Add folders", FileDialog.LOAD).apply { isMultipleMode = true; isVisible = true }.files.toList()) } finally { System.setProperty("apple.awt.fileDialogForDirectories", "false") }
    }
}

/** ⌘ on the Mac, Ctrl on Windows. There, Ctrl with Alt is AltGr, which types characters. */
private val KeyEvent.isShortcut get() = if (onWindows) isCtrlPressed && !isAltPressed else isMetaPressed

fun main(args: Array<String>) {
    System.getProperty("fukreader.measure")?.let { check(File(it)); kotlin.system.exitProcess(0) }
    System.setProperty("apple.awt.application.name", "FU#K READER"); System.setProperty("apple.awt.application.appearance", "NSAppearanceNameDarkAqua")
    System.setProperty("sun.awt.disablegrab", "true")
    val opened = ArrayList<File>(); var receive: ((List<File>) -> Unit)? = null
    fun open(files: List<File>) { receive?.invoke(files) ?: opened.addAll(files) }
    // Double-clicking a .cbz: Finder tells the running app, Windows starts the app again with the file's name.
    if (onWindows) {
        val files = args.map(::File); if (!OnlyRun(data).claim(files) { EventQueue.invokeLater { open(it) } }) kotlin.system.exitProcess(0)
        opened += files; runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
    } else runCatching { Desktop.getDesktop().setOpenFileHandler { e -> open(e.files) } }
    val engine = createEngine()
    application {
        val state = rememberWindowState(size = DpSize(1280.dp, 800.dp)); var frame by remember { mutableStateOf<Frame?>(null) }
        val scope = rememberCoroutineScope(); val model = remember { AppModel(engine, DesktopHost({ frame }, state), scope) }
        Window(
            ::exitApplication, state, title = "FU#K READER", icon = null,
            onPreviewKeyEvent = { e ->
                val reading = model.screen is Screen.Reader
                when {
                    e.type == KeyEventType.KeyDown && e.isShortcut && e.key == Key.F && !reading -> { runCatching { model.searchRequester.requestFocus() }; true }
                    e.type == KeyEventType.KeyDown && e.isShortcut && e.key == Key.O -> { model.adding = true; true }
                    e.type == KeyEventType.KeyDown && e.isShortcut && e.key == Key.R -> { model.syncNow(); true }
                    e.type == KeyEventType.KeyDown && e.isShortcut && e.key == Key.Comma -> { model.tab(Screen.Settings); true }
                    e.isShortcut -> false
                    reading -> model.onReaderKey?.invoke(e) ?: false
                    e.type == KeyEventType.KeyDown && e.key == Key.Escape -> { if (model.ask != null || model.adding || model.picking != null) model.back() else if (model.query.isNotEmpty()) model.query = "" else if (model.canGoBack) model.back(); true }
                    else -> false
                }
            },
        ) {
            DisposableEffect(window) {
                frame = window; window.minimumSize = java.awt.Dimension(420, 600); window.background = java.awt.Color(0x0D0D0F)
                window.rootPane.putClientProperty("apple.awt.fullWindowContent", true); window.rootPane.putClientProperty("apple.awt.transparentTitleBar", true); window.rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
                fun add(files: List<File>) = model.act {
                    val found = comics(files); val folders = roots(files); if (found.isEmpty() && folders.isEmpty()) { model.notice = "Only .cbz and .cbr files can be opened"; return@act }
                    model.addFiles(found); model.addRoots(folders)
                }
                if (onWindows) {
                    ImageIO.read(object {}.javaClass.getResource("/icon.png")).let { i -> window.iconImages = listOf(16, 20, 24, 32, 48, 64, 256).map { i.getScaledInstance(it, it, Image.SCALE_SMOOTH) } }
                    Windows.darkTitleBar(window, Ink.Sidebar.toArgb())
                }
                receive = { if (it.isNotEmpty()) add(it); state.isMinimized = false; window.toFront() }; if (opened.isNotEmpty()) { add(opened.toList()); opened.clear() }
                window.contentPane.dropTarget = object : DropTarget() {
                    override fun drop(e: DropTargetDropEvent) {
                        e.acceptDrop(DnDConstants.ACTION_COPY)
                        @Suppress("UNCHECKED_CAST") val files = runCatching { e.transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<File> }.getOrDefault(emptyList())
                        e.dropComplete(true); add(files)
                    }
                }
                val focus = object : WindowFocusListener { override fun windowGainedFocus(e: WindowEvent) { if (model.screen != null) engine.onForeground() }; override fun windowLostFocus(e: WindowEvent) = Unit }
                window.addWindowFocusListener(focus); onDispose { window.removeWindowFocusListener(focus) }
            }
            // On the Mac, the bars at the top double as the title bar: drag to move, double-click to zoom.
            val drag = if (onWindows) Modifier else Modifier.pointerInput(Unit) {
                var last = 0L
                awaitEachGesture {
                    val down = awaitFirstDown(); if (state.placement == WindowPlacement.Fullscreen) return@awaitEachGesture
                    if (down.uptimeMillis - last < 320) { state.placement = if (state.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized; last = 0; return@awaitEachGesture }
                    last = down.uptimeMillis; val from = MouseInfo.getPointerInfo().location; val at = window.location
                    while (awaitPointerEvent().changes.any { it.pressed }) { val now = MouseInfo.getPointerInfo().location; if (now != from) window.setLocation(at.x + now.x - from.x, at.y + now.y - from.y) }
                }
            }
            CompositionLocalProvider(LocalWindowDrag provides drag) { App(model) }
            if (System.getProperty("fukreader.perf") != null) Perf(model)
        }
    }
}
