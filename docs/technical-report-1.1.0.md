# MaxY 1.1.0 技术报告：服务端管线优化、基准体系与 Distant Horizons 加速

> 适用分支：`dev/1.1.0`（基线 `v1.0.0` @ `fb85575`，当前提交 `93586c4`）。
> 适用环境：Minecraft 1.21.1 / NeoForge 21.1.265 / Java 21。
> 目标设计规范仍以 `docs/design.md` 为准；本文记录 1.1.0 版本的性能优化架构、基准测试与剖析体系、全部实测数据以及正确性/兼容性验证结果。

---

## 1. 1.1.0 目标、约束与交付范围

1.1.0 聚焦于 **MaxY 服务端核心加载/生成/移动/重载性能** 与 **Distant Horizons (DH) 远景集成性能** 的系统性优化，严格遵守以下约束：

1. **7 项核心验收要求**：
   - 静态原地加载世界耗时（含 3D 出生点预生成，与原版 `prepareLevels` 对齐，含冷生成与重启重载）；
   - 静态传送（真实 `TicketType.POST_TELEPORT` 路径）后的冷生成与磁盘重载；
   - 连续移动基准（严格避开传送路径，验证 `postTeleportTicketsSeen = 0`，覆盖水平/垂直多档速度，重点约束 `Miss avg`）；
   - 通用服务端 CPU 剖析接口（进程 CPU 总时间、活跃核数、CPU 占用率、按线程组拆分）；
   - 通用服务端内存与分配剖析接口（堆起止/峰值、精准 JVM 线程分配总量与速率、GC 次数与停顿、运行时容器规模）；
   - 公共 API 与高度无关性维护（`Deep 8192` 与 `Deep 1000000` 保持平直扩展，不破坏既有 API 行为）；
   - 游戏内行为一致性（生成块哈希 `GENDIGEST`、三圈加载范围与顺序 `RINGORDER/RINGAUDIT`、DH 输出内容哈希完全一致）。
2. **Distant Horizons 专项优化**：建立覆盖全部 DH 代码路径的独立纯服务端基准套件，在不改变任何输出方块/群系/光照的前提下，系统消除粗远景、已保存区段叠加与稀疏区块桥接的 CPU/分配瓶颈。
3. **冻结边界与发行包隔离**：
   - 保持方块雾逻辑（`GapFog` / `FrontierFog` / `GapField` / `FogControl`）不变；
   - 所有基准测试、自测与 GameTest 代码保留在仓库内（`com/maxy/selftest/**`、`com/maxy/gametest/**`、`run/bench-results/**`），但 `gradlew jar` 发行包中严格排除，生产代码不得对 `com.maxy.selftest.*` 存在硬引用。

---

## 2. 统一服务端基准测试与剖析体系

### 2.1 架构组成

| 组件 | 路径 | 职责 |
|---|---|---|
| 通用剖析器 | `src/main/java/com/maxy/selftest/bench/ServerBenchProfiler.java` | 对全部场景与命令开放，零 STW 采样进程 CPU、线程组 CPU（`server` / `worker` / `maxyRead` / `io` / `other`，含 `DH-Worker-*`）、逐秒窗口采样、JVM 线程分配率（`com.sun.management.ThreadMXBean`）、堆峰值、GC、tick 分位数与 MaxY 运行时容器状态，输出标准 JSON。 |
| 核心基准套件 | `src/main/java/com/maxy/selftest/bench/MaxYBenchSuite.java` | 实现 `/maxy bench profile`、`static`、`tp`、`move`、`dh`，同时支持 `-PmaxyForceVanilla=true` 同流程运行原版 384 高度世界作为对照基线。 |
| DH 专用套件 | `src/main/java/com/maxy/selftest/bench/MaxYDhBenchSuite.java` | 实现 `/maxy bench dhsuite <label> [selector]`，纯服务端 1:1 复现 DH 64×64 LOD 节点生成（单线程 d0/d2/d4 与 8 线程 d2）、已保存区段恢复（命中/未命中）与稀疏区块桥接转换，附带分阶段耗时拆解与确定性 FNV-1a 内容哈希。 |
| 自动化驱动 | `scripts/bench-server.ps1` | 统一驱动 `spawn-gen`、`spawn-load`、`tp-gen`、`tp-load`、`move-x`、`move-y`、`dh`、`dh-suite`、`gendigest`、`ringorder`，支持 `-ForceVanilla`、`-ProfileJfr`、`-ProfileHeap`、`-SaveTemplate`。 |

### 2.2 测试环境与标准配置

- **硬件/运行时**：Windows 11，24 逻辑核（混合架构），Java 21（Eclipse Adoptium 21.0.10 / Zulu 21.0.2 JFR 工具），NeoForge 21.1.265。
- **默认三圈视距**：`inner=6, outer=8, far=14`（原版对照配置 `view-distance=14, simulation-distance=6`，384 高度）。
- **测试世界模板**：`Deep 8192`（`minY=-8192, height=8512`）、`Deep 1000000`（`minY=-1000000, height=1000320`）、`VANILLA`（`height=384`）。
- **复现命令示例**：
  ```powershell
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench-server.ps1 -Scenario spawn-gen  -Label s8k   -SaveTemplate 'Deep 8192'    -OutDir run\bench-results\custom
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench-server.ps1 -Scenario move-x     -Label mvx8k -SaveTemplate 'Deep 8192'    -Speeds 6_12_24_36 -SecondsPerSpeed 15 -OutDir run\bench-results\custom
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench-server.ps1 -Scenario dh-suite   -Label dh8k  -SaveTemplate 'Deep 8192'    -OutDir run\bench-results\custom -ProfileJfr
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench-server.ps1 -Scenario spawn-gen  -Label v384  -SaveTemplate 'VANILLA'      -ForceVanilla -OutDir run\bench-results\custom
  ```

---

## 3. 核心服务端优化架构（Waves 1–6）

### 3.1 3D 出生点预生成（`3688516`）

- **改动**：在 `MinecraftServerMixin` 的 `prepareLevels` 阶段对接 `SectionRuntime.prepareSpawnView(...)`，按原版 `spawnChunkRadius`（默认 2，即 5×5 列）扩展为以出生点为中心的 3D 立方区段盒（默认 `5×5×5 = 125` 个区段），在开服进入主循环前完成生成与加载，并通过反射钩子对接 `ServerBenchProfiler`（无生产代码硬引用）。
- **效果**：使冷启动与静态原地加载口径与原版对齐，并保证开服瞬间出生点 3D 区域 100% 就绪。

