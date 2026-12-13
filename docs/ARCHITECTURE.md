# 架构设计与演进约束

[English](ARCHITECTURE.en.md) · 简体中文

> 目标环境为 Minecraft 1.20.1、Forge 47、Epic Fight 20.14.17，以及官方 YSM 2.6.5、OpenYSM、ModernYSM。本文涵盖 1.11.0-rc.5 的模块边界和后续约束。标为“待演进”的内容尚未实现。[安装说明](../README.md) · [配置](USAGE.md)

## 1. 要守住的行为

1. 战斗模式使用转换后的 YSM 网格和 Epic Fight 动画；非战斗模式由 YSM 自身渲染。YSM 内置的 Steve/Alex 模型走原版双足模型。
2. 没有模型、转换尚未完成、第三方模组接管外观或可选渲染路径不可用时，可以退回既有渲染路径；不能让角色消失、双重绘制或丢失持有物图层。
3. 模型按需加载。首帧查询不做整包解密、输出哈希验证、脚本编译、图片解码或大网格构造；后台完成后再注册。
4. 客户端资源有明确所有者。模型淘汰、资源重载和断线分别清理其各自生命周期的状态，不让旧任务在新一代缓存中发布结果。
5. 输入可能来自模型包、磁盘缓存或服务器。路径、大小、数量和网络字段的边界检查不能因为性能优化而绕过。

这些是扩展新功能时的兼容条件，不是当前所有路径已经由自动测试充分证明的声明。

## 2. 当前组件与数据流

```mermaid
flowchart LR
    A[本地 YSM 目录包或 .ysm 包] --> B[YsmModelPackage / YsmBinaryReader]
    B --> C[YsmModelConverter / EFMeshJsonWriter]
    C --> D[生成资源包: mesh JSON + runtime JSON]
    C --> E[TextureStore: 纹理缓存与上传]
    D --> F[YSMMeshLibrary: 调度、注册、LRU]
    O[GeneratedModelCache: 输出校验] --> F
    Q[GeneratedCacheMaintenance: 过期资源维护] --> D
    P[TextureDecoder: 图片解码] --> E
    F --> G[EF MeshAccessor / YSMMesh]
    H[服务端同步或本地 capability] --> I[YSMModelAccess]
    I --> J[YSMMeshSelector / YSMPlayerRenderer]
    J --> F
    J --> G
    G --> K[YSMRuntimeBridge / YSMRuntimeModel / YSMPlayerAnimator]
    G --> L[RenderBridgeRegistry]
    L --> M[GPU / CPU / Iris / EF 渲染路径]
    F --> N[ManifestStore]
```

