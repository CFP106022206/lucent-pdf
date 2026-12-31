package app.lumilipdf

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
import androidx.compose.ui.text.withStyle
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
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

// ---- settings: the same grouped lists as Lumili Browser's ----------------------------------------

private class Palette(val dark: Boolean) {
    val bg = if (dark) Color.Black else Color(0xFFF2F2F7)
    val cell = if (dark) Color(0xFF1C1C1E) else Color.White
    val pressed = if (dark) Color(0xFF2C2C2E) else Color(0xFFE5E5EA)
    val text = if (dark) Color(0xFFF5F5F7) else Color(0xFF111114)
    val secondary = if (dark) Color(0x99EBEBF5) else Color(0x993C3C43)
    val sep = if (dark) Color(0x40FFFFFF) else Color(0x333C3C43)
    /** The theme colour (设置 › 主题颜色), the system blue by default. */
    val blue: Color get() = accentColor(dark)
    val red = if (dark) Color(0xFFFF453A) else Color(0xFFFF3B30)
    val green = if (dark) Color(0xFF30D158) else Color(0xFF34C759)
}

/** A row of a group. */
private class Item(
    val title: String,
    val icon: ImageVector? = null,
    val tile: Color? = null,
    val value: String? = null,
    /** The value's colour (secondary when null): the theme's blue for something to tap. */
    val valueColor: Color? = null,
    /** The value a size smaller (a status, as 有新版本！). */
    val valueSmall: Boolean = false,
    val sub: String? = null,
    val color: Color? = null,
    val chevron: Boolean = false,
    /** A choice in a list: a check mark at the end when chosen. */
    val checked: Boolean = false,
    /** A switch at the end (on/off), changed with [onSwitch]. */
    val switch: Boolean? = null,
    val onSwitch: ((Boolean) -> Unit)? = null,
    val onLongClick: (() -> Unit)? = null,
    /** Drawn at the end of the row (the wallpaper's thumbnail). */
    val trailing: (@Composable () -> Unit)? = null,
    val onClick: (() -> Unit)? = null,
)

/**
 * Settings, iOS style (as in Lumili Browser), over the home screen; follows the system light/dark.
 * Pages push in from the right; the glass back button at the top left goes back (on the first
 * page it closes the settings). [onRecentsCleared]: 清除最近打开的记录 was done.
 */
@Composable
fun SettingsScreen(prefs: Prefs, dark: Boolean, onClose: () -> Unit, onRecentsCleared: () -> Unit = {}) {
    val c = remember(dark) { Palette(dark) }
    var stack by remember { mutableStateOf(listOf("main")) }
    fun push(p: String) { stack = stack + p }
    fun pop() { if (stack.size > 1) stack = stack.dropLast(1) else onClose() }
    BackHandler { pop() }
    val density = LocalDensity.current
    val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    val navBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    val none = remember { MutableInteractionSource() }
    // the whole sheet, for the glass of a question asked over it
    val sheet = rememberLayerBackdrop()
    var ask by remember { mutableStateOf<SettingsAsk?>(null) }
    Box(
        Modifier.fillMaxSize().background(c.bg)
            // nothing under the page takes touches
            .clickable(none, indication = null) {},
    ) {
        val depth = stack.size
        var lastDepth by remember { mutableIntStateOf(depth) }
        val forward = depth >= lastDepth
        LaunchedEffect(depth) { lastDepth = depth }
        AnimatedContent(
            targetState = stack.last(),
            modifier = Modifier.fillMaxSize().layerBackdrop(sheet),
            transitionSpec = {
                if (forward) {
                    (slideInHorizontally(tween(300)) { it } + fadeIn(tween(200))) togetherWith
                        (slideOutHorizontally(tween(300)) { -it / 4 } + fadeOut(tween(200)))
                } else {
                    (slideInHorizontally(tween(300)) { -it / 4 } + fadeIn(tween(200))) togetherWith
                        (slideOutHorizontally(tween(300)) { it } + fadeOut(tween(200)))
                }
            },
            label = "settingsPage",
        ) { page ->
            // the page scrolls under the header's glass back button
            val bd = rememberLayerBackdrop()
            Box(Modifier.fillMaxSize().background(c.bg)) {
                Column(
                    Modifier.fillMaxSize().layerBackdrop(bd).background(c.bg).verticalScroll(rememberScrollState())
                        .padding(top = statusTop + HeaderH, bottom = navBottom + 24.dp),
                ) {
                    when (page) {
                        "main" -> MainPage(c, prefs, ::push, ask = { ask = it }, onRecentsCleared)
                        "theme" -> ThemePage(c, prefs)
                    }
                }
                Header(c, bd, statusTop, if (page == "theme") stringResource(R.string.theme_color) else "", onBack = { pop() })
            }
        }
        AskCard(c, sheet, navBottom, ask) { ask = null }
    }
}

