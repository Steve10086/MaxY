# MaxY 设计文档

> 本文档与 `docs/readme.txt` 是项目的唯一目标权威。实现状态、测试结果、交接摘要和任务计划不得覆盖本文档；派生文档只能描述“当前实现/方案/证据”，不能把自身状态当成设计目标。设计变更必须直接修订本文档，并说明变更原因。

## 1. 目标与边界

### 1.1 目标

- 突破原版按维度配置的世界高度限制，demo 目标高度上限为 4096，测试验证到 2048。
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
8. 光照采用 column 级天空光 + chunk-like block light 模型：demo 默认露天；方块是否露天需要向上搜索；同 column 其他 section 无阻挡时按 column 天空光处理，否则按被阻挡状态处理；卸载 section 的 block light 按原版 chunk 卸载语义移除/恢复；column 中活动 section 变化会触发该 column 全部 section 的光照更新。
9. `getSections()` 固定返回原版世界范围的 dense 数组，长度等于 `level.getSectionsCount()`；未加载位置用空 `LevelChunkSection` 占位，不触发整列物化，也不进入“兼容模式”。需要未加载 section 数据时通过 section 生命周期访问接口/按需加载，而不是直接读整列数组。
10. 客户端渲染必须评估 Sodium/Iris 兼容性。Sodium/Iris 兼容模式允许客户端保留 column facade + dormant 空 section 的 air proxy，不把“客户端 section-absent 渲染/不分配总高度数组”作为强制验收；standalone 模式才追求稀疏 section 渲染。P4 的工作量必须包含兼容层评估，不能按纯 vanilla 渲染估算。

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

### 4.3 Section 生命周期模型：采用严格原版结构（方案 A）

方案 A 已选定；方案 B 不再作为正式实现候选。P1/P2 及后续实现必须以原版 chunk 生命周期结构为语义基准。

- 以 `SectionMap` / `SectionHolder` / `SectionDistanceManager` / `SectionLevel` / `FullSectionStatus` / `SectionStatus` 对应原版 `ChunkMap` / `ChunkHolder` / `DistanceManager` / `ChunkLevel` / `FullChunkStatus` / `ChunkStatus`。
- `SectionMap` / `SectionHolder` / `SectionDistanceManager` 是 ticket、加载、full status、卸载的唯一权威；`activeCounts`/`activeByChunk` 只能作为派生统计或 tick 缓存，不能作为状态来源。
- 未物化 section 没有 section data；ticket source 位置由 `SectionHolder` 行承载，传播得到的位置只保留 level（见 4.4）。需要数据时按原版 `getChunk(..., require=true)` 语义 load-on-access（`SectionRuntime.ensureSection`）；存在真实玩家视图时，视图外的访问只能返回已有 holder，不得新建 holder/ticket/materialization（严格视图距离）。
- 不新增 dormant 状态或 read-through 语义；`DormantSectionHolder` 及其 BitSet/read-through 路径必须删除。
- pending 数据载体允许存在。原因：原版生成流程存在跨区段数据（一个区段的生成结果需要写入相邻的、尚未生成或未加载的区段），必须有载体保存这些 pending 数据，因此保留 `PendingWriteData`（随存储保存的跨区段待写数据）。视图区段的异步磁盘读取同样需要等待队列（`awaitingDiskLoad` / `diskReady`）。这些载体不是 section 生命周期的状态来源，holder 状态仍只由 `SectionMap` / `SectionHolder` / `SectionDistanceManager` 决定。
- 复用原版 full status 驱动 tick/entity/BE/light/network 生命周期；block/fluid/BE/write/biome 访问必须经过 `ensureSection`。
- `getSections()` 仍返回原版大小的 dense 数组，未加载位置用空 `LevelChunkSection` 占位，不因该调用物化整列。
- 代价：代码量大、3D ticket 体积、与原版 column 系统耦合、需要重写实体/tick/light 的部分管理器；这些成本按 P1-P4 显式计入。