| 边界 | 当前入口和职责 | 不应继续塞入的职责 |
|---|---|---|
| 模组启动及事件 | [`YSMEpicFightCompat`](../src/main/java/com/ysmef/compat/YSMEpicFightCompat.java)、[`YSMCompatClientEvents`](../src/main/java/com/ysmef/compat/event/YSMCompatClientEvents.java)、[`YSMReloadTrigger`](../src/main/java/com/ysmef/compat/event/YSMReloadTrigger.java)：注册配置、网络、资源包、渲染桥与生命周期事件 | 模型解析、GL 细节、持久化格式 |
| 分支与外部 API | [`YsmFork`](../src/main/java/com/ysmef/compat/ysm/YsmFork.java)、`YsmClasses`、`mixin`、`compat`：识别发行形态并隔离 YSM/EF/其他模组的差异 | 将分支判断散落到几何转换、动画规则和着色器中 |
| 输入与转换 | `ysm` 解析包及脚本，并拥有几何 [`YSMGeoModel`](../src/main/java/com/ysmef/compat/ysm/YSMGeoModel.java) 与物理声明 [`YsmPhysicsBinding`](../src/main/java/com/ysmef/compat/ysm/YsmPhysicsBinding.java)；[`EFMeshJsonWriter`](../src/main/java/com/ysmef/compat/model/library/EFMeshJsonWriter.java)、`YSMJointMapper` 生成 EF 网格及运行时 JSON | 访问客户端实体、网络连接或创建 GL 对象 |
| 模型协调 | [`YSMMeshLibrary`](../src/main/java/com/ysmef/compat/model/library/YSMMeshLibrary.java)：按模型调度缓存恢复、注册、预热、LRU 与失效；[`YsmModelConverter`](../src/main/java/com/ysmef/compat/model/library/YsmModelConverter.java) 执行单模型转换并返回结果 | 新增解析格式、脚本语义、纹理解码算法；库仍是集中点，应继续缩小 |
| 资源所有权 | [`ManifestStore`](../src/main/java/com/ysmef/compat/model/library/ManifestStore.java) 管清单；[`GeneratedModelCache`](../src/main/java/com/ysmef/compat/model/library/GeneratedModelCache.java) 校验生成产物，`GeneratedCacheMaintenance` 维护过期文件；[`TextureStore`](../src/main/java/com/ysmef/compat/model/TextureStore.java) 管纹理注册、缓存和上传；[`TextureDecoder`](../src/main/java/com/ysmef/compat/model/TextureDecoder.java) 做 CPU 解码；[`MeshReleaseQueue`](../src/main/java/com/ysmef/compat/model/library/MeshReleaseQueue.java) 管淘汰网格的延迟释放 | 在其他类中另建同一资源的“第二份真相” |
| 运行时动画 | `model.runtime` 编译脚本、按实体求值、处理骨骼与次级运动；[`AnimatorEvalInputs`](../src/main/java/com/ysmef/compat/model/runtime/AnimatorEvalInputs.java) 捕获求值输入；[`YSMRuntimeBridge`](../src/main/java/com/ysmef/compat/model/runtime/YSMRuntimeBridge.java) 连接绘制上下文 | 解密模型包、修改网络协议、直接拥有纹理管理器 |
| 绘制 | [`YSMMesh`](../src/main/java/com/ysmef/compat/model/YSMMesh.java) 决定路径；`gpu`、`cpu` 实现资源与绘制；[`RenderBridgeRegistry`](../src/main/java/com/ysmef/compat/model/RenderBridgeRegistry.java) 与 `MeshReleaser` 反转依赖 | 从渲染路径回写模型缓存/清单 |
| 模型选择与同步 | `network` 处理握手和广播；`access` 包回答按实体的状态查询：[`YSMModelAccess`](../src/main/java/com/ysmef/compat/access/YSMModelAccess.java) 解析玩家选择，`YSMBattleMode` 判断战斗模式，`YsmModelVariableReader` 读取模型变量；`renderer` 决定是否接管并保留前一个 renderer | 从网络处理线程直接读写 GL/EF 渲染注册表 |

### 包分层与现存例外

包按下表从低到高分层，一个包只能使用更低层的包。规则由 [`PackageLayeringContractTest`](../src/test/java/com/ysmef/compat/contract/PackageLayeringContractTest.java) 从源码检查：import 和代码中的全限定名算依赖，注释（含 `{@link}`）和字符串不算；新包必须先在测试的 `LAYERS` 中定层。

| 层 | 包 |
|---|---|
| 0 | 根包（入口类的 `LOGGER`/`MODID`、`SystemFlags`、`YsmDiag`） |
| 1 | `config`、`env`、`input`、`compat`、`util`、`mixin.accessor` |
| 2–3 | `ysm.script` → `ysm` |
| 4 | `network`（数据包与处理器同包） |
| 5 | `access`（战斗模式、模型选择、模型变量等按实体的状态查询） |
| 6 | `animation` |
| 7–8 | `model` → `model.runtime` |
| 9 | `model.library`（转换流水线与网格库：转换、缓存、注册、淘汰） |
| 10–11 | `gpu`、`realcamera`、`renderer.layer` → `cpu` |
| 12–13 | `renderer`、`gui` → `eftlm` |
| 14 | `event`、`mixin`、`mixin.eftlm` |

只有一个有意的例外：

- 入口类 `YSMEpicFightCompat` 是组合根，启动时可以接线任意包；其他包仍可使用它的 `LOGGER`、`MODID`。

