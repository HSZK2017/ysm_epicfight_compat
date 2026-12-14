# 开发指南

[返回首页](../README.md) · [English](DEVELOPMENT.en.md)

## 构建与测试

几何、关节绑定、Molang 和部分渲染工具与 GEO 共用源码。修改这些逻辑后，按[共享核心说明](../model-core/README.md)验证并更新 GEO 的源码包。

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

### Windows 构建命令

在仓库根目录使用 PowerShell 7 执行。运行 `clean` 前，先保存需要保留的本地审计结果。

```powershell
.\gradlew.bat clean build
.\scripts\summarize-tests.ps1
.\gradlew.bat -I scripts/audit/controls.init.gradle verifyRepairControls
.\scripts\verify-release.ps1
```

`build/libs/` 下的 `-all.jar` 是玩家安装包，内含 zstd-jni。文件名和打包后的模组版本均取自 [gradle.properties](../gradle.properties) 的 `mod_version`。本地编译依赖的来源与校验值见[依赖说明](DEPENDENCIES.md)。

默认测试包含诊断断言。可用 `testProbes` 单独运行该子集。缺少私有素材的测试会显示跳过，请勿提交第三方模型或转换产物。[测试指南](TESTING.md) 说明了样本路径、分支源码与 JAR 契约、实机验收步骤。对外发布前还要完成[发布检查](RELEASING.md)。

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
