# 富士 X-T5 AI 攝影助手（Android 獨立 app）

> **非官方專案**，未獲 FUJIFILM 授權或認可。僅在 Fujifilm X-T5（韌體 4.31）上驗證。
> [中文](README.md) · [English](README.en.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · **繁體中文**

一支完全在手機上跑的富士相機遙控 + AI 調參 app：**BLE 觸發相機開熱點 → WiFi PTP/IP 連線 → 即時取景 / 拍照 / 參數控制 / 相簿 / AI 一鍵調參**。不需要電腦、不需要官方 XApp、不用 WebView（原生 Android UI）。

## 功能

- 連線相機（BLE 觸發 + WPA2 熱點 + PTP/IP），狀態列顯示步驟與預估時間
- 即時取景（640×480 JPEG 串流）+ 拍照
- 參數控制：快門 / 光圈 / 曝光補償（`902C/902D/902E`）、ISO、軟片模擬、白平衡
- **目標基準**：連線後自動把相機調到固定基準（1/125 · f/5.6 · ISO Auto · EC 0 · WB Auto · Provia），逐項顯示 ✓/✗ 與轉盤指引
- **AI 一鍵調參**：取景畫面 / 相機原圖 / 手機照片送給大模型（OpenAI 相容介面，自填 Base URL / Key / Model），自動寫回相機
- **手機相機拍一張**：跳系統相機拍現場 → 照片送 AI → 給出相機參數
- **相機相簿**：縮圖清單、下載原圖
- **進階區**：從相機原圖 EXIF（Fuji MakerNote）解析畫質設定（顆粒、色彩效果、FX 藍、高光/陰影、色彩、銳利度、高 ISO 降噪、清晰度、動態範圍、鏡頭最佳化、快門類型、防手震、白平衡偏移、D 範圍優先順序）並帶入 AI prompt
- 定位環境：當地天氣 / 日出日落 / 太陽高度
- **連線設定可留空**：熱點 SSID / 密碼會透過 BLE 自動讀取

## 已知限制

- 僅測過 X-T5 / 韌體 4.31
- WiFi 遙控工作階段下，畫質類參數讀不到也寫不進（只能靠 EXIF 讀 + AI 給手動建議）
- 相機 `500e` 不會即時更新：轉盤撥到 A 後需按一次快門
- 相機端需先做一次配對註冊（`MENU → 網路/USB 設定 → 藍牙/智慧型手機設定 → 配對註冊`）
- Android 8.0+（minSdk 26），target 34

## 設定

首次使用點 **「連接設定」**：SSID / 密碼可留空（自動從 BLE 讀取），BLE 名稱預設 `fujiapp`。
AI 用：**「AI 設定」** 填 Base URL / Model / API Key（只存手機本地 SharedPreferences，用 Android Keystore 的 AES-256-GCM 加密；已設 `allowBackup="false"` 不參與系統雲端備份；建議用 https 的 Base URL，http 僅本地模型可用且 Key 會明文傳輸）。

## 建置

```bash
# JDK 17 + Android SDK（build-tools 34 + platform android-34）
export JAVA_HOME=/path/to/jdk-17
export ANDROID_SDK=/path/to/android-sdk
bash build.sh          # → out/fuji-app.apk
```

## 致謝

見 [NOTICE.md](NOTICE.md)。使用了以下專案的協定文件與逆向成果：
zgrimz/fujifilm-ptp-reference · maam00/fujikit · petabyt/libfuji (MIT) · gkoh/furble (MIT) · ILFforever/fujifilm-ptp-recipes · KyleOndy/dotfiles (helios) · exiftool (FujiFilm.pm) · vekaev/fuji-recipes · ashlaidlaw/fuji-backup · openfugaku/openfugaku-tools

## 授權

**PolyForm Noncommercial 1.0.0**（見 [LICENSE](LICENSE)）：**禁止任何商業用途**（含公司內部商用、AI 訓練/評估/蒸餾）；個人學習、研究、非商業愛好免費，修改/再散布需保留同一授權。商業使用請聯繫作者授權（雙授權）。source-available，非 OSI 開源。非官方專案，與 FUJIFILM 無關；使用風險自負。

**商業授權諮詢**：[提一個 issue](https://github.com/ai-camera-assistant/fuji-ai-assistant/issues/new?template=commercial-license.md)