低层需要通知高层时一律走“接口由低层持有、高层在客户端 setup 注册”的反转：`RenderBridgeRegistry`/`MeshReleaser` 隔开 `model` 与 `gpu`、`cpu`，`RenderBridgeRegistry.MeshRuntime` 隔开 `YSMMesh` 与 `model.runtime`。测试里没有冻结的越层边清单——`model.library` 位于 `model.runtime` 之上，转换与网格库对运行时的依赖是向下依赖；一旦出现新的向上依赖，`PackageLayeringContractTest` 直接失败。

新的跨包依赖应先明确数据和接口所有者，接口放在被依赖的一侧。需要从低层通知高层时，沿用已有的反转方式：`RenderBridgeRegistry`/`MeshReleaser` 隔开 `model` 与 `gpu`、`cpu`；RealCamera 的顶点捕获判断和相机目标注册分别经 `RenderBridgeRegistry.registerCameraCapture` 与 `YSMRuntimeModel.setCameraTargetListener` 接入，由 `YsmRealCameraBridge.registerModelHooks` 在客户端初始化时注册。拆分包时先移动稳定的数据类型，再移动调用方，保持每一步可编译。

## 3. 模型状态机与缓存契约

下图描述加载流程；`ModelLoadRegistry` 的每模型条目拥有 `LOADING`、`REGISTERING`、`READY`、`FAILED` 阶段，以及来源替换标记、accessor 和待预热标记。`YSMMeshLibrary` 负责跨线程调度和资源发布。

```mermaid
stateDiagram-v2
    [*] --> 未查询
    未查询 --> 验证缓存: manifest 有条目
    未查询 --> 后台转换: 无有效条目
    验证缓存 --> 待注册: 指纹及输出校验通过
    验证缓存 --> 后台转换: 缓存失效且源包存在
    后台转换 --> 待注册: 输出完成
    待注册 --> 可用: 渲染线程创建 EF accessor
    可用 --> 已淘汰: LRU
    已淘汰 --> 验证缓存: 再次查询
    验证缓存 --> 失败: 源包不可用
    后台转换 --> 失败: 解析或写入失败
    失败 --> 未查询: 资源失效后重试
```

- `ensureModel` 只负责查询或提交任务；未就绪时返回 `false`，渲染器使用回退网格。`ModelLoadRegistry` 的条目在渲染线程完成 accessor 注册之前保持 pending，避免重复提交。
- 后台线程可以读取、校验、解密、解析和写入**模型局部输出**。Epic Fight 的 `Meshes.ACCESSORS` 是非线程安全表，`MeshAccessor.create` 必须由渲染线程在 `drainPendingMeshRegistrations` 中执行。
- 缓存命中需同时满足源模型指纹、生成器键、mesh/runtime JSON 和纹理缓存的校验。`ManifestStore.CACHE_KEY` 由 `MANUAL_VERSION` 与 `model/`、`ysm/` 两棵源码树的内容指纹构成（后者含几何与物理声明，二者决定生成产物）。若改变了这两棵目录**以外**的代码，却改变生成产物的格式或意义，必须调整 `MANUAL_VERSION` 并解释原因。
- 清单懒更新会合并磁盘上本次会话未访问的条目；`replaceAll` 才是明确的全量重建。不要让每个模型的转换覆盖整个清单。
- 资源重载通过 `LOAD_GENERATION` 废弃旧转换与注册任务。运行时预加载另有任务票据与代数；纹理解码/上传另有每纹理 token。新增异步阶段必须携带可验证的代数或身份，不能只靠 `Future.cancel()`。
- `ModelLoadRegistry.Phase.FAILED` 是当前失效周期内的失败标记。若添加自动重试，应定义退避、上限、用户可见日志和重载后的复位行为。

## 4. 线程、锁与数据交接

