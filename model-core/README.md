# YSM Model Core

这里维护两套模组共用的实现。主模组直接编译 `src/main/java/com/ysmef/compat` 中的源码，GEO 固定一份由本项目导出的源码包。共享文件列表见 [build.gradle](build.gradle) 中的 `core` 与 `client`。不要在 GEO 中另建同名类。

## 版本对应关系

| 核心标签 | 源码包 SHA-256 | 已核对的 GEO 版本 |
| --- | --- | --- |
| [model-core/v1.0.0](https://github.com/HSZK2017/ysm_epicfight_compat/tree/model-core/v1.0.0/model-core) | [1a4a57b7…e09da07c](versions/1.0.0.sha256) | [1.1.3 的 vendor 目录](https://github.com/HSZK2017/ysm_geo_compat/tree/4fb4e52a69e8eefaaef932c2bf5f9004fa761fb6/vendor) |

核心版本由 [gradle.properties](gradle.properties) 中的 `model_core_version` 指定。标签指向包含全部共享源码的主仓库提交。首版记录的是 GEO 1.1.3 已采用的 10 个纯 Java 文件、5 个客户端文件和许可证。主模组 `V1.11.0-rc.7` 早于这次提取，原有安装包不变。

版本校验针对 GEO 实际使用的 `ysm-model-core-sources.zip`。从首版标签构建工具用的 JAR 时，`META-INF/LICENSE` 会沿用检出时的换行符。后续构建脚本也对 JAR 中的许可证统一使用 LF，编译类和源码包保持不变。

## 构建

在主模组根目录用 JDK 17 运行以下命令，不需要安装 Minecraft 或 Forge。

```powershell
.\gradlew.bat -p model-core build
```

- `model-core/build/libs/ysm-model-core-1.0.0.jar` 只包含纯 Java 部分，使用方另提供 Gson 2.10.1 与 JOML 1.10.5。它可用于工具和测试，不能放入游戏的 `mods` 目录。
- `model-core/build/distributions/ysm-model-core-sources.zip` 包含纯 Java 和两个 Forge 客户端共用的源码，并附 MIT 许可证。构建统一换行符、文件顺序和时间戳。GEO 在自己的命名空间内编译这些源码。
- 主模组仍使用原来的构建与发布命令。修改几何和动画算法时，文件仍位于 `model/` 或 `ysm/` 之下，会进入原有网格缓存指纹。新增其他会影响转换结果的目录时，同步扩展指纹和对应测试。

## 适配边界

`BipedMapping` 的 `Profile.YSM` 和 `Profile.TLM` 共享算法，各自维护测量缓存。两个模组的 `JointTable.PROFILE` 决定默认规则。TLM 末尾字母、编号及空定位骨的规则仅用于女仆模型。普通 TLM 与 Gecko 的坐标解析仍由 GEO 按模型清单选择。

`YSMGeoModel` 只接收通用几何。主模组的 `YsmBinaryReader.BinaryModel` 实现 `BinaryGeometry`，继续负责二进制转换。旧版直接调用内部 `fromBinary(BinaryModel)` 的已编译扩展需要重新编译。Molang 日志由各自模组在初始化时注册。

`client` 清单中的 GL 状态、着色器工具、CPU 网格资源、释放接口和映射入口需要对应宿主类。资源注册、网络、模型包、物理和渲染钩子由各自宿主管理。不要把同一包名的核心 JAR 再内嵌进同一游戏中的其他模组。

## 创建新版本

1. 审查导出清单和源码变化，按兼容性递增 `model_core_version`。修复递增补丁号，兼容性新增功能递增次版本，不兼容变更递增主版本并记录迁移方式。即使仅更改注释，只要导出包字节变化，就需要新版本。
2. 在主仓库根目录运行以下命令。先检查候选包的内容，再记录新校验值。脚本拒绝覆盖已有文件。

```powershell
.\gradlew.bat -p model-core embedSources
if ($LASTEXITCODE -ne 0) { throw 'Core export failed' }
$version = (ConvertFrom-StringData (Get-Content -Raw model-core/gradle.properties)).model_core_version
$hash = (Get-FileHash model-core/build/distributions/ysm-model-core-sources.zip -Algorithm SHA256).Hash.ToLowerInvariant()
New-Item -ItemType File -Path "model-core/versions/$version.sha256" -Value "$hash`n" -ErrorAction Stop
.\gradlew.bat -p model-core build
```

3. `check`、`assemble` 和 `build` 都会核对源码包。CI 还会比对已发布标签中的校验文件。将核心变更、测试、版本、校验文件和版本对应关系一起提交。运行主模组和 GEO 的回归测试，待 CI 通过后，在验证过的提交上创建附注标签 `model-core/vX.Y.Z`，附上源码包 SHA-256。保留旧标签和校验文件。

## 更新 GEO

在 GEO 根目录运行 `.\scripts\Sync-ModelCore.ps1 -MainProject <主模组目录> -CheckOnly` 比对当前源码包。确认要升级时，去掉 `-CheckOnly`，脚本会构建并测试核心，更新 GEO 的源码包及 SHA-256，然后运行 GEO 测试和打包。将 GEO 的两个 `vendor/ysm-model-core-sources.*` 文件一起提交，并在提交说明中记录上游核心标签。普通 GEO 构建只使用本仓库固定的源码包，两个项目的相对路径不限。
