# 开发说明

给想编译、修改流璃PDF（Lumili PDF）代码的人。使用说明见 [README](README.md)。

## 编译

需要 JDK 17 及以上，以及 Android SDK Platform 37（37.2）。

```sh
./gradlew assemblePlayDebug        # 调试版（play）
./gradlew assembleFullRelease      # 内置文字识别模型的发布版
```

- 包名 `app.lumilipdf`，`minSdk 35`（Android 15），`targetSdk 37`
- 两个 flavor：
  - `play`：文字识别模型由 Google Play 服务下载（`play-services-mlkit-text-recognition-chinese`）
  - `full`：模型打包进 APK（`com.google.mlkit:text-recognition-chinese`），只含 `arm64-v8a`
- release 版开启 R8 混淆和资源压缩
- 没有 `app/keystore.properties` 时，release 版用 debug 签名
- 设了环境变量 `LOCAL_BUILD=N` 时 versionName 加 `-lN`（本机编译的测试版，和 CI 的区分开；检查更新比较版本时忽略 `-` 后面的部分）

### GitHub Actions

见 [`.github/workflows/build.yml`](.github/workflows/build.yml)：

- 推送 `main` 或提交 Pull Request：编译 play 版 APK，在对应运行的 Artifacts 里下载（保留 30 天）
- 推送 `v*` 标签（如 `v1.0.0`）或手动触发：同时编译 play 和 full 版，标签时会发布 GitHub Release
- `versionCode` 用运行编号（`GITHUB_RUN_NUMBER`）

