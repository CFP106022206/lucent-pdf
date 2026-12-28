package app.lucentpdf

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.kyant.backdrop.backdrops.LayerBackdrop
import java.io.File

/** Who opens a PDF when one is tapped in another app. */
sealed interface PdfDefault {
    data object Ours : PdfDefault
    data object None : PdfDefault
    data class Other(val pkg: String, val label: String) : PdfDefault
}

/**
 * Android has no role for "PDF viewer", so an app cannot make itself the default. What it can do:
 * see who the default is, and when there is none, hand the system a tiny sample PDF so that its
 * "open with" sheet (with "always") comes up. The sample comes back to us through [ProbeProvider]
 * and is recognised by [isProbe], so it is never opened as a document.
 */
object DefaultPdf {
    fun probeUri(context: Context): Uri = Uri.parse("content://${context.packageName}.probe/probe.pdf")

    private fun viewIntent(context: Context) = Intent(Intent.ACTION_VIEW)
        .setDataAndType(probeUri(context), "application/pdf")
        .addCategory(Intent.CATEGORY_DEFAULT)

    fun status(context: Context): PdfDefault {
        val pm = context.packageManager
        val intent = viewIntent(context)
        val flags = PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
        val res = runCatching { pm.resolveActivity(intent, flags) }.getOrNull() ?: return PdfDefault.None
        val pkg = res.activityInfo?.packageName ?: return PdfDefault.None
        if (pkg == context.packageName) return PdfDefault.Ours
        // Without a default this resolves to the system's chooser, which is not itself a handler.
        val handlers = runCatching { pm.queryIntentActivities(intent, flags) }.getOrDefault(emptyList())
            .mapTo(HashSet()) { it.activityInfo.packageName }
        if (pkg !in handlers) return PdfDefault.None
        return PdfDefault.Other(pkg, pm.getApplicationLabel(res.activityInfo.applicationInfo).toString())
    }

    /** Brings up the system's "open with" sheet for the sample PDF. */
    fun ask(context: Context) {
        val intent = viewIntent(context).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { context.startActivity(intent) }
            .onFailure { Toast.makeText(context, context.getString(R.string.cant_open_chooser), Toast.LENGTH_SHORT).show() }
    }

    /** Opens the other app's info page, where its default can be cleared. */
    fun openSettings(context: Context, pkg: String) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
        runCatching { context.startActivity(intent) }
            .onSuccess { Toast.makeText(context, context.getString(R.string.clear_defaults_hint), Toast.LENGTH_LONG).show() }
            .onFailure { Toast.makeText(context, context.getString(R.string.cant_open_app_info), Toast.LENGTH_SHORT).show() }
    }

    fun isProbe(context: Context, uri: Uri?): Boolean = uri?.authority == "${context.packageName}.probe"

    /** One small page saying what it is, in case another app ends up opening it. */
    fun probeFile(context: Context): File {
        val f = File(context.cacheDir, "probe.pdf")
        if (f.length() > 0) return f
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(298, 210, 1).create())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f; color = 0xFF3A3A3C.toInt() }
        page.canvas.drawText(context.getString(R.string.probe_title), 24f, 96f, paint)
        paint.textSize = 10f
        page.canvas.drawText(context.getString(R.string.probe_body), 24f, 120f, paint)
        doc.finishPage(page)
        val tmp = File(context.cacheDir, "probe.pdf.tmp")
        tmp.outputStream().use { doc.writeTo(it) }
        doc.close()
        tmp.renameTo(f)
        return f
    }

    fun displayName(context: Context) = context.getString(R.string.probe_file_name)
}

/** Serves [DefaultPdf.probeFile] to whichever app the user picks. Read-only. */
class ProbeProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri) = "application/pdf"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(DefaultPdf.probeFile(context!!), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val size = DefaultPdf.probeFile(context!!).length()
        return MatrixCursor(cols, 1).apply {
            addRow(cols.map {
                when (it) {
                    OpenableColumns.DISPLAY_NAME -> DefaultPdf.displayName(context!!)
                    OpenableColumns.SIZE -> size
                    else -> null
                }
            })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
}

/**
 * Home-screen row about the default PDF app: hidden when it is us, otherwise one tap away from
 * fixing it. Checked again each time the app comes back to the front.
 */
@Composable
fun DefaultPdfBar(backdrop: LayerBackdrop, style: GlassStyle) {
    val context = LocalContext.current
    var state by remember { mutableStateOf(DefaultPdf.status(context)) }
    val lifecycle = (context as? ComponentActivity)?.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) state = DefaultPdf.status(context) }
        lifecycle?.addObserver(obs)
        onDispose { lifecycle?.removeObserver(obs) }
    }
    // what the row says while it animates away
    var shown by remember { mutableStateOf(state) }
    if (state !is PdfDefault.Ours) shown = state
    AnimatedVisibility(
        visible = state !is PdfDefault.Ours,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        val s = shown
        val (title, sub) = when (s) {
            is PdfDefault.Other -> stringResource(R.string.bar_other_title, s.label) to stringResource(R.string.bar_other_sub)
            else -> stringResource(R.string.bar_none_title) to stringResource(R.string.bar_none_sub)
        }
        Column {
            Spacer(Modifier.height(12.dp))
            GlassBox(
                backdrop, style,
                Modifier.fillMaxWidth().height(62.dp),
                onClick = {
                    when (s) {
                        is PdfDefault.Other -> DefaultPdf.openSettings(context, s.pkg)
                        else -> DefaultPdf.ask(context)
                    }
                },
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Glyphs.Document, style.content, size = 23.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Txt(title, style.content, size = 15.sp, weight = FontWeight.SemiBold, maxLines = 1)
                        Txt(sub, style.secondary, size = 12.sp, maxLines = 1)
                    }
                    Glyph(Glyphs.Back, style.secondary, Modifier.graphicsLayer { scaleX = -1f }, size = 16.dp)
                }
            }
        }
    }
}