### 3.2 持久化、区域存储与异步 I/O 管线（Waves 1、3、5）

| 模块 | 关键改动 | 解决的瓶颈 |
|---|---|---|
| `MaxYRegionFiles` | 拆分全局锁为 `tableLock`（仅保护打开/缺失 LRU 表与槽位引用计数）+ 每 `RegionFile` 细粒度通道锁；解压缩与 NBT 解析移出所有锁外并发执行；`SectionStorage` 读线程池扩至 `min(8, max(2, cpus/3))`。 | 消除多线程读取同一维度不同 region 文件时的串行锁争用。 |
| `SectionStorage` / `SectionStore` | 启动扫描 `knownLayers` 缓存现存层目录；新增 `mayHaveSection(pos)` O(1) 判定；视图激活路径接入 `SectionStore.prefetch(...)` 提前触发异步磁盘预读。 | 消除空层反复目录探测与主线程同步等待磁盘。 |
| `PendingSpillStore` | 延迟写溢出数据改为异步落盘 + 1024 条 LRU 内存缓存 + 精确 region 存在追踪。 | 消除高移动速度下主线程同步写溢出文件的毛刺。 |
| `LateWriteStore` / `CarverSnapshotStorage` | 增加精确 region 存在追踪；carver 快照采用按目标区段预过滤解码。 | 跳过未落盘区域的无意义磁盘查询与整列快照全量解码。 |
| `SectionSerializer` | 新增 `sky_light_uniform`、`block_light_uniform`（均匀光照 1 字节压缩替代 2048 字节数组）与 `sky_source_digest`（天空遮挡摘要持久化）。 | 减少磁盘 I/O 与序列化分配，为重载阶段跳过天空光重算提供摘要校验依据。 |

### 3.3 地形与区段生成管线（Waves 1、2、4、5、6）

| 模块 | 关键改动 | 解决的瓶颈 |
|---|---|---|
| `NoiseRouterDagMemo` + `DensityFunctionMemoMixin` | 对 `NoiseChunk` 的 `NoiseRouter.mapAll(this::wrap)` 按输入节点对象身份（`IdentityHashMap`）记忆化遍历（覆盖 `HolderHolder`、`Spline`、`Ap2`、`MulOrAdd`、`ShiftedNoise`、`Clamp`、`RangeChoice`、`WeirdScaledSampler`）。 | 原版 `NoiseRouter` 是共享子图的 DAG，朴素 `mapAll` 呈指数级展开并分配数千份重复样条/节点；记忆化后每个唯一节点仅访问一次，输出比特级一致。 |
| `ColumnClimate2DCache` | 启动时对 `Climate.Sampler` 做 AST 静态验证；对经证明纯 2D 的 5 个气候坐标及 `depth` 2D 偏移按列缓存，仅随 Y 评估 1D `depth` 梯度。 | 同列 10 个区段不再重复计算 40 次 5 组多阶 Perlin 噪声。 |
| `VanillaSectionStructureIndex` | 缓存每列结构引用区域索引，避免区段级生成重复扫描结构起止包围盒。 | 降低 `STRUCTURE_REFERENCES` 与 `FEATURES` 阶段结构查表开销。 |
| 并行表面规则与 `VanillaSectionFeatureRegion` | 原版表面规则并行化；工作线程按目标区段预分组延迟写（`prepareCommitOnWorker` + `publishBatchGrouped`）；静态复用 `SHARED_PIPELINE` 并将 `copySection` 卸载到工作线程。 | 大幅减轻主线程合并延迟写与复制区段造成的 tick 抖动。 |
| `SectionGenerationScheduler` | `CARVERS` 阶段对无洞穴贡献依赖短路；队列移除前增加守卫避免线性扫描；`inner`/`lookahead` 优先级调度。 | 减少生成依赖扇出与队列维护成本。 |
| 身份缓存与 O(1) 窗口 | `NoiseGeneratorSettings` 身份缓存；`VanillaSectionGeneratedWindow.byColumn` O(1) 查表；高度图预跳过；`HeightBand` 接入 `AtomicInteger ACTIVE_DEPTH` 快路径；异步空群系填充。 | 消除热路径线性扫描、反射/查表及重复初始化。 |

### 3.4 可见性、移动方向性前瞻与调度（Waves 1、6）

| 模块 | 关键改动 | 解决的瓶颈 |
|---|---|---|
| `VisibilityOrder` | 引入时间戳数组替代每次 BFS 清零/分配集合；增加脏门控（仅输入变化时重算）；`VisibilityOrder.World.probeFaces` 批量探测 6 面透明度；无锁票据与 6 面邻接光照 + 批量反物化。 | 显著降低外圈可见性搜索的主线程耗时与 GC 压力。 |
| 自适应重载可见性节奏 | `VISIBILITY_SEARCH_TICKS = 5` 从固定周期改为上限：在 `visibilityDirty == true` 且存在未完成/重载视图时按 1-tick 节奏推进可见性扩展，静止态仍严格遵守 5-tick 门禁（通过 `SectionRuntimeInvariantGameTests.visibilitySearchFollowsInputChangesOnly`）。 | 将静态/传送重载的外圈逐层解锁延迟压缩至接近原版。 |
| 速度驱动方向性前瞻预取（Wave 6） | 根据玩家实时移动速度向量动态前瞻 1–3 层区段 slab，并在 `orderViewGeneration` 与调度器中赋予 `inner`/`lookahead` 最高优先级。 | 彻底解决高速水平/垂直移动时内圈缺口问题：全部 6 档移动速度（最高 36 bps）的 `Miss avg (max)` 全部降至 **`0.00 (0)`**。 |

### 3.5 光照与重载快路径（Waves 3、4、5）

- **`ChunkSerializerMixin.read`**：重载已知列时标记 `setLightCorrect(true)` 并并行预取列元数据与原始 carver 标签。
- **`ChunkStatusTasksMixin`**：稀疏空列直接绕过全列光照初始化。
- **天空光/方块光快速重载**：结合 `sky_light_uniform`、`block_light_uniform` 与 `sky_source_digest`，若重载区段的天空遮挡摘要未变化，直接恢复持久化的天空光层而不触发全列天空光重播；`VanillaSectionLightAdapter` 对恢复的方块光边界采用原版 `lightEngine.checkBlock(sourceFaceBlock)`，确保在 `PRE_UPDATE` 阶段位于 `queueSectionData` 之后正确检查发光面。
- **`LayerLightSectionStorageMixin` / `SkyLightColumnMixin` / `flushSkyLightChunk`**：修复重载天空光重复刷新，收紧局部光照门控。

