package app.lumilipdf

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop

/** "Add password": the password twice; the protected copy is then saved wherever the user picks. */
@Composable
fun PasswordDialog(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    p: () -> Float,
    modifier: Modifier,
    /** 深色背景 is on: offer to keep it in the copy. */
    darkOption: Boolean,
    /** The password, 保留深色背景, 把标注固定到页面. */
    onConfirm: (String, Boolean, Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    var keepDark by remember { mutableStateOf(true) }
    var flat by remember { mutableStateOf(false) }
    var pw by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var tried by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val focus2 = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val mismatch = again.isNotEmpty() && pw != again
    val ok = pw.isNotEmpty() && pw == again
    fun submit() {
        tried = true
        if (ok) onConfirm(pw, darkOption && keepDark, flat)
    }

    Column(
        modifier
            .width(320.dp)
            .glassPanel(backdrop, style, panelShape(28.dp), popInLayer(p, TransformOrigin(0.5f, 0.5f)))
            .eatTaps()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Txt(stringResource(R.string.protect_title), style.content, size = 17.sp, weight = FontWeight.SemiBold)
        Txt(stringResource(R.string.protect_desc), style.secondary, size = 13.sp)
        @Composable
        fun field(value: String, onChange: (String) -> Unit, hint: String, fr: FocusRequester, last: Boolean) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .background(style.well, CapsuleShape)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) Txt(hint, style.secondary, size = 16.sp)
                BasicTextField(
                    value, onChange,
                    Modifier.fillMaxWidth().focusRequester(fr),
                    singleLine = true,
                    textStyle = TextStyle(color = style.content, fontSize = 16.sp),
                    cursorBrush = SolidColor(accentColor(style.dark)),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = if (last) ImeAction.Done else ImeAction.Next,
                    ),
                    keyboardActions = KeyboardActions(
                        onNext = { runCatching { focus2.requestFocus() } },
                        onDone = { submit() },
                    ),
                )
            }
        }
        field(pw, { pw = it.take(127) }, stringResource(R.string.password), focus, last = false)
        field(again, { again = it.take(127) }, stringResource(R.string.password_again), focus2, last = true)
        val note = when {
            mismatch -> stringResource(R.string.password_mismatch)
            tried && pw.isEmpty() -> stringResource(R.string.password_empty)
            else -> stringResource(R.string.password_remember)
        }
        Txt(note, if (mismatch || (tried && pw.isEmpty())) Color(0xFFFF453A) else style.secondary, size = 13.sp)
        if (darkOption) KeepDarkRow(style, keepDark) { keepDark = it }
        FlattenRow(style, flat) { flat = it }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton(stringResource(R.string.cancel), style.content, style.separator, Modifier.weight(1f), onCancel)
            DialogButton(stringResource(R.string.save_as), Color.White, if (ok) accentColor(style.dark) else accentColor(style.dark).copy(alpha = 0.4f), Modifier.weight(1f)) { submit() }
        }
    }
}

/** The 「保留深色背景」 switch of the save dialogs, with what it means. */
@Composable
fun KeepDarkRow(style: GlassStyle, on: Boolean, onChange: (Boolean) -> Unit) =
    SwitchRow(style, stringResource(R.string.keep_dark), stringResource(if (on) R.string.keep_dark_on else R.string.keep_dark_off), on, onChange)

/** The 「把标注固定到页面」 switch of the save dialogs (off unless turned on; see PdfFlatten). */
@Composable
fun FlattenRow(style: GlassStyle, on: Boolean, onChange: (Boolean) -> Unit) =
    SwitchRow(style, stringResource(R.string.flatten_markup), stringResource(if (on) R.string.flatten_on else R.string.flatten_off), on, onChange)

@Composable
private fun SwitchRow(style: GlassStyle, title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(title, style.content, size = 16.sp)
            Txt(sub, style.secondary, size = 13.sp)
        }
        GlassSwitch(on, onChange, style.dark, Modifier.padding(start = 10.dp), surface = style.well)
    }
}

/**
 * Asked before a copy is saved: 把标注固定到页面 (off by default) and, while 深色背景 is on
 * ([darkOption]), whether to keep it in the copy (on by default). [title] names the kind of copy.
 */