方案 B（保留 column 骨架的轻量覆写）被否决的原因：它无法在已加载 column 内可靠表达部分 section absent，最终会把空气壳/read-through 变成语义状态，违背 `design.md` 1.1 和 4.1。方案 B 只保留为历史对比，不得再作为发布路径。

### 4.4 D4 section holder 表：稀疏 source-row 结构

D4/P1-P2 采用稀疏 source-row 结构，避免为纯传播位置分配 holder：

- `SectionDistanceManager` 用 26 邻域 BFS 计算 level；BFS 在 `FULL_SECTION_LEVEL` 停止，传播到的位置记录在紧凑 `levels` 表中，不创建 `SectionHolder`；
- `SectionMap` 只保存 holder 表，`SectionHolder` 只由 ticket source 在可见/可加载 level 上创建；holder 行同时承载 level、status/future 和引用计数；
- level `<= FULL_SECTION_LEVEL` 且 column 已加载的 source section 才允许物化；holder 行存在不等于 section 已物化；
- source ticket 消失后，holder 进入 pending unload；不再需要为 level 34..44 保留空 holder 行；
- `ensureSection` 是 load-on-access 入口；存在真实玩家视图时，视图外访问不得新建 holder/ticket/materialization。ACCESS 仍是有界租约，刷新由真实访问触发；
- tick 每轮会 `purgeExpiredTickets` 遍历 ticket source；`dirty` 为空时不做全量 BFS，也不遍历完整 holder 表；ticket source 变化时从 source 全量重算 BFS。当前性能符合预期，遍历暂不进一步优化。
- P3 若需要生成依赖行，可在同一 sparse 基础上扩展；P1/P2 不预设 P3 生成步骤。

该结构保留了 `SectionMap`/`SectionHolder`/`SectionDistanceManager` 的权威边界，但以 source-only holder 降低空闲内存和扫描成本；D4 失败的全 holder-ring 候选已归档，不再作为发布路径。

**当前实现状态（P1/P2 门禁）**：P1/P2 门禁已通过并关闭（2026-11-09）。L-A 核心、`ColumnStore`/`SectionStore` 存储、稀疏 source-row holder、view/simulation 分层、tick/entity/BE/light 生命周期证据均已落地。当前证据：111/111 单元测试、74/74 GameTest；客户端 autotest `PASS_WITH_WARNINGS`，严格 freecam 断言通过；`/maxy selftest` 26 passed / 0 failed，`persisttest setup → restart → check` PASS，`loadtest 500` PASS；H3a/H3b view18 性能证据已记录。Sodium/Iris 仅按游戏内人工测试验收，不纳入自动门禁；P4 standalone 仍不声明完成。P3 已解除 P1/P2 门禁冻结，但尚未开始实现。

### 4.5 View distance 与 simulation distance 分层

真实玩家的 section 状态按三层 source 计算：

- **VIEW**：`viewDistance` 决定已加载/物化的 section，holder level 为 `FULL_SECTION_LEVEL`；垂直半径沿用 view 的垂直半径；
- **ENTITY SIMULATION**：`simulationDistance` 决定 entity ticking，水平/垂直半径均按同一个 `SD` 逻辑裁剪，holder level 为 `ENTITY_TICKING_LEVEL`；
- **BLOCK SIMULATION**：`simulationDistance + 1` 决定 block ticking，水平/垂直半径均按同一个 `SD+1` 逻辑裁剪，holder level 为 `BLOCK_TICKING_LEVEL`；
- simulation 半径始终与 view 半径取交集；`SD > VD` 不产生视图外加载；
- `SD < VD` 时，SD 外但 VD 内的 section 保持 loaded/materialized，但不 entity/block ticking；
- `SD == VD` 或 `SD > VD` 时，整个已加载 view 范围保持 entity/block ticking；
- forced chunk、ACCESS lease、H1/H2 和 freecam strict-view 语义不变；
- 通用 UUID view 仍可作为测试/工具视图，但真实玩家必须走上述分层路径。

测试需要覆盖 `SD < VD`、`SD == VD`、`SD > VD`，以及垂直方向的 entity/block/view-only 边界。