### 3.6 热路径微优化（Waves 2、3、4、5）

- `MaxYMeasure.ENABLED` 静态门控与缓存热点 `Config` 布尔值（如 `FORCE_VANILLA`），关闭测量时零探针开销；
- `SectionTable` 检测连续排序的 section Y 并走 O(1) 直接数组索引（非连续回退二分查找），同时提供零拷贝 `rawYs()`；
- 缓存随机刻区段集合（`getSectionsForRandomTick`）；
- 零 `BitSet` 网络批处理。

---

## 4. Distant Horizons (DH) 专项优化架构（DH Waves 1–2）

针对 DH 专用基准与 JFR 剖析暴露出的 5 大热点（`heights` 占 55–69%、`biomes` 占 15–24%、`columns` 占 15–21%、`saved_miss` 分配率 548–608 MB/s、稀疏区块桥接冗余拷贝与全块扫光源），实施了两波完全比特级等价的专项优化（提交 `93586c4`）：

1. **DAG 记忆化与每节点共享 2D/3D 密度银行**（`VanillaColumnWindows.Column2DBank`、`FarColumnSampler`）：
   - `VanillaColumnWindows.cachePerColumn` 接入 `NoiseRouterDagMemo.MemoVisitor` 并按 `marker.wrapped()` 去重；`VanillaColumnWindows.compute()` 改为线程局部缓存 `initialDensity` 与可复用 `MutableContext`，彻底消除每 chunk 缓存未命中时重建密度树（`d4` 分配从 636–690 MB 降至 26.5 MB，降幅 **96%**）。
   - `FarColumnSampler` 为每个 LOD 节点建立共享 `Column2DBank`：同一份 DAG 记忆映射同时包裹 `finalDensity`、`initialDensityWithoutJaggedness` 与 2D 气候函数；对 `Cache2D`/`FlatCache` 按 `(x, z)` 共享列槽位数组，对 `CacheOnce`/`CacheAllInCell` 用 `Point3DCache` 做单点 `(x, y, z)` 去重（消除 `RangeChoice` 重复计算 `sloped_cheese`），并直接剥离 `Interpolated` 包装。
2. **单列精确上界快路径与无树 `FarColumns.segments`**（`FarColumnSampler`、`FarColumns`）：
   - 利用 `(x & ~3, z & ~3)` 必然属于目标 chunk 的 16 个 quart 列之一的数学性质，证明 `window.minY() <= preliminarySurface(x & ~3, z & ~3) + surfaceLowerMargin`。`heights(x, z)` 未命中窗口缓存时，先用单列初步地表上界（带 128 槽 `(qx, qz)` 缓存）配合 `FarColumns.heightsIfAbove` 向下扫描；只要 `top` 与 `floor` 均严格高于上界即 100% 证明结果等价，省去该 chunk 其余 18 列扫描（仅罕见深洞回退完整 `vcw.range`）。
   - `FarColumns.segments` 以轻量排序 `int[]` 取代每列分配 `IntOpenHashSet` + `IntRBTreeSet`。
3. **精确代数符号短路 + `BlendedNoise` 紧区间剪枝**（`FarDensitySign`、`DensityFunctionSignMixins`）：
   - `FarColumnSampler.kind(x, y, z)` 仅需判断 `finalDensity > 0.0`。通过零反射 Mixin 访问器（`DensityFunctionSignMixins`）在节点构造期一次编译精确阈值谓词：对 `MIN`/`MAX`/`SQUEEZE`/`MulOrAdd`/线性 `YClampedGradient` 滑动与 `RangeChoice` 做精确代数短路，高空空气探针在 `sloped_cheese <= 0` 时直接跳过 `caves/entrances` 与 `caves/noodle`。
   - 发现 Mojang 原版 `BlendedNoise.maxValue()` 漏除了 `512.0 * 128.0 = 65536.0`（返回数百万而非真实上界）。根据 `ImprovedNoise.noise` 5 参字节码与 16 阶权重和 `65535/65536` 严格证明 `|BlendedNoise.compute(ctx)| <= 1.55`，在 `sloped_cheese = base + BlendedNoise` 上做区间剪枝：高空（`base + 1.55 <= 0`）与深地下（`base - 1.55 >= 1.5625`）直接跳过全部 40 阶 3D `BlendedNoise` 计算。
4. **节点级 3D 群系 + 2D 气候缓存**（`FarColumnSampler.noiseBiome`、`ColumnClimate2DCache`、`DistantHorizonsRoughGeneratorMixin`）：
   - 为每个 `FarColumnSampler` 配备 1024 槽 `(qx, qy, qz)` 群系缓存与 512 槽 `(qx, qz)` 2D 气候缓存，并共享 `Column2DBank` 已算出的大陆性/侵蚀/奇异性/深度偏移；`DistantHorizonsRoughGeneratorMixin` 统一改调 `sampler.noiseBiome` 并每节点仅解析一次 `groundBlock`。
5. **按 Region 索引的 `SectionStorage` 与纯区段快速恢复**（`SectionStorage`、`SectionSerializer`、`ColumnSections`）：
   - 维护 `regionLayers`（`ChunkPos.asLong(rx, rz) -> 存在数据/待写的 sectionY 集合`）及层名字符串缓存：`loadColumn` / `loadColumnSections` 对未保存 region 零分配、零切线程 O(1) 返回；已保存 region 仅探测本 region 实际存在的 Y 层，并通过 `SectionSerializer.loadFullSectionOnly` 仅解码 `FULL` 区段方块/群系，跳过实体、方块实体、计划刻、光照与附件。
6. **零拷贝 `TakenSections` 与调色板预判光源扫描**（`SectionTable`、`TakenSections`、`ColumnSections`、`DistantHorizonsChunkMixin`）：
   - `SectionTable.sameSnapshot` 使未变更区块的 `TakenSections.all()` 零拷贝返回；`DistantHorizonsChunkMixin` 在 `min/maxNonEmptyHeight` 间共享一次 `nonAirRange` 计算；`ColumnSections.lightSources` 增加 `section.maybeHas(MAY_EMIT_LIGHT)` 预判跳过非发光区段。

---

## 5. 全量实测基准对比（全表统一固定列）

