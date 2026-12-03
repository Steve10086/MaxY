# 服务端与世界高度脱钩审计（2026-11-29）

范围：服务端（客户端区块 A5 另计）。方法：对 `src/main/java` 里 `getSectionsCount`、`getMinSection`、`getMaxSection`、`getMinBuildHeight`、`getMaxBuildHeight`、`getHeight()`、`getSectionIndex`、`getSections()` 的全部出现逐项分类（非客户端、非 GameTest 约 230 处），再对原版（NeoForge 21.1.265 合并源码）里读取区块区段数组、后处理数组、光照区段的位置逐项核对。结论先说：**没有做到完全脱钩，下面的 D 类是仍然依赖世界高度的项。**

分类：
- **A 已去除**：依赖高度，本轮改掉并有测试或实测。
- **B 有界且不随世界高度**：上界是别的常量（噪声窗口 2048、视距、高度带、查询范围），不是世界高度。
- **C 常数或可忽略**：只是读取高度或每列固定 256 项。
- **D 仍随高度**：真实依赖，未处理，记录原因。

## A 已去除

| 位置 | 原来 | 现在 |
|---|---|---|
| `ChunkAccess.sections` | 长度 = 区段数 | 长度 0，区段在 `SectionTable`（按 Y） |
| `ChunkAccess.postProcessing` | 长度 = 区段数 | 长度 0，按 Y 的映射 |
| `ChunkHolder.changedBlocksPerSection` | 长度 = 区段数 | 长度 0，按 Y 的映射（abyss 堆快照 16 字节/个） |
| `ProtoChunk` 预分配区段（`replaceMissingSections`） | 每个区块 N 个空区段 | 不分配；读不存在的区段得空气，写空气不分配 |
| 卸载一列时清理 `generatedBlockEntities`、`writeProvenance`、`pendingWorldWrites` | 按 Y 从最低到最高探测 | `ColumnKeyIndex` 按列查键 |
| 卸载/加载/停放一列时清理延迟写总线四张表 | 按 Y 从最低到最高探测 | 同上 |
| `SectionSkyLightSources.computeDarkTop` | 从世界顶部或固定 Y 起扫 | 从最高的洞穴层往下扫（`SkyLayers`） |
| `SectionSkyLightSources` 已加载区段集合 | 位集按槽位 | `IntAVLTreeSet`，只含已加载的 Y |
| `ChunkAccess.getHighestFilledSectionIndex`、`isSectionEmpty`、`isYSpaceEmpty`、`findBlocks`、`findBlockLightSources` | 遍历每个区段（会分配） | 只遍历表里已有的区段 |
| `ChunkSerializer.write` 的整列区段数组（PROTOCHUNK） | 每个未持有的下标新建一个区段 | 一个共享的空区段（仍是一个整列长度的引用数组，见 D1） |

## B 有界且不随世界高度

| 位置 | 依赖什么 | 上界 |
|---|---|---|
| `VanillaSectionFeatureDecoration.sampleChunkBiomes`（装饰生物群系采样） | 噪声设置的高度 | `min(世界, noiseSettings.height)`，每个区块一次并缓存；噪声窗口限制 2048 |
| `ColumnHeightmapSampler`（列元数据） | 噪声窗口 | `ColumnNoiseWindows.forColumn` 的窗口，≤ 2048 |
| `FarRingSections.compute` | 视距 | 以相机为中心 ±(reach+shell)，再与世界范围取交 |
| `SectionRuntime.updateView`、`verticalRadius` 等 | `getSectionsCount` | 只用于 `min(区段数, CAP)` 的垂直视距上限，CAP=64 |
| `SectionRuntime.createForcedView` / `forcedViewCenterSection` | 世界范围 | 钳制一个中心 Y，不循环 |
| `SnowAndFreezeFeatureMixin` 向下扫描 | 高度带 | 从高度图往下到带底，不到世界底 |
| `PoiManagerMixin.getInRange`、`getInSquare`、`ensureLoadedAndValid` | 查询的横向范围 | 生成带内为带；否则 `[pos.y - distance, pos.y + distance]`（`ensureLoadedAndValid` 用 offset），与 `getInRange` 的球一致；`getInChunk` 无范围，只被它们调用 |
| `ColumnNoiseWindow`（生成） | 每列 ≤ 2048 | 生成侧设计上限，不是脱钩 |

## C 常数或可忽略

- `SectionRuntime` 日志里的 `getMinBuildHeight/getHeight`（735 行）、`initializeHeightmaps`、`updateHeightmapsForSection`（每列 256 项，只读最小建筑高度）、`VanillaSectionGenerationSession.fillFlatSection`（16 层）、`ColumnMetadata` 构造（只存最小/最大区段）。
- `ColumnSectionIndex.materializedIndexes`：位集，每区段 1 位（128 区段 16 字节）。
- `SectionRuntime.getLoadProof`：遍历活动列，`capacity` 只是展示值。
- 高度图（`Heightmap`、`ChunkSkyLightSources` 的 `BitStorage`）：位宽 `ceillog2(高度 + 1)`，随高度取对数，每列 256 项；这是 A3，未改。
- `PortalForcerMixin`、`TierEndMixin`、`FeatureTierMixin`：读最小/最大建筑高度作边界，不循环。
- 命令与自检（`MaxYCommands`、`LightScanCommand`、`selftest`）：开发用，不在游戏循环里。

