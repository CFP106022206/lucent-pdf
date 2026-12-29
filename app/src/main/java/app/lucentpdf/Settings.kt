package app.lucentpdf

import android.app.LocaleManager
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

// ---- settings: the same grouped lists as Lucent Browser's ----------------------------------------

private class Palette(val dark: Boolean) {
    val bg = if (dark) Color.Black else Color(0xFFF2F2F7)
    val cell = if (dark) Color(0xFF1C1C1E) else Color.White
    val pressed = if (dark) Color(0xFF2C2C2E) else Color(0xFFE5E5EA)
    val text = if (dark) Color(0xFFF5F5F7) else Color(0xFF111114)
    val secondary = if (dark) Color(0x99EBEBF5) else Color(0x993C3C43)
    val sep = if (dark) Color(0x40FFFFFF) else Color(0x333C3C43)
    val blue = if (dark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    val red = if (dark) Color(0xFFFF453A) else Color(0xFFFF3B30)
    val green = if (dark) Color(0xFF30D158) else Color(0xFF34C759)
}

/** A row of a group. */
private class Item(
    val title: String,
    val icon: ImageVector? = null,
    val tile: Color? = null,
    val value: String? = null,
    val sub: String? = null,
    val color: Color? = null,
    val chevron: Boolean = false,
    /** A choice in a list: a check mark at the end when chosen. */
    val checked: Boolean = false,
    /** A switch at the end (on/off), changed with [onSwitch]. */
    val switch: Boolean? = null,
    val onSwitch: ((Boolean) -> Unit)? = null,
    val onLongClick: (() -> Unit)? = null,
    val onClick: (() -> Unit)? = null,
)

/** Settings, iOS style (as in Lucent Browser), over the home screen; follows the system light/dark. */
@Composable
fun SettingsScreen(prefs: Prefs, dark: Boolean, onClose: () -> Unit) {
    val c = remember(dark) { Palette(dark) }
    BackHandler { onClose() }
    val density = LocalDensity.current
    val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    val navBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    val none = remember { MutableInteractionSource() }
    Column(
        Modifier.fillMaxSize().background(c.bg)
            // nothing under the page takes touches
            .clickable(none, indication = null) {},
    ) {
        Header(c, statusTop, onClose)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = navBottom + 24.dp)) {
            MainPage(c, prefs)
        }
    }
}

@Composable
private fun MainPage(c: Palette, prefs: Prefs) {
    val context = LocalContext.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "" }

    LargeTitle(c, stringResource(R.string.settings))
    ChoiceGroup(
        c, header = stringResource(R.string.liquid_glass),
        labels = listOf(stringResource(R.string.glass_clear), stringResource(R.string.glass_tinted)),
        selected = if (readableGlass) 1 else 0,
        onSelect = { prefs.readable = it == 1 },
        // in the same card, as iOS's Appearance with its Automatic switch
        items = listOf(Item(stringResource(R.string.glass_follow_system), switch = glassFollowsSystem, onSwitch = { prefs.followSystem = it })),
        footer = stringResource(R.string.glass_follow_footer),
    ) { i, _ -> GlassSample(c.dark, readable = i == 1) }

    // who opens PDFs tapped in other apps (checked again each time the app comes back)
    var def by remember { mutableStateOf(DefaultPdf.status(context)) }
    val lifecycle = (context as? ComponentActivity)?.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) def = DefaultPdf.status(context) }
        lifecycle?.addObserver(obs)
        onDispose { lifecycle?.removeObserver(obs) }
    }
    val d = def
    Group(
        c, header = stringResource(R.string.general),
        footer = when (d) {
            is PdfDefault.Ours -> null
            is PdfDefault.Other -> stringResource(R.string.default_footer_other, d.label)
            else -> stringResource(R.string.default_footer_none)
        },
        items = listOf(
            Item(
                stringResource(R.string.default_reader), Glyphs.Document, c.red,
                value = when (d) {
                    is PdfDefault.Ours -> stringResource(R.string.app_name)
                    is PdfDefault.Other -> d.label
                    else -> stringResource(R.string.not_set)
                },
                chevron = d !is PdfDefault.Ours,
                onClick = when (d) {
                    is PdfDefault.Ours -> null
                    is PdfDefault.Other -> { { DefaultPdf.openSettings(context, d.pkg) } }
                    else -> { { DefaultPdf.ask(context) } }
                },
            ),
        ),
    )
    LanguageGroup(c)
    Group(
        c,
        items = listOf(Item(stringResource(R.string.app_name), Glyphs.Info, Color(0xFF8E8E93), value = stringResource(R.string.version, version))),
        footer = stringResource(R.string.about_footer),
    )
}