以下所有数值均直接提取自仓库保留的 JSON 剖析文件（`run/bench-results/`）。

### 5.1 核心服务端场景对比（`Deep 8192` vs 原版 384，`rings = 6/8/14`）

#### A. 出生点预生成、静态加载与传送场景

| 场景 | 版本 | 目标耗时 (ms) | 内圈完成 (ms) | 外圈完成 (ms) | 远圈完成 (ms) | Proc CPU (ms) | Proc Cores | Srv% | Tick p95 (ms) | 分配总量 (MB) | 堆峰值 (MB) | GC (次/ms) |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Spawn Pregen Fresh | Vanilla (384) | 2,603.5 | — | — | — | 12,343.8 | 4.74 | 6.6% | 0.00 | 1,453.3 | 364.2 | 7 / 31 |
| Spawn Pregen Fresh | MaxY 1.0 基线 | 4,375.1 | — | — | — | 34,046.9 | 7.78 | 26.1% | 0.00 | 1,398.9 | 393.7 | 8 / 40 |
| Spawn Pregen Fresh | MaxY 1.1 (W6) | **3,367.9** | — | — | — | **26,187.5** | 7.78 | 32.0% | 0.00 | **879.8** | 475.1 | 6 / 32 |
| Spawn Pregen Reload | Vanilla (384) | 366.1 | — | — | — | 1,906.2 | 5.21 | 72.6% | 0.00 | 141.4 | 385.5 | 0 / 0 |
| Spawn Pregen Reload | MaxY 1.0 基线 | 945.2 | — | — | — | 7,015.6 | 7.42 | 23.1% | 0.00 | 121.5 | 473.1 | 0 / 0 |
| Spawn Pregen Reload | MaxY 1.1 (W6) | 948.5 | — | — | — | **6,843.8** | 7.22 | 21.4% | 0.00 | **118.5** | 378.1 | 3 / 11 |
| Static Gen | Vanilla (384) | 24,001 | 5,500 | 8,766 | 24,001 | 94,500.0 | 3.26 | 28.3% | 9.08 | 22,818.2 | 1,137.6 | 68 / 366 |
| Static Gen | MaxY 1.0 基线 | 24,003 | 8,332 | 16,560 | 24,003 | 145,750.0 | 5.03 | 35.9% | 33.24 | 36,062.9 | 1,985.0 | 46 / 494 |
| Static Gen | MaxY 1.1 (W6) | **17,246** | **5,611** | **9,747** | **9,747** | **114,203.1** | 5.13 | 31.5% | 43.36 | **16,784.5** | 2,204.6 | 37 / 568 |
| Static Reload | Vanilla (384) | 2,012 | 525 | 525 | 2,011 | 30,093.8 | 4.30 | 56.5% | 18.64 | 4,098.6 | 674.3 | 23 / 117 |
| Static Reload | MaxY 1.0 基线 | 13,002 | 2,510 | 5,762 | 13,002 | 38,968.8 | 2.16 | 41.6% | 18.44 | 3,762.6 | 519.7 | 26 / 115 |
| Static Reload | MaxY 1.1 (W6) | **2,510** | **1,587** | **2,258** | **2,510** | **19,375.0** | 2.58 | 38.9% | 28.72 | **1,432.3** | 599.3 | 11 / 71 |
| TP Gen | Vanilla (384) | 21,047 | 6,045 | 8,796 | 21,046 | 87,156.2 | 3.35 | 27.4% | 11.37 | 21,096.7 | 1,276.1 | 54 / 357 |
| TP Gen | MaxY 1.0 基线 | 27,306 | 12,807 | 21,062 | 27,305 | 162,859.4 | 5.04 | 47.1% | 29.79 | 47,488.3 | 2,242.3 | 40 / 605 |
| TP Gen | MaxY 1.1 (W6) | **13,669** | **8,430** | **13,669** | **13,669** | **118,796.9** | 6.36 | 36.2% | 32.10 | **21,446.0** | 2,705.5 | 32 / 561 |
| TP Reload | Vanilla (384) | 2,312 | 805 | 1,602 | 2,311 | 20,406.2 | 2.79 | 48.9% | 18.22 | 2,945.7 | 655.2 | 19 / 100 |
| TP Reload | MaxY 1.0 基线 | 10,548 | 4,151 | 6,697 | 10,548 | 40,468.8 | 2.60 | 38.8% | 18.83 | 4,544.5 | 622.5 | 22 / 115 |
| TP Reload | MaxY 1.1 (W6) | **2,803** | **2,052** | **2,552** | **2,802** | **26,562.5** | 3.41 | 38.7% | 21.47 | **1,724.6** | 510.0 | 11 / 77 |

*(注：表 A 中 `目标耗时` 在 Spawn Pregen 为 `wallMs`（其中 3D 预生成段 `spawn3dPrepMs`：Fresh `1,991 -> 1,663 ms`，Reload `137 -> 103 ms`），在 Static/TP 中为 `settleMs`；Static Gen 的 `farCompleteMs` 在 1.1 中为 `9,747 ms`，较原版 `24,001 ms` 快 **2.46×**。)*

#### B. 连续移动多速场景（15s/档，全档 `postTeleportTicketsSeen = 0`）

