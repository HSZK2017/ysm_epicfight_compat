# 更新日志 / Changelog

只列每个版本的主要变化。完整排查与测试记录见[开发过程归档](docs/development-history.md)。

Release highlights only. See the [development history](docs/development-history.md) for detailed investigation and test notes.

## 未发布 / Unreleased

- 加固不可信模型数据：网络同步的模型 ID 在进入客户端时即按"名字"校验（Windows 无法表示的字符、尾随点/空格与保留设备名在任意平台一律拒绝），渲染入口对不可解析的 ID 回退到 Epic Fight 默认模型而不是抛出异常；二进制动画段的 bone/keyframe/controller 计数统一设上限，超限按解析失败处理。
- `.ysm` 解压改为按预算分配：预算同时受配置、JVM 最大堆与包来源限制，从服务器下载的包额外限制为 32 倍压缩大小且最多 256 MiB；解压缓冲不再越过预算扩容，极小的高压缩比包在分配大缓冲前即被拒绝。
- 修复切换世界或重生后战斗动画可能冻结的问题：每位玩家的动画状态随连接释放，实体计时重启（重生、换维度）时动画时间基准会重置；动画器清理改用单调时钟，不再依赖新世界会从 0 开始的世界时间。
- 生成缓存指纹的输入集恢复覆盖全部生成器（`model/` 与 `ysm/`，含几何解析与物理声明）；升级到本构建会重新校验并重转一次模型缓存。
- Hardened untrusted model data: model ids arriving over the network are validated as *names* when they enter the client (characters, trailing dots/spaces and reserved device names Windows cannot represent are refused on every platform), and the render entry falls back to the Epic Fight default model instead of throwing on an unusable id; the binary animation section now caps its bone/keyframe/controller counts, failing the parse when one is exceeded.
- `.ysm` decompression now allocates against a budget bounded by the setting, the JVM's maximum heap and the package's source, with downloaded packages additionally limited to 32x their compressed size and at most 256 MiB; the output buffer no longer grows past the budget, so a tiny highly compressed package is refused before a large buffer exists.
- Fixed combat animations that could freeze after switching worlds or respawning: per-player animation state is released with the connection, the animation time base resets when an entity's tick counter restarts (respawn, dimension change), and the animator sweep uses a monotonic clock instead of world time that restarts at 0 in a new world.
- The conversion cache fingerprint's input set covers all producers again (`model/` and `ysm/`, including the geometry parser and the physics declaration); upgrading to this build re-validates and re-converts the model cache once.
- 修复战斗模式下切换 YSM 自定义选项（如古明地恋的衣服）后无法切回 0：本模组记录的选项只在 YSM 自身尚未生效时代为生效，YSM 的存储一旦追上或自行变化（服务器回传、界面重置等），即以 YSM 为准，与其界面显示保持一致。
- 关节枢轴新增结构约束：测得的肩部高于颈部、膝盖落在腿部最下方 30%、或肘部高于肩部时，若模型作者为该肢体指定的枢轴左右对称且位于该肢体几何之内，则改用作者的枢轴（如艾斯卡洛的肩甲把肩部枢轴抬到头顶、膝盖落在脚踝）；动作轮动画的转换改用与渲染骨架相同的枢轴，避免播放时关节分离。在 226 个模型上验证，仅 3 个确有缺陷的模型发生变化。
- 战斗模式下，身体上随武器显示的模型（夜幕楔丸背后的刀鞘、DMC 武器在物品栏中时挂在腰侧的模型等）会跟随 YSM 模型的关节，而不是 Epic Fight 默认骨架。
- Fixed YSM customization choices (such as Koishi's outfit) not switching back to 0 in combat mode: a captured choice now stands in for YSM only until YSM's own storage catches up or changes by itself (server echo, reset), so the model always matches what YSM's screen shows.
- Joint pivots gained a structural constraint: when a measured shoulder sits above the neck, a knee in the lowest 30% of its leg, or an elbow above its shoulder, the limb's authored pivot is used instead, provided the authored pair is mirror-symmetric and lies within the limb's geometry (Escalo's pauldrons lifted the shoulders above the head and put the knees at the ankles). Wheel-animation conversion now uses the same pivots as the render armature, so joints no longer separate during wheel animations. Across 226 models only the 3 genuinely defective ones change.
- In combat mode, meshes worn on the body with a weapon - Nightfall's Kusabimaru scabbard on the back, DMC weapons hanging at the waist while in the inventory - follow the YSM model's joints instead of Epic Fight's default skeleton.

- 武器图层改为包装而非替换：其他模组注册或改写的手持物品图层（含 EF 手持物品图层的子类、自行实现的图层）保留原有功能，同时贴合 YSM 模型的手部；新增配置 `extraWeaponLayerClasses`，可列出额外需要贴合的武器图层类名，无需修改代码。
- Weapon layers are now wrapped instead of replaced: held-item layers other mods register or rewrite (EF held-item layer subclasses or their own designs) keep their behavior and follow the YSM model's hands. The new `extraWeaponLayerClasses` option lists further weapon layer classes to anchor, without code changes.

- 战斗模式下支持更多 YSM 模型自定义：由动画控制器切换的形态（如变身开关）会停在所选状态并显示对应姿势；头部/模型大小等缩放滑块与部分表情的缩放生效；随装备显示的部件（如戴头盔时显示的帽子）按玩家当前装备显示；其他玩家的 `v.roaming.*` 选择也能读取。首次捕获模型的自定义选项时会在日志中记录一行，便于排查。
- Combat mode honours more YSM model customization: animation-controller variants (such as a transformation toggle) settle in the selected state with its pose; scale controls (head or model size) and scaled expression parts apply; parts tied to equipment (a hat shown while a helmet is worn) follow the player's gear; other players' `v.roaming.*` choices are read as well. The first captured customization of each model is logged once to help diagnose reports.
- 战斗模式下播放动作轮动画时，动画中出现的道具（如勺子、雪糕、玫瑰）会按动画进度显示、隐藏并跟随其自身的位移/旋转/缩放；不含身体骨骼的配饰骨骼同样跟随动作轮动画，带物理的头发与布料仍由物理驱动。
- Wheel animations in combat mode now bring out their props (a spoon, an ice cream, roses): they appear, disappear, move, turn and scale with the animation's progress. Accessory bones without body joints follow the wheel animation as well; physics-driven hair and cloth stay physics-driven.

## v1.10.3 — 2026-10-16

- 启动时检测运行环境：识别安卓启动器（Pojav/FCL/Zalith 等）、32 位 JVM、过低的内存上限，以及 GLES 版本不足、gl4es/ANGLE/Zink 转换层和软件渲染器等不满足运行要求的情况，并在日志中打印警告；可用 `-Dysm_ef_compat.disable_env_check` 关闭。
- 修复服务器未安装本模组时，客户端本地生成的动作轮模板触发 Epic Fight 动画注册表校验而被踢出（`animation_unsync`）的问题：客户端上报前即去除这些模板。
- 客户端缺少或与服务器版本不同的 YSM 模型包，现在会从安装了本模组的服务器自动下载并转换，不再需要手动复制服务器的 `config` 文件夹。下载内容存放于 `config/ysm_epicfight_compat/server_models/`，不修改客户端自己的 YSM 模型目录；auth 模型默认不发送。
- 无法获取的模型会在日志中逐个提示缺失原因，不再静默显示为 EF 默认模型。
- Fixed players being kicked with `animation_unsync` on servers without this mod: the client now removes its locally generated wheel templates from the registry list before reporting it.
- YSM model packages a client lacks, or holds in a different version, are now downloaded automatically from servers running this mod, replacing the manual copying of the server's config folders. Downloads live in `config/ysm_epicfight_compat/server_models/` and never modify the client's own YSM folder; auth models are not sent by default.
- Models that cannot be obtained are now named in the log with the reason, instead of silently rendering as the Epic Fight default model.
- Startup environment check: detects Android launchers (Pojav/FCL/Zalith etc.), 32-bit JVMs, low heap limits, insufficient GLES versions, gl4es/ANGLE/Zink translation layers and software rasterizers, and logs warnings when the environment may not meet the mod's requirements; disable with `-Dysm_ef_compat.disable_env_check`.

## v1.10.2 — 2026-10-13

- 武器随当前 YSM 模型的手部位置移动；支持重新读取骨架矩阵的 Epic Fight 附属武器及其刀鞘等附属骨骼。
- 修复部分动作轮动画姿势丢失或模型压扁的问题，并保留战斗模式下的模型部件、表情等自定义状态。
- Held weapons follow the selected YSM model's hands, including addon meshes that reread the armature and their attached weapon bones.
- Fixed wheel animations that lost their pose or flattened the model, and preserved model-part and expression choices in combat mode.

## v1.10.1 — 2026-10-10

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

## v1.10.0 — 2026-10-09

- 阎魔刀等闪避残影保留创建瞬间的部件可见状态，不再显示所有条件形态。
- 修复尾尖与尾根分离；改善裙片联动与头顶发片的几何接触约束。
- 加载本模组时拦截 YSM 针对 Epic Fight 的旧版兼容警告。
- 已知限制：EF 大幅前倾和迈步时仍可能出现局部裙摆穿模；可通过模型专属物理覆盖配置调整。
- Dodge afterimages retain the part visibility captured at creation.
- Tail binding, skirt coupling, and geometric head-hair contact constraints were improved.
- The obsolete YSM warning about Epic Fight is suppressed when this bridge is loaded.
- Known limit: extreme Epic Fight running poses can still cause local skirt clipping; per-model physics overrides remain available.

## v1.9.0 — 2026-08

- 收紧 Molang 函数参数检查，修复部分表达式求值问题。
- 加固模型路径与资源读取限制，改进切换世界时的异步任务及资源清理。
- 修复渲染状态恢复问题，并完善模型转换、纹理与动作轮映射处理。
- Tightened Molang argument validation and fixed expression evaluation cases.
- Added model path and resource limits, and improved asynchronous cleanup across world changes.
- Fixed render-state restoration and refined model conversion, texture handling, and animation-wheel mappings.

## v1.8.1 — 2026-08

- 修复联机时生成的动作轮模板触发 EF 动画注册校验，导致断线的问题。
- 修正内嵌依赖的重映射打包流程。
- Fixed multiplayer disconnects caused by Epic Fight validating generated animation-wheel templates.
- Corrected reobfuscation of bundled dependencies.

## v1.8.0 — 2026-08

- 拆分模型资源总管，理清纹理、清单与关节数据职责。
- 修复动画关键帧读取、异步求值及资源生命周期问题。
- 加固模型路径检查和渲染状态恢复。
- Split the model resource manager into texture, manifest, and joint-data components.
- Fixed animation keyframe loading, asynchronous evaluation, and resource lifetime issues.
- Strengthened model path checks and render-state restoration.

## v1.5.1 — 2026-08

- 为不支持计算着色器的设备提供 CPU 蒙皮回退。
- 修复部分模型缺面及战斗模式下的性能问题。
- Added CPU skinning fallback for devices without compute shaders.
- Fixed missing faces in some models and performance issues in battle mode.

## v1.5.0 — 2026-08

- 引入基于 ModernYSM 的 GPU 蒙皮，并支持 Android GLES 3.1。
- 加入模型资源按需加载和异步脚本、纹理处理。
- Introduced ModernYSM-based GPU skinning with Android GLES 3.1 support.
- Added lazy model-resource loading and asynchronous script and texture processing.
