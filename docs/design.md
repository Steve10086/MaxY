# MaxY 设计文档

## 1. 目标与边界

### 1.1 目标

- 突破原版按维度配置的世界高度限制，目标 demo 高度为 1024。
- 所有维度生效；不针对单个维度写特例。
- 方块、实体、区块创建都以 16³ section 为生命周期单位。
- section 级逻辑必须完整继承原版 chunk 的生命周期和生成阶段，不能另造简化状态机。
- 世界生成优先保持原版 `ChunkGenerator` / `ChunkStatus` / `ChunkStep` / `ChunkGenerationTask` 的语义，让世界生成 mod 仍能按 column 视图接入。
- 计算量与总高度解耦：增加高度或 section 数量，不应增加单个活动 section 的加载、生成、tick、保存或网络成本。

### 1.2 非目标

- 不实现物理无限 Y。demo 仍受 `BlockPos` 的 12 位 Y 打包和 `DimensionType` 现有常量约束。
- 不兼容原版客户端；客户端可以是自定义协议、自定义缓存和自定义渲染。
- 不考虑旧世界迁移；新世界直接使用新的 section 存储格式。
- 不强制兼容所有地形 mod。对自定义生成器提供 opt-in 接口，未接入的生成器不伪装成 section 生成。
- demo 不要求填充原版生成区域以外的新地形；高段默认是空气，除非生成器或玩家主动写入。

### 1.3 已确认的决定

1. “无限扩展”指复杂度无限，不是物理无限。
2. demo 正式版包含完整 section 生成，不能是“整列生成后切一刀”的伪 section。
3. 世界生成优先方案 A：保留原版 column 级 API，内部改成 3D section 生成；如果方案 B 能做到完美代理也可以，但不作为首选。
4. 结构按 bounding box 与活动 section 求交，成本与结构尺寸相关，不与总高度相关。
5. `Heightmap` 是每列 2D 数据，不做 per-section heightmap；使用动态/稀疏值域方案。
6. 实体严格复用原版“未加载区块”的加载/卸载逻辑，只是作用域从 chunk 改成 section；不新增实体状态。
7. 存储和客户端实现由 MaxY 决定，原则是计算量与高度解耦。

## 2. 术语

- **column**：一个 `ChunkPos` 对应的 16×N×16 垂直列，兼容原版 chunk API。
- **section**：原版 16³ `LevelChunkSection`；本项目的真实生命周期单位。
- **SectionStatus**：section 的生成阶段状态，阶段序列与 `ChunkStatus` 一致，不另造简化阶段。
- **FullSectionStatus**：section 的访问/tick 状态，类比 `FullChunkStatus`。
- **SectionLevel**：section 的 ticket level，类比 `ChunkLevel`。
- **SectionHolder**：section 的加载句柄和 future，类比 `ChunkHolder`。
- **SectionMap**：section 的加载/生成/保存管理器，类比 `ChunkMap`。
- **column facade**：保留给原版和 mod 的 `LevelChunk` / `ChunkAccess` 视图；内部真实数据仍按 section 管理。
- **激活 section**：当前有生命周期引用的 section；它是状态派生结果，不是替代状态机。
- **休眠 section**：没有生命周期引用的 section；行为等价于原版未加载 chunk，而不是新造状态。

## 3. 原版源码结论

以下结论基于 NeoForge 21.1.265 反编译源码。

### 3.1 高度限制

- `DimensionType` 允许 `height` 最大 4064，`min_y + height <= 2032`，`MIN_Y = -2032`，`MAX_Y = 2031`。
- `BlockPos` 的 Y 使用 12 位打包，范围约 `-2048..2047`。
- 因此 demo 的 1024 总高度不需要修改底层坐标打包；`minY=-64, height=1024` 合法。
- 真正的限制不是高度数字，而是原版按 column 分配 section 数组、按 column 调度生成/加载/保存/网络。

### 3.2 现有 section 相关能力

