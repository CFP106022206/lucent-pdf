package app.lumilipdf

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What can be done to a recent file. Recents come from the system picker, so they are document
 * URIs with a kept grant: rename and delete go through the document provider, and work where the
 * provider allows it (most storage locations do; some, such as cloud or media views, may not).
 */
object RecentOps {
    data class Caps(val rename: Boolean, val delete: Boolean)

    /** Files picked from the picker's Documents / Recent views: their provider can't rename. */
    private const val MEDIA_DOCUMENTS = "com.android.providers.media.documents"

    /**
     * The system must ask the person before this app may change a file it didn't make: launch
     * [request], and on OK rename again.
     */
    class NeedsConsent(val request: IntentSender) : Exception()

    private fun flags(context: Context, uri: Uri): Int {
        var flags = 0
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) flags = c.getInt(0)
        }
        return flags
    }

    fun caps(context: Context, uri: Uri): Caps = runCatching {
        if (!DocumentsContract.isDocumentUri(context, uri)) return@runCatching Caps(false, false)
        val writable = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        val flags = flags(context, uri)
        Caps(
            // the media view can't rename, but the same file can be renamed in the media library
            rename = writable && (flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME != 0 || uri.authority == MEDIA_DOCUMENTS),
            delete = writable && flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE != 0,
        )
    }.getOrDefault(Caps(false, false))

    /**
     * New address of the file (the provider may change it), or an exception; [NeedsConsent] when
     * the system has to ask first.
     */
    suspend fun rename(context: Context, uri: Uri, name: String): Uri = withContext(Dispatchers.IO) {
        if (uri.authority == MEDIA_DOCUMENTS && flags(context, uri) and DocumentsContract.Document.FLAG_SUPPORTS_RENAME == 0) {
            return@withContext renameMedia(context, uri, name)
        }
        val next = DocumentsContract.renameDocument(context.contentResolver, uri, name) ?: uri
        if (next != uri) {
            // the provider grants the new address for now; keep it like the original
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    next, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }.recoverCatching {
                context.contentResolver.takePersistableUriPermission(next, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        next
    }

    /** Renames the media library's entry, which renames the file; the document address stays. */
    private fun renameMedia(context: Context, uri: Uri, name: String): Uri {
        val cr = context.contentResolver
        val media = MediaStore.getMediaUri(context, uri) ?: error("can't find the file")
        val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }
        val n = try {
            cr.update(media, values, null, null)
        } catch (e: SecurityException) {
            throw NeedsConsent(MediaStore.createWriteRequest(cr, listOf(media)).intentSender)
        }
        if (n == 0) error("can't rename the file")
        return uri
    }

    suspend fun delete(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        DocumentsContract.deleteDocument(context.contentResolver, uri)
    }

    suspend fun copy(context: Context, from: Uri, to: Uri) = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        (cr.openInputStream(from) ?: error("can't read the file")).use { input ->
            (cr.openOutputStream(to, "wt") ?: error("can't write the file")).use { input.copyTo(it, 1 shl 16) }
        }
    }

    /** Name for the copy: "Report.pdf" → "Report copy.pdf" (in the app's language). */
    fun copyName(context: Context, name: String): String {
        val base = name.removeSuffix(".pdf").removeSuffix(".PDF")
        return context.getString(R.string.copy_file_name, base)
    }
}

/** Long-press menu for a recent file. */
@Composable
fun RecentMenu(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    caps: RecentOps.Caps,
    p: () -> Float,
    origin: TransformOrigin,
    modifier: Modifier,
    onInfo: () -> Unit,
    onRename: () -> Unit,
    onCopy: () -> Unit,
    onRemove: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier
            .width(230.dp)
            .morphPanel(backdrop, style, p, origin)
            .swallowTaps()
            .padding(vertical = 6.dp),
    ) {
        MenuRow(style, Glyphs.Info, stringResource(R.string.get_info), onClick = onInfo)
        MenuRow(style, Glyphs.Pencil, stringResource(R.string.rename), enabled = caps.rename, onClick = onRename)
        MenuRow(style, Glyphs.Copy, stringResource(R.string.save_copy_menu), onClick = onCopy)
        Box(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp).height(0.7.dp).background(style.separator))
        MenuRow(style, Glyphs.Remove, stringResource(R.string.remove_from_list), onClick = onRemove)
        MenuRow(style, Glyphs.Trash, stringResource(R.string.delete_file), tint = Color(0xFFFF453A), enabled = caps.delete, onClick = onDelete)
    }
}

