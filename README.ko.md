# Fujifilm X-T5 AI 사진 도우미 (독립형 Android 앱)

> **비공식 프로젝트입니다.** FUJIFILM과 무관하며 승인받지 않았습니다. Fujifilm X-T5(펌웨어 4.31)에서만 검증했습니다.
> [中文](README.md) · [English](README.en.md) · [日本語](README.ja.md) · **한국어** · [繁體中文](README.zh-TW.md)

휴대폰만으로 동작하는 후지필름 리모트 컨트롤 + AI 보정 앱: **BLE 로 카메라 핫스팟 트리거 → WiFi PTP/IP 연결 → 라이브뷰 / 촬영 / 파라미터 제어 / 앨범 / AI 원탭 보정**. PC 불필요, 공식 XApp 불필요, WebView 없는 네이티브 Android UI.

## 기능

- 카메라 연결(BLE 트리거 + WPA2 핫스팟 + PTP/IP), 상태 표시줄에 단계별 진행/예상 시간 표시
- 라이브뷰(640×480 JPEG 스트림) + 셔터
- 파라미터 제어: 셔터 / 조리개 / 노출 보정(`902C/902D/902E`), ISO, 필름 시뮬레이션, 화이트 밸런스
- **기준 설정**: 연결 시 고정 기준(1/125 · f/5.6 · ISO Auto · EC 0 · WB Auto · Provia)으로 자동 설정, 항목별 ✓/✗ 및 다이얼 안내
- **AI 원탭 보정**: 라이브뷰 / 카메라 원본 / 휴대폰 사진을 OpenAI 호환 API(Base URL / Key / Model 사용자 입력)로 보내고 제안 파라미터를 카메라에 기록
- **휴대폰 카메라로 촬영**: 시스템 카메라로 현장 촬영 → AI가 카메라 설정 제안
- **카메라 앨범**: 썸네일 목록, 원본 다운로드
- **고급 섹션**: JPEG의 Fuji MakerNote에서 화질 설정(그레인, 컬러 크롬, FX 블루, 하이라이트/섀도, 컬러, 샤프니스, 고감도 NR, 클래리티, 동적 범위, 렌즈 최적화, 셔터 타입, 손떨림 보정, WB 시프트, D 레인지 우선순위)을 파싱해 AI 프롬프트에 전달
- 위치 기반 환경 정보(날씨 / 일출·일몰 / 태양 고도)
- **SSID/비밀번호는 BLE에서 자동으로 읽음**(코드에 하드코딩 없음)

## 알려진 제한

- X-T5 / 펌웨어 4.31에서만 검증
- WiFi 리모트 세션에서는 화질 항목을 읽거나 쓸 수 없음(EXIF로 읽고 수동 변경 제안)
- `500e`(노출 모드)는 즉시 갱신되지 않음: 셔터 다이얼을 A로 돌린 뒤 셔터를 한 번 눌러야 함
- 카메라에서 최초 1회 페어링 등록(`MENU → 네트워크/USB 설정 → Bluetooth/스마트폰 설정 → 페어링 등록`)
- Android 8.0 이상(minSdk 26), target 34

## 설정

**「连接设置」(연결 설정)**: SSID와 비밀번호는 비워 둘 수 있음(BLE 자동 읽기), BLE 이름 기본값 `fujiapp`.
AI: **「AI 设置」(AI 설정)** → Base URL / Model / API Key(기기 로컬 SharedPreferences에만 저장, Android Keystore AES-256-GCM 암호화. `allowBackup="false"`라 클라우드 백업 안 됨. https Base URL 권장, http는 로컬 모델 전용이며 Key가 평문 전송됨).

## 빌드

```bash
# JDK 17 + Android SDK (build-tools 34 + platform android-34)
export JAVA_HOME=/path/to/jdk-17
export ANDROID_SDK=/path/to/android-sdk
bash build.sh          # → out/fuji-app.apk
```

## 크레딧

[NOTICE.md](NOTICE.md) 참고. 다음 프로젝트의 프로토콜 문서/리버스 엔지니어링 결과를 이용:
zgrimz/fujifilm-ptp-reference · maam00/fujikit · petabyt/libfuji (MIT) · gkoh/furble (MIT) · ILFforever/fujifilm-ptp-recipes · KyleOndy/dotfiles (helios) · exiftool (FujiFilm.pm) · vekaev/fuji-recipes · ashlaidlaw/fuji-backup · openfugaku/openfugaku-tools

## 라이선스

**PolyForm Noncommercial 1.0.0**([LICENSE](LICENSE)): **상업적 사용 금지**(사내 사용, AI 학습/평가/증류 포함). 개인·연구·비상업 용도는 무료, 재배포 시 동일 라이선스 유지. 상업적 사용은 저자에게 문의(듀얼 라이선스). source-available(OSI 오픈소스 아님). 비공식 프로젝트이며 FUJIFILM과 무관합니다. 사용 시 책임은 사용자에게 있습니다.

**상업 라이선스 문의**: [이슈 열기](https://github.com/ai-camera-assistant/fuji-ai-assistant/issues/new?template=commercial-license.md)
