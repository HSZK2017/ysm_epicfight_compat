# YSM Epic Fight Compat

[English](README.en.md) · 简体中文

让你的 **Yes Steve Model（YSM）角色模型使用 Epic Fight 的战斗动画**，适用于 Minecraft 1.20.1 / Forge。

- **战斗模式**：本模组转换当前 YSM 模型，由 Epic Fight 驱动攻击、行走等动作。
- **非战斗模式**：继续使用 YSM 原有的渲染与动画。
- **多人游戏**：同步玩家选用的模型；服务器也安装本模组时，客户端缺少或版本不同的模型包会自动从服务器下载。

支持官方 YSM 2.6.5、OpenYSM 和 ModernYSM 的兼容分支。官方 2.6.5 本身就是混淆发行版；升级 YSM 分支或 Epic Fight 后，需要重新检查兼容性。

### 1.10.3 补丁

- 联机时，客户端缺少或版本不同的 YSM 模型包会自动从服务器下载，不再需要手动复制服务器的 `config` 文件夹；下载内容不会修改你自己的 YSM 模型目录。
- 修复服务器未安装本模组时，因本地生成的动作轮模板被 Epic Fight 判定为动画不一致而被踢出的问题。
- 无法获取的模型会在日志中写明原因；启动时检测安卓启动器、GL 转换层等未经测试的运行环境并给出警告。

### 1.10.2 补丁

- 武器随 YSM 模型的手部尺寸和动作定位；已验证夜幕、奇迹武器、DevilMineCraft、epicmoonmod 和 AnnoyingVillagers 的武器。
- 修复部分动作轮动画姿势错误，保留战斗模式下更换的部件和表情。

### 1.10.1 补丁

- 物理模拟状态按实体及世界隔离，修复相同模型实例之间继承运动状态的问题。
- 加强资源重载、缓存校验与自动化测试；构建及发行包由 CI 检查。

### 1.10.0 重点变化

- 修复部分残影显示模型所有条件形态的问题；残影现在沿用创建时已求值的部件可见状态。
- 改善裙片之间的联动与连续尾巴的关节归属，减少奔跑时裙片散开和尾巴分段脱离。
- 对与头部有充分几何接触的发片保持刚性；该规则不依赖 `BaseHair` 等部件名称。
- 本兼容模组加载时，不再显示 YSM 针对 Epic Fight 的旧版不兼容开屏警告；其他警告不受影响。

EF 大幅前倾与跨步时，裙摆和腿部仍可能局部穿模。完整变更见[更新日志](CHANGELOG.md)。

## 阅读导航

