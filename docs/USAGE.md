# 配置与故障排查

[返回首页](../README.md) · [English](USAGE.en.md)

## 多人游戏与女仆联动

- 需要同步玩家模型选择时，专用服务器和客户端都要安装本模组。
- **模型包自动下载**：客户端缺少某个玩家正在使用的模型，或本地版本与服务器不同（按文件内容比较）时，会从服务器自动下载该模型包，下载完成后自动转换，无需重进或手动复制。服务器与客户端都需要包含此功能的版本；一方为旧版本时不会下载，但模型选择照常同步。
  - 下载的文件保存在 `config/ysm_epicfight_compat/server_models/<服务器ID>/`，**不会写入或覆盖**客户端自己的 `config/yes_steve_model`；只在连接该服务器期间代替本地同名模型，离开后恢复使用本地文件。
  - 服务器 `auth` 目录中的模型默认不发送（见下方服务器配置 `shareAuthModels`）。
  - 无法自动获取的模型（服务器未安装本模组、服务器版本较旧、auth 模型、超过大小限制）会在客户端日志中各提示一次原因，此时仍可手动从服务器的 `config/yes_steve_model` 复制。
- 服务器未安装本模组时，客户端会在上报 Epic Fight 动画注册表前去掉本模组本地生成的动作轮模板，不会再因 `animation_unsync` 被踢出。
- 女仆联动处理的是女仆的 **YSM 模型**；TLM 自带 GEO 模型包由 EFTLM 模组处理。

## 常用配置

客户端配置文件：`config/ysm_epicfight_compat-client.toml`。

| 选项 | 默认值 | 用途 |
|---|---|---|
| `enableGpuRender` | `true` | 启用本模组 GPU 蒙皮。OpenYSM / 官方 YSM 使用此项；ModernYSM 使用自身 GPU 配置联动 |
| `lazyModelCacheSize` | `64` | 内存中保留的模型数，范围 8–512。降低可减少驻留资源，但切换模型时可能需要重新恢复资源 |
| `modelCacheMiB` | `512` | 驻留模型的估算内存上限，与模型数量限制同时生效 |
| `texturePipelineMiB` | `256` | 解码与等待上传的纹理内存预算 |
| `scriptAsyncEval` | `true` | 在后台计算非本地玩家的脚本动画 |
| `disableExtraPlayerInBattleMode` | `true` | 战斗模式中关闭 YSM 的额外玩家预览（纸娃娃），减少重复渲染 |
| `enableSecondaryMotion` | `true` | 启用头发、尾巴、裙摆等部件的二次运动 |
| `secondaryMotionGravityAcceleration` | `24.0` | 当前摆锤二次运动的向下加速度 |
| `downloadServerModels` | `true` | 允许从安装了本模组的服务器下载缺少或版本不同的模型包 |
| `maxDownloadedModelSizeMiB` | `128` | 客户端接受的单个模型包上限（MiB） |
| `extraWeaponLayerClasses` | 奇迹武器的手持物品图层 | 额外需要贴合 YSM 手部的 Epic Fight 武器图层类名（完整类名，父类可覆盖子类）。注册在原版手持物品图层下的图层与 EF 手持物品图层的子类会自动识别，无需列出 |

服务器（专用服务器或局域网房主）配置文件：`config/ysm_epicfight_compat-common.toml`，`[modelTransfer]` 段。

| 选项 | 默认值 | 用途 |
|---|---|---|
| `enabled` | `true` | 向客户端发送其缺少或版本不同的模型包 |
| `shareAuthModels` | `false` | 是否也发送 `auth` 目录中的模型。YSM 只对授权玩家下发并加密这类模型，本功能发送的是原文件，开启前请确认你有分发权 |
| `maxModelSizeMiB` | `64` | 发送的单个模型包上限（MiB） |
| `kibPerTickPerPlayer` | `128` | 每名玩家每 tick 的上传量（KiB），默认约 2.5 MiB/s |
| `maxConcurrentTransfers` | `3` | 同时载入内存待发送的模型包数量，超出的排队 |