| 执行位置 | 可以做 | 不可以做 |
|---|---|---|
| 客户端渲染/主线程 | EF accessor 注册、mesh 预热、纹理上传/释放、GL 对象创建与销毁、选择网格、读取实时实体状态 | 大文件哈希、包解密、图片解码、批量脚本编译；不要在每帧为同一模型做重复昂贵工作 |
| `LAZY_POOL` 等后台池 | 输入与输出文件 I/O、校验、转换、纹理解码、预编译；提交不可变的结果/任务票据 | 调用 `MeshAccessor.create`、操作 GL/TextureManager、直接访问实时 `LivingEntity` 或渲染状态 |
| `ManifestStore` 后台单写线程 | 懒更新时合并并写清单快照；维护工具可使用受快照锁保护的 `replaceAll` | 执行渲染工作，或依赖一个必须等该写线程完成的渲染线程锁 |
| 网络处理线程 | 校验方向、连接版本和报文边界；用 `context.enqueueWork` 交给相应主线程 | 直接修改客户端世界/渲染注册表；未握手便接受模型选择 |

规则：

1. 后台工作传递 `ModelResult`、不可变输入快照或明确所有权的资源；共享对象必须说明谁发布、谁关闭、何时失效。`AnimatorEvalInputs` 是异步求值的输入边界，新增 Molang query 时先在渲染线程捕获值。
2. `YSMMeshLibrary` 的类锁保护状态转换，不在锁内增加大文件 I/O 或等待后台任务。若新代码同时碰到库锁、运行时模型缓存锁或纹理状态，先画出锁顺序；不能让反向调用形成死锁。
3. 上下文必须成对入栈/出栈。`RenderEngineEntityScopeMixin` 包围完整的 EF renderer 调用，`YSMPlayerRenderer` 也保护被直接调用的入口。`withEntity` 在 `try/finally` 中恢复外层作用域；网格选择和单次 draw 不拥有实体作用域，取消绘制、覆盖层、异常和嵌套调用均沿用同一契约。
4. 性能预算沿用当前有界处理：网格预热每 tick 约 8 ms，纹理上传每次 drain 约 10 ms。预算是调度边界，不保证任何单个 GL 调用能被中断；新增任务应能分批并可取消/丢弃。

## 5. 资源生命周期与唯一所有者

| 资源 | 创建/持有方 | 释放或复位时机 |
|---|---|---|
| EF mesh accessor 与待注册队列 | `YSMMeshLibrary` | LRU 淘汰或 `invalidateAll`；旧代任务不得注册，注册及 GL 释放留在渲染线程 |
| 模型使用顺序与已实例化网格标记 | `YsmModelResidency` | 选择最久未用且非 pending/failed 的淘汰候选；`invalidateAll` 清空，不执行资源释放 |
| 已淘汰但可能仍被本帧引用的 `YSMMesh` | `MeshReleaseQueue` | 客户端 tick 延迟释放；全量失效时立即清空并销毁 |
| GPU/CPU/Iris 路径的 VBO、SSBO、着色器关联缓存 | 各渲染路径，向 `MeshReleaser` 注册 | 淘汰单 mesh 或全量失效，由渲染线程调用；路径实现负责幂等释放 |
| 纹理原始字节、解码中的 `NativeImage`、上传队列、`DynamicTexture` | `TextureStore` | 模型淘汰、替换或全量失效；解码结果交给队列后由队列/上传方接管，过期 token 必须关闭图像 |
| 编译后的 runtime model、预加载任务 | `YSMRuntimeModel` | 单模型替换、淘汰或全量失效；旧票据不能重新发布 |
| 每玩家动画状态 | `RuntimeEntityStates` 按 UUID、实体对象和世界对象身份持有，实体与世界均为弱引用 | 长期未用、模型失效或离开世界 |
| 次级运动的模型几何与拓扑 | `YsmMeshSecondaryMotion.PreparedModel`，按 mesh 弱键缓存 | mesh 淘汰后可回收；资源重载时清空 |
| 每实体次级运动状态 | `YsmEntityMotionStates`，按实体对象身份持有弱键，并校验世界对象身份 | 实体离开后可回收；换世界时新建；断线或资源重载时清空 |
| 清单条目格式 | `YsmModelManifestEntry` | 懒转换和全量生成共用同一编码；字段变化应使生成缓存重新验证 |
| 清单文件及内存镜像 | `ManifestStore` | 文件跨会话保存；后台写入须合并版本，不能因模型 LRU 淘汰删除持久条目 |
| 网络同步的玩家选择 | `ModelSyncClient` | 断线清空；**F3+T 不清空**，服务端不一定重发未改变的选择 |

