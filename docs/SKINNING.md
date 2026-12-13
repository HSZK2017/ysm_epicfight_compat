# 按模型配置蒙皮与闭环裙摆

[中文首页](../README.md) · [English](#profile-format) · [验收方法](TESTING.md)

## 安装与排查

把匹配的 JSON 放在游戏实例的 `config/ysm_epicfight_compat/skinning/<模型 ID>.json`。模型 ID 中的斜杠对应子目录。例如 `group/maid` 使用 `skinning/group/maid.json`。配置由客户端本地读取。模组不从 Blender 文件直接导入，也不会通过服务器同步这份配置。

1. 关闭游戏，安装候选 JAR 和对应 JSON。保留原模型、贴图和 YSM。
2. 启用 `enableSecondaryMotion` 和 `secondaryMotionCollision`。战斗模式下切换到对应模型，等待首次准备完成。
3. 新转换时查找日志中的 `[skin]`。命中缓存可省略转换。首次准备物理时的 `[cloth]` 应列出连接的裙片、节点、网格约束和面板边。若报告 `missing or held segment`，检查模型是否有可识别的物理骨链、链数上限和 `physics_overrides`。
4. 分别检查站立、行走、转向、跑跳、下落、多人同模、光影和相机捕获。重点观察腰部是否固定、末列能否带动首列、同一实体的不同渲染阶段是否重复积分。
5. 移走配置并重启即可恢复默认绑定。增删改配置会在下次模型缓存检查时触发转换。无须删除整个缓存。

## 围裙和其他外层布料

没有外层时沿用版本 1。需要围裙跟随裙身时，把配置的 `version` 改为 `2`，并在 `cloth` 中添加 `overlays`。它以模型的部件名为键，值为该部件所有顶点的绑定数组。每一行是 `[顶点索引, 裙片序号, u, v]`。序号从 0 开始，对应 `panels`。u 从当前列指向下一列，末列绕回首列。v 从腰侧指向下摆。两者均取 0 到 1，与贴图坐标无关。

版本 2 把所有 `overlays` 部件视为同一层。从 1.11.0-rc.5 起，打开 `secondaryMotionCollision` 后，主裙会把穿入的外层推开，默认间距为 0.002 格。关闭碰撞会同时停用身体碰撞和层间修正，外层仍跟随四个角的插值位移。版本 1 不增加外层计算。

需要叠穿时，设 `version` 为 `3`。保留 `cloth.overlays` 中的绑定，在 `cloth` 里加入下列两个字段。此例首层的左右衬布共享修正，最外侧的围裙同时避开可见的主裙和已修正的衬布。

```json
{
  "layers": [["LiningLeft", "LiningRight"], ["Apron"]],
  "layerGap": 0.002
}
```

- 主裙 `panels` 自动作为最内层。按从内到外的顺序填写 1 至 8 个非空外层。每个 `overlays` 部件须且只能出现一次。`layerGap` 可省略，范围为 0 至 0.05 格，随模型缩放。
- 外层位置不能列入 `vertices`。绑定缺失、重复、越界或层序不完整时，客户端会记录原因并拒绝配置。核对日志 `[skin]` 的外层顶点数和 `[cloth]` 的部件数与层数。整圈外层应拆为多个有明确朝外方向的部件。无法判定方向时，日志会报告 `ambiguous outer direction` 并退回原裙片物理。
- 这是按渲染姿势求解的单向接触。外层不反推主裙，同层不做自碰撞。强折叠、原模型的开缝和快速动作仍可能导致拉伸或局部错位，增加间距可能让围裙悬空。升级到版本 3 前请备份配置，回退时恢复匹配的旧版配置。

## Profile format

The local file lives at `config/ysm_epicfight_compat/skinning/<model ID>.json`. Each client needs its own matching copy. Restart after changes. The model and textures stay in YSM. The following example illustrates two painted vertices without a connected garment. Replace the hash and indices with values from the original generated mesh.

```json
{
  "version": 1,
  "meshSha256": "<SHA-256 of the original vertices object>",
  "pivots": { "Thigh_R": [0.1, 0.8, 0.0] },
  "vertices": [
    [12, -1, { "Torso": 0.75, "Thigh_R": 0.25 }],
    [13, -1, { "Thigh_R": 1.0 }]
  ]
}
```

| Field | Meaning |
| --- | --- |
| `meshSha256` | SHA-256 of the UTF-8 bytes of the original mesh's compact Gson `vertices` object, including parts and original indices. Generate it with the same writer revision. Rounding floats or reordering fields changes the hash. |
| `pivots` | Optional joint positions in scaled model space, in blocks, Y up. Use [JointTable](../src/main/java/com/ysmef/compat/model/JointTable.java) names. |
| `vertices` | Each row gives a zero-based EF position index, a cloth node or `-1`, and one to four positive joint weights summing to one. Include every UV and normal split. A position shared across parts cannot be painted. |
| `cloth` | Optional object with integer `columns` from 3 to 64, `swing` from 0 to 1, and a `panels` array with at most 512 unique bone names, omitting the `y/` prefix. |

List panels one ring at a time from waist to hem, in the same circular order for each ring. With width W, panel i touches nodes i, next, i + W and next + W. At the end of a ring next wraps to its first column. Adjacent panels must share the node IDs at their common edge. Assign both sides of each thick corner to the same node. The belt is row zero. Paint all positions of every selected panel. Files are limited to 4 MiB and 32,768 painted indices.

The importer rejects stale hashes, invalid weights and incomplete grids as a unit. Rebuild the mapping from geometry when a hash changes. Replacing the hash alone risks binding the wrong vertices. The original rigid path remains available when no profile matches.

## Simulation and rendering

The model worker prepares distance, shear, bend and panel edge constraints. Each entity has its own spring state, collider placement and output surface. Leg paint reduces the secondary swing contributed by the original carrier joint. A shared displacement at each node preserves the authored overlap and thickness of adjoining panels. This does not close holes that already exist in the source mesh.

When active, the cloth solver works on CPU and emits the solved triangles through the current pass's vertex consumer. The original panels are excluded from that draw after emission and their visibility is restored in cleanup. Other parts keep the regular renderer. The direct desktop GL and GLES shaders accept one to four influences. A missing or held segment disables the connected pass for the entire grid and logs a warning. The setting for secondary motion controls simulation, while the weights and calibrated pivots remain in effect.

For testing, verify `[skin]` on conversion and `[cloth]` when battle physics starts. Test with and without the profile. Move the JSON out and restart to restore the original mapping.

### Optional fabric layers

Use version 1 for the original grid. Version 2 requires a nonempty `cloth.overlays` object. Map each additional part name to rows of `[positionIndex, panelIndex, u, v]`. Supply every position of that part exactly once. Use zero-based indices into the generated mesh and the panel list. The two coordinates are fractions in [0, 1] along the ring and down the garment, independent of texture coordinates. The last column wraps to the first.

Version 2 groups all overlays into one layer. As of rc.5, `secondaryMotionCollision` enables contact with the underlying skirt. Disabling it removes body and layer corrections while preserving bilinear following. Version 3 adds `cloth.layers`, an array of one to eight nonempty groups from inside to outside. List every overlay name exactly once as shown [above](#围裙和其他外层布料). The main grid is implicit. Optional `cloth.layerGap` defaults to 0.002 blocks and accepts 0 through 0.05 before scaling.

Each layer projects outward against all visible lower layers in their solved positions. Split wraps into parts with a clear outward direction. Ambiguous geometry logs a warning and falls back to panel physics. Contact is one-way, per pose, with no self-collision within a layer. Severe folds can still stretch or separate the fabric.

The combined limit is 512 parts and 32,768 bound positions. Keep overlay positions separate from the painted `vertices` array. Mismatched part ownership, missing positions and invalid coordinates reject the profile before any weights are changed.
