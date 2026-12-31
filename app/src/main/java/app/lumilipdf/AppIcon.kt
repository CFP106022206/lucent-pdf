package app.lumilipdf

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * The home screen icon, dark or light, picked in Settings. Android has no icon of its own for
 * dark mode, so the manifest has two launcher entries (aliases of MainActivity, one icon each)
 * and only one is enabled.
 *
 * Turning off the entry the app was opened from closes the app (the system finishes the windows
 * opened through it, whatever DONT_KILL_APP says), so the choice is kept and only made when the
 * user leaves the app (home, recents, or backing out of it): see [applyPending]. The launcher can
 * then take a few seconds, and some take the icon off the home screen (it stays in the app list).
 */
object AppIcon {
    private fun dark(ctx: Context) = ComponentName(ctx, "app.lumilipdf.LauncherDark")
    private fun light(ctx: Context) = ComponentName(ctx, "app.lumilipdf.LauncherLight")
    private fun sp(ctx: Context) = ctx.getSharedPreferences("lumilipdf", Context.MODE_PRIVATE)
    private const val Pending = "icon_light_pending"

    /** The light icon is the one shown now. */
    private fun isLight(ctx: Context): Boolean =
        ctx.packageManager.getComponentEnabledSetting(light(ctx)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** The icon picked: the one shown, or the one it will change to. */
    fun chosenLight(ctx: Context): Boolean {
        val p = sp(ctx)
        return if (p.contains(Pending)) p.getBoolean(Pending, false) else isLight(ctx)
    }

    /** Picks the icon; it changes when the user leaves the app. */
    fun choose(ctx: Context, on: Boolean) {
        val p = sp(ctx).edit()
        if (on == isLight(ctx)) p.remove(Pending) else p.putBoolean(Pending, on)
        p.apply()
    }

    /** Makes the change picked, if any (the app is going to the background or closing). */
    fun applyPending(ctx: Context) {
        val p = sp(ctx)
        if (!p.contains(Pending)) return
        val on = p.getBoolean(Pending, false)
        p.edit().remove(Pending).commit()
        if (on == isLight(ctx)) return
        val pm = ctx.packageManager
        // the new one first, so that there is always a way in
        val (show, hide) = if (on) light(ctx) to dark(ctx) else dark(ctx) to light(ctx)
        pm.setComponentEnabledSetting(show, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        pm.setComponentEnabledSetting(hide, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
    }
}