- `LevelChunkSection` 本身是完整的 16³ 数据单元。
- `ChunkAccess.sections` 是整列数组，不是稀疏容器。
- `ChunkSerializer` 的 NBT 以 section 列表存储，但读取/写入仍按整列操作。
- `ChunkHolder.changedBlocksPerSection`、`LevelLightEngine`、`ViewArea` 都按整列高度分配。
- `EntitySectionStorage` 已经按 `SectionPos` 存储实体，但 `PersistentEntitySectionManager` 的可见性和加载状态仍按 `ChunkPos`。
- `ServerLevel.tickChunk` 的随机 tick 已按 section 循环，但入口是整列。
- `ChunkMap.TrackedEntity` 的跟踪距离只计算 X/Z，忽略 Y。

### 3.3 原版跨 chunk feature 的工作方式

原版 feature 不是“拆成多个批次”，而是依靠生成状态分层：

- `ChunkPyramid` 规定 `FEATURES` 需要周围 1 个 chunk 至少处于 `CARVERS`，并允许向周围 1 个 chunk 写方块（`blockStateWriteRadius(1)`）。
- `ChunkGenerationTask.scheduleLayer` 先把依赖半径内的 chunk 推进到前置状态，再执行中心 chunk 的阶段。
- `WorldGenRegion` 持有依赖半径内的邻居 chunk，`getChunk` 按 chessboard 距离和 `directDependencies` 取对应状态。
- `WorldGenRegion.ensureCanWrite` 检查水平写入半径。
- 邻居 chunk 之后执行自己的 `FEATURES`，只放自己的 feature，不会重放当前 chunk 的 feature。
- 结构通过 `StructureStart.placeInChunk` 的 `BoundingBox` 与当前 chunk 可写区域求交，只应用相交的 piece。

结论：原版证明的是“状态分层 + 邻居依赖半径 + 写半径 + 邻居缓存”这套模式可行；但当前调度、依赖和写半径只有 2D，没有垂直维度，也没有 section 级状态。MaxY 必须把这套模式完整抬到 3D，而不是直接拿 `ChunkStatus` 跑在一个 section 窗口上。

## 4. 总体架构

### 4.1 section-first

section 是真实生命周期单位；column 是兼容视图和共享元数据容器。

```text
ServerLevel
 ├─ ColumnStore                每列共享元数据：heightmap、structure start/reference、attachments
 ├─ SectionMap                 3D section 加载/生成/保存
 │   ├─ SectionHolder
 │   ├─ SectionStatus          与 ChunkStatus 相同的阶段序列
 │   ├─ FullSectionStatus      类比 FullChunkStatus
 │   ├─ SectionLevel           类比 ChunkLevel
 │   ├─ SectionGenerationTask
 │   └─ SectionBudget
 ├─ SectionGenerator           3D 生成管线
 │   ├─ Column 级阶段           STRUCTURE_STARTS / STRUCTURE_REFERENCES / BIOMES
 │   └─ Section 级阶段          NOISE / SURFACE / CARVERS / FEATURES /
 │                             INITIALIZE_LIGHT / LIGHT / SPAWN / FULL
 ├─ SectionStore               BlockState/Biome/BlockEntity/Entity/Tick/Light
 ├─ SectionEntityManager       沿用原版实体生命周期，key 改为 SectionPos
 └─ SectionTicker              方块 tick、随机 tick、方块实体、实体
```

### 4.2 生命周期映射

| 原版 chunk 层 | section 层 |
|---|---|
| `ChunkPos` | `SectionPos` |
| `ChunkHolder` | `SectionHolder` |
| `ChunkMap` | `SectionMap` |
| `DistanceManager` | `SectionDistanceManager` |
| `ChunkLevel` / `FullChunkStatus` | `SectionLevel` / `FullSectionStatus` |
| `ChunkStatus` / `ChunkStep` / `ChunkPyramid` / `ChunkGenerationTask` | `SectionStatus` / `SectionStep` / `SectionPyramid` / `SectionGenerationTask` |
| `ChunkTrackingView` | `SectionTrackingView` |
| `LevelChunk` | `LevelSection` 为主，`LevelChunk` 为兼容 facade |
| `LevelTicks` / `LevelChunkTicks` | `SectionTicks` / `LevelSectionTicks` |
| `ChunkSerializer` | `SectionSerializer` |
| `EntityStorage` / `PersistentEntitySectionManager` | section 级实体生命周期 |
| `ClientChunkCache` | `ClientSectionCache` |
| `ChunkEvent.Load/Save/Unload` | section 事件 + 必要的 column 合成事件 |

每个 section 都拥有：