**失效范围必须区分：**模型 LRU 淘汰只释放该模型的内存/GL 状态；F3+T 和 `/ysm model reload` 让模型缓存重新验证；断线清除连接和每玩家状态。不要把三者合成一个“清空所有静态字段”的方法。资源释放需可重复执行，GL/TextureManager 操作留在渲染线程。

## 6. 渲染与兼容策略

- 玩家渲染槽只保留一个 provider。`YSMPlayerRenderer` 保存被替换的 provider，不处理当前玩家时委托给它；`handles` 是无副作用探测，真正的网格选择发生在 `getMeshProvider`。新增外观条件先走 `LookOwners`，避免与其他模组叠绘。
- `YSMRenderHook` 抑制 YSM 自带玩家渲染在战斗模式中的接管，使 EF 使用有持有物图层的原版玩家 renderer。修改事件优先级或取消行为前，必须核对“谁真正绘制”和“谁只取消事件”。
- `YSMMesh.draw` 首先处理 Real Camera 的捕获 buffer（需要向该 buffer 写顶点）；一般场景尝试直接 GPU 路径，再按能力、光影包、模型大小等条件选择 Iris/EF 计算或 CPU 回退。绘制路径的 `tryRender` 返回值表示**是否已经绘制**；返回 `false` 时不得留下半个 GL 状态、已消费的 buffer 或未恢复的 pose/context。
- 分支识别只由 `YsmFork`/`YsmClasses` 给出证据和结果。当前提供的 OpenYSM 源码使用 Forge 事件处理入口；ModernYSM 源码使用返回 `boolean` 的 helper 和 Forge 包装 hook。`OpenYsm*Mixin` 同时容纳两种签名，`YsmUnobf*` 处理两分支共享的可读目标，官方混淆版使用其专属 Mixin。不要按版本号猜分支，也不要为相同目标/签名再注册一组重复 Mixin。
- `require=0` 允许可选目标签名不存在，但方法漂移也可能静默失效。修改外部模组入口时，更新 [`MixinTargetSignatureTest`](../src/test/java/com/ysmef/compat/contract/MixinTargetSignatureTest.java)，用对应源码或实际发行 jar 证明签名，并在游戏内验证事件行为。源码测试验证声明，jar 测试验证字节码；两者不能替代运行时渲染验证。

### 次级运动的职责边界

- `YsmPhysicsParts` 从模型骨骼和网格生成部件；`YsmHeadContactConstraint` 决定贴头几何是否保持刚性，所需的接触测量由独立的 `YsmContactGeometry` 提供，不能反向依赖 `YsmPhysicsParts` 或逐帧求解器；`YsmPhysicsTopology` 只计算链条大小与邻片关系；`YsmPhysicsMotionLimits` 根据部件类型给出整链预算和风阻上限。规则按几何和类型制定，不按单个模型 ID 分支。
- 同一个 `YSMMesh` 会被多个实体绘制。模型几何、链拓扑和碰撞体的绑定形状可共享；积分器状态、帧时间、碰撞体当前位置与输出矩阵必须归每个实体所有。物理缓存不可仅以 mesh 或 UUID 为键：相同 UUID 可以出现在不同存档，实体即使复用对象，在世界对象变化时也必须重建状态。
- [局部蒙皮](SKINNING.md)通过本地配置和网格哈希双重校验。转换时生成权重和转轴，物理准备线程建立闭环约束。每个实体独立求解。绘制时，裙片通过当前材质的三角形缓冲区单独提交，随后恢复原有显隐状态。普通部件继续走既有后端。
- `ClothLayers` 在物理准备线程合并绑定相同的重复顶点，按静止方向对相邻部件分组。主裙完成身体碰撞后，`LayerContact` 逐层检查可见内层的三角形，覆盖投影内含顶点和边交点，分别计算腰带与自由布面的修正。同一实体仅在根矩阵、求解网格、部件可见性完全相同时复用结果。每次发布新姿势都先清除外层输出，关闭碰撞后也不会残留上次位移。
- `YsmDynamicBoneSolver` 积分单个摆锤并处理质心与身体碰撞；`YsmPhysicsCoupling` 在邻片间传递相对各自静止姿势的摆动，不平均绝对朝向，否则会抹掉裙摆原有的展开形状；`YsmMeshSecondaryMotion` 编排 EF 姿势、碰撞、耦合、限位和最终网格变换。耦合或限位改变方向后，求解器状态、日志角度及绘制四元数必须指向同一个结果；耦合后要重检身体碰撞。
- 衣物的整条链不能把逐关节最大角度直接相加，否则短裙的三节链可折到 120°。腿部胶囊体不能只因裙摆根点位于腿内便整体跳过；只有静止质心本来就在胶囊体内时才跳过无法满足的碰撞。新增物理规则至少要用真实模型和奔跑输入验证这两项不变量。

