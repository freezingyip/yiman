# 一漫

<img src="docs/app-icon.png" width="128" height="128" alt="一漫 App 圖示" />

一漫是 Android 漫畫閱讀器，基於 [Mihon](https://github.com/mihonapp/mihon) 開發。

從 [GitHub Releases](https://github.com/freezingyip/yiman/releases) 下載已簽署的 APK。

## App 截圖

<p>
  <img src="docs/screenshots/library.png" width="225" alt="書架與未讀章節數" />
  <img src="docs/screenshots/search.png" width="225" alt="漫畫來源搜尋結果" />
</p>

## 功能

- 本機書架、閱讀進度與歷史記錄。
- 全域搜尋已啟用的漫畫來源。
- 手動下載章節及管理已下載內容，以便離線閱讀。
- 支援橫向翻頁、雙頁和上下捲動等閱讀方式。
- 更新書架以檢查漫畫章節。

支援 Android 8.0（API 26）及以上版本。來源的可用性取決於各來源網站。

## 本機漫畫

在「書櫃 → ⋮ → 開啟本機漫畫」選擇 ZIP、CBZ、RAR、CBR、7Z、CB7、TAR 或 CBT。請使用無密碼的壓縮檔。壓縮檔內的圖片會按路徑和檔名中的數字排序。

要連續閱讀多卷，在檔案選擇器中長按並多選同一套漫畫的各卷，或在書櫃選單按「匯入整個資料夾為多卷漫畫」，選取只放這套漫畫的資料夾。一漫會把資料夾第一層的漫畫檔案當成同一本書的各卷。讀到卷末再翻頁，就能接着看下一卷。之前只匯入第一卷的話，請連同第一卷一起選取。

一漫直接讀取你授權的原檔，只儲存封面、索引和閱讀資料。請保留原檔，使用 SD 卡或 USB 儲存裝置時，閱讀前請先接上裝置。選取整個資料夾後，更新書櫃時會掃描新增分卷。若移動了原檔，請重新選取。舊版匯入的本機副本仍可閱讀。

## 裝置遷移

換機時，先在新機設定一漫的儲存資料夾。兩台 Android 裝置連上同一個支援 IPv4 的 Wi-Fi，開啟「其他 → 資料與儲存空間 → 裝置遷移」。

1. 舊機勾選要傳送的資料，按「傳送資料」。預設包含書櫃、分類、閱讀記錄、書籤和一般 App 設定。需要離線閱讀時，另選已下載章節或本機漫畫。
2. 新機按「接收資料」，在 5 分鐘內掃描舊機的 QR Code。核對項目與總大小，再按「開始遷移」。請保持兩台裝置的遷移頁開啟。
3. 如傳送中斷，選取相同資料並掃描新碼即可續傳。相同檔案會略過，同名而內容不同時保留新機原檔。

遷移只執行一次，舊機保留原資料。書櫃記錄會合併，所選設定可能覆蓋新機設定。選取本機漫畫會把已連結的壓縮檔複製到新機的一漫 local 資料夾，舊機須能讀取原檔。若只遷移書櫃，漫畫檔案需另行準備。

## 閱讀同步

在兩台 Android 裝置開啟「其他 → 資料與儲存空間 → 閱讀同步」，一台顯示 QR Code，另一台掃描。配對後，兩台連上同一個 Wi-Fi 並開啟一漫，就會自動同步書櫃、分類、已讀狀態、書籤和閱讀進度。下載的漫畫圖片存於各裝置。

## Android 8.0 的 WebView

一漫使用系統的 WebView 來顯示 App 內的網站與驗證頁。Android 8.0／8.1 裝置若遇到驗證頁空白或打不開，可先在系統的「開發人員選項 → WebView 實作」確認目前使用的是 Android System WebView 還是 Chrome，並在 Google Play 更新該元件至裝置支援的版本。若元件已停用，請先在系統的應用程式設定重新啟用，再重開一漫試一次。[Android 官方說明](https://developer.android.com/about/versions/nougat/android-7.0#webview)

## 建置

使用 Android Studio 開啟本目錄，安裝專案所需的 Android SDK 和 JDK，再執行：

```sh
./gradlew :app:assembleDebug
```

測試版 APK 位於 `app/build/outputs/apk/debug/`。已簽署的公開版本可在 [GitHub Releases](https://github.com/freezingyip/yiman/releases) 下載。在支援自動更新的一漫版本中，App 會在使用期間向 GitHub 檢查新版並下載適用的 APK。可在「其他 → 關於 → 自動更新 App」關閉，也可在同一頁手動檢查。若 Android 要求授權或確認安裝，請按畫面指示操作。

公開版可與原有的測試版並存。若要轉移書架和閱讀記錄，先在測試版的「資料與儲存空間」建立備份，再在公開版還原。備份檔不包含已下載的漫畫圖片。

## 開源與授權

一漫使用 [Apache License 2.0](LICENSE)。本專案基於 Mihon，感謝 Mihon 及其上游專案與所有貢獻者。

上游版權：Copyright © 2015 Javier Tomás；Copyright © 2024 Mihon Open Source Project。第三方開源授權可在應用程式的「關於」頁面查看。