- 生成状态；
- ticket level 和 full status；
- holder/future；
- 加载、卸载、保存、重载生命周期；
- 方块实体、计划刻、随机刻、实体可见性和 tick 状态；
- 光照状态；
- 网络发送/遗忘状态。

## 5. 3D 生成

### 5.1 阶段

column 级阶段每个 column 只执行一次，作为共享元数据：

- `STRUCTURE_STARTS`
- `STRUCTURE_REFERENCES`
- `BIOMES`

section 级阶段每个 section 独立推进，阶段顺序与 `ChunkStatus` 一致：

- `NOISE`
- `SURFACE`
- `CARVERS`
- `FEATURES`
- `INITIALIZE_LIGHT`
- `LIGHT`
- `SPAWN`
- `FULL`

任何 section 都不能跳过阶段直接标记 `FULL`。空 section 也要按完整状态机推进。

### 5.2 SectionStep

`SectionStep` 对应 `ChunkStep`，包含：

- 3D `directDependencies` / `accumulatedDependencies`；
- 3D `blockStateWriteRadius`；
- 当前阶段任务；
- 与 column 级阶段的前置关系。

`SectionGenerationTask` 对应 `ChunkGenerationTask`，只遍历依赖范围内的 3D section，不遍历总高度。

feature 的垂直写范围是 `SectionStep.blockStateWriteRadius` 的 Y 分量，不是独立规则。结构仍使用 bounding box 与 section 求交。

### 5.3 生成器兼容

- 原版 `NoiseBasedChunkGenerator` 和基于原版管线/数据包的地形 mod：走 section-aware 适配层。
- 自定义 `ChunkGenerator`：通过 `SectionAwareChunkGenerator` 接口 opt-in。
- 未接入该接口的生成器：不伪装成 section 生成；要么不启用高度扩展，要么明确采用 column 模式。
- 对“自己管理高度”的 mod（如 Tectonic、ReTerraForged 等）提供 `maxy:no_height_patch` / `maxy:height_override` 标签，让它们接管高度。

## 6. 实体生命周期

section 级实体生命周期严格复用原版 chunk 逻辑：

### 6.1 原版行为

- chunk 卸载：`PersistentEntitySectionManager.processChunkUnload` → `storeChunkSections` 保存实体 → `unloadEntity` 设置 `RemovedReason.UNLOADED_TO_CHUNK` 并清空 level callback → 移除 chunk load 状态。
- chunk 加载：`requestChunkLoad` 读取实体 NBT → `processPendingLoads` 调用 `addEntity` 和 `onAddedToLevel`。
- 实体可见性和 ticking 由 `Visibility` / `FullChunkStatus` 控制。

### 6.2 section 级改造

- `chunkVisibility` → `sectionVisibility`，key 从 `ChunkPos` 改为 `SectionPos`。
- `chunkLoadStatuses` → `sectionLoadStatuses`。
- `requestChunkLoad` → `requestSectionLoad`。
- `processChunkUnload` → `processSectionUnload`。
- `EntityStorage` 改为 section 级读写。
- `EntitySectionStorage` 保留，因为已经按 `SectionPos` 存储。
- 复用 `Visibility` 和 `RemovedReason.UNLOADED_TO_CHUNK`，不新增实体状态。
- 实体跨 section 时仍走 `PersistentEntitySectionManager.Callback.onMove`；目标 section 未加载时，行为等价于原版实体进入未加载 chunk。

## 7. Heightmap

- `Heightmap` 是每列 16×16 的 2D 数据，不是 per-section 数据。
- 不做 per-section heightmap。
- 使用动态/稀疏值域方案：
  - 每列条目数固定；
  - 单个高度值可表示更高 Y；
  - 生成/修改 section 时只更新对应列的值；
  - 不扫描整列，不按总高度分配额外条目。
- `getHeight` / `getBaseHeight` 查询已生成范围内的最高方块；未生成的高段视为空气。

## 8. 存储

采用“列元数据 + section 负载”：

### 8.1 ColumnStore

key：`ChunkPos`

内容：

- heightmap；
- structure start / reference；
- column 级 attachments；
- 其他共享元数据。

### 8.2 SectionStore

key：`SectionPos`

内容：

- block states；
- biomes；
- block entities；
- entities；
- block/fluid ticks；
- light；
- postprocessing；
- section 级 attachments（如需要）。

