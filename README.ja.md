# Fujifilm X-T5 AI フォトアシスタント（Android 単体アプリ）

> **非公式プロジェクトです。** FUJIFILM とは一切関係なく、承認も受けていません。Fujifilm X-T5（ファームウェア 4.31）でのみ検証しています。
> [中文](README.md) · [English](README.en.md) · **日本語** · [한국어](README.ko.md) · [繁體中文](README.zh-TW.md)

スマホだけで完結する富士フイルム・リモート操作＋AI 調整アプリ：**BLE でカメラのホットスポットを起動 → WiFi PTP/IP 接続 → ライブビュー / 撮影 / パラメータ制御 / アルバム / AI ワンタップ調整**。PC 不要、公式 XApp 不要、WebView 不使用のネイティブ Android UI。

## 機能

- カメラ接続（BLE トリガー + WPA2 ホットスポット + PTP/IP）、ステータスバーに手順と残り時間を表示
- ライブビュー（640×480 JPEG ストリーム）+ シャッター
- パラメータ制御：シャッター / 絞り / 露出補正（`902C/902D/902E`）、ISO、フィルムシミュレーション、ホワイトバランス
- **基準設定**：接続時に固定の基準（1/125 · f/5.6 · ISO Auto · 露出補正 0 · WB Auto · Provia）へ自動設定し、項目ごとに ✓/✗ とダイヤル案内を表示
- **AI ワンタップ調整**：ライブビュー / カメラ原画 / スマホ写真を OpenAI 互換 API（Base URL / Key / Model はユーザー入力）に送り、提案パラメータをカメラへ書き込む
- **スマホカメラで撮影**：システムカメラで現場を撮影 → AI がカメラ設定を提案
- **カメラアルバム**：サムネイル一覧、原画ダウンロード
- **上級セクション**：JPEG の Fuji MakerNote から画質設定（グレイン、カラークローム、FX ブルー、ハイライト/シャドウ、カラー、シャープネス、高感度NR、クラリティ、ダイナミックレンジ、レンズ最適化、シャッタータイプ、手ブレ補正、WB シフト、D レンジ優先度）を解析し AI のプロンプトへ
- 位置情報による環境情報（天気 / 日の出・日の入り / 太陽高度）
- **SSID / パスワードは BLE から自動取得**（ハードコードなし）

## 既知の制限

- X-T5 / ファームウェア 4.31 でのみ検証
- WiFi リモートセッションでは画質系項目の読み書き不可（EXIF から読み、手動変更を提案）
- `500e`（露出モード）は即時更新されない：シャッターダイヤルを A にした後、シャッターを 1 回切る必要あり
- カメラ側で初回のみペアリング登録（`MENU → ネットワーク/USB 設定 → Bluetooth/スマートフォン設定 → ペアリング登録`）
- Android 8.0 以上（minSdk 26）、target 34

## 使い方

**「连接设置」（接続設定）**：SSID とパスワードは空欄可（BLE から自動取得）、BLE 名は既定で `fujiapp`。
AI 用：**「AI 设置」（AI 設定）** に Base URL / Model / API Key を入力（端末内 SharedPreferences にのみ保存、Android Keystore の AES-256-GCM で暗号化。`allowBackup="false"` のためクラウドバックアップされません。Base URL は https 推奨、http はローカルモデル用で Key は平文送信になります）。

## ビルド

```bash
# JDK 17 + Android SDK（build-tools 34 + platform android-34）
export JAVA_HOME=/path/to/jdk-17
export ANDROID_SDK=/path/to/android-sdk
bash build.sh          # → out/fuji-app.apk
```

## クレジット

[NOTICE.md](NOTICE.md) を参照。以下のプロトコル文書・リバースエンジニアリング成果を利用：
zgrimz/fujifilm-ptp-reference · maam00/fujikit · petabyt/libfuji (MIT) · gkoh/furble (MIT) · ILFforever/fujifilm-ptp-recipes · KyleOndy/dotfiles (helios) · exiftool (FujiFilm.pm) · vekaev/fuji-recipes · ashlaidlaw/fuji-backup · openfugaku/openfugaku-tools

## ライセンス

**PolyForm Noncommercial 1.0.0**（[LICENSE](LICENSE)）：**商業利用を禁止**（社内利用、AI 学習/評価/蒸留を含む）。個人・研究・非商業利用は無料、再配布は同一ライセンスを維持。商業利用は作者への連絡が必要（デュアルライセンス）。source-available（OSI オープンソースではありません）。非公式プロジェクト、FUJIFILM とは無関係。自己責任でご利用ください。

**商業利用の問い合わせ**：[issue を立てる](https://github.com/ai-camera-assistant/fuji-ai-assistant/issues/new?template=commercial-license.md)
