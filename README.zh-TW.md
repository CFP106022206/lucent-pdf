<div align="center">

<img src="docs/images/icon.png" width="128" alt="流璃PDF 圖示">

# 流璃PDF · Lumili PDF

**為行動裝置打造的 Android PDF 閱讀器**<br>
液態玻璃互動介面與鋪滿螢幕的內容呈現，追求閱讀時的極致沉浸感

[English](README.md) · [简体中文](README.zh-CN.md) · **繁體中文**

[![版本](https://img.shields.io/github/v/release/CFP106022206/lumili-pdf?color=8f7cff&label=%E7%89%88%E6%9C%AC&style=flat-square)](../../releases/latest)
[![授權](https://img.shields.io/badge/%E6%8E%88%E6%AC%8A-Apache--2.0-8f7cff?style=flat-square)](LICENSE)
[![系統](https://img.shields.io/badge/Android-15%2B-8f7cff?style=flat-square&logo=android&logoColor=white)](#下載)
[![大小](https://img.shields.io/badge/%E5%AE%89%E8%A3%9D%E6%AA%94-4%20MB-8f7cff?style=flat-square)](#下載)

</div>

<img src="docs/images/zh-TW/banner.png" width="100%" alt="流璃PDF：淺色與深色背景、頁面管理">

<div align="center">

<a href="../../releases/latest"><img src="docs/images/zh-TW/get-it-on-github.png" height="64" alt="在 GitHub 下載"></a>

</div>

流璃PDF 是一款輕量的 Android PDF 閱讀器，設計上讓介面盡量不遮擋內容頁面：頁面鋪滿螢幕，按鈕以液態玻璃風格懸浮在頁面上，專心閱讀時可以隱藏。功能包含閱讀、搜尋、離線文字辨識、寫進 PDF 的標示系統、頁面管理（排序、旋轉、複製、刪除、加頁）、密碼保護。安裝檔約 4 MB，沒有廣告，不需要帳號。介面語言包含繁體中文、简体中文、English。

## 功能一覽

<table>
  <tr>
    <td align="center" width="33%"><b>按鈕懸浮在頁面上</b><br><sub>頁面不遮擋</sub><br><br><img src="docs/images/zh-TW/S1.jpg" width="100%"></td>
    <td align="center" width="33%"><b>全螢幕閱讀</b><br><sub>減去干擾，純粹閱讀</sub><br><br><img src="docs/images/zh-TW/S2.jpg" width="100%"></td>
    <td align="center" width="33%"><b>深色背景</b><br><sub>黑暗環境不刺眼</sub><br><br><img src="docs/images/zh-TW/S3.jpg" width="100%"></td>
  </tr>
  <tr>
    <td align="center"><b>標示</b><br><sub>別人也能看到</sub><br><br><img src="docs/images/zh-TW/S4.jpg" width="100%"></td>
    <td align="center"><b>管理頁面</b><br><sub>拖曳排序、旋轉、複製、刪除</sub><br><br><img src="docs/images/zh-TW/S5.jpg" width="100%"></td>
    <td align="center"><b>文字辨識</b><br><sub>掃描檔也能搜尋、拷貝</sub><br><br><img src="docs/images/zh-TW/S6.jpg" width="100%"></td>
  </tr>
</table>

## 動起來看看

<table>
  <tr>
    <td align="center" width="33%"><b>在玻璃下捲動</b><br><sub>頁面從按鈕下面滑過</sub><br><br><img src="docs/images/zh-TW/scroll.avif" width="100%"></td>
    <td align="center" width="33%"><b>標註</b><br><sub>筆、螢光筆、圖形</sub><br><br><img src="docs/images/zh-TW/markup.avif" width="100%"></td>
    <td align="center" width="33%"><b>跨頁移動</b><br><sub>選取的標註拖到下一頁</sub><br><br><img src="docs/images/zh-TW/across.avif" width="100%"></td>
  </tr>
</table>

<sub>手機實錄，重新排過時間讓速度均勻</sub>

## 為什麼做這個

行動裝置的顯示面積有限。常見的 PDF 閱讀器常常在頁面上放一條固定的工具列，這種遮擋會破壞閱讀時的沉浸感，也佔用了顯示 PDF 內容的空間。
比較理想的 PDF 閱讀器應該追求內容文字在螢幕上的佔比，因此按鈕只在需要時出現，而且出現時也不擋住內容。iOS 的液態玻璃設計正好能滿足這個需求，這種風格也在不斷修改中逐漸被大眾接受。Android 生態中暫時還沒有一個只專注 PDF、夠輕量、又符合這個要求的閱讀器，所以就動手寫了一個。

下面這些設計都是從這個目的來的：

- **頁面優先**：頁面幾乎貼滿螢幕兩邊。頂部和底部的按鈕懸浮在頁面上，頁面從它們下面捲過。點一下頁面，按鈕連同系統狀態列、導覽列一起隱藏，整塊螢幕都是頁面
- **UI 不遮擋內容**：按鈕和選單是液態玻璃，透過它們看得到頁面內容，增加沉浸感。捲軸只在捲動時出現
- **輕量**：用系統內建的 PDF 引擎顯示頁面，安裝檔只有約 4 MB
- **只做 PDF**：不做檔案管理、雲端硬碟或 Office 套件，功能都圍繞「讀」和「在頁面上標示」
- 永遠不會有廣告，不需要帳號

<table>
  <tr>
    <td align="center" width="50%"><b>淺色頁面上</b><br><sub>透過玻璃看得到下面的圖和頁面</sub><br><br><img src="docs/images/zh-TW/glass-light.jpg" width="100%"></td>
    <td align="center" width="50%"><b>深色頁面上</b><br><sub>玻璃跟著頁面變深</sub><br><br><img src="docs/images/zh-TW/glass-dark.jpg" width="100%"></td>
  </tr>
</table>

## 下載

在 [Releases](../../releases) 下載 APK：

| 檔案 | 適合 | 文字辨識（OCR） |
| --- | --- | --- |
| `LumiliPDF-N.apk` | 有 Google Play 服務的手機 | 安裝後由 Google Play 服務自動下載辨識模型（只下載一次），安裝檔約 4 MB |
| `LumiliPDF-N-full.apk` | 沒有 Google 服務的手機 | 辨識模型裝在安裝檔裡，約 17 MB |

兩個版本可以互相覆蓋安裝，資料會保留。

**系統需求：Android 15 以上。**（已在 HyperOS 4、Android 17 上測試。）Android 15、16 可以安裝，但還沒有實機測試。

## 功能

### 閱讀

- 點一下頁面：隱藏或顯示所有按鈕，以及系統狀態列和導覽列（全螢幕閱讀）
- 連續上下捲動，雙指縮放（最高 8 倍），點兩下放大或還原
- 可拖曳的捲軸：捲動時出現在右側，按住片刻會震動一下表示抓住了，拖曳可快速跳到任何位置，旁邊顯示頁碼
- 深色背景：在 … 選單點「背景：淺色」切換成深色。頁面亮度反轉但保留色彩，背景變成深灰，晚上看不刺眼；每個檔案分別記住自己的背景，首頁縮圖也照著顯示；本來就是深色的頁面維持原樣。只改變頁面，不影響系統
- 記住每個檔案上次讀到的位置

### 搜尋、文字辨識

- **全文搜尋**：邊打字邊搜尋，結果醒目標示，可跳到上一個或下一個
- **文字辨識**：在手機上離線辨識中文和英文，自動在背景進行
  - 掃描檔（拍照或掃描得到、本身沒有文字的頁面），以及截圖、插圖裡的字，會自動辨識：在某頁停留約 1 秒後，辨識這一頁和前後頁；20 頁以內的文件開啟後全部辨識
  - 辨識出的文字可以像一般文字一樣搜尋、選取、拷貝，結果會保存，下次開啟不用重新辨識
  - 搜尋時如果還有頁面沒辨識，搜尋列上方會提示，點一下辨識剩下的全部頁面（… 選單的「辨識文字」也可以）

### 標示

- **工具**：馬克筆、細字筆、螢光筆、橡皮擦、套索
  - 粗細：點筆開啟粗細面板，可隨意調整，另有 5 段快速粗細
  - 顏色：點色環開啟調色盤，有預設（30 色）、光譜、RGB 滑桿三頁，也可以輸入色碼（如 `#FF3B30`）
  - 每支筆分別記住自己的顏色和粗細
- **畫出規則圖形**：畫完一筆後按住不放，會自動變成工整的直線、圓、橢圓、三角形、矩形或正方形，之後還能調整
- **橡皮擦**：可擦掉整筆或局部，按住時顯示擦除範圍
- **套索**：圈起標示後可以移動、拖曳角落縮放（可鎖定比例）、改顏色、拷貝、刪除，也能拖到別的頁面：經過兩頁交界時，超出的部分直接出現在下一頁，拖到螢幕上下邊緣會自動翻頁。圓角矩形可調整圓角大小
- **+ 選單**：
  - 加入文字（支援中文），可選粗細，之後還能點筆修改文字
  - 加入簽名：儲存常用簽名，全螢幕簽名板，可調整簽名粗細
  - 加入形狀：矩形、圓角矩形、橢圓、直線、箭頭
  - 加入照片：可移動、縮放、旋轉、裁切

  插入後自動選取，可以直接調整
- 復原和重做。調色盤可以收成一個隨手拖曳的小球，不擋頁面
- **觸控筆**：在設定裡開啟「僅用觸控筆繪圖」後，標示時只有筆能畫，手指照常捲動、縮放頁面，手掌放在螢幕上也不會留下筆跡。第一次用筆時會自動開啟。筆的橡皮擦端或按住側鍵可以直接擦除，放開就回到原本的筆
- **儲存**：標示直接寫進 PDF 檔案本身，用其他閱讀器或電腦開啟也看得到。在流璃PDF 重新開啟後可以繼續編輯
  - 檔案不能直接修改時（例如來自聊天 App 的附件），會要求修改權限，或讓你另存一份帶標示的副本（檔名後加「_標示」）

### 頁面與檔案

- **管理頁面**：從 … 選單進入，所有頁面以縮圖排開。點一頁就跳過去；長按拖曳改順序；長按不動會跳出選單：複製、向左或向右旋轉、刪除，點「選取」可以一次處理多頁；右下角 + 在最後加一頁空白頁。改錯了可以復原、重做。標示、照片、目錄書籤和文件內的連結都跟著自己的頁面走
- **匯出 PDF**：另存一份 PDF。開著深色背景時可以選擇保留深色，別人開啟也是深色背景，文字照樣能搜尋、複製
- **輸出為圖片**：這一頁或全部頁面輸出為 JPEG，儲存到相簿的「流璃PDF」資料夾
- **檔案資訊**（點頂部標題，在選單裡）：名稱、大小、頁數、頁面尺寸、修改時間、PDF 版本、標題、作者、產生器、建立時間、加密狀態、位置。長按可拷貝
- **重新命名**：在標題選單裡（檔案所在位置允許時）
- **有密碼的 PDF**：開啟時輸入密碼
- **解除限制並另存**：另存一份去掉密碼和權限限制（禁止拷貝、列印等）的副本
- **加上密碼並另存**：用 AES-256 加密另存一份副本
- 分享、開啟其他檔案。也可以在檔案管理器、聊天 App 裡用「開啟方式」或「分享」直接開啟 PDF

### 首頁

- **新增 PDF**：建立一份只有一頁 A4 空白頁的 PDF，選好儲存位置後直接開啟，可以拿來記筆記、手寫、畫圖，寫滿了在「管理頁面」點 + 加一頁接著寫
- 最近開啟的檔案以縮圖顯示，檔名下方顯示大小。同一個檔案從不同地方開啟，只顯示一份
- 長按檔案：簡介、重新命名、複製、從清單移除、刪除檔案
- 設為預設 PDF 閱讀器：還不是預設時，首頁頂部會有提示列。點一下，在系統跳出的「開啟方式」裡選流璃PDF →「一律」即可；如果預設是別的 App，點一下會跳到它的設定頁，清除它的預設。設好後提示列自動消失
- 背景可以設定桌布

## 語言

介面有繁體中文（台灣）、简体中文和 English（美國）。預設跟隨手機的系統語言，也可以在「設定 → 語言」或系統設定的「應用程式語言」裡單獨選擇。日期格式和頁面尺寸的單位也會跟著語言變，例如美式英文用英寸。

想幫忙翻譯成其他語言？請見[開發說明](DEVELOPMENT.md#翻译)（簡體中文）。

## 隱私

- 沒有帳號，沒有廣告。流璃PDF 本身不收集任何資料
- 只能開啟你自己選的檔案（透過系統的檔案選擇器或「開啟方式」），不要求讀取全部儲存空間的權限
- 檔案只在手機上開啟和儲存，不會上傳
- 桌布用系統的相片挑選器選取，只把你選的那一張複製到 App 裡，不要求讀取相簿的權限
- 文字辨識在手機上完成，頁面圖片和辨識出的文字都不會上傳
- **完整版（`-full`）可以全程不連網使用全部功能**，辨識模型已經裝在安裝檔裡。一般版需要連網一次，由 Google Play 服務下載辨識模型
- 安裝時看到的「網路」權限來自 Google 的文字辨識元件（ML Kit）。依照 Google 的規定，ML Kit 會向 Google 上傳使用統計（如辨識耗時、錯誤代碼），不含頁面內容，詳見 [ML Kit 資料揭露](https://developers.google.com/ml-kit/android-data-disclosure)。可以在系統設定裡關閉流璃PDF 的網路權限，不影響使用

## 開發

想自己編譯或修改程式碼，請見[開發說明](DEVELOPMENT.md)（簡體中文）。歡迎提交 Issue 和 Pull Request。

## 致謝

- [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)：液態玻璃效果，Apache-2.0
- [Jetpack Compose](https://developer.android.com/compose)：Apache-2.0
- [Google ML Kit Text Recognition](https://developers.google.com/ml-kit/vision/text-recognition/v2)：文字辨識，受 [ML Kit 服務條款](https://developers.google.com/ml-kit/terms) 約束

## 授權

Copyright 2026 陳重名

本專案以 [Apache License 2.0](LICENSE) 授權：可以自由使用、修改、再發布（包括商業用途），需保留版權和授權聲明，並註明修改過的檔案。
