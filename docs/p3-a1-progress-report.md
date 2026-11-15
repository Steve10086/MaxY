# P3-A1 进展报告（surface generator seam）

## 1. 本轮结论

P3-A1 已开始，并落下了第一个可验证的 generator-preserving 切片：

- SURFACE 阶段现在通过现有 `ChunkGenerator.buildSurface` 的可 override 入口执行；
- 使用 section-bounded `SectionGenRegion`，不再由 P3 直接调用 `SurfaceSystem`；
- 新增测试证明子类 override 会被调用一次；
- generator 实例、类型、codec 和注册都没有改变。

这不是完整 A1。worldgen 入口、NOISE/CARVERS/FEATURES 的 generator 接线、`sectionGenerationEnabled` 删除和 fresh column 元数据仍未完成。

## 2. 新增实现

### SectionGeneratorStageInvoker

新增 `SectionGeneratorStageInvoker`：

- 持有现有 `ChunkGenerator`、`RandomState`、`StructureManager`；
- `buildSurface(target)` 调用 `generator.buildSurface(region, structureManager, randomState, target)`；
- `fillFromNoise(target)` 调用 `generator.fillFromNoise(Blender.empty(), randomState, structureManager, target)`；
- 不替换、不包装 generator，也不复制 `SurfaceSystem` / `NoiseBasedChunkGenerator` 逻辑。

### SectionGenRegion

新增 `SectionGenRegion extends WorldGenRegion`：

- 以单个目标 column facade 为中心；
- 所有 `getChunk` 都解析到该 facade；
- block/fluid/height 读取走 `VanillaSectionTargetChunkAccess`；
- `getNoiseBiome` / `getUncachedNoiseBiome` 走现有 generator 的 biome source，避免在 biome 未初始化时读取目标 chunk；
- 写操作仍由目标 facade 统计/丢弃，不会落到其他 section。

它是 SURFACE 阶段的最小适配器，不是通用 worldgen region。需要真实相邻列的阶段仍必须走 P3 的依赖/final-state 路径。

### NOISE：现有 generator override + section-bounded noise chunk

新增 `NoiseSectionTargetChunkAccess`，与普通 target facade 共享目标 section 和 reader，但向 `NoiseChunk.forChunk` 暴露目标 section 自己的 build height（16 格）。

`VanillaSectionGenerationTasks.noise` 现在：

1. 在 server thread 上调用 `prepareNoiseTargetChunk()`；
2. 用目标 facade 创建 `NoiseChunk`；
3. 调用 `generator.fillFromNoise(Blender.empty(), randomState, structureManager, target)`；
4. 通过 target facade 写入同一个目标 section。

`NoiseChunk` 必须预先创建，因为 vanilla `fillFromNoise` 的 worker 会通过 `Beardifier` 回调 `StructureManager`；在 worker 上创建会与 server thread 互等。

section 完全位于 generator noise settings 之外时（例如 384 高 generator 的 Y=800 section），NOISE 阶段直接保持空 section，不创建负高度 noise chunk。

### SURFACE 阶段接线

`VanillaSectionGenerationTasks.surface` 已从直接调用 `SurfaceSystem.buildSurface` 改为：

```java
session.stageInvoker().buildSurface(session.targetChunk());
```

因此继承 `ChunkGenerator` 的 mod 只要 override `buildSurface`，就会在 P3 SURFACE 阶段被调用。

### CARVERS：现有 generator override + one-section neighbour facade

新增 `CarverBiomeChunk`：一个只有 16 格高度 accessor 的 `ProtoChunk`，只用于 `generator.applyCarvers` 的邻列 biome 查询。它不携带邻列方块数据，也不允许整列 section 访问；`carverBiome` 直接返回传入的 supplier，避免同一个缓存被 17×17 个邻列复用。

`SectionGeneratorStageInvoker.applyCarvers` 现在调用：

```java
generator.applyCarvers(
        region,
        level.getSeed(),
        randomState,
        level.getBiomeManager(),
        structureManager,
        target,
        GenerationStep.Carving.AIR);
```

`SectionGenRegion` 支持传入 `ChunkStatus` 和邻列 facade；CARVERS 只把邻列 facade 用于 biome settings，carver 的读写仍落在目标 section facade 上。

### column metadata 从 generator 生成

`ColumnMetadata.generate(ServerLevel, ChunkPos)` 现在通过现有 generator 产生 16×16 的：

- `getBaseHeight(..., WORLD_SURFACE_WG, ...)` surface height；
- `BiomeSource.getNoiseBiome(...)` surface biome。