### 4.6 代码级 section 访问契约（2026-11-12）

性能测试不是验收依据：区段加载量是 column 的 1/16，当前最重的 tick/entity/network 已按区段走，剩余高度循环即使到 2048 也可能测不出差异。因此本节把“高度无关”固化为**代码级硬约束**，由静态扫描和 code review 执行，而不是由 benchmark 执行。

适用范围：`com.maxy.section`、`com.maxy.network`、`com.maxy.event` 等生产逻辑。外部兼容适配层（vanilla/Sodium/Iris 签名要求的 dense 数组、full light packet 等）是唯一例外，必须集中在 `@VanillaCompat` 注解文件或独立包，内部逻辑不得调用。

- **C1 迭代域**：任何 column 级扫描只能遍历“已加载区段集合”（loaded/materialized/active 按操作语义选择）；不得遍历 `0..sectionsCount` 或 `minSection..maxSection`。集合应通过 `LoadedSectionSet`/`SectionView` 暴露，只提供 `forEachLoaded`、`size`、`contains`，不提供整列计数/数组。
- **C2 禁止整列实例化**：不得一次性 `new LevelChunkSection[H]`；chunk load 不得反序列化全部 section；save 不得编码全部 section。section payload 只能按 `SectionPos` 走 `SectionStore`。
- **C3 禁止整列 section 级信息访问**：不得为了单个 section 读取整列 `getSections()`、整列 block-entity map、整列 tick 容器、整列 light section、整列 mask/snapshot；需要列级内容时只允许“一次列扫描 + 按 section 分桶”，且扫描对象必须是已加载内容。
- **C4 兼容例外**：`getSections()` dense 占位数组、`ClientboundLevelChunkWithLightPacket` 的 full light、vanilla 线格式要求的 dense mask 只允许存在于外部适配层；适配层不得被内部逻辑复用。
- **C5 执行**：静态契约扫描（禁止模式 + `@VanillaCompat` allowlist）+ 运行时 `LoadedSectionSet` guard；性能数据只作为 smoke/趋势，不作为通过条件。

这与 10.2 的关系：10.2 的 dense `getSections()` 仍是外部兼容契约，不是内部访问许可；与 9.1 的关系：full light packet 仍是 Sodium/Iris 兼容模式的外部协议例外，不豁免内部的全列序列化。若要求连外部 dense 数组也禁止，必须显式修订 9.1/10.2，并重新评估 Sodium/Iris 兼容成本。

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

- 生成器兼容通过一组 MaxY API 接入（`com.maxy.api`，当前为 `MaxYApi` 与 `ColumnNoiseWindow` 等），不完整代理原版 `ChunkGenerator`。
- 原版 `NoiseBasedChunkGenerator` 和基于原版管线/数据包的地形 mod：通过上述 API 走 section-aware 适配。
- 未接入 API 的生成器：不伪装成 section 生成；要么不启用高度扩展，要么明确进入 column 兼容模式（fail closed）。
- “自己管理高度”的 mod（如 Tectonic、ReTerraForged 等）的接管方式（设想为 `maxy:no_height_patch` / `maxy:height_override` 标签）尚未实现，待 API 设计确定后再定。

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

### 7.1 Light 模型

光照分为天空光和 block light 两部分，必须与 section 生命周期一致：

- **天空光按 column 处理**：
  - demo 默认露天，不额外区分维度/群系；
  - 每个 column 固定 16×16 天空光 map，记录当前最高已加载遮挡/露天边界；每个 section 的方块是否露天只由已加载 section 的遮挡决定；
  - 向上搜索同 column 的其他已加载 section；未加载 section 等价空气，不得读取 `SectionStore`/`SectionData.section` 来计算天空光；
  - 原有设计为 section 加载只扫描 `map[x,z] < sectionMinY` 的列；为了确保 section 卸载/恢复后的边界稳定，决定改为只跳过 `currentSourceY > sectionMaxY` 的列（即扫描 `currentSourceY <= sectionMaxY` 的列），仍保持未加载 section 等价空气、不得读取 `SectionStore`/`SectionData.section`；section 卸载移除贡献并向下搜索新的最高已加载 section；只有整列卸载才清空 map；
  - 如果同 column 其他已加载 section 没有阻挡，按 column 天空光处理；如果有阻挡，按被阻挡状态处理。
