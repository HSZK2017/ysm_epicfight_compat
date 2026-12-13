# YSM Epic Fight Compat

简体中文 · [English](README.en.md) · [下载稳定版](https://github.com/HSZK2017/ysm_epicfight_compat/releases/latest) · [版本记录](CHANGELOG.md)

让 **Yes Steve Model（YSM）角色在 Epic Fight 战斗模式下使用战斗动画**。退出战斗模式后，模型恢复由 YSM 渲染。

## 安装

适用于 **Minecraft 1.20.1 · Forge 47.x · Java 17**。请先安装 [Epic Fight](https://modrinth.com/mod/epic-fight/version/20.14.17-mc1.20.1-forge) 和[官方 YSM](https://modrinth.com/mod/yes-steve-model/version/Zqooxsd2) 或兼容分支。

| 组件 | 选择版本 |
| --- | --- |
| Epic Fight | 推荐 20.14.17，声明范围 `[20.14.17,20.15)` |
| YSM | 官方 2.6.5、OpenYSM、ModernYSM 三选一，声明范围 `[2.6,2.7)` |
| 女仆联动 | 可选，另需 Touhou Little Maid、EFTLM 和 Avalon，见[依赖与版本](docs/DEPENDENCIES.md) |

1. 打开 [GitHub Releases](https://github.com/HSZK2017/ysm_epicfight_compat/releases/latest)，在 **Assets** 中只下载文件名以 **`-all.jar`** 结尾的安装包。
2. 将它放入游戏实例的 `mods/` 目录。升级时移出旧版兼容包，避免同时加载两份。源码压缩包和校验文件都不用放入 `mods/`。
3. 在 YSM 中选择模型，再切换到 Epic Fight 战斗模式。首次使用会在后台转换模型，期间可能短暂显示默认人形。

**多人游戏**需要客户端和服务器都安装支持同步的版本，才能自动下载缺失或版本不同的模型。下载内容保存在 `config/ysm_epicfight_compat/server_models/`，不会覆盖自己的 YSM 模型。服务器默认不分享授权模型。

## 当前开发版本

**1.11.0-rc.6** 为未发布的候选版，修复部分 WebP、AVIF、BMP 和旧版 RGBA 贴图变紫黑的问题，保留多层裙摆碰撞。[安装与验证](docs/releases/1.11.0-rc.6.md) · [权重配置格式](docs/SKINNING.md)

**已知限制**　整圈裙摆需要与模型匹配的本地配置。未配置的模型沿用原有绑定和骨链模拟。大幅抬腿或下落时仍可能出现穿模和拉伸。日常游玩请使用上方稳定版。

## 文档

| 要做什么 | 从这里开始 |
| --- | --- |
| 排查模型、贴图、换装或光影问题 | [配置与故障排查](docs/USAGE.md) |
| 查旧版下载、升级记录和已知问题 | [发布历史](CHANGELOG.md) · [反馈问题](https://github.com/HSZK2017/ysm_epicfight_compat/issues) |
| 编译或修改代码 | [开发指南](docs/DEVELOPMENT.md) · [架构](docs/ARCHITECTURE.md) · [技术参考](docs/technical-reference.md) |
| 验证并发布版本 | [测试指南](docs/TESTING.md) · [修复审计](review/repair-effect-audit-2026-12-12.md) · [发布流程](docs/RELEASING.md) |

项目代码使用 [MIT 许可证](LICENSE)。第三方模组和模型遵循各自的授权条款。