@Composable
fun SaveCopyDialog(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    title: String,
    p: () -> Float,
    modifier: Modifier,
    darkOption: Boolean,
    /** 保留深色背景, 把标注固定到页面. */
    onConfirm: (Boolean, Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    var keepDark by remember { mutableStateOf(true) }
    var flat by remember { mutableStateOf(false) }
    Column(
        modifier
            .width(320.dp)
            .glassPanel(backdrop, style, panelShape(28.dp), popInLayer(p, TransformOrigin(0.5f, 0.5f)))
            .eatTaps()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Txt(title, style.content, size = 17.sp, weight = FontWeight.SemiBold)
        if (darkOption) KeepDarkRow(style, keepDark) { keepDark = it }
        FlattenRow(style, flat) { flat = it }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton(stringResource(R.string.cancel), style.content, style.separator, Modifier.weight(1f), onCancel)
            DialogButton(stringResource(R.string.save_as), Color.White, accentColor(style.dark), Modifier.weight(1f)) { onConfirm(darkOption && keepDark, flat) }
        }
    }
}

/** 恢复原版: asked first (what was done since is lost); [time] is when the backup was made. */
@Composable
fun RestoreDialog(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    p: () -> Float,
    modifier: Modifier,
    time: String,
    onRestore: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier
            .width(320.dp)
            .glassPanel(backdrop, style, panelShape(28.dp), popInLayer(p, TransformOrigin(0.5f, 0.5f)))
            .eatTaps()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Txt(stringResource(R.string.restore_title), style.content, size = 17.sp, weight = FontWeight.SemiBold)
        Txt(stringResource(R.string.restore_body, time), style.secondary, size = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton(stringResource(R.string.cancel), style.content, style.separator, Modifier.weight(1f), onCancel)
            DialogButton(stringResource(R.string.restore), Color(0xFFFF453A), style.separator, Modifier.weight(1f), onRestore)
        }
    }
}

/**
 * Asked before saving into the file when it was changed elsewhere after it was opened (another
 * app, another window): write over those changes, or keep ours in a new file. Tapping outside
 * leaves it unsaved for now.
 */
@Composable
fun FileChangedDialog(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    p: () -> Float,
    modifier: Modifier,
    onOverwrite: () -> Unit,
    onSaveAs: () -> Unit,
) {
    Column(
        modifier
            .width(320.dp)
            .glassPanel(backdrop, style, panelShape(28.dp), popInLayer(p, TransformOrigin(0.5f, 0.5f)))
            .eatTaps()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Txt(stringResource(R.string.file_changed_title), style.content, size = 17.sp, weight = FontWeight.SemiBold)
        Txt(stringResource(R.string.file_changed_body), style.secondary, size = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton(stringResource(R.string.overwrite), Color(0xFFFF453A), style.separator, Modifier.weight(1f), onOverwrite)
            DialogButton(stringResource(R.string.save_as), Color.White, accentColor(style.dark), Modifier.weight(1f), onSaveAs)
        }
    }
}

/**
 * The file may only be read through the link it was opened with (a file manager hands files over
 * so): 选择文件 opens the system file picker at its folder, where choosing it once lets it be
 * written; 另存 saves into a new file.
 */
@Composable
fun ReadOnlyDialog(
    backdrop: LayerBackdrop,
    style: GlassStyle,
    p: () -> Float,
    modifier: Modifier,
    onChoose: () -> Unit,
    onSaveAs: () -> Unit,
) {
    Column(
        modifier
            .width(320.dp)
            .glassPanel(backdrop, style, panelShape(28.dp), popInLayer(p, TransformOrigin(0.5f, 0.5f)))
            .eatTaps()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Txt(stringResource(R.string.read_only_title), style.content, size = 17.sp, weight = FontWeight.SemiBold)
        Txt(stringResource(R.string.read_only_body), style.secondary, size = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogButton(stringResource(R.string.save_as), style.content, style.separator, Modifier.weight(1f), onSaveAs)
            DialogButton(stringResource(R.string.choose_file), Color.White, accentColor(style.dark), Modifier.weight(1f), onChoose)
        }
    }
}
