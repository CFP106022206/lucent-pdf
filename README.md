# 流璃PDF · Lucent PDF

为手机屏幕做的 Android PDF 阅读器：界面尽量不挡页面。

*Lucent PDF is a lightweight Android PDF reader built so the interface stays out of the page's way. Pages fill the screen, the controls float over them in iOS 26–style liquid glass, and one tap hides everything, system bars included. Reading, search, text selection, offline OCR, markup written into the PDF, page rotation, password protection. Uses the platform PdfRenderer, so the APK carries no native PDF library (about 4 MB; 17 MB with the bundled OCR model). UI in English, Simplified Chinese and Traditional Chinese.*

## 为什么做这个

手机屏幕就这么大。常见的 Android PDF 阅读器在页面上下各放一条工具栏，有的还挤着广告和会员入口，留给页面的地方不多，读一整页常常要来回拖。
我想要的是：页面铺满屏幕，按钮只在需要时出现，出现时也不挡住内容。我自己也用 iPhone 和 iPad，所以界面用了和 iOS 26 一样的液态玻璃。找了一圈，没找到一个只专注 PDF、又同时做到这几点、还足够轻量的阅读器，于是自己写了一个。

下面这些设计都是从这个目的来的：

- **页面优先**：页面左右只留 4dp 边距。顶部和底部的按钮悬浮在页面上，页面从它们下面滚过。单击页面，按钮连同系统状态栏、导航栏一起隐藏，整块屏幕都是页面
- **挡住了也看得见**：按钮和菜单是液态玻璃，透过它们能看到实时折射的页面内容。滚动条只在滚动时出现
- **轻量**：渲染用系统自带的 PDF 引擎，APK 里不带原生 PDF 库；界面只用 Compose 基础库，不引入 Material。安装包约 4 MB（内置识别模型的 full 版约 17 MB）
- **只做 PDF**：不做文件管理、云盘或 Office 套件，功能都围绕「读」和「在页面上写」
- 没有广告、账号和统计

英文名 Lucent PDF：lucent 是「透亮、发光」，translucent（半透明）里也有这个词，取玻璃清澈明亮的感觉，读音也和「流璃」一样以 L 开头。

## 下载

在 [Releases](../../releases) 下载 APK：

| 版本 | 适合 | 文字识别模型 |
| --- | --- | --- |
| `LucentPDF-N.apk` | 有 Google Play 服务的手机 | 由 Play 服务下载一次，不占安装包 |
| `LucentPDF-N-full.apk` | 没有 Google 服务的手机 | 打包在 APK 里（只含 arm64-v8a），体积更大 |

两个版本的包名都是 `app.lucentpdf`，签名相同，可以互相覆盖安装。
v0.1.0 和 v0.1.1 用的是旧包名 `app.glasspdf`，之后的版本不能覆盖安装它，需要先卸载旧版。

**系统要求：Android 15 及以上**（`minSdk 35`）。开发和日常测试都在 Android 17（小米 17 / HyperOS）上进行；Android 15、16 能安装，但没有实机测过。

## 功能

### 阅读

- 单击页面：隐藏或显示所有按钮，以及系统状态栏和导航栏（全屏阅读）
- 连续竖向滚动，双指缩放（最高 8×），双击放大或还原，惯性滑动。滑到头或放大后拖过边缘，有 iOS 式的橡皮筋回弹
- 放大后停手约 0.1 秒，按屏幕分辨率重绘可见区域，文字始终清晰
- 可拖动的滚动条：滚动时出现在右侧，按住约 0.25 秒会震动一下表示抓住，拖动可快速翻到任意位置，旁边显示页码
- 顶部标题胶囊显示「文件名 | 页码」，点按出菜单
- 深色背景：反转页面亮度但保留色相（同 iOS），背景变纯黑。页面是否反转单独开关。界面玻璃在页面反转时用深色；系统深色模式下默认也用深色，可在设置里关掉
- 记住每个文件上次读到的位置
- 返回手势回到首页，页面跟着手势向右滑出（预测性返回）

### 搜索、选取文字、文字识别

- **全文搜索**：边打字边搜，结果高亮，可跳上一个或下一个
- **选取文字**：长按选中一个词，中文按词典分词。拖动两端手柄调整范围，拖动时有液态玻璃放大镜。弹出菜单可拷贝、全选或搜索选中的文字
- **文字识别（OCR）**：离线识别中文和英文，自动在后台进行
  - 扫描页（没有文字层）和带图片的文字页（截图、插图里的字）会自动识别：阅读停在某页约 1 秒后，识别这一页和前后页；20 页以内的文档打开后全部识别
  - 带图片的文字页只补上图片里的文字，页面本来就有的文字不重复
  - 搜索时如果还有页面没识别，搜索栏上方会提示，点一下识别剩下的全部页面（… 菜单「识别文字」同样可以）
  - 结果按文档保存，之后可以搜索、选取、拷贝，不用重新识别

