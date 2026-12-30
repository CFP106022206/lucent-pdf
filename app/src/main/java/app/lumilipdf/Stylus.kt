package app.lumilipdf

import android.content.Context
import android.content.SharedPreferences
import android.hardware.input.InputManager
import android.view.InputDevice
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 设置 → 仅用触控笔绘图. Off by default; the first time a stylus shows up (one connected, or its
 * tip touching or hovering over the pages) it turns on by itself, once: turned off after that, it
 * stays off. While on, only the stylus draws in markup mode; fingers scroll and zoom as when not
 * marking up, and a palm resting on the screen leaves nothing. Shared with the browser's reader
 * (kept in the reader's own preferences file in both apps).
 */
object Stylus {
    /** Only a stylus draws (see above). */
    var only by mutableStateOf(false)
        private set

    private var sp: SharedPreferences? = null
    private var seen = false

    /** Reads the setting (once) and watches for a stylus being connected. */
    fun load(context: Context) {
        if (sp != null) return
        val app = context.applicationContext
        val p = app.getSharedPreferences("lumilipdf", Context.MODE_PRIVATE)
        sp = p
        only = p.getBoolean("stylus_only", false)
        seen = p.getBoolean("stylus_seen", false)
        if (seen) return
        val im = app.getSystemService(InputManager::class.java) ?: return
        fun check(id: Int) {
            // a built-in screen may say it takes a stylus whether one is there or not: only a
            // connected one (Bluetooth, keyboard cover) counts
            val d = im.getInputDevice(id) ?: return
            if (d.isExternal && d.supportsSource(InputDevice.SOURCE_STYLUS)) noticed(app)
        }
        im.inputDeviceIds.forEach(::check)
        if (!seen) im.registerInputDeviceListener(object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) {
                check(id)
                if (seen) im.unregisterInputDeviceListener(this)
            }
            override fun onInputDeviceRemoved(id: Int) {}
            override fun onInputDeviceChanged(id: Int) {}
        }, null)
    }

    fun set(on: Boolean) {
        only = on
        sp?.edit()?.putBoolean("stylus_only", on)?.apply()
    }

    /** A stylus was used or connected: the first time ever, [only] turns on (and says so). */
    fun noticed(context: Context) {
        load(context)
        if (seen) return
        seen = true
        sp?.edit()?.putBoolean("stylus_seen", true)?.apply()
        if (!only) {
            set(true)
            Toast.makeText(context.applicationContext, context.getString(R.string.stylus_only_auto), Toast.LENGTH_LONG).show()
        }
    }
}
