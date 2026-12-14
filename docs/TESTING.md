# 测试与游戏内验收

[English](TESTING.en.md) · 简体中文

## 重生后模型同步

在测试存档中选用模型 A，等模型同步握手完成。死亡界面打开期间，由服务端将选择改为 B。确认服务端能力数据和已发布快照均为 B，客户端仍保留 A。若重生前客户端已收到 B，这次没有覆盖丢失更新的路径。重生并切入战斗模式，无需重新选模，核对客户端选择、画面和贴图。再用禁用模型的状态复测。[实机验证记录](releases/1.11.0-rc.3.md)

## 自动测试的边界

运行 `./gradlew.bat clean build` 后，`./scripts/summarize-tests.ps1` 会列出实际执行数和各测试类的跳过数，并在跳过率超过 25% 时失败（`-MaxSkipRatio` 可调）。CI 也在构建摘要中显示这些数字。没有本地模型、游戏安装或分支源码时，相关用例按条件跳过；不要为了减少跳过数而把第三方模型加入仓库。

默认 `test` 包含诊断与语料测量用例。`@Tag("probe")` 只用于通过 `./gradlew.bat testProbes` 单独运行这一子集（汇总时传 `summarize-tests.ps1 -TaskName testProbes`），不能排除其中的正确性断言。缺少私有素材时会明确报告跳过；跳过不代表该功能已经验收。汇总脚本遇到用例失败或测试执行器错误也会失败。

本地完整复核应同时提供 `YSMEF_YSM_CORPUS_ROOT`（模型语料目录）、`YSMEF_YSM_CONFIG_ROOT`（游戏的 `config/yes_steve_model`）、`-Dysmef.localModelFixtures=<私有测试素材目录>` 和 `-Dysmef.golden.ysm=<二进制 v3 .ysm>`。旧 JSON 容器不能充当 v3 解密链的黄金输入；两种格式另有各自的测试。按报告检查缺失素材和历史安装日志造成的跳过，不能只看构建退出码。

碰撞探针分别检查查询当刻的几何位置和响应后的发布网格。碰撞本身会移动查询点，因此报告中的“最后查询点到响应后位置”不能直接视为坐标错误。无碰撞响应的对照必须重合；有响应时，两端各自与独立网格变换核对。每帧断言持续运行，只限制重复日志和保留的历史记录。


缓存回归测试使用临时网格、运行时文件和纹理字节，覆盖清单生成、逐项校验、同长度损坏、文件缺失及过期文件清理。延迟释放测试覆盖到期释放、重新排队与重载时立即释放。`PivotRuleCorpusSweepTest`、`NeckRuleCorpusSweepTest` 和 `ShoeLegStaticAuditTest` 是对私有样本库的测量工具，报告中的候选规则差异不是预设的通过阈值；几何不变量由独立的断言测试验证。

