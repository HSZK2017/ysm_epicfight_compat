# 发布流程 / Release checklist

[首页](../README.md) · [版本记录](../CHANGELOG.md) · [测试指南](TESTING.md) · [English summary](#english-summary)

当前流程由维护者发布。推送代码、建立标签和 CI 成功都不会自动创建 GitHub Release。日常安装请访问[最新稳定版](https://github.com/HSZK2017/ysm_epicfight_compat/releases/latest)。

以下流程针对主模组。[共享核心](../model-core/README.md) 单独使用 `model-core/vX.Y.Z` 标签和源码包校验值。仅登记核心版本时，无需更改主模组版本或发布新的游戏安装包。

## 1. 选择版本

| 改动 | 版本示例 | GitHub 处理 |
| --- | --- | --- |
| 向后兼容的缺陷修复 | `1.10.4` | 通过验收后发布正式版 |
| 兼容现有使用方式的新功能 | `1.11.0` | 通过验收后发布正式版 |
| 不兼容的配置、协议或使用方式变更 | `2.0.0` | 说明迁移步骤、兼容范围和回退方式 |
| 仍需实际玩家验证 | `1.11.0-rc.7` | 如需对外测试，勾选 **Pre-release**，保留原稳定版为 Latest |

只在 [gradle.properties](../gradle.properties) 设置 `mod_version`，不带前缀。Gradle 会填充模组元数据和文件名。标签一律为大写 `V` 加完整版本，例如 `V1.11.0-rc.7`。候选版转正需去掉后缀并重新构建和验证。

## 2. 准备提交

- 在 [CHANGELOG.md](../CHANGELOG.md) 区分候选版、已发布版和仅有开发提交的变更。更新[中英文首页](../README.md)的当前状态和[候选说明](releases/1.11.0-rc.7.md)。升级依赖时同步维护[依赖表](DEPENDENCIES.md)及英文版。
- 记录玩家可见的变化、影响的版本、升级和回退方式。区分模型或环境限制、已复现的缺陷、实际修复和待验证的推测。
- 核对提交内容。私有模型、转换产物、游戏目录、认证数据、测试客户端和诊断日志留在本地。

## 3. 验证同一提交和最终安装包

在干净的发布目录使用 JDK 17 和 PowerShell 7。先保存旧构建记录，`clean` 会清理构建目录。根据[测试指南](TESTING.md)提供私有样本并设置 `YSM_OPEN_SOURCE`、`YSM_OPEN_JAR`、`YSM_MODERN_SOURCE`、`YSM_MODERN_JAR`。

```powershell
$ErrorActionPreference = 'Stop'
$version = (ConvertFrom-StringData (Get-Content gradle.properties -Raw)).mod_version
$tag = "V$version"
git rev-parse HEAD
.\gradlew.bat clean build
if ($LASTEXITCODE -ne 0) { throw 'Build failed' }
.\scripts\summarize-tests.ps1
.\gradlew.bat -I scripts/audit/controls.init.gradle verifyRepairControls
if ($LASTEXITCODE -ne 0) { throw 'Negative controls failed' }
.\scripts\verify-compatibility.ps1
.\scripts\verify-release.ps1 -RequireForkContracts -Tag $tag
Get-Content .\build\libs\SHA256SUMS.txt
```

- **CI**　核对准备发布的提交对应的 [Build and verify](https://github.com/HSZK2017/ysm_epicfight_compat/actions/workflows/ci.yml)。CI 检查公开样本、反向对照和打包结构。查看跳过清单，缺少样本的功能仍须单列。
- **分支兼容**　两种分支的源码和发行包都要通过检查。分支脚本会重新打包。严格校验会重新计算外部 Java 源码目录、两个分支 JAR、测试 XML、项目契约输入和最终 JAR 的 SHA-256，检查四项必需用例均已通过，再生成 `build/libs/SHA256SUMS.txt`。更换文件、修改输入或重新构建后需重新核验。
- **运行效果**　用这份最终 JAR 在独立目录检查各支持分支，核对两个结果文件及原始错误日志。功能涉及战斗、模型选择、联机或光影时，按[游戏内矩阵](TESTING.md#游戏内验收矩阵)做针对性验证。记录未覆盖的场景。发布说明中不能把跳过、仅签名匹配或仅启动成功写成游戏效果已验证。

## 4. 发布和复核

1. 确认最终提交和 CI 结果。检查仓库中没有同名标签。以验证过的提交为目标创建标签和 Release 草稿，标题建议采用“版本号 · 玩家可见的主要改动”。
2. 按下方模板填写说明。依赖文档链接固定到该标签，例如 `https://github.com/HSZK2017/ysm_epicfight_compat/blob/<tag>/docs/DEPENDENCIES.md`。确认发布类型和 Latest 设置。
3. 手动附件仅两件，均取自同一次严格验证后的 `build/libs/`。上传 `YSM_EpicFight_Compat-1.20.1-<version>-all.jar` 和 `SHA256SUMS.txt`。排除普通 JAR、`effect-probe.jar`、开发依赖与模型。GitHub 自动附带的源码压缩包供开发使用。
4. 发布后从 Release 页面重新下载附件。核对标签指向、文件名、校验文件和下载包散列，更新版本记录中的实际发布时间与链接。若已发布文件有误，标出受影响版本并发布更高版本，保留原标签和历史文件。

### 历史版本维护

- 把每次 GitHub Release 视为一份发布记录。补充说明前保存原始标题、正文、标签指向、发布时间和附件列表。只打过标签的版本或中间开发提交留在更新日志中，避免补造发布日期。
- 从当年的 `-all.jar` 读取 `META-INF/mods.toml` 核对内部版本和依赖。若标签、源码和附件版本不同，逐项说明差异。功能摘要注明依据，历史测试记录和后来的复查分开写。
- 遗失校验文件时，先下载所有原始 JAR，核对 GitHub 提供的附件散列，再按原文件名补算并上传 `SHA256SUMS.txt`。说明是事后补算，保留原始附件和旧链接。不要用重建包替换历史文件。
- 更新后复查标签、原有附件 ID、散列和发布时间。在未登录的环境重新下载，确认所有链接可用。核对 [Latest](https://github.com/HSZK2017/ysm_epicfight_compat/releases/latest) 仍指向预期稳定版。

### 发布说明模板

```markdown
标题用 V<版本号> · <玩家最关心的变化>

[下载安装包](<本版 -all.jar 的链接>) · [SHA-256](<同页校验文件链接>) · [依赖](<固定到本标签的文档链接>)

- 适用版本 / Requirements — Minecraft、Forge、Java、Epic Fight、YSM、可选依赖链接。
- 安装 / Install — 只安装 <完整的 -all.jar 文件名>，移出旧版。附 SHA256SUMS.txt。
- 变化 / Changes — 受影响的场景、修复效果和新增功能。
- 升级与回退 / Migration — 配置、缓存、两端版本要求、回退步骤。
- 验证 / Verification — 提交、CI、实际运行环境、通过与跳过的范围。
- 限制 / Known issues — 未覆盖的环境、残留问题及临时处理方式。
```

## English summary

1. Set `mod_version` in `gradle.properties`. Bump the patch for fixes, minor for compatible features or major for breaking changes. Add `-rc.N` to candidates. Use an uppercase `V` followed by the exact version for the tag.
2. Record user-visible changes, dependencies, migration, rollback, verification and remaining issues. Review private asset exclusions. Follow [testing](TESTING.en.md) and run the PowerShell block above against the chosen commit.
3. Check CI, skipped tests and negative controls. Supply both fork source trees and JARs. The matrix repackages the mod. Use the final strictly verified JAR for client checks. Review the logs and exercise affected gameplay scenarios.
4. Create a draft at that commit. Attach only the verified `-all.jar` and `SHA256SUMS.txt`. Mark candidates as pre-releases and keep the existing stable version as Latest. After publishing, verify the downloaded checksum, tag and links. Correct published mistakes with a new version.
5. When updating older notes, preserve original tags, publication times and download URLs. Check version declarations in the archived JARs. Label retroactive checksums and confirm that Latest still points to the intended stable build.
