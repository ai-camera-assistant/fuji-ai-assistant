# Fujifilm X-T5 AI Photo Assistant (standalone Android app)

> **Unofficial project.** Not affiliated with, sponsored by, or endorsed by FUJIFILM. Tested only on Fujifilm X-T5 (firmware 4.31).
> [中文](README.md) · **English** · [日本語](README.ja.md) · [한국어](README.ko.md) · [繁體中文](README.zh-TW.md)

A fully on-phone Fujifilm remote-control + AI tuning app: **BLE-triggered camera hotspot → WiFi PTP/IP → live view / capture / parameter control / album / one-tap AI parameter tuning**. No PC, no official XApp, no WebView — native Android UI.

## Features

- Connect the camera (BLE trigger + WPA2 hotspot + PTP/IP) with a step-by-step, ETA status bar
- Live view stream (640×480 JPEG) + shutter
- Parameter control: shutter / aperture / exposure compensation (`902C/902D/902E`), ISO, film simulation, white balance
- **Target baseline**: on connect, sets the camera to a fixed baseline (1/125 · f/5.6 · ISO Auto · EC 0 · WB Auto · Provia) and shows ✓/✗ per item with dial hints
- **One-tap AI tuning**: sends the live frame / camera original / phone photo to any OpenAI-compatible endpoint (your own Base URL / Key / Model) and writes the suggested parameters back to the camera
- **Shoot with the phone camera**: takes a photo with the system camera → AI suggests camera settings
- **Camera album**: thumbnail list, download originals
- **Advanced section**: parses image-quality settings from the JPEG's Fuji MakerNote (grain, color chrome, FX blue, highlight/shadow tone, color, sharpness, high-ISO NR, clarity, dynamic range, lens modulation optimizer, shutter type, IS, WB shift, D-Range priority) and feeds them into the AI prompt
- Location-based environment info (weather, sunrise/sunset, sun elevation)
- **No hard-coded network info**: hotspot SSID / password are read from the camera over BLE

## Known limitations

- Tested only on X-T5 / firmware 4.31
- In the WiFi remote session, image-quality settings cannot be read or written — read via EXIF and suggested to the user instead
- `500e` (exposure mode) does not refresh live: after turning the shutter dial to A, press the shutter once
- One-time pairing registration on the camera (`MENU → NETWORK/USB SETTING → Bluetooth/SMARTPHONE SETTING → PAIRING REGISTRATION`)
- Android 8.0+ (minSdk 26), target 34

## Setup

Tap **连接设置 / Connection settings**: SSID and password can stay empty (read from BLE); BLE device name defaults to `fujiapp`.
For AI: **AI 设置 / AI settings** → Base URL / Model / API Key (stored locally in SharedPreferences only, encrypted with AES-256-GCM via the Android Keystore; `allowBackup="false"`, not backed up to the cloud; use an https Base URL — http is only for local models and sends the key in cleartext).

## Build

```bash
# JDK 17 + Android SDK (build-tools 34 + platform android-34)
export JAVA_HOME=/path/to/jdk-17
export ANDROID_SDK=/path/to/android-sdk
bash build.sh          # → out/fuji-app.apk
```

## Credits

See [NOTICE.md](NOTICE.md). Protocol documentation and reverse-engineering results from:
zgrimz/fujifilm-ptp-reference · maam00/fujikit · petabyt/libfuji (MIT) · gkoh/furble (MIT) · ILFforever/fujifilm-ptp-recipes · KyleOndy/dotfiles (helios) · exiftool (FujiFilm.pm) · vekaev/fuji-recipes · ashlaidlaw/fuji-backup · openfugaku/openfugaku-tools

## License

**PolyForm Noncommercial 1.0.0** (see [LICENSE](LICENSE)): **no commercial use** (including internal company use, AI training/evaluation/distillation). Free for personal, research and noncommercial use; redistributions must keep the same license. Commercial licensing available on request (dual licensing). Source-available, not OSI open source. Unofficial project, unaffiliated with FUJIFILM; use at your own risk.

**Commercial licensing**: [open an issue](https://github.com/ai-camera-assistant/fuji-ai-assistant/issues/new?template=commercial-license.md)