## D 仍随高度（评估后保留）

这些项每次的代价是“每个区块或每个包一次，整列长度的引用数组或若干次哈希查找”，没有常驻内存，也不随玩家数增长。逐项记录为什么保留。

| # | 位置 | 怎么随高度 | 频率 | 处理 |
|---|---|---|---|---|
| D1 | `ColumnSections.denseSnapshot` / `denseSnapshotPostProcessing` | 分配整列长度的引用数组（约 4 字节/项），不再分配区段对象 | PROTOCHUNK 保存（未到 FULL 就卸载的区块）、关掉区段网络同步的区块包、光照初始化兜底分支 | 保留。原版序列化器按整列数组写，去掉要改写 `ChunkSerializer.write` 的整个区段循环 |
| D2 | `ChunkSerializer.read` 的临时数组 | **已处理**：没有存储区段的读取（所有 LEVELCHUNK，MaxY 剥掉了区段负载）数组长度为 0 | 每个区块读取一次 | 仍有整列长度临时数组的只剩带区段数据的 PROTOCHUNK 读取（需要它装区段） |
| D3 | 原版 `ClientboundLightUpdatePacketData` 构造函数 | 循环 `getLightSectionCount()`，每个光照区段查两次数据层（哈希查找） | 每个发出的区块光照包、每个 `flushLightChanges` 光照包 | 已改（2026-12-03）：稀疏区块的光照包只询问持有区段周围（Y−1..Y+1）和两端的光照区段，`ClientboundLightUpdatePacketDataMixin` 在两个掩码都给出时让整段循环变空、按 `nextSetBit` 直接访问点名区段。早先“只看已加载区段”的版本漏掉底部天光层；这次候选集包含两端，并有 GameTest（`lightPacketOfHeldSectionsEqualsFullLoop`）与完整循环逐项对比 |
| D4 | 原版 `ChunkSerializer.write` 的光照区段循环 | 每个光照区段取一次数据 | 只有 PROTOCHUNK 保存（LEVELCHUNK 已被 `maxy$skipLightStart/End` 跳过） | 保留，原因同 D3，且缩小范围会让 `isLightOn` 标记与保存的光照不一致 |
| D6 | `UpgradeData` | `new int[getSectionsCount()][]` | 只在升级旧存档区块时 | 保留，不在常规路径 |
| D7 | 高度图位宽 | `ceillog2(高度 + 1)`，对数增长 | 每个区块 | 保留（A3）：数组长度固定 256，位宽随高度多一两位 |
| D8 | 装饰生物群系采样 | 随噪声设置高度线性，≤ 2048 | 每个区块的装饰一次，有缓存 | 保留：受噪声窗口限制，不随维度高度 |

## 更新（2026-12-02）：高度曲线实测后对 D 类的修正

按目标高度（125,000 个区段）实测后，D1 和 D4 不是「评估后保留」：保存没到 FULL 就卸载的 ProtoChunk 是 walk 中最大的耗时来源（6.5 万高度时 walk 中 tick 48.5 ms，25 个栈采样 23 个在 `ChunkSerializer.write`）。已改为稀疏区块只写它持有的区段；D3（光照包的逐区段查询）在实测高度曲线上没有显现，仍保留。另外发现并修掉两处审计里没有列出的：原版 BIOMES 步骤（`ownsBiomes` 判定错误）和原版自然刷怪的随机 Y。结果见 roadmap 的「高度曲线」。

## 未审计

- 其它 mod 对 `getSections()` 的调用：返回长度 0 的数组，行为未知。
- 原版 Level、`ServerChunkCache`、`ChunkMap` 里没有直接引用上述 API、但通过 `LevelHeightAccessor` 默认方法间接循环的位置（只扫了 net.minecraft 里对 `getSections`、`getPostProcessing`、`getSectionsCount`、`getLightSectionCount`、`getMinLightSection` 的直接引用）。
- 在两个高度明显不同的世界上同一个 walk 的堆与 tick 耗时对比（只有 abyss 一个高度）。

## 本轮验证

- 单元测试、GameTest 182/182（稀疏表 + 按列键索引）。
- abyss walk（128 个区段）：`ShortSet[]` 长度 0，`SectionTable` 数量等于区块列数，`missingInner` 9，无异常。
- D3 的回退由 GameTest 发现；回退后恢复为原版循环，测试已删除（它在原版循环上是自比较，没有意义）。