ModernYSM 下，本模组 GPU 路径跟随其 `UseGpuRenderer` / `UseCompatibilityRenderer`；本模组的 `enableGpuRender` 不控制该分支，也不重复添加界面复选框。

旧版中未生效的粒子布料配置项 `secondaryMotionGravity`、`secondaryMotionMaxParticles`、`secondaryMotionIterations`、`secondaryMotionBodyRadius` 已移除。当前头发、尾巴和裙摆的二次运动都由骨段求解器处理；更多有效参数见源码 `config/YSMCompatConfig.java`。

如果某个模型的部件仍被误判为可摆动，可为该模型创建 `config/ysm_epicfight_compat/physics_overrides/<模型ID>.json`，例如：

```json
{ "rigid": ["SomeBone"], "limitDeg": { "Tail5": 8 } }
```

`rigid` 让指定骨骼完全跟随原有关节；`limitDeg` 限制指定骨骼的最大摆角。模型 ID 含 `/` 时，文件按同样的目录层级存放。贴头发片的自动固定规则无需此配置，但几何判定无法覆盖所有模型。

## 常见问题与限制

| 现象或场景 | 说明与检查方向 |
|---|---|
| 首次使用模型时短暂变成默认人形 | 后台转换尚未完成；后续使用优先恢复缓存 |
| 联机时看不到他人的模型 | 检查服务器是否安装本模组；客户端日志会写明缺失的模型 ID 以及无法自动下载的原因 |
| 进服提示 `animation_unsync` | 核对日志列出的动画 ID。本模组会过滤自己生成的动作轮模板。若仍出现这些模板，请附上客户端与服务端版本和相关日志。 |
| 升级依赖后重复渲染或换装失效 | 检查 YSM 分支和 Mixin 目标签名；方法未匹配时可能没有日志 |
| GPU 不可用 | 自动选择可用回退路径；GPU 直连需桌面 GL 4.3+ / GLES 3.1+，本模组 CPU 路径需 GL 3.3+ / GLES 3.0+ |
| 使用 Iris / Oculus 光影包 | GPU / CPU 直连让位光影计算路径；优化 Iris 路径默认开启，异常时可加 `-Dysm_ef_compat.disable_iris_compute_path=true` 回退 |
| 奔跑或下落时裙摆穿入腿部 | 默认使用单关节绑定。若模型作者提供了[本地权重和闭环配置](SKINNING.md)，核对模型版本及 `[skin]`、`[cloth]` 日志。物理覆盖只调整摆动。 |
| 头顶发片或尾巴脱离 | 1.10.0 增加贴头几何固定和连续尾巴关节归属修复；若特定模型仍异常，可用模型专属 `physics_overrides` 限制对应骨骼 |
| YSM 与 EF 同时加载时的旧版兼容性警告 | 本模组只拦截这条针对 Epic Fight 的提示；YSM 的其他加载警告仍正常显示 |
| 模型持续显示紫黑色 | 查看 `latest.log` 中的 `failed to decode`、`failed to upload` 和 `Failed to load texture`。rc.6 内嵌 WebP、AVIF 解码器，支持 BMP。保留出错文件和贴图名，参考[排查步骤](releases/1.11.0-rc.6.md) |
| 超大模型包被拒绝 | 源文件默认限 512 MiB；解压载荷受配置、JVM 堆与来源共同限制（本地包取 512 MiB 与堆 1/4 的较小者，服务器下载包再限 32× 压缩大小且最多 256 MiB）；调整方法见技术参考 |

Android ES 路径仍待真机验证。Iris 优化路径原有实机验证仅覆盖一台机器、一种光影、9 个模型，未覆盖超 1000 关节容量及描边 / GUI 通道。

需要诊断日志时，在 JVM 参数中加入 `-Dysm_ef_compat.diag=true`。完整调试参数、缓存规则、条件化变体限制及裙摆验证记录见[技术参考](technical-reference.md)。
