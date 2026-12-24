# legacy / pc-web — 最早的 PC 端 Web 版（留档）

这是项目第一阶段的控制台：跑在 **WSL / Windows 电脑**上的 Python HTTP 服务 + 浏览器界面。
它证明了整条链路可行（BLE 触发 → 连热点 → PTP/IP → 实时取景 / 参数 / 相册 / AI），
后来才移植进手机（先是 WebView 壳，再是现在的原生 app）。

> 只作历史参考，**不再维护**。日常使用请用 `app/` 里的 Android 版。

## 文件

| 文件 | 作用 |
|---|---|
| `fuji_wifi2.py` | PTP/IP 协议核心（握手、帧、事件、相册） |
| `fuji_live_server.py` | 实时取景 + 参数 + AI 调参，`:8091`（MJPEG、/api/*） |
| `fuji_album_server.py` | 相册列表 / 缩略图 / 下载 |
| `fuji_server.py` | 统一入口 `:8090` |

## 环境变量

- `FUJI_SSID` — 相机热点 SSID（必须设置；原版是写死的，开源前已移除）
- 热点密码：原版由 Windows 已保存的 WLAN 配置文件负责（`netsh wlan connect name=...`），
  脚本里不保存密码
- AI 的 Base URL / Model / API Key 在网页 `AI 设置` 里填

## 运行

```bash
export FUJI_SSID='FUJIFILM-X-T5-XXXX'
python3 fuji_server.py     # 用浏览器打开 http://127.0.0.1:8090
```

依赖：Python 3（WSL 或 Windows）+ Pillow；Windows 侧用到 `powershell.exe` / `netsh`。