- **Block light 参考原版 chunk 逻辑**：
  - section 卸载时按原版 chunk 卸载语义移除/禁用该 section 的光照数据与光源贡献；
  - section 重新加载时恢复已保存的 light 数据/光源并重算受影响邻居；
  - 被卸载 section 的光源不再照亮仍 active 的相邻 section；
  - section disable 通过 `LayerLightSectionStorage` 的 section 状态实现，light 线程操作经 mailbox 串行化；不得依赖 source scan 作为主禁用路径。
- **column 级失效**：
  - `SectionSkyLightSources` 是天空光 source 的唯一权威；模型只维护已加载 section 和每个 column 的 `sourceY`，只产生 dirty column，不直接调用 light engine；
  - section 生命周期桥接层在模型变化后通过原版 `LevelLightEngine.checkBlock` 处理 dirty column，由原版 `SkyLightEngine.updateSourcesInColumn` 完成 column 级传播；
  - 不手工 reset/rebuild DataLayer，不保留独立 sky scheduler；section/chunk 变化只改变模型输入；
  - 这是光照成本与高度完全解耦的显式例外，必须计入性能模型。
- **客户端**：Sodium/Iris 兼容模式继续 air proxy；当前 section 更新通过原版 `ClientboundLevelChunkWithLightPacket` 发送，携带完整 block/sky light（light mask 为 null），客户端不直接写 DataLayer，仍由原版 `LevelLightEngine` 数据路径消费；不替换 `ViewArea`/Sodium 渲染图；光照同步不能假设客户端存在 section-absent 渲染。该路径已作为当前 light 设计闭合；P4 standalone 自定义 section 包不得据此假定携带 light。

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
- block light（sky light 由 `SectionSkyLightSources` 模型和原版 light engine 重建，不存入 section 负载）；
- postprocessing；
- section 级 attachments（如需要）。

### 8.3 原则

- 保存/加载只遍历 dirty/active section，不遍历总高度。
- 新世界直接使用新格式，不考虑旧世界迁移。
- 如果某些 mod 依赖 `ChunkDataEvent.Save` 的列级 NBT，可以合成列元数据事件；不把完整 section 列表塞回去。
- section 的 dirty/unsaved 状态独立于 column facade。

## 9. 客户端与网络

客户端渲染必须区分两种模式，不能把“自定义 section 渲染”当成唯一方案：

### 9.1 Sodium/Iris 兼容模式

- 保留原版 column facade；客户端 `LevelChunkSection[]` 保持 dense、非 null。
- 未加载/未物化 section 用空 `LevelChunkSection` 占位，即 air proxy；不实现 section-absent 渲染。
- 不替换 `ViewArea`/`SectionOcclusionGraph`/Sodium `RenderSectionManager`。
- 客户端 light 由 `LevelLightEngine` 数据路径消费；section 模型不得直接写客户端 DataLayer；Sodium/Iris 实际消费需外部运行时验证，不能用 air proxy 测试冒充兼容验收。
- 客户端高度解耦不作为该模式的强制验收。

### 9.2 Standalone section-first 模式

- 自定义 section 数据/卸载包，不兼容原版客户端。
- 客户端缓存按 `SectionPos` 组织。
- `ViewArea` / `SectionOcclusionGraph` 只创建相机附近的垂直 section 窗口，或使用稀疏 `RenderSection` 映射。
- 只渲染已接收且处于有效生命周期的 section。
- 实体/方块实体按 section 缓存和卸载。
- 客户端计算量随活动/接收 section 数增长，不随配置高度增长。

### 9.3 约束