/** Height of the header under the status bar. */
private val HeaderH = 56.dp

@Composable
private fun MainPage(c: Palette, prefs: Prefs, push: (String) -> Unit, ask: (SettingsAsk) -> Unit, onRecentsCleared: () -> Unit) {
    val context = LocalContext.current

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
    Group(
        c, header = stringResource(R.string.reading),
        footer = stringResource(R.string.compact_pages_footer),
        items = listOf(Item(stringResource(R.string.compact_pages), switch = PageGap.compact, onSwitch = { PageGap.set(it) })),
    )
    // 仅用触控笔绘图: turns on by itself the first time a stylus is used (see Stylus)
    Group(
        c, header = stringResource(R.string.stylus_header),
        footer = stringResource(R.string.stylus_only_footer),
        items = listOf(Item(stringResource(R.string.stylus_only), switch = Stylus.only, onSwitch = { Stylus.set(it) })),
    )
    WallpaperGroup(c, prefs, push, ask)
    AppIconGroup(c)
    StorageGroup(c, prefs, ask, onRecentsCleared)
    LanguageGroup(c)
    UpdateGroup(c, ask)
}

/** The home screen icon: dark or light (see [AppIcon]), shown as they look there. */
@Composable
private fun AppIconGroup(c: Palette) {
    val context = LocalContext.current
    var light by remember { mutableStateOf(AppIcon.chosenLight(context)) }
    ChoiceGroup(
        c, header = stringResource(R.string.app_icon),
        // light on the left, dark on the right
        labels = listOf(stringResource(R.string.icon_light), stringResource(R.string.icon_dark)),
        selected = if (light) 0 else 1,
        onSelect = { i ->
            light = i == 0
            AppIcon.choose(context, light)
        },
        footer = stringResource(R.string.app_icon_footer),
    ) { i, _ ->
        // the full-bleed foreground (108 dp), its visible middle 72 dp in a launcher-like squircle
        Box(Modifier.size(72.dp).clip(RoundedCornerShape(19.dp))) {
            androidx.compose.foundation.Image(
                androidx.compose.ui.res.painterResource(if (i == 0) R.mipmap.ic_launcher_light_fg else R.mipmap.ic_launcher_fg),
                null,
                Modifier.fillMaxSize().graphicsLayer { scaleX = 1.5f; scaleY = 1.5f },
            )
        }
    }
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

/**
 * The header floats over the page, which scrolls under it: the page's colour fades in behind the
 * title, and back is a liquid glass button looking at the page (as in Lumili Browser).
 */
@Composable
private fun Header(c: Palette, bd: com.kyant.backdrop.backdrops.LayerBackdrop, statusTop: Dp, title: String, onBack: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(statusTop + HeaderH)
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to c.bg, 0.55f to c.bg.copy(alpha = 0.92f), 1f to c.bg.copy(alpha = 0f))),
    )
    Box(Modifier.fillMaxWidth().padding(top = statusTop).height(HeaderH)) {
        GlassIconButton(
            bd, if (c.dark) GlassStyle.Dark else GlassStyle.Light, Glyphs.Back, onBack,
            Modifier.align(Alignment.CenterStart).padding(start = 14.dp), size = 44.dp,
        )
        if (title.isNotEmpty()) {
            BasicText(
                title,
                Modifier.align(Alignment.Center).padding(horizontal = 72.dp),
                style = TextStyle(color = c.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
                ) { Glyph(it.icon, onColor(it.tile ?: c.blue), size = 19.dp) }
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
                    style = TextStyle(color = it.valueColor ?: c.secondary, fontSize = if (it.valueSmall) 15.sp else 17.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            it.trailing?.let { t -> Box(Modifier.padding(start = 10.dp)) { t() } }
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
 * glass of one mode: the same preview as Lumili Browser's, with the reader's ‹ and ⋯.
 */
@Composable
private fun GlassSample(dark: Boolean, readable: Boolean) {
    val style = GlassStyle.of(dark, readable)
    val page = rememberLayerBackdrop()
    val ink = if (dark) Color(0xFFE5E5EA) else Color(0xFF3A3A3C)
    Box(Modifier.size(width = 112.dp, height = 92.dp).clip(RoundedCornerShape(14.dp))) {
        Column(
            Modifier.matchParentSize().layerBackdrop(page).background(if (dark) DarkPaper else Color.White).padding(8.dp),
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

// ---- 壁纸 and 主题颜色 ----------------------------------------------------------------------------

/** 壁纸 (behind the home screen, blurred or not) and the way into 主题颜色. */
@Composable
private fun WallpaperGroup(c: Palette, prefs: Prefs, push: (String) -> Unit, ask: (SettingsAsk) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) scope.launch {
            if (!Wallpapers.set(context, uri)) {
                android.widget.Toast.makeText(context, context.getString(R.string.cant_read_image), android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    fun pick() = picker.launch(
        androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly),
    )
    val home = Wallpapers.home
    val change = stringResource(R.string.change_image)
    val remove = stringResource(R.string.remove_wallpaper)
    val title = stringResource(R.string.home_wallpaper)
    Group(
        c, header = stringResource(R.string.wallpaper),
        footer = stringResource(R.string.wallpaper_footer),
        items = listOf(
            Item(
                title, Glyphs.Image, Color(0xFF30B0C7),
                value = if (home == null) stringResource(R.string.not_set) else null,
                chevron = home == null,
                trailing = if (home != null) ({
                    androidx.compose.foundation.Image(
                        home, null,
                        Modifier.size(width = 30.dp, height = 40.dp).clip(RoundedCornerShape(6.dp)),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    )
                }) else null,
            ) {
                if (home == null) pick()
                else ask(
                    SettingsAsk(
                        title, null,
                        listOf(
                            AskButton(change, danger = false) { pick() },
                            AskButton(remove, danger = true) { Wallpapers.clear(context) },
                        ),
                    ),
                )
            },
            Item(stringResource(R.string.wall_blur), switch = wallBlur, onSwitch = { prefs.blurWallpaper = it }),
            Item(
                stringResource(R.string.theme_color), Glyphs.Contrast, c.blue,
                value = if (themeAccent == 0) stringResource(R.string.default_value) else stringResource(R.string.custom),
                chevron = true,
            ) { push("theme") },
            Item(stringResource(R.string.accent_fix), sub = stringResource(R.string.accent_fix_sub), switch = accentFix, onSwitch = { prefs.fixAccent = it }),
        ),
    )
}

/** 主题颜色: the colour picker of the markup tools, for the app's own colour. */
@Composable
private fun ThemePage(c: Palette, prefs: Prefs) {
    var mode by remember { mutableIntStateOf(0) }
    val style = remember(c.dark) { GlassStyle.of(c.dark, false) }
    Spacer(Modifier.height(22.dp))
    ColorPicker(
        style,
        // the colour as chosen (not as mended for this screen), so the picker shows what was picked
        color = if (themeAccent != 0) themeAccent else c.blue.toArgb(),
        mode = mode,
        onMode = { mode = it },
        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.cell).padding(16.dp),
        surface = c.cell,
    ) { prefs.accent = it }
    BasicText(
        stringResource(R.string.theme_footer),
        Modifier.padding(start = 36.dp, end = 36.dp, top = 7.dp),
        style = TextStyle(color = c.secondary, fontSize = 13.sp, lineHeight = 18.sp),
    )
    // the theme colour back, and the presets' built-in colours (once a slot has one of the user's)
    val restore = listOfNotNull(
        if (themeAccent != 0) Item(stringResource(R.string.restore_default), color = c.blue) { prefs.accent = 0 } else null,
        if (Swatches.changed) Item(stringResource(R.string.color_reset_presets), color = c.blue) { Swatches.reset() } else null,
    )
    if (restore.isNotEmpty()) Group(c, items = restore)
}

// ---- 存储: thumbnails and the recent list --------------------------------------------------------

@Composable
private fun StorageGroup(c: Palette, prefs: Prefs, ask: (SettingsAsk) -> Unit, onRecentsCleared: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    val size by androidx.compose.runtime.produceState<Long?>(null, refresh) { value = Thumbs.size(context) }
    val clearQ = stringResource(R.string.clear_recents_q)
    val clearMsg = stringResource(R.string.clear_recents_msg)
    val clear = stringResource(R.string.clear)
    Group(
        c, header = stringResource(R.string.storage),
        footer = stringResource(R.string.storage_footer),
        items = listOf(
            Item(stringResource(R.string.thumb_cache), value = size?.let { android.text.format.Formatter.formatShortFileSize(context, it) } ?: "…"),
            Item(stringResource(R.string.clear_thumbs), color = c.blue) {
                scope.launch {
                    Thumbs.clear(context)
                    refresh++
                    android.widget.Toast.makeText(context, context.getString(R.string.thumbs_cleared), android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            Item(stringResource(R.string.clear_recents), color = c.red) {
                ask(
                    SettingsAsk(
                        clearQ, clearMsg,
                        listOf(AskButton(clear, danger = true) {
                            prefs.clearRecents()
                            onRecentsCleared()
                            android.widget.Toast.makeText(context, context.getString(R.string.recents_cleared), android.widget.Toast.LENGTH_SHORT).show()
                        }),
                    ),
                )
            },
        ),
    )
}

// ---- a question on a glass card, as Lumili Browser's -----------------------------------------------

private class AskButton(val label: String, val danger: Boolean, val run: () -> Unit)

/** Up on a glass card over the settings: what it asks, its buttons, then 取消. */
private class SettingsAsk(
    val title: String,
    val message: String?,
    val buttons: List<AskButton>,
    /** Under the message (an update's notes). */
    val body: (@Composable (GlassStyle) -> Unit)? = null,
    /** The last button's words, 取消 when null. */
    val cancel: String? = null,
)

/**
 * The question comes up from the bottom over the dimmed settings, in the same light glass as the
 * menus (what is behind is known: plain rows). A tap on the dimmed part, or back, cancels.
 */
@Composable
private fun AskCard(c: Palette, backdrop: com.kyant.backdrop.backdrops.LayerBackdrop, navBottom: Dp, ask: SettingsAsk?, dismiss: () -> Unit) {
    val style = if (c.dark) GlassStyle.Dark else GlassStyle.Light
    var last by remember { mutableStateOf<SettingsAsk?>(null) }
    if (ask != null) last = ask
    if (ask != null) BackHandler { dismiss() }
    val none = remember { MutableInteractionSource() }
    androidx.compose.animation.AnimatedVisibility(ask != null, enter = fadeIn(tween(180)), exit = fadeOut(tween(200))) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (c.dark) 0.35f else 0.2f)).clickable(none, indication = null) { dismiss() })
    }
    Box(Modifier.fillMaxSize().padding(bottom = navBottom + 14.dp), contentAlignment = Alignment.BottomCenter) {
        androidx.compose.animation.AnimatedVisibility(
            ask != null,
            enter = androidx.compose.animation.slideInVertically(androidx.compose.animation.core.spring(dampingRatio = 0.82f, stiffness = 520f)) { it / 2 } +
                androidx.compose.animation.scaleIn(androidx.compose.animation.core.spring(dampingRatio = 0.8f, stiffness = 600f), initialScale = 0.92f) + fadeIn(tween(140)),
            exit = androidx.compose.animation.slideOutVertically(tween(220)) { it / 3 } +
                androidx.compose.animation.scaleOut(tween(220), targetScale = 0.94f) + fadeOut(tween(180)),
        ) {
            val a = last ?: return@AnimatedVisibility
            Column(
                Modifier
                    .padding(horizontal = 12.dp)
                    .widthIn(max = 440.dp)
                    .fillMaxWidth()
                    .glassPanel(backdrop, style, panelShape(32.dp))
                    .clickable(none, indication = null) {}
                    .padding(start = 18.dp, end = 18.dp, top = 24.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BasicText(
                    a.title,
                    Modifier.padding(horizontal = 6.dp),
                    style = TextStyle(color = style.content, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                )
                if (!a.message.isNullOrEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    BasicText(
                        a.message,
                        Modifier.padding(horizontal = 6.dp),
                        style = TextStyle(color = style.secondary, fontSize = 15.sp, lineHeight = 21.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                    )
                }
                a.body?.let { b ->
                    Spacer(Modifier.height(14.dp))
                    b(style)
                }
                Spacer(Modifier.height(12.dp))
                a.buttons.forEach { b ->
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier.fillMaxWidth().height(50.dp).clip(CapsuleShape).background(if (b.danger) c.red else c.blue)
                            .pillPress(style.dark, insetX = 0.dp, insetY = 0.dp) { dismiss(); b.run() },
                        contentAlignment = Alignment.Center,
                    ) { BasicText(b.label, style = TextStyle(color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)) }
                }
                Spacer(Modifier.height(4.dp))
                Box(
                    Modifier.fillMaxWidth().height(48.dp).pillPress(style.dark, insetX = 0.dp) { dismiss() },
                    contentAlignment = Alignment.Center,
                ) { BasicText(a.cancel ?: stringResource(R.string.cancel), style = TextStyle(color = c.blue, fontSize = 17.sp)) }
            }
        }
    }
}

// ---- 检查更新 ------------------------------------------------------------------------------------

/**
 * The app's row (its version; what a check found, the download, 已下载，点此安装) and 自动检查更新.
 * A tap on the row: checks, or shows what is new (下载并安装 / 稍后), or installs.
 */
@Composable
private fun UpdateGroup(c: Palette, ask: (SettingsAsk) -> Unit) {
    val context = LocalContext.current
    remember { Updater.load(context) }
    val name = remember { Updater.versionName(context) }
    val code = remember { Updater.versionCode(context) }
    fun start() {
        Updater.download(context)
        android.widget.Toast.makeText(context, context.getString(R.string.update_background), android.widget.Toast.LENGTH_SHORT).show()
    }
    // the download's notification needs leave to show; it downloads either way
    val notify = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { start() }
    fun begin() {
        if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) start()
        else notify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    val rel = Updater.latest
    val p = Updater.progress
    val status = when {
        Updater.ready -> stringResource(R.string.update_ready)
        p != null -> stringResource(R.string.update_downloading, p.percent)
        Updater.checking -> stringResource(R.string.update_checking)
        rel != null -> stringResource(R.string.update_new)
        Updater.told == true -> stringResource(R.string.update_latest)
        Updater.told == false -> stringResource(R.string.update_failed)
        else -> null
    }
    val toTap = Updater.ready || (rel != null && p == null && !Updater.checking)
    val title = stringResource(R.string.app_name)
    Group(
        c,
        items = listOf(
            Item(
                title, Glyphs.Info, Color(0xFF8E8E93),
                sub = stringResource(R.string.version_code, name, code),
                value = status,
                valueColor = if (toTap) c.blue else null,
                valueSmall = true,
                onClick = {
                    when {
                        Updater.ready -> (context as? android.app.Activity)?.let { Updater.install(it) }
                        p != null || Updater.checking -> {}
                        rel != null -> ask(
                            SettingsAsk(
                                context.getString(R.string.update_title, title, rel.version),
                                if (rel.size > 0) context.getString(R.string.update_size, String.format(java.util.Locale.ROOT, "%.1f", rel.size / 1048576.0)) else null,
                                listOf(AskButton(context.getString(R.string.update_download), danger = false) { begin() }),
                                body = { st -> UpdateNotes(Updater.notes, st) },
                                cancel = context.getString(R.string.update_later),
                            ),
                        )
                        else -> Updater.check(context, byTap = true)
                    }
                },
            ),
            Item(stringResource(R.string.update_auto), sub = stringResource(R.string.update_auto_sub), switch = Updater.auto, onSwitch = { Updater.turnAuto(it) }),
        ),
        footer = stringResource(R.string.about_footer),
    )
}

/** An update's notes: the CHANGELOG's Markdown, as headings, notes and (nested) points. */
@Composable
private fun UpdateNotes(md: String?, style: GlassStyle) {
    Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState()).padding(horizontal = 6.dp)) {
        if (md == null) {
            BasicText(
                stringResource(R.string.update_notes_missing),
                Modifier.fillMaxWidth(),
                style = TextStyle(color = style.secondary, fontSize = 15.sp, lineHeight = 21.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
            )
            return@Column
        }
        val lines = remember(md) { md.lines() }
        // the version's own heading only when there are several (the card's title says the one)
        val several = lines.count { it.startsWith("## ") } > 1
        val body = TextStyle(color = style.content, fontSize = 15.sp, lineHeight = 21.sp)
        for (raw in lines) {
            val line = raw.trimEnd()
            val t = line.trimStart()
            when {
                t.isEmpty() -> {}
                line.startsWith("## ") -> if (several) BasicText(
                    t.removePrefix("## "), Modifier.padding(top = 12.dp, bottom = 2.dp),
                    style = body.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold),
                )
                line.startsWith("### ") -> BasicText(
                    t.removePrefix("### "), Modifier.padding(top = 10.dp, bottom = 2.dp),
                    style = body.copy(fontWeight = FontWeight.SemiBold),
                )
                // the release's date
                Regex("""\d{4}-\d{2}-\d{2}""").matches(t) -> {}
                t.startsWith(">") -> BasicText(
                    inlineMd(t.removePrefix(">").trim()), Modifier.padding(top = 6.dp),
                    style = body.copy(color = style.secondary, fontSize = 14.sp, lineHeight = 20.sp),
                )
                t.startsWith("- ") -> {
                    val level = (line.length - t.length) / 2
                    Row(Modifier.padding(start = (level * 16).dp, top = 4.dp)) {
                        BasicText("•", Modifier.padding(end = 8.dp), style = body.copy(color = style.secondary))
                        BasicText(inlineMd(t.removePrefix("- ")), style = body)
                    }
                }
                else -> BasicText(inlineMd(t), Modifier.padding(top = 4.dp), style = body)
            }
        }
    }
}

/** **bold** kept bold; links and `code` as their plain words. */
private fun inlineMd(s: String) = androidx.compose.ui.text.buildAnnotatedString {
    val token = Regex("""\*\*(.+?)\*\*|\[(.+?)]\((.+?)\)|`(.+?)`""")
    var at = 0
    for (m in token.findAll(s)) {
        append(s.substring(at, m.range.first))
        val (bold, link, _, code) = m.destructured
        when {
            bold.isNotEmpty() -> withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold)) { append(bold) }
            link.isNotEmpty() -> append(link)
            else -> append(code)
        }
        at = m.range.last + 1
    }
    append(s.substring(at))
}