@Composable
fun RenameDialog(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    name: String,
    p: () -> Float,
    modifier: Modifier,
    onConfirm: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val base = name.removeSuffix(".pdf").removeSuffix(".PDF")
    var v by remember { mutableStateOf(TextFieldValue(base, TextRange(0, base.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val clean = v.text.trim()
    val ok = clean.isNotEmpty() && clean.none { it in "/\\:*?\"<>|" } && clean != base
    fun submit() { if (ok) onConfirm("$clean.pdf") }
    Column(
        modifier
            .width(320.dp)
            .glassPanel(backdrop, style, panelShape(28.dp))
            .popIn(p, TransformOrigin(0.5f, 0.5f))
            .eatTaps()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Txt(stringResource(R.string.rename), style.content, size = 17.sp, weight = FontWeight.SemiBold)
        Row(
            Modifier.fillMaxWidth().height(46.dp).background(style.well, CapsuleShape).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                v, { v = it },
                Modifier.weight(1f).focusRequester(focus),
                singleLine = true,
                textStyle = TextStyle(color = style.content, fontSize = 16.sp),
                cursorBrush = SolidColor(accentColor(style.dark)),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            Txt(".pdf", style.secondary, size = 16.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton(stringResource(R.string.cancel), style.content, style.separator, Modifier.weight(1f), onCancel)
            DialogButton(stringResource(R.string.rename), Color.White, if (ok) accentColor(style.dark) else accentColor(style.dark).copy(alpha = 0.4f), Modifier.weight(1f)) { submit() }
        }
    }
}

@Composable
fun DeleteDialog(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    name: String,
    p: () -> Float,
    modifier: Modifier,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier
            .width(320.dp)
            .glassPanel(backdrop, style, panelShape(28.dp))
            .popIn(p, TransformOrigin(0.5f, 0.5f))
            .eatTaps()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Txt(stringResource(R.string.delete_file), style.content, size = 17.sp, weight = FontWeight.SemiBold)
        Txt(stringResource(R.string.delete_message, name), style.secondary, size = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton(stringResource(R.string.cancel), style.content, style.separator, Modifier.weight(1f), onCancel)
            DialogButton(stringResource(R.string.delete), Color.White, Color(0xFFFF3B30), Modifier.weight(1f), onConfirm)
        }
    }
}

/** File details for a recent file (without opening it in the reader). */
@Composable
fun RecentInfoSheet(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    file: RecentFile,
    p: () -> Float,
    modifier: Modifier,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val rows by produceState(listOf(stringResource(R.string.info_name) to file.name), file.uri) {
        value = withContext(Dispatchers.IO) {
            val b = FileInfo.basics(context, file.uri)
            // page count and first page size: the renderer only reads what it needs
            val pages: Pair<String, String?> = runCatching {
                val pfd = context.contentResolver.openFileDescriptor(file.uri, "r")!!
                PdfRenderer(pfd).use { r ->
                    val first = r.openPage(0).use { FileInfo.formatPageSize(it.width.toFloat(), it.height.toFloat()) }
                    context.resources.getQuantityString(R.plurals.page_count, r.pageCount, r.pageCount) to first
                }
            }.getOrElse { if (it is SecurityException) context.getString(R.string.info_needs_password) to null else context.getString(R.string.unknown) to null }
            val meta = PdfMeta.read(context, file.uri, b.size)
            buildList {
                add(context.getString(R.string.info_name) to b.name)
                add(context.getString(R.string.info_size) to FileInfo.formatSize(b.size))
                add(context.getString(R.string.info_pages) to pages.first)
                pages.second?.let { add(context.getString(R.string.info_page_size) to it) }
                b.modified?.let { add(context.getString(R.string.info_file_modified) to FileInfo.formatTime(it)) }
                addAll(meta)
                add(context.getString(R.string.info_location) to b.location)
            }
        }
    }
    Column(
        modifier
            .fillMaxWidth()
            .heightIn(max = 560.dp)
            .glassPanel(backdrop, style, panelShape(30.dp)) {
                val v = p()
                alpha = v.coerceIn(0f, 1f)
                translationY = (1f - v) * 80.dp.toPx()
            }
            .swallowTaps()
            .padding(top = 6.dp, bottom = 14.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(R.string.info), style.content, Modifier.weight(1f), size = 19.sp, weight = FontWeight.SemiBold)
            Box(Modifier.size(44.dp).pressable(style.press, onClick = onClose), contentAlignment = Alignment.Center) {
                Glyph(Glyphs.Close, style.secondary, size = 18.dp)
            }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 10.dp)) {
            rows.forEachIndexed { i, (k, v) ->
                if (i > 0) Box(Modifier.padding(horizontal = 12.dp).fillMaxWidth().height(0.7.dp).background(style.separator))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .pressable(style.press, RoundedRectangle(14.dp), insetY = 2.dp, onLongClick = {
                            context.getSystemService(android.content.ClipboardManager::class.java)
                                ?.setPrimaryClip(android.content.ClipData.newPlainText(k, v))
                            android.widget.Toast.makeText(context, context.getString(R.string.copied_field, k), android.widget.Toast.LENGTH_SHORT).show()
                        }) {}
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Txt(k, style.secondary, Modifier.width(dimensionResource(R.dimen.info_label_width)), size = 15.sp)
                    Txt(v, style.content, Modifier.weight(1f), size = 15.sp)
                }
            }
        }
    }
}
