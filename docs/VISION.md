# 愿景 / Vision — AI 相机助手开放计划

> 目标：**让任何一台相机都能被 AI 读懂、调好**。让每个人都能用上"会看画面、会调参数"的相机助手。

## 想法

这个仓库是从「富士 X-T5 + Android」长出来的。但真正的目标不是只服务一台相机：

1. **人人都能提交自己的 AI 相机项目**（不限品牌/机型/平台）
2. 逐步覆盖**所有品牌、所有型号**
3. 最终做一个**可以直接配套相机、甚至内置于相机固件**的 AI 相机助手
   - **外置硬件**：一个挂在相机上的小盒子，用户选机型 → **下载对应固件/适配包** → 一个硬件适配所有相机（详见 [HARDWARE.md](HARDWARE.md)）

## 分层架构（建议）

```
┌─────────────────────────────────────────────┐
│  终端层  Android / iOS / 桌面 / 相机固件      │
├─────────────────────────────────────────────┤
│  AI 层  看画面 → 建议参数 → 场景预设 → 配方    │
│         手动项提示（写不进的画质参数）         │
├─────────────────────────────────────────────┤
│  适配层  品牌/机型差异：属性码、范围、拨盘语义  │
├─────────────────────────────────────────────┤
│  协议层  BLE 触发 / WiFi PTP-IP / USB PTP     │
│         品牌私有协议（Sony SDIO、Canon CCAPI） │
└─────────────────────────────────────────────┘
```

- **协议层**是公用的（很多已经有人逆向：libgphoto2、libfuji、sony-camera-protocol…）
- **适配层**按品牌/机型分（一台相机的属性码表 = 一份 JSON/文档，可以社区一起填）
- **AI 层**可复用：同一个「看画面 → 给参数」引擎，可接任意 OpenAI 兼容模型
- **终端层**各平台各自实现，共享同一套协议/适配数据

## 当前状态

- ✅ Fujifilm X-T5（Android 独立 app）—— 本仓库
- 其它品牌：**还没有**（只有别人的独立项目，见下）

## 相关项目 / Related projects

> 更全的导航仓库：[awesome-ai-camera](https://github.com/ai-camera-assistant/awesome-ai-camera) · 机型适配表（一台相机一份 JSON）：[device-profiles](https://github.com/ai-camera-assistant/device-profiles)

| 项目 | 品牌 | 平台 | 说明 |
|---|---|---|---|
| [sarnau/sony-camera-protocol](https://github.com/sarnau/sony-camera-protocol) | Sony | PC (Python) | 逆向协议文档 + 客户端（BLE 触发、读 SSID、PTP/IP、RAW 下载） |
| [Knallli/alpha2go](https://github.com/Knallli/alpha2go) | Sony | Go 库 | PTP/IP 遥控：参数、live view、录制、下载、备份恢复、LUT |
| [js051/open-eos-control](https://github.com/js051/open-eos-control) | Canon | PC/iOS/Android | EOS 控制（CCAPI / USB PTP） |
| [evoth/cb-control](https://github.com/evoth/cb-control) | 多品牌 | C++ | 相机发现与控制框架 |
| [libgphoto2](https://github.com/gphoto/libgphoto2) | 几乎所有品牌 | C | 老牌相机控制库 |
| [gkoh/furble](https://github.com/gkoh/furble) | Fujifilm | 硬件 BLE 遥控 | M5StickC 遥控器（libfuji BLE 的上游） |
| [terraseraph/nikon-remote](https://github.com/terraseraph/nikon-remote) | Nikon | Windows / 浏览器 | USB 遥控 + **AI shot assist**（看 live view 调参数）+ 语音/手势 |
| [darkgrade/darkgrade](https://github.com/darkgrade/darkgrade) | Sony/Canon/Nikon | 桌面 | 控制 + **MCP**（AI agent 控相机） |
| [jackulau/camctl](https://github.com/jackulau/camctl) | Sony（多品牌待测） | CLI + MCP | 参数、拍摄、live view、卡备份 |
| [Tauber01/ZENCHE](https://github.com/Tauber01/ZENCHE) | Nikon/Sony/Canon | 跨平台 | 控制 + AI 修图工作台 |
| [maam00/fujikit](https://github.com/maam00/fujikit) | Fujifilm | Swift | C1–C7 槽位读写、BLE 备份、协议文档 |
| [ILFforever/fujifilm-ptp-recipes](https://github.com/ILFforever/fujifilm-ptp-recipes) | Fujifilm | 文档 | 槽位 / C0 live look 逆向 |

## 怎么一起做

- **给你的机型写适配**：把属性码/范围/语义整理成一份文档（可以照 `docs/PITFALLS.md` 的格式）
- **加一个终端**：iOS / 桌面 / 固件…
- **优化 AI 层**：prompt、场景预设、手动项建议质量、配方库
- **补协议**：USB 写槽位、备份恢复、写 live look…
- 在 [Issues](https://github.com/ai-camera-assistant/fuji-ai-assistant/issues) 或 [Discussions](https://github.com/ai-camera-assistant/fuji-ai-assistant/discussions) 里认领

## 许可

本仓库采用 **PolyForm Noncommercial 1.0.0**（禁止商用，商用需作者授权）。如果你要加自己的品牌适配/终端，可以继续用这个许可，或由你自己决定（在文件头注明即可）。