### 8.3 原则

- 保存/加载只遍历 dirty/active section，不遍历总高度。
- 新世界直接使用新格式，不考虑旧世界迁移。
- 如果某些 mod 依赖 `ChunkDataEvent.Save` 的列级 NBT，可以合成列元数据事件；不把完整 section 列表塞回去。
- section 的 dirty/unsaved 状态独立于 column facade。

## 9. 客户端与网络

- 自定义 section 数据/卸载包，不兼容原版客户端。
- 客户端缓存按 `SectionPos` 组织。
- `ViewArea` / `SectionOcclusionGraph` 只创建相机附近的垂直 section 窗口，或使用稀疏 `RenderSection` 映射。
- 只渲染已接收且处于有效生命周期的 section。
- 实体/方块实体按 section 缓存和卸载。
- 客户端计算量随活动/接收 section 数增长，不随配置高度增长。

## 10. Column 兼容点

### 10.1 源码使用逻辑

`getPersistedStatus` / `getHighestGeneratedStatus` 在原版中的使用分为几类：

1. **生成调度**
   - `ChunkStep.apply` 用 `chunk.getPersistedStatus().isBefore(targetStatus)` 判断是否需要执行阶段，并在完成后设置状态。
   - `ChunkGenerationTask.scheduleChunkInLayer` / `canLoadWithoutGeneration` 用 persisted status 判断 chunk 是否已到目标阶段。
   - 这些是 column 级生成管线的调度依据。

2. **保存/序列化**
   - `ChunkMap.save` 用 `chunk.getPersistedStatus().getChunkType()` 判断是否写入。
   - `ChunkSerializer.write` 用 persisted status 写 `Status` 字段、决定 heightmaps 和 chunk type。
   - `ChunkSerializer.read` 从 NBT 恢复 ProtoChunk 状态。

3. **调试/兼容查询**
   - `ChunkMap.getChunkDebugData` 显示状态。
   - `WorldGenRegion.ensureCanWrite` 用 `getPersistedStatus().getChunkType() == LEVELCHUNK` 决定方块实体创建方式。
   - `BlendingData` 用 `getHighestGeneratedStatus` 判断是否已到 `BIOMES`。

4. **`LevelChunk` 的语义**
   - `LevelChunk.getPersistedStatus()` 无条件返回 `ChunkStatus.FULL`。
   - 也就是说，原版任何持有 `LevelChunk` 的代码都认为它是已完成的完整 chunk。

### 10.2 决定

- **`SectionStatus` 是真实状态，column facade 的状态不参与 section 调度。**
- **`LevelChunk` facade 的 `getPersistedStatus()` 返回 `ChunkStatus.FULL`。**
  - 保持与原版 `LevelChunk` 一致。
  - 避免 mod/原版代码把已加载的 column 当成未生成 chunk。
- **column facade 只在 column 级生命周期完成后暴露。**
  - column 级元数据（structure starts/references、biomes、heightmap 等）必须已经可用。
  - section 的 `SectionStatus` 独立存在，不通过 `LevelChunk.getPersistedStatus()` 表达。
- **`getHighestGeneratedStatus()` 继续按 column 级状态和 below-zero retrogen 逻辑计算。**
  - 它只服务 column 级 blending 等逻辑，不用于 section 生成调度。
- **`getSections()` 作为 dense 占位视图。**
  - 内部代码一律使用稀疏 `SectionAccess`，不调用 `getSections()`。
  - 如果原版或 mod 调用 `getSections()`，固定返回原版世界范围的 dense 数组，长度等于 `level.getSectionsCount()`。
  - dormant 位置用空 `LevelChunkSection` 占位，不触发整列物化，也不从 `SectionStore` 加载整列数据。
  - 需要 dormant 已保存数据的调用方应走 `getBlockState`/`getFluidState` read-through。
- **原版整列保存路径不作为 section 存储路径。**
  - `ChunkMap.save` / `ChunkSerializer.write` 的整列逻辑只用于 column 元数据兼容和事件合成。
  - section 数据一律走 `SectionStore`，不依赖 `getPersistedStatus()` 决定是否写入。
- **section 生成调度不使用 `ChunkGenerationTask` 的 column 状态判断。**
  - column 级阶段单独调度；section 级阶段使用 `SectionGenerationTask` 和 `SectionStatus`。

