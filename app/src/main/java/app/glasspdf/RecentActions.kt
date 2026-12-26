package app.glasspdf

import android.content.Context
import android.content.Intent
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.DocumentsContract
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

    fun caps(context: Context, uri: Uri): Caps = runCatching {
        if (!DocumentsContract.isDocumentUri(context, uri)) return@runCatching Caps(false, false)
        val writable = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        var flags = 0
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) flags = c.getInt(0)
        }
        Caps(
            rename = writable && flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME != 0,
            delete = writable && flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE != 0,
        )
    }.getOrDefault(Caps(false, false))

    /** New address of the file (the provider may change it), or an exception. */
    suspend fun rename(context: Context, uri: Uri, name: String): Uri = withContext(Dispatchers.IO) {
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

    suspend fun delete(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        DocumentsContract.deleteDocument(context.contentResolver, uri)
    }

    suspend fun copy(context: Context, from: Uri, to: Uri) = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        (cr.openInputStream(from) ?: error("无法读取")).use { input ->
            (cr.openOutputStream(to, "wt") ?: error("无法写入")).use { input.copyTo(it, 1 shl 16) }
        }
    }

    /** Name for the copy: "报告.pdf" → "报告 副本.pdf". */
    fun copyName(name: String): String {
        val base = name.removeSuffix(".pdf").removeSuffix(".PDF")
        return "$base 副本.pdf"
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
        MenuRow(style, Glyphs.Info, "显示简介", onClick = onInfo)
        MenuRow(style, Glyphs.Pencil, "重命名", enabled = caps.rename, onClick = onRename)
        MenuRow(style, Glyphs.Copy, "复制…", onClick = onCopy)
        Box(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp).height(0.7.dp).background(style.separator))
        MenuRow(style, Glyphs.Remove, "从列表中移除", onClick = onRemove)
        MenuRow(style, Glyphs.Trash, "删除文件", tint = Color(0xFFFF453A), enabled = caps.delete, onClick = onDelete)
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
        Txt("重命名", style.content, size = 17.sp, weight = FontWeight.SemiBold)
        Row(
            Modifier.fillMaxWidth().height(46.dp).background(style.press, CapsuleShape).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                v, { v = it },
                Modifier.weight(1f).focusRequester(focus),
                singleLine = true,
                textStyle = TextStyle(color = style.content, fontSize = 16.sp),
                cursorBrush = SolidColor(Color(0xFF0A84FF)),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            Txt(".pdf", style.secondary, size = 16.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton("取消", style.content, style.separator, Modifier.weight(1f), onCancel)
            DialogButton("重命名", Color.White, if (ok) Color(0xFF0A84FF) else Color(0x660A84FF), Modifier.weight(1f)) { submit() }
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
        Txt("删除文件", style.content, size = 17.sp, weight = FontWeight.SemiBold)
        Txt("「$name」将从存储中删除，无法恢复。", style.secondary, size = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton("取消", style.content, style.separator, Modifier.weight(1f), onCancel)
            DialogButton("删除", Color.White, Color(0xFFFF3B30), Modifier.weight(1f), onConfirm)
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
    val rows by produceState(listOf("名称" to file.name), file.uri) {
        value = withContext(Dispatchers.IO) {
            val b = FileInfo.basics(context, file.uri)
            // page count and first page size: the renderer only reads what it needs
            val pages: Pair<String, String?> = runCatching {
                val pfd = context.contentResolver.openFileDescriptor(file.uri, "r")!!
                PdfRenderer(pfd).use { r ->
                    val first = r.openPage(0).use { FileInfo.formatPageSize(it.width.toFloat(), it.height.toFloat()) }
                    "${r.pageCount} 页" to first
                }
            }.getOrElse { if (it is SecurityException) "需要密码才能查看" to null else "未知" to null }
            val meta = PdfMeta.read(context, file.uri, b.size)
            buildList {
                add("名称" to b.name)
                add("大小" to FileInfo.formatSize(b.size))
                add("页数" to pages.first)
                pages.second?.let { add("页面尺寸" to it) }
                b.modified?.let { add("文件修改" to FileInfo.formatTime(it)) }
                addAll(meta)
                add("位置" to b.location)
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
            Txt("简介", style.content, Modifier.weight(1f), size = 19.sp, weight = FontWeight.SemiBold)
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
                            android.widget.Toast.makeText(context, "已复制$k", android.widget.Toast.LENGTH_SHORT).show()
                        }) {}
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Txt(k, style.secondary, Modifier.width(76.dp), size = 15.sp)
                    Txt(v, style.content, Modifier.weight(1f), size = 15.sp)
                }
            }
        }
    }
}