签名用仓库 Secrets：`SIGNING_KEY`（PKCS12 文件的 base64）、`KEY_STORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。密钥文件不在仓库里。
没有这些 Secrets 时（比如 Fork 或来自 Fork 的 Pull Request），会改用 debug 签名继续编译。这样的 APK 能装能用，但不能覆盖安装 Releases 里的正式版。推送标签时缺少 Secrets 会直接报错，不会发布 debug 签名的版本。

## 技术实现

- **渲染**：`android.graphics.pdf.PdfRenderer`，即系统内置的 pdfium，APK 里没有原生 PDF 库。它自带文字搜索（`Page.searchText`）和页面对象编辑（`android.graphics.pdf.component`），所以需要 Android 15
  - PdfRenderer 不是线程安全的，一次只能打开一页，所以所有调用都在一个专用线程上排队，每次打开、用完就关
  - 每页按屏幕宽度渲染一张底图（LRU 缓存，上限约 160 MB，只保留可见页附近的）。放大后停手约 0.1 秒，只额外渲染屏幕可见的那一块
- **界面**：Jetpack Compose，只用 foundation 和 ui，没有引入 Material 库。图标都是自己画的细线矢量图（[`Icons.kt`](app/src/main/java/app/lumilipdf/Icons.kt)）
- **液态玻璃**：[Kyant0/AndroidLiquidGlass（backdrop）](https://github.com/Kyant0/AndroidLiquidGlass)
  - 用 RuntimeShader 实时做透镜折射、模糊、色散和鲜艳度，每帧跟着页面内容更新
  - 分段控件滑块和文字放大镜是不加模糊的透明玻璃，只折射边缘
  - 菜单从按钮变形展开；放大镜和标注小球拖动时有拖尾拉伸和撞边回弹（[`Jelly.kt`](app/src/main/java/app/lumilipdf/Jelly.kt)）
- **标注**：每一笔保存为一个图章批注（`StampAnnotation`），里面装着矢量路径对象，由 PdfRenderer 的页面编辑接口写回 PDF。重新打开时从这些批注读回笔迹，可以继续编辑
  - 规则图形识别（[`ShapeFit.kt`](app/src/main/java/app/lumilipdf/ShapeFit.kt)）是纯几何拟合，手指停住时算一次，没有模型
  - 保存分两步（[`WorkCopy.kt`](app/src/main/java/app/lumilipdf/WorkCopy.kt)）：
    - 结束标注、切到后台时只写 App 里的副本（`filesDir/work`）：每次写一份新的，写完、重新打开成功后才把记录（`<key>.json`）指过去，所以记录指着的副本总是完整的。渲染器从此读副本
    - 离开文件（返回、打开其他文件、重命名、分享）时 `writeBack` 把副本写进原文件一次。写之前用 `FileInfo.signature`（大小加最后 64 KB 的 SHA-1）和修改起点比对，别处改过就问覆盖还是另存。写到一半失败，副本还在，可以重试或另存
    - 没写回就被关掉：下次打开时从副本打开，离开时写回
    - 第一次写进原文件之前，先把原文件复制成 `<key>.orig.pdf`，保留 7 天，标题菜单的「恢复原版」用它覆盖回去
    - 另存到别的文件时，直接写到那个文件，副本的记录丢掉（原文件不动）
    - 只能读的链接：文件管理一类的应用把文件交过来时常只给读权限（小米文件管理给流璃的是 `FLAG_GRANT_READ`），写回被拒。这时先在保留的链接（`persistedUriPermissions`，用「打开 PDF」选过的）里找同一个文件：`FileInfo.devicePath` 把各种链接换成设备上的路径（系统文件选择器的 `primary:…`、`raw:…`、媒体库、文件提供者的 `external_files/…`），路径相同且 `signature` 相同才算，从此经它写回。找不到就问「选择文件 / 另存」：系统文件选择器直接打开到文件所在的文件夹，点一下同一个文件就拿到长期的读写权限（选的不是同一个文件不写）
  - 添加文本用系统字体转成轮廓路径，所以支持中文，也不需要往 PDF 里嵌字体
  - PDF 里只有文字的轮廓；文字内容、字体、粗细和摆放另存在应用设置里（`TextBook`，按文件地址），读回时按颜色和外框认回来，所以之后还能改字。换设备或别的应用改过的文件，文字只能当图形移动缩放
  - 规则图形：笔画首尾 35% 之间最近的一对点当闭合处（多绕、差一点都行），等距重采样后椭圆和三角/矩形各自拟合，按点到轮廓的平均距离取最接近的
  - 跨页的标注：笔画仍属于一页（用那页的坐标，可以超出页面），画在它到达的每一页上；写进 PDF 时在到达的每一页各写一份副本，每份的图章框（也就是外观的 /BBox）裁到那一页之内，所以别的阅读器里每页只显示自己那一段，看起来是连续的（不裁的话，预览 App 会把超出页面的部分画到页缝和下一页上，和那页的副本错开）。读回时中心不在本页的是副本，丢掉，所以在流璃PDF 里仍是一个元素
  - 本应用的图章里都带一个标记（`PdfDoc.markOf`）：从笔画第一个点出发的一条阶梯形填充路径，横竖交替六段，再原路返回，所以围不出任何面积，什么都不画。六段的长度（单位 0.01 pt，写进文件时正好是整数）依次是「liuli」五个字母的 ASCII 码和 20 × 版本号，读回时按长度比例认（不受页面旋转和缩放影响，允许 2.5 个单位的取整误差（实测最多差 1.2））。只有带标记的图章会被拆开来编辑；其他应用的图章不拆、不改写，照原样显示。标记被别的程序去掉的话，这个图章只是在流璃里不能再编辑，内容不受影响
  - 读图章时不能碰系统读不了的图章：系统的读取接口（Android 16 pdfClient 的 StampAnnotation）只认直线组成的路径和 RGB 图片，遇到文字、曲线、图章里嵌套的 Form、渐变、内嵌图片、灰度图片就交出空对象，随后在原生层直接中止进程。`PdfRotate.stampKinds` 先自己解析文件，逐个解开图章外观的内容流检查操作符（`platformReads`），有一个读不了、或内容流解不开，这页就不经系统接口读取。加密文件的内容流读不到，仍按有没有字体资源判断。存过标注之后（渲染器换读新的副本），只改了我们自己的图章时沿用原来的种类，那几页记成有图章，不再整份重查：大文件重查要一阵，这期间引擎会把我们的标注连同深色滤镜一起画（反色一下）；挪过别人的图章时才重查
  - 这种页上本应用的标注照样能编辑（`PdfDoc.takeAround`）：把打开的文档写出来，用 `PdfStampFix.splitPage` 自己改这一页的 /Annots，得到两份，一份这页只留本应用的图章、抽成只有这一页的小文件交给系统接口读，另一份去掉它们、之后由渲染器读（编辑时不会画两次）。写回仍走系统接口：在这种页上写入是安全的，崩的只有读取。其他应用的图章一个字节都不动；本应用的图章有一张读不出来就整页不拆
  - 其他应用的图章（以及标记上线前本应用画的旧图章）能整张移动、缩放、删除（[`PdfOthers.java`](app/src/main/java/app/lumilipdf/PdfOthers.java)、`PdfDoc.liftOthers`）：套索圈到它时才「拿起来」。把打开的文档写出来，把这一页单独抽成一份只有一页的小文件，里面只有它（页面内容清空、别的标注拿掉；`PdfOthers.pageFile`），用系统引擎画成透明底的图；打开的文档里给它打上隐藏标志，之后它就像一张照片，由阅读器画（不能转、裁、复制、改色，也不在别页留副本）；放大或缩放到比那张图大时，停下 0.35 秒后按显示大小重画一张更清楚的（`PdfDoc.sharperOther`，长边最多 3072、600 万像素）。存档或退出标注模式时，按它现在的位置改 /Rect（拖到别页就换到那页的 /Annots，改 /P，附带的备注窗口跟着走），删除就从 /Annots 拿掉，再去掉隐藏标志。外观、作者、备注一个字节都不动。隐藏、只读、锁定、不显示的图章不处理。拿起来和存档由 ReaderScreen 的 inkLock 隔开：拿起来了却还没成为标注的图章，存档时会被当成删掉
  - 系统的 PDF 引擎只会把荧光笔半透明地盖在字上。所以页面上有本应用的荧光笔笔迹时，这页的本应用笔迹改由阅读器自己画（正片叠底，落在文字后面）；其他应用的图章照原样由引擎画。阅读器画荧光笔用的不透明度和存进文件的一样（96/255），所以标注模式里和退出后看起来相同
  - 存档不让引擎整份重写（[`PdfAppend.java`](app/src/main/java/app/lumilipdf/PdfAppend.java)、`PdfDoc.inkUpdate`）：系统引擎的写出固定是整份重写，几百 MB 的文件每次都要把所有对象读进内存再写一遍。所以 `PdfDoc` 记下打开的文档和渲染器读的文件差在哪（`shadow`：每一页写过的标注列表，按引擎的顺序，每项是文件里原有的第几个，或者这次放进去的本应用图章）。只有放进、拿出标注两处会改打开的文档，别的改动都经过一个新文件再让渲染器读（`readingAnew`）。要写出文档时，这次放进去的图章由引擎写进一份和那一页同样尺寸、旋转的空白单页小文件（`PdfOthers.pageFile` 不带图章，`madePage`），图章格式和以前完全一样、读回不用改；再由 `PdfAppend.graft` 把它们连同外观、图片换上新的对象编号搬进文件，改写那一页的 /Annots，作为增量更新追加在文件末尾，文件原有的内容一个字节都不动。写出的文件就是「渲染器读的文件 + 这段追加」；深色下的图章层直接用拼接视图（`PdfBytes.joined`），不写文件。系统给的标注编号（`pageAnnotations`、`addPageAnnotation`）是框架层的 ID（PdfPageComponentsIdManager），不是 /Annots 里的位置：第一次列出时才按顺序分配、只给系统读得了的种类，拿掉的不回收，新放进去的另给一个。所以不拿它当位置：系统按页面顺序列出，`PdfDoc.listedAt` 按种类（文件里的 /Subtype，`PdfAppend.annotTypes`）逐个对到 shadow 上；新放进去的引擎总是加在末尾。拿掉时按 ID 叫系统拿，按位置改 shadow。写出前再核一次。记不下来时（文件读不出、种类数量对不上）退回整份重写
  - 渲染器读的已经是工作副本时（`PdfDoc.reading == copyFile`），按 ✓ 直接把这段追加在它后面（`appendTo`），不再复制整份；`WorkCopy` 的记录多记一个长度，追加完整、同步到磁盘后才更新，App 中途被杀时下次打开按记录截回去。离开时写回原文件（`writeBack` → `appendBack`）：原文件的开头和末尾 64 KB 和工作副本同一位置一样（副本是从它追加长出来的、之后没被改过），就只把副本多出来的部分按位置写到原文件末尾（`Os.pwrite`），中途失败截回原长度；不是这样、或者来源不能按位置写（只给数据流），就照旧整份写回
  - 没改过的图章不重写：拿起文件里的图章时（`takeInk`）记下它是文件里的哪一项、读出的笔画和比例锁（`Shadow.taken`）。放回时（`applyInk` → `keptIn`）还是同一批笔画对象（笔画改过就换成新对象）、比例锁没变的，shadow 里填回文件原来那一项，追加时 /Annots 直接指回原来的对象；跨页副本（每次重新做）要它的本体没改，并且这页在同一位置（0.5 pt 内）有工具、颜色一样的旧副本。一页全都没变就不算改动。有别人文字图章的页（`takeAround`）和文字标注不在此列，照旧重写。被换掉的旧对象留在文件里，不再被引用
  - 框选缩放的比例锁按标注记住（`InkStroke.free`）：新选中时默认锁定，选中的全都解锁过才不锁；点锁按钮改的是选中的每一个（`InkSession.toggleLockAspect`，算作改动）。变形、改色、换页产生的新标注带着它。存档时写成图章的 `/LumiliFree true`（`PdfAppend.graft`，别的阅读器不认识的键会忽略），读回时按图章在页面标注列表里的位置取（`PdfAppend.freeFlags`；这次放进去、还没写进文件的，看 shadow 里记的标注本身）。退回整份重写时这个标记会丢（又变成默认锁定）
  - 每次写出文件后，[`PdfStampFix.java`](app/src/main/java/app/lumilipdf/PdfStampFix.java) 再写一个增量更新，只改带标记的图章（在 Java 里按同样的规则认标记），补上系统写不了的三样：打印标志 /F 4（没有的话 Acrobat 这类软件打印时会漏掉）；系统把每页最后加上的那个图章直接写在 /Annots 数组里，MuPDF 一类的阅读器只认引用，会整个漏掉，所以改成独立对象；荧光笔（不透明度低于 200/255 的图形状态）加上 /BM /Multiply，任何阅读器里都落在文字后面，这一页交给引擎画时也一样。导出深色背景时改成 /Screen（深色纸上变亮，和阅读器一样）。还有线帽和转角：系统不写，默认是平头尖角，荧光笔两头会短半个笔宽；所以外观开头补上 `1 j` 和 `1 J`（荧光笔 `2 J`），和阅读器画的一样（圆角，笔圆头，荧光笔方头）。加密文件不处理；出错只记日志，不影响存档
  - 跨页的标注在每一页按标注本身的先后写入，副本紧跟着它的本体，所以一个标注盖在另一个上面时，在每一页都盖在上面；标注模式里阅读器也按同样的顺序画。读回时各页的标注按页码顺序排
  - 照片读回时不用系统给的图：系统只给图章框里看得到的那部分（其余透明，转过的照片连这部分也算错），跨页的照片存一次就会丢掉另一页那截。这次写进去的照片直接用内存里那份（`PdfDoc.photoBook`）；照片超出页面时，从文件里解出原图（`PdfStampFix.photos`：8 位 RGB、Flate，可带灰度软遮罩，正是系统写的格式）。和文件里的照片比对四角时容许整体差一点：系统把页高取整成整数点（594.96 → 594），文件里是真的页高，同一张照片两边读出来会差不到 1 点
- **管理页面**（[`Pages.kt`](app/src/main/java/app/lumilipdf/Pages.kt)、[`PdfPages.java`](app/src/main/java/app/lumilipdf/PdfPages.java)）：
  - 进入前先把所有标注写进打开的文档（只在内存里，`flushInk`），这样标注就是页面对象上的注释，页面移到哪里它就跟到哪里
  - 每次修改都是 `PdfPages.arrange`：给出新顺序里每一页来自原来的第几页、转多少度（或者是空白页），以增量更新写入。根页面树节点保留、直接挂所有页；中间节点不再用，继承来的 Resources、MediaBox、CropBox、Rotate 写进页面本身。删除就是不再列出，复制时连注释一起克隆（表单控件和弹出注释除外；旧式按对象加密的文件里不能克隆）
  - 撤销/恢复（`PdfDoc.arrange` / `undoPages` / `redoPages`）：第一步之前把打开的文档整份写成底稿，之后每一步只存它的增量更新（`PdfPages.arrangeUpdate`，几百字节到上百 KB）。某一步的文件就是底稿接上到这一步为止的增量，直接换过去，不倒推。最多撤销 30 步（`MAX_PAGE_UNDO`），再多就把最早的一步并进底稿。之后再画标注就清掉这份历史
  - 占用：存储大约是文件大小的 2 倍（底稿和正在看的那一份）加上各步增量；内存每次操作临时用掉大约一份文件大小（整份读进来解析，流的内容不留），清单里开了 `largeHeap`。打开的文件不整份读进来（见「读文件的方式」）。图章种类读不出来（解析不了或内存不够）时，所有页都不交给系统的注释读取器（它遇到文字图章会让 app 整个崩掉）。存储不够放历史时（ENOSPC）放掉历史，只用一份副本照常完成这次修改，提示不能撤销；连这一份都放不下，或内存不够（`OutOfMemoryError`），提示一句，页面不变
  - 删页时（`PdfPages.unlink`），留下的页面上指向被删页面的链接注释拿掉（文字还在，只是不再是链接），目录里指向它的书签删掉（下面还有书签的就留作不能点的标题，`/Count` 重算），指向它的打开动作去掉。直接目标和命名目标（旧式 `/Dests` 和 `/Names` 名称树）都认。不改指其他页面：删掉大半本书时所有链接都会挤到同一页
  - 系统 PDF 引擎整份重写时会保留没人引用的对象，删掉的页面还在文件里。所以这次打开后改过页面的话，保存和另存都再过一遍 [`PdfCompact.java`](app/src/main/java/app/lumilipdf/PdfCompact.java)：从 trailer 出发只留下能走到的对象（不在页面树里的页面对象不跟进，指向它的引用就成了空引用），流原样按字节复制，对象编号不变。加密文件不做
  - 识别出的文字按新顺序对应过去，转过的页丢掉；阅读器按新的页数和尺寸重新排版
  - 拖动排序的手势取自浏览器标签页总览（[`GridDrag.kt`](app/src/main/java/app/lumilipdf/GridDrag.kt)）
- **把标注固定到页面**（另存 PDF 时可选）：[`PdfFlatten.java`](app/src/main/java/app/lumilipdf/PdfFlatten.java) 写一个增量更新。每个标注取正常外观（/AP /N，有多个状态时取 /AS 指定的那个），按 PDF 规范 12.5.5 摆放：外观的 /BBox 经过它的 /Matrix，再缩放平移到 /Rect。外观本身不改，作为页面的 XObject 用 Do 画在原有内容后面；原有内容先包进 q … Q。画进去的标注从 /Annots 拿掉，它的弹出注释一起拿掉。链接、表单控件、弹出注释、标了隐藏或不在屏幕显示的、在可选内容（图层）里的、没有外观的，都保留原样。不看打印标志（其他应用的图章不一定有）。开着深色背景时先写深色、再拼合，标注保持原来的颜色
- **新建 PDF**：`PdfPages.blank`，手写的一页 A4 最小 PDF
- **深色背景**：页面位图通过 `DarkMatrix` 颜色矩阵显示（反相再转 180° 色相，乘 0.9，再铺到深灰纸 `DarkPaper` #161618 上：输出 = 纸色 + (1 − 纸色) × 0.9 × 反转后的颜色）。本身就是深色的页面不处理：每页渲染时取 40×40 个点的平均亮度，低于 0.4 就记进 `PdfDoc.darkPages`，这页不加滤镜，管理页面的缩略图、玻璃下的亮度取样、导出时也照这个判断。菜单里的图标（`ContrastGlyph`）：右半边的粗环从内半圆的边一直到外圈；切换时转半圈，同时内半圆变大、外圈收小，落定时回到原样，内外同步转动
  - 由引擎画图章的页（有其他应用的图章，不是只有本应用的标注）在深色背景下分两层：页面用不画图章的参数渲染、照常过滤镜；图章从这一页单独抽出的小文件（`PdfOthers.pageFile`：只有这一页、页面内容清空、只留图章，按 stampsGen 缓存：只在放进 / 拿出标注、换文件时重做，最近看过的 12 页各留一份）只渲染图章，画在上面不过滤镜，所以其他应用的图章和本应用的标注一样保持原色，拿起来前后也一样（`PdfDoc.darkLayers`、`renderLayered`）。浅色时照旧一次画完。引擎在透明底上写的是未预乘的颜色（Android 当预乘用，转过角度的照片外框会变白），所以透明底的渲染（图章层、拿起来的图章）画完都要过 `premultiplied()`
- **另存 PDF 时保留深色背景**（[`PdfDark.java`](app/src/main/java/app/lumilipdf/PdfDark.java)）：每页原来的内容做成表单 XObject，新内容是：白纸上画一遍原页，盖一层白色 Difference（全部颜色反转，红变青），再把原页包成隔离透明组用 Hue 混合叠上（色相取回原来的，饱和度和反转后的亮度保持，所以只翻转了亮度），再盖 90% 灰 Multiply（和阅读器的 `DarkMatrix` 一样柔和一点），最后盖一层 #161618 的 Screen，把黑纸变成同样的深灰。第二遍一定要包成透明组：Chrome、Word 生成的 PDF 会在自己的图形状态里写明 `/BM /Normal`，会盖过外面设的 Hue。注释画在页面内容之后，所以标注和照片保持原色。文字还是文字，文件只多几十 KB。本身就是深色的页面跳过。加密文件先解除再处理，有打开密码的话用同一个密码重新加密（AES-256）
- **读文件的方式**：Java 这边的读写器（图章种类、页面几何、拆标注、别人的图章、深色 / 拼合、修图章、页面重排、压缩、加解密）都读 [`PdfBytes`](app/src/main/java/app/lumilipdf/PdfBytes.java)，不把整份文件读进一个数组：打开的文件和写出的副本都是按需从文件读，内存里只有几块，几百 MB 的扫描件也一样。`PdfEncryptor.Parser` 在 `keepStreams = false` 时从文件末尾的交叉引用表 / 流（含 /Prev 链、混合文件的 /XRefStm、对象流、PNG 预测）找到每个对象的位置，要哪个才读哪个（`Parser.Objects` 在 get 时去读；遍历所有对象时才全读），大图片流从不碰；表和实际位置对不上、或读不出来，就退回从头到尾扫描，结果和以前一样。整份重写的（压缩、解密、加密）仍然从头扫描，但解密和加密也不把流数据留在内存里（`Parser.scan`）：写到哪个流才从文件读出这一个，解密 / 加密后写出去，几百 MB 的扫描件在 64 MB 内存里也能做。要保留流数据的解析（`keepStreams = true`）一律从头扫描。打开的文件通过渲染器自己那个描述符的副本（`dup`）按位置读，不按名字重新打开：读到的一定是渲染器正在读的那份（别的应用中途换了文件、或来源只给数据流时也一样）。要让系统引擎画某一页的几张图章时（深色下的图章层、拿起别人的图章、有文字图章的页上读本应用的标注），不复制整份文件，而是用 `PdfOthers.pageFile` 把这一页抽成一份只有一页的小文件：只带这几张图章和它们用到的外观、图片、字体（流数据原样复制，对象编号不变），外观没有自己的资源时才带上页面的资源，页面的尺寸、裁切、旋转照旧，几百 MB 的文件也只有几 KB 到几 MB。渲染器拿到的是另一个副本：系统的渲染器会把交给它的描述符拿走（`detachFd`），交出去之后原来那个就失效了。内存里的文档和渲染器读的文件一样时（`PdfDoc.asFile`：刚打开、存过之后、进标注没改就退出），要「把文档写出来」的地方（另存、深色 / 拼合导出、图章层、拆标注、拿起别人的图章、加解密）直接复制那个文件，不让引擎整份重写。另存和分享给出的是清除编辑历史后的（见下）
- **加密**：[`PdfEncryptor.java`](app/src/main/java/app/lumilipdf/PdfEncryptor.java) 是一个不依赖第三方库的 PDF 解析和重写器，支持对象流和增量更新，用来写 AES-256（PDF 2.0 / R6）加密。解密是 [`PdfDecryptor.java`](app/src/main/java/app/lumilipdf/PdfDecryptor.java)：标准安全处理器的 RC4 40–128 位、AES-128、AES-256（R5/R6），用打开密码或（只设了权限密码的文件）空密码；整份重写，对象流拆开，流数据保持原来的编码。解密、以及读取加密文件里的图章（判断系统能不能读），都是引擎照原样写出后再由它解密。不用 `PdfRenderer.write(out, removePasswordProtection = true)`：只设了权限密码的文件，引擎写出的副本仍然是加密的。加密文件只能阅读：进标注、开管理页面都弹出「加密文件只能阅读」和「解密」（ReaderScreen.LockedPills），所以打开的加密文档永远和文件一样（asFile）。加密文件另存时的深色 / 拼合导出在解密后的内容上算出增量更新，再由 `PdfDecryptor.encryptUpdate` 用原文件的密钥和方式加密后追加（新对象编号排在原文件所有对象之后），文件的密码和权限保持原样。菜单里的「解密」「加密」都直接改写原文件（先备份，可以恢复原版；PdfDoc.overwrite），没有另存副本的版本：副本用「另存 PDF」。已加密的文件只有「解密」，未加密的只有「加密」。文件是不是加密的只看文件本身（trailer 有没有 /Encrypt），手上有密码不算：解密后重新打开时阅读器还留着原来的密码
- **清除编辑历史**（`PdfCompact.clean`，菜单「清除编辑历史」= `PdfDoc.cleanFile`）：增量保存让文件里留着改过、删掉之前的对象（没人引用，但读得出来），文件也只增不减。`clean` 和 `compact` 一样只留从 trailer 走得到的对象、按字节复制，另外只要有不止一段交叉引用（trailer 有 /Prev）也整份写一遍，每个对象只留最新的。带签名的文件（/AcroForm /SigFlags 第 1 位，或 /Perms）抛 `Signed`、不动：签名之后的修改本来就靠增量。手动清除经 `overwrite` 写回原文件（先备份，可以恢复原版）。另存（`writeCopy`）和分享（写进 `cache/share/<n>/<文件名>`，经 `ShareProvider` 交出去，前一次的留一天）都给清除过的；没有旧版本时另存原样复制、分享直接发原文件。加密文件三样都不做（`PdfCompact` 不处理加密）
- **同一个文件的不同链接**：打开时（`Prefs.findTwins`）在最近打开、文字标注、深色背景记过的链接里找同一个文件（`FileInfo.sameFile`：设备路径相同、`signature` 相同，要那个链接还读得到）。文字标注的字、深色背景：这次的链接不是长期授权的（别的应用临时交过来的），就用最近打开那个链接的；是长期的，只补自己没有的。打开期间改的文字和深色同时写到找到的那些链接下，所以从临时链接改过的，回到最近打开也一样。没写回的工作副本（`WorkCopy.adoptTwin`，`PdfDoc.open` 里先等后台正在写回的）：同一个设备路径、文件仍是副本开始时的样子，就转到这个链接下
- **文字识别**：Google ML Kit Text Recognition（中文模型，同时识别拉丁字母）。识别引擎抽象为 `OcrEngine` 接口（[`Ocr.kt`](app/src/main/java/app/lumilipdf/Ocr.kt)），以后可以换成更强的模型
  - 没有文字层的页面整页识别；有文字也有图片的页面只补上图片里的字：识别出的一行如果已经在文字层里（按相邻字符对比较，容忍个别识别错字），就丢掉
  - 结果按文档缓存，搜索和选字直接用
- **阅读位置**（`Prefs.position` / `savePosition`）：按「文件名 + 大小」记，另外按打开它的链接再记一份，优先用链接的。写回后文件变大，位置要挪到新大小名下，而提供者报的大小可能过一会儿才更新（小米的下载目录实测头两次写回后还报旧的），所以打开时和写回后的大小都直接从描述符读（`FileInfo.realSize`，`statSize`；读不到再用提供者报的）。文字识别缓存（`Ocr`）和最近文件也按这个大小。按链接记的位置（`posu:`）和其他按文件记的记录一起，离开最近打开 90 天后清掉
- **文件信息**：PdfRenderer 不提供 PDF 版本和 `/Info` 字典，[`FileInfo.kt`](app/src/main/java/app/lumilipdf/FileInfo.kt) 自己读文件头和 trailer（字符串按 PDFDocEncoding 或 UTF-16 解码）
- **文件访问**：只通过系统文件选择器（SAF）和「打开方式」拿到的 URI，最近文件保留持久授权；重命名、删除走 DocumentsProvider
- **检查更新**（[`Updater.kt`](app/src/main/java/app/lumilipdf/Updater.kt)）：
  - 读 GitHub API 的 `releases/latest`（不含 pre-release），标签 `v0.4.0` 和本机 `versionName` 按数字比较；装的是 `-full` 就取 `LumiliPDF-full.apk`，否则取 `LumiliPDF.apk`
  - 更新内容：同一标签下按 App 语言读 `CHANGELOG*.md`（走 API 的 `contents`，大陆比 raw.githubusercontent 好连），取比本机新的各节，设置里的卡片按简单 Markdown 显示
  - 开 App 时最多一天自动查一次（设置 → 自动检查更新，默认开），失败不提示；点版本那一行随时手动查
  - 下载在前台服务 `UpdateService`（dataSync）里进行，通知显示进度和剩余时间（平滑后的实际速度）；完成后核对：包名相同、`longVersionCode` 更大、签名证书和已装的一致，才标为可安装，否则删除
  - 镜像（给大陆用）：在最新一个 Release 的说明里加隐藏注释，一行一个，`<!-- lumili-mirror: https://镜像地址/{tag}/{name} -->`（`{tag}` 换成 `v0.4.0`，`{name}` 换成 `LumiliPDF.apk` 或 `LumiliPDF-full.apk`，只认 https），App 不用更新就会用上。下载时按来源依次试：时区或地区是中国大陆的先试镜像，其余先试 GitHub；不是最后一个来源时，连不上、6 秒后平均不到 48 KB/s、或者下载的包没通过核对，就换下一个，最后一个来源再慢也会等它下完
  - 安装不自动进行：点通知（`InstallActivity`）或版本行，经 `UpdateProvider` 把文件交给系统安装器（`ACTION_VIEW`）；没开「安装未知应用」时先跳去设置，回来后接着装
  - 本机测试：电脑上起一个模仿 GitHub API 路径的服务器，`adb reverse tcp:8765 tcp:8765`，再 `adb shell am start -n app.lumilipdf/.MainActivity --es update_source http://127.0.0.1:8765`。只认 127.0.0.1（`network_security_config` 只对它放行明文），一小时后失效；下载的包照样要过签名核对。传空字符串可以提前取消

