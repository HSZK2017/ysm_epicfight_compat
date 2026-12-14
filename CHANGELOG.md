# 更新日志 / Changelog

[首页](README.md) · [English](README.en.md) · [稳定版下载 / Latest stable](https://github.com/HSZK2017/ysm_epicfight_compat/releases/latest) · [发布流程 / Release checklist](docs/RELEASING.md)

## [V1.11.0-rc.7](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.11.0-rc.7) · 公开测试版 / Pre-release · 2026-12-14

修复目录模型同名贴图覆盖、大小写资源冲突和缓存恢复后默认皮肤不一致。损坏贴图会记录警告并撤下旧图。物理日志区分绑定与姿势下的力臂，启动和发布检查增加失败对照。[安装、验证与限制](docs/releases/1.11.0-rc.7.md)

Preserves folder skin identities and defaults across reloads, removes stale pack images after failed replacements, separates posed and bind lengths in diagnostics, and rejects startup warning screens and stale fork evidence.

<details>
<summary>1.11.0 开发记录 · rc.1 – rc.6 / Development builds</summary>

以下六个版本未单独发布，改动已随 rc.7 首次公开测试。The six builds below were first distributed together in rc.7.

### 1.11.0-rc.6

补齐官方 YSM 环境下的 WebP 和 AVIF 解码，支持 BMP，修复旧版 RGBA 被误判为压缩图片和部分多皮肤模型选错贴图的问题。[实机记录及排查步骤](docs/releases/1.11.0-rc.6.md)

Adds bundled WebP and AVIF readers and BMP support. Corrects legacy raw pixel detection and filename matching for folder skins.

### 1.11.0-rc.5

主裙完成身体碰撞后，按层序推开可见的外层布料。版本 2 配置自动启用单层围裙碰撞，版本 3 可指定多层顺序和间距。激烈动作仍会压缩、拉伸围裙。[安装、实机对照与限制](docs/releases/1.11.0-rc.5.md)

Visible layers now clear the solved skirt and preceding layers. Existing version 2 profiles work with one overlay layer. Version 3 supports explicit layer order and clearance. Folds can still distort the fabric.

### 1.11.0-rc.4

本地配置版本 2 可将围裙等外层的顶点绑定到下方裙片。原版本 1 配置保持可用。高抬腿时仍可能发生层间穿透。[安装与实机记录](docs/releases/1.11.0-rc.4.md)

Version 2 profiles can attach additional fabric layers to the connected grid. Version 1 remains supported. High leg lifts can still cause clipping.

### 1.11.0-rc.3

修复玩家重生后战斗模式可能一直沿用旧模型的问题。闭环裙摆增加有位移上限的长边碰撞修正。实机跑跳仍可能局部穿模。[复现与验证](docs/releases/1.11.0-rc.3.md)

On rejoining a level, the server replays the current model selection to an already connected player. Skirt edges receive a bounded contact correction. Some clipping remains during movement.

### 1.11.0-rc.2

支持按模型加载本地权重、校准绑定转轴和闭环裙摆物理。直接 GPU 路径支持每个顶点最多四个关节。新增真实动作回放、接缝和失效检测。[候选版说明](docs/releases/1.11.0-rc.2.md)

Local profiles can supply up to four influences, calibrated pivots and a connected skirt. The direct GPU path accepts painted vertices. New tests cover clip sampling, seam propagation and failed publication.

### 1.11.0-rc.1

本次包括战斗模式自定义、武器图层、残影显隐、二次运动、渲染状态、资源回收和模型传输改进。部分模型的裙摆仍可能穿模。具体范围见[候选版说明](docs/releases/1.11.0-rc.1.md)和[修复审计](review/repair-effect-audit-2026-12-12.md)。

Changes cover customization, held-item layers, afterimages, secondary motion, render state, resource management and transfers. Some skirts can still clip. See the [candidate notes](docs/releases/1.11.0-rc.1.md).

</details>

## GitHub 发布记录 / Published releases

日期按 GitHub 发布时间换算为北京时间。点击版本号查看下载与回退说明。只安装 `-all.jar`，用同页的 `SHA256SUMS.txt` 核对文件。V1.10.0 及更早版本保留了原始普通 JAR，校验文件于 2026-12-14 按原附件补算。

Dates are in UTC+8. Install only the `-all.jar` and check it against the matching `SHA256SUMS.txt`. Through V1.10.0 the thin JAR remains archived alongside the bundled JAR. Checksums for those releases were calculated from the original files on 2026-12-14.

| 版本 / Release | 日期 / Date | 主要变化 / Highlights |
| --- | --- | --- |
| [V1.11.0-rc.7](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.11.0-rc.7) | 2026-12-14 | **测试版 / Pre-release** · 贴图、权重与多层裙摆 / Textures, weights and layered cloth |
| [V1.10.3](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.10.3) | 2026-10-17 | 联机模型下载、注册表校验、环境诊断 / Model sync, registry checks and diagnostics |
| [V1.10.2](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.10.2) | 2026-10-13 | 武器定位、动作轮与自定义 / Held items, wheel poses and customization |
| [V1.10.1](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.10.1) | 2026-10-10 | 实体物理隔离、缓存与构建检查 / Entity isolation, caches and CI |
| [V1.10.0](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.10.0) | 2026-10-09 | 二次运动与部件显隐 / Secondary motion and visibility |
| [V1.9.0](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.9.0) | 2026-09-07 | Molang、资源校验与渲染修复 / Molang, resource checks and rendering |
| [V1.8.0](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.8.0) | 2026-08-24 | 模型库重构和关键帧读取 / Library refactor and keyframes |
| [V1.7.0](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.7.0) | 2026-08-20 | Real Camera 支持 / Real Camera support |
| [V1.6.2](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.6.2) | 2026-08-19 | 光影兼容 / Shader compatibility |
| [V1.6.1](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.6.1) | 2026-08-18 | 动画与部件开关 / Animations and part toggles |
| [V1.6.0](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.6.0) | 2026-08-18 | 初步支持动作轮 / Initial wheel support |
| [V1.5.2](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.5.2) | 2026-08-17 | 贴图格式与多模型加载 / Textures and multi-model loading |
| [V1.5.1](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.5.1) | 2026-08-14 | CPU 蒙皮与渲染修复 / CPU skinning and rendering |
| [V1.5.0](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.5.0) | 2026-08-10 | GPU 蒙皮与 Molang / GPU skinning and Molang |
| [V1.4.0](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.4.0) | 2026-08-05 | OpenYSM 优化 / OpenYSM optimizations |
| [V1.3.0](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.3.0) | 2026-08-04 | 多人游戏 / Multiplayer |
| [V1.2.1](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.2.1) | 2026-08-04 | 武器渲染 / Held items |
| [V1.2.0](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.2.0) | 2026-08-04 | 着色器渲染 / Shader rendering |
| [V1.1.0](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.1.0) | 2026-08-01 | 女仆模型联动 / Maid integration |
| [V1.0.5](https://github.com/HSZK2017/ysm_epicfight_compat/releases/tag/V1.0.5) | 2026-07-31 | 基础兼容 / Initial compatibility |

<details>
<summary>在 Windows 上核对下载文件 / Verify a download on Windows</summary>

把本版的 `-all.jar` 和 `SHA256SUMS.txt` 保存到同一个空文件夹。在该文件夹打开 PowerShell，执行下面的命令。找到校验文件中同名的那一行，确认 64 位散列一致。若不一致，请重新下载并暂停安装。

Save the bundled JAR and its checksum file in a new folder. Run this command there and compare the hash with the matching filename in `SHA256SUMS.txt`. If they differ, download the files again before installing.

```powershell
Get-FileHash -Algorithm SHA256 -Path .\*-all.jar | Select-Object -ExpandProperty Hash
Get-Content -LiteralPath .\SHA256SUMS.txt
```

</details>

## 历史差异 / Historical notes

- V1.0.0 只有[标签](https://github.com/HSZK2017/ysm_epicfight_compat/tree/V1.0.0)，与 V1.0.5 指向同一提交。V1.0.5 附件文件名和内部版本均为 1.0.0，早期说明中同时安装两个 JAR 的建议已过时。V1.1.0 发布包文件名和内部版本均为 1.1.0，但标签源码的 [Gradle 版本](https://github.com/HSZK2017/ysm_epicfight_compat/blob/V1.1.0/gradle.properties) 和 [模组元数据](https://github.com/HSZK2017/ysm_epicfight_compat/blob/V1.1.0/src/main/resources/META-INF/mods.toml) 仍为 1.0.0。保留原始附件和标签。
- 旧日志中的 [1.8.1](https://github.com/HSZK2017/ysm_epicfight_compat/commit/c9c14c7ac6e35ad28175ca47c70da0c70b5eda1b) 是开发提交，没有同名 GitHub Release 或标签。V1.7.0 的原始发布说明为空，已按[该标签的相机联动代码](https://github.com/HSZK2017/ysm_epicfight_compat/blob/V1.7.0/src/main/java/com/ysmef/compat/realcamera/YsmRealCameraBridge.java)补录功能和限制。
- V1.0.0 is a tag only. V1.0.5 ships a 1.0.0 JAR. The V1.1.0 JAR identifies itself as 1.1.0 although its tagged source still says 1.0.0. Version 1.8.1 was a development commit. The missing V1.7.0 notes were reconstructed from its Real Camera integration.

<details>
<summary>按开发阶段保留的旧版说明 / Archived development notes</summary>

以下内容保留当时的功能描述。正式发布时间以表格为准。后续[修复审计](review/repair-effect-audit-2026-12-12.md)发现部分旧记录高估了修复范围，例如 V1.10.0 的残影显隐。

### v1.10.3 — 2026-10-17

- 启动时检测运行环境：识别安卓启动器（Pojav/FCL/Zalith 等）、32 位 JVM、过低的内存上限，以及 GLES 版本不足、gl4es/ANGLE/Zink 转换层和软件渲染器等不满足运行要求的情况，并在日志中打印警告；可用 `-Dysm_ef_compat.disable_env_check` 关闭。
- 修复服务器未安装本模组时，客户端本地生成的动作轮模板触发 Epic Fight 动画注册表校验而被踢出（`animation_unsync`）的问题：客户端上报前即去除这些模板。
- 客户端缺少或与服务器版本不同的 YSM 模型包，现在会从安装了本模组的服务器自动下载并转换，不再需要手动复制服务器的 `config` 文件夹。下载内容存放于 `config/ysm_epicfight_compat/server_models/`，不修改客户端自己的 YSM 模型目录；auth 模型默认不发送。
- 无法获取的模型会在日志中逐个提示缺失原因，不再静默显示为 EF 默认模型。
- Fixed players being kicked with `animation_unsync` on servers without this mod: the client now removes its locally generated wheel templates from the registry list before reporting it.
- YSM model packages a client lacks, or holds in a different version, are now downloaded automatically from servers running this mod, replacing the manual copying of the server's config folders. Downloads live in `config/ysm_epicfight_compat/server_models/` and never modify the client's own YSM folder; auth models are not sent by default.
- Models that cannot be obtained are now named in the log with the reason, instead of silently rendering as the Epic Fight default model.
- Startup environment check: detects Android launchers (Pojav/FCL/Zalith etc.), 32-bit JVMs, low heap limits, insufficient GLES versions, gl4es/ANGLE/Zink translation layers and software rasterizers, and logs warnings when the environment may not meet the mod's requirements; disable with `-Dysm_ef_compat.disable_env_check`.

### v1.10.2 — 2026-10-13

- 武器随当前 YSM 模型的手部位置移动；支持重新读取骨架矩阵的 Epic Fight 附属武器及其刀鞘等附属骨骼。
- 修复部分动作轮动画姿势丢失或模型压扁的问题，并保留战斗模式下的模型部件、表情等自定义状态。
- Held weapons follow the selected YSM model's hands, including addon meshes that reread the armature and their attached weapon bones.
- Fixed wheel animations that lost their pose or flattened the model, and preserved model-part and expression choices in combat mode.

### v1.10.1 — 2026-10-10

- 修复可选真实模型测试的 Gradle 系统属性转发，提供安装目录参数时不再误跳过。
- 构建改用环境中的 JDK 17；新增每次推送与拉取请求的构建、测试及发行 JAR 校验。
- 物理模拟状态按实体隔离，并在实体或世界失效时清理，避免多个实例共享运动状态。
- 头部接触判定与物理部件构建解耦；移除未接入渲染的旧布料求解器及无效配置。
- 补充缓存完整性与资源延迟释放回归测试；私有模型样本移出当前仓库版本控制。
- Fixed Gradle system-property forwarding for optional real-model tests so a supplied install path enables them.
- Builds now use the configured JDK 17; CI checks the build, tests, and release JAR on every push and pull request.
- Physics state is isolated per entity and cleaned up when the entity or world becomes invalid.
- Head-contact classification is decoupled from physics-part construction; the unused cloth solver and inactive settings were removed.
- Added cache-integrity and delayed-release regression tests; private model fixtures were removed from current Git tracking.

### v1.10.0 — 2026-10-09

- 阎魔刀等闪避残影保留创建瞬间的部件可见状态，不再显示所有条件形态。
- 修复尾尖与尾根分离；改善裙片联动与头顶发片的几何接触约束。
- 加载本模组时拦截 YSM 针对 Epic Fight 的旧版兼容警告。
- 已知限制：EF 大幅前倾和迈步时仍可能出现局部裙摆穿模；可通过模型专属物理覆盖配置调整。
- Dodge afterimages retain the part visibility captured at creation.
- Tail binding, skirt coupling, and geometric head-hair contact constraints were improved.
- The obsolete YSM warning about Epic Fight is suppressed when this bridge is loaded.
- Known limit: extreme Epic Fight running poses can still cause local skirt clipping; per-model physics overrides remain available.

### v1.9.0 — 2026-09-07

- 收紧 Molang 函数参数检查，修复部分表达式求值问题。
- 加固模型路径与资源读取限制，改进切换世界时的异步任务及资源清理。
- 修复渲染状态恢复问题，并完善模型转换、纹理与动作轮映射处理。
- Tightened Molang argument validation and fixed expression evaluation cases.
- Added model path and resource limits, and improved asynchronous cleanup across world changes.
- Fixed render-state restoration and refined model conversion, texture handling, and animation-wheel mappings.

### 1.8.1 · 开发提交 / Development commit

- 修复联机时生成的动作轮模板触发 EF 动画注册校验，导致断线的问题。
- 修正内嵌依赖的重映射打包流程。
- Fixed multiplayer disconnects caused by Epic Fight validating generated animation-wheel templates.
- Corrected reobfuscation of bundled dependencies.

### v1.8.0 — 2026-08-24

- 拆分模型资源总管，理清纹理、清单与关节数据职责。
- 修复动画关键帧读取、异步求值及资源生命周期问题。
- 加固模型路径检查和渲染状态恢复。
- Split the model resource manager into texture, manifest, and joint-data components.
- Fixed animation keyframe loading, asynchronous evaluation, and resource lifetime issues.
- Strengthened model path checks and render-state restoration.

### v1.5.1 — 2026-08-14

- 为不支持计算着色器的设备提供 CPU 蒙皮回退。
- 修复部分模型缺面及战斗模式下的性能问题。
- Added CPU skinning fallback for devices without compute shaders.
- Fixed missing faces in some models and performance issues in battle mode.

### v1.5.0 — 2026-08-10

- 引入基于 ModernYSM 的 GPU 蒙皮，并支持 Android GLES 3.1。
- 加入模型资源按需加载和异步脚本、纹理处理。
- Introduced ModernYSM-based GPU skinning with Android GLES 3.1 support.
- Added lazy model-resource loading and asynchronous script and texture processing.

</details>

[开发过程归档 / Development history](docs/development-history.md)
