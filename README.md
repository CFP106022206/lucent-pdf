# Glass PDF

轻量的 Android PDF 阅读器，界面仿 iOS 26 的「液态玻璃」：按钮悬浮在页面上方，透过按钮能看到实时折射、模糊的页面内容，尽量不挡视线。

## 功能

- 连续竖向滚动、双指缩放（最高 8×）、双击放大 / 还原、惯性滑动
- 放大后停下约 0.1 秒，会按屏幕分辨率重绘可见区域，文字始终清晰
- **i 文件信息**：名称、大小、页数、页面尺寸（识别 A4 等纸张）、修改时间、PDF 版本、标题/作者/生成器/创建时间（尽量从文件里读）、位置
- **搜索**：全文搜索，结果高亮，上一个 / 下一个，边打字边搜
- **深色背景**：反转页面亮度但保留颜色色相（和 iOS 一样），背景变纯黑
- **可拖动滚动条**：滚动时右侧出现滚动条，按住约 0.25 秒会震动一下表示抓住，然后拖动即可快速翻到任意位置，旁边显示页码
- 前往页面、分享、打开其他文件、加密 PDF 输入密码
- 单击页面隐藏 / 显示所有按钮和系统状态栏（全屏阅读）
- 记住每个文件上次读到的位置；应用内打开过的文件会出现在「最近打开」

## 技术取舍

- **渲染**：用系统自带的 `android.graphics.pdf.PdfRenderer`（系统内置 pdfium），APK 里不带任何原生库，安装包很小。
  Android 15 起它自带文字搜索（`Page.searchText`），所以 `minSdk = 35`。
- **界面**：Jetpack Compose，只用 foundation + ui，不引入 Material 库；图标是自己画的细线矢量图。
- **液态玻璃**：[Kyant0/AndroidLiquidGlass（backdrop）](https://github.com/Kyant0/AndroidLiquidGlass)，
  用 RuntimeShader 实时做透镜折射 + 模糊 + 鲜艳度，每帧跟着页面内容更新（Apache-2.0）。
- **内存**：每页按屏幕宽度渲染一张底图（LRU，约 160 MB 上限，只保留可见页附近的），放大时只额外渲染屏幕可见的那一块。

## 编译

推送到 `main` 后 GitHub Actions 会自动编译签名好的 release APK，在 Actions 页面对应运行的 Artifacts 里下载。
推送 `v*` 标签（如 `v0.1.0`）还会发一个 GitHub Release。

签名用仓库 Secrets：`SIGNING_KEY`（PKCS12 的 base64）、`KEY_STORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。
密钥文件不在仓库里。

本地编译：`./gradlew assembleRelease`（没有 `app/keystore.properties` 时用 debug 签名）。