| 你的目的 | 从这里开始 |
|---|---|
| 安装并使用模组 | [安装与使用](#安装与使用) |
| 调整性能或显示效果 | [常用配置](#常用配置) |
| 了解本次更新 | [1.10.3 补丁](#1103-补丁) → [更新日志](CHANGELOG.md) |
| 模型不显示、穿模或光影异常 | [常见问题与限制](#常见问题与限制) |
| 编译项目 | [构建与测试](#构建与测试) |
| 理解代码、修改功能 | [项目如何工作](#项目如何工作) → [开发入口](#开发入口) |
| 查类职责、渲染细节和验证记录 | [技术参考](docs/technical-reference.md) |
| 规划扩展或调整模块边界 | [架构设计与演进约束](docs/ARCHITECTURE.md) |
| 交接运行与构建依赖 | [依赖交接](docs/DEPENDENCIES.md) |

## 安装与使用

### 环境与依赖

| 项目 | 要求或基准版本 |
|---|---|
| Minecraft | 1.20.1 |
| Forge | 构建基准为 47.4.16；模组元数据允许 47.x |
| Epic Fight | 20.14.17 为兼容基准；声明范围为 `>=20.14.17, <20.15` |
| Yes Steve Model | 官方 2.6.5 为兼容基准；声明范围为 `>=2.6, <2.7`；也适配 OpenYSM / ModernYSM 分支 |
| 女仆联动（可选） | Touhou Little Maid 1.5+、EpicFight_TouhouLittleMaid（`ef_tlm`）1.1+ 与 Epic Fight Avalon 20.12.6.4 |

版本范围表示允许加载的范围，不代表范围内的所有发行版都经过验证。YSM 分支的事件签名或混淆名变化可能影响兼容性。

### 使用步骤

1. 将 Forge、Epic Fight、选用的 YSM 发行版和本模组的 `-all.jar` 安装到同一游戏实例中。女仆联动还需安装上表的三个可选模组。
2. 按 YSM 的方式导入模型，并在 YSM 模型选择界面选中角色。
3. 进入 Epic Fight 战斗模式，检查角色是否保持 YSM 外形并使用战斗动作。
4. 退出战斗模式，检查是否恢复 YSM 原有渲染与动画。

本模组不要求你手动导出 Epic Fight 网格。模型在首次使用时后台转换，之后优先读取校验通过的缓存。首次转换期间可能短暂显示 Epic Fight 默认人形；贴图上传期间也可能短暂显示缺失纹理。

### 多人游戏与女仆联动

- 专用服务器需要安装本模组，用于读取并广播玩家的模型选择。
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
| 进服被踢，提示动画注册表不一致（`animation_unsync`） | 现在本模组生成的动作轮模板不再参与该校验，服务器是否安装本模组都一样；仍被踢时，日志里列出的动画来自其他模组 |
| 升级依赖后重复渲染或换装失效 | 检查 YSM 分支和 Mixin 目标签名；方法未匹配时可能没有日志 |
| GPU 不可用 | 自动选择可用回退路径；GPU 直连需桌面 GL 4.3+ / GLES 3.1+，本模组 CPU 路径需 GL 3.3+ / GLES 3.0+ |
| 使用 Iris / Oculus 光影包 | GPU / CPU 直连让位光影计算路径；优化 Iris 路径默认开启，异常时可加 `-Dysm_ef_compat.disable_iris_compute_path=true` 回退 |
| EF 奔跑时裙摆被腿穿出 | 裙片联动已改善整体性，但部分模型按双腿并拢姿态制作，与 EF 的前倾和大步幅动作不匹配；仍可能局部穿模。可调整模型裙摆余量或 EF 腿部姿态 |
| 头顶发片或尾巴脱离 | 1.10.0 增加贴头几何固定和连续尾巴关节归属修复；若特定模型仍异常，可用模型专属 `physics_overrides` 限制对应骨骼 |
| YSM 与 EF 同时加载时的旧版兼容性警告 | 本模组只拦截这条针对 Epic Fight 的提示；YSM 的其他加载警告仍正常显示 |
| WebP / AVIF 贴图不显示 | 依赖 YSM 的反射解码支持；相应实现缺失时跳过并告警。支持 PNG / JPEG，不支持 BMP |
| 超大模型包被拒绝 | 源文件默认限 512 MiB；解压载荷受配置、JVM 堆与来源共同限制（本地包取 512 MiB 与堆 1/4 的较小者，服务器下载包再限 32× 压缩大小且最多 256 MiB）；调整方法见技术参考 |

Android ES 路径仍待真机验证。Iris 优化路径原有实机验证仅覆盖一台机器、一种光影、9 个模型，未覆盖超 1000 关节容量及描边 / GUI 通道。

需要诊断日志时，在 JVM 参数中加入 `-Dysm_ef_compat.diag=true`。完整调试参数、缓存规则、条件化变体限制及裙摆验证记录见[技术参考](docs/technical-reference.md)。

## 构建与测试

### 构建前准备

项目使用 **Java 17 toolchain**。将 `JAVA_HOME` 指向 JDK 17 即可构建；Gradle 从此环境变量选择工具链，无需修改仓库里的机器专属路径。

当前构建脚本从 `libs/` 读取以下文件，即使不使用女仆联动，源码构建也需要这些本地编译依赖：

```text
libs/
├── ysm-2.6.5.jar
├── touhoulittlemaid-1.5.3.jar
└── ef_tlm-1.1.1.jar
```

Epic Fight 和 zstd-jni 由 Gradle 获取。运行时女仆联动仍为可选功能。

### Windows 命令

在项目根目录执行：

```powershell
.\gradlew.bat clean build
.\scripts\verify-release.ps1
```

`build` 包含全部默认测试；第二条命令核对发行 JAR 的版本、模组元数据、Mixin 配置、转换器指纹和内嵌 zstd-jni。GitHub Actions 在每次推送及拉取请求时执行相同检查，并保存验证通过的 JAR；失败时保存测试报告。单独重跑测试可使用 `.\gradlew.bat test`。

诊断与语料测量用例标有 `@Tag("probe")`，**不进入默认 `test`**（它们需要私人模型语料并输出测量表），需要时用 `.\gradlew.bat testProbes` 单独运行。`.\scripts\summarize-tests.ps1` 在默认回归套件跳过率超过 25% 时失败（`-MaxSkipRatio` 可调）；汇总探针运行时传 `-TaskName testProbes`。

当前版本产物：`build/libs/YSM_EpicFight_Compat-1.20.1-1.10.3-all.jar`，内嵌 zstd-jni。修改项目版本后，文件名随之改变。依赖来源与本地构建 JAR 校验值见[依赖交接](docs/DEPENDENCIES.md)。

可选：提供真实 `.ysm` 文件，运行解密链黄金用例：

```powershell
.\gradlew.bat test "-Dysmef.golden.ysm=C:\path\to\model.ysm"
```

依赖游戏安装目录的测试可通过 `-Dysmef.golden.ysm_config_root=C:\path\to\config\yes_steve_model` 指定样本；模型库扫描通过 `YSMEF_YSM_CORPUS_ROOT` 环境变量指定 `.ysm` 集合。两者未配置时，相应测试会跳过。

第三方模型素材仅供本地测试：`ysm-model-repo`、游戏目录中的 `custom`/`built`、本机的 `run/tlm_custom_pack`，以及从这些模型生成的网格和骨骼样本均不属于本项目的 MIT 授权范围。请勿提交模型文件、转换产物或从中摘录的资源。部分回归测试从项目根目录下被 Git 忽略的 `.local-test-fixtures/` 读取原有目录结构（如 `golden/maid/models/main.json` 和 `cloth/taisho_mesh.json`）；缺少相应文件时只跳过依赖它的测试。也可以用 `-Dysmef.localModelFixtures=C:\path\to\private-fixtures` 指定本机私有目录。CI 只执行不依赖私人素材的测试。

升级 OpenYSM 或 ModernYSM 时，可用对应源码检查 Mixin 目标的方法签名：

```powershell
.\gradlew.bat test "-Dysmef.fork=open" "-Dysmef.fork.source=C:\path\to\OpenYSM" --tests com.ysmef.compat.contract.MixinTargetSignatureTest
.\gradlew.bat test "-Dysmef.fork=modern" "-Dysmef.fork.source=C:\path\to\ModernYSM" --tests com.ysmef.compat.contract.MixinTargetSignatureTest
```

单元测试无需启动 Minecraft，覆盖解析、Molang、哈希、路径校验等逻辑；渲染效果仍需进入游戏验证。运行 `./scripts/summarize-tests.ps1` 可查看执行与跳过数量。游戏内验收步骤见[测试矩阵](docs/TESTING.md)，测试分类见[技术参考](docs/technical-reference.md)。

## 项目如何工作

理解代码时，先区分 **模型准备** 和 **每帧渲染**。解密、转换与缓存恢复发生在模型准备阶段；每帧渲染使用准备好的网格和当前动画姿态。

### 1. 模型准备：把 YSM 模型变成 EF 可以使用的资源

```text
玩家当前 modelId
    ↓ YSMModelAccess / YSMMeshSelector：读取选择、查找网格
YSMMeshLibrary：已有网格？校验缓存？需要后台转换？
    ↓ 需要转换时
YsmModelPackage：加载目录包或 .ysm 二进制包
    ├─ 目录包 → YSMGeoModel.parse
    └─ .ysm 包 → YsmFileCrypto → YsmBinaryReader → YSMGeoModel.fromBinary
    ↓
EFMeshJsonWriter：生成 EF 网格 JSON 与运行时 JSON
    ↓
网格注册 + TextureStore 纹理准备 + ManifestStore 缓存清单
    ↓
模型可供渲染；运行时骨骼与脚本数据后台预编译
```

两个输出各有用途：**网格 JSON** 提供顶点、贴图坐标与关节绑定；**运行时 JSON** 提供骨骼层级、绑定矩阵与脚本动画。缓存经过指纹和文件哈希检查，损坏模型单独重新转换。

### 2. 每帧渲染：把当前姿态应用到准备好的模型

```text
玩家渲染入口 → 选择转换后的 YSMMesh
    ↓
Epic Fight 提供关节姿态
    ↓
YSMRuntimeBridge：应用部件可见性与二次运动
    ↓
按光影状态、硬件能力和配置选择可用渲染路径
    ├─ GPU 直连蒙皮
    ├─ Iris / Oculus 光影计算路径
    └─ EF 计算、本模组 CPU 或 EF drawPosed 回退
```

上图表示条件分支，不表示每帧依次执行所有路径。战斗动作由 EF 驱动；玩家部件可见性还会读取持久的轮盘开关，随后应用二次运动。非战斗模式继续由 YSM 自身渲染。

## 开发入口

Java 包根目录为 `src/main/java/com/ysmef/compat/`。

| 想了解或修改什么 | 包 / 关键类 | 主要职责 |
|---|---|---|
| 模型包、解密和格式解析 | `ysm/`：`YsmModelPackage`、`YsmFileCrypto`、`YsmBinaryReader` | 将目录包或二进制包读成统一模型数据 |
| 几何、骨骼映射和转换输出 | `ysm/YSMGeoModel`、`model/YSMJointMapper`、`model/library/EFMeshJsonWriter` | 将 YSM 几何转换成 EF 网格和运行时数据 |
| 加载、缓存、纹理与释放 | `model/library/`：`YSMMeshLibrary`、`ManifestStore`；`model/`：`TextureStore` | 按需准备模型并管理资源生命周期 |
| 可见性、脚本与二次运动 | `model/runtime/`：`YSMRuntimeBridge`、`YSMPlayerAnimator`、`YsmMeshSecondaryMotion` | 把运行时结果应用到模型部件 |
| 玩家选择与渲染接管 | `access/`：`YSMModelAccess`；`renderer/`：`YSMMeshSelector`、`YSMPlayerRenderer` | 确定画哪个模型、由谁绘制 |
| GPU / CPU / 光影路径 | `gpu/`、`cpu/` | 根据能力和场景完成蒙皮与绘制 |
| YSM 发行分支识别 | `ysm/YsmFork`、`gpu/YsmGpuRenderEnable` | 识别分支并决定 GPU 开关归属 |
| 多人同步 | `network/` | 读取与广播模型选择 |
| 渲染冲突、事件签名适配 | `mixin/`、`event/` | 连接 YSM、EF 和游戏渲染事件 |
| 配置 | `config/YSMCompatConfig` | 参数、默认值与范围的定义来源 |

建议阅读顺序：`YSMMeshSelector` → `YSMMeshLibrary` → `YsmModelPackage` → `EFMeshJsonWriter` → `YSMRuntimeBridge` → 对应渲染路径。

修改转换输出时，还要检查 `build.gradle` 的生成器指纹规则：目前它根据 `model/` 与 `ysm/` 下 Java 文件内容生成缓存指纹，两目录之外的相关改动不会自动纳入该指纹。

## 更多资料

- [架构设计与演进约束](docs/ARCHITECTURE.md)
- [技术参考：类职责、Mixin、性能、调试参数与完整限制](docs/technical-reference.md)
- [更新记录](CHANGELOG.md)
- [MIT 许可证](LICENSE)