### 标注

点左下角的标注按钮进入。

- **工具**：钢笔、细笔、荧光笔、橡皮擦、框选
  - 粗细：点笔具打开粗细面板，可无级调节，另有 5 档快捷粗细
  - 颜色：点色环打开调色盘，有三个标签页：预设（30 色）、光谱、RGB 滑块。光谱和滑块页可输入 Hex 色值
  - 每个工具分别记住自己的颜色和粗细
- **画规则图形**：画完一笔后按住不放，会自动变成规则图形（直线、圆或椭圆、三角形、矩形或正方形），之后还能调整端点
- **橡皮擦**：可擦整笔或局部，按住时显示擦除范围
- **框选**：圈中标注后可以移动、拖角缩放（可锁定比例）、改颜色、拷贝、删除。圆角矩形可用滑块调圆角大小
- **+ 菜单**：
  - 添加文本：用系统字体转成轮廓，支持中文
  - 添加签名：签名卡片管理，全屏签名板
  - 添加形状：矩形、圆角矩形、椭圆、直线、箭头

  插入后自动选中，可直接调整
- 撤销和重做。调色盘可往下拖，收成一个可拖动、带惯性的小球
- **保存**：标注写进 PDF 文件本身，每一笔是一个装着矢量路径的图章批注（Stamp Annotation），别的阅读器也能看到。在流璃PDF里重新打开后可以继续编辑
  - 原文件不可写时，会请求修改权限，或让你选择另存位置

### 页面与文件

- **旋转页面**：… 菜单里本页向左或向右旋转，写回 PDF（增量更新），可撤销或重做
- **导出为图片**：本页或全部页面导出为 JPEG，保存到「图片/流璃PDF」
- **文件信息**：名称、大小、页数、页面尺寸（识别 A4 等纸张）、修改时间、PDF 版本、标题、作者、生成器、创建时间、加密状态、位置。长按一栏可复制它的内容
- **重命名**：在标题菜单里（文件所在位置支持时）
- **加密 PDF**：打开时输入密码
- **解除限制另存**：另存一份去掉密码和权限限制的副本
- **添加密码另存**：用 AES-256（PDF 2.0 / R6）加密另存一份副本。用的是自带的轻量 PDF 重写器，支持对象流和增量更新
- 分享、打开其他文件。也可以从文件管理器或其他应用用「打开方式 / 分享」直接打开 PDF

### 首页

- 最近打开的文件以缩略图网格显示，文件名下显示大小。同名且同大小的文件只显示一份
- 长按文件：显示简介、重命名、复制、从列表移除、删除文件
- 默认打开状态条：还不是默认 PDF 阅读器时显示。没有默认时，点按弹出系统「打开方式」，选流璃PDF →「总是」；默认是别的 App 时，点按跳到它的应用信息页清除默认。已是默认就自动隐藏
- 背景跟随系统深浅色
- **设置**（标题右边的齿轮）：
  - 液态玻璃：「通透」或「易读」，附预览。「通透」更透明，「易读」更不透明，在图片多、颜色杂的页面上更清楚
  - 跟随系统深色模式（默认开）：开着时，系统切到深色模式，阅读页的玻璃也变深色；关掉后，只在页面开了「深色背景」时才用深色玻璃
  - 默认 PDF 阅读器：显示现在由谁打开 PDF，点按可以去设置
  - 语言：跟随系统、简体中文、繁體中文、English
  - 版本与许可

## 语言

界面有简体中文、繁體中文（台湾用语）和 English（美国）。默认跟随系统语言，也可以在「设置 → 语言」或系统设置的「应用语言」里单独选。日期和页面尺寸也按语言显示，比如美国英语用英寸。

翻译在 `app/src/main/res/` 下：

| 目录 | 语言 |
| --- | --- |
| `values/` | English（默认，系统语言不在列表里时用它） |
| `values-zh/` | 简体中文 |
| `values-b+zh+Hant/` | 繁體中文（台湾、香港、澳门） |

每个目录里有两份文件：`reader_strings.xml` 是阅读器的文字，`strings.xml` 是首页和设置的。想加一种语言：复制 `values/` 下的这两份文件到新目录（如 `values-ja/`）翻译，再在 `res/xml/locales_config.xml` 里加上语言代码。

