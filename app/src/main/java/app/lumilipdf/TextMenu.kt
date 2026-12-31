package app.lumilipdf

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.roundToInt

/**
 * The glass edit menu (拷贝 / 全选 …), one for the page's text selection and the text fields:
 * a capsule of [items] (label to action) that grows out of the text it is for ([below]: it sits
 * under it, so grows from its top edge). [more] goes behind a › at its end, as a list.
 * [modifier] places it.
 */
@Composable
fun EditMenu(
    shown: MutableTransitionState<Boolean>,
    below: Boolean,
    backdrop: LayerBackdrop,
    style: GlassStyle,
    items: List<Pair<String, () -> Unit>>,
    modifier: Modifier = Modifier,
    more: List<Pair<String, () -> Unit>> = emptyList(),
) {
    val origin = TransformOrigin(0.5f, if (below) 0f else 1f)
    val label = TextStyle(color = style.content, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    var expanded by remember { mutableStateOf(false) }
    if (!shown.targetState && shown.isIdle) expanded = false
    AnimatedVisibility(
        visibleState = shown,
        // quick and without overshoot: the glass refracts live, and a bounce makes the rim wobble
        enter = scaleIn(spring(dampingRatio = 1f, stiffness = 1100f), initialScale = 0.55f, transformOrigin = origin) +
            fadeIn(tween(80)),
        exit = scaleOut(tween(80), targetScale = 0.85f, transformOrigin = origin) + fadeOut(tween(80)),
        modifier = modifier,
    ) {
        AnimatedContent(
            expanded && more.isNotEmpty(),
            transitionSpec = { fadeIn(tween(110)) togetherWith fadeOut(tween(70)) using SizeTransform(clip = false) },
            label = "editMenu",
        ) { open ->
            if (!open) {
                GlassBox(backdrop, style, Modifier.height(44.dp)) {
                    Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                        items.forEachIndexed { i, (text, act) ->
                            if (i > 0) MenuSep(style)
                            Box(
                                Modifier
                                    .fillMaxHeight()
                                    .pressable(style.press, onClick = act)
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.Center,
                            ) { BasicText(text, style = label, maxLines = 1) }
                        }
                        if (more.isNotEmpty()) {
                            if (items.isNotEmpty()) MenuSep(style)
                            Box(
                                Modifier.fillMaxHeight().width(40.dp).pressable(style.press) { expanded = true },
                                contentAlignment = Alignment.Center,
                            ) { Glyph(Glyphs.Forward, style.content, size = 16.dp) }
                        }
                    }
                }
            } else {
                GlassBox(backdrop, style, Modifier.widthIn(min = 180.dp, max = 300.dp).heightIn(max = 360.dp), shape = RoundedRectangle(22.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                        Box(
                            Modifier.fillMaxWidth().height(40.dp).pressable(style.press, RoundedRectangle(14.dp), insetX = 6.dp) { expanded = false }.padding(horizontal = 15.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) { Glyph(Glyphs.Back, style.content, size = 16.dp) }
                        for ((text, act) in more) {
                            Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(0.7.dp).background(style.separator))
                            Box(
                                Modifier.fillMaxWidth().height(44.dp).pressable(style.press, RoundedRectangle(14.dp), insetX = 6.dp, onClick = act).padding(horizontal = 15.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) { BasicText(text, style = label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuSep(style: GlassStyle) {
    Box(Modifier.width(0.7.dp).height(20.dp).background(style.separator))
}

/**
 * What a text field asks for when it wants its edit menu (a long press, a selection): it only
 * keeps what to show until the field closes it; [GlassTextMenu] draws it as the [EditMenu].
 */
private class GlassTextContextMenu : TextContextMenuProvider {
    class Session : TextContextMenuSession {
        val closed = CompletableDeferred<Unit>()
        override fun close() { closed.complete(Unit) }
    }

    class Shown(val data: TextContextMenuDataProvider, val session: Session)

    var shown by mutableStateOf<Shown?>(null)
        private set

    private val mutex = MutatorMutex()

    override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
        mutex.mutate {
            val session = Session()
            shown = Shown(dataProvider, session)
            try {
                session.closed.await()
            } finally {
                if (shown?.session === session) shown = null
            }
        }
    }
}

/** One of the system's smart actions (打开 for an address…): its title and how to run it, by reflection (the class is internal). */
private fun classified(c: Any): Pair<String, () -> Unit>? = try {
    fun field(name: String) = c.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(c)
    val tc = field("textClassification") as android.view.textclassifier.TextClassification
    val i = field("index") as Int
    val a = tc.actions.getOrNull(i)
    if (a == null) null else a.title.toString() to { try { a.actionIntent.send() } catch (_: Exception) {} }
} catch (_: Exception) {
    null
}

/**
 * [content] with its text fields' edit menu in glass above all of it, instead of Android's own;
 * its glass looks through everything under it, the screen's own glass panels too: 剪切 / 拷贝 / 粘贴 / 全选 (and 打开
 * for an address) on the bar, the apps that take text (问问 Gemini, 翻译…) behind ›. Fills its parent.
 */
@Composable
fun GlassTextMenu(style: GlassStyle, content: @Composable () -> Unit) {
    val menu = remember { GlassTextContextMenu() }
    val behind = rememberLayerBackdrop()
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var width by remember { mutableIntStateOf(0) }
    CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { coords = it; width = it.size.width }) {
            Box(Modifier.fillMaxSize().layerBackdrop(behind)) { content() }
            FieldMenu(menu, coords, width, behind, style)
        }
    }
}

/** Draws [menu] over the box whose [coords] and [width] these are. */
@Composable
private fun FieldMenu(menu: GlassTextContextMenu, coords: LayoutCoordinates?, width: Int, backdrop: LayerBackdrop, style: GlassStyle) {
    // the last one shown, kept while it fades out
    var last by remember { mutableStateOf<GlassTextContextMenu.Shown?>(null) }
    val cur = menu.shown
    if (cur != null) last = cur
    val showing = last ?: return
    val session = showing.session
    val basicKeys = setOf(
        TextContextMenuKeys.CutKey, TextContextMenuKeys.CopyKey, TextContextMenuKeys.PasteKey,
        TextContextMenuKeys.SelectAllKey, TextContextMenuKeys.AutofillKey,
    )
    val basic = ArrayList<Pair<String, () -> Unit>>()
    val more = ArrayList<Pair<String, () -> Unit>>()
    for (c in showing.data.data().components) {
        when (c) {
            is TextContextMenuItem -> (if (c.key in basicKeys) basic else more).add(c.label to { c.onClick(session) })
            is androidx.compose.foundation.text.contextmenu.data.TextContextMenuSeparator -> {}
            else -> classified(c)?.let { (label, run) -> basic += label to { run(); session.close() } }
        }
    }
    val c = coords
    val r = if (c != null && c.isAttached) showing.data.contentBounds(c) else Rect.Zero
    val d = LocalDensity.current.density
    var menuH by remember { mutableIntStateOf(0) }
    var menuW by remember { mutableIntStateOf(0) }
    val top = 8 * d
    val gap = 10 * d
    val below = r.top - gap - menuH < top
    val shown = remember { MutableTransitionState(false) }
    shown.targetState = cur != null && (basic.isNotEmpty() || more.isNotEmpty())
    EditMenu(
        shown, below, backdrop, style, basic,
        Modifier
            .onSizeChanged { menuW = it.width; menuH = it.height }
            .offset {
                var y = r.top - gap - menuH
                if (y < top) y = r.bottom + gap
                val m = 10 * d
                val x = (r.center.x - menuW / 2).coerceIn(m, maxOf(m, width - m - menuW))
                IntOffset(x.roundToInt(), y.roundToInt())
            },
        more = more,
    )
}