升级 OpenYSM 或 ModernYSM 时，按下方[分支检查步骤](#架构修复的发行检查)同时提供源码和发行包。官方 YSM JAR 的目标检查在默认构建中执行；`everyConfiguredMixinIsCoveredBySomeContract` 断言两个 mixin 配置里的每个类都至少被一条检查路径覆盖（官方 JAR、分支源码/JAR、或编译期类字面量目标），新增分支 mixin 若未归类会直接失败而不是被静默过滤。

## 游戏内验收矩阵

以下项目依赖实际渲染、外部模组或私人模型；每次修改渲染、模型缓存、动画或物理状态后，至少运行受改动影响的行。记录游戏版本、YSM 分支、Epic Fight 版本、模组版本及结果；截图、录像和模型包留在本机。

| 场景 | 操作 | 应观察到的结果 |
| --- | --- | --- |
| 初次转换与缓存恢复 | 选中同一模型，第一次进入战斗模式；重启游戏后再次进入 | 转换完成后网格、贴图和动画一致；重启后可从缓存恢复 |
| 资源重载与淘汰 | 在 `lazyModelCacheSize=8` 下轮流加载超过 8 个模型，再切回第一个并执行 `F3+T` | 已淘汰模型可重新加载；无长期缺贴图、消失网格或重复渲染 |
| 条件形态残影 | 使用 Nightfall 或 DevilMineCraft 的阎魔刀触发闪避瞬身；选择含多种条件形态的模型 | 残影只显示创建瞬间实际可见的形态，不叠加所有形态 |
| 大小模型的武器定位 | 分别选用小体型与大体型 YSM 模型，切换普通 EF 武器以及 Nightfall、WeaponsOfMiracles、DevilMineCraft、epicmoonmod、AnnoyingVillagers 的武器 | 主手与副手持物随各模型手掌移动；带刀鞘或独立刀身骨骼的武器保持整体位置 |
| 大幅奔跑的裙摆 | 使用 `wine_fox/01_taisho_maid` 在 EF 战斗模式持续奔跑、转向、停下 | 裙片保持近似整体；允许瞬时局部穿模，不应持续散成布条或脱离身体 |
| 连续尾巴 | 使用带分段尾巴的模型奔跑、急停和转身 | 尾尖到尾根保持连续，不出现尖端独自运动 |
| 实体及世界隔离 | 让两个实体使用同一模型，再切换存档或世界并重新生成同 UUID 的实体 | 各实体独立模拟；新世界不继承旧世界的摆动状态 |
| 服务器未装本模组时进服 | 客户端先在战斗模式中用过若干动作轮动画（生成 `pub_*` 模板），再加入未安装本模组的专用服务器 | 不再因 `animation_unsync` 被踢出 |
| 模型自动下载 | 服务器与客户端都装本模组；客户端缺少某模型、或本地同名模型内容不同，另一玩家穿着它进入战斗模式 | 客户端日志出现 `downloading` / `received model`；随后显示服务器版本；客户端 `config/yes_steve_model` 未被改动；断开后单人游戏恢复本地模型 |
| 无法下载的模型 | 让玩家穿戴服务器 `auth` 目录中的模型（`shareAuthModels=false`），或服务器未装本模组 | 客户端日志对每个缺失模型提示一次原因；远端玩家回退 EF 默认模型 |
| YSM 分支与警告 | 分别使用官方 YSM、OpenYSM、ModernYSM 启动并进入战斗模式 | 兼容分支的渲染和输入正常；旧的 YSM×EF 兼容警告不再出现，其他警告仍可见 |

模型素材只用于本地验收。仓库和 CI 不保存 `.ysm`、模型贴图、转换产物或从这些素材摘录的样本。

## 架构修复的发行检查

完整回归仍运行 `./gradlew.bat clean build`。分支检查使用独立的 `testForkContracts` 任务，不覆盖 `test` 的完整回归报告：

```powershell
./scripts/verify-compatibility.ps1 -OpenSource <OpenYSM源码目录> -ModernSource <ModernYSM源码目录> -OpenJar <OpenYSM发行包> -ModernJar <ModernYSM发行包> -Offline
./scripts/verify-release.ps1 -RequireForkContracts
```

也可用 `YSM_OPEN_SOURCE`、`YSM_MODERN_SOURCE`、`YSM_OPEN_JAR`、`YSM_MODERN_JAR` 提供路径。四项输入必需；要求执行的用例跳过也算失败。签名检查同时读取源码与实际 JAR，支持同一个注入的命名/SRG 方法备选，避免仅检查数组第一个方法。报告保存在 `build/compatibility-results`。严格校验重新计算分支 JAR、Java 源码树、契约 XML、项目输入和本次发行包的散列。OpenYSM 检查 `src/main/java`，ModernYSM 检查 `common/src/main/java` 和 `forge/src/main/java`。请保留原目录和 XML 至严格校验结束。修改依赖后需重跑契约。

客户端启动烟测使用 `./gradlew.bat runClient '-Pysmef.smoke=true'`。它只在该属性下加入 `src/smoke` 测试模组，使用 `build/architecture-smoke` 独立游戏目录，不加载世界。核心烟测只加载必需依赖，可选女仆兼容模组仍需按游戏内矩阵验收。测试在真实 Forge/Mixin 环境中检查完整 renderer dispatch 的作用域和材质 pass 访问器，至少渲染 20 帧且加载遮罩消失、首次引导页或标题页连续稳定 5 帧后才写 `architecture-smoke-result.json` 并退出；成功必须以结果文件的 `passed: true` 为准。重复验证首次启动时可用 `-Pysmef.smoke.directory=build/architecture-smoke-cold` 指定尚不存在的目录；烟测也检查生成资源包的元数据。发行包校验会拒绝混入烟测类。该烟测不代替上面的模型、光影和相机画面验收。


### 运行效果与反向对照

用 JDK 17 运行 `./gradlew.bat -I scripts/audit/controls.init.gradle verifyRepairControls`。先执行 31 组正常对照，再在独立类加载器中逐项改坏实现。每组都必须执行指定用例，且只有对应的断言失败才能算检出。脚本不覆盖编译产物和完整回归的 XML。

贴图测试对同一份数据分别检查生成资源包与动态上传，覆盖透明度、颜色通道、文件名匹配、故意截断的图片及更换后的恢复。补测同名不同目录及大小写、声明默认项、缓存命中、取消发布、有效图 A → 损坏图 B → 有效图 C。B 应保留原始诊断数据，撤下 A，显示缺失纹理。重载后 C 的 GPU 像素应与源图相同。测试会分别停用解码、PNG 校验、名称解析和旧文件失效处理。

EKU 验收使用独立游戏副本中的 `custom/EKU(1.0.ysm` 和酒狐。分别在战斗模式停留到日志出现 `[physics] segments`，保留同次安装的 JAR、清单、网格与 `latest.log`。`EkuPartDeltaPathTest` 核对固定样本散列、1.10.3 的完整段名集合、关节和逐段位移。`L` 表示绑定枢轴到质心的长度，`posedL` 表示当前姿势下悬挂点到质心的长度。`YsmSegmentDeltaTest` 用父段和最终绘制矩阵独立复算位移。缺少日志而跳过的用例需单独补测。

启动负例仅在独立目录进行。复制测试探针并移除副本的 `pack.mcmeta`，保留发行包原样。遇到 Forge 的 `LoadingErrorScreen` 时，进程应失败，开启效果测试后的两份结果均应为 `false`。换回完整探针再验证。

层间碰撞的反向用例分别停用边交点检测、外层投影和绘制位置发布。还需在单人测试实例中验证主裙与围裙。对同一帧保留共享网格、未经碰撞的插值位置和最终绘制位置，按真实三角形索引独立检查跨层相交。记录动作、采样次数、主裙节点位移差、外层拉伸和隐藏部件数量。外层修正会改变插值位置，单看位置差不能判断穿透情况。

开发环境可运行 `./gradlew.bat runClient '-Pysmef.smoke=true' '-Pysmef.smoke.effects=true' '-Pysmef.smoke.ysmVersion=open'`。先将 OpenYSM JAR 复制到 `build/smoke-dependencies/ysm-smoke-open.jar`。编译使用官方 YSM，运行时替换成指定分支。开发环境与正式游戏的命名映射不同，需另做正式客户端验证。

1. 用 `./gradlew.bat reobfEffectProbeJar '-Pysmef.smoke=true'` 单独生成 `build/libs/effect-probe.jar`。使用与发行核验一致的 `*-all.jar`，各分支分别创建空白 Forge 游戏目录。每套只装测试模组、待验发行包、Epic Fight、Architectury 和对应的一份 YSM。
2. 为正式客户端设置 JVM 参数 `-Dysmef.smoke.effects=true` 和 `-Dysmef.smoke.expectedFork=OPEN_YSM`。官方版改用 `LEGACY_YSM`，ModernYSM 改用 `MODERN_YSM`。测试会自行退出，勿把探针放入日常游戏目录。
3. 要求进程正常退出，且本次生成的 `architecture-smoke-result.json` 和 `repair-effect-result.json` 均有 `"passed": true`。核对分支、渲染目标、残影构造钩子、警告过滤、设置界面、capability、着色器编译链接、GL 开关及混合因子恢复。检查两像素 PNG 的 `textureReadbackFrame` 和稍后的 `textureReleasedFrame`。上传和释放由正常事件驱动。GPU 项只有布尔值 true 才代表实际验证，缺少能力的字符串提示应单独列为未测。

这些检查不加载世界。仍需另验残影实际画面、模型动作、相机、光影、真实联机及故障机的原生库加载。分支证据与限制见[修复效果审计](../review/repair-effect-audit-2026-12-12.md)。
