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
- 不替换、不包装 generator，也不复制 `SurfaceSystem` 逻辑。

### SectionGenRegion

新增 `SectionGenRegion extends WorldGenRegion`：

- 以单个目标 column facade 为中心；
- 所有 `getChunk` 都解析到该 facade；
- block/fluid/height 读取走 `VanillaSectionTargetChunkAccess`；
- `getNoiseBiome` / `getUncachedNoiseBiome` 走现有 generator 的 biome source，避免在 biome 未初始化时读取目标 chunk；
- 写操作仍由目标 facade 统计/丢弃，不会落到其他 section。

它是 SURFACE 阶段的最小适配器，不是通用 worldgen region。需要真实相邻列的阶段仍必须走 P3 的依赖/final-state 路径。

### SURFACE 阶段接线

`VanillaSectionGenerationTasks.surface` 已从直接调用 `SurfaceSystem.buildSurface` 改为：

```java
session.stageInvoker().buildSurface(session.targetChunk());
```

因此继承 `ChunkGenerator` 的 mod 只要 override `buildSurface`，就会在 P3 SURFACE 阶段被调用。

## 3. 验证

新增 GameTest `surfaceStageCallsExistingGeneratorOverride`：

- 构造 `CountingGenerator extends NoiseBasedChunkGenerator`；
- override `buildSurface` 并计数；
- 走完整 P3 pipeline；
- 断言 override 恰好调用一次，且最终状态为 FEATURES。

结果：

- `gradlew test`：通过；
- `gradlew check`：通过；
- `checkSectionContract`：`new=0 stale=0 tracked=12`；
- `gradlew runGameTestServer`：**133/133 required tests passed**。

验证期间 `generatedSubFeaturesSectionDoesNotEnterLightOrNetworkPath` 出现过一次时序失败，同语义代码重跑 133/133 通过。该用例依赖异步 light/network 顺序，仍属于已知时序敏感测试；报告中不把它描述为完全稳定。

## 4. 未完成 A1 项

1. **NOISE**：仍使用 `VanillaNoiseSectionSampler`，没有调用 generator 的 `fillFromNoise`。  
   直接调用需要解决两个问题：worker 上的 `StructureManager` 回调死锁，以及 section-bounded noise chunk 的 minY/密度采样正确性。

2. **CARVERS**：仍使用 P3 的 carver 循环，没有调用 `generator.applyCarvers`。  
   需要 section-bounded `WorldGenRegion` 支持真实相邻列，而不是把所有 `getChunk` 都解析为目标 facade。

3. **FEATURES**：仍是 P3 的 placement/deferred-write 路径，没有调用 `applyBiomeDecoration`。

4. **worldgen 入口**：driver 仍未接到真实 `ChunkStatus` / `ChunkMap` 生成阶段。

5. **`sectionGenerationEnabled`**：仍未删除；当前仍是全局激活开关，不是最终单一路径。

6. **fresh column 元数据**：仍是从已加载 column 懒快照；A1 需要真正生成 column-stage 的 2D/structure 元数据。

## 5. 原版 API / 机制改动

**无。**

本轮没有新增 mixin、access transformer、packet、serializer 或注册表改动；`SectionGenRegion` 是 mod 内部适配器，不修改 `WorldGenRegion` 原版行为；没有改 `docs/design.md` 或 README。

## 6. 下一步

1. 用 server-thread 预创建的 section-bounded noise chunk 接 NOISE；
2. 为 CARVERS 扩展 `SectionGenRegion` 的相邻列读取，或保留 P3 carver 路径直到 A1.2；
3. 接 worldgen `ChunkStatus` 入口；
4. 删除 `sectionGenerationEnabled` 并固定单一路径；
5. 将 structure starts/references 纳入 column metadata 生成/刷新。