- P4 的估算必须包含 Sodium/Iris 兼容层评估；不能按纯 vanilla 渲染估算 1-2 周。
- 如果要求“客户端 section-absent 渲染”和“Iris/Sodium 同时兼容”，必须做双模式、内部桥接 Sodium 或 fork，代价显著高于原 P4 估算。
- 网络初始整列包与 section 更新包的兼容边界必须在实现前明确；不能假设原版客户端/Sodium 会自动理解 section 卸载。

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
- **`getSections()` 固定为原版世界范围的 dense 占位视图。**
  - 内部代码一律使用稀疏 `SectionAccess`，不调用 `getSections()`。
  - 原版或 mod 调用 `getSections()` 时，返回长度等于 `level.getSectionsCount()` 的 dense 数组；未加载/未物化位置用空 `LevelChunkSection` 占位。
  - `getSections()` 不触发整列物化、不进入兼容模式、不读取 `SectionStore` 整列数据。
  - 需要未加载 section 的真实数据时，必须通过 section 生命周期访问接口/按需加载，不能依赖直接读取 dense 数组。
- **原版整列保存路径不作为 section 存储路径。**
  - `ChunkMap.save` / `ChunkSerializer.write` 的整列逻辑只用于 column 元数据兼容和事件合成。
  - section 数据一律走 `SectionStore`，不依赖 `getPersistedStatus()` 决定是否写入。
- **section 生成调度不使用 `ChunkGenerationTask` 的 column 状态判断。**
  - column 级阶段单独调度；section 级阶段使用 `SectionGenerationTask` 和 `SectionStatus`。

### 10.3 结论

- 对“已加载 column”的兼容语义：`LevelChunk` 是 FULL。
- 对“section 生成进度”的真实语义：看 `SectionStatus`。
- 对“旧 API 需要整列数据”的兼容：`getSections()` 返回原版大小的 dense 占位数组，不整列物化；需要真实未加载数据时走 section 生命周期访问接口。
- 这样既保持原版 `LevelChunk` 的数组契约，又不会让 column 状态污染 section 生命周期，也不保留整列物化接口。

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

### P4 客户端与网络（原估 1-2 周，需按兼容模式重估）

- section 包、section 卸载、客户端 section 缓存。
- 垂直渲染窗口/稀疏 `RenderSection`（standalone 模式）。
- 实体/方块实体 section 同步。
- Sodium/Iris 兼容模式：column facade + air proxy，不替换 Sodium 渲染图；评估双模式/桥接/fork 成本。
- 原 1-2 周估算没有包含光影兼容，不能作为最终估算；至少需要单独做 Sodium/Iris 兼容验证和双模式设计。

### P5 测试、工具与兼容（约 1-2 周）

- 1024 vs 2048 成本对比。
- 生成顺序确定性测试。
- 原版地形对照。
- 实体卸载/重载测试。
- 常见世界生成 mod 兼容测试。
- 自由相机和 section 边界可视化。

### P6 1.0.0 正式版（约 4-6 个月，按里程碑重估）

目标：

- 坐标范围：世界的 X、Y、Z 三个方向使用相同的有效范围，均为 ±1,000,000。维度的高度上下限由该范围决定，不再受原版 Y 范围限制。
- 高度无关：在该范围内，单个区段的加载、生成、tick、保存、网络和渲染成本不随其所在高度增加。
- 无限向下：任意深度的区段都能按确定的规则生成，生成结果与区段加载顺序无关。
- 无限向上：任意高度都可以放置和破坏方块，实体可以在任意高度活动、保存和重载。
- 三圈视距：玩家的加载范围分为三个互不重叠的区域，每个区段只按所在区域的规则处理，区域之间互斥：
  - 内圈：范围是原版视距。范围内的所有区段完整生成并加载，是唯一被模拟（tick）的区域；
  - 外圈：范围内、内圈以外的区段只生成并加载玩家可见的区段；外圈以内不执行固定加载包含地表区段的逻辑；
  - 超距离：外圈以外、超距离以内的区段只生成包含地表的区段，以及其上的空气区段；范围外的区段不生成。
