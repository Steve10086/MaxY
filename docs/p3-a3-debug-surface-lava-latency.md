# P3-A3 调试记录：biome 表面、岩浆带、客户端延迟（2026-11-17）

> 派生文档，只记录当前实现的问题与修改；目标以 `design.md` / `readme.txt` 为准。
> 本次修改未在本机编译（环境无 JDK 21 / Gradle 依赖），需要在开发机运行 `gradlew check` 和 GameTest 验证。

## 1. 岩浆带重复出现在不同 Y

**根因**：`VanillaSectionTargetChunkAccess.getHeightAccessorForGeneration()` 返回 16 格的 section 访问器。
原版 `NoiseBasedChunkGenerator.applyCarvers` 用它构造 `CarvingContext`，于是：

- `getMinGenY() = sectionMinY`，`getGenDepth() = 16`；
- `WorldCarver.carveEllipsoid` 的 Y 窗口变成 `[sectionMin+1, sectionMin+8]`（上限 `minGenY + genDepth - 1 - 7`）；
- `lavaLevel = aboveBottom(8)` 解析为 `sectionMin + 8`，窗口内所有被雕刻的方块都 `<= lavaLevel` → 全部替换为岩浆；
- 洞穴起点 `y = uniform(aboveBottom(8), absolute(180))` 也随 section 变化，导致洞穴在 section 边界错位。

结果就是：每个有洞穴经过的 section 底部 8 层都是岩浆。

**修改**：

- `getHeightAccessorForGeneration()` 返回世界高度（`VanillaSectionColumnReader.levelHeightAccessor()`，来自 level，fresh 列也不会塌缩成 section）。
- `NoiseSectionTargetChunkAccess` 覆盖回 section 访问器，`fillFromNoise` 的噪声裁切不变。
- `VanillaSectionCarvingMask.get()` 对目标 section 外的位置返回 `true`（视为已雕刻），使 `carveEllipsoid` 只对目标 section 调用 `carveBlock`。否则会以超出范围的 Y 查询按 section 尺寸分配的 aquifer 缓存（越界）。

已知小偏差：洞穴从上方 section 穿透草方块时，目标 section 内紧邻的泥土不会被替换为顶层方块（`reachedSurface` 只在单个 ellipsoid 列内传递）。

## 2. 部分 biome 无法替换石头

**根因（三处）**：

1. `surfaceIntersectsTargetSection()` 闸门只对距列表面 8 格以内的 section 运行 SURFACE。但 deepslate（`absolute 0..8` 渐变）、`bedrock_floor`、恶地 terracotta 条带（一直延伸到 preliminary surface）以及海底沙/砾石（`WORLD_SURFACE_WG` 在海洋取海平面，深海海底远低于 63-8）都是 surface rule 的产物 → 这些位置保持石头。
2. 被闸门放行的 section 中，目标外读取返回 final state 或空气。原版 `SurfaceSystem.buildSurface` 只读取未被 surface 改写过的 NOISE 原始方块；空气会在每个 section 顶部重置 `stoneDepthAbove` / `waterHeight`，造成地下出现草/沙层、水下海床被当成陆地。这正是当初加闸门要压住的症状。
3. 列级 feature 计划只按"第一个构建计划的 section"所在的 Y 带采样 decoration biome。洞穴 biome（繁茂洞穴苔藓、溶洞滴水石、深暗之域幽匿块等用 feature 替换石头）或地表 biome feature 会因此整列缺失。

**修改**：

- 新增 `ColumnNoiseProfile`：每个 block column 的 NOISE 阶段 run-length 记录（AIR / 默认方块 / 其他固体 / 水 / 岩浆），由 `ColumnHeightmapSampler` 在生成高度图的同一次噪声遍历中产出，随列元数据持久化（`maxy_columns` 格式 v2，可选字段）。
- SURFACE 期间（`beginSurfacePass` / `endSurfacePass`）目标外、同列的读取全部来自 profile：
  - 目标上方的固体返回非默认固体，避免对注定被丢弃的写入执行规则链（不影响 stone depth / water height / run bottom 的累计）；
  - 目标下方原样返回默认方块，保证恶地柱子的 `is(defaultBlock)` 检查仍停在真实石头上。
