package app.lumilipdf

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import kotlin.math.roundToInt

/**
 * The glass edit menu (拷贝 / 全选 …), one for the page's text selection and the text fields:
 * a capsule of [items] (label to action) that grows out of the text it is for ([below]: it sits
 * under it, so grows from its top edge). [modifier] places it.
 */
@Composable
fun EditMenu(
    shown: MutableTransitionState<Boolean>,
    below: Boolean,
    backdrop: LayerBackdrop,
    style: GlassStyle,
    items: List<Pair<String, () -> Unit>>,
    modifier: Modifier = Modifier,
) {
    val origin = TransformOrigin(0.5f, if (below) 0f else 1f)
    AnimatedVisibility(
        visibleState = shown,
        // quick and without overshoot: the glass refracts live, and a bounce makes the rim wobble
        enter = scaleIn(spring(dampingRatio = 1f, stiffness = 1100f), initialScale = 0.55f, transformOrigin = origin) +
            fadeIn(tween(80)),
        exit = scaleOut(tween(80), targetScale = 0.85f, transformOrigin = origin) + fadeOut(tween(80)),
        modifier = modifier,
    ) {
        GlassBox(backdrop, style, Modifier.height(44.dp)) {
            Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                items.forEachIndexed { i, (label, act) ->
                    if (i > 0) Box(Modifier.width(0.7.dp).height(20.dp).background(style.separator))
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .pressable(style.press, onClick = act)
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) { Txt(label, style.content, size = 15.sp, weight = FontWeight.Medium) }
                }
            }
        }
    }
}

/**
 * What Compose asks for when a text field wants its 剪切 / 拷贝 / 粘贴 menu (a long press, a
 * selection): it only keeps what to show; [GlassTextMenu] draws it as the [EditMenu].
 */
private class GlassTextToolbar : TextToolbar {
    /** The selection's bounds in the root; null: hidden. */
    var rect by mutableStateOf<Rect?>(null)
    var copy by mutableStateOf<(() -> Unit)?>(null)
    var paste by mutableStateOf<(() -> Unit)?>(null)
    var cut by mutableStateOf<(() -> Unit)?>(null)
    var selectAll by mutableStateOf<(() -> Unit)?>(null)

    override val status: TextToolbarStatus
        get() = if (rect != null) TextToolbarStatus.Shown else TextToolbarStatus.Hidden

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        copy = onCopyRequested
        paste = onPasteRequested
        cut = onCutRequested
        selectAll = onSelectAllRequested
        this.rect = rect
    }

    override fun hide() {
        rect = null
    }
}

/**
 * [content] with its text fields' edit menu in glass over [backdrop] (what the screen's glass
 * looks through), above all of it, instead of Android's own. Fills its parent.
 */
@Composable
fun GlassTextMenu(backdrop: LayerBackdrop, style: GlassStyle, content: @Composable () -> Unit) {
    val bar = remember { GlassTextToolbar() }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    CompositionLocalProvider(LocalTextToolbar provides bar) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot(); size = it.size }) {
            content()
            // the last place and actions, kept while it fades out
            var last by remember { mutableStateOf(Rect.Zero) }
            var items by remember { mutableStateOf(emptyList<Pair<String, () -> Unit>>()) }
            val cut = stringResource(R.string.cut)
            val copy = stringResource(R.string.copy)
            val paste = stringResource(R.string.paste)
            val all = stringResource(R.string.select_all)
            bar.rect?.let { r ->
                last = r.translate(-origin.x, -origin.y)
                items = listOfNotNull(
                    bar.cut?.let { cut to it },
                    bar.copy?.let { copy to it },
                    bar.paste?.let { paste to it },
                    bar.selectAll?.let { all to it },
                )
            }
            val shown = remember { MutableTransitionState(false) }
            shown.targetState = bar.rect != null && items.isNotEmpty()
            var menuSize by remember { mutableStateOf(IntSize.Zero) }
            val dp1 = LocalDensity.current.density
            val top = 8 * dp1
            val gapPx = 10 * dp1
            val below = last.top - gapPx - menuSize.height < top
            EditMenu(
                shown, below, backdrop, style, items,
                Modifier
                    .onSizeChanged { menuSize = it }
                    .offset {
                        var y = last.top - gapPx - menuSize.height
                        if (y < top) y = last.bottom + gapPx
                        val m = 10.dp.toPx()
                        val x = (last.center.x - menuSize.width / 2).coerceIn(m, maxOf(m, size.width - m - menuSize.width))
                        IntOffset(x.roundToInt(), y.roundToInt())
                    },
            )
        }
    }
}