## 隐私与权限

- 没有账号，没有统计，没有广告。应用自己的代码不联网
- 文件只通过系统的文件选择器或「打开方式」访问，不申请存储权限
- 合并后的 APK 清单里有 `INTERNET` 权限，这是 Google ML Kit 文字识别库自带的
  - play 版：识别模型由 Google Play 服务下载
  - 两个版本的识别都在本机完成，页面图片不会上传

## 技术实现

- **渲染**：`android.graphics.pdf.PdfRenderer`，即系统内置的 pdfium。它自带文字搜索（`Page.searchText`）和页面对象编辑（`android.graphics.pdf.component`）。标注（图章批注 + 路径对象）、去限制都直接用它写回 PDF；旋转由 [`PdfRotate.java`](app/src/main/java/app/lucentpdf/PdfRotate.java) 以增量更新写入
- **界面**：Jetpack Compose，只用 foundation 和 ui，没有引入 Material 库。图标都是自己画的细线矢量图
- **液态玻璃**：[Kyant0/AndroidLiquidGlass（backdrop）](https://github.com/Kyant0/AndroidLiquidGlass)
  - 用 RuntimeShader 实时做透镜折射、模糊、色散和鲜艳度，每帧跟着页面内容更新
  - 分段控件滑块和文字放大镜是不加模糊的透明玻璃，只折射边缘
  - 菜单从按钮变形展开；放大镜和标注小球拖动时有拖尾拉伸和撞边回弹（[`Jelly.kt`](app/src/main/java/app/lucentpdf/Jelly.kt)）
- **文字识别**：Google ML Kit Text Recognition（中文模型，同时识别拉丁字母）。识别引擎抽象为 `OcrEngine` 接口（[`Ocr.kt`](app/src/main/java/app/lucentpdf/Ocr.kt)），以后可以换成更强的模型
- **内存**：每页按屏幕宽度渲染一张底图（LRU 缓存，上限约 160 MB，只保留可见页附近的）。放大时只额外渲染屏幕可见的那一块
- **加密**：[`PdfEncryptor.java`](app/src/main/java/app/lucentpdf/PdfEncryptor.java) 是一个不依赖第三方库的 PDF 解析和重写器，用来写 AES-256 加密
- **应用图标**：由 [`tools/make_icon.py`](tools/make_icon.py) 渲染生成（Python + NumPy + Pillow。字体用 macOS 自带的 SF Rounded，其他系统会改用别的粗体字体，结果会和仓库里的图标略有不同）

## 编译

需要 JDK 17 及以上，以及 Android SDK Platform 37（37.2）。

```sh
./gradlew assemblePlayDebug        # 调试版（play）
./gradlew assembleFullRelease      # 内置 OCR 模型的发布版
```

没有 `app/keystore.properties` 时，release 版用 debug 签名。

### GitHub Actions

见 [`.github/workflows/build.yml`](.github/workflows/build.yml)：

- 推送 `main` 或提交 Pull Request：编译 play 版 APK，在对应运行的 Artifacts 里下载（保留 30 天）
- 推送 `v*` 标签（如 `v0.1.0`）或手动触发：同时编译 play 和 full 版，标签时会发布 GitHub Release

签名用仓库 Secrets：`SIGNING_KEY`（PKCS12 文件的 base64）、`KEY_STORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。密钥文件不在仓库里。
没有这些 Secrets 时（比如 Fork 或来自 Fork 的 Pull Request），会改用 debug 签名继续编译。这样的 APK 能装能用，但不能覆盖安装 Releases 里的正式版。

## 已知限制

- 只支持 Android 15 及以上，因为依赖新版 PdfRenderer 的搜索和编辑接口
- 渲染效果和 PDF 兼容性取决于系统 pdfium 的版本
- 标注以图章批注保存。在其他阅读器里能看到，也能整体移动或删除，但不能当手写笔迹（Ink）修改

## 致谢

- [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)：backdrop 与 shapes，Apache-2.0
- [Jetpack Compose](https://developer.android.com/compose)：Apache-2.0
- [Google ML Kit Text Recognition](https://developers.google.com/ml-kit/vision/text-recognition/v2)：受 [ML Kit 服务条款](https://developers.google.com/ml-kit/terms) 约束

## 许可

Copyright 2026 陳重名

本项目以 [Apache License 2.0](LICENSE) 授权：可以自由使用、修改、再发布（包括商用），需保留版权和许可声明，并标明修改过的文件。