- SURFACE 期间 facade 的 `getMinBuildHeight()` 报告 `targetMin - 16`，原版循环在目标下方 16 格停止（只影响 CEILING 检查的 `stoneDepthBelow`，原版阈值 ≤ ~8）。
- 有 profile 时所有噪声覆盖的 section 都运行 SURFACE；没有 profile（非噪声生成器、旧记录）时退回原闸门。
- `SectionGenRegion` 的 `getMinBuildHeight()/getHeight()` 改为世界高度，作为 surface 的 `WorldGenerationContext` 来源（fresh 列以前会把 `bedrock_floor` 放到每个 surface section 底部）。
- `SectionRuntime.initializeColumnMetadata` 遇到缺少 profile 的旧记录时在列初始化边界重新生成并覆盖。
- decoration biome 改为对 3x3 chunk 的 4x4 quart 网格在生成器噪声高度范围内采样（与原版"整列所有 section 的 biome"一致，成本受噪声高度而非配置高度约束），按 chunk 做 LRU 共享。GameTest `featureBiomesCoverNoiseRangeOfThreeByThreeNeighbourhood` 随之更新。
- decoration origin 使用 level 最低高度（fresh 列以前用 section 底部）。

已知偏差：profile 生成时若结构尚未就绪，Beardifier 结果可能与之后 NOISE 阶段不同（与现有高度图同样的问题）；恶地柱子跨 section 时柱子基部的 terracotta 选择可能与原版略有差异。

## 3. 客户端延迟（GameTest 1.5x，体感约 10x）

GameTest 只测服务端吞吐，而以下问题主要体现在调度顺序和客户端：

1. **每完成一个 section 就发送一次整列 `ClientboundLevelChunkWithLightPacket`**（带整列光照）。客户端每收到一次都会 `onChunkLoaded`、对整列每个 section 执行 `setSectionDirtyWithNeighbors`，并对每个光照 section 再次标脏 → 一列生成 N 个 section 就触发约 N 次整列+邻列重建网格。
2. **生成请求顺序不按距离**：`drainChanged()` 的顺序直接决定请求入队顺序，调度器是 FIFO，玩家身边的 section 可能排在视距边缘之后。
3. **只有进入模拟距离（ENTITY_TICKING）才请求生成**：VD > SD 时外圈一直是空气，直到被访问。
4. **每 tick 固定 16 个 work unit**（规划、执行、完成各算 1，FEATURES 还会拉起 3x3x3 的 CARVERS 依赖），与单个阶段的实际耗时无关。

**修改**：

- 网络按列去抖合并：同一列连续 3 tick 无新变化或首次排队满 20 tick 才发送；`flushSectionNetwork()`（公共方法）仍然立即全部发送。
- `drainChanged()` 结果按到最近玩家的 section 距离排序后再处理。
- section 进入视距（`<= FULL_SECTION_LEVEL` 且列已加载）即请求生成；`requestGeneratedAccess` 已去重并跳过已到 FEATURES 的 section。
- 生成按时间预算循环：至少跑一批 16 work，满批且未超过 `sectionGenerationBudgetMs`（新配置，默认 20，0 = 旧行为）时继续。

## 4. 未在本次修复的结构性问题（需要设计决定）

- **整列 feature 计划与 section 生成冲突**：列级计划一次执行原版整列 decoration，目标外读取要求 final state，否则延期；已加载列的垂直写半径是整列（`featureRegion()` 按列高计算），fresh 列为 0（其他 section 的写入被拒绝），且 fresh 列的 feature region 报告 section 高度，`HeightRangePlacement` 的 `aboveBottom/top` 锚点会被压缩到单个 section（岩浆泉 `VeryBiasedToBottom(bottom, belowTop(8))` 会落在 section 底部）。正常游玩中 FEATURES 主要走已加载列，影响较小，但与 design 5.2 的"垂直写半径 = SectionStep Y 分量"不一致。
- **生成全部在服务端主线程同步执行**（`fillFromNoise(...).join()`、列元数据噪声采样与磁盘写入）。原版在 worker 线程并行生成；这是吞吐的上限。
- **网络仍然每次发送整列光照**；去抖只是降低频率。按 section 发送光照需要重新评估 design 7.1 / 9.1 中"完整 light、mask 为 null"的闭合决定。
- 已加载列中未物化 section 的 final-state 读取会落到 facade 的占位空气（`LoadedColumns.loadedColumn(...).getBlockState`）。

## 5. 验证建议

1. `gradlew check` 与全部 GameTest。新增 `deepSectionReceivesDeepslateFromSurfaceRules`（y<0 的 section 经 SURFACE 后无石头、有深板岩）与 `carversPlaceLavaOnlyBelowLevelLavaLevel`（CARVERS 阶段不在 `aboveBottom(8)` 以上放岩浆）。
2. 新建世界（旧世界的列元数据会在首次请求时自动补 profile，但已生成的 section 不会重算）。
3. 观察点：y=0..8 的 deepslate 过渡、y=-64 附近基岩、深海海底沙/砾石、恶地 terracotta 条带、沙漠沙岩、繁茂洞穴/溶洞；洞穴中岩浆只出现在 y ≤ -56（`aboveBottom(8)`）。
4. 客户端：VD > SD 时外圈应逐步出现；近处优先填充；`/maxy sections rebuild` 后的 section 应与周围一致。
