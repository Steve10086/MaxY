# 交接：P3-A3 世界生成调试（2026-11-17，来自 Claude 网页会话）

> 给下一个 Claude Code 会话。目标权威仍是 `docs/design.md` 与 `docs/readme.txt`；
> 详细根因分析见 `docs/p3-a3-debug-surface-lava-latency.md`。

## 当前状态

- 所有修改都在**工作区，未提交**（基于 `1364ed4`）。`git status` 可见 16 个修改文件 + 2 个新文件
  （`ColumnNoiseProfile.java`、本文件/调试记录）。
- **从未编译**：上个环境只有 Java 11 且无法下载 Gradle/NeoForge。第一件事就是编译并修编译错误。
- 只做过括号配对检查和 `checkSectionContract` 正则自查（新增代码无命中）。

## 第一步：验证

1. `gradlew compileJava` → 修编译错误（重点可疑点见下）。
2. `gradlew test`、`gradlew check`（含 `checkSectionContract`）。
3. GameTest 全量。新增/修改的测试：
   - `VanillaSectionGenerationGameTests.deepSectionReceivesDeepslateFromSurfaceRules`
   - `VanillaSectionGenerationGameTests.carversPlaceLavaOnlyBelowLevelLavaLevel`
   - `VanillaSectionFeatureGenerationGameTests.featureBiomesCoverNoiseRangeOfThreeByThreeNeighbourhood`（改名+改断言，原断言锁定的是旧的单 Y 带采样）
4. 新建世界进游戏观察：y 0..8 深板岩过渡、底部基岩、深海海底沙/砾石、恶地 terracotta、沙漠沙岩、繁茂洞穴/溶洞；
   洞穴岩浆只应出现在 y ≤ -56；VD > SD 时外圈能生成；近处优先出现。

### 编译时最可能出问题的地方

- `SectionRuntime.nearestPlayerFirst`：`it.unimi.dsi.fastutil.Arrays.quickSort(int, int, IntComparator, Swapper)` 的 lambda 推断。
- `VanillaSectionColumnReader.SurfacePass.state`：对 `byte` 的 switch 表达式，case 用 `ColumnNoiseProfile` 的 `static final byte` 常量。
- `VanillaSectionFeatureDecoration`：静态 LRU `LinkedHashMap` 匿名子类 + 私有 record `ChunkBiomeKey`。
- `SectionGeneratorStageInvoker.buildSurface(target, profile)`：`&&` 链里的 instanceof 模式变量。

## 用户报告的三个 bug 与本次修改

### 1. 岩浆带重复出现于不同 Y（根因确定）
`VanillaSectionTargetChunkAccess.getHeightAccessorForGeneration()` 返回 16 格 section → `CarvingContext`
的 `minGenY=sectionMin, genDepth=16` → 洞穴只雕每个 section 底部 8 层，且全部 ≤ `lavaLevel=aboveBottom(8)` → 岩浆。
- 改为返回世界高度（`VanillaSectionColumnReader.levelHeightAccessor()`，取自 level，不会因 fresh 列塌缩）。
- `NoiseSectionTargetChunkAccess` 覆盖回 section 访问器（`fillFromNoise` 裁切不变）。
- `VanillaSectionCarvingMask.get()` 对目标外返回 true，阻止 carver 在目标外调用 `carveBlock`（否则越界查询 section 尺寸的 aquifer 缓存）。

### 2. 部分 biome 不替换石头
根因：`surfaceIntersectsTargetSection` 闸门跳过深层 section（deepslate/bedrock/恶地条带/深海海底都是 surface rule 产物）；
SURFACE 目标外读取返回 final state/空气而非原版的 NOISE 原始方块；decoration biome 只按单一 Y 带采样。
- 新增 `ColumnNoiseProfile`（每个 block column 的 NOISE 阶段 run-length：AIR/DEFAULT_SOLID/OTHER_SOLID/WATER/LAVA），
  由 `ColumnHeightmapSampler` 同一遍噪声产出，存在 `ColumnMetadata`，`ColumnMetadataStorage` 格式升到 v2（可选字段）。
- SURFACE 期间 `beginSurfacePass/endSurfacePass`：同列目标外读取走 profile（目标上方固体返回非默认固体以跳过规则求值，下方返回默认方块）；
  facade 的 `getMinBuildHeight()` 临时报告 `targetMin`；石头段下沿 `k2` 越过区段底时由 profile 给出精确值（2026-11-19 去掉了 16 格窗口）。
