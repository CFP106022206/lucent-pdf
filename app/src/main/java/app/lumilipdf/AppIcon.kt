package app.lumilipdf

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * The home screen icon, dark or light, picked in Settings. Android has no icon of its own for
 * dark mode, so the manifest has two launcher entries (aliases of MainActivity, one icon each)
 * and only one is enabled. Changing it can take the launcher a few seconds, and some launchers
 * take the icon off the home screen (it stays in the app list).
 */
object AppIcon {
    private fun dark(ctx: Context) = ComponentName(ctx, "app.lumilipdf.LauncherDark")
    private fun light(ctx: Context) = ComponentName(ctx, "app.lumilipdf.LauncherLight")

    /** The light icon is the one shown. */
    fun isLight(ctx: Context): Boolean =
        ctx.packageManager.getComponentEnabledSetting(light(ctx)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun setLight(ctx: Context, on: Boolean) {
        if (on == isLight(ctx)) return
        val pm = ctx.packageManager
        // the new one first, so that there is always a way in
        val (show, hide) = if (on) light(ctx) to dark(ctx) else dark(ctx) to light(ctx)
        pm.setComponentEnabledSetting(show, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
        pm.setComponentEnabledSetting(hide, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
    }
}
