# NOTICE — 第三方引用

本项目的协议实现参考了以下项目的**文档与逆向成果**（facts / 协议知识），
代码为独立编写，未复制上述项目的源码。各项目的许可证与作者如下：

| 项目 | 作者 | 许可证 | 用途 |
|---|---|---|---|
| [zgrimz/fujifilm-ptp-reference](https://github.com/zgrimz/fujifilm-ptp-reference) | zgrimz | 见仓库 | 富士 USB PTP 参考：C1–C7 槽位、RAW 转换、JPEG 配方读取 |
| [maam00/fujikit](https://github.com/maam00/fujikit) | maam00 | 见仓库 | `FUJIFILM-PROTOCOL.md`、`SETTINGS-FILE-MAP.md`（BLE 备份/恢复、设置文件字段映射） |
| [petabyt/libfuji](https://github.com/petabyt/libfuji) | Daniel Cook (petabyt) | MIT | PTP/IP init 包格式、BLE 配对/触发流程 |
| [gkoh/furble](https://github.com/gkoh/furble) | gkoh | MIT | 富士 BLE 配对流程（libfuji BLE 部分的上游） |
| [ILFforever/fujifilm-ptp-recipes](https://github.com/ILFforever/fujifilm-ptp-recipes) | ILFforever | 见仓库 | C1–C7 / C0 逆向文档 |
| [KyleOndy/dotfiles](https://github.com/KyleOndy/dotfiles)（helios） | KyleOndy | MIT | `FUJI_BLOB_FORMAT.md`，X-T5 备份文件格式 |
| [exiftool](https://exiftool.org/) | Phil Harvey | Artistic License / GPL | `FujiFilm.pm` 中的 FujiFilm MakerNote 标签号与取值表 |
| [vekaev/fuji-recipes](https://github.com/vekaev/fuji-recipes) | vekaev | 见仓库 | 仅参考（未用代码） |
| [ashlaidlaw/fuji-backup](https://github.com/ashlaidlaw/fuji-backup) | ashlaidlaw | 见仓库 | 仅参考（未用代码） |
| [openfugaku/openfugaku-tools](https://github.com/openfugaku/openfugaku-tools) | openfugaku | 见仓库 | 仅参考（未用代码） |

FUJIFILM、X-T5、XApp 等为 FUJIFILM Corporation 的商标。本项目与 FUJIFILM 无任何关联。

## 开发工具 / Development tools

本项目的代码、文档与逆向分析过程，主要由 **AI 编程助手** 协助完成：

- **[Hermes Agent](https://github.com/NousResearch/hermes-agent)**（Nous Research）— agent 框架：工具调用、终端/浏览/文件编辑
- **[DeepSeek](https://www.deepseek.com/)** 模型 — 主力推理/编码模型（DeepSeek 系列）

（它们不是本项目的作者或贡献者，仅作为开发工具使用；所有代码与文档经人工审阅。）