## 7. 扩展规则：改哪里、必须同时改什么

| 变更 | 入口 | 必须检查的连带影响 |
|---|---|---|
| 新 YSM 包格式、加密或资源类型 | `ysm` 解析层 | 输入大小/路径防护；目录包和二进制包样例；错误回退；生成输出是否因此变化 |
| 新几何/关节映射 | `YSMGeoModel`、`EFMeshJsonWriter`、`YSMJointMapper`、`JointTable` | mesh/runtime JSON、绑定姿势不变式、EF 关节数限制、缓存键、真实模型 golden 测试 |
| 新动画 query、状态或物理规则 | `YSMRuntimeModel`、`YSMPlayerAnimator`、对应 `YsmPhysics*` | 异步 `AnimatorEvalInputs` 快照、每玩家状态释放、战斗/非战斗语义、确定性测试与真实模型样例 |
| 新渲染路径 | `RenderBridgeRegistry` 接口实现、`MeshReleaser`、客户端 setup 注册 | `tryRender` 返回语义、GL 状态恢复、淘汰/重载释放、Real Camera 与 shader/outline 回退 |
| 新 YSM/EF 分支或 Mixin | `YsmFork`、`mixin`、必要的反射适配器 | 唯一分支证据、源码及发行 jar 签名、`require=0` 静默失败风险、三分支渲染矩阵 |
| 新网络消息/字段 | `network` 与 `message` | 协议版本、握手前拒绝、长度/数量上限、方向、主线程交接、断线清理 |
| 新缓存/静态映射 | 所属组件 | 唯一所有者、键和内存上限、失效触发点、跨世界清理、并发读写说明 |

**代码评审门槛：**新状态必须回答“谁拥有、在哪个线程读写、何时失效、失败时退到哪里”；新跨包调用必须回答“为什么接口应放在被依赖的一侧”；新反射或 Mixin 必须附目标证据和兼容版本。未回答这些问题的实现先补设计说明，不以“以后再整理”放行。

提交说明至少写清：涉及的数据流与所有者、线程交接和取消方式、缓存键/失效影响、失败回退、自动测试结果、尚未做的游戏内组合。新路径不要用空的 `catch` 让失败静默；可以降级，但应有带模型或分支上下文且受限频的诊断。

## 8. 验证与发布前检查

### 自动检查

1. 常规修改运行 `./gradlew test`。转换器或解析器改动补充真实模型/黄金样例，防止只测试自己的实现细节。
2. 运行官方混淆版的默认 JAR 检查和 OpenYSM、ModernYSM 的独立源码及 JAR 检查。完整命令见[测试指南](TESTING.md)。
3. 改动生成格式时核对 `CACHE_KEY` 变化及旧清单重建行为；改动异步或释放逻辑时测试“任务完成前失效/替换”和重复释放。

### 游戏内最小矩阵

自动测试不能模拟真实 GL、EF 事件顺序和第三方 Mixin 合成。涉及渲染、资源、分支时至少覆盖：