/** Languages on offer (as in res/xml/locales_config.xml), each named in itself; "" follows the system. */
private val Languages = listOf("" to null, "zh-CN" to "简体中文", "zh-TW" to "繁體中文", "en-US" to "English")

/** Which entry of [Languages] a language tag means: zh-Hant-HK picks 繁體中文, en-GB picks English. */
private fun languageKey(tags: String): String {
    val first = tags.substringBefore(',')
    if (first.isEmpty()) return ""
    val loc = java.util.Locale.forLanguageTag(first)
    return when {
        loc.language == "zh" -> if (FileInfo.hant(loc)) "zh-TW" else "zh-CN"
        else -> "en-US"
    }
}

/**
 * The app's own language, kept by the system (LocaleManager): the same choice as the system
 * settings' per-app language, and it survives reinstalling over the top. The activity handles the
 * locale change itself (configChanges), so the page just recomposes in the new language.
 */
@Composable
private fun LanguageGroup(c: Palette) {
    val context = LocalContext.current
    val lm = remember { context.getSystemService(LocaleManager::class.java) }
    var key by remember { mutableStateOf(languageKey(lm.applicationLocales.toLanguageTags())) }
    Group(
        c, header = stringResource(R.string.language),
        footer = stringResource(R.string.language_footer),
        items = Languages.map { (tag, name) ->
            Item(
                name ?: stringResource(R.string.language_system),
                checked = key == tag,
                onClick = {
                    if (key != tag) {
                        key = tag
                        lm.applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
                    }
                },
            )
        },
    )
}

@Composable
private fun Header(c: Palette, statusTop: Dp, done: () -> Unit) {
    val none = remember { MutableInteractionSource() }
    Box(Modifier.fillMaxWidth().padding(top = statusTop).height(48.dp)) {
        BasicText(
            stringResource(R.string.done),
            Modifier.align(Alignment.CenterEnd).padding(end = 16.dp).clickable(none, indication = null, onClick = done).padding(8.dp),
            style = TextStyle(color = c.blue, fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
        )
    }
}

@Composable
private fun LargeTitle(c: Palette, text: String) {
    BasicText(
        text,
        Modifier.padding(start = 20.dp, top = 2.dp, bottom = 10.dp),
        style = TextStyle(color = c.text, fontSize = 34.sp, fontWeight = FontWeight.Bold),
    )
}

@Composable
private fun Group(c: Palette, items: List<Item>, header: String? = null, footer: String? = null) {
    if (header != null) {
        BasicText(
            header,
            Modifier.padding(start = 36.dp, top = 22.dp, bottom = 7.dp),
            style = TextStyle(color = c.secondary, fontSize = 13.sp),
        )
    } else {
        Spacer(Modifier.height(22.dp))
    }
    if (items.isNotEmpty()) {
        Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.cell)) {
            items.forEachIndexed { i, it -> Cell(c, it, first = i == 0) }
        }
    }
    if (footer != null) {
        BasicText(
            footer,
            Modifier.padding(start = 36.dp, end = 36.dp, top = 7.dp),
            style = TextStyle(color = c.secondary, fontSize = 13.sp, lineHeight = 18.sp),
        )
    }
}

