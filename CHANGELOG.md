# Changelog

**English** | [简体中文](CHANGELOG.zh-CN.md) | [繁體中文](CHANGELOG.zh-TW.md)

What changed in each version. To download, see the [README](README.md#download).

## 0.5.0

2027-01-03

### New

- **Restore Original** (title menu): how the file looked before Lumili PDF first changed it is kept for 7 days, and you can go back to it.
- **Decrypt / Encrypt** (… menu): they change the file itself instead of saving a copy. The original is backed up first.
  - Encrypted files are read-only. Entering markup or page management shows “Encrypted files are read-only” at the bottom, with a “Decrypt” button beside it.
  - Encrypted files show a lock on their home-screen thumbnail.
- **Clear Edit History** (… menu): markup is saved by appending, so what you changed or deleted stays in the file, and the file slowly grows. This rewrites the file from what it holds now: it looks the same, but it's smaller.
  - Digitally signed files are left unchanged, since their signature would break.
  - Files you share or save elsewhere never carry the edit history.
- **Flatten Markup** (a switch when you Save PDF, off by default): markup is drawn into the pages themselves, so every reader and printer shows it. Markup in that copy can no longer be edited.
- **Markup added by other apps**: the lasso picks it up, to move, scale or delete as a whole. Its look, author and notes stay untouched.
- **File changed elsewhere**: before saving, you're asked whether to “Overwrite” or “Save As”.
- **Files you can only read**: you're asked to choose the file again to get permission to change it, or to save a copy.
- A failed save shows “Not Saved · Tap to Retry”.

### Improved

- **Faster saving**: ✓ and leaving a file only append what's new; markup you didn't touch is kept as it is. Even files of several hundred MB save quickly.
- **Large files**: only the parts needed are read, and Save PDF, Encrypt and Decrypt no longer fill up memory.
- **In other readers**: highlighter sits behind the text everywhere; each mark is saved on its own, so some readers no longer show only the last one; printing shows them too.
- **Dark background**:
  - Markup and photos added by other apps keep their own colours instead of being inverted with the page.
  - Switching quickly between dark and light no longer flashes inverted colours.
- **Lasso scaling**: the aspect ratio is locked by default, and a mark you unlock stays unlocked. Shapes are locked by default too.
- **Reading position and settings**: after saving, or when the same file is opened from different places (a file manager, Recents, …), it remembers where you were. The dark background and inserted text carry over too.
- **Animation**: going back home, the page fades into its thumbnail, which then shrinks.
- **Markup mode**: the done button at the top right is now a ✓ in the theme colour.
- **Text selection menu**: it only appears above the selection.
- **Settings**:
  - “Follow System Dark Mode” is now “Liquid Glass Colours Follow System”.
  - “Compact Page Gaps” and “Only Draw with Stylus” are now one group. Compact Page Gaps puts pages right next to each other, with a thin line between them.
- **Menus**:
  - “Export PDF” is now “Save PDF”.
  - Search is gone from the … menu; it's still in the bottom toolbar and the text selection menu.
- **File info**: the location shows the real folder (Internal storage/Download/…).
- **Recents**: up to 30 files; records of files not opened for 90 days are cleared.

### Fixed

- A photo across two pages lost its part on the other page after one save, or came back with a missing corner.
- Some pages with markup from other apps made the app crash as soon as they opened.
- Save PDF failing.
- The current page turning light when entering markup on a dark background.
- After turning markup off and on again, the lasso and eraser couldn't reach the marks.
- A decrypted file still being treated as encrypted after reopening.

## 0.4.0

2027-01-01

> From this version on, the app can check for updates itself. On 0.3.0, install this version by hand once; after that, new versions are announced in Settings.

### New

- **Update check**: tap the version row at the bottom of Settings to check.
  - A new version shows “New Version!”, and a small red dot appears on the home screen's Settings button. Tap to see what's new, then “Download and Install” or “Later”.
  - It downloads in the background, with progress and time left in the notification. When it's done, tap the notification or the version row to install; it never installs by itself.
  - The package is checked first: it must be Lumili PDF itself, signed with the same key, and newer, before it goes to the system's installer.
  - “Check for Updates Automatically” is on by default: at most once a day, and it only tells you, never downloads.
- **Colour picker**:
  - A saturation slider under the spectrum, for greyish and muted (Morandi-like) colours.
  - A “＋” beside the colour on the spectrum and sliders pages saves it into any preset slot.
  - The presets are rearranged into five rows (greys, vivid, deep for writing, pale for highlighting, muted), one hue per column.
  - “Restore Default Palette” is beside the palette's title, and in Settings' theme colour too.

### Improved

- **Scrollbar**:
  - Its thumb is as long as the share of the document on screen (at most 200 dp), so it's easier to grab in long files.
  - Hold it for about 0.2 s to drag; the system's back gesture no longer takes the touch.
  - Thrown, it slows down gently as on iOS and bounces off the ends. A touch while it glides only stops it; hold it again to grab it.
  - It also shows while the pages bounce past an end, squashed against it.
  - It fades 1.5 s after you stop, and a touch starts that again.
- **Bounce**: deeper and softer at the ends. Letting go after pulling past an end carries on at your finger's speed before springing back, instead of stopping dead.
- **Theme colour › Increase Visibility**: worked out against how the glass actually looks; on dark glass it's only made lighter, on light glass only darker. The theme colour tile's pattern in Settings turns white or black to suit its colour.
- **Markup**: scaling a selection keeps its lines' width exactly (highlighter strokes no longer thicken).
- **Text selection**:
  - The handles at the ends are Android's teardrops.
  - The Copy / Select All menu scrolls with the text and fades out when it leaves the screen, instead of sticking to the edge.
- **Text fields**: the Cut / Copy / Paste menu on a long press is liquid glass, like the text selection menu.
- **Width panel**: the slider is no longer squeezed by the quick sizes, and its preview dot lines up with them.

## 0.3.0

2027-01-01

> Upgrading from 0.2.x: the app is now called Lumili PDF and its package name changed, so it doesn't install over the old version, and you'll see two icons. It's best to uninstall 0.2.x first; its recent files and settings don't carry over.

### New

- **Markup across pages**:
  - Drag a selected mark onto the next page: crossing the edge between two pages, the part past it shows on the next one.
  - A line written with the pen or highlighter past the bottom of a page carries on into the next one.
  - The lasso goes past its page and takes a mark over two pages whole.
  - Dragging a mark near the top or bottom of the screen scrolls the pages.
  - Written into the file, the mark shows going over in other readers too.
- **Theme Color › Boost Visibility** (on by default): a theme color too dark for dark mode, or too light for light mode, is adjusted until it is easy to see, its hue kept.
- **App icon**: a dark one and a light one, chosen in Settings.
- **Only Draw with Stylus**: only the stylus draws; fingers scroll and zoom as usual, and a palm on the screen leaves no marks. It turns on by itself the first time you use a stylus. The stylus's eraser end, or its side button held down, erases.
- **Text marks**: a chosen weight (stepless, with a live preview); tap the pen later to change the words. Signatures get an adjustable line weight too.
- Home thumbnails show markup.

### Improved

- **Dark background**:
  - Dark grey paper instead of pure black, in exported PDFs too.
  - Each file remembers its own background, and its home thumbnail shows it.
- **Scrollbar**:
  - Can be grabbed right after a fast scroll.
  - Let go while dragging and it glides on; tap to stop it.
  - Easier to take hold of.
- **Sliders**: the knob follows your finger and moves with the same spring as the tab switch's glass; finer steps and a thicker track.
- The selection box, its handles, text selection, the width slider and the color code field use the theme color.
- **Clean shapes**: a circle that stops a little short of its start, or runs past it, still closes; a square no longer passes for a circle.
- Text recognition: search highlights and selection sit on each character (pages recognized before are recognized again once).
- Files picked from the system's Documents or Recent views can be renamed too.
- New icon.

### Fixed

- Erasing every mark didn't save the file, so the strokes were still there when reopened and on the home thumbnail.

## 0.2.0

2026-12-30 (then called Lucent PDF)

> Upgrading from 0.1.x: the app was renamed and its package name changed, so it doesn't install over the old version. It's best to uninstall 0.1.x first.

### New

- **Manage Pages**: … menu → Manage Pages shows every page as a thumbnail.
  - Drag to reorder; hold to rotate, duplicate or delete; select several to do it to all of them at once.
  - “+” at the bottom right adds a blank page.
  - Up to 30 steps of undo.
  - Markup and photos move with their pages.
  - Deleting pages breaks the outline entries and links that point to them; saving takes the pages out of the file for good.
- **New PDF**: make a blank PDF straight from the home screen.
- **Insert photos**: “Add Photo” in markup, to move, scale, rotate and crop. Only the cropped part is saved.
- **Export PDF**: save a copy from the … menu. With the dark background on, you can choose “Keep Dark Background”, so others see the pages dark too.
- **Languages**: Simplified Chinese, Traditional Chinese and English, following the system language or chosen in Settings.
- **Settings**: home wallpaper and wallpaper blur, theme color, liquid glass (clear / readable), follow the system's dark mode.
- **Automatic text recognition**: while reading, the current page and its neighbours are recognized (files of up to 20 pages entirely). Pages that have text only get the text in their pictures recognized.

### Improved

- **Dark background**:
  - Pages that are dark already (dark slides, PDFs exported dark) stay as they are instead of being turned light.
  - The gaps between pages are dark grey, so dark pages stand apart from the background.
  - The menu says “Background: Light / Dark”, with an animated switch.
- **Markup**:
  - A selected mark can be rotated, catching at 0°, 90°, 180° and 270°.
  - Closed shapes switch between filled and outlined.
  - A straightened line locks when it is nearly horizontal or vertical.
- **Open and back animations**: a file opens by growing out of its home thumbnail, and shrinks back into it.
- **Rubber band**: dragging past the end bounces back, sideways too when zoomed in.
- A new icon, and many small fixes.

## 0.1.1

2026-12-27 (then called Glass PDF)

The first public version.

- **Default reader bar on the home screen**: shown while the app isn't the default PDF reader. Tap it for the system's “Open with” and pick the app → “Always”. If another app is the default, a tap takes you to its settings to clear it. It hides itself once it's done.
- Licensed under Apache-2.0.

What it could do then:

- **Reading**: continuous scrolling, zoom up to 8× redrawn sharp, a draggable scrollbar, dark background (hues kept), remembers where you stopped, an animated back gesture.
- **Text**: full-text search; hold to select a word (Chinese by words) with a liquid glass loupe, and copy; scans recognized offline in Chinese and English, then searchable and copyable too.
- **Markup**: marker, fineliner, highlighter, eraser, lasso. Hold to turn a stroke into a clean shape; insert text, signatures and shapes; undo and redo. Markup is written into the PDF file.
- **Pages and files**: rotate pages, export as images, file info, rename, save without restrictions, save with a password (AES-256).
- **Home**: recent files as thumbnails. Hold one for info, rename, duplicate, remove or delete.

## 0.1.0

2026-12-27

The first version (no published release notes).