- 视距参数：内圈、外圈、超距离三个距离在视频设置中以滑条设置，内圈滑条即原版视距滑条。原版视距取三者中的最大值，用于向服务端请求并由客户端绘制。外圈默认 10，超距离默认 15。各圈的竖直范围与其水平距离一致。模拟范围不超过内圈。
  - 外圈小于内圈时，外圈的规则取消；超距离小于外圈时，超距离的规则取消。
- 存档：1.0.0 的存档记录坐标范围和存储格式版本；后续版本读取 1.0.0 存档时，范围内的坐标结果不变。
- 客户端：Sodium 与 Iris 的渲染在新的高度范围内保持可用。

验收：

- 在该范围内的任意位置，方块放置、破坏、流体、光照、实体移动和存档重载的结果正确。
- 同一种子下，不同的区段加载顺序产生相同的生成结果。
- 内圈完整生成，外圈只生成可见区段，超距离只生成地表区段，三圈之间没有重叠。
- 原版地表范围内的地形与同种子的原版一致。
- 服务端内存与 tick 成本只随已加载区段数增长，同一视距下在原点和远离原点的位置数值同级。

## 12. 验收标准

- 增加配置高度或 section 数量，不增加单个活动 section 的加载、生成、tick、保存、网络成本。
- 不同顺序生成同一组 section，结果一致。
- 原版地形在原始生成范围内与同 seed 一致。
- 每个 section 都完整走原版阶段，不跳过 `STRUCTURE_STARTS` / `BIOMES` / `FEATURES` / `LIGHT` 等。
- 实体 section 卸载/重载行为与 chunk 一致，无丢失、无重复。
- 方块实体、计划刻、随机刻、光照都随 section 生命周期正确启停。
- standalone section-first 模式下，客户端只处理收到的 section，不分配总高度数组；Sodium/Iris 兼容模式允许 column facade + air proxy，不满足该条，作为显式例外。
- `LevelChunk` 兼容视图保持原版 `getPersistedStatus() == FULL` 语义。
- `getSections()` 返回原版大小的 dense 占位数组，不整列物化；依赖未加载 section 真实数据的 mod 必须使用 section 生命周期访问接口或进入明确的兼容适配，不能依赖整列物化。

## 13. 风险

- 3D 生成管线工作量大，尤其是 noise/surface/carver/feature 的 section 化。
- 原版和 mod 对 `LevelChunk` 的整列假设很多，兼容 facade 需要严格测试。
- `getSections()` 返回 dense 占位数组，与未加载 section 的真实数据不同；依赖整列真实数据的 mod 需要显式兼容适配，不能假设无成本。
- section 生命周期模型已按 4.3/4.4 选定严格原版结构并采用稀疏 source-row 实现；P1/P2 门禁已关闭。Sodium/Iris 仅按游戏内人工测试验收，P3/P4 仍未完成，不能因此声称完整设计级生命周期完成。
- Sodium/Iris 客户端渲染与 section-absent 渲染不兼容；P4 必须包含兼容模式/双模式/桥接或 fork 的成本，原估算偏低。
- 结构跨 section、feature 跨 section 的确定性需要重点验证。
- 光照、heightmap、实体跨 section 是 bug 高发区。
- 自定义生成器无法强制 section 化；只能 opt-in 或不支持。
- 1024 高度下原版客户端/服务端行为的边界情况仍然需要测试，即使不考虑原版客户端。

## 14. 待定但不阻塞

- feature 的默认垂直写半径数值（建议从 1 个 section 开始，按 `SectionStep` 配置）。
- section 激活半径、模拟半径、每 tick 预算。
- `ChunkEvent` 的 section 事件命名和 column 合成策略。
- 自定义生成器 opt-in 接口的具体签名。
- section 生命周期模型的 P3 生成依赖行如何从当前稀疏 source-row 扩展（见 4.3/4.4）。
- Light column dirty 队列的具体预算、天空光向上搜索算法和 block light 的 section 卸载/恢复 API。
- Sodium/Iris 兼容模式与 standalone section-first 模式的选择/双模式策略。
- `getSections()` dense 占位下，依赖整列真实数据的 mod 的兼容适配接口。
- 旧 API 兼容模式的开关粒度：全局、维度、mod 或 column。