| 场景 | 版本 | Miss avg (max) | 视野完成速率 (secs/s) | Proc CPU (ms) | Proc Cores | Srv% | Tick p95 (ms) | 分配总量 (MB) | 分配率 (MB/s) | 堆峰值 (MB) | GC (次/ms) |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Move-X 6 bps | Vanilla (384) | 0.00 (0) | — | 16,031.2 | 1.07 | 22.2% | 11.35 | 3,477.0 | 231.9 | 1,141.2 | 7 / 56 |
| Move-X 6 bps | MaxY 1.0 基线 | 1.13 (17) | 113.2 | 25,187.5 | 1.68 | 32.8% | 24.53 | 6,072.2 | 404.8 | 2,036.6 | 5 / 63 |
| Move-X 6 bps | MaxY 1.1 (W6) | **0.00 (0)** | 113.1 | **16,578.1** | 1.10 | **18.0%** | **16.05** | **3,040.7** | **202.7** | 2,578.8 | 4 / 36 |
| Move-X 12 bps | Vanilla (384) | 0.00 (0) | — | 27,593.8 | 1.84 | 21.9% | 10.82 | 6,949.2 | 463.4 | 1,296.9 | 15 / 122 |
| Move-X 12 bps | MaxY 1.0 基线 | 0.00 (0) | 242.0 | 41,812.5 | 2.79 | 34.5% | 27.76 | 13,071.2 | 871.3 | 2,181.7 | 10 / 143 |
| Move-X 12 bps | MaxY 1.1 (W6) | **0.00 (0)** | 240.0 | **28,578.1** | 1.91 | **23.6%** | **17.69** | **6,834.4** | **455.7** | 2,581.5 | 4 / 103 |
| Move-X 24 bps | Vanilla (384) | 0.00 (0) | — | 48,375.0 | 3.23 | 26.8% | 11.55 | 12,904.5 | 860.5 | 1,435.3 | 25 / 249 |
| Move-X 24 bps | MaxY 1.0 基线 | 1.07 (9) | 475.9 | 74,718.8 | 4.98 | 44.1% | 32.95 | 25,100.8 | 1,672.7 | 2,034.4 | 20 / 278 |
| Move-X 24 bps | MaxY 1.1 (W6) | **0.00 (0)** | 469.3 | **51,562.5** | 3.44 | **27.3%** | **19.90** | **13,091.4** | **872.6** | 2,340.7 | 14 / 208 |
| Move-X 36 bps | Vanilla (384) | 0.00 (0) | — | 46,859.4 | 3.12 | 24.7% | 12.02 | 12,722.1 | 848.2 | 1,663.4 | 16 / 189 |
| Move-X 36 bps | MaxY 1.0 基线 | 214.13 (832) | 544.0 | 85,046.9 | 5.67 | 42.7% | 30.57 | 27,825.1 | 1,853.5 | 2,042.4 | 23 / 356 |
| Move-X 36 bps | MaxY 1.1 (W6) | **0.00 (0)** | **758.0** | **77,468.8** | 5.16 | **35.1%** | **25.47** | **20,270.8** | **1,350.7** | 1,887.9 | 25 / 326 |
| Move-Y 12 bps | Vanilla (384) | 0.00 (0) | — | 4,765.6 | 0.32 | 19.7% | 8.99 | 622.0 | 41.5 | 1,243.9 | 3 / 10 |
| Move-Y 12 bps | MaxY 1.0 基线 | 5.93 (46) | 129.3 | 22,906.2 | 1.53 | 34.3% | 24.13 | 7,138.6 | 475.7 | 2,024.2 | 5 / 59 |
| Move-Y 12 bps | MaxY 1.1 (W6) | **0.00 (0)** | **140.7** | **17,234.4** | 1.15 | **20.9%** | **16.94** | **3,870.8** | **258.1** | 3,194.7 | 2 / 44 |
| Move-Y 36 bps | Vanilla (384) | 0.00 (0) | — | 2,359.4 | 0.16 | 14.7% | 2.80 | 223.7 | 14.9 | 857.7 | 0 / 0 |
| Move-Y 36 bps | MaxY 1.0 基线 | 102.27 (169) | 382.6 | 66,328.1 | 4.43 | 38.4% | 37.05 | 21,309.4 | 1,421.9 | 2,097.0 | 15 / 266 |
| Move-Y 36 bps | MaxY 1.1 (W6) | **0.00 (0)** | **414.1** | **47,937.5** | 3.20 | **25.5%** | **18.81** | **11,656.4** | **777.2** | 3,066.6 | 5 / 116 |

*(注：原版为 2D 区块加载，垂直移动不触发新区块生成，故 `Move-Y` 原版仅作背景参考。)*

### 5.2 高度无关性专项对比（Wave 6，`Deep 8192` vs `Deep 1000000`，`run/bench-results/wave6-8k-vs-1m`）

