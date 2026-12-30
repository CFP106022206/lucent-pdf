package app.lucentpdf

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.zIndex
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Long-press a card in a grid and drag it to a new place (管理页面's pages; taken from the
 * browser's tab overview, TabDrag). The card lifts a little and follows the finger; the others make
 * room (animateItem); near the top or bottom edge the grid scrolls; on release the card springs
 * into its slot and [reorder]'s onDrop says where it ended up.
 */
@Stable
class GridDrag(private val grid: LazyGridState, private val scope: CoroutineScope) {
    var id by mutableStateOf<String?>(null)
        private set
    private var finger by mutableStateOf(Offset.Zero)
    private var settling by mutableStateOf(false)
    private val back = Animatable(Offset.Zero, Offset.VectorConverter)
    private val lift = Animatable(1f)

    /** A finger resting on card [pressing]: it swells slowly (0..1) until the long press, like a
     *  held link (see [liftScale]); let go or move before that and it shrinks back. */
    var pressing by mutableStateOf<String?>(null)
        private set
    private val press = Animatable(0f)

    /** item position in grid coordinates = layoutInfo offset + calib (content padding etc.) */
    private var calib = Offset.Zero
    private var grab = Offset.Zero
    private var cardSize = Size.Zero
    private var waitFor: LazyGridLayoutInfo? = null

    /** card rects in root coordinates, for finding the card under the finger at the start */
    private val rects = HashMap<String, Rect>()
    private var gridCoords: LayoutCoordinates? = null

    private fun slot(key: String): Offset? =
        grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.let { it.offset.toOffset() + calib }

    /** On every card (outermost, before [dragged]). */
    fun track(key: String): Modifier = Modifier.onGloballyPositioned {
        rects[key] = Rect(it.positionInRoot(), it.size.toSize())
    }

    fun forget(key: String) { rects.remove(key) }

    /** Where card [key] is on screen (root px), if known. */
    fun rectOf(key: String): Rect? = rects[key]

    /** For the card a finger rests on (not yet held). */
    fun pressed(key: String): Modifier = Modifier.graphicsLayer {
        if (pressing == key) {
            val sc = liftScale(size.width, size.height, density)
            scaleX = 1f + (sc - 1f) * press.value
            scaleY = scaleX
        }
    }

    /** For the card being dragged, in place of animateItem. */
    fun dragged(key: String): Modifier = Modifier.zIndex(1f).graphicsLayer {
        val s = slot(key) ?: (finger - grab)
        val t = if (settling) back.value else finger - grab - s
        translationX = t.x
        translationY = t.y
        scaleX = lift.value
        scaleY = lift.value
    }

    /** On the grid. [move] gets the dragged card's id and its new index; [topEdge]/[bottomEdge] are
     *  the grid-local y past which it scrolls. */
    fun reorder(
        key: Any,
        enabled: () -> Boolean,
        haptic: HapticFeedback,
        topEdge: () -> Float,
        bottomEdge: () -> Float,
        move: (String, Int) -> Unit,
        /** The card was held (lifted, not moved yet): its id and where the finger is (root px). */
        onHold: ((String, Offset) -> Unit)? = null,
        /** The held card started moving: a drag after all. */
        onMoved: (() -> Unit)? = null,
        /** Let go after moving it: the card's id. */
        onDrop: ((String) -> Unit)? = null,
    ): Modifier = Modifier.onGloballyPositioned { gridCoords = it }.pointerInput(key) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (id != null || !enabled()) return@awaitEachGesture
            // a finger that stays a moment on a card makes it swell, the same as a held link
            val at0 = (gridCoords?.positionInRoot() ?: Offset.Zero) + down.position
            val under = rects.entries.firstOrNull { it.value.contains(at0) }?.key
            val swell = if (under == null) null else scope.launch {
                delay(160)
                press.snapTo(0f)
                pressing = under
                press.animateTo(1f, tween((viewConfiguration.longPressTimeoutMillis - 160).toInt().coerceAtLeast(80), easing = LinearEasing))
            }
            // a press that stays put for the long-press time; anything else is left to the cards/grid
            val early = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val c = e.changes.firstOrNull { it.id == down.id }
                    if (c == null || !c.pressed || e.changes.size > 1 || c.isConsumed ||
                        (c.position - down.position).getDistance() > viewConfiguration.touchSlop
                    ) break
                }
            }
            swell?.cancel()
            if (early != null) {
                if (pressing != null) scope.launch {
                    press.animateTo(0f, tween(170))
                    pressing = null
                }
                return@awaitEachGesture
            }

            val origin = gridCoords?.positionInRoot() ?: Offset.Zero
            val hit = rects.entries.firstOrNull { it.value.contains(origin + down.position) } ?: return@awaitEachGesture
            val info = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == hit.key } ?: return@awaitEachGesture
            val local = hit.value.topLeft - origin
            calib = local - info.offset.toOffset()
            grab = down.position - local
            cardSize = hit.value.size
            finger = down.position
            waitFor = null
            id = hit.key
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            // held: it carries on from where the swell got to, up to its full size
            val full = liftScale(cardSize.width, cardSize.height, density)
            val from = if (pressing == hit.key) 1f + (full - 1f) * press.value else 1f
            pressing = null
            scope.launch {
                press.snapTo(0f)
                lift.snapTo(from)
                lift.animateTo(full, tween(120))
            }
            scope.launch { edgeScroll(topEdge, bottomEdge, move) }
            onHold?.invoke(hit.key, origin + down.position)

            var moved = false
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                val c = e.changes.firstOrNull { it.id == down.id }
                e.changes.forEach { it.consume() }
                if (c == null || !c.pressed) break
                if (!moved && (c.position - down.position).getDistance() > viewConfiguration.touchSlop * 1.5f) {
                    moved = true
                    onMoved?.invoke()
                }
                // held still (its menu is up), the card stays where it is
                if (moved || onHold == null) finger = c.position
                step(move)
            }
            val dropped = id
            release()
            if (moved && dropped != null) onDrop?.invoke(dropped)
        }
    }

    private fun step(move: (String, Int) -> Unit) {
        val key = id ?: return
        if (settling) return
        val info = grid.layoutInfo
        if (info === waitFor) return // the last move hasn't been laid out yet
        val centre = finger - grab + Offset(cardSize.width / 2f, cardSize.height / 2f)
        val target = info.visibleItemsInfo.firstOrNull {
            it.key != key && Rect(it.offset.toOffset() + calib, it.size.toSize()).contains(centre)
        } ?: return
        val from = info.visibleItemsInfo.firstOrNull { it.key == key }?.index ?: return
        if (from == target.index) return
        // keep the scroll position where it is (the grid would follow the first visible item)
        if (from == grid.firstVisibleItemIndex || target.index == grid.firstVisibleItemIndex) {
            grid.requestScrollToItem(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
        }
        waitFor = info
        move(key, target.index)
    }

    private suspend fun edgeScroll(topEdge: () -> Float, bottomEdge: () -> Float, move: (String, Int) -> Unit) {
        while (id != null && !settling) {
            withFrameNanos { }
            val y = finger.y
            val top = topEdge()
            val bottom = bottomEdge()
            val d = when {
                y < top -> -((top - y) * 0.2f).coerceAtMost(22f)
                y > bottom -> ((y - bottom) * 0.2f).coerceAtMost(22f)
                else -> 0f
            }
            if (d != 0f) {
                grid.scrollBy(d)
                step(move)
            }
        }
    }

    private fun release() {
        val key = id ?: return
        val s = slot(key)
        scope.launch {
            if (s != null) {
                back.snapTo(finger - grab - s)
                settling = true
                launch { lift.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 420f)) }
                back.animateTo(Offset.Zero, spring(dampingRatio = 0.8f, stiffness = 380f))
            }
            lift.snapTo(1f)
            settling = false
            id = null
        }
    }
}

private fun IntOffset.toOffset() = Offset(x.toFloat(), y.toFloat())
private fun IntSize.toSize() = Size(width.toFloat(), height.toFloat())

/**
 * How big a held thing gets (scale): about 24 dp larger along its longer side, as a held link in
 * the page (Glass.kt liftedCopy), between 3 % and 12 %.
 */
fun liftScale(w: Float, h: Float, density: Float): Float =
    1f + (24f * density / maxOf(w, h, 1f)).coerceIn(0.03f, 0.12f)