### 10.3 结论

- 对“已加载 column”的兼容语义：`LevelChunk` 是 FULL。
- 对“section 生成进度”的真实语义：看 `SectionStatus`。
- 对“旧 API 需要整列数据”的兼容：`getSections()` 返回原版 dense 数组，dormant 位置为空占位，不物化。
- 这样既保持原版 `LevelChunk` 的契约，又不会让 column 状态污染 section 生命周期。

## 11. 实施阶段

### P0 契约与测量（约 2-3 天）

- 固化 `SectionStatus` / `FullSectionStatus` / `SectionLevel` 语义。
- 固化 column facade 兼容点。
- 建立 timings、section 调试渲染、自由相机。
- 记录原版在 1024 高度下的行为基线。

### P1 3D 生命周期骨架（约 1-2 周）

- `SectionPos` 级 `SectionHolder` / `SectionMap` / `SectionDistanceManager`。
- section ticket、full status、加载/卸载/保存生命周期。
- 稀疏 section 容器，替换内部整列数组。
- column facade 骨架。

### P2 Column 元数据与 Section 加载（约 1-2 周）

- `ColumnStore`：heightmap、structure、biomes、attachments。
- `SectionStore`：方块、群系、方块实体、实体、tick、光照。
- section 级实体生命周期、方块实体、计划刻、随机刻。
- 生成阶段可暂不接入，但不能用伪 section 生成冒充。

### P3 完整 3D 生成（约 2-4 周）

- column 级阶段：structure starts/references、biomes。
- section 级阶段：noise、surface、carvers、features、light、spawn、full。
- `SectionStep` 的 3D 依赖和写半径。
- 结构 bounding box；feature 垂直写半径。
- 生成顺序确定性；不同加载顺序结果一致。

### P4 客户端与网络（约 1-2 周）

- section 包、section 卸载、客户端 section 缓存。
- 垂直渲染窗口/稀疏 `RenderSection`。
- 实体/方块实体 section 同步。

### P5 测试、工具与兼容（约 1-2 周）

- 1024 vs 2048 成本对比。
- 生成顺序确定性测试。
- 原版地形对照。
- 实体卸载/重载测试。
- 常见世界生成 mod 兼容测试。
- 自由相机和 section 边界可视化。

## 12. 验收标准

- 增加配置高度或 section 数量，不增加单个活动 section 的加载、生成、tick、保存、网络成本。
- 不同顺序生成同一组 section，结果一致。
- 原版地形在原始生成范围内与同 seed 一致。
- 每个 section 都完整走原版阶段，不跳过 `STRUCTURE_STARTS` / `BIOMES` / `FEATURES` / `LIGHT` 等。
- 实体 section 卸载/重载行为与 chunk 一致，无丢失、无重复。
- 方块实体、计划刻、随机刻、光照都随 section 生命周期正确启停。
- 客户端只处理收到的 section，不分配总高度数组。
- `LevelChunk` 兼容视图保持原版 `getPersistedStatus() == FULL` 语义。
- 依赖 `getSections()` 的 mod 看到原版大小的 dense 数组；dormant 位置是空占位且不触发物化。

## 13. 风险

- 3D 生成管线工作量大，尤其是 noise/surface/carver/feature 的 section 化。
- 原版和 mod 对 `LevelChunk` 的整列假设很多，兼容 facade 需要严格测试。
- `getSections()` 返回的 dormant 空占位与 read-through 数据不同；必须明确边界。
- 结构跨 section、feature 跨 section 的确定性需要重点验证。
- 光照、heightmap、实体跨 section 是 bug 高发区。
- 自定义生成器无法强制 section 化；只能 opt-in 或不支持。
- 1024 高度下原版客户端/服务端行为的边界情况仍然需要测试，即使不考虑原版客户端。

## 14. 待定但不阻塞

- feature 的默认垂直写半径数值（建议从 1 个 section 开始，按 `SectionStep` 配置）。
- section 激活半径、模拟半径、每 tick 预算。
- `ChunkEvent` 的 section 事件命名和 column 合成策略。
- 自定义生成器 opt-in 接口的具体签名。
- 旧 API dense 占位/read-through 的开关粒度：全局、维度、mod 或 column。
