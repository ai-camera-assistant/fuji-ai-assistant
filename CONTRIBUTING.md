# Contributing / 参与贡献

欢迎一起把这个项目做大！无论是**机型适配、协议补齐、翻译、UI、AI prompt、修 bug** 都很有用。

## 最需要的帮助

1. **机型测试矩阵**：在其它富士机型（X-T4 / X-S20 / X-T30 II / X100V / X100VI / X-H2 …）上试连接，报告哪些能用、哪些属性码不同（见下表）。
2. **协议补齐**：USB 写入 C1–C7 槽位、写 live look（C0）、BLE 备份/恢复（参考 NOTICE.md 里的文档）。
3. **翻译**：README 已有中文 / English / 日本語 / 한국어 / 繁體中文，还可以加更多语言，或把 app 内文案做多语言。
4. **AI prompt 调优**：不同场景下的 prompt、manual_hints 质量。

## 机型测试记录表（请提 issue 或 PR 填写）

| 机型 | 固件 | 连接 | 实时取景 | 拍照 | 参数 | 相册 | 备注 |
|---|---|---|---|---|---|---|---|
| X-T5 | 4.31 | ✅ | ✅ | ✅ | ✅ | ✅ | 已验证 |

## 提 Issue

- **Bug**：请写清 机型 / 固件 / 手机型号 + Android 版本 / 操作步骤 / 现象（能带日志或截图更好）
- **机型适配**：用上面的表格格式
- 请勿在 issue / 代码里粘贴：热点密码、API Key、序列号等敏感信息

## 提 PR

- 小而聚焦的改动最好；说明「改了什么 / 为什么 / 在哪台机器上测过」
- 不要提交 `.keystore`、`local.properties`、构建产物（见 `.gitignore`）
- 代码风格跟随现有文件（Java 8 语法，无 Gradle，`build.sh` 构建）
- 提交即表示同意按 PolyForm Noncommercial 1.0.0 授权（见 LICENSE；禁止商业用途）

## 本地构建

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_SDK=/path/to/android-sdk
bash build.sh          # → out/fuji-app.apk
```

## 安全 / 合规

- 本项目是非官方互操作性研究，与 FUJIFILM 无关
- 不要在代码里硬编码个人凭据（热点 SSID/密码已改为用户输入 + BLE 自动读）