## 已知限制

- 只支持 Android 15 及以上（见上面「渲染」）
- 显示效果和对少数特殊 PDF 的兼容性取决于手机系统自带的 PDF 引擎
- 标注在其他阅读器里是图章注释：能看到，也能整体移动或删除，但不能逐笔修改
- 加密的 PDF 在管理页面里删掉的页面不再显示，但内容仍留在文件里（`PdfCompact` 不处理加密文件）。要彻底清除，可以先解密，删页后再加密
- 管理页面最多撤销 30 步；之后再画标注，页面的撤销历史就清掉
- 导出时保留深色背景靠 PDF 的混合模式：不支持 Hue、Difference 混合模式的阅读器会显示得不对；页面自己的内容里还有特殊混合模式或透明组时，颜色可能和阅读器里略有不同

## 代码结构

源码都在 [`app/src/main/java/app/lumilipdf/`](app/src/main/java/app/lumilipdf/)：

| 文件 | 内容 |
| --- | --- |
| `MainActivity.kt` | 入口：首页、打开文件、处理「打开方式」和「分享」 |
| `RecentGrid.kt`、`RecentActions.kt` | 首页的最近文件缩略图，长按菜单（简介、重命名、复制、删除） |
| `Settings.kt` | 设置页（可前进后退的多页：液态玻璃、壁纸、主题颜色、存储、默认阅读器、语言） |
| `Wallpaper.kt` | 首页壁纸：所选图片缩放后存进应用自己的文件夹，开了「壁纸模糊」时另存一份模糊版 |
| `DefaultApp.kt` | 默认 PDF 阅读器的检测和设置引导 |
| `ReaderScreen.kt` | 阅读页：按钮、菜单、搜索、文字识别调度、保存 |
| `PdfViewer.kt`、`ViewerState.kt` | 页面显示：滚动、缩放、回弹、分块高清重绘 |
| `Scrubber.kt` | 可拖动的滚动条 |
| `PdfDoc.kt` | PdfRenderer 的封装（单线程） |
| `TextSelect.kt` | 选取文字、放大镜 |
| `Ocr.kt` | 文字识别接口和 ML Kit 实现 |
| `Ink.kt`、`InkUi.kt`、`InkInsert.kt`、`ShapeFit.kt` | 标注：笔迹和保存、调色盘和工具栏、插入文本/签名/形状、规则图形 |
| `Glass.kt`、`GlassSwitch.kt`、`Jelly.kt` | 液态玻璃样式、开关、果冻动画 |
| `Icons.kt` | 所有图标 |
| `FileInfo.kt` | 文件信息 |
| `PdfBytes.java` | 给 Java 读写器用的 PDF 字节：数组，或按需从文件读（64 KB 一块，最多留 32 块），或「原文件 + 追加部分」的拼接视图 |
| `Protect.kt`、`PdfEncryptor.java`、`PdfRotate.java`、`PdfPages.java` | 密码对话框、PDF 解析和重写器（加密）、增量更新写入和页面几何、新建 PDF 和页面重排 |
| `PdfAppend.java` | 存档时把本应用的图章从引擎写的单页小文件搬进文件，作为增量更新追加 |
| `Pages.kt`、`GridDrag.kt` | 管理页面（缩略图网格、长按菜单、多选、拖动排序） |
| `Prefs.kt` | 设置和最近文件的存储 |
| `Updater.kt` | 检查更新：查 GitHub、更新内容、后台下载（`UpdateService`）、核对和交给安装器 |
| `TextMenu.kt` | 玻璃编辑菜单（选文字和输入框共用） |