| 维度 | 必看场景 |
|---|---|
| 分支 | 官方 YSM、OpenYSM、ModernYSM；未知分支安全回退，必需依赖缺失时由 Forge 阻止启动 |
| 模型 | 无模型、内置 Steve/Alex、自定义目录包、加密 `.ysm`；首次加载、缓存命中、切换模型 |
| 渲染 | 战斗/非战斗、第三人称/第一人称、持有物和盔甲层、GPU 开关、光影包/CPU 回退、Real Camera 捕获 |
| 生命周期 | LRU 淘汰后重进、F3+T、`/ysm model reload`、快速连续切换、断线重进另一世界 |
| 可选兼容 | EFTLM 女仆、其他模组接管外观时的委托与恢复 |
| 联机 | 有/无本模组的服务器、握手版本不匹配、远端玩家换模和断线重连 |

记录结果时同时保存日志中的 YSM 分支判定、注册的渲染路径、模型 ID 和回退原因。**测试通过只证明所测组合；未运行的分支和 GL 路径须在发布说明中点名。**

## 9. 待演进的拆分顺序

这些是降低未来改动成本的目标，**不是要求立即大规模重写**：

1. **先固定协议，再拆类。** 为模型加载结果、缓存条目、渲染资源句柄建立小而稳定的数据契约；保留 `YSMMeshLibrary` 外部入口，以免同时修改所有调用方。
2. **继续缩小 `YSMMeshLibrary`。** 输出校验已移至 `GeneratedModelCache`，过期文件维护归 `GeneratedCacheMaintenance`，单模型转换已移至 `YsmModelConverter`；LRU 数据与淘汰选择现归 `YsmModelResidency`，懒转换与缓存恢复共用 `YsmModelManifestEntry` 编码；未使用的同步全量转换入口已删除。库保留加载状态机、渲染线程注册与实际资源释放；后续可按后台缓存恢复和渲染线程合并两个阶段继续拆分。
3. **继续拆分 `TextureStore` 的磁盘与 GL 阶段。** 图片解码已移至 `TextureDecoder`；文件布局/缓存与 TextureManager 注册仍在 `TextureStore`。后续拆分须保持 token、`NativeImage` 交接和延迟释放语义。
4. **收紧运行时依赖。** `YSMPlayerAnimator` 的输入捕获已移至 `AnimatorEvalInputs`；下一步把纯求值改成显式输入。`model` → `model.runtime` 的反向边已随 `model/library` 拆分与 `RenderBridgeRegistry.MeshRuntime` 反转消除，测试不再需要冻结清单。物理规则先按数据与求解器分界，不按模型名称堆例外。
5. **给兼容层留可替换入口。** 分支探测、Mixin 目标、反射 API 和对应测试放在同一改动中；遇到新 fork 先建立证据与失败回退，再接入核心路径。

每一步的完成标准是：调用方不需要知道被抽出的内部状态；缓存失效和释放顺序不变；三类测试（单元、签名契约、必要的游戏内矩阵）有对应结果。不要为了目录整齐而一次性移动所有类。

## 10. 2026-12-04 修复边界与复查依据

