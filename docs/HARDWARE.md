# 硬件形态设想 — 买回家、按机型下载固件的 AI 相机助手盒

> 想法：一个挂在相机上的小盒子，出厂带通用固件；用户买回家后，**在 app 里选自己的相机型号 → 下载对应机型的固件/适配包** → 就能用 AI 相机助手。

## 已有产品（参考）

| 产品 | 形态 | 能力 |
|---|---|---|
| [CamRanger 2](https://camranger.com/) | 热靴/1/4" 螺口小盒 + 手机/电脑 app | WiFi 图传、遥控、包围曝光、live view（**无 AI**） |
| [Arsenal 2](https://witharsenal.com/) | 热靴小盒 + 手机 app | "Intelligent camera assistant"：自动参数/延时/堆栈等（**带 AI 味道**） |
| [Foolography Unleashed](https://www.foolography.com/) | 侧面 BLE 小配件 | 蓝牙 GPS/geotag、快门 |

→ 这个品类**存在且有人在做**，但没看到「开源 + 按机型下载固件/适配包 + 用户自带模型 key」的玩法。

## 两种技术路线

### A. 配件型（最现实）— 盒子负责连接，AI 在手机

```
相机 ──BLE/WiFi──> 小盒子(ESP32-S3) ──BLE/WiFi──> 手机 app（AI、UI）
```

- 盒子：ESP32-S3（BLE + WiFi + USB，¥15–30），代码用 ESP-IDF / Arduino。
- 干的活：BLE 触发相机热点、给手机转发 PTP/IP（或做 WiFi AP 中继）、读电池/状态。
- AI / 界面还在手机 app 里（就是现在这个 Android app）。
- 优点：便宜、省电、小；缺点：还是得带手机。

### B. 独立型 — 盒子自己算/联网

```
相机 ──WiFi──> Linux 小盒子（跑我们的协议栈）──> 云端大模型 / 本地小模型
                    └── 小屏/LED 显示建议
```

- 板子：Luckfox Pico / Milk-V Duo（RV1106，约 ¥100，带 NPU）/ 树莓派 Zero 2W / RK3566 板。
- 直接跑我们已写好的协议逻辑（Python 版在 `legacy/pc-web/`，可移植到 Linux）。
- AI：要么 4G/WiFi 连云端（用户自带 key），要么本地跑小 VLM（Qwen2-VL-2B 量化，2–4GB 内存起步 —— 便宜板跑不动，需要 ¥300 以上档）。
- 优点：**完全脱离手机**；缺点：成本/功耗/体积上升。

### C. 相机内置

需要厂商配合（Sony 有 Camera Remote SDK、Canon 有 CCAPI；Fujifilm 没有公开 SDK）。
目前只能作为长期目标/厂商合作方向，个人做不了。

## 「按机型下载固件」怎么做

1. 固件分两层：**通用核心**（BLE/WiFi/PTP 栈 + AI 调度）+ **机型适配包**（就是 `device-profiles` 里的 JSON：属性码、范围、步进 op、坑）
2. 用户第一次用：app 里选型号 → 下载/更新适配包（OTA）→ 存到设备里
3. 适配包可由社区提交（`device-profiles` 仓库），不用刷整机固件
4. 没有适配包的机型：走通用流程 + 手动提示

## 路线建议

1. **先用开发板验证**：ESP32-S3 或 Luckfox/RPi 上把「BLE 触发 + PTP/IP + 拍一张」跑通（协议逻辑现成）
2. 固件开源（与主仓库同许可）；硬件设计（PCB/外壳）开 CAD
3. 先做 A 路线（便宜、快），A 跑通了再做 B
4. 适配包沿用 `device-profiles` 的 schema

## 风险

- 富士等厂商没有官方 API，协议随时可能因固件更新变化（适配包要跟着更新）
- 无线认证（CE/FCC/SRRC）和电池运输成本
- 售后/良率/库存是硬件生意的固定成本 — 比软件重得多