@Composable
private fun Cell(c: Palette, it: Item, first: Boolean) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(if (pressed) c.pressed else c.cell, tween(if (pressed) 40 else 260), label = "cellPress")
    val hasIcon = it.icon != null
    Box(
        Modifier
            .fillMaxWidth()
            .background(bg)
            .then(
                if (it.onClick != null || it.onLongClick != null) {
                    Modifier.combinedClickable(interaction, indication = null, onLongClick = it.onLongClick, onClick = { it.onClick?.invoke() })
                } else Modifier,
            ),
    ) {
        if (!first) {
            Box(Modifier.padding(start = if (hasIcon) 62.dp else 18.dp).fillMaxWidth().height(0.5.dp).background(c.sep))
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = 18.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (it.icon != null) {
                Box(
                    Modifier.size(30.dp).clip(iconShape(30.dp)).background(it.tile ?: c.blue),
                    contentAlignment = Alignment.Center,
                ) { Glyph(it.icon, Color.White, size = 19.dp) }
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f)) {
                BasicText(
                    it.title,
                    style = TextStyle(color = it.color ?: c.text, fontSize = 17.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (it.sub != null) {
                    BasicText(it.sub, style = TextStyle(color = c.secondary, fontSize = 13.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (it.value != null) {
                BasicText(
                    it.value,
                    Modifier.padding(start = 10.dp).widthIn(max = 200.dp),
                    style = TextStyle(color = c.secondary, fontSize = 17.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (it.switch != null) {
                GlassSwitch(it.switch, { v -> it.onSwitch?.invoke(v) }, c.dark, Modifier.padding(start = 10.dp))
            }
            if (it.checked) {
                Glyph(Glyphs.Check, c.blue, Modifier.padding(start = 6.dp), size = 18.dp)
            }
            if (it.chevron) {
                Glyph(Glyphs.Forward, c.secondary.copy(alpha = 0.45f), Modifier.padding(start = 6.dp), size = 15.dp)
            }
        }
    }
}

@Composable
private fun ChoiceGroup(
    c: Palette,
    header: String,
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    /** Rows under the choice, in the same card. */
    items: List<Item> = emptyList(),
    footer: String? = null,
    picture: @Composable (index: Int, chosen: Boolean) -> Unit,
) {
    BasicText(header, Modifier.padding(start = 36.dp, top = 22.dp, bottom = 7.dp), style = TextStyle(color = c.secondary, fontSize = 13.sp))
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.cell)) {
    Row(Modifier.fillMaxWidth().padding(vertical = 18.dp, horizontal = 8.dp)) {
        labels.forEachIndexed { i, label ->
            val chosen = i == selected
            Column(
                Modifier.weight(1f).clickable(remember { MutableInteractionSource() }, indication = null) { onSelect(i) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                picture(i, chosen)
                Spacer(Modifier.height(10.dp))
                BasicText(label, style = TextStyle(color = c.text, fontSize = 17.sp))
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.size(28.dp).clip(CircleShape)
                        .then(if (chosen) Modifier.background(c.blue) else Modifier.border(1.5.dp, c.sep, CircleShape)),
                    contentAlignment = Alignment.Center,
                ) { if (chosen) Glyph(Glyphs.Check, Color.White, size = 16.dp) }
            }
        }
    }
    items.forEach { Cell(c, it, first = false) }
    }
    if (footer != null) {
        BasicText(footer, Modifier.padding(start = 36.dp, end = 36.dp, top = 7.dp), style = TextStyle(color = c.secondary, fontSize = 13.sp, lineHeight = 18.sp))
    }
}

/**
 * A bit of a page (picture and lines of "text", no words) with a glass capsule over it, in the real
 * glass of one mode: the same preview as Lucent Browser's, with the reader's ‹ and ⋯.
 */
@Composable
private fun GlassSample(dark: Boolean, readable: Boolean) {
    val style = GlassStyle.of(dark, readable)
    val page = rememberLayerBackdrop()
    val ink = if (dark) Color(0xFFE5E5EA) else Color(0xFF3A3A3C)
    Box(Modifier.size(width = 112.dp, height = 92.dp).clip(RoundedCornerShape(14.dp))) {
        Column(
            Modifier.matchParentSize().layerBackdrop(page).background(if (dark) Color.Black else Color.White).padding(8.dp),
        ) {
            Box(
                Modifier.fillMaxWidth().height(24.dp).clip(RoundedCornerShape(6.dp)).background(
                    androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFFFF9F0A), Color(0xFFFF375F), Color(0xFF5E5CE6), Color(0xFF30B0C7))),
                ),
            )
            Spacer(Modifier.height(6.dp))
            for (w in listOf(0.6f, 1f, 0.85f)) {
                Box(Modifier.fillMaxWidth(w).height(4.dp).clip(CircleShape).background(ink))
                Spacer(Modifier.height(4.dp))
            }
            Row(Modifier.fillMaxWidth().weight(1f)) {
                for (col in listOf(Color(0xFF34C759), Color(0xFFFF9F0A), Color(0xFF0A84FF), Color(0xFFFF375F), Color(0xFFBF5AF2), ink)) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(col))
                }
            }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).size(width = 102.dp, height = 42.dp)
                .glass(page, style).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(Glyphs.Back, style.content, size = 17.dp)
            Box(Modifier.weight(1f).padding(horizontal = 9.dp).height(6.dp).clip(CircleShape).background(style.content))
            Glyph(Glyphs.More, style.content, size = 17.dp)
        }
    }
}
