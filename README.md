<div align="center">

<img src="docs/images/icon.png" width="128" alt="Lumili PDF icon">

# Lumili PDF · 流璃PDF

**An Android PDF reader for mobile devices**<br>
A liquid-glass interface and edge-to-edge pages, for reading with nothing in the way

**English** · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md)

[![Version](https://img.shields.io/github/v/release/CFP106022206/lumili-pdf?color=8f7cff&label=version&style=flat-square)](../../releases/latest)
[![License](https://img.shields.io/badge/license-Apache--2.0-8f7cff?style=flat-square)](LICENSE)
[![Android](https://img.shields.io/badge/Android-15%2B-8f7cff?style=flat-square&logo=android&logoColor=white)](#download)
[![Size](https://img.shields.io/badge/APK-4%20MB-8f7cff?style=flat-square)](#download)

</div>

<img src="docs/images/en/banner.png" width="100%" alt="Lumili PDF: light and dark backgrounds, page manager">

<div align="center">

<a href="#download"><img src="docs/images/en/get-it-on-github.png" height="64" alt="Get it on GitHub"></a>

</div>

Lumili PDF is a lightweight Android PDF reader designed to keep its interface out of the way of the page: the page fills the screen, the buttons float over it as liquid glass, and they hide while you read. It reads, searches, recognizes text offline, marks up pages with ink that is saved into the PDF itself, manages pages (reorder, rotate, duplicate, delete, add) and protects files with passwords. The APK is about 4 MB, with no ads and no account. The app speaks English, Simplified Chinese and Traditional Chinese.

## At a glance

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/en/glance-dark.jpg">
  <img src="docs/images/en/glance-light.jpg" width="100%" alt="Buttons float over the page, full-screen reading, dark background, markup, manage pages, text recognition">
</picture>

## In motion

<table>
  <tr>
    <td align="center" width="33%"><b>Scrolling under the glass</b><br><sub>The page slides under the buttons</sub><br><br><img src="docs/images/en/scroll.avif" width="100%"></td>
    <td align="center" width="33%"><b>Markup</b><br><sub>Pen, highlighter, shapes</sub><br><br><img src="docs/images/en/markup.avif" width="100%"></td>
    <td align="center" width="33%"><b>Across pages</b><br><sub>A selection carried onto the next page</sub><br><br><img src="docs/images/en/across.avif" width="100%"></td>
  </tr>
</table>

<sub>Recorded on a phone, retimed to an even speed</sub>

## Why

A mobile screen has little room. Most PDF readers put a fixed toolbar over the page, which breaks the feeling of being inside the document and takes space away from its content.
A better reader gives the screen to the text: buttons appear only when they are needed, and even then they don't hide what is under them. iOS's liquid glass design does exactly that, and the style has grown on people with every revision. Android had no reader that does only PDF, stays this light and works this way, so I wrote one.

Everything below follows from that:

- **The page first**: the page reaches almost to the edges of the screen. The buttons at the top and bottom float over it, and the page scrolls underneath them. Tap the page and the buttons go away together with the status bar and the navigation bar: the whole screen is the page
- **The UI never covers the content**: buttons and menus are liquid glass, so the page shows through them. The scrollbar only appears while you scroll
- **Light**: pages are drawn by the PDF engine built into Android, so the APK is only about 4 MB
- **Only PDF**: no file manager, no cloud drive, no office suite. Everything is about reading and marking up pages
- No ads, ever, and no account

<table>
  <tr>
    <td align="center" width="50%"><b>On a light page</b><br><sub>The picture and the page show through the glass</sub><br><br><img src="docs/images/en/glass-light.jpg" width="100%"></td>
    <td align="center" width="50%"><b>On a dark page</b><br><sub>The glass darkens with the page</sub><br><br><img src="docs/images/en/glass-dark.jpg" width="100%"></td>
  </tr>
</table>

## Download

Tap a file name to download the latest version:

| File | For | Text recognition (OCR) |
| --- | --- | --- |
| [**LumiliPDF.apk**](https://github.com/CFP106022206/lumili-pdf/releases/latest/download/LumiliPDF.apk) | Phones with Google Play services | Google Play services downloads the recognition model once after installing; the APK is about 4 MB |
| [**LumiliPDF-full.apk**](https://github.com/CFP106022206/lumili-pdf/releases/latest/download/LumiliPDF-full.apk) | Phones without Google services | The recognition model is inside the APK, about 17 MB |

Either one can be installed over the other, and your data stays.

What's new in each version: [Changelog](CHANGELOG.md)

**Requires Android 15 or later.** Tested on HyperOS 4 (Android 17). It installs on Android 15 and 16, but hasn't been tested on a real device there yet.

## Features

### Reading

- Tap the page: hide or show all buttons, together with the status bar and the navigation bar (full screen)
- Continuous vertical scrolling, pinch to zoom (up to 8×), double-tap to zoom in or back
- A draggable scrollbar: it appears on the right while scrolling. Hold it for a moment and it buzzes to say it is grabbed; drag to jump anywhere, with the page number beside it. Let go while moving and it glides on
- Dark background: in the … menu, tap “Background: Light” to switch to dark. Page brightness is inverted but colours are kept, the background turns dark grey, easy on the eyes at night. Each file remembers its own background, and its thumbnail on the home screen shows it. Pages that are already dark stay as they are. Only the page changes, not the system
- Remembers where you stopped in each file

### Search and text recognition

- **Full-text search**: results update as you type, highlighted, with previous and next
- **Text recognition**: Chinese and English, offline on the phone, automatically in the background
  - Scans (pages photographed or scanned, without text of their own) and the text in screenshots and pictures are recognized by themselves: after about a second on a page, that page and its neighbours are recognized; documents of up to 20 pages are recognized in full when opened
  - Recognized text can be searched, selected and copied like any other text. It is kept, so it isn't recognized again next time
  - When searching while some pages aren't recognized yet, a note above the search bar offers to recognize the rest (also in the … menu: “Recognize Text”)

### Markup

- **Tools**: Marker, Fineliner, Highlighter, Eraser, Lasso
  - Width: tap the pen to open the width panel, any width, plus 5 quick presets
  - Colour: tap the colour ring for the palette: presets (30 colours), spectrum and RGB sliders, or type a value (such as `#FF3B30`)
  - Each pen remembers its own colour and width
- **Clean shapes**: after drawing, keep holding and the stroke turns into a clean line, circle, ellipse, triangle, rectangle or square, still adjustable afterwards
- **Writing across pages**: a line written past the bottom of a page carries on into the next one
- **Eraser**: whole strokes or just parts, showing what it covers while held
- **Lasso**: circle markup to move it, scale it from a corner (proportions locked by default; markup once unlocked stays unlocked; lines keep their width), recolour, copy or delete it, or drag it to another page: crossing the edge between two pages, the part past it shows on the next one, and the pages scroll when you drag near the top or bottom of the screen. Rounded rectangles have an adjustable corner radius
- **+ menu**:
  - Add Text, in a chosen weight; tap the pen later to change the words
  - Add Signature: keep the signatures you use, full-screen signature pad, adjustable line weight
  - Add Shape: rectangle, rounded rectangle, ellipse, line, arrow
  - Add Photo: move, scale, rotate and crop it

  What you insert is selected straight away, ready to adjust
- Undo and redo. The palette can fold into a small ball that you drag out of the way
- **Stylus**: turn on “Only Draw with Stylus” in Settings and only the stylus draws in markup: fingers scroll and zoom the pages as usual, and a palm resting on the screen leaves no marks. It turns on by itself the first time you use a stylus. The stylus’s eraser end, or its side button held down, erases; let go and you are back to your pen
- **Saving**: markup is written into the PDF file itself, so other readers and computers show it too. Reopened in Lumili PDF, it stays editable
  - While you work, changes are saved into the app's own copy; the file gets them once, when you leave it. If the app is closed first, they go in the next time you open the file
  - The file as it was before the app first changed it is kept for 7 days: **Restore Original** in the title menu goes back to it
  - When a file can't be changed directly (such as an attachment from a chat app), the app asks for permission to change it, or lets you save a copy with the markup (the file name gets “_markup”)

### Pages and files

- **Manage Pages**: from the … menu, all pages as thumbnails. Tap one to go there; hold and drag to reorder; hold still for a menu: duplicate, rotate left or right, delete, and “Select” to handle several pages at once; + at the bottom right adds a blank page at the end. Mistakes can be undone and redone. Markup, photos, bookmarks and links inside the document stay with their pages
- **Export PDF**: save a copy of the PDF. With the dark background on, you can keep it dark, so others see it dark too, and the text can still be searched and copied. The copy leaves out the edit history (see Clear Edit History)
  - **Flatten Markup** (off by default): the markup is painted into the pages, so any reader and any printer shows it; in the copy it can no longer be edited or moved.
- **Export as Image**: this page or all pages as JPEG, saved to the “Lumili PDF” album
- **File Info** (tap the title at the top, in its menu): name, size, pages, page size, modified, PDF version, title, author, producer, created, encryption, location. Hold a value to copy it
- **Rename**: in the title's menu (where the file's location allows it)
- **Password-protected PDFs**: enter the password when opening. Encrypted files are read-only: markup and Manage Pages ask you to decrypt first
- **Decrypt**: takes the password and the permission limits (no copying, no printing and so on) off the file itself. The file as it was is kept first, and Restore Original brings it back within 7 days
- **Encrypt**: the file itself then needs a password to open (AES-256), the file as it was kept first the same way
- **Clear Edit History**: markup is saved by adding to the end of the file, so what it was before you changed or deleted it stays inside the file (no reader shows it, but the right tool can dig it out), and the file slowly grows. This writes the file once more with only what is in it now. The file as it was is kept first, and Restore Original brings it back within 7 days. Not for encrypted files, or digitally signed ones (the signature would break)
- Share (the file goes without its edit history), open another file. PDFs can also be opened straight from a file manager or a chat app with “Open with” or “Share”

### Home

- **New PDF**: makes a PDF with one blank A4 page and opens it once you pick where to save it: for notes, handwriting, drawing. When it's full, tap + in Manage Pages for another page
- Recently opened files as thumbnails, with their size under the name. The same file opened from different places shows only once
- Hold a file: info, rename, duplicate, remove from the list, delete the file
- Default PDF reader: while Lumili PDF isn't the default, a bar at the top of the home screen says so. Tap it and pick Lumili PDF → “Always” in the system's “Open with”; if another app is the default, a tap takes you to its settings to clear it. The bar goes away once it's done
- A wallpaper of your own behind it
- **Theme colour** (Settings): the colour of check marks, chosen buttons and the text cursor. “Auto Boost Visibility” lightens a colour too dark for dark mode, or darkens one too light for light mode

## Languages

The app comes in English (US), Simplified Chinese and Traditional Chinese (Taiwan). It follows the phone's language, or pick one in “Settings → Language” or in the system's per-app language settings. Date formats and page size units follow the language too; US English, for example, uses inches.

Want to help translate it into another language? See the [development notes](DEVELOPMENT.md#翻译) (in Chinese).

## Privacy

- No account, no ads. Lumili PDF itself collects no data
- It only opens the files you choose (through the system's file picker or “Open with”) and doesn't ask to read all storage
- Files are opened and saved on the phone only, never uploaded
- The wallpaper is picked with the system's photo picker: only the one picture you choose is copied into the app, with no permission to read your photos
- Text recognition happens on the phone; neither page pictures nor recognized text are uploaded
- **The full version (`-full`) can do everything but the update check without ever going online**: the recognition model is inside the APK. The regular version goes online once, for Google Play services to download the model
- **Update check**: at most once a day the app asks GitHub for the latest version number, sending no files and nothing about you. A new version is only announced; you tap to download and to install it. The downloaded package is checked first: it must be Lumili PDF itself, signed with the same key, and newer than the installed version, before it goes to the system's installer. You can turn off “Check for Updates Automatically” in Settings
- The “network” permission is used to check for and download updates; the regular version's text recognition component (ML Kit) uses it too. Under Google's terms, ML Kit sends usage statistics to Google (such as recognition time and error codes), not page content; see the [ML Kit data disclosure](https://developers.google.com/ml-kit/android-data-disclosure). You can turn off Lumili PDF's network access in the system settings; everything but the update check works the same

## Development

To build or change the code yourself, see the [development notes](DEVELOPMENT.md) (in Chinese). Issues and pull requests are welcome.

## Thanks

- [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass): the liquid glass effect, Apache-2.0
- [Jetpack Compose](https://developer.android.com/compose): Apache-2.0
- [Google ML Kit Text Recognition](https://developers.google.com/ml-kit/vision/text-recognition/v2): text recognition, under the [ML Kit Terms of Service](https://developers.google.com/ml-kit/terms)

## License

Copyright 2026 陳重名

Licensed under the [Apache License 2.0](LICENSE): free to use, change and redistribute (commercially too), keeping the copyright and license notices and marking the files you changed.
