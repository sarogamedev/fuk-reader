package app.fukreader.engine

import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.ptr.IntByReference
import java.awt.Window
import java.io.File

val onWindows = System.getProperty("os.name").startsWith("Windows")

/** Stores the sign-in in a file only this Windows account can decrypt (DPAPI, which is also behind the Credential Manager). */
class WindowsVault(private val file: File) : SecretStore {
    override fun read(): String? = runCatching { if (file.exists()) Crypt32Util.cryptUnprotectData(file.readBytes()).decodeToString() else null }.getOrNull()
    override fun write(secret: String?) {
        if (secret == null) file.delete() else { file.parentFile.mkdirs(); file.writeBytes(Crypt32Util.cryptProtectData(secret.encodeToByteArray())) }
    }
}

/** The few Windows calls Java has no way to make. */
object Windows {
    /** Settings → Accessibility → Visual effects → Animation effects is off. */
    fun reducesMotion(): Boolean = runCatching {
        val on = IntByReference(1); call("user32", "SystemParametersInfoW", 0x1042 /* SPI_GETCLIENTAREAANIMATION */, 0, on.pointer, 0) != 0 && on.value == 0
    }.getOrDefault(false)

    /** A dark title bar; on Windows 11 in exactly the colour [rgb]. Older versions ignore what they don't know. */
    fun darkTitleBar(window: Window, rgb: Int) {
        runCatching {
            val w = Native.getWindowPointer(window); fun set(what: Int, value: Int) = call("dwmapi", "DwmSetWindowAttribute", w, what, IntByReference(value).pointer, 4)
            set(20 /* DWMWA_USE_IMMERSIVE_DARK_MODE */, 1)
            set(35 /* DWMWA_CAPTION_COLOR, as 0xBBGGRR */, (rgb and 0xFF shl 16) or (rgb and 0xFF00) or (rgb shr 16 and 0xFF))
        }
    }

    /** Lets the copy of the app that is already open come to the front. Windows only allows that if the newest program says so. */
    fun letOthersComeForward() { runCatching { call("user32", "AllowSetForegroundWindow", -1) } }

    private fun call(library: String, function: String, vararg args: Any?): Int = NativeLibrary.getInstance(library).getFunction(function).invokeInt(args)
}