## 翻译

界面文字在 `app/src/main/res/` 下：

| 目录 | 语言 |
| --- | --- |
| `values/` | English（美国，默认：系统语言不在列表里时用它） |
| `values-zh/` | 简体中文 |
| `values-b+zh+Hant/` | 繁體中文（台湾用语，香港、澳门也用这份） |

每个目录里有两份文件：`reader_strings.xml` 是阅读页的文字，`strings.xml` 是首页和设置的。

加一种语言：

1. 把 `values/` 下的这两份文件复制到新目录（如 `values-ja/`）并翻译
2. 在 [`res/xml/locales_config.xml`](app/src/main/res/xml/locales_config.xml) 里加上语言代码，系统设置的「应用语言」里才会出现
3. 在 [`Settings.kt`](app/src/main/java/app/lumilipdf/Settings.kt) 的 `Languages` 列表里加上一项，应用内的「设置 → 语言」里才会出现

几条约定：

- 每个目录的 key 要完全一致
- 按当地用语翻译，不逐字直译。比如繁體中文用「檔案、搜尋、設定、預設」，英文用 iOS 上对应功能的叫法（Markup、Get Info）
- 要显示数量的文字用 `plurals`
- 代码里不写死界面文字，都从资源里取

## 应用图标

由 [`tools/make_icon.py`](tools/make_icon.py) 渲染成位图（真实折射，不是矢量），输出到 `app/src/main/res/mipmap-*/ic_launcher_fg.png`：

```sh
python3 tools/make_icon.py             # 生成图标
python3 tools/make_icon.py --preview   # 另外生成 build/icon-preview.png（裁成圆角方形的预览）
```

需要 Python 3、NumPy 和 Pillow。「PDF」字样用 macOS 自带的 SF Rounded；其他系统会改用别的粗体字体，结果会和仓库里的图标略有不同。