| 场景 | 世界高度 | 耗时 / 远圈完成 (ms) | 3D 预生成 / 内圈完成 (ms) | Proc CPU (ms) | Proc Cores | Srv% | Tick p95 (ms) | 分配总量 (MB) | 堆峰值 (MB) | GC (次/ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Spawn Pregen Fresh | 8,512 | 3,474.3 | 1,685 | 27,218.8 | 7.83 | 33.7% | 0.00 | 871.1 | 471.8 | 6 / 39 |
| Spawn Pregen Fresh | 1,000,320 | 3,346.8 | 1,671 | 24,062.5 | 7.19 | 33.6% | 0.00 | 879.5 | 470.9 | 6 / 42 |
| Spawn Pregen Reload | 8,512 | 977.0 | 68 | 6,421.9 | 6.57 | 19.2% | 0.00 | 138.7 | 492.4 | 1 / 7 |
| Spawn Pregen Reload | 1,000,320 | 854.4 | 55 | 5,812.5 | 6.80 | 18.3% | 0.00 | 111.8 | 486.2 | 0 / 0 |
| Static Gen | 8,512 | 10,506 | 5,798 | 115,312.5 | 7.20 | 36.4% | 36.49 | 16,176.9 | 2,681.1 | 36 / 671 |
| Static Gen | 1,000,320 | 10,993 | 6,014 | 115,250.0 | 4.90 | 28.9% | 34.52 | 17,027.9 | 2,775.3 | 35 / 686 |
| Static Reload | 8,512 | 2,749 | 1,845 | 18,906.2 | 2.44 | 40.0% | 23.95 | 1,420.4 | 619.2 | 10 / 83 |
| Static Reload | 1,000,320 | 2,490 | 989 | 19,578.1 | 2.61 | 36.3% | 16.56 | 1,656.4 | 589.1 | 11 / 85 |

结论：维度高度增大 **117.5×**（8,512 -> 1,000,320）后，4 项核心指标（预生成、重载、冷生成 CPU 与分配量）完全保持平直 O(1) 高度无关特性。

### 5.3 Distant Horizons 专项基准对比（Baseline -> DH Wave 2，统一固定列）

#### Deep 8192（`height = 8,512`）

| 项目 | 线程 | 耗时 基线->优化 (ms) | 加速比 | 主吞吐 基线->优化 | Proc CPU (ms) | 分配 基线->优化 (MB) | GC 基线->优化 (次/ms) | 内容哈希 |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| `rough_st_d0` | 1 | 824.0 -> 179.9 | **4.58×** | 4.9 -> 22.3 nodes/s | 1,171.9 -> 390.6 | 50.7 -> 23.2 | 0/0 -> 0/0 | MATCH (`2821bce45f3294b7`) |
| `rough_st_d2` | 1 | 1,333.5 -> 329.6 | **4.05×** | 3.0 -> 12.2 nodes/s | 1,421.9 -> 593.8 | 189.2 -> 25.4 | 0/0 -> 1/15 | MATCH (`af0bf3e308baa984`) |
| `rough_st_d4` | 1 | 1,787.4 -> 328.8 | **5.44×** | 2.2 -> 12.2 nodes/s | 2,281.2 -> 359.4 | 635.9 -> 26.6 | 2/8 -> 0/0 | MATCH (`9406b161a36cd90f`) |
| `rough_mt_d2` | 8 | 1,676.3 -> 524.0 | **3.20×** | 19.1 -> 61.1 nodes/s | 13,000.0 -> 3,562.5 | 1,439.5 -> 197.8 | 8/37 -> 0/0 | MATCH (`d98b50936e0dda63`) |
| `saved_hit` | 4 | 115.8 -> 122.1 | 0.95× | 17,359 -> 16,472 cols/s | 921.9 -> 1,281.2 | 6.5 -> 6.5 | 1/4 -> 3/15 | MATCH (`3a8a0eac17abc525`) |
| `saved_miss` | 4 | 68.0 -> 4.7 | **14.34×** | 60,927 -> 968,665 cols/s | 359.4 -> 125.0 | 41.4 -> 10.1 | 0/0 -> 0/0 | MATCH (`6e6b4d57f9705325`) |
| `chunk_bridge` | 1 | 213.6 -> 230.9 | 0.92× | 5,754 -> 5,321 chunks/s | 562.5 -> 390.6 | 2.0 -> 1.2 | 0/0 -> 0/0 | MATCH (`76185406a4313fc6`) |

#### Deep 1000000（`height = 1,000,320`）

| 项目 | 线程 | 耗时 基线->优化 (ms) | 加速比 | 主吞吐 基线->优化 | Proc CPU (ms) | 分配 基线->优化 (MB) | GC 基线->优化 (次/ms) | 内容哈希 |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| `rough_st_d0` | 1 | 1,402.2 -> 269.5 | **5.20×** | 2.9 -> 14.9 nodes/s | 1,703.1 -> 437.5 | 55.1 -> 23.2 | 0/0 -> 0/0 | MATCH (`7add16a66adbc037`) |
| `rough_st_d2` | 1 | 1,904.5 -> 478.4 | **3.98×** | 2.1 -> 8.4 nodes/s | 2,015.6 -> 734.4 | 205.3 -> 25.3 | 0/0 -> 0/0 | MATCH (`4882160c05797be0`) |
| `rough_st_d4` | 1 | 2,958.8 -> 527.7 | **5.61×** | 1.4 -> 7.6 nodes/s | 2,984.4 -> 625.0 | 690.4 -> 26.5 | 2/5 -> 1/2 | MATCH (`8d09db1e24e83ea6`) |
| `rough_mt_d2` | 8 | 2,143.7 -> 567.0 | **3.78×** | 14.9 -> 56.5 nodes/s | 23,750.0 -> 3,937.5 | 1,547.5 -> 197.2 | 6/19 -> 0/0 | MATCH (`51176be7fba8869d`) |
| `saved_hit` | 4 | 113.5 -> 103.0 | **1.10×** | 17,723 -> 19,515 cols/s | 890.6 -> 828.1 | 6.8 -> 6.9 | 0/0 -> 1/3 | MATCH (`3a8a0eac17abc525`) |
| `saved_miss` | 4 | 78.7 -> 6.0 | **13.09×** | 52,472 -> 737,274 cols/s | 484.4 -> 93.8 | 43.1 -> 11.1 | 1/1 -> 0/0 | MATCH (`6e6b4d57f9705325`) |
| `chunk_bridge` | 1 | 316.4 -> 209.8 | **1.51×** | 3,885 -> 5,855 chunks/s | 546.9 -> 406.2 | 2.0 -> 1.2 | 0/0 -> 0/0 | MATCH (`4a547961297e80c6`) |

#### Rough LOD 核心阶段耗时拆解（线程累计 ms，Baseline -> DH Wave 2）

| 世界 / 项目 | heights 基线->优化 (ms) | heights 加速 | columns 基线->优化 (ms) | columns 加速 | biomes+pts 基线->优化 (ms) | biomes 加速 |
|---|---:|---:|---:|---:|---:|---:|
| 8k / `rough_st_d0` | 456.3 -> 93.7 | **4.87×** | 168.2 -> 69.0 | **2.44×** | 185.8 -> 7.4 | **25.1×** |
| 8k / `rough_st_d2` | 670.5 -> 95.7 | **7.01×** | 205.0 -> 67.4 | **3.04×** | 280.2 -> 160.5 | **1.75×** |
| 8k / `rough_st_d4` | 1,170.3 -> 94.6 | **12.37×** | 254.7 -> 99.4 | **2.56×** | 258.3 -> 129.8 | **1.99×** |
| 8k / `rough_mt_d2` (8T) | 7,238.0 -> 1,142.2 | **6.34×** | 2,142.9 -> 737.5 | **2.91×** | 2,743.9 -> 1,663.7 | **1.65×** |
| 1M / `rough_st_d0` | 706.9 -> 135.0 | **5.24×** | 270.4 -> 106.6 | **2.54×** | 286.3 -> 10.9 | **26.3×** |
| 1M / `rough_st_d2` | 1,032.0 -> 135.2 | **7.63×** | 317.0 -> 99.5 | **3.19×** | 435.8 -> 235.7 | **1.85×** |
| 1M / `rough_st_d4` | 1,892.0 -> 142.2 | **13.31×** | 418.9 -> 161.3 | **2.60×** | 410.8 -> 213.3 | **1.93×** |
| 1M / `rough_mt_d2` (8T) | 9,319.7 -> 1,271.8 | **7.33×** | 2,697.3 -> 862.6 | **3.13×** | 3,529.1 -> 1,892.2 | **1.87×** |

### 5.4 真实 Distant Horizons 3.3.3 同条件对比与移动远景层级切换空缺根因修复

为直接定位“移动导致 DH 远景层级切换时出现空缺”的问题，我们在同一套专用服务端（安装真实 `DistantHorizons-neoforge-3.3.3-1.21.1.jar`，相同种子 `12345`）上实现了端到端实测基准 `/maxy bench dhreal`（`MaxYDhRealBench.java` / `-Scenario dh-real`），直接驱动 DH 真实类 `DhRoughSurfaceGenerator`、`FullDataSourceV2`、`LodDataBuilder`、`DhLightingEngine` 与 `VerticalPages`，在 **原版+DH（384 高度）**、**MaxY+DH（Deep 8192，修复前）** 与 **MaxY+DH（Deep 8192 / Deep 1000000，修复后）** 上执行完全一致的 6 项测试，并审计每一列的数据完整性（`emptyCols`、降采样占位空列 `downEmpty`、父层回写空列 `upEmpty` 以及跨垂直分页失配 `pageMismatch`）。

#### 定位到的三处真实 DH 集成根因与修复

1. **根因 1（核心导致移动层级切换大面积空缺的 18s–167s 阻塞）**：`DistantHorizonsRoughGeneratorMixin.maxy$points` 此前对每个实心段调用 DH 原生的 `DhRoughSurfaceGenerator.getSurfaceBlockState(biome, x, z)`。当遇到洞穴群系（如 `dripstone_caves` / `lush_caves` / `deep_dark`）或小面积群系未命中 `biomeToBlockWrapper` 缓存时，DH 会同步调用 `DhChunkGenerator.generateChunks` 生成 **`4×4 = 16` 个完整世界高度区块**（在 8k 世界高达 8,512 格，在 1M 世界高达 1,000,320 格），且由于洞穴群系不在顶表占主导（`< 32` 格）**永远不会被写入缓存**，导致每一个含洞穴群系的远景列都重复触发 16 区块全高生成，单节点延迟暴涨至 **18–167 秒**、单轮分配 **123–126 GB**，直接饿死 DH 工作线程并在玩家移动切换层级时留下大面积可见空洞。
   - **修复**：新增 `SurfaceRuleProbe` + `SurfaceRulesContextAccessor` 与 `FarColumnSampler.surfaceBlock(...)`，绕开 `noiseChunk` 直接在 5 个探针点 O(1) 评估当前维度的 `SurfaceRules.RuleSource`，并按 `RandomState` 无条件缓存 `Holder<Biome> -> BlockState`（及 Mixin 侧 `IBlockStateWrapper` 缓存）。完全兼容所有原版与第三方群系/地形 mod，零区块生成开销。
2. **根因 2（跨 512 格垂直分页边界的父子页失配）**：`VerticalPages.PAGE_HEIGHT = 512` 在 `Deep 8192`（`minY = -8192`）上恰好将分页边界落在 `y = 0`（Page 15 `[-512, 0)` 与 Page 16 `[0, +320)`）。粗粒度父节点（`d=4` 每 32 格采样）若所有采样列均在 `y >= 0`，仅输出 Page 16，而玩家靠近后细粒度子节点（`d=2/1/0`）采到 `y < 0` 峡谷/洞穴时会输出 Page 15 + Page 16，在 16 次层级级联测试中实测触发 **`pageMismatch = 1/16`**。
   - **修复**：在 `DistantHorizonsRoughGeneratorMixin` 中为分页输出引入随细节层级单调递增的边界裕量 `pageMargin = detailLevel * 32`（`d=0 -> 0`、`d=1 -> 32`、`d=2 -> 64`、`d=3 -> 96`、`d=4 -> 128`），严格保证 `parentPages ⊇ childPages` 且 `d=0` 不产生多余空页，`Deep 8192` 与 `Deep 1000000` 的 `pageMismatch` 全部归零（**`0 / 16`**）。
3. **根因 3（真实区块转 LOD 路径的 37–61s 后台阻塞）**：`LodDataBuilder.createFromChunk` 在后台线程遍历整个 512 格垂直页时，会对页内约 20 个未加载空气区段逐格调用 `ChunkWrapper.getBiome`，经 `ChunkAccessMixin.maxy$placeholderNoiseBiome` 触发数千万次未缓存 3D 气候噪声重算（490 区块耗时 `37.2s` / `61.4s`）。
   - **修复**：在 `SectionTable.nearest(sectionY)` 与 `DistantHorizonsChunkMixin.maxy$biome` 中直接从已快照的 `TakenSections` 读取已加载区段或最近垂向区段群系（未加载区段由 DH 的 `getKnownSectionYs` 自动保留既有 LOD），490 区块转换时间降至 **`1.35s`（8k）/ `1.52s`（1M）**（提速 **27–40×**，且快于原版 384 高度的 `2.00s`）。

#### 真实 DH 3.3.3 统一固定列端到端对比（相同种子 `12345`）

| 场景 / 基准项 | 环境与版本 | 耗时 (ms) | 吞吐 (units/s) | 节点/级联 p50 (ms) | 节点/级联 Max (ms) | 进程 CPU (ms) | 内存分配 (MB) | 空列/降采样空/回写空/页失配 |
|---|---|---:|---:|---:|---:|---:|---:|---|
| `rough_st_d0` (4 节点, 1T) | 原版 + DH (384) | 2,076.4 | 1.93 | 459.1 | 461.2 | 2,187.5 | 144.5 | `0 / - / - / -` |
| `rough_st_d0` (4 节点, 1T) | MaxY 8k + DH (修复前) | 294.1 | 13.63 | 71.7 | 77.7 | 531.3 | 26.0 | `0 / - / - / -` |
| `rough_st_d0` (4 节点, 1T) | **MaxY 8k + DH (1.1)** | **279.9** | **14.34** | **71.5** | **76.6** | **468.8** | **25.4** | `0 / - / - / -` |
| `rough_st_d0` (4 节点, 1T) | **MaxY 1M + DH (1.1)** | **295.1** | **13.60** | **72.4** | **76.1** | **546.9** | **25.4** | `0 / - / - / -` |
| `rough_st_d2` (4 节点, 1T) | 原版 + DH (384) | 4,371.3 | 0.92 | 924.0 | 1,494.6 | 4,562.5 | 204.4 | `0 / - / - / -` |
| `rough_st_d2` (4 节点, 1T) | MaxY 8k + DH (修复前) | 36,418.1 | 0.11 | 130.3 | 18,193.4 | 40,578.1 | 9,961.0 | `0 / - / - / -` |
| `rough_st_d2` (4 节点, 1T) | **MaxY 8k + DH (1.1)** | **490.0** | **8.17** | **119.6** | **129.2** | **734.4** | **29.7** | `0 / - / - / -` |
| `rough_st_d2` (4 节点, 1T) | **MaxY 1M + DH (1.1)** | **491.3** | **8.15** | **120.8** | **133.3** | **750.0** | **27.4** | `0 / - / - / -` |
| `rough_st_d4` (4 节点, 1T) | 原版 + DH (384) | 12,499.2 | 0.32 | 1,643.7 | 5,927.6 | 14,437.5 | 2,811.5 | `0 / - / - / -` |
| `rough_st_d4` (4 节点, 1T) | MaxY 8k + DH (修复前) | 347,198.3 | 0.01 | 37,510.6 | 167,261.1 | 391,203.1 | 123,061.5 | `0 / - / - / -` |
| `rough_st_d4` (4 节点, 1T) | **MaxY 8k + DH (1.1)** | **520.5** | **7.69** | **119.3** | **158.5** | **593.8** | **31.4** | `0 / - / - / -` |
| `rough_st_d4` (4 节点, 1T) | **MaxY 1M + DH (1.1)** | **537.9** | **7.44** | **124.0** | **170.9** | **734.4** | **31.4** | `0 / - / - / -` |
| `rough_mt_d2` (32 节点, 8T) | 原版 + DH (384) | 5,573.6 | 5.74 | 1,053.1 | 2,207.1 | 40,281.3 | 2,349.8 | `0 / - / - / -` |
| `rough_mt_d2` (32 节点, 8T) | MaxY 8k + DH (修复前) | 40,357.2 | 0.79 | 138.3 | 39,409.7 | 313,656.3 | 126,068.0 | `0 / - / - / -` |
| `rough_mt_d2` (32 节点, 8T) | **MaxY 8k + DH (1.1)** | **581.5** | **55.06** | **131.6** | **157.0** | **4,281.3** | **231.4** | `0 / - / - / -` |
| `rough_mt_d2` (32 节点, 8T) | **MaxY 1M + DH (1.1)** | **580.5** | **55.20** | **128.0** | **157.4** | **4,265.6** | **214.0** | `0 / - / - / -` |
| `lod_transition` (16 级联 `d4→d0`) | 原版 + DH (384) | 20,123.2 | 0.80 | 1,010.2 | 1,121.5 | 20,437.5 | 1,240.4 | `0 / 0 / 0 / 0` |
| `lod_transition` (16 级联 `d4→d0`) | MaxY 8k + DH (修复前) | >600,000 (超时) | - | - | - | - | - | 超时中断 |
| `lod_transition` (16 级联 `d4→d0`) | **MaxY 8k + DH (1.1)** | **2,095.3** | **7.64** | **77.2** | **147.5** | **2,437.5** | **153.3** | `0 / 0 / 0 / 0` |
| `lod_transition` (16 级联 `d4→d0`) | **MaxY 1M + DH (1.1)** | **2,032.6** | **7.87** | **79.5** | **131.6** | **2,390.6** | **149.4** | `0 / 0 / 0 / 0` |
| `chunk_convert` (490 区块, 1T 后台) | 原版 + DH (384) | 1,997.6 | 245.34 | - | - | 2,750.0 | 1,209.3 | `0 / - / - / -` |
| `chunk_convert` (490 区块, 1T 后台) | MaxY 8k + DH (修复前) | 37,197.4 | 13.17 | - | - | - | 1,053.4 | `0 / - / - / -` |
| `chunk_convert` (490 区块, 1T 后台) | **MaxY 8k + DH (1.1)** | **1,354.9** | **361.77** | - | - | **1,843.8** | **51.2** | `0 / - / - / -` |
| `chunk_convert` (490 区块, 1T 后台) | **MaxY 1M + DH (1.1)** | **1,518.9** | **322.65** | - | - | **1,812.5** | **67.8** | `0 / - / - / -` |

> 结论：修复上述三处根因后，MaxY 1.1 + DH 在 `Deep 8192`（22× 高度）与 `Deep 1000000`（2,605× 高度）上的全部 6 项真实 DH 基准**均全面超越原版 384 高度 + DH**：粗远景与层级级联提速 **7.0×–24.0×**，真实区块转 LOD 提速 **1.32×–1.47×** 且内存分配降低 **17.8×–23.6×**，所有数据完整性与垂直分页失配计数全部为 **0**。

---

## 6. 正确性、存储兼容性与发行包门禁

### 6.1 自动化测试与黄金一致性矩阵

| 验证项 | 结果 | 证据值 |
|---|---|---|
| 单元测试（`gradlew test`） | PASS | 全部通过 |
| GameTests（`gradlew runGameTestServer`） | PASS | **211 / 211** 全部通过 |
| `GENDIGEST` (`Deep 8192`) | PASS | 表层 `127627a2683fd96e` (99 sections)，深层 `cc5e08ddf0277963` (81 sections)，与 1.0.0 逐方块一致 |
| `RINGORDER` / `RINGAUDIT` (`Deep 8192`) | PASS | `973acb0c4df53c38` (729 sections / 1,856,356 blocks)，`notLoaded=0 / notHeld=0 / beyond=0 / overlap=0` |
| 原有 DH 回归（`maxy bench dh`，8k / 1M） | PASS | 8k: `roughD0=e7f8e99cc0f40d93 (104)`, `roughD2=36b4f1ac3d6ac572 (107)`, `savedHash=8e3fd07707f8c263`; 1M: `roughD0=a1d6763d83b01293 (104)`, `roughD2=17cb193344209af2 (107)`, `savedHash=8e3fd07707f8c263` |
| DH 7 项基准套件哈希（8k & 1M） | PASS | 14 / 14 全部与未优化基线逐比特一致 |
| 发行包泄露扫描（`gradlew jar`） | PASS | `com/maxy/(selftest|gametest|bench)/` 匹配数为 **0** |

### 6.2 存储格式与 API 兼容性

- **存储格式**：继续沿用 `maxy_format = 1`（见 `docs/section-storage-format.md` 1.1.0 补充节）。新增的 `sky_light`、`sky_light_uniform`、`block_light_uniform` 与 `sky_source_digest` 均为可选字段：1.1.0 可直接无损读取 1.0.0 存档，缺少新字段时自动按既有逻辑回退，不破坏既有世界。
- **公共 API**：`com.maxy.api.*`（`MaxYApi`、`ColumnNoiseWindow`、`FarSections`、`SkyLayers`）签名与语义全部保持不变；任何自定义生成器或 modded `BiomeSource`/`Climate.Sampler` 若不满足纯 2D 验证条件，均自动回退到原版路径。
- **后续演进观察项**：DH 粗远景在 `d2`/`d4` 下剩余最大热点已转移至 `Climate$RTree$SubTree.search`（约占 Wave 2 总 CPU 的 19%），可作为后续版本（1.2+）的独立优化方向。