- 有 profile 时所有噪声覆盖 section 都跑 SURFACE；无 profile 退回旧闸门。
- `SectionGenRegion` 的 min/height 改为世界高度（surface 的 `WorldGenerationContext` 来源）。
- `SectionRuntime.initializeColumnMetadata` 对缺 profile 的旧记录重新生成并清掉 `generationColumns` 缓存。
- `ColumnMetadata.generateSurfaceOnly` 对噪声生成器也改走 sampler。
- decoration biome：3x3 chunk × 4x4 quart × 噪声高度范围，按 chunk LRU 缓存；decoration origin 用 level 最低高度。

### 3. 客户端区块延迟（GameTest 1.5x，体感 10x）
根因：每完成一个 section 就发整列 `ClientboundLevelChunkWithLightPacket`（整列光照），客户端每次重建整列+邻列网格；
生成请求不按距离；只有进入 SD 才请求生成；每 tick 固定 16 work。
- 网络按列去抖（3 tick 静默或 20 tick 上限，`flushSectionNetwork(true)`；公共 `flushSectionNetwork()` 仍立即发送）。
- `drainChanged()` 按到最近玩家距离排序后处理。
- section 进入 VD（`<= FULL_SECTION_LEVEL` 且列已加载、managed）即 `requestGeneratedAccess(ACTIVE_VIEW)`。
- 生成按时间预算循环：新配置 `sectionGenerationBudgetMs`（默认 20，0=旧行为）。
- 注意：这些都是推断性修复，未实测；GameTest 中 managed=false、无玩家，上述排序/VD 触发在测试里不生效。

## 修改文件清单

`Config.java`、`section/SectionRuntime.java`、`section/generation/`：`ColumnHeightmapSampler`、`ColumnMetadata`、
`ColumnMetadataStorage`、`ColumnNoiseProfile`(新)、`NoiseSectionTargetChunkAccess`、`SectionGenRegion`、
`SectionGeneratorStageInvoker`、`VanillaSectionCarvingMask`、`VanillaSectionColumnReader`、`VanillaSectionFeatureDecoration`、
`VanillaSectionGenerationSession`、`VanillaSectionGenerationTasks`、`VanillaSectionTargetChunkAccess`；
gametest：`VanillaSectionGenerationGameTests`、`VanillaSectionFeatureGenerationGameTests`；docs：本文件 + 调试记录。

## 已知偏差 / 风险

- 洞穴穿透上方 section 草地时，目标内泥土不会转为顶层方块（`reachedSurface` 不跨 section）。
- profile 生成时若结构未就绪，Beardifier 与后续 NOISE 可能不一致（现有高度图同样问题）。
- 恶地柱子跨 section 时柱底材质可能与原版略有差异。
- 现在每列 ~24 个 section 都跑 SURFACE，深层 section 会多读 profile 并多做 16 层规则求值；如有性能回退，
  可用 mixin 只重定向 `buildSurface` 里第二次 `getHeight`（l1）让循环从目标上方第一个空气开始。
- `requestGeneratedAccess` 对已存盘 section 是否会重新生成未确认（调度器任务从 EMPTY 起步）；VD 触发扩大了与现有 ACTIVE_VIEW 相同的暴露面，需在重进世界后检查玩家修改是否被覆盖。

## 未修的结构性问题（需要用户决定方向）

1. 整列 feature 计划与 section 生成冲突：已加载列垂直写半径=整列，fresh 列=0 且 feature region 报告 section 高度
   （HeightRange 锚点被压进单个 section）；与 design 5.2 不一致。
2. 生成全部在服务端主线程同步执行（含 `fillFromNoise().join()`、列元数据噪声采样与同步写盘）。
3. 网络每次仍发整列光照；按 section 发光照需重议 design 7.1/9.1。
4. `VanillaSectionFinalStateSource.LoadedColumns` 对已加载列未物化 section 会返回 facade 占位空气。

## 建议的下一步

编译 → 修错 → 测试 → 用户游戏内确认三个 bug → 提交（分 3 个 commit：carver、surface/profile/decoration、latency）→
与用户讨论上面的结构性问题 1、2。