它不读取 live `LevelChunkSection[]`，也不依赖 `ColumnStore.capture`。`SectionRuntime.getColumnMetadata` 和 `VanillaColumnGenerationContext` 都走这个生成路径，因此 fresh/空 column 也能得到 2D 元数据。

### worldgen 入口与配置删除

新增 `SectionWorldgenEntry` 和 `ChunkStatusTasksMixin`：

- 对 managed level（有 `SectionRuntime` 且 generator 是 `NoiseBasedChunkGenerator`），`generateNoise`、`generateSurface`、`generateCarvers`、`generateFeatures` 在 `ChunkStatusTasks` 入口直接返回空 chunk；
- vanilla 不再对整列执行 block 生成；
- `generateStructureStarts` / `generateStructureReferences` / `generateBiomes` 仍由 vanilla 执行，只产出 column 级元数据；
- `SectionRuntime.updateActiveCaches` 在 section 变为 active 时请求 P3 FEATURES；
- section 缺失时 `ensureSectionAccess` 也请求 P3；usable section 不再被无条件重生成。

已删除 `Config.SECTION_GENERATION_ENABLED` 和 `isSectionGenerationEnabled()`。P3 不再有“开启/关闭整列生成”的双路径开关；缺失 section 固定走 P3。

## 3. 验证

新增 GameTest `surfaceStageCallsExistingGeneratorOverride`：

- 构造 `CountingGenerator extends NoiseBasedChunkGenerator`；
- override `buildSurface` 并计数；
- 走完整 P3 pipeline；
- 断言 override 恰好调用一次，且最终状态为 FEATURES。

NOISE 由现有生成测试覆盖：

- 固定 384 高度；
- 1024 高度的 terrain section 和 **generator noise settings 之外的 Y=800 empty section**；
- 空 section 不写任何 block，且不再触发 `NegativeArraySizeException`。

CARVERS 由现有 carver/structure 测试和完整 P3 pipeline 覆盖；所有 section 级 carve 都通过 `generator.applyCarvers`，写入仍只落在目标 section。

worldgen 入口的 mixin 在 GameTest 的 flat level 上不启用（`SectionWorldgenEntry.isManaged` 要求 `NoiseBasedChunkGenerator`），因此当前 132 个 GameTest 不能证明 managed level 的真实 worldgen 行为；这一点必须在真实 `maxy_tall` ensemble test 中验证。

结果：

- `gradlew test`：通过；
- `gradlew check`：通过；
- `checkSectionContract`：`new=0 stale=0 tracked=12`；
- `gradlew runGameTestServer`：**132/132 required tests passed**。

测试数从 133 降到 132，是因为删除了两个只验证 `sectionGenerationEnabled` 开关语义的测试，并把 usable-section 路径合并成一个测试；不是丢失功能覆盖。

验证期间 `generatedSubFeaturesSectionDoesNotEnterLightOrNetworkPath` 出现过一次时序失败，同语义代码重跑 132/132 通过。该用例依赖异步 light/network 顺序，仍属于已知时序敏感测试。

## 4. 未完成 A1 项

1. **FEATURES**：仍是 P3 的 placement/deferred-write 路径，没有调用 `applyBiomeDecoration`。

2. **managed level 的真实 worldgen 验证**：`ChunkStatusTasksMixin` 没有在真实 `maxy_tall` 上跑过；GameTest 是 flat level，不触发该入口。

3. **unsupported generator 的 fail-closed**：`SectionWorldgenEntry.isManaged` 目前对非 `NoiseBasedChunkGenerator` 返回 false，因此不支持的 generator 仍会走 vanilla。这还不是最终“无 fallback”状态。

## 5. 原版 API / 机制改动

1. `ChunkStatusTasks.generateNoise`、`generateSurface`、`generateCarvers`、`generateFeatures` 对 managed level 直接返回空 chunk，vanilla 整列 block 生成被绕过。
2. `ChunkStatusTasks.generateStructureStarts`、`generateStructureReferences`、`generateBiomes` 仍走 vanilla，用于 column 元数据。
3. `Config.SECTION_GENERATION_ENABLED` 已删除。
4. 没有改 serializer 格式、packet、注册表、`docs/design.md` 或 README。

## 6. 下一步

1. **FEATURES**：确定 generator `applyBiomeDecoration` 与 P3 deferred-write 的 ownership，避免重复放置；
2. **managed level 实机验证**：在真实 `maxy_tall` 上确认 worldgen 入口、空 chunk、active-section 请求和网络/光照收敛；
3. **unsupported generator fail-closed**：把“未管理 generator”从静默 vanilla 改为明确失败或显式适配。
