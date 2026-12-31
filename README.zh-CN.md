<div align="center">

<img src="docs/images/icon.png" width="128" alt="流璃PDF 图标">

# 流璃PDF · Lumili PDF

**为移动设备做的 Android PDF 阅读器**<br>
液态玻璃交互界面和铺满屏幕的内容呈现，追求阅读时的极致沉浸感

[English](README.md) · **简体中文** · [繁體中文](README.zh-TW.md)

[![版本](https://img.shields.io/github/v/release/CFP106022206/lumili-pdf?color=8f7cff&label=%E7%89%88%E6%9C%AC&style=flat-square)](../../releases/latest)
[![许可](https://img.shields.io/badge/%E8%AE%B8%E5%8F%AF-Apache--2.0-8f7cff?style=flat-square)](LICENSE)
[![系统](https://img.shields.io/badge/Android-15%2B-8f7cff?style=flat-square&logo=android&logoColor=white)](#下载)
[![大小](https://img.shields.io/badge/%E5%AE%89%E8%A3%85%E5%8C%85-4%20MB-8f7cff?style=flat-square)](#下载)

</div>

<img src="docs/images/zh-CN/banner.png" width="100%" alt="流璃PDF：浅色与深色背景、页面管理">

<div align="center">

<a href="../../releases/latest"><img src="docs/images/zh-CN/get-it-on-github.png" height="64" alt="在 GitHub 下载"></a>

</div>

流璃PDF 是一款轻量的 Android PDF 阅读器，设计上让界面尽量不遮挡内容页面：页面铺满屏幕，按钮以液态玻璃风格悬浮在页面上，专注阅读时可以隐藏。功能包含阅读、搜索、离线文字识别、写进 PDF 的标注系统、页面管理（排序、旋转、复制、删除、加页）、密码保护。安装包约 4 MB，没有广告，不需要账号。界面语言包含简体中文、繁體中文、English。

## 功能一览

<table>
  <tr>
    <td align="center" width="33%"><b>按钮悬浮在页面上</b><br><sub>页面不遮挡</sub><br><br><img src="docs/images/zh-CN/S1.jpg" width="100%"></td>
    <td align="center" width="33%"><b>全屏阅读</b><br><sub>减去干扰，纯粹阅读</sub><br><br><img src="docs/images/zh-CN/S2.jpg" width="100%"></td>
    <td align="center" width="33%"><b>深色背景</b><br><sub>黑暗环境不刺眼</sub><br><br><img src="docs/images/zh-CN/S3.jpg" width="100%"></td>
  </tr>
  <tr>
    <td align="center"><b>标注</b><br><sub>别人也能看到</sub><br><br><img src="docs/images/zh-CN/S4.jpg" width="100%"></td>
    <td align="center"><b>管理页面</b><br><sub>拖动排序、旋转、复制、删除</sub><br><br><img src="docs/images/zh-CN/S5.jpg" width="100%"></td>
    <td align="center"><b>文字识别</b><br><sub>扫描件也能搜索、拷贝</sub><br><br><img src="docs/images/zh-CN/S6.jpg" width="100%"></td>
  </tr>
</table>

## 动起来看看

<table>
  <tr>
    <td align="center" width="33%"><b>在玻璃下滚动</b><br><sub>页面从按钮下面滑过</sub><br><br><img src="docs/images/zh-CN/scroll.avif" width="100%"></td>
    <td align="center" width="33%"><b>标注</b><br><sub>笔、荧光笔、图形</sub><br><br><img src="docs/images/zh-CN/markup.avif" width="100%"></td>
    <td align="center" width="33%"><b>跨页移动</b><br><sub>选中的标注拖到下一页</sub><br><br><img src="docs/images/zh-CN/across.avif" width="100%"></td>
  </tr>
</table>

<sub>手机实录，重新排过时间让速度均匀</sub>

## 为什么做这个

移动设备显示面积有限。常见的 PDF 阅读器设计常常会在页面上放一条固定的工具栏，这种页面遮挡会破坏阅读时的沉浸感，同时也侵占显示PDF内容的空间。
比较理想的PDF阅读器设计应该追求内容文字的屏幕占比，因此按钮只在需要时出现，且出现时也不挡住内容。iOS 中的液态玻璃设计能够满足这个需求，液态玻璃风格也在不断修改中逐渐被大众接受。Android生态中还暂时没有一个只专注 PDF、足够轻量的满足此要求的阅读器，于是这里就动手写了一个。

下面这些设计都是从这个目的来的：

- **页面优先**：页面几乎贴满屏幕两边。顶部和底部的按钮悬浮在页面上，页面从它们下面滚过。单击页面，按钮连同系统状态栏、导航栏一起隐藏，整块屏幕都是页面
- **UI不遮挡内容**：按钮和菜单是液态玻璃，透过它们能看到页面内容以增加沉浸感。滚动条只在滚动时出现
- **轻量**：用系统自带的 PDF 引擎显示页面，安装包只有约 4 MB
- **只做 PDF**：不做文件管理、云盘或 Office 套件，功能都围绕「读」和「在页面上标注」
- 永远不会有广告、无需账号

<table>
  <tr>
    <td align="center" width="50%"><b>浅色页面上</b><br><sub>透过玻璃看得到下面的图和页面</sub><br><br><img src="docs/images/zh-CN/glass-light.jpg" width="100%"></td>
    <td align="center" width="50%"><b>深色页面上</b><br><sub>玻璃跟着页面变深</sub><br><br><img src="docs/images/zh-CN/glass-dark.jpg" width="100%"></td>
  </tr>
</table>

## 下载

在 [Releases](../../releases) 下载 APK：

| 文件 | 适合 | OCR文字识别 |
| --- | --- | --- |
| `LumiliPDF-N.apk` | 有 Google Play 服务的手机 | 安装后由 Google Play 服务自动下载识别模型（只下载一次），安装包约 4 MB |
| `LumiliPDF-N-full.apk` | 没有 Google 服务的手机 | 识别模型装在安装包里，约 17 MB |

两个版本可以互相覆盖安装，数据会保留。

**系统要求：Android 15 及以上。** （HyperOS 4，Android 17 上已测试）。 Android 15、16 能安装，尚未实机测试。

## 功能

### 阅读

- 单击页面：隐藏或显示所有按钮，以及系统状态栏和导航栏（全屏阅读）
- 连续上下滚动，双指缩放（最高 8 倍），双击放大或还原。
- 可拖动的滚动条：滚动时出现在右侧，按住片刻会震动一下表示抓住，拖动可快速翻到任意位置，旁边显示页码
- 深色背景：… 菜单里点「背景：浅色」切换成深色。页面亮度反转但保留色彩，背景变成深灰，晚上看不刺眼；每个文件分别记住自己的背景，首页缩略图也照着显示；本来就是深色的页面保持原样。只改变页面，不影响系统
- 记住每个文件上次读到的位置

### 搜索、文字识别

- **全文搜索**：边打字边搜，结果高亮，可跳上一个或下一个
- **文字识别**：在手机上离线识别中文和英文，自动在后台进行
  - 扫描件（拍照或扫描得到、本身没有文字的页面），以及截图、插图里的字，会自动识别：在某页停留约 1 秒后，识别这一页和前后页；20 页以内的文档打开后全部识别
  - 识别出的文字可以像普通文字一样搜索、选取、拷贝，结果会保存，下次打开不用重新识别
  - 搜索时如果还有页面没识别，搜索栏上方会提示，点一下识别剩下的全部页面（… 菜单「识别文字」同样可以）

### 标注

- **工具**：记号笔、细笔、荧光笔、橡皮擦、框选
  - 粗细：点笔打开粗细面板，可随意调节，另有 5 档快捷粗细
  - 颜色：点色环打开调色盘，有预设（30 色）、光谱、RGB 滑块三页，也可输入色值（如 `#FF3B30`）
  - 每支笔分别记住自己的颜色和粗细
- **画规则图形**：画完一笔后按住不放，会自动变成规整的直线、圆、椭圆、三角形、矩形或正方形，之后还能调整
- **橡皮擦**：可擦整笔或局部，按住时显示擦除范围
- **框选**：圈中标注后可以移动、拖角缩放（可锁定比例）、改颜色、拷贝、删除，也能拖到别的页面：经过两页交界时，超出的部分直接出现在下一页，拖到屏幕上下边缘会自动翻页。圆角矩形可调圆角大小
- **+ 菜单**：
  - 添加文本（支持中文），可选粗细，之后还能点笔改字
  - 添加签名：保存常用签名，全屏签名板，可调签名粗细
  - 添加形状：矩形、圆角矩形、椭圆、直线、箭头
  - 添加照片：可移动、缩放、旋转、裁切

  插入后自动选中，可直接调整
- 撤销和重做。调色盘可收成一个随手拖动的小球，不挡页面
- **触控笔**：在设置里打开「仅用触控笔绘图」后，标注时只有笔能画，手指照常滚动、缩放页面，手掌放在屏幕上也不会留下笔迹。第一次用笔时会自动打开。笔的橡皮擦端或按住侧键可以直接擦除，松开就回到原来的笔
- **保存**：标注直接写进 PDF 文件本身，用别的阅读器或电脑打开也能看到。在流璃PDF里重新打开后可以继续编辑
  - 文件不能直接修改时（比如来自聊天应用的附件），会请求修改权限，或让你另存一份带标注的副本（文件名后加「_标注」）

### 页面与文件

- **管理页面**：… 菜单里进入，所有页面以缩略图排开。点一页跳过去；长按拖动改顺序；长按不动弹出菜单：复制、向左或向右旋转、删除，点「选择」可以一次处理多页；右下 + 在最后加一页空白页。改错了可以撤销、恢复。标注、照片、目录书签和文内链接都跟着自己的页面走
- **导出 PDF**：另存一份 PDF。开着深色背景时可以选择保留深色，别人打开也是深色背景，文字照样能搜索、复制
- **导出为图片**：本页或全部页面导出为 JPEG，保存到相册的「流璃PDF」文件夹
- **文件信息**（点顶部标题，在菜单里）：名称、大小、页数、页面尺寸、修改时间、PDF 版本、标题、作者、生成器、创建时间、加密状态、位置。长按可复制
- **重命名**：在标题菜单里（文件所在位置允许时）
- **有密码的 PDF**：打开时输入密码
- **解除限制另存**：另存一份去掉密码和权限限制（禁止复制、打印等）的副本
- **添加密码另存**：用 AES-256 加密另存一份副本
- 分享、打开其他文件。也可以在文件管理器、聊天应用里用「打开方式」或「分享」直接打开 PDF

### 首页

- **新建 PDF**：建一份只有一页 A4 空白页的 PDF，选好保存位置后直接打开，可以拿来记笔记、手写、画图，写满了在「管理页面」里点 + 加一页接着写
- 最近打开的文件以缩略图显示，文件名下显示大小。同一个文件从不同地方打开，只显示一份
- 长按文件：简介、重命名、复制、从列表移除、删除文件
- 设为默认 PDF 阅读器：还不是默认时，首页顶部会有提示条。点一下，在系统弹出的「打开方式」里选流璃PDF →「总是」即可；如果默认是别的应用，点一下会跳到它的设置页，清除它的默认。设好后提示条自动消失
- 背景可设置壁纸


## 语言

界面有简体中文、繁體中文（台湾）和 English（美国）。默认跟随手机的系统语言，也可以在「设置 → 语言」或系统设置的「应用语言」里单独选。日期格式和页面尺寸的单位也跟着语言变，比如美国英语用英寸。

想帮忙翻译成其他语言？见 [开发说明](DEVELOPMENT.md#翻译)。

## 隐私

- 没有账号，没有广告。流璃PDF 自己不收集任何数据
- 只能打开你自己选的文件（通过系统的文件选择器或「打开方式」），不申请读取全部存储的权限
- 文件只在手机上打开和保存，不上传
- 壁纸用系统的照片选择器挑选，只复制你选的那一张到应用里，不申请读取相册的权限
- 文字识别在手机上完成，页面图片和识别出的文字都不会上传
- **完整版（`-full`）可以全程不联网使用全部功能**，识别模型已经装在安装包里。普通版要联网一次，由 Google Play 服务下载识别模型
- 安装时看到的「网络」权限来自 Google 的文字识别组件（ML Kit）。按 Google 的规定，ML Kit 会向 Google 上传使用统计（如识别耗时、出错代码），不含页面内容，详见 [ML Kit 数据披露](https://developers.google.com/ml-kit/android-data-disclosure)。可以在系统设置里关闭流璃PDF 的联网权限，不影响使用

## 开发

想自己编译或修改代码，见 [开发说明](DEVELOPMENT.md)。欢迎提交 Issue 和 Pull Request。

## 致谢

- [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)：液态玻璃效果，Apache-2.0
- [Jetpack Compose](https://developer.android.com/compose)：Apache-2.0
- [Google ML Kit Text Recognition](https://developers.google.com/ml-kit/vision/text-recognition/v2)：文字识别，受 [ML Kit 服务条款](https://developers.google.com/ml-kit/terms) 约束

## 许可

Copyright 2026 陳重名

本项目以 [Apache License 2.0](LICENSE) 授权：可以自由使用、修改、再发布（包括商用），需保留版权和许可声明，并标明修改过的文件。