| 检查项 | 当前实现 | 自动验证 |
|---|---|---|
| 实体渲染作用域 | 外层 render 拥有作用域；clear 会撤销未结束的旧作用域；单个 mesh draw 只读实体上下文 | `RenderScopeTest`、`RenderScopeTargetContractTest` 检查嵌套、取消、异常和实际 EF dispatch 调用点 |
| 绘制与更新 | `PhysicsFrameGate` 用 RenderTick 帧号去重，`YSMPlayerAnimator` 的动画求值也每实体每帧至多启动一次；后续 pass 写回已求得结果 | `PhysicsFrameGateTest`、`RenderPathPolicyTest` |
| 绘制语义 | `DrawPass` 由 model 层拥有，携带 RenderType、DrawingFunction 和 pass 类型；自定义材质、outline、capture 不进入普通直接材质路径 | 后端仍各自检查硬件、光影和容量；超 EF 容量的最后回退保留既有降级行为 |
| 运行时加载 | `getIfReady` 只读缓存；模型库明确调度 `preloadAsync`，失败按原有十秒退避重试 | `RuntimeLookupTest`、`RuntimeBoundaryContractTest`、`RuntimeCameraPublicationTest` |
| 纹理预算 | 待解码任务只持位置/token；按尺寸预检，为编码输入和解码结果申请 `ByteBudget`（至多 128 个图像许可），许可随图像交给上传队列；淘汰、过期和失败必须归还许可 | `TextureDimensionsTest`、`ByteBudgetTest`、`TextureUploadAdmissionTest` |
| 纹理回退 | 未上传或被拒绝的已注册纹理使用占位纹理，避免 EF 同步加载同一文件绕过异步预算；上传完成标记携带 token | `TextureUploadAdmissionTest` 检查超限、重用资源位置和旧 token 完成 |
| 网络接收 | `ChunkReceiveWindow` 在入队前检查当前连接、模型、总长度和连续偏移，待写字节上限 16 MiB、至多 512 个分片许可；超限只提交一次失败处理 | `ChunkReceiveWindowTest`、`ModelTransferBackpressureTest`、`ModelTransferTimeoutTest` |
| 驻留预算 | `YsmModelResidency` 同时按数量和估算字节淘汰；默认 512 MiB，保留一个超大活动模型以便显示 | `YsmModelResidencyTest`；字节数是网格/运行时/编码纹理及已解码纹理的估算，不是驱动显存查询 |
| 状态所有权 | `ModelLoadRegistry` 拥有模型阶段；`RuntimeEntityStates` 拥有可变会话；`RuntimePartBinding` 拥有网格部件映射；编译集合只读 | `ModelLoadRegistryTest`、`RuntimeEntityStatesTest`、包分层契约 |
| 客户端/服务端 | 客户端只读集成服务器发布的不可变选择，使用实际活动的集成服务器身份校验；不遍历或序列化 ServerPlayer | 普通模型同步测试与字节码/包依赖复查 |
| 分支能力 | scan 和 module 共用类名发现；探测失败为未知而非 Legacy；`YsmAnimatableAccess` 由动作轮和变量读取共用，各功能方法按具体类缓存 | `YsmDiscoveryTest`、`YsmWheelAccessorTest`、两 fork 的源码及 JAR 签名矩阵 |
| 磁盘维护 | `GeneratedCacheMaintenance` 在独立 worker 每分钟最多遍历 512 项；保留清单有效模型、活动作业、动作轮引用及七天内文件；失效元数据会中止本次删除 | `GeneratedCacheMaintenanceTest`、`GeneratedModelCacheTest`、`ModelFilePublicationTest` |

新增依赖保持单向：`util.ByteBudget` 不依赖 Minecraft 或业务包；`DrawPass` 和渲染桥接口由 model 层持有；运行时会话容器不依赖模型库、网络或 GL。`RuntimeBoundaryContractTest` 从实际字节码沿项目调用检查缓存查询不触达 I/O、解析、编译或 executor，异步求值不读取可变实体、ItemStack 或 Forge 注册表；快照中的 Pose 枚举是不可变值。

锁交接也需保持这个方向：模型库可以短暂取得状态容器和文件发布锁；清单写线程可以取得文件发布锁。动作轮复用文件也在发布锁下确认存在，避免与已经开始的删除竞态。维护线程持文件发布锁时只查询内存中的活动引用，不回调模型库、运行时缓存或动作轮的类锁。会话容器先在全局弱所有者集合下取快照，释放集合锁后才清理各容器。编译与读文件均在运行时缓存锁之外，缓存失效仍在释放缓存锁之后才清理绑定骨架。

发布时运行 `scripts/verify-compatibility.ps1`，同时提供 OpenYSM、ModernYSM 的源码和 JAR；缺少输入或用例跳过会失败。然后运行 `scripts/verify-release.ps1 -RequireForkContracts`。兼容报告绑定独立的 Mixin 输入清单和实际发行包 SHA-256，不借用转换缓存版本作为兼容证明。真实 GL、光影、第三方 Mixin 合成及相机画面仍按第 8 节的游戏内矩阵验收。
