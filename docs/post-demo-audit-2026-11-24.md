# demo 之后改动的系统性审计（2026-11-24）

> 派生文档，记录审计结论与整改顺序，不改变 `docs/design.md` 的规范。

## 1. 范围与基线

- **基线**：`228a529`（2026-11-09，P1/P2 gate 证据与测试套件清理）。覆盖层 demo 的验收在 `docs/acceptance-checklist.md` 的“最终状态（2026-11-08）”中记录，D4 在 `11ae6c8`（2026-11-09）关闭。此处把 demo 理解为这一时点。若你指的是其它提交，请告诉我，我会按那个基线重算。
- **规模**（`git diff 228a529 HEAD`）：79 个提交；`src/main` 251 个文件变化，+43,106 / −952 行（其中两份 worldgen JSON 占 5,860 行）；新增源文件 226 个（含测试）。
- `SectionRuntime.java` 6,465 行，292 个方法，约 91 个字段声明，本次改动 +4,300 行。

## 2. 方法与覆盖范围

- **全量模式扫描**（覆盖全部改动）：吞异常、阻塞等待（`join`/`get`）、反射、静态可变状态、系统属性开关、按键只增不删的映射、未引用类、测试代码在生产源集中的占比、配置项使用情况、`ponytail:` 标记。
- **深入阅读**（逐行核对代码路径）：`SectionRuntime` 的视图更新、`tick()`、停服路径、可见性搜索、`RUNTIMES` 注册表；`ChunkMapMixin` 与 `SectionStorage`/`CarverSnapshotStorage` 的保存路径；`ChunkStatusTasksMixin` 的 NOISE 入口。
- **未深入阅读**（需要第二轮）：生成管线内部（`VanillaSectionGenerationSession` 1,337 行、`SectionGenerationScheduler` 1,506 行、`VanillaSectionFeatureRegion` 978 行、`VanillaSectionFeatureDecoration` 614 行等，合计约 6,000 行）；客户端雾与光照（约 3,000 行）；56 个新增 mixin 的注入点语义。

本文不是 43,000 行的逐行审阅。下面的结论标明了证据来源。

## 3. 子系统清单

| 子系统 | 主要文件 | 线程归属 | 测试 | 风险 |
|---|---|---|---|---|
| 视图与三圈 | `SectionRuntime` 视图段、`ViewRings`、`FarRingSections`、`VisibilityOrder` | 服务端线程 | 单元测试 `ViewRingsTest`、`FarRingSectionsTest`；视图 GameTest | 高（见 F2、F3） |
| 生成调度 | `SectionGenerationScheduler`、`VanillaSectionGenerationSession` | 调度在服务端线程，阶段在工作线程 | 多个 GameTest 文件（`VanillaSectionGenerationGameTests` 等） | 高（未深入阅读） |
| 生成阶段（工作线程） | `VanillaSectionGenerationPipeline`、`VanillaSectionFeatureRegion`、`VanillaSectionFeatureDecoration`、`VanillaSectionTargetChunkAccess` | 工作线程 | GameTest | 中（未深入阅读） |
| 跨区段写入 | `VanillaSectionDeferredWriteBus`、`PendingWriteData` | 服务端线程 | 单元测试与 GameTest | 中 |
| 持久化 | `store/SectionStorage`、`store/CarverSnapshotStorage`、`ColumnMetadataStorage` | IO 邮箱 + 服务端线程 `join` | GameTest（持久化） | 高（见 F4） |
| 停服与保存 | `MinecraftServerMixin`、`ChunkMapMixin`、`SectionRuntime.close` | 服务端线程 | 无（见 F7） | 高（见 F1） |
| 光照 | `SectionSkyLightSources`、光照生命周期、`ThreadedLevelLightEngineMixin` | 混合 | GameTest | 中（未深入阅读） |
| 网络 | `network/SectionBatchPayload`、`SectionNetwork` | 服务端线程 | 部分 | 低 |
| 客户端渲染与雾 | `client/*`、`mixin/client/*` | 渲染线程 | 客户端自动测试 | 中（未深入阅读） |
| 测试与基准（生产源集） | `selftest/`、`gametest/`、`debug/`、`client/MaxYClientAutoTest`、`client/MaxYMovementBenchmark` | 混合 | 自身即测试 | 中（见 F6） |

## 4. 发现

### F1 停服循环与 `RUNTIMES` 的线程安全（严重）

- **停服死锁（已修复，待复测）**：`MinecraftServer.stopServer` 在 `while (chunkMap.hasWork())` 循环内等待。`SectionRuntime.close()` 只在循环之后才运行，循环期间仍有列元数据请求在产生，永远无法解析。证据：日志停在 `Saving worlds`（`run/logs/latest.log`，19:16:30），修复为 `MinecraftServerMixin` 在 `stopServer` 入口调用 `SectionRuntime.beginShutdown()`。
- **`RUNTIMES` 非线程安全**：`SectionRuntime.java:99` 是静态的 `Reference2ObjectOpenHashMap`。`prepareColumnMetadataForGeneration`（`SectionRuntime.java` 约 869 行起）通过 `RUNTIMES.get(level)` 读取它，而它从 `ChunkStatusTasksMixin.generateNoise`（第 37 行）调用。`generateNoise` 是 vanilla 的区块生成任务，按 vanilla 设计在工作线程执行（**据 vanilla 调用路径推断，尚未用线程名验证**）。服务端线程同时执行 `computeIfAbsent` 与 `remove`。这是数据竞争。
- **修复方向**：工作线程只需要按 level 查 runtime。改为 `ConcurrentHashMap`，或在 `ChunkMap` 上挂一个不可变引用，二者都不需要全局表。

### F2 视图更新器有四套，节奏互不相同（严重，与“三圈卸载-加载”直接相关）

- 内圈：`tick()` 中每个玩家每 tick 调用 `updateView`（`SectionRuntime.java` 约 2680 行）。
- 外圈：`refreshVisibility()`，条件为 `tickCount - visibilityRefreshTick >= 5`，或 `visibilityDirty` 且跨过一个 tick。`visibilityDirty` 在区段层级变化时置位（约 3319 行）。生成期间几乎每 tick 都会重跑。
- 远圈：`FarRingSections.compute`，每 5 tick 一次（`farRefreshTick`）。
- 模拟与方块模拟：`updateSimulationView`、`updateBlockSimulationView` 各自维护一套 `SectionTrackingView`（约 2052–2063 行）。
- 另外还有 `syncForcedViews`（强制视图）、原版视图票据（`addViewTicket`/`removeViewTicket`）、结构列票据（`STRUCTURE_COLUMN_TICKET`）。
- 结论：没有一个“唯一权威更新器”。每一圈的加载与卸载由各自的节奏决定，所以边界处会出现“卸载—加载”振荡。这是结构问题，不是某个参数的问题。

### F3 可见性搜索在主线程上的成本（严重，与卡顿直接相关）

- `VisibilityOrder.depths` 对外圈整个体积做 BFS，在服务端线程上执行。
- 纯计算基准（JDK 21，`build/classes`，全部区段已生成且开放，不含真实 `openFaces` 的开销）：半径 10 为 2.2 ms，16 为 6.1 ms，24 为 15.6 ms，32 为 35.6 ms。基准代码在 `scratchpad/visbench/VisBench.java`。
- 日志（`run/logs/latest.log`）：19:11:06 落后 82 tick，19:11:32 落后 217 tick（10,874 ms），此后持续出现 “Can't keep up”。视距被改为 32。
- 尚未在游戏内测量。`tickPhases` 的输出（见 F7）可以确认占比。

### F4 服务端线程上无超时的阻塞等待（高）

- `ChunkMapMixin.maxy$flushSectionWrites`（`saveAllChunks` 的 TAIL）→ `SectionStore.flush` → `SectionStorage.flush` → `barrier.join()`（`SectionStorage.java:190`）。`CarverSnapshotStorage.java:123` 相同。两处都没有超时。
- IO 邮箱卡住或工作线程阻塞时，保存线程会无限等待。F1 的停服问题在循环中，本条是循环之后的另一个阻塞点。
- `VanillaSectionFeatureDecoration.java:202` 的 `requestPlan(...).join()` 与 `VanillaSectionGenerationTasks.java:48` 的 `fillFromNoise(target).join()`，它们在哪个线程上执行，需要逐一确认。

### F5 生命周期：按玩家的映射有一处只增不删（中）

- `SectionRuntime.java:2929` 的 `lastPlayerPositions` 以玩家 UUID 为键，第 3173 行 `put`，从不删除。`removeView`（约 2300 行）也没有清理它。每个进过服务器的玩家都会留下一项。
- 其它按视图 UUID 的映射（`clientViewRings`、`sentVerticalRadius`、`viewRingStates`、`ringHoldings`、`views`、`viewLevels`）在 `removeView` 中都有清理，已核对。

### F6 测试与基准代码随生产源集发布（中）

- `src/main` 中 `selftest/`、`gametest/`、`debug/` 合计约 18,500 行；`client/MaxYClientAutoTest.java` 与 `client/MaxYMovementBenchmark.java` 合计约 2,900 行。
- 生产代码中有 31 处读取系统属性的开关（`Boolean.getBoolean`、`System.getProperty`、`Integer.getInteger`，不含 gametest）。开关分散，没有统一的入口。
- 反射：`SectionRuntime` 反射读取 `ServerChunkCache.mainThreadProcessor`（约 920 行），同时有三个访问器 mixin（`ChunkMapDistanceManagerAccessor`、`DistanceManagerTicketsAccessor`、`ChunkMapGeneratorStateAccessor`）访问同类私有字段。两种访问方式并存。

### F7 测试管线的缺口（高，直接对应你的第 5 条）

现有测试检查的是某一时刻的状态：holder 数量、单次 `updateView` 之后、单个 GameTest 的初始化场景。以下几类没有任何测试：

- tick 时长预算（没有断言 `lastTickNanos`，`MaxYGameTests` 中出现的只是基准摘要文本的检查）；
- 持续移动或飞行中的加载/卸载振荡（外圈边界）；
- 停服循环期间仍有新请求（`ChunkMap.hasWork` 与 `stopServer` 的交互只在 `SectionMapTest` 中以 `SectionMap.hasWork` 的形式出现，不是 `ChunkMap`）；
- 生成吞吐（每秒 section 数）。

这正是为什么 F1、F2、F3 在 210 个单元测试与 165 个 GameTest 全部通过的情况下仍然出现。

### F8 已知的设计缺口（中，已记录）

- `ColumnMetadata` 只在内存中，不持久化（`ColumnMetadata.java` 中的 `ponytail:` 标记）。
- `pendingWorldWrites`（传送门、命令等世界写入）不持久化。
- 生产源集中共 18 个 `ponytail:` 标记，其中多数是有上限的缓存（“整体清空代替 LRU”），上限已写在注释里，没有超出上限的监控。

### F9 雾（不动）

- 客户端雾相关类有四个：`FogControl`（340 行）、`SkyEnvironment`（271 行）、`GapFog`（246 行）、`FrontierFog`（178 行）。按你的要求，本轮不改雾，只记录重复。

## 5. 整改顺序（不是补丁清单）

1. **P0 线程与阻塞**：`RUNTIMES` 改为并发安全；确认 F4 的 `join` 所在线程，去掉服务端线程上无超时的等待，或加超时与失败路径。
2. **P0 单一权威更新器**：把内圈、外圈、远圈、模拟视图、强制视图、结构票据的决定收敛为每 tick 一次的纯计算“目标集合”（`ViewPlan`），再统一与当前状态做差分应用。这是你要求的“绑定到唯一的权威更新器”，也是 F2 的根治办法。**这是设计级改动，需要你确认方向。**
3. **P1 可见性成本**：在 P0 之后，用 `tickPhases` 的游戏内数据决定是增量化 BFS，还是按变化量降频。不要在没有测量前改节奏。
4. **P1 拆分 `SectionRuntime`**：按职责拆为视图控制、生成驱动、持久化、光照、网络、停服。每一步都要保留可测试的边界。
5. **P2 生命周期与开关**：`lastPlayerPositions` 在 `removeView` 中清理；31 处系统属性开关收敛到一个配置入口；测试与基准代码移出生产源集（独立源集或 `src/test`）。
6. **P2 测试管线**：增加 F7 列出的四类测试，其中 tick 时长与停服时序需要可复现的合成场景。

## 6. 已完成的诊断与修复（本轮）

- 停服入口关闭列请求（F1，已修复，GameTest 165/165，单元测试 210/210；保存并退出待游戏内复测）。
- tick 分相位计时（`TICK_PHASES`，`[MaxYBenchmark] tickPhases`，每 100 tick 一行，用于 F3 的游戏内确认）。

## 7. 未完成

- F1 的 `RUNTIMES` 线程安全、F2 的单一更新器、F3 的成本确认、F4 的阻塞点、F5 的泄漏修复、F6 的收敛、F7 的测试，本轮都没有改动。
- 生成管线与客户端渲染按第 2 节未深入阅读，需要第二轮。

## 8. 整改结果（2026-11-24，按用户授权）

设计文档的修订（只改了以下四处，其余位置未动）：
- §1.1 高度目标：demo 高度上限 4096，测试验证到 2048。
- §4.3 pending 载体：允许 `PendingWriteData`（原版生成流程的跨区段数据）与视图磁盘读取等待队列（`awaitingDiskLoad` / `diskReady`），并写明原因。
- §5.3 生成器兼容：改为一组 MaxY API 接入，不完整代理原版 `ChunkGenerator`；`maxy:no_height_patch` / `maxy:height_override` 标记为未实现。
- §9.1 客户端：删除“section 更新通过原版 `ClientboundLevelChunkWithLightPacket` 发送”的约束。
- §4.4 未改。代码改为遵守它（见下）。

代码整改：
- F1 `RUNTIMES` 改为 `ConcurrentHashMap`（`ServerLevel` 不覆写 `equals`/`hashCode`，按身份键不变）；`closing` 改为 `volatile`。
- F2/F3 可见性与远圈：去掉每 5 tick 的全量搜索与远圈重算，改为只在视图输入变化时运行（`markVisibilityDirty`：区段装载/卸载/面掩码变化、列增减、列元数据到达、视图中心或半径变化、视图移除、磁盘数据到达）。外圈 grace 过期是时间输入，用 `visibilityExpiryTick` 触发。这只统一了触发条件，四套更新器的结构没有改（见未完成）。
- F5 `lastPlayerPositions` 在 `removeView` 中清理。
- F4 服务端保存的 flush 最多等待 20 秒，超时记录错误并返回未完成；`close()` 仍无限等待，保证卸载时落盘。这只把阻塞变为可诊断，IO 线程本身卡死时保存仍会失败。

验证：编译通过；单元测试 210/210；GameTest 165/165（2026-11-24 20:20）。视图相关的游戏内自测（`/maxy viewtest`、`srv-view`）未在本轮运行，需要在游戏内复测，尤其是远圈数值与生成推进速度。

未完成（本轮不做，理由）：
- 单一权威更新器的结构统一（一个 ViewPlan 做差分应用）：设计级改动，影响 SectionMap 权威边界，需要单独的方案。
- 可见性搜索本身的成本（主线程上 O(外圈体积)，纯计算约 36 ms @ 半径 32）：只减少了运行次数，没有改算法。需要游戏内 `tickPhases` 数据后再决定增量化。
- 拆分 `SectionRuntime`（6,465 行）：体量大，需要独立计划。
- 把测试与基准代码移出生产源集、收敛 31 处系统属性开关：需要改源集与运行配置。
- 新增 tick 时长、停服时序、生成吞吐的测试：需要可复现的合成场景。

设计与代码之间仍然存在、需要你决定的冲突：
- design §3.1 与 §1.2：DimensionType 的 height 上限为 4064，且 `min_y + height <= 2032`，与 4096 的目标冲突。这两处未在授权范围内，未改。
- design §3.1 第 58 行（`minY=-64, height=1024` 合法）、第 419 行（P0 的 1024 行为基线）、第 507 行（§13 风险中的 1024 边界）仍写 1024：未改，待你确认是否随 4096 调整。
- design §1.2 第 18 行“受 BlockPos 的 12 位 Y 打包和 DimensionType 现有常量约束”：与 4096 的关系需要同样确认。
- design §7.1 第 291 行仍提到原版 packet 发送 section 光照，属于 §9.1 之外的位置，按要求未改。

## 9. 测试覆盖（2026-11-24，本轮补充）

新增 `SectionRuntimeInvariantGameTests`（各自独立批次，因为同一批次的测试并行运行、共享同一个运行时）：

- `visibilitySearchFollowsInputChangesOnly`：视图空闲 300 tick 时，可见性搜索次数不得超过输入变化次数；视图移动后恰好搜索 1 次。覆盖 design §4.4（dirty 为空时不做全量搜索）。
- `shutdownFailsNewColumnMetadataRequests`：停服（`beginShutdown`）之后，新的列元数据请求必须立即失败，不能等待。覆盖存档退出卡死的根因。

变异验证：临时恢复两处旧逻辑（每 5 tick 的周期搜索；停服时绕过 closing 判断），两个新测试都失败，失败信息分别为 “60 searches followed 0 changes in 300 ticks” 与 “must fail at once”。变异已撤销。

测试过程中发现的两个测试设置问题（不是产品缺陷）：
- 视图的区块没有保持加载（测试中玩家不在世界里，原版的玩家视图票据不存在）。修正：为视图区块加 START 区域票据，半径等于视图半径。
- 同一批次的测试与本测试共享运行时，搜索次数被其他测试污染。修正：每个测试独立批次。

变异运行时，与可见性无关的光照测试 `enclosedCaveKeepsSkyZeroAcrossRoofSectionReload` 也失败（原版本三次通过）。它依赖搜索的节奏，需要单独排查稳定性。

`scripts/client-command.ps1` 修补：结果行已输出但客户端在 `CompleteExitTimeoutSeconds` 内未退出时，改为 `EXIT_TIMEOUT` 并返回 3（原来会判为通过，漏掉保存退出卡死）。该脚本在本机从 PowerShell 启动时报 “gradlew.bat 不是内部或外部命令”，因此本轮改用 bash 直接调用 `gradlew.bat runClient` 并做同样的退出检查。

仍未覆盖的类别（以及原因）：
- `flush` 超时路径：依赖 Minecraft 的 IO 邮箱，无法纯单元测试。
- `RUNTIMES` 的并发访问：需要多线程压力测试，尚未写。
- `lastPlayerPositions` 在 `removeView` 中清理：只有代码改动，没有直接断言。
- tick 时长预算、飞行中外圈振荡、生成吞吐：需要游戏内的可复现场景，本轮只完成了存档退出的端到端检查（见下）。

## 10. 存档退出卡死：根因与修复（2026-11-24，游戏内验证）

现象：单人游戏中存档退出后客户端不退出。日志停在 `Stopping server` → `Saving worlds`；线程栈显示服务端线程一直在 `MinecraftServer.stopServer` 的 `while (chunkMap.hasWork())` 循环里（有时在 `ChunkMap.processUnloads` 自旋，有时在 `waitUntilNextTick` 中等待）。循环中没有任何 MaxY 帧，工作线程都空闲。

发现（按时间顺序，都来自游戏内日志与线程栈）：
1. 停服循环从不执行区块主线程（`ServerChunkCache.MainThreadExecutor`）的队列。区块续体与 MaxY 的请求都投递到这个队列，停服前排队的任务永远不运行。
2. `ServerStoppingEvent` 先于停服循环触发，`SectionRuntime.onServerStopping` 当时会清空运行时注册表并关闭它们。循环开始时 MaxY 已经不回应任何请求。
3. 循环里 `ChunkMap` 的卸载链（`scheduleUnload`）对 `getGenerationRefCount() != 0` 的区块反复重排，区块的生成引用数持续增长，循环无法结束。

修复（三处，都在停服路径上）：
- `SectionRuntime.beginShutdown()` 在 `stopServer` 入口调用：运行时进入 closing，放弃排队中的列元数据请求，并把尚未回应的 prepare 请求异常完成（`pendingPrepares`）。
- `ServerChunkCacheStopMixin`：停服循环的每次调用先执行区块主线程队列中的任务（`pollTask` 直到为空）。
- `SectionRuntime.onServerStopping()` 不再清空注册表、不再关闭运行时，只调用 `beginShutdown()`；运行时在关卡卸载时（`onLevelUnload`，即循环之后）关闭。

GameTest（`SectionRuntimeInvariantGameTests`，各自独立批次）：
- `shutdownFailsNewColumnMetadataRequests`：停服后新的列元数据请求立即失败。
- `shutdownAnswersQueuedColumnMetadataPrepares`：停服时排队中的 prepare 请求被回应。变异（去掉回应）时失败。
- `stopLoopRunsQueuedChunkMainThreadTasks`：停服循环的一次调用会执行区块主线程队列中的任务。变异（去掉排空）时失败。
- 全部 GameTest 169/169，单元测试 210/210（最终代码）。

游戏内结果（客户端退出时间 = 结果出现后 N 秒内退出）：
- 修复前（只有 `beginShutdown`）：生成途中存档退出在旧世界上卡死（EXIT_TIMEOUT）。全新世界的完整 viewtest 后退出正常。
- 只做 prepare 修复后：全新世界的完整 viewtest 后退出卡死 1 次（共 3 次中，另两次正常）。
- 加上主线程队列排空后：全新世界完整 viewtest 3/3 正常（3 s、8 s、5 s）；旧世界生成途中退出卡死 1 次（EXIT_TIMEOUT）。
- 再加上"停服时保留运行时"（第 2 条的改动）后：旧世界生成途中退出 2/2 正常（12 s、5 s）；全新世界完整 viewtest 2/2 正常（5 s、7 s）。

结论与局限：
- 最终代码下的游戏内样本很小（完整 viewtest 5 次、生成途中 3 次，其中旧世界 2 次），且卡死之前是间歇性的。目前只能说"复现场景下连续多次不再卡死"，不能说已经证明根治。
- 修复 2 与修复 3 都是对停服路径的改动：停服时仍在生成的区块会失败，不会被保存。这是预期行为。存档的数据持久化顺序变为：循环 → `saveAllChunks`（MaxY 段数据刷新）→ 关卡卸载时关闭运行时。这一顺序改变需要单独的存档完整性验证（本轮只验证了退出与重新进入世界能加载）。
- 诊断保留：`ServerChunkCacheStopMixin` 每 500 次停服循环调用输出一行 `[MaxYStopDiag]`，包含区块管理器的队列、前 3 个仍在更新的区块（生成引用数、是否可保存）和 MaxY 的挂起请求数。仅在停服循环中输出。
- 游戏内脚本：`scripts/client-save-quit.sh`（bash，每次复制新世界，检测世界打不开，卡住时抓取所有 JVM 线程栈后结束游戏进程）。原 `scripts/client-command.ps1` 的 `EXIT_TIMEOUT` 修补保留，但它在本机从 PowerShell 启动时报 `gradlew.bat` 找不到，需要单独修。

## 11. 存档完整性（2026-11-24，游戏内验证）

`/maxy persisttest`：在 `maxy:maxy_tall` 的测试区段放置石头、箱子（含物品）和命名僵尸，存档退出；重启世界后检查三者是否都在。

结果：
- 全新世界：`persisttest setup` 通过，存档退出后游戏在 14 秒内退出；重启后 `persisttest check` 通过（`PASS`，游戏 5 秒内退出）。
- 同一世界：生成途中存档退出（`viewtest 12` 开始后立即退出）后，`persisttest check` 仍然通过。

发现的测试回归：`persisttest setup` 在放置箱子后立即检查方块实体，而视图区段是异步装入的（`6e00307` 引入的异步环加载；保存数据由后续 tick 装入）。这个测试从未被 gradle 或 GameTest 覆盖，因此没有被发现。修复：setup 与 check 在放置或检查前等待区段装入（`awaitSectionLoaded`，最多 5 秒，期间持续 tick）。

脚本修补：`scripts/client-save-quit.sh` 之前在结果为 `status=FAIL` 时仍然打印 `PASS`，现在按结果的 `status` 判定；每次运行的日志文件名带时间戳，避免两阶段互相覆盖。

未解决的产品问题：测试暴露出，在视图区段尚未装入时放置箱子，不会创建方块实体（`buildScene` 报错）。设计 §4.3 要求 `ensureSection` 为 load-on-access，但块写入的路径看起来不会同步装入区段。这不影响存档完整性（装入后保存与加载都通过），但需要决定是否要让块写入同步装入区段。

## 12. 视图边界振荡与剩余工作（2026-11-25）

GameTest `viewStepsAcrossBoundaryWithoutReloadingSections`（批次 `maxyViewBoundary`，现在是必需测试）：视图在一个区段边界上来回移动 10 个周期，安装与卸载次数必须为 0。它在托管的 `maxy:maxy_tall` 上运行（平坦夹具的区段不是 MaxY 生成的，不能代表真实世界）。原来每个周期计到 2 次，计数的全部是同一个区段的重复安装，见下文。

根因（通过插桩确认，`CHURN` 日志已在修复后移除）：
- 计到的 20 次全部是中心区段的 `installViewSection`，没有卸载。该区段一直是已物化的（`materialized=true`），它的 ticking 级别在 31 与 32 之间随视图每一步切换（视图的模拟边缘正好经过中心）。
- 每次级别切换都经 `applyChangedLevel` 调用 `installViewSection`，它执行 `installs++` 并 `markVisibilityDirty()`：每一步都触发一次完整的可见性搜索。区段没有重载数据，但这是真实的主线程开销。
- 之前的假设（进入与离开内圈的交替、外圈宽限期、`lastVisible`）都不是原因；那两个撤回的改动也因此无效。

修复（已完成）：`applyChangedLevel` 中，已物化的区段只改变 ticking 级别时不再调用 `installViewSection`。变异检查：去掉修复后边界测试失败（"did 100 times"）；加上修复后 171/171 必需测试通过（边界测试计入）。

未确认：在这次测试里，三圈持有者的增删（每步约 15 个 `removeRingHolder`，多为从环进入内框的区段）没有引起卸载或重载，只是持有者集合的重算。第 3 条描述的"卸载-加载反复"是否还在真实世界出现，需要在游戏内观察（同一区段是否反复卸载再加载），这次没有验证。

测试基础设施的改动：
- `SectionRuntime.forgetAllViewsForTest()`、`viewCountForTest()`：检查开始时清空运行时中其他测试遗留的视图。
- 边界检查临时把服务端视距调到至少 6，并在 `finally` 中恢复（服务端视距同时裁剪圈层，GameTest 服务端默认视距很小，外圈会被裁掉）。
- `installCount()`、`dematerializationCount()`：安装与卸载的计数，供检查使用。

不稳定的测试：`entityUnloadSaveClearsInMemoryWithoutLosingFile` 有时失败（一次失败，一次通过，代码相同），它依赖 `awaitExtracted` 的 64 tick 时限，属于时序相关的测试，需要改成不依赖固定时限。另有 `sourceSectionUnloadStopsLightingActiveNeighbor` 在一次插桩运行中失败（"disabled section's block light DataLayer to be removed"），同代码复跑通过；插桩增加了日志量，时序相关，原因未定位。

剩余的主要 bug（按优先级，均未开始）：
1. 生成速度 <1 section/s 与主线程开销（第 1、2 条）：未复现，已测量（2026-11-25）。
   - 游戏内 `maxy dim` 后 `maxy gen bench 2 1000`（托管 `maxy:maxy_tall`，25 个新区块，同步 `getChunk`）：9984 ms，399 ms/区块（墙钟）。
   - 列元数据（`ColumnHeightmapSampler.sample`，`COLUMN_METADATA`）752 次（第一次运行，未按列记录，无法复核），平均墙钟 24 ms、CPU 16.5 ms，是 CPU 的主要部分（合计约 16.5 s CPU，多线程）。SURFACE 3326 次（墙钟 18.9 s），NOISE 2322 次（墙钟 5.7 s）。
   - 复测（新区域，偏移 2000，同一代码）：166 ms/区块；列元数据 221 次，都是不同的列（每列一次），全部走运行时的异步路径，会话回退路径为 0 次。两次基准相差 2.4 倍（399 与 166 ms/区块），基准不稳定。
   - 基准与游戏内是否一致：未证明，不能保证。基准是服务器线程上同步的 `getChunk` 循环（25 个区块、无玩家视野、无移动）；游戏内是视图票据驱动的异步区段请求，视距内有成百上千个区段，还有可见性搜索、网络与客户端。基准约 160 到 400 section/s，与你报告的 <1 section/s 对不上，原因未定。
   - 视图驱动测量（`maxy viewtest`，假玩家走服务端真实的视图路径，视距 8，全新区域；`VIEWTEST timing` 为新增的日志）：三次分别为 723、916、1150 section/s，稳定时间 14.5 到 21.7 秒。它仍不是真实玩家：没有客户端、没有网络、没有移动。
   - 列元数据：视距 8 的视图约 289 列，但测量生成了 2969 次元数据，每列一次，无重复，全部走运行时的异步路径，回退路径为 0。它们一直延伸到视图中心外 27 个区块：结构引用的邻域链（视图列需要结构起点 → 邻域列进入 STRUCTURE_REFERENCES → 再外推）经过托管层级的 `generateNoise`（`ChunkStatusTasksMixin`），为每个到达 NOISE 的列请求一次完整的列元数据（约 17 到 20 ms CPU/列）。这是 CPU 的主要部分。每个邻域列是否都必需，未验证。
   - 第一次运行的 752 次未能复核，之后的 221 次都是不同列。是否存在重复生成，需要按列记录的同一基准多次运行才能判断。
   - 可见性搜索的开销（纯计算半径 32 约 36 ms）仍是待查的项。
2. 块写入（`persisttest` 发现）：已修复，GameTest 覆盖已补齐，见 12.2。
3. 视图边界振荡：已修复（重复安装，见上文）；游戏内是否还有真实的卸载-加载待验证。
4. 时序相关测试的稳定性（上文）。

### 12.1 块写入与视图区段装入（2026-11-25，结论修正）

`persisttest setup` 在放置箱子前立即检查方块实体，中心区段尚未装入（`loaded=false`，视图层级 31，区段在下一 tick 才装入）。游戏内诊断显示，写入没有落地（箱子仍是空气）。原因：写路径在区段未就绪时把写入记为待定世界写入并取消原写入，待定写入只在内存中，装入后才重放。

尝试过的修复：写入时同步装入"正在等待磁盘数据"的区段（`loadAwaitedSectionForWrite`）。它在游戏内没有改善结果，因为该区段没有已保存的数据，所以它走的是另一条路径；GameTest 也无法区分有无该修复（变异检查时仍然通过）。因此已撤回，相关 GameTest 也已删除。

（更正：`persisttest` 的放置前等待已去掉，见 12.2。待定写入机制本身仍是设计的一部分，用来避免写入被后来的生成覆盖。）

真正的缺口：待定世界写入只在内存中，没有持久化（见第 8 节的未做项）。如果在重放之前存档退出，这些写入会丢失。这需要决定：
- 方案 A：把待定世界写入也持久化到 `PendingWriteData`（与跨区段待写数据相同的载体）。
- 方案 B：写入时同步装入或生成该区段（代价：服务端线程上的同步工作）。

### 12.2 按原版 `require=true` 的块写入（2026-11-25，根因已修复）

根因（MaxY 独有的判断，不是原版路径的问题）：`persisttest setup` 的箱子落在一个已生成、仍处于光照阶段的区段上（生成阶段 LIGHT，区段对象已经装入 `LevelChunk.sections`，`requires=false`，未物化）。`ensureSectionAccess` 对这种区段返回 `LIGHT_PENDING`。块实体钩子（`getBlockEntity` 的 HEAD 注入）原来只认 `READY`，于是返回 null，原版 `setBlockState` 因此没有创建方块实体：方块状态已经落地，方块实体为空。原版只要求区段对象在区块里（FEATURES 之后即可），光照阶段不是拒绝块访问的理由。

修复：
- `SectionRuntime.isBlockAccessReady`：块访问的就绪判断与原版一致，`READY`，或 `LIGHT_PENDING` 且区段对象就是区块里的那个对象。网络同步与持久化仍只认 `READY`（LIGHT_PENDING 不会被当作 FULL 发送或保存）。
- `SectionRuntime.loadForWrite`：块写入阻塞直到区段可访问（同 `generateNow` 的阻塞泵），超时才保留为待定世界写入。写路径（`LevelChunkBlockAccessMixin.ensureSectionReady`）对写入改用它，与原版 `setBlock`（require=true）一致。
- 阻塞泵 `pumpUntilLoaded` 装入已到达的磁盘数据并处理层级变化（与 tick 一致）。
- 之前为绕过问题加的"写入后强制物化"分支已删除：不需要它。

游戏内验证（真实世界，两阶段，`scripts/client-save-quit.sh`，去掉了 setup 与 check 中放置前/检查前的等待）：
- `maxy persisttest setup`：PASS，游戏在结果后 15 s 退出。
- 重启后 `maxy persisttest check`：PASS，游戏在结果后 2 s 退出。
- 修复前：setup 后箱子方块状态存在，方块实体为空（见 12.1 的诊断）。

GameTest：最终代码下 171/171 必需测试通过；可选的视图边界测试仍失败（见第 12 节，未解决）。

测试覆盖（已补齐）：
- 原来的 GameTest 覆盖不到这条路径。GameTest 服务端的平坦世界不含 `maxy:maxy_tall`，且 `SectionWorldgenEntry.isManaged` 对 GameTest 服务端一律返回 false，区段永远到不了 `LIGHT_PENDING`。变异检查（把 `isBlockAccessReady` 改回只认 READY）时 171 个必需测试全部通过，覆盖为零。
- 现在的做法（选项 a）：`GameTestDimensionMixin` 在 GameTest 的世界维度中加入 datapack 的 `maxy:maxy_tall`（MixinExtras `@WrapOperation`，注入 `WorldPreset.createWorldDimensions` 的调用）。`SectionWorldgenEntry.isTestFixture` 只把平坦主世界当作夹具（原来的 6 处 `instanceof GameTestServer` 判断统一改为它），`maxy_tall` 走生产路径，`isManaged` 对它为真。
- `blockWriteIntoUnloadedViewSectionLandsAtOnce` 现在在 `maxy_tall` 上运行：先断言写入时区段处于 `LIGHT_PENDING`（测试探针 `sectionAccessStatusForTest`），再断言方块实体。变异检查：READY-only 时该测试失败（方块实体断言），修复后通过。
- 最终代码：GameTest 171/171 必需测试通过；可选的视图边界测试仍失败（第 12 节未解决项）。
- 仍未覆盖：跨重启的持久化只由游戏内 `persisttest`（两阶段）验证，GameTest 不替代它。

已撤回的临时改动：变异分支。`persisttest` 的两处等待已去掉并通过验证（此前结论）。

### 12.3 F3 生成速率（2026-11-25）

F3 调试屏幕新增一行 `MaxY generation:`，用于卡顿时看区段的生成速度：
- `installed N/s`：每秒装入视图的区段数（`SectionRuntime.installs` 的增量）。
- `generated N/s`：每秒生成完成的区段数（`markGeneratedSectionFull` 计数）。
- `in flight N`：当前正在生成的区段数（`pendingGeneratedAccessCount`）。
- `server tick N ms`：服务端平滑后的 tick 耗时（`getCurrentSmoothedTickTime`）。
- 超过 3 秒没有更新时显示 `(no update for N s)`。

服务端每秒通过 `SectionRatePayload` 把这些数发给本层级的玩家（仅发给装了 MaxY 的客户端）。验证：真实玩家会话（`maxy viewtest` 期间）客户端收到 65 条统计，数值随生成过程变化。GameTest 171/171 必需测试通过。

注意：F3 的数字是每秒的平均，不是卡顿时刻的时间线。卡顿时打开 F3 看这一行即可。`in flight` 观察到上限 256，原因未定。

### 12.4 前线测量与 F3 口径修正（2026-11-25）

- 原 F3 的 `generated/s` 与 `in flight` 统计的是整个层级，包括结构引用链拉出的远处邻域列（最远 27 个区块），不是前线。已改为视图内口径：`generated in view`、`in flight in view`（及全部）、`waiting`、`missing in inner box`。
- `finishedInView` 只计 `markGeneratedSectionFull`，它不是完整的完成计数：静止基线里有 9 到 13 秒 finished=0，而 missing 仍在下降。前线的可靠指标是内框未装入数量及其变化。
- `maxy viewwalk` 测量（假玩家按速度飞，视距 8，全新区域，每个速度 40 秒，每秒一行 `VIEWWALK`）：
  - 速度 1（基线）：内框未装入 4264 → 0，约 21 秒全部装入。
  - 速度 8：4347 → 约 3200（40 秒后仍有约 3200 未装入）。
  - 速度 16：约 30 秒后内框接近空（4480）；等待数 13 到 169，在途 0 的时段多次出现。
  - 速度 24、48：内框始终接近空（4480），等待数稳定在 13 左右，在途 0。
- 假设（待验证）：前线生成按可见性搜索的深度分层放行。`admitViewGeneration` 只放行 `viewGenerationOrder` 中的等待区段，顺序来自 `VisibilityOrder.depths`；搜索只展开已知且有开放面的区段，所以前线每前进一层，都要等上一层生成、装入并刷新搜索。前线速度因此取决于每层的往返延迟，与生成吞吐无关。静止基线 21 秒装满 8 层，与此相符。待验证的办法：记录每次搜索的最大深度与每秒放行的区段数。
- 停服：速度 24 的那次停服超过 150 秒未退出。停服开始时有 6421 个持有者、卸载队列 2000，150 秒内停服 tick 不到 500 次。与之前的"保存退出卡住"同类，原因未定；速度 8 与 48 的停服正常。
- 验证分层假设（临时 `VISTRACE` 与分类日志，已删除）：不成立。
  - 可见性搜索每次的最大深度在 20 到 26 之间，覆盖约 900 到 7500 个格子，并不是每次只推进一层。
  - 等待请求经常不在搜索范围内（如某次 369 个等待只有 24 个被搜索到）。
  - 按 16 block/s 飞行时，内框未装入的区段分类（每秒一次）：几乎没有在生成中的（inFlight 0 到 128），等待的很少（13 到 169）；绝大多数（2000 到 4170）既不在生成、也不在等待、也不在搜索范围内。
  - 这些"无人请求"的区段中，没有一个在等磁盘（noneAwaitingDisk ≈ 0）；其中 900 到 1900 个已经处于 ticking 级别（noneBlockTicking）。
  - 第 28 秒以后这组数字完全不再变化：ticking 级别的未装入区段永远没有生成请求。
- 结论：前线卡住不是生成慢，而是请求丢失。`installViewSection` 只在级别变化时调用，一旦区段的生成请求失败或被丢弃，停止移动的区段就不会被重新请求，前线永远停在那里。
- 丢弃路径（临时 `DROPDBG` 日志，已删除）：
  - `requestGeneratedAccess` 的拒绝（"已保存"分支约 14700 次）、未成功完成、取消、等待队列删除，都不涉及卡住的区段：卡住的区段从未进入请求路径，没有任何相关事件。
  - 卡住区段的层级变化（33 → 32 → 31 → 45）全部发生在 `column=false`，即它所在的区块列没有加载。`applyChangedLevel` 在列为 null 时直接忽略变化：不安装、不请求。
  - 全局统计：列为 false 的层级变化约 21 万次，列加载约 5000 次。
  - 被跟踪的区块列在整个运行中一次也没有加载（列加载记录为 0），而它的区段已被视图的 ticket 持有在 ticking 级别。
- 结论：丢弃路径是 `applyChangedLevel` 的 `column != null` 守卫。列加载时会对该列所有持有者重放一遍 `applyChangedLevel`（列注册处），所以只要列能加载，区段就会被安装；真正的问题是这些列不加载。
- 假设（未验证）：列的加载依赖自身元数据与结构邻域列（`metadataWaiting`、`structureColumnTickets`），某些列可能永远等不到，这与前面测到的元数据邻域链一致。
- 下一步：检查卡住区块列的加载状态（ChunkHolder 状态、`metadataWaiting`、`structureColumnTickets`）。（已完成，结论见 12.5：上面的"列不加载"与"请求丢失"都是测量偏差，已更正。）

### 12.5 列不加载的原因：测量工具的偏差（2026-11-25，更正 12.4）

- 检查结果：卡住区块的元数据已就绪（`metaReady=true`），结构数据齐全，没有等待；区块持有者处于层级 34 到 38，超过 FULL（33），vanilla 不会为其生成 `LevelChunk`，所以列不加载。
- 原因：`FakePlayer.tick()` 是空实现（字节码只有 `return`），而 `ServerPlayer.tick` 会调用 `ServerChunkCache.move(player)` 更新区块追踪。因此假玩家移动时，vanilla 的区块票据一直停在起点，远处的区块永远到不了 FULL。
- 因此 12.4 中"列为什么不加载"和"请求丢失"的结论都由这个测量偏差引起，不是游戏里的行为。`applyChangedLevel` 的 `column != null` 守卫本身是正常的：列加载时会重放该列的所有持有者，不构成丢弃。
- 已修正 `maxy viewwalk`：每 tick 在移动后调用 `serverLevel.getChunkSource().move(player)`，模拟真实玩家的 tick。
- 修正后的测量（视距 8，全新区域，40 秒）：
  - 16 block/s：内框未装入数在 272 到 4598 之间，持续下降，每秒完成 96 到 560 个区段，等待很少。前线能跟上。
  - 48 block/s：内框未装入数稳定在约 3500 到 3700（约 4900 中），每秒完成约 100 到 450 个区段。前线落后，但不塌。
- 换算：视距 8 时，前进一个区块，面向飞行方向的内框面约 17×17 = 289 个区段。16 block/s 需要约 290 区段/s，接近实测吞吐；48 block/s 需要约 870 区段/s，远超实测的约 300/s。这只是本实现的吞吐，未与原版对照，不能用来判断原版能否飞出前线（"16 block/s 可持续"这个说法撤回）。常见移动中，步行约 4.3、疾跑约 5.6、创造飞行约 10.9 格/秒，都在这之内；创造疾跑飞行约 21.6 格/秒、鞘翅加速约 33.5 格/秒（来源见下）会超出，可能就是飞出前线的情形。之前写的"32 到 56 格/秒常见"是错误的，我没有查证就写了。来源：Minecraft Wiki 的 Person 与 Flight 条目（Flight 为存档镜像），以及 Games Learning Society 的 sprint 文章（鞘翅数字为第三方资料，未经核实）。
- 未解决：两次测量的游戏在结果后超过 60 秒才退出（`EXIT_TIMEOUT`），这是保存退出慢的问题，原因仍未定位（见 12.4 的停服条目）。

### 12.6 邻域等待与唤醒改动（2026-11-25，已撤回）

- 测量（MaxY，16 block/s 走动）：元数据 1024 到 1136 个；轮询版本的邻域询问 101,209 次（1150 个邻域到达，每个约 88 次），重试 1345 次，邻域平均等待 366 毫秒、最长 1.8 秒。
- 唤醒改动（邻域到达时只唤醒等待它的列）：询问降到 2,219，但邻域平均等待升到 1,428 毫秒（最长 9.5 秒），重试 28,037，前线没有改善（约 200/289），边界测试失败（失败时 83 个列仍在等结构请求，请求都在途）。
- 按邻域单独重试的版本：重试 0，询问 2,309，邻域平均等待 1,055 毫秒，前线仍约 200/289，边界测试仍失败。
- 结论：撤回唤醒改动，代码回到轮询版本（171/171 通过）。前线的限制是邻域结构引用的延迟，不是轮询开销；轮询的询问次数是主线程开销，但去掉它并没有让前线变快。

### 12.7 结构邻域请求：降到 STARTS，轮询改回调，高危标记（2026-11-25，待验证）

- **改动 1：邻域请求降到 `STRUCTURE_STARTS`。** `VanillaSectionStructureIndex.from` 读取邻域数据时只用 `neighbour.starts()`，而 starts 在 `STRUCTURE_STARTS` 已经定型。原来请求 `STRUCTURE_REFERENCES` 会让邻域自己再依赖它的 17×17 个 starts，每个请求展开一圈。目标列自己的数据仍请求 `STRUCTURE_REFERENCES`，因为它需要自己的 references。对应代码：`SectionRuntime.getNeighbourStructureData`、`requestNeighbourStarts`。
- **改动 2：轮询改为回调。** 邻域请求完成（成功）时，`wakeStructureWaiters` 只唤醒等待它的列。已移除：`tickGeneration` 中每 tick 的 `pumpMetadataRequests`、每 10 tick 的 `pumpStructureColumns`、以及 20 毫秒的 `scheduleColumnRetry`。空结果后按 `STRUCTURE_RETRY_MILLIS`（250 毫秒）延迟重试，且只在仍有列等待时重试。这个延迟重试是保留的兜底，需要计数确认它的频率。
- **高危标记（未测量）：`SectionRuntime.requestNeighbourStarts`。** 一个等待列的工作量在 17×17 邻域内是有界的，但每个邻域自己的工作量可能随列的分段数增长，也就是随世界高度增长（maxy_tall 的分段数远多于主世界）。在依赖这条路径之前，需要测量每列耗时随高度的变化。
- **背景**：12.6 的唤醒改动曾因边界测试失败和重试风暴被撤回。这次的目标状态和重试方式都不同，需要重新验证。

**实施结果（2026-11-26）**

- 实际改动：邻域请求降到 `STRUCTURE_STARTS`（`requestNeighbourStarts`），目标列自己仍请求 `STRUCTURE_REFERENCES`；空结果后按 250 毫秒重试，持有者不存在时按 20 毫秒重试；列的数据到达时用 `structureWaiters` 只唤醒等待它的列；每 tick 的重新检查只读缓存、不发请求。
- 更正：前面“每个缺失的邻域都被重新请求”的说法不对。`fromColumn` 在目标列自己的数据为空时就返回了，不会去请求邻域；实际发出的请求几乎全部是目标列自己的 `STRUCTURE_REFERENCES`（walk 中 `neighbourStartRequests` 与 `structure_starts` 的任务计数都接近 0）。风暴的来源是这些目标列请求在空结果后被每 20 毫秒重新发出。
- GameTest：只用回调（不做每 tick 检查）时，`viewStepsAcrossBoundaryWithoutReloadingSections` 失败，等待列都在等自己的 `STRUCTURE_REFERENCES` 请求（持有者在生成中）。加上只读的每 tick 检查后 171/171 通过。这说明回调漏掉了某些唤醒，原因未确定（候选：请求挂在被替换的持有者的 future 上）。
- walk（16 格/秒，40 秒）：MaxY 结构请求 1655 次，其中空结果 522 次（每次都会触发一次 250 毫秒的重试），单次请求平均约 250 毫秒。卸载自旋仍然约 15.6 万次/tick，说明自旋仍由在途的目标列请求持有的邻域引用驱动。前线平均约 150，与之前的波动范围一致。
- 未解决：目标列的 `STRUCTURE_REFERENCES` 请求为什么有约 31% 很快返回空结果（约 20 毫秒），以及回调为什么会漏唤醒。

**空结果原因（2026-11-26，游戏内统计）**

- 空结果全部是 `STRUCTURE_REFERENCES` 的 `Unloaded chunk`，由原版 `GenerationChunkHolder.scheduleChunkGenerationTask` 立即返回（`isStatusDisallowed`）。持有者仍是同一个且可见，票据只有 `maxy_structure_column@36`（我们自己的票据），最新状态为 `structure_starts`。
- 票据等级 36 按 `ChunkLevel.generationStatus` 允许到 `biomes`，`REFERENCES` 本应允许；所以拒绝来自持有者的 `highestAllowedStatus` 没有跟上票据等级。该字段只在 `DistanceManager.runAllUpdates` 处理 `chunksToUpdateFutures`（等级变化的持有者）时更新。
- 两个修法的结果：(a) 新票据延后一 tick 再请求：卡住 GameTest，已撤回；(b) 空结果后 20 毫秒重试，或在下一次距离更新后重试：GameTest 171/171 通过，但空结果仍有 430 到 580 次/walk，没有减少。
- 结论：空结果是持有者状态滞后造成的瞬时拒绝，主要代价是 20 到 250 毫秒的延迟；它不是卸载自旋的根源。自旋仍由在途目标列请求持有的邻域引用驱动（walk 中约 1585 次请求，平均约 329 毫秒，每次持有 289 个邻域引用）。
- 未确定：为什么距离更新之后 `highestAllowedStatus` 仍然没有刷新（需要确认该持有者是否进入了 `chunksToUpdateFutures`）。

> 更正（2026-11-27，见 12.8）：上面 355、357、365 行把卸载自旋归因于目标列的 `STRUCTURE_REFERENCES` 请求，这一点不成立。自旋的持有者是被拿回的区块，被 FULL 生成任务引用。空结果与重试的分析本身不受影响。

### 12.8 卸载自旋：机制、实验与未闭合项（2026-11-27）

- **机制。** 原版 `ChunkMap.scheduleUnload` 的回调（反编译源码 `ChunkMap.java` 第 504 到 527 行）只检查 `isReadyForSaving()`，不满足就无条件重新排队自己（第 506 到 507 行）。它不检查区块是否已被拿回。区块在卸载调度后被 `updateChunkScheduling` 从 `pendingUnloads` 拿回（第 387 行附近），旧回调仍在 `unloadQueue` 里循环。只要仍有生成引用，循环就跑满 tick 的时间预算。每 tick 9 万到 29 万次重入，都来自这一个循环。
- **样本。** 抽样的自旋区块全部 `inPending=false`，即都已被拿回；票据等级 44 或 36；引用 1 到 49；被 FULL 调度任务覆盖（每个 1 到 11 个）。目标列的 `STRUCTURE_REFERENCES` 请求不是引用来源。
- **拿回来源。** 每次 walk 拿回约 1142 次，新等级为 42（34 次）、43（300 次）、44（808 次）。拿回时距离 1 内没有 MaxY 票据（1045 次中 own 0、neighbour 0）。MaxY 直接加票据时，目标区块本身处于待卸载状态的次数为 0。拿回看起来来自原版的视野层级传播，但距离 2 以上的 MaxY 票据传播没有排除。（更正见 12.10：拿回来自 MaxY 结构引用票据的 8 格传播，不是原版视野。）
- **未解释的耦合。** 拿回次数在 14:46:14 起持平，自旋在 14:46:15 开始。两者的先后关系未解释。
- **A/B 实验。** 在 `scheduleUnload` 入口加一个判断：区块已回到 `updatingChunkMap` 就结束这条回调链（TEMP，未提交）。

| 指标 | 基线 | 加判断 |
|---|---|---|
| 每 tick 重入 | 9 万到 29 万 | 0 到 2 |
| processUnloads 每 tick | 此前测得约 17 到 21 ms | 约 1 ms |
| FULL 等待（同一时段，每次完成） | 约 2 到 4 秒 | 约 0.1 秒 |
| 等待中的 FULL 数 | 35 到 68 | 0 |

  取消的链 1096 条，与拿回次数同量级。GameTests 171/171 通过（含 TEMP 仪器）。这只是一次 walk 的结果，尚未重复。
- **原版对照（代码，未测量）。** 原版没有这个判断。在"拿回 + 仍被引用 + FULL 转换过久"的条件下，原版会走同一条空转路径，所以 FULL 转换过久时原版也会出现风暴。原版通常不出现，是因为 FULL 转换快、引用很快归零，这一点只是推断。
- **光照通知。** 每个窗口 1 万到 5 万次，全部打在可见区块上（不是不可见区块的垃圾通知）。它们与主线程 mailbox 的工作量基本同量级，但"FULL 转换前面排着什么"没有逐条确认。
- **未闭合。**
  1. MaxY 在 FULL 转换上加了什么，使等待达到 2 到 4 秒（下一步）。
  2. 拿回来源中距离 2 以上的 MaxY 票据传播。
  3. 拿回停止与自旋开始的先后关系。
  4. 去掉 MaxY 额外负载后的原版对照。
- **待定。** 取消回调是偏离原版语义的改动，是否做成正式改动需要决定。TEMP 仪器还没有清理。

### 12.9 MaxY 在 FULL 转换路径上的增量（2026-11-27）

- **FULL 转换本身。** 主线程的 FULL supplier（`ChunkStatusTasks.full`）构造 `LevelChunk`、`setFullStatus`、`runPostLoad`、注册方块实体。MaxY 在构造函数末尾调用 `ColumnWindow.enable`（`LevelChunkMixin`），它只对各分段做一次 `hasOnlyAir` 扫描并释放纯空气分段。代码上看开销很小，未测量。FULL 本身的额外工作不是等待时间的主因。
- **光照通知。** MaxY 的分段进出视野走光照引擎：`VanillaSectionLightAdapter.onSectionLoaded` 调用 `maxy$enableSection`，`onSectionUnloaded` 调用 `maxy$disableSection`，二者都会在 `checkNeighborBoundaries` 中对每个带方块光的边界方块调用 `checkBlock`。`onSectionLoaded` 还会调用 `checkBlockSources`，对每个发光方块调用 `checkBlock`。每次分段启用或禁用会把 27 个邻近分段标记为受光照影响（`LayerLightSectionStorage.markSectionAndNeighborsAsAffected`），swap 时每个分段投递一个主线程通知（`ServerChunkCache.onLightUpdate`）。
- **数据（一次 walk，半径 8，16 格/秒）。** MaxY 光照操作合计约 21.2 万次：启用 2.55 万，禁用 1.09 万，`checkBlock` 17.5 万。同一时段主线程光照通知约 82.5 万次。窗口级比例约为每次操作 4 到 7 个通知。通知全部打在可见区块上（见 12.8）。
- **A/B 修正（同日，TEMP 跳过 `checkBlock`，已还原）。** 跳过 `VanillaSectionLightAdapter.checkBlock` 后，主线程光照通知几乎不变（825k 变为 866k，同一量级），后期 FULL 等待也几乎不变（约 78 ms 变为约 67 ms）。所以 `checkBlock` 既不是通知来源，也不是 FULL 等待的原因。上面"这些通知排在 FULL 转换前面，使 FULL 等待变长"的推断，对 `checkBlock` 不成立。
- **邻居标记 A/B（同日，TEMP 跳过 27 邻居标记，已还原）。** `LayerLightSectionStorageMixin.maxy$enableSection` 和 `maxy$disableSection` 各调用一次 `markSectionAndNeighborsAsAffected`，drain 循环对方块层和天空层都执行，所以每次启用或禁用标记两层。跳过后主线程光照通知从约 82.5 万降到约 55.5 万（减少约三分之一），说明这部分是通知的真实来源之一。但稳态 FULL 等待不变：窗口 20 到 30 每次完成约 28 ms 对 26 ms，后段约 78 ms 对 89 ms。所以邻居标记不是 FULL 等待的原因。剩余约 55 万次通知的来源未确定。原版没有分段级的光照生命周期，区块光照只在初始化时标记一次，所以这部分增量是 MaxY 独有的。
- **结论。** 光照路径的两块（`checkBlock` 和邻居标记）都不驱动稳态 FULL 等待。目前能驱动稳态 FULL 等待的只有自旋（取消回调的 A/B 已验证）。因此没有找到 MaxY 在 FULL 转换路径上的增量能直接造成风暴。MaxY 的光照操作是真实开销，但不是风暴的原因。

### 12.10 拿回来源：MaxY 结构引用票据的 8 格传播（2026-11-27）

- **结论。** 拿回不是原版视野传播。来源是 MaxY 的结构列票据（`STRUCTURE_COLUMN_TICKET`，`STRUCTURE_REFERENCES` 等级为 36），经 ChunkMap 的距离传播，把周围 8 格（等级 37 到 44）的区块拿回。12.8 中"来自原版视野层级传播"的推断作废。
- **等级。** `ChunkLevel.byStatus(STRUCTURE_REFERENCES) = 36`，`byStatus(STRUCTURE_STARTS) = 44`。12.8 中按 REFERENCES=44 的推算作废。
- **测量（半径 8，16 格/秒，初始加载期）。** 一次运行共 278 次拿回：242 次（87%）能被 MaxY 结构引用票据的传播精确解释，绑定距离为 6 格 37 次、7 格 109 次、8 格及以上 96 次；起始票据绑定 0 次；36 次（13%）时没有任何 MaxY 票据。另一次运行共 1074 次拿回，结论相同（660 次精确相等，0 次 MaxY 偏低）。
- **机制（代码推断，与测量一致）。** MaxY 为每个列请求 `STRUCTURE_REFERENCES`，票据等级 36。原版生成要求 STARTS 邻域（半径 8），所以票据让 17×17 的邻域都成为 holder（等级 37 到 44）。请求完成后票据移除，外圈掉到待卸载；相邻的新请求又把它们拿回（`updateChunkScheduling`）。拿回后若仍被 FULL 任务引用，就会自旋（12.8）。
- **与已有设计的对照。** 视图环已有 grace 和 hysteresis（提交 9ed55be），结构列票据没有。
- **未闭合。** 拿回集中在初始加载期，原因未查清。两次运行的拿回次数差异很大（278 与 1074），需要确认 walk 的时序是否一致。

### 12.11 FULL 转换等待：MaxY 与原版对照（2026-11-27）

- **方法。** `maxy vanillawalk` 与 `maxy viewwalk` 用同一参数（760000 200000，半径 8，16 格/秒，40 秒）。原版基线需要整局 `-PmaxyForceVanilla=true`，walk 中途切换太晚，存档区块已经窗口化。跑通原版基线前修了一个 MaxY bug：`LevelChunkMixin.maxy$windowColumn` 没有检查 `Config.p3Enabled()`，原版模式下区块仍被窗口化，分段为 null，数据包 mixin 空指针崩溃。两边都保留取消回调（TEMP），比较的是同一条 ChunkMap 路径。
- **FULL 等待**（FULL 阶段开始到主线程开始执行转换，每次完成）：
  - 早期（窗口 2 到 4）：MaxY 约 4.2 到 4.8 秒；原版 0.1 到 0.5 秒。约 10 倍以上。
  - 稳态：原版典型 5 到 9 毫秒，偶发 20 到 35 毫秒；MaxY 典型 10 到 60 毫秒，并偶发 0.3 到 1.2 秒的尖峰。约 2 到 5 倍，且只有 MaxY 出现尖峰。
- **前线。** 原版 13 秒填满 289 个区块；MaxY 需要 24 秒，9 到 14 秒之间停在约 130 到 140 个。
- **含义。** MaxY 的 FULL 主线程排队确实是原版的多倍。FULL 等待决定生成任务钉住邻域的时长（见 12.8、12.10），所以会放大自旋。但它的来源还没有查：排在 FULL 前面的是什么，早期 4 到 5 秒和稳态尖峰各自来自哪里，还没有分解。
- **更正。** 分项计时（tickServer 等）在两次运行间不一致（原版 35 到 40 毫秒，MaxY 1 到 28 毫秒），不能作为结论，需要先校验计时器。
- **基础设施。** `scripts/client-save-quit.sh` 新增可选环境变量 `MAXY_GRADLE_EXTRA`（额外 Gradle 参数，用于 `-PmaxyForceVanilla=true`）。`LevelChunkMixin` 的窗口化判断增加了 `Config.p3Enabled()`。

### 12.12 FULL 消息的队列分解（2026-11-27）

- **队列组成**（`VIEWWALK mainQueue`，每窗口快照）。执行器的待执行任务几乎全是 `ServerChunkCache`（光照通知）。排序器里排队的是等级 31 到 33 的 chunk 消息（以 FULL 为主，未逐条确认）：MaxY 40 到 110 个，原版 0 到 10 个。
- **到达。** 窗口 2 到 4，MaxY 每窗口 4 到 5 万次光照通知，原版 2 到 5 千次。去掉 `checkBlock` 后早期突发不变（4 万到 5 万）。去掉分段启用禁用的 27 邻居标记后降到 2 到 4 万，稳态约降 60%。剩下的早期突发来源未确定。
- **排空。** 排空速率（`chunkPoll work` 增量）与到达同量级，但 MaxY 早期积压 3000 到 6600，原版不到 250。
- **反证。** 去掉邻居标记后，执行器积压降到 600 到 900，窗口 2 到 3 的 FULL 等待仍约 4.7 秒。所以早期 FULL 等待不只由执行器积压决定。
- **代码（原版 `ChunkTaskPriorityQueueSorter.pollTask`）。** 每个处理器只有一条串行链：取一批消息，等它们全部在主线程执行完（`allOf`），才取下一批（`thenAccept(pollTask)`）。所以 FULL 消息要等排在它前面的每条排序器消息都执行完，而每条消息又要排在执行器 FIFO 里。FULL 等待 ≈ 排序器队列位置 × 每条消息在执行器里的延迟。
- **对应的前线。** MaxY 在 9 到 14 秒停在约 130 到 140 个区块，与排序器队列和积压最高的窗口一致（见 12.11）。
- **未闭合。** 排序器等待和执行器等待各占多少没有分开测。早期执行器剩余 2 到 4 万次光照通知的来源未确定。需要给每条 FULL 消息加两个时间戳：出排序器的时刻、开始执行的时刻。

### 12.13 串行链的周转与 FULL 等待（2026-11-27，更正 12.12）

- **测量。** TEMP mixin `SorterMeasureMixin` 记录排序器每批消息从交给处理器到全部完成的时间（周转）。MaxY 与原版同参数 walk，两边都保留取消回调。
- **早期（窗口 2 到 4）。** MaxY 每批周转 6 到 24 毫秒，排序器队列 50 到 110，FULL 等待 3.5 到 4 秒。原版每批 2 到 3 毫秒，队列 10 到 17，FULL 等待 0.3 到 0.5 秒。
- **稳态（窗口 19 到 23）。** MaxY 周转 0.2 到 1.5 毫秒，FULL 等待 14 到 1000 毫秒，尖峰多。原版周转 0.5 到 2.4 毫秒，FULL 等待 3 到 14 毫秒。
- **粗略分解。** FULL 等待 ≈ 排在前面的批数 × 每批周转。早期两个因子在 MaxY 都大约高 3 到 8 倍，乘积约 10 倍，与观测的 FULL 等待差距一致（只到数量级）。
- **周转的来源。** 每批周转主要是执行器 FIFO 排队，与执行器积压同步（早期 MaxY 1000 到 6600，原版不到 250）。但周转里也包含 FULL 转换本身的执行时间，尚未分开。
- **反例已测（nomark3）。** 跳过邻居标记后，早期（窗口 2 到 4）每批周转为 32、20、16 毫秒（基线 24、13、6），FULL 等待 3.5、3.8、4.4 秒（基线 4.0、3.5、4.1），排序器队列 71 到 82（基线 38 到 75）。周转和等待都没有下降。所以"光照积压 → 周转 → FULL 等待"这条链，对邻居标记这部分不成立。执行器积压的窗口快照很嘈杂，不能单独作为证据。
- **结论（更正）。** 排序器串行链是 FULL 等待的路径，但每批周转（早期 12 到 30 毫秒）不随光照积压下降，所以它不是执行器里的光照排队。下一个怀疑对象是批次内的 FULL 本体执行时间（MaxY 在 LevelChunk 与分段上的工作）。需要用采样分析区分这两者。

### 12.14 主线程采样：早期的时间花在哪里（2026-11-27）

- **方法。** `scripts/jfr-walk.sh`：JFR（profile 设置）记录整个游戏进程，walk 结束后导出。只取 Server 线程在 walk 开始后 8 秒内的采样（MaxY 17:28:01 起，原版 17:30:08 起）。
- **FULL 本体几乎不占时间。** `ChunkStatusTasks` 与 `LevelChunk.<init>` 在 MaxY 窗口里的采样为 0，原版只有 2 个。所以每批 12 到 30 毫秒的周转不是 FULL 本体的 CPU 时间。
- **MaxY 的主要开销是列元数据任务。** MaxY 窗口的 Server 线程采样约 382 个，其中约 190 个在 `SectionRuntime.mayHaveStructureStarts` 里。这是可运行采样的 50%，按采样间隔约 11 毫秒换算，约占墙钟时间的四分之一（8 秒窗口内 Server 线程约 52% 的时间处于可运行状态）。栈为：`SectionRuntime.lambda$prepareColumnMetadataForGeneration` → `pumpColumnRequests` → `startMetadataGeneration` → `mayHaveStructureStarts` → 原版 `StructurePlacement.isStructureChunk` → `RandomSpreadType.evaluate` → `BitRandomSource.nextInt`。也就是逐个结构集做随机放置检查，在主线程上做。
- **这些任务在 FULL 的同一个执行器里。** 上面的栈显示，这个任务是通过 `ServerChunkCache$MainThreadExecutor.doRunTask` 执行的，调用方是 `ServerChunkCache.getChunk` 的 `managedBlock`，也就是主线程在等待区块时排空执行器。FULL 批次也在这个执行器里排队，所以每个元数据任务都会让后面的 FULL 批次等待几毫秒。
- **原版对照。** 原版早期窗口的 Server 线程主要是 MaxY 的段距离传播（`SectionLevelPropagator`，两边都有），没有结构起始点检查。
- **修正之前的说法。** 之前把排队的主要来源归为光照通知。执行器的待执行任务里光照通知数量大，但它们每个都很便宜；真正昂贵的是少量 `SectionRuntime` 元数据任务（快照中 `SectionRuntime` 只有 2 到 10 个待执行，却各自耗时数毫秒）。
- **需要注意的混杂因素。** `MaxYViewTest.walkStep` 调用 `Entity.setPos`，会同步 `getChunk` 阻塞主线程，并在阻塞期间排空执行器。这是 walker 的行为，原版和 MaxY 两边都有，但它会放大"执行器排空"的效果，结论需要在真实玩家移动下复核。
- **未闭合。** 每个元数据任务的耗时和数量还没有直接测量。结构检查的开销是否与世界里结构集的数量成正比，没有验证。

### 12.15 元数据前置检查的线程（2026-11-27）

- **设计。** `ColumnMetadata.generate` 已经在 worker 上执行（`Util.backgroundExecutor`），采样中分布在多个 Worker-Main 线程。但 `mayHaveStructureStarts`（每列 17×17 乘结构集的随机放置检查，纯计算）仍在主线程：`prepareColumnMetadataForGeneration` 的主线程 hop → `pumpColumnRequests` → `startMetadataGeneration`。
- **改动（实验，保留在工作区）。** 前置检查挪到调用方的 worldgen 线程，结果按列缓存（`structureStartPrecheck`），主线程只接收结果。
- **结果。** Server 线程上的前置检查采样从 190 降到 4。早期 FULL 等待没有变化：窗口 2 到 4 为 4.3、4.0、4.6 秒（之前 4.0、3.5、4.1 秒），周转也没有变化。所以前置检查的 CPU 不是 FULL 等待的主因。
- **移动后的主线程。** 8 秒窗口里 Server 线程有 259 个运行采样（约 32%），主要是 `SectionLevelPropagator.getComputedLevel`（84）和区块卸载保存（50）。主线程在这个窗口没有饱和。
- **推论。** FULL 等待不是主线程 CPU 造成的。候选有两个：批次从交给执行器到开始执行的排队延迟；walker 的 `Entity.setPos` 同步 `getChunk` 阻塞主线程、等待前方区块（只有 walker 有这个阻塞，原版和 MaxY 两边都有）。
- **未闭合。** 两个候选哪个成立还没有测。需要测"交给执行器到开始执行"的延迟，并去掉 walker 的同步阻塞后再测。

### 12.16 真实计时：代码边界注入（2026-11-27，推翻 12.12 到 12.15 中基于采样与包装器的推断）

- **方法。** 不用采样或外部推断，在代码边界直接用 `System.nanoTime()` 计时：FULL 本体（`LevelChunk` 构造到 `registerTickContainerInLevel` 返回）；前置检查（`computeMayHaveStructureStarts` 前后，按主线程与 worker 分开）；主线程执行器的最外层任务（`ServerChunkCache$MainThreadExecutor.doRunTask`，按任务类分组）。
- **FULL 本体。** 2381 次，累计 78 毫秒，平均 0.033 毫秒。
- **前置检查。** 主线程 5060 次共 137 毫秒；worker 1988 次共 44 毫秒。
- **主线程任务（整个 walk 累计）。** `CompletableFuture$UniApply` 4981 毫秒（原版 `ChunkMap.prepareEntityTickingChunk` 的 `thenApplyAsync(..., mainThreadExecutor)` 续体，计时包含其内联的后续处理）；`SectionRuntime` 541 毫秒；排序器 427 毫秒；`UniWhenComplete` 207 毫秒；`ServerChunkCache` 111 毫秒。
- **FULL 等待期间（窗口 2 到 5，等待 3.7 到 4.9 秒）。** 每个窗口里执行器任务实际占用 1 到 10 毫秒（`UniApply` 约 1，`SectionRuntime` 约 0，排序器 5 到 10）。执行器在 FULL 等待期间基本空闲。
- **结论。** FULL 等待不是执行器的 CPU 排队，也不是 FULL 本体或前置检查的 CPU。12.12 到 12.15 中"排在执行器后面""前置检查占主线程"的说法，都不能作为 FULL 等待的原因。
- **下一步。** 在排序器路径上注入时间戳（消息到达排序器、pop、交给执行器、开始执行、MAIN_START），直接分解 FULL 等待的真实落点。

### 12.17 排序器路径的真实时间（2026-11-27）

- **FULL 等待的分解**（同一条 walk，每个 FULL 的真实时间戳）。起点到到达排序器约 0 毫秒；到达排序器到被 pop 平均 593 毫秒（累计；窗口 2 到 5 约 4.5 到 6.6 秒）；pop 到主线程开始执行平均 6 毫秒。FULL 等待的约 99% 在排序器里，等待被 pop。
- **主线程链的批间空闲。** 批完成到链的下一步为 0 毫秒；链的下一步到 pop 平均 3.9 毫秒（累计）。
- **每批周期**（批的执行 + 批间空闲）：早期窗口 12 到 60 毫秒，稳态 3 到 6 毫秒。
- **其他处理器。** 光照批约 1.2 毫秒，worldgen 批约 1.0 毫秒，玩家票据批约 17.5 毫秒（每批，累计）。
- **未解决的矛盾。** 早期每批 12 到 50 毫秒，但 `doRunTask` 实测的主线程任务时间每窗口只有 1 到 10 毫秒。也就是说，批的时间大部分不在可测的任务执行里。需要在批的执行函数和 ask 的 future 完成处注入计时，找到这段时间。
- **未闭合。** 通知中有多少来自 MaxY 操作、多少来自原版生成的光照，没有分开统计。`checkBlock` 每次调用对应的通知数只是窗口级估计。

### 12.18 执行器 poll 的真实时间（2026-11-27）

- **方法。** 在 `ServerChunkCache.MainThreadExecutor.pollTask` 的 HEAD 与 RETURN 计时，并包住其中的 `runDistanceManagerUpdates()`；另记录主线程上相邻两次 poll 之间的间隔。
- **poll 的构成（整段 walk 累计）。** 共 364 万次 poll：空转 264 万次（0.5 秒），跑了任务 94 万次（6.3 秒）。`runDistanceManagerUpdates` 每次约 0.6 微秒，只有 7461 次返回 true，不构成主要阻塞。
- **poll 之间的间隔。** 累计 61.5 秒，远大于 poll 本身的 6.1 秒。间隔分布：不足 1 毫秒 175 万次；1 到 5 毫秒 1.27 万次；5 到 20 毫秒 528 次；20 到 50 毫秒 341 次；50 毫秒以上 121 次；最长 2.3 秒。
- **主线程时间构成（分阶段计时，换算为整段 walk 总量）。** `wait`（tick 之间阻塞等待）约 31 秒，`tickServer` 约 25 秒（其中 MaxY 的 `maxyTick` 约 10.7 秒），`tickChunks` 约 7 秒，`processUnloads` 约 5 秒，`save` 约 3.6 秒。
- **结论（待逐 tick 对齐验证）。** 主线程绝大部分时间不在 poll 里，执行器只在 poll 点被排空。排序器的串行链每步都要等到下一个 poll 点，所以批的周期与 tick 结构有关。原版的批周期（2 到 3 毫秒）是否也受同样的 tick 结构影响，还没有对照测量。

### 12.19 重新判断：延迟落在哪里（2026-11-27，复核 12.8 到 12.18）

**已由真实计时证实**
- FULL 等待约 99% 在排序器 main 队列里等 pop（12.17）。FULL 本体（平均 0.033 毫秒）、前置检查、`checkBlock`、27 邻居标记都不是原因（12.9、12.16）。
- 排序器 main 链是串行的。`ChunkTaskPriorityQueue.pop` 一次只取一个区块位置在一个等级上的全部消息，所以 FULL 等待 ≈ 排在前面的区块批数 × 每批周期。
- 早期每批周期 12 到 60 毫秒（原版 2 到 3），队列 40 到 110（原版 0 到 17）。按 100 批 × 50 毫秒估算约 5 秒，与早期 4.5 到 6.6 秒同量级。
- 每批周期里实际执行的时间很少（FULL 等待期间执行器任务每窗口 1 到 10 毫秒）。周期的大部分是线程之间的调度等待，不是执行。

**每批周期由两跳组成（代码）**
- 主线程跳：ask 把消息放进 `MainThreadExecutor.pendingRunnables`，主线程下一次 poll 才执行。延迟等于主线程不 poll 的时长。批周转（ask 到 allOf 完成）早期 6 到 24 毫秒，原版 2 到 3 毫秒（12.13）。
- 排序器跳：allOf 完成后 lambda16 把下一步投递到排序器自己的 mailbox，lambda17 才 pop。排序器 mailbox 跑在 ChunkMap 构造时传入的 dispatcher（`Util.backgroundExecutor`）上；MaxY 的分段生成（`SectionRuntime` 的两处 `supplyAsync(..., Util.backgroundExecutor())`）也提交到这个池。池被占满时，排序器每一步都要等工作线程。早期周期减去周转，约 6 到 36 毫秒落在这一跳（推算，未逐窗口测）。

**更正**
- 12.18 的 poll 次数与间隔没有在 walk 开始时清零（`MaxYMeasure.reset` 不含 `POLL_*`），61.5 秒和 364 万次包含进入世界的时间，不是 walk 的数。12.17 的批间 3.9 毫秒同样是累计口径。
- 12.18 的阶段总量按每 tick × 20 换算，TPS 低于 20 时偏大（wait 加 tickServer 得 56 秒，超过 40 秒 walk），不能当墙钟相加。
- 12.18 “批等 tick 结束”的说法需要收窄：`MinecraftServer.pollTask` 在 tick 之间的 wait 中会轮询各 level 的 `chunkSource.pollTask`，wait 本身就是 poll 时间。主线程跳只在 tick 没有 wait（滞后）时才会变长。早期窗口是否滞后，未逐窗口确认。

**与自旋的关系（部分证实）**
- 取消回调的 A/B 中，稳态 FULL 等待从 2 到 4 秒降到约 0.1 秒（12.8）。按上面的模型，自旋占满 `processUnloads` 的时间预算、压缩 wait，主线程跳变长，FULL 等待变长，生成任务钉住邻域更久，拿回与自旋更多。这是一个正反馈，机制推断与 A/B 一致，但中间环节（wait 被压缩）未单独测。
- 12.11 两边都开着取消回调，MaxY 早期仍是 4 到 5 秒，所以早期等待不是自旋造成的，而是队列长度乘以每跳等待。

**未闭合（需要逐窗口直接测）**
1. 主线程跳：每条 main 消息从 tell 到 `doRunTask` 开始的时间。
2. 排序器跳：lambda16 到 lambda17 的时间，同时记录工作线程池的活跃数与排队数。
3. 队列长度的来源：MaxY 多出的高优先级批（`prepareAccessibleChunk` L32 537 对 56，`prepareTickingChunk` L31 415 对 22，见 12.17 之前的统计）是谁触发的。
4. poll 类计数器在 walk 开始时清零后重测。

### 12.20 每批周期的逐窗口分解：等待来自服务器落后于 tick 计划（2026-11-27）

- **方法。** 对排序器 main 链的每一批分别计时：主线程跳（pop 到第一个任务在 Server 线程上开始）、执行（第一个任务开始到整批完成）、排序器跳（整批完成到下一次 pop）。同时记录排序器 mailbox 每类消息（等级变化、release、submit、poll）的条数和耗时、排序器跳期间 mailbox 跑了多少别的消息，以及 Worker 池的活跃线程数和排队数。逐窗口输出（每 20 tick 一行，附该窗口的墙钟时长）。MaxY 与原版用同一参数各跑一次，两边都保留取消回调。
- **MaxY（窗口 2 到 16，即 walk 的前 15 秒）。** 每 20 tick 的墙钟时长为 2092、878、608，随后是 310 到 466 毫秒；也就是 tick 首尾相接、几乎没有 wait（wait 1 到 3 毫秒/tick）。主线程跳平均 56、21、9 毫秒，之后 4 到 8 毫秒（最大 40 到 90 毫秒）；执行平均 0.1 到 0.5 毫秒；排序器跳平均 11、9、3 毫秒，之后 0.5 到 4 毫秒。每窗口 30 到 90 批，即每 tick 2 到 4 批。
- **MaxY（窗口 17 以后）。** 墙钟恢复为每 20 tick 约 1 秒，wait 回到 12 到 33 毫秒/tick。主线程跳降到 0.2 到 2 毫秒，每窗口 120 到 760 批。FULL 等待的累计值在窗口 21 前后停止增长：几乎所有 FULL 等待都发生在前 15 秒。
- **原版。** 窗口 2 到 4 也短暂落后（1576、170、210 毫秒），之后每 20 tick 约 1 秒，tickServer 5 到 12 毫秒/tick，wait 37 到 44 毫秒/tick。主线程跳 0.4 到 1.8 毫秒，排序器跳约 0.01 到 0.05 毫秒，Worker 池活跃 2 到 5。
- **服务器日志。** MaxY 在 walk 开始时报 `Can't keep up`，落后 5283 毫秒；第 15 秒又报一次，落后 2603 毫秒（这一次跳过了积欠，随后 wait 恢复）。原版只在进入世界时报过一次（walk 之前）。
- **机制（原版代码，与上面的测量一致）。** `MinecraftServer` 每 tick 后执行 `waitUntilNextTick`：先 `runAllTasks`，再 `managedBlock(() -> !haveTime())`。chunk 执行器只在 `haveTime()` 为真时才被轮询（`pollTaskInternal`）。`haveTime()` 在上一次 poll 跑到任务时以“现在加 50 毫秒”为限，一旦某次 poll 没取到任务（`mayHaveDelayedTasks = false`），就改用 `nextTickTimeNanos`。服务器落后时 `nextTickTimeNanos` 已经过去，所以 chunk 执行器只要空了一下，wait 就立即结束、开始下一个 tick。排序器 main 链每一批之间都要经过一次排序器 mailbox（Worker 线程），这段时间 chunk 执行器正好是空的。结果是落后期间链每 tick 只前进几批，其余时间要等 tick 内部偶尔的 poll 点。
- **结论。** FULL 等待的直接原因是：服务器落后于 tick 计划，原版 tick 循环在落后时几乎不给 chunk 执行器时间，于是串行的排序器 main 链每 tick 只能推进 2 到 4 批，排在前面的 50 到 110 批要几秒才能走完。原版没有这个等待，是因为 walk 期间它的 tick 只有 5 到 12 毫秒，每 tick 剩下约 40 毫秒的 wait，链可以在 wait 里连续推进（每秒几百批）。
- **更正 12.19。** 排序器跳与 Worker 池占满不是主因：排序器跳期间 mailbox 里别的消息合计只有 1 到 8 毫秒（每窗口），排序器跳只在前 3 个窗口达到 9 到 14 毫秒，之后 0.1 到 4 毫秒；Worker 池活跃平均 5 到 12，只在第一个窗口出现排队 1215 的突发。12.19 中“wait 本身就是 poll 时间”只在服务器不落后时成立。
- **MaxY 为什么落后（测得的现象，原因未查）。** walk 前两个窗口 tickServer 为 291 和 107 毫秒/tick。其中 save 73 和 39 毫秒/tick（每 tick 保存 122 和 78 个区块），processUnloads 78 和 41 毫秒/tick（卸载任务 124 和 78 个/tick），maxyTick 68 和 38 毫秒/tick，distanceUpdates 21 毫秒/tick（第一个窗口）。原版同一时段 tickServer 36 和 11 毫秒/tick，保存为 0。之后 MaxY 的 tick 为 15 到 20 毫秒，单看已低于 50 毫秒，但还在还前面积欠的时间，所以继续首尾相接。
- **未闭合。**
  1. walk 开始时 MaxY 为什么一次卸载并保存约 2000 个区块，而原版没有（候选：起点周围的视图环持有者被一次释放，未验证）。
  2. maxyTick 在前两个窗口 68 和 38 毫秒/tick 的构成。
  3. 第 33 秒的 3.3 秒停顿（`Can't keep up` 落后 3278 毫秒，同一时段出现每窗口 29 万次 submit，链有两个窗口 0 批），来源未查。
  4. 自旋与落后的关系：取消回调关闭时，自旋占满 `processUnloads` 的预算，会把 tick 拉长、加深落后，从而拉长 FULL 等待，这与 12.8 的 A/B 一致，但没有在关闭取消回调的情况下逐窗口重测。

### 12.21 落后的 15 秒里主线程在做什么（2026-11-27，同一次运行的逐窗口计时）

- **主线程没有空闲。** 12.16 说的“空闲”是 chunk 执行器（FULL 排队的那个执行器）的任务时间很少，不是主线程空闲。落后期间主线程一直在跑 tick，tick 之间的 wait 只有 1 到 3 毫秒。
- **积欠全部来自前两个窗口。** 第 1 个窗口 20 tick 共用约 5.8 秒（tickServer 291 毫秒/tick），第 2 个窗口约 2.1 秒（107 毫秒/tick）。2 秒的游戏时间花了约 8 秒，欠下约 6 秒。
- **第 3 到 15 个窗口只是在还债。** 每 tick 15 到 20 毫秒（maxyTick 6 到 10，ServerLevel.tick 7 到 10），本身不重，但 tick 首尾相接，比实时快约 2.5 倍。还债期间 chunk 执行器只在 tick 内部偶尔被轮询（12.20）。第 15 秒服务器跳过剩余 2.6 秒积欠后恢复正常。
- **前两个窗口每 tick 的构成**（毫秒/tick）：

| 窗口 | tickServer | maxyTick | 区块保存（次/tick） | ServerLevel.tick 其余 | 不在两者之内 |
|---|---|---|---|---|---|
| 1 | 291 | 68 | 73（122 次） | 40 | 111 |
| 2 | 107 | 38 | 39（78 次） | 21 | 9 |

- **保存的单次成本。** MaxY 每次保存约 0.6 毫秒；原版同一 walk 中每 tick 保存 5 到 300 次，只花 0 到 5.5 毫秒，单次约 0.01 到 0.6 毫秒，多数接近 0.01 毫秒（未改动的区块不写盘）。计时包住的是 `ChunkMapMixin.maxy$saveWithSectionFlush`，即原版 `ChunkMap.save` 加 `maxy$saveDirtySections`，两部分各占多少未分开。
- **其他背景。** 开发客户端登录时视距为 32（日志 `Changing view distance to 32`），walk 把视距设为 8 并传送到 760000，起点周围的区块随之卸载；`pendingUnloads=2000` 与原版 `processUnloads` 的 2000 阈值一致。walk 开始时还有一次 5.3 秒的停顿（`Can't keep up` 5283 毫秒，已被跳过，不计入积欠），来源未查。
- **未定位到方法的部分。**
  1. 第 1 个窗口每 tick 111 毫秒不在 ServerLevel.tick 和 MaxY tick 之内（共约 2.2 秒）。
  2. 保存的 0.6 毫秒里，原版 `ChunkMap.save` 与 `maxy$saveDirtySections` 各占多少，以及 MaxY 下这些区块为什么都需要写盘。
  3. maxyTick 在前 4 个窗口 68、38、28、16 毫秒/tick 落在 `SectionRuntime.tick` 的哪个阶段（`tickPhaseNanos` 已有分阶段计时，尚未逐窗口输出）。
  4. walk 开始时 5.3 秒停顿的来源。

### 12.22 原版的跳过规则与自旋的条件（2026-11-27，读原版代码，结合 12.20 与 12.21 的计时）

- **跳过只跳过 tick。** `MinecraftServer.runServer`：落后超过 `OVERLOADED_THRESHOLD_NANOS + 20 tick`（1 秒加 1 秒，共 2 秒），并且 `nextTickTimeNanos - lastOverloadWarningNanos >= OVERLOADED_WARNING_INTERVAL_NANOS + 100 tick`（10 秒加 5 秒，共 15 秒游戏时间，即 300 tick）时，打印 `Can't keep up`，把 `nextTickTimeNanos` 前移 j 个 tick。那 j 个 tick 不再补跑，世界少走这些 tick。排序器队列、chunk 执行器、卸载队列都不动。落后不到 2 秒，或距上次跳过不到 300 tick，就一直首尾相接地补跑。
- **为什么落后持续 15 秒。** 第一次跳过发生在 walk 开始（跳过 walk 之前 5.3 秒的停顿）。随后前两个窗口又欠下约 10 秒（按第 3 到 15 窗口的墙钟反推：这些窗口共追回约 7.3 秒，第 15 秒跳过时仍落后 2.6 秒）。规则要求距上次跳过满 300 tick，所以这 10 秒积欠不能跳过，只能补跑，直到第 300 tick（第 15 个窗口）才再次跳过。原版的 walk 开始只落后约 1.5 秒，不到 2 秒，两个窗口就补完了。
- **第 1 个窗口的积欠。** 20 tick 用了约 10 秒墙钟，其中 tickServer 约 5.8 秒，其余约 4 秒没有被现有计时覆盖（wait 计时在这个窗口为负值，是 walk 开始时清零造成的，不可用）。
- **原版的两道防护（`ChunkMap.processUnloads`）。**
  1. 第一段循环遇到 `getGenerationRefCount() != 0` 的持有者直接 `continue`，不会为仍被生成任务引用的持有者安排卸载。自旋要求持有者在引用为 0 时被安排卸载，之后被拿回，再被新的生成任务引用。
  2. 第二段循环 `while ((haveTime || k > 0) && poll)` 只在 `haveTime()` 为真时运行（`k` 只处理超过 2000 的部分）。服务器落后时 `haveTime()` 为假，自旋几乎不运行；不落后时，它会一直运行到下一 tick 的预定时刻，正好吃掉 tick 之间的 wait。
- **自旋与 FULL 等待的闭环（代码推断，与 12.8 的 A/B 一致）。** 自旋吃掉 tick 之间的 wait，而 chunk 执行器正是在这段 wait 里推进排序器链（12.20），于是 FULL 等待变长；FULL 等待变长使生成引用保持更久，自旋继续。所以自旋不需要服务器落后也能维持 FULL 等待，取消回调后 FULL 等待从 2 到 4 秒降到约 0.1 秒。
- **原版为什么不出现风暴。** 原版代码同样有重新排队的缺陷，但缺少触发条件：卸载中的持有者被拿回并重新被生成引用。原版的拿回只来自票据等级回升；玩家向前走时，身后正在卸载的区块不会重新获得票据。MaxY 的拿回 87% 来自结构列票据（等级 36）的 8 格传播（12.10）。原版在主线程堵塞时没有这个拿回源，所以不会进入自旋。这一点只是代码推断：没有在原版上人为制造卡顿再观察。

### 12.23 开局积欠与持续等待是两件事（2026-11-27，更正 12.22 的表述）

- **原版有没有同一步。** 两次运行的条件相同：登录时视距 32，walk 把视距改为 8 并传送到 760000。但形态不同：
  - 原版 walk 前 3 秒保存次数为 0，之后每 tick 5 到 500 次，每 tick 只花 0 到 5.5 毫秒，平均每次约 0.01 毫秒。
  - MaxY 前 2 秒每 tick 保存 122 和 78 次，每次约 0.6 毫秒，之后每 tick 2 到 70 次。
  - 原版 walk 开始时的延迟约 0.6 秒（第 2 个窗口 1576 毫秒），tickServer 只有 11 毫秒/tick，多出来的时间在 tick 之间的 wait 里（68 毫秒/tick，即 wait 内执行任务超出余量），不是 tick 本身变长。
  - 所以开局积欠不是“原版同样有、只是短一些”：同一步在原版几乎没有成本，MaxY 的成本来自每次 0.6 毫秒的保存、maxyTick（68、38 毫秒/tick）和第 1 个窗口约 4 秒未计时部分。原版前 3 秒为什么没有大批卸载，未查。
- **自旋占用计算时间。** 关闭取消回调时，自旋使 `processUnloads` 达到 17 到 21 毫秒/tick（12.8），开启后约 1 毫秒。它是纯粹的空转：同一个回调每 tick 重入 9 万到 29 万次。
- **持续的 FULL 等待来自自旋，不来自开局积欠。** 自旋的循环条件是 `haveTime()`，它一直跑到下一 tick 的预定时刻。tick 结束后的 wait 只在 chunk 执行器持续有任务时继续，一旦取空就因为预定时刻已过而结束。效果与服务器落后相同：TPS 仍可保持 20，但 tick 之间没有余量，排序器链推不动。开局积欠只覆盖本测试前 15 秒；12.20 到 12.22 的运行都开着取消回调，没有自旋，所以那些数据不反映持续等待。12.22 把两者写在一起，容易读成“持续等待由开局积欠造成”，这个读法不对。
- **证据强度。** 自旋会消耗 tick 余量：代码与 `processUnloads` 计时。去掉自旋后 FULL 等待下降：A/B。中间环节（自旋时 wait 接近 0、主线程那一跳变长）没有在关闭取消回调的运行中直接测过。

### 12.24 自旋的三个条件与 MaxY 结构票据（2026-11-27，读代码，结合 12.8 与 12.10 的测量）

- **自旋需要的条件（原版代码）。**
  1. 区块在引用为 0 时被安排卸载：`processUnloads` 第一段循环跳过 `getGenerationRefCount() != 0` 的持有者，然后把它移进 `pendingUnloads` 并调用 `scheduleUnload`。
  2. 卸载回调完成之前，区块等级回升：`updateChunkScheduling` 把它从 `pendingUnloads` 拿回 `updatingChunkMap`，旧回调仍留在 `unloadQueue`。
  3. 拿回后，区块被新的生成任务引用，且 `saveSync` 已完成：`isReadyForSaving()` 为 `getGenerationRefCount() == 0 && saveSync.isDone()`，前者为假时回调立即重新排队，`thenRunAsync` 的 future 已完成，直接回到 `unloadQueue`，同一 tick 内被再次取出。引用持续多久，自旋就持续多久，上限是 `haveTime()`。
- **MaxY 没有去掉任何防护。** MaxY 在卸载路径上的 mixin 只有 TEMP 计时和 TEMP 取消判断，没有改 `processUnloads`、`updateChunkScheduling` 的逻辑。MaxY 提供了条件 2 的触发源，并通过更长的 FULL 等待（12.11）延长了条件 3。
- **拿回的来源。** `SectionRuntime.startMetadataGeneration` 为每个需要列元数据、且可能有结构的列读取结构数据，自己的数据在 `STRUCTURE_REFERENCES` 读，邻域在 `STRUCTURE_STARTS` 读。缺数据时 `requestStructureStatus` 在该列加一张 `STRUCTURE_COLUMN_TICKET`（等级 36 或 44），数据读到后立即 `removeTicket`。列元数据由 `ChunkStatusTasksMixin.generateNoise` 在区块到达 NOISE 时请求（12 节），所以这些票据落在原版生成依赖的外缘，最远到视图中心外 27 个区块。等级 36 的票据经原版距离传播，使周围 8 格成为持有者（等级 37 到 44）。
- **为什么这会拿回，而原版不会。**
  - 传播本身是原版的。差别在票据的生命周期：MaxY 的票据随请求出现、约 250 到 330 毫秒后消失（12.7），位置分散，前后两张票据的 17×17 范围大量重叠。票据 A 移除时，它外圈（距离 6 到 8，等级 42 到 44）没有其他来源的区块掉到 45，被安排卸载；紧接着相邻列的票据 B 又把它们抬回 44 以内，从 `pendingUnloads` 拿回。12.10 测到的拿回绑定距离正是 6 到 8 格。
  - 原版的生成依赖不用票据表达：生成任务对邻域只加生成引用（`ChunkGenerationTask` 持有其邻域），邻域的等级由请求方的等级金字塔保证。原版中等级金字塔只随玩家票据移动，向前走时身后的区块单调掉级，不会被重新抬回。
  - 原版需要临时持有区块的票据带有超时：`TicketType.UNKNOWN` 1 tick（`getChunk` 用），`POST_TELEPORT` 5 tick，`PORTAL` 300 tick。`DistanceManager.addTicket` 对已存在的同一张票据只刷新 `createdTick`，`purgeStaleTickets` 在超时后移除。`STRUCTURE_COLUMN_TICKET` 用的是无超时的 `TicketType.create(name, comparator)`，并且在读到数据时立即移除，没有宽限（视图环已有宽限与滞回，见提交 9ed55be，结构票据没有）。
  - 服务器落后或自旋时，`processUnloads` 第二段循环只处理超过 2000 的部分，卸载回调在队列里停留更久，拿回的时间窗随之变大。
- **证据强度。** 条件 1 到 3 来自原版代码。拿回 87% 由结构票据解释、绑定距离 6 到 8 来自 12.10 的测量。“票据 A 移除后、票据 B 拿回”的先后顺序没有逐条记录；这些票据位于原版视图金字塔之外，是由 12 节的元数据外推距离推断的，没有直接测票据到玩家的距离。
- **修复方向（未实施）。** 让结构票据使用原版的超时票据：`TicketType.create("maxy_structure_column", comparator, N)`，读到数据后不立即移除，由 `purgeStaleTickets` 在 N tick 后移除，期间再次请求只刷新时间。这样相邻请求之间区块不会掉级，也就不会被拿回。代价是这些区块多保留 N tick。取消判断（12.8）保留为对照，验证时关闭。

### 12.25 原版 NOISE 如何取得邻域，MaxY 的请求从哪来（2026-11-27，读代码，更正 12.24 的一处推断）

- **原版的 NOISE 依赖。** `ChunkPyramid.GENERATION_PYRAMID` 中 NOISE 要求 `STRUCTURE_STARTS` 半径 8 与 `BIOMES` 半径 1（STRUCTURE_REFERENCES、BIOMES、SURFACE、CARVERS、FEATURES 都要求 STARTS 半径 8）。
- **原版如何拿到邻域。** `ChunkGenerationTask.create` 按目标状态的累计半径，对整个方形范围调用 `ChunkMap.acquireGeneration`（`updatingChunkMap.get(pos)` 后 `increaseGenerationRefCount()`，持有者不存在会直接空指针），再用 `applyStep` 逐层把邻域推进到所需状态，最后把这个 `StaticCache2D` 传给 `generateNoise`。原版不为依赖加票据。
- **为什么邻域一定已经存在。** `ChunkLevel.byStatus(s)` 由 FULL 金字塔的累计半径得出，所以只要一个区块的等级允许 NOISE（等级不高于 `byStatus(NOISE)`，低于 36），它半径 8 内的邻域等级就不高于 44，允许 STARTS。原版也会“唤醒一片区域”，但这片区域就是请求方自己的等级金字塔（玩家票据的金字塔），早已存在，并随玩家平滑移动；生成任务只对它加生成引用。
- **MaxY 在 NOISE 做了什么。** `ChunkStatusTasksMixin.maxy$deferNoise` 取消原版 NOISE，改为 `prepareColumnMetadataForGeneration`：投递到 chunk 主线程执行 `requestColumnMetadata`，再由 `startMetadataGeneration` 读取结构数据。它不使用原版传进来的 `chunk`（此时已有自己的 references）和 `cache`（半径 8 的邻域已在 STARTS，且被这个任务引用），而是查 MaxY 自己的缓存（已加载的 `ColumnStore`、`structureColumns`、`neighbourStarts`），缺了就用 `requestStructureStatus` 加票据，再经持有者请求一次。
- **更正 12.24。** 对 NOISE 路径上的列，这些票据不会抬高任何等级：该列本身已低于 36，邻域已不高于 44，原版的金字塔已经覆盖。所以 12.24 中“票据落在原版生成依赖的外缘”这一推断，对 NOISE 路径不成立。会抬高等级、造成拿回的票据，只能来自请求时还不在原版金字塔内的列。`requestColumnMetadata` 的其他来源有：区段生成请求（视图区段，`SectionRuntime` 2373 行附近）、`onChunkLoad` 的元数据补生成、`ensureFreshColumnMetadata`。视图区段请求可能先于原版玩家票据到达（原版玩家票据经节流器逐步添加），这是候选，没有验证。
- **未验证。** 每张结构票据添加时：来源是哪条路径，该列原有的票据等级，到玩家的距离；每次拿回对应的是哪一类票据。这些都没有记录。下一步要先测这三项，再决定修复点。
- **修复候选（未实施）。**
  1. NOISE 路径直接使用原版传入的 `chunk` 与 `cache` 读取结构数据，不加票据，也不经过主线程。
  2. 对还不在原版金字塔内的列，改用原版超时票据（12.24），或等待原版金字塔到达后再请求。

### 12.26 结构票据的来源分类：拿回来自远圈的列元数据（2026-11-27，游戏内计数）

- **方法。** 每张新加的结构票据（`requestStructureStatus` 的 `newTicket` 分支）记录三项：触发它的列元数据请求来自哪条路径（NOISE 钩子、区段生成请求、`onChunkLoad` 补生成、远圈 `farSurfaceRange`、区段邻列 `ensureFreshColumnMetadata`），加票据前该列在 `updatingChunkMap` 中的票据等级（不高于票据等级为空操作，高于则票据抬高了等级），以及到玩家的切比雪夫距离。计数从进入世界起累计，第 1 个窗口含 walk 之前（登录时视距 32）的票据。
- **原版移除票据的语义（代码）。** `DistanceManager.removeTicket` 只移除类型、等级、键都相等的那一张（`Ticket.equals`），再按该位置剩余的票据重算等级。MaxY 的票据类型独立，移除它不会碰原版票据；对已被原版金字塔覆盖的列，加和移除都不改变任何等级。
- **结果（walk 结束时累计）。**

| 来源 | REFERENCES 空操作 | REFERENCES 抬高 | STARTS 空操作 | STARTS 抬高 |
|---|---|---|---|---|
| NOISE 钩子 | 2002 | 0 | 15 | 0 |
| 区段生成请求 | 0 | 0 | 0 | 0 |
| onChunkLoad 补生成 | 48 | 48 | 2 | 0 |
| 远圈 farSurfaceRange | 120 | 4811 | 35 | 0 |
| 区段邻列 | 0 | 0 | 0 | 0 |

- **walk 期间（窗口 1 到 20）。** 远圈抬高等级的票据从 4526 增到 4811（+285），新增的全部在距玩家 9 到 11 格；同一时段拿回从 6 增到 1082（+1076）。第 20 个窗口后两者同时停止增长。拿回区块的新等级为 42 到 44，绑定在距 REFERENCES 票据 6 到 8 格处（与 12.10 一致）。抬高前的等级：34 到 44 的 372 张（原版边缘），45 以上或无持有者的 4489 张（多为 walk 之前）。
- **结论。**
  1. NOISE 路径加的票据全部是空操作，它们的添加与移除不会让任何区块掉级，所以不会造成卸载，也不会造成拿回。12.24 中把拿回归因于 NOISE 路径票据的推断，以及“NOISE 结束后的移除导致不该卸载的区块被卸载”这一假设，都不成立。
  2. 抬高等级的票据几乎全部来自远圈：`farSurfaceRange` 为远圈的每一列读取列元数据，没有元数据时经 `ensureFreshColumnMetadata` 发起请求，元数据需要该列的结构数据，于是在原版金字塔之外（或其边缘）加 REFERENCES 票据，形成新的 17×17 金字塔；数据读到后票据移除，只由它撑着的外圈区块掉级、进入卸载，相邻远圈列的下一张票据再把它们拿回。
  3. 移除本身符合原版语义（这些区块确实没有别的票据需要它们）；问题在于远圈用原版的 REFERENCES 生成作为取数据的手段，票据短命、成片出现又消失。
- **证据强度。** 来源分类、等级与距离是逐张记录的；拿回与远圈票据在时间上同步增长、同步停止，绑定距离与票据等级吻合。每一次拿回对应哪一张票据没有逐条配对。
- **修复方向（未实施，需要决定）。**
  1. 远圈的结构票据改用原版超时票据（12.24），相邻请求之间不掉级。
  2. 远圈的地表范围不经过结构数据：远圈只用于远处显示，是否需要结构修正后的精确地表，需要设计决定。
  3. 远圈只对原版金字塔已覆盖的列取元数据，其余列等原版或区段生成先提供。

### 12.27 远圈元数据交给原版生成到 NOISE：可行性与改法（2026-11-27，方案，未实施）

- **原版没有“元数据范围”。** 原版只在 FULL 提升时（`ChunkHolder` → `ChunkMap.prepareAccessibleChunk` → `getChunkRangeFuture`）和显式 `getChunk` 时调用 `scheduleChunkGenerationTask`。等级高于 33 的持有者不会自己生成：只加一张 NOISE 等级的票据，持有者会存在，但停在空状态。MaxY 的元数据在原版 NOISE 步骤里由 `maxy$deferNoise` 准备，所以“把原版的元数据范围扩大到远圈”需要两件事：让远圈的列成为允许 NOISE 的持有者，并请求原版把它们生成到 NOISE。
- **改法。**
  1. 新票据类型（如 `maxy_far_metadata`，键为 `ChunkPos`），等级取 `ChunkLevel.byStatus(ChunkStatus.NOISE)`（按 FULL 金字塔推算为 35，代码里直接调用，不写死）。每个玩家在远圈半径（`ViewRings.far`，切比雪夫）内的每一列持有一张；玩家换区块时只增删边缘一条。挂在每玩家环持有者更新处（`SectionRuntime` 中 `ringHoldings.put`）。原版金字塔会自动把 STARTS 需要的半径 8 邻域抬到 43 以内，与原版视图票据同样随玩家单调移动。
  2. 对新进入远圈、还没有元数据的列，在持有者出现后调用 `holder.scheduleChunkGenerationTask(NOISE, chunkMap)`。原版的生成任务负责邻域依赖（生成引用、优先级排序器按等级排序，远圈的 35 排在视图区块的 33 之后），NOISE 步骤里 `maxy$deferNoise` 生成元数据；这条路径上的结构票据是空操作（12.26 实测 NOISE 来源 0 张抬高）。
  3. `farSurfaceRange` 只读已有元数据（`peekColumnMetadata`、`loadColumnMetadata`），没有就返回 null，不再调用 `ensureFreshColumnMetadata`。`ensureFreshColumnMetadata` 中声明而未使用的 `FRESH_METADATA_PER_TICK` 一并处理。
- **代价与风险（需要测）。**
  - 持有者数量：远圈 15 时，持有者范围约为半径 15 加 9，约 49×49 = 2401 个，视距 8 的原版约 39×39 = 1521 个。远圈越大，按平方增长。
  - 远圈的区块会以 ProtoChunk 形式进入原版存档（卸载时保存部分生成的区块），每次保存的成本与磁盘占用需要测（12.21 中 MaxY 的保存约 0.6 毫秒一次）。
  - 每个远圈列的元数据 CPU 约 17 到 20 毫秒（worker），与现在远圈自己请求时相同。
  - 远圈列现在由原版持有，原版卸载它们时元数据已在 `ColumnMetadataStore` 中持久化；重新加载时原版走 `LOADING_PYRAMID`，NOISE 是空步骤，元数据从存储读取。
- **验证。** 关闭取消判断，用 12.26 的票据分类与拿回计数复测：远圈来源抬高等级的票据应为 0，拿回与自旋应消失；同时看 FULL 等待、保存次数与成本、持有者数量。GameTest 需要一条：远圈的列在没有元数据时不加结构票据。

### 12.28 远圈“只读元数据”的前提：只对已生成的列成立（2026-11-27，读代码）

- **已有元数据时本来就不进入区块生命周期。** `ensureFreshColumnMetadata` 先查内存（`peekColumnMetadata`），再读存储（`loadColumnMetadata`），有且带噪声剖面就直接返回，不加票据、不碰持有者。只有元数据不存在（从未生成）或格式过旧（缺噪声剖面）时才发起请求。
- **walk 测试中全部是未生成的列。** 760000 一带是全新地形，远圈的每一列都没有元数据，所以每一列都走请求路径。回到已探索过的区域时不会出现这些票据。拿回与自旋因此只在探索新地形时出现，正是“移动时生成锐减”的场景。
- **未生成的列，元数据不是只读的。** 元数据要现算，输入包括该列自己的 `STRUCTURE_REFERENCES` 与半径 8 内邻域的 `STRUCTURE_STARTS`（结构会改变地形高度，`VanillaSectionStructureIndex.ColumnStructureData.from` 读的是区块里的 `getAllStarts` 与 `getAllReferences`）。MaxY 现在取这些输入的办法，是把原版区块推进到 STARTS 或 REFERENCES，这就是进入生命周期的那一步，也是票据的来源。
- **不进入生命周期的做法（未验证）。** 结构起点在原版里由种子、结构放置与生物群系源决定。可以在 worker 上对候选区块（`StructurePlacement.isStructureChunk` 为真的少数区块，MaxY 已有 `mayHaveStructureStarts` 前置检查）单独计算结构起点并缓存，不创建持有者、不加票据。风险：算出的起点必须与原版之后写入真实区块的完全一致，这依赖结构生成的确定性，模组添加的结构未必满足；需要逐一核对原版 `ChunkGenerator.createStructures` 的输入。

### 12.29 原版在视距外持有什么（2026-11-27，按 `ChunkStep` 累计依赖计算，与实测 REFERENCES=36、STARTS=44 一致）

- 以 FULL 区块为中心，原版按距离要求的最低状态：距离 0 为 SPAWN（等级 33），1 为 INITIALIZE_LIGHT（34），2 为 CARVERS（35，已过 NOISE），3 为 BIOMES（36，已过 STRUCTURE_REFERENCES），4 到 11 为 STRUCTURE_STARTS（37 到 44）。
- 所以视距为 V 时，原版持有到 V+11 的持有者：V+3 以内的区块带有结构引用，V+11 以内带有结构起点。这些数据存在 ProtoChunk 里，不是单独的元数据缓存；只要玩家票据的金字塔覆盖它们就留在内存里，缺的部分在 FULL 提升时作为依赖按正常生成顺序补上。玩家移动时整个外壳随之平移，掉出的区块以部分生成的状态存盘，再进入时从存档读回（`LOADING_PYRAMID` 的 STRUCTURE_STARTS 步骤读取起点，其余步骤为空）。
- 对照 MaxY 远圈：远圈半径 F 的元数据需要每列的结构引用与 8 格内的结构起点，相当于要一个持有到 F+8 的外壳。现在这个外壳由一列一张、读到数据就撤掉的票据临时拼出来，这是拿回的来源（12.26）。

### 12.30 远圈外壳的代价与风险（2026-11-27，评估，未实施）

- **规模有上界。** 远圈半径 F 不超过玩家的视距半径（`ViewRings.of` 截断，滑块上限 32）。外壳半径为 max(V+11, F+8)，而原版在同一视距下本来就持有到 V+11，所以外壳不会超过原版在该视距下的持有范围。默认（V=8，F=15）：47×47 = 2209 个持有者，现在约 1521 个，增加约 45%。F=32 时 81×81 = 6561 个，低于原版视距 32 的 87×87 = 7569 个。
- **内存（需要测）。** 外壳里是 ProtoChunk。MaxY 的惰性区段（`ColumnWindow.enable`，提交 c68f18e）只对 `LevelChunk` 生效，ProtoChunk 仍为每个区段分配对象；maxy_tall 有 64 个区段，占用要实测（`/maxy slots` 可数已分配的槽）。如果偏大，可以把惰性区段扩展到 ProtoChunk。现状下拿回循环也在临时创建这些持有者，净增量需要对比测量。
- **存盘与主线程（需要测）。** 每跨过一个区块，外壳边缘约 2(F+8)+1 列进出，离开的以部分生成状态存盘；默认 47 列，16 格/秒约每秒 47 次保存。MaxY 每次保存平均约 0.6 毫秒（12.21，原版保存与 MaxY 分段写盘未拆分）。传送时整个外壳一次掉出，会出现类似 walk 开局的大批保存，外壳越大越重。
- **生成负载。** 外壳主要是 STRUCTURE_STARTS（较便宜）和远圈列自身的 REFERENCES；排序器按等级排序，外壳的 36 到 44 排在视图区块的 33 之后，不会抢视图的生成。元数据的 CPU 与现在相同。
- **需要在实现里处理的正确性问题。**
  1. 多玩家：`Ticket.equals` 比较类型、等级、键，两个玩家在同一列加的票据是同一张，一个玩家移除就会替另一个移除。需要按列计数（原版 `PlayerTicketTracker` 用 `playersPerChunk` 计数）。
  2. 传送、换维度、退出：整片外壳要一次清除。停服时原版 `removeTicketsOnClosing` 会移除除 `UNKNOWN`、`POST_TELEPORT` 以外的所有票据，外壳票据也在其内；还要确认在途的生成任务不会拖住停服循环（12.4 的停服问题）。
  3. 外壳必须和原版视图票据一样随玩家单调平移，边缘来回时的少量增删与原版相同。
- **验证项。** 关闭取消判断：远圈来源抬高等级的票据为 0，拿回与自旋消失；持有者数量、已分配区段槽、保存次数与耗时、FULL 等待、传送时的停顿；多玩家重叠时不丢票据（GameTest）。

### 12.31 远圈外壳：实施与实测（2026-11-27）

- **实施（工作区，未提交）。**
  - `FarShell`（新文件）：每个视图在远圈半径加滞回内的每一列持有一张 `maxy_far_shell` 票据，等级 `ChunkLevel.byStatus(STRUCTURE_REFERENCES)`（36）。按列计数，多个视图重叠的列只有最后一个视图离开时才移除。持有的方形比需要的宽 1 格，视图离开方形中心超过 1 格才移动，在区块边界来回走时不增删票据（与 `FarRingSections.HYSTERESIS` 一致）。纯簿记，单元测试 `FarShellTest` 3 个。
  - `SectionRuntime`：`refreshVisibility` 在读远圈地表前更新该视图的外壳（只在托管层级、非 GameTest 夹具）；`removeView` 释放；`abandonColumnRequests` 清空。`ensureFreshColumnMetadata` 中未使用的每 tick 上限字段删除。
  - 撤回 12.15 的实验（结构前置检查挪到 worker 并按列缓存）：它使 `viewStepsAcrossBoundaryWithoutReloadingSections` 失败。二分结果：开外壳关取消判断、去掉 TEMP 计时 mixin 时失败；不开外壳时同样失败；把前置检查恢复为原来的直接计算后 171/171 通过。缓存为何导致失败没有查（候选：早期调用时结构状态未就绪，假值被永久缓存），撤回后不再存在。
  - 取消判断（12.8）改为默认关闭（TEMP 环境变量 `MAXY_UNLOAD_GUARD=1` 才开）。TEMP 计时 mixin 已从 `maxy.mixins.json` 移除。
- **GameTest。** 开外壳、关取消判断：171/171 通过。
- **walk 对照（同参数，两边都关取消判断；场景中有两个视图：停在出生点的开发玩家与 walker）。**

| 指标 | 不开外壳 | 开外壳 |
|---|---|---|
| 拿回（累计） | 1102 | 0 |
| 远圈来源“抬高等级”的票据（walk 期间新增） | 429 | 133（第 16 秒前，见下） |
| scheduleUnload 重入/tick（第 16 秒后） | 9.8 万到 21.5 万 | 0 到 1.7 |
| processUnloads（第 16 秒后） | 33 到 39 毫秒/tick | 1.6 到 3.7 毫秒/tick |
| tickServer（第 16 秒后） | 约 49 毫秒/tick（占满） | 15 到 42 毫秒/tick |
| 第 20 秒后每次 FULL 的平均等待 | 约 1.9 秒 | 约 52 毫秒 |
| 内框装满（289/289） | 40 秒内未装满（最高 218） | 第 25 秒装满并保持 |
| 持有者数量 | 2197 → 3936 | 8594 → 11102 |

- **关于开外壳时的 133 张。** 分类读的是持有者已传播的等级（`getTicketLevel`）。外壳票据与远圈的元数据请求在同一次 `refreshVisibility` 里先后加入，外壳票据的等级要到下一次距离更新才传播，所以这些请求在分类时仍显示为“抬高”。外壳票据已在票据集合里，结构票据的增删不改变结果等级；拿回为 0 与此一致。
- **代价。** 持有者约为不开外壳时的 3 到 4 倍：外壳为 5202 列，即两个视图各 51×51（远圈半径 24 加滞回），各自再外扩 8 格的 STARTS 范围。实际玩家只有一个视图时约为一半。两边在 walk 中都增长约 1700 到 2500 个，增长与外壳无关，原因未查。内存占用没有测（ProtoChunk 不走惰性区段）。
- **仍未解决。** 开局积欠仍在（开外壳时第 1 个窗口 tickServer 394 毫秒/tick，两次 `Can't keep up`），前 15 秒 FULL 等待仍为秒级（12.20 到 12.22）。

### 12.32 远圈外壳的内存（2026-11-27，堆快照）

- **方法。** `scripts/heap-walk.sh`（新）：同参数 walk，在 walk 开始、第 30 秒、结束时对游戏 JVM 执行 `jcmd GC.class_histogram`（先做 full GC，只计存活对象）。开外壳与不开外壳各一次，都关取消判断。场景同 12.31：两个视图（出生点的开发玩家与 walker），远圈半径 24。
- **存活堆（类直方图合计）。**

| 时刻 | 不开外壳 | 开外壳 | 差 |
|---|---|---|---|
| walk 开始 | 672 MB | 657 MB | −15 MB |
| 第 30 秒 | 1016 MB | 1528 MB | +512 MB |
| 结束 | 950 MB | 1788 MB | +838 MB |

- **构成（结束时，开外壳减不开外壳）。** ProtoChunk 1001 → 7398（+6397），ChunkHolder 3492 → 11309，LevelChunk 1570 → 4041（+2471）。`LevelChunkSection` +58 万个，`PalettedContainer` +116 万个（每个区段两个：方块与生物群系），与之一一对应的 `ThreadingDetector`、`Semaphore`、`ReentrantLock`、`PalettedContainer$Data`、`$Configuration`、`SingleValuePalette`、`ZeroBitStorage` 合计约 305 MB。按类大小计算，一个全空气区段约 528 字节，maxy_tall 的一个 ProtoChunk 有 64 个区段，约 34 KB。外壳里的 ProtoChunk 只到 STRUCTURE_STARTS 或 REFERENCES，这些区段从不被写入。
- **不全是外壳的固有开销。** 开外壳时前线前进更多（第 20 秒 272/289 对 156/289，结束时 289 对 188），LevelChunk 多 2471 个，MaxY 的列元数据也更多（`CarverReplay$Ellipsoid` +30 MB、`ColumnFeaturePlan$Candidate` +25 MB），基本数组（`[J`、`[B`、`[I`、`[D`）合计约 +200 MB，来源未细分。两次运行的进度不同，这部分无法与外壳分开。
- **换算到单个玩家。** 外壳的额外 ProtoChunk 数约为 (2(F+2+8)+1)² − (2(V+11)+1)²：远圈 24、视距 8 时约 3240 个，约 110 MB 空区段；默认远圈 15 时约 1080 个，约 37 MB。这是按实测的单个 ProtoChunk 成本推算的，没有单视图实测。
- **可以去掉的部分。** 空区段占大头。MaxY 的惰性区段（`ColumnWindow`，提交 c68f18e）目前只对 `LevelChunk` 生效；对托管层级的 ProtoChunk 也启用，可以去掉这部分（每个约 34 KB）。需要确认原版与 MaxY 中直接读 ProtoChunk 区段数组的地方（如 `ChunkSerializer.write`、由 ProtoChunk 构造 LevelChunk 时 `replaceMissingSections` 会补回空区段）都能处理空槽。
- **另：** 不开外壳那次在结果后 150 秒内没有退出（`EXIT_TIMEOUT`，已知的停服问题，见 12.4、12.5），线程转储在 `run/heap/noshell-summary.txt.jstack-*.txt`。

### 12.33 walk 中内存持续增长的来源：原版按服务端视距 32 加载（2026-11-27）

- **现象。** 120 秒 walk、每 20 秒一次 full GC 后的类直方图：开外壳 665 → 1263 → 1873 → 2364 → 2855 → 3241 MB（结束 3061），不开外壳 726 → 937 → 1217 → 1841 → 2408 → 2944 MB（结束 2945）。两边都没有稳定，增长速度相近（约 25 到 30 MB/秒），差值大致恒定（约 300 MB）。增长的主体是 LevelChunk（不开外壳第 40 到 100 秒 2292 → 11589）及其区段，以及随列一起加载的 MaxY 列元数据（`CarverReplay$Ellipsoid`、`ColumnFeaturePlan$Candidate`）。外壳的 ProtoChunk 数在 6400 到 7800 之间不增长，外壳列数恒为 5202。
- **票据普查（每窗口，80 秒 walk）。** 完整区块按位置分：walker 10 格内稳定在 441；出生点开发玩家（区块 [2, 4]）34 格内 121 → 3481；两者之外 0 → 3212。原版 `player@31` 票据 82 → 6206。原版模式（`-PmaxyForceVanilla`）同样增长：两者之外 0 → 1939，`player@31` 106 → 3501。
- **原因（原版代码）。** 原版的玩家票据（`DistanceManager.PlayerTicketTracker`）对所有玩家使用同一个服务端视距（`ChunkMap.setServerViewDistance` → `updatePlayerTickets`），玩家自己请求的视距只影响区块发送。开发客户端视距为 32，集成服务端每 tick 跟随客户端设置（日志 `Changing view distance to 32`），所以 walker 和出生点的开发玩家各有一个 65×65 的原版 FULL 区域，由票据节流器逐步加载。walk 参数里的视距 8 只是 MaxY 的内圈。“两者之外”的完整区块是 walker 周围 11 到 32 格内逐步装满的部分，不是轨迹泄漏（walker 经 `addNewPlayer` 注册，`ChunkMap.move` 会移除旧位置）。
- **结论。** 120 秒内的增长是原版在两个 65×65 区域里持续加载 FULL 区块（上限约 2 × 4225 个，加边缘），还没到上限，所以没有稳定；外壳自身的部分是稳定的。外壳的额外内存约 300 MB（两个视图、远圈 24），与 12.32 的估算一致。
- **对此前所有 walk 测量的影响。** 所有 walk（包括原版对照）都在服务端视距 32 下进行：除了 walker 的视距 8，原版还在为 walker 和开发玩家加载两个 65×65 的区域。这会增加排序器队列、存盘和主线程负载，MaxY 与原版两边条件相同，但绝对数值（FULL 等待、开局积欠、持有者数）都受它影响。远圈 24 也落在原版视距 32 之内。

### 12.34 结论（2026-11-27）

- 用户确认：walk 中的内存增长在加外壳之前的压力测试里就存在，属于原版加载与 GC 回收的正常节奏，不由外壳导致；内存问题到此为止。
- 外壳消除了由远圈元数据票据引起的拿回与卸载自旋，tick 恢复正常（12.31）。用户在游戏内验证：用鞘翅已无法飞出生成前线。
- 剩余工作：清理所有 TEMP 仪器（`MaxYMeasure`、各 mixin 中的 TEMP 计时与计数、`MaxYViewTest` 的 VIEWWALK 临时输出、`ChunkMapMixin` 的取消判断与环境变量开关、`SectionRuntime` 的诊断方法、已从配置移除的 TEMP mixin 类文件），保留 `FarShell`、12.15 的撤回、`LevelChunkMixin` 的 `p3Enabled` 判断与脚本改动，然后重跑单元测试与 GameTest。

### 12.35 长期内存：区段生成路线上遗留数据的候选（2026-11-27，读代码与堆快照，未改代码）

用户的观察：生成完整个深渊表面后内存迅速上涨，对应区段卸载后仍占用，GC 也降不下来。下面按代码与 walk 堆快照（`run/heap/shell120-done.txt`，完整 GC 后的存活对象）列候选，按与现象的吻合程度排序。

- **候选 1：写入总线的延迟写入不随区段卸载释放（最吻合）。**
  - `VanillaSectionDeferredWriteBus.publishInternal`（:101）：目标区段已完成 FEATURES（`completedSections`，:47）时，写入进入 `lateBySection`，否则进入 `pendingBySection`。
  - `SectionRuntime.lateWriteTarget`（:3357）在目标区段未加载时返回 null，`applyPendingLateWrites` 因此不取走它们。
  - 卸载路径（`SectionRuntime` 约 :4979–4993）不调用 `deferredWriteBus.discardColumn` / `discardSection`；生产代码中只有测试调用它们。注释写明“待定与延迟写入保留并存盘”。结果是 `completedSections`、`lateBySection`、`pendingBySection` 只随区段重新加载而清理，列卸载后不清理。
  - 堆快照：`VanillaSectionDeferredWriteBus$DeferredWrite` 为 726,338 个（约 29 MB 直接对象，加上 `SectionWrites` 与映射节点，约 80 MB 量级），随探索面积单调增长：start 37 → t20 78,508 → t40 288,191 → t60 463,090 → t80 614,375 → t100 718,503 → done 726,338（无外壳对照 725,798）。
  - 存盘侧：`saves/heap-shell120/dimensions/maxy/maxy_tall/data/maxy_deferred_writes.dat` 为 5.36 MB，每次存盘都重写整个状态（`PendingWriteData.save`）。
  - 未测：这 72 万条中有多少是 late、多少是 pending，以及它们的目标区段是否已卸载。总线已有 `latePendingWriteCount()`、`pendingWriteCount()`，可直接打进 VIEWWALK 行。

- **候选 2：`CarverReplay` 缓存按列数封顶，但不随卸载释放。**
  - `CarverReplay.CACHE`（约 :57）是每个 `RandomState` 一个的 LRU，上限 `COLUMN_CAPACITY = 8192` 列；每列保存该列所有进入水平范围的椭球记录。
  - `WorldCarverMixin.maxy$recordEllipsoid`（:68–82）只按水平范围过滤，不按高度过滤，所以一列覆盖整个高度。
  - 堆快照：`CarverReplay$Ellipsoid` 为 2,440,878 个（约 156 MB 直接对象），与 8192 × 298 ≈ 2,441,000 几乎相等，即缓存已停在上限。无外壳对照为 2,420,151，同样停在上限。
  - 它不会因区段或列卸载而减少，只有列数超过 8192 才替换，因此会形成一个高平台，正好对应“卸载后仍占用”。

- **候选 3：外壳列持有的状态，与探索面积无关，但规模不小。**
  - 堆快照中 `ColumnGenerationContext`、`ColumnFeaturePlan` 均为 5,224 个，接近 `ProtoChunk` 5,133 与远圈外壳的 `FarSurfaceRange` 7,111，即外壳的大小（约两个视角，每个视角 53×53 列（远圈 24 + 滞后 1 + 1））。
  - 每个计划的 `ColumnFeaturePlan$Candidate` 约 492 个（2,570,427 / 5,224），约 100 MB；`BlockPos` 3.65M 个（约 88 MB）中有相当部分来自这里。
  - 这些列只用于元数据，却保留了完整的特性计划。若计划只在该列有区段做 FEATURES 时需要，那么可以在列不再需要 FEATURES 时释放（候选，需核对计划的请求点，`VanillaSectionGenerationTasks.java:41`）。

- **候选 4：`ChunkStatusTimeline.STARTS`（已在 HEAD 中，未受开关控制）。**
  - `mark` 对每个原版阶段无条件调用（`ChunkStatusTasksMixin` 多处，`generateNoise` 仅管理世界）。`STARTS` 只在 `LOAD_DONE`（:109）时删除；只完成到 REFERENCES/BIOMES 等早期阶段、从未到 FULL 的列条目永远留在表里。每条约 180 字节（Long 键、节点、`long[14]`）。
  - 大小未单独测出（`long[]` 不便从直方图区分）。它是诊断代码，应当加开关，或在列卸载时删除。

- **候选 5：有界静态缓存（不是无界来源，但是卸载后也不释放）。**
  - `CarverBiomeChunk.CACHE`（每随机状态 65,536，满了整体清空；注释写“bounded LRU”，实际是清空）、`PreliminarySurfaceLevels`（65,536）、`VanillaColumnWindows`（32,768）、`SectionGenRegion.SHARED_BIOMES`（262,144，约 16–20 MB）、`VanillaSectionFeatureDecoration.CHUNK_BIOMES`（4,096 个集合）。
  - 这些上限都是数量，不是字节，且不随列卸载缩减；合计数十到一百多 MB 的平台。

**下一步（未做）。** 先给候选 1 与 2 加计数：总线的 late/pending 数量与目标是否卸载，`CarverReplay` 缓存的列数与椭球数，并在 VIEWWALK 行输出。若候选 1 是主因，修法应当是在列卸载时把其延迟写入落盘到目标区段的存档（而不是留在内存里），再清掉 `completedSections`；候选 2 则应当在列卸载时释放对应条目。两者都要先测量确认占比。

### 12.36 开局传送卡顿：主线程上的候选（2026-11-27，读代码，未测）

- **候选 A（最有可能是 walk 开局 `Can't keep up` 5.3 秒的来源）：远圈元数据读取在主线程同步访问磁盘。**
  - `refreshVisibility`（`SectionRuntime` :3928）→ `FarRingSections.compute`（:4012）逐列调用 `farSurfaceRange`（:2926）。
  - 每列：`peekColumnMetadata` 未命中 → `ensureFreshColumnMetadata`（:6417）→ `loadColumnMetadata`（:1170）→ `ColumnMetadataStore.load` → `ColumnMetadataStorage.load`（:82）→ `MaxYRegionFiles.read`（:53，`synchronized`，读区域文件并解码 NBT）。
  - 未命中（没有保存记录的列）不缓存，`ensureFreshColumnMetadata` 失败后 `requestColumnMetadata`（:1190）会再读一次同一列。
  - 传送时整个外壳的列（两视角约 5,200 列）同时进入远圈，全部在主线程上做这些读取。
  - 未测：读取的总耗时、次数，以及与 5.3 秒停顿的对应关系。
- **候选 B：传送时外壳一次性获取整个方块（`FarShell.update` → `forEach`）。** 每列一次 `addTicket`，约 2,600 次/视角；单次开销小，但会一次性触发这些列的结构请求。
- **候选 C：传送时整个外壳一次掉出，产生大批存盘（12.30 已提到）。** 列卸载时的部分生成状态按列存盘，外壳越大越重。
- **候选 D：`processUnloads` 的 2000 项积压（walk 开始时 `pendingUnloads=2000`）。** 与 12.22 的原版阈值一致，但卸载与保存同时在主线程上，未拆分计时。

**下一步（未做）。** 在 `farSurfaceRange` 的 `loadColumnMetadata` 调用处计数与计时（每 tick 的次数和纳秒），在 `FarShell.update` 与 `processUnloads` 前后计时，然后跑同一个 walk，对照开局 5.3 秒的停顿。

### 12.37 延迟写入释放与 holder 普查（2026-11-28，walk park120）

- **改动（已实施，GameTest 171/171，单元测试通过）。** 列卸载时，其晚到写入（目标区段已 FEATURES 完成）离开内存：`VanillaSectionDeferredWriteBus.parkColumn` 把它们移到 parked 缓冲，区段存储 `LateWriteStore` 每 40 tick 按列落盘（`maxy_late_writes`）；列重新加载时 `unparkColumn` 读回。存档快照包含尚未落盘的部分。
- **更正 12.35 的归因。** 12.35 把 72 万条 `DeferredWrite` 归到晚到写入。这次 walk 中 `parkedLateWrites` 在所有采样点都是 0，`maxy_late_writes` 目录从未生成：这次 walk 中没有任何晚到写入被停放。t100 时堆里仍有 63 万条 `DeferredWrite`，因此它们是待定写入（目标区段尚未完成 FEATURES），而不是晚到写入。12.35 的候选 1 对这次 walk 不成立；待定写入的保留原因未查。
- **holder 普查（新增 `VIEWWALK holders:` 行，TEMP）。** 视角之外（距任一玩家 > 34 格）的 holder 数：2464（t1）→ 2686 → 3224 → 3687 → 4502 → 4920（walk 结束）。它们的票据等级为 L37–L44，自身位置上没有任何票据（`[none]`），都是准备好存盘（`ready`），待卸载队列中也没有。`parkedLateWrites` 全程为 0。
- **未解释的点。** 这些 holder 在距离 35–60 格处，票据等级 37–44 来自邻近票据的传播：8 格内要有等级 36 或更低的票据源。外壳的半径是 26，外壳边缘外 8 格的光环会到 34，这一层已计入视角内。等级 37–44 且距离 35–60 的 holder 需要另外的票据源，还要确认是哪一种票据。下一步：对每个视角外 holder 记录 8 格内最近票据的类型、等级与距离。
- **walk 状态。** `RESULT status=TIMEOUT`（命令层面），游戏 3 秒后自行退出；`done` 快照因进程已退出而失败（`no such process`），因此终点对照只能用 t100。

### 12.38 延迟写入与 holder 的对应（2026-11-28，walk park121，带写入归属的普查）

- **写入的归属（t1 至 walk 结束，单位为待定写入条数）。** 视角内列（距玩家 ≤ 34）：24K → 660K；视角外的、有 holder 的列：0 → 2K（walk 末尾 1.8K–4.0K 之间浮动）；没有 holder 的列：0 → 17K。
- **与 2r² 的对照。** 视角外（r = 34）的 2r² ≈ 2312，与视角外有 holder 的列的写入量（约 2K）数量级一致。所以超视距区段的写入确实只有 O(r²) 量级。
- **更正（用户假设）。** 约 66 万条待定写入中，绝大部分位于视角内的列。视角外的 holder 留存只能解释其中约 2K，不能解释 630K，因此“超视距 holder 留住了写入”不是主因。视角内列的待定写入，目标区段多半尚未完成 FEATURES（可能是目标在地表之上、视角生成范围之外，永远不会生成）。这一点还要查。
- **holder 留存。** 视角外 holder 从 2464 涨到 5465。其中一半左右在 8 格内没有任何票据（`nearest=none`），等级为 L37–L44，状态 ready 或 busy；另一部分的最近票据是外壳（`maxy_far_shell@36`，正常的光环）或玩家票据（`player@31`，距离 8 格，位置在两名玩家之外）。
- **待查。** (1) 8 格内没有票据、等级仍为 37–44 的 holder 为什么没有被降级或卸载（票据已撤，等级未更新，还是有别的传播源）；(2) 视角内列的待定写入目标为什么不生成；(3) `player@31` 票据的来源（是否为已离开的玩家或伪玩家的残留）。
- **walk 运行的问题（已修）。** 上一次 walk 结束后 `heap-walk.sh` 等待 `VIEWTEST done` 直到超时（每个快照最长 10 分钟），因为 `RESULT status=TIMEOUT` 不会打印该行。`heap-walk.sh` 现在加了退出守卫：快照等待在运行结束时跳过，单个快照最长 90 秒，整体截止为 walk 长度加 720 秒。另外，之前用 `sleep N | 命令` 来保持标准输入的写法会让管道一直等待 `sleep` 结束，这是 GameTest 与 walk 包装卡住的根因，之后不再使用。

### 12.39 待写入的来源，以及视角外 holder 的票据状态（2026-11-28，walk park122）

**待写入（问题 1）。**
- 产生：`VanillaSectionFeatureRegion.publishDeferredWrites`（约 318–327 行）。某个区段完成 FEATURES 后，把本次落在其他区段内的每个方块（按方块位置）发布到目标区段。总线按目标区段分组，按方块位置去重（`publishInternal`，约 101 行）。所以条数是“目标区段中不同方块位置的数量”，既不是每区段一条，也不是每次 FEATURES 请求一条。
- walk 结束时：待定目标区段 7251 个，待定写入 723,910 条，每个区段平均 99、最多 1064。
- 目标区段的纵向位置：全部在某个玩家所在区段下方 3 个区段及以下（`writesByDy` 第一桶 723,910，其余为 0）。活动区段数为 0，即这些区段都没有加载，也没有被区段系统生成。
- 归属：这些区段都位于有 holder 的列里（视角内列 67 万级别，视角外有 holder 的列约 2K，无 holder 列约 1.6 万）。所以“视角内”的待写入主体是地下区段的待定写入。这些目标区段在视角的纵向生成范围之外，不会生成，写入就永远不会被消费。随着 walk 推进，每个新生成的列都会向其下方区段写入，因此待写入随已探索面积线性增长。

**视角外 holder（问题 2）。**
- 普查中视角外 holder 为 2464 增长到 5466。在原版票据追踪器（`DistanceManager.ticketTracker`，即 `ChunkTicketTracker`）中，这些列记录的等级与 holder 自身一致（`trackerLevel=holder`），追踪器的待处理更新队列为 0（`trackerQueue=0`）。
- 这些 holder 的等级是 37 到 44。按传播规则，等级 37–44 需要 8 格内的 36 级或更高等级的票据源。但票据表里找不到这样的源（`nearest=none`，约占一半以上）。
- 【撤回，见 12.58】原结论：这些 holder 由追踪器中**已经过时**的等级保持，而对应的票据源已经不存在。`nearest=none` 的查找只搜索 8 格，距离 9–13 的源会被漏掉，因此这个判断不成立。
- 能解释其中一部分：`nearest=d1..d8 maxy_far_shell@36` 是外壳的正常光环；`nearest=d7/d8 player@31` 是玩家票据的正常传播（31 + 8 = 39）。这两类不是残留。
- 待确认：哪一种票据移除路径（外壳的 `removeTicket`，还是结构列票据的移除）让追踪器没有降级。下一步是一个 GameTest：在某列加一个 36 级票据，移除，再推进票据更新，检查邻近列的追踪器等级是否回落到 45 以上。若不回落，就是 MaxY 使用的移除路径触发了原版的状态不一致。

### 12.40 待写入的存放粒度（2026-11-28，对 12.39 的讨论）

- 同意：外圈与超视距区段不是完整加载，待写入堆积是预期的；问题在于它们随移动持续增长，而不是稳定在一个数值。
- 数据对照：park122 的归属显示，630K 的待定写入位于**有 holder 的视角内列**中的地下区段（活动区段为 0）。它们不在残留 holder 的列里。残留 holder 的列（视角外、有 holder）只有约 2K 写入，不能解释主体。所以“残留票据锁住待写入”只是一部分原因：主因是加载的列里，未激活区段的待写入一直留在内存中。
- 拟定设计：待写入按目标区段的激活状态分流。目标区段未激活（不在任何视角、生成范围之外）的待写入直接落到列存储并离开内存；区段激活（`activeCounts.put`，`SectionRuntime` 约 4427 行）时加载该列的记录；区段停用（`deactivateSection`，约 6422 行）时把它的待写入落盘。内存中只保留激活区段的待写入，数量应与视角大小相关，而不随移动增长。
- 票据残留：仍需按 12.39 的方案验证（GameTest：移除票据后追踪器的邻近列等级是否回落）。它决定残留 holder 的列是否会卸载，从而决定其待写入能否离开内存。

### 12.41 holder 是否占用大量内存（2026-11-28，park121 的 start 与 t100 堆直方图对比）

- 堆：`GC.heap_info` 在整理前采样（6.66 GB），直方图为完整 GC 后的存活对象（start 0.66 GB，t100 2.93 GB，增长 2.27 GB）。
- 与 holder 同步增长的类：`ChunkHolder` 8066 → 15282；`LevelChunk` 1286 → 11555；`ImposterProtoChunk` 1286 → 8318；`LevelChunkSection` 355K → 1.18M。
- 列级对象（生命期与 holder 相同，直到列卸载）：`ColumnGenerationContext` 21 → 5056，`ColumnFeaturePlan` 21 → 5056（每个约 470 个候选），`ColumnMetadata` 291 → 11041，`ColumnNoiseBlocks` 291 → 11041。
- 按字节归类的增长：调色板族（`PalettedContainer`、锁、信号量、`ThreadingDetector`、`Data`、`Configuration`、`SingleValuePalette`、`ZeroBitStorage`）约 297 MB；`LevelChunkSection` 26 MB；`Holder$Direct` 36 MB；特性计划候选（`Candidate`、`BlockPos`、`HashMap$Node` 合计）约 270 MB；`CarverReplay$Ellipsoid` 136 MB（上限 8192 列，但这一项不随 holder 增长）；`DeferredWrite` 25 MB；无类归属的数组（`[I`、`[J`、`[B`、`Object[]`、`[D`）约 0.9 GB，未能归到具体持有者。
- 【更正，见 12.60】“holder 是持续增长的主要来源”说过头了：`ChunkHolder` 本身约 +1.7 MB，`LevelChunk` 约 +1.4 MB；最大的一块是无类归属的数组（约 0.8–0.9 GB），持有者未知。`CarverReplay`、`ColumnFeaturePlan` 是否挂在 holder 上也没有验证。原结论：证据支持 holder 是持续增长的主要来源，但只能说明“与 holder 同步增长的对象占了其中相当一部分”，还不能证明全部。区段调色板与列计划可以归到 holder；数组部分需要保留路径才能归属。待写入只占 25 MB，不是主因。
- 下一步：验证票据移除路径（12.39 的 GameTest）。如果追踪器的等级不回落，就找到了 holder 残留的机制；随后修它的释放，列级对象和调色板会一起释放。

### 12.42 holder 为什么残留（2026-11-28，探针与票据日志）

**已排除的（隔离探针，GameTest 174/174 中的三个探针通过）。**
- 票据移除（`removeTicket`，用 `maxy_test_probe`，36 级，与外壳相同的票据形式）：移除后，列和邻列的追踪器等级回落到 45 以上。
- 限时票据到期（`maxy_test_timed_probe`，40 tick）：到期后，追踪器等级同样回落。
- 移动的远圈外壳（`FarShell`，半径 6，三次移动）：离开最终外壳 10 格以上的列，追踪器等级全部 45 以上。
- 原版 `DistanceManager.removeTicket` 与 `purgeStaleTickets` 的字节码都会调用 `ticketTracker.update`；追踪器的源等级确实取自 `tickets` 表，所以普查的比较口径正确。

**walk 中的观测（票据日志，TEMP）。**
- 每次票据增删之后，比较追踪器等级与票据表隐含的等级（同列及其 3×3 邻域）。出现的分歧多为瞬时：增加票据之后，追踪器滞后于隐含等级，队列处理后消失。
- 采样的残留列（`[47565,12492]`，L44）在日志中没有任何记录的票据操作；它的源大概是 2–8 格外的某次移除。3×3 的检查覆盖不到这种源。
- 把检查扩大到半径 8 之后，每次操作的开销太大，walk 陷入停滞（`finishedInView/s=3`，21115 个等待），未得到有效数据（park126 已作废）。

**尚未确定的。** 残留 holder 的等级（44）在普查时与票据表不一致，但它的源在哪次移除、哪个路径，还没有查到。

**下一步的低开销方案。** 只记录“源级别（≤36）票据的移除”事件（列、类型、等级、tick），不做逐次检查；普查时对采样的残留列，查找 8 格内最近的移除事件及其时间，再与该列在 start/t100 的等级对照。这样可以把残留列对应到具体的移除路径。

**其他。** `viewStepsAcrossBoundaryWithoutReloadingSections` 在一次运行中失败、下一次通过，是不稳定的测试，与本轮的探针无关（探针运行中的一次性失败，未查明）。

### 12.43 maxY 中所有改动票据的位置，以及票据表是否有残留（2026-11-28）

**票据写入方（主代码，已核对调用点）。**
- 远圈外壳：`SectionRuntime` 约 160、166 行，类型 `maxy_far_shell`，36 级，经 `FarShell` 管理。
- 结构列票据：`SectionRuntime` 约 1077（添加）、1118/1362（移除）、1368（关闭时移除），类型 `maxy_structure_column`，36 级（参考）或 44 级（起点）。失败的重试路径不移除票据，只在成功或放弃时移除。
- 阻塞读取：`SectionRuntime` 约 2266（`generateNow`）、2320（`loadForWrite`）以及命令、`TierEndMixin`、`PoiManagerMixin` 中的 `level.getChunk`。原版在这些调用上添加限时的 UNKNOWN 票据（FULL 为 33，参考为 36），到期后由清理路径移除。
- 区段层的票据（`SectionDistanceManager`，MaxY 自己的表，不是原版票据）不影响原版追踪器。
- 玩家票据：由原版 `PlayerTicketTracker` 管理，不经 MaxY 代码。

**票据表的实测（walk 中的普查）。**
- 远圈外壳票据数恰等于外壳持有列数（5202 = 5202），没有残留。
- 玩家票据（`player@31`）全部距某个玩家 ≤ 34 格，没有游离票据（`farFromAllPlayers=0`）。
- UNKNOWN 票据是限时的，数量与阻塞读取的活动有关，属正常。
- 票据操作全部发生在服务端线程（`offThreadOps=0`），排除了追踪器的线程竞争。

**排除的。**
- 残留不在票据表里：所有残留 holder 的 8 格内都没有票据，而票据表本身与各来源的计数一致。
- 阻塞读取的 UNKNOWN 票据在 5 tick 后已经不影响追踪器（GameTest 中列等级已为 45），不会留下等级。

**结论。【撤回，见 12.58】** 原结论：残留存在于原版追踪器的内部等级，而不在票据表或它的来源里：追踪器中的等级 37–44 与票据表推导的结果不一致，并且追踪器的待处理队列为空。这说明某次更新在追踪器内部丢失或被覆盖，而不是 MaxY 又在独立发票。下一步需要检查追踪器内部状态（`computedLevels`）与按票据表重新计算的结果，定位第一次出现分歧的操作。

### 12.44 原版对照：vanillawalk 基线未能运行（2026-11-28）

- 目的：比较原版与 MaxY 的视角外 holder 残留，判断 MaxY 的残留是否更大。
- 运行：`maxy vanillawalk 760000 200000 8 16 120`（`heap-walk.sh vanwalk130`）。
- 结果：服务端在第一个区块发送时崩溃，`NullPointerException: levelchunksection is null`，位于 `ClientboundLevelChunkPacketData.calculateChunkSize`（`PlayerChunkSender.sendChunk`）。游戏在 13:40:12 结束，没有普查数据。
- 推测：`maxy.forceVanilla` 只关闭了 MaxY 的稀疏包路径（`Config.p3Enabled()`），但托管世界里的延迟列区段（`c68f18e`）仍是 null，原版编码无法处理。也就是说 vanillawalk 在托管维度下本身不可用，这是 MaxY 侧的问题，与 holder 残留无关，尚未确认。
- 未决：需要在原版维度（非托管）运行同一段 walk 的普查，或让强制原版模式在发送前补全延迟区段。选哪条路还没有定。

### 12.45 原版维度的对照尝试（2026-11-28）

- 方法：`execute in minecraft:overworld run maxy vanillawalk ...`，并以 `MAXY_GRADLE_EXTRA="-PmaxyColumnWindow=false"` 关闭延迟区段窗口（overwalk132）。
- 结果：仍然在第一批区块发送时崩溃（同样的 `NullPointerException`，`ClientboundLevelChunkPacketData.calculateChunkSize`），发生在 7 秒处，只有 7 次普查数据。
- 判断：`maxy.forceVanilla` 只关掉稀疏包路径。MaxY 的区段运行时在 overworld 中仍然存在（`VIEWWALK shell: farShellColumns=0`，说明运行时未返回 -1），它会从区块里抽出未激活区段，留下 null 区段槽，原版编码因此崩溃。所以目前没有真正“不含 MaxY 区段逻辑”的原版基线。
- 需要的前置：让 overworld 完全不挂载 `SectionRuntime`（或在强制原版模式下让区段抽取和发送都关闭），之后再跑 walk。这是对 MaxY 行为的改动，还没有做。
- 注意：overworld 中是否存在同样的正常游玩崩溃，没有验证。正常模式下 `p3Enabled()` 为真，稀疏包路径负责处理 null 区段，所以未观察到。

### 12.46 不依赖原版基线的分离：MaxY 内部的 A/B（2026-11-28）

- 方法：同一段 walk，只切换 MaxY 的远圈外壳（`MAXY_NO_FAR_SHELL=1`，noshell133），与外壳开启的运行比较视角外 holder（stale）数。
- 外壳开启（park129）：stale 从 2464 增至 2932（本次观察到的数字），之后的 walk 中增至 5466（park121）；holder 总数 8594 → 9893。
- 外壳关闭（noshell133）：stale 从 0 增至 492，并且增长放缓（最后几个采样点 444 → 492）；holder 总数 2164 → 4528。普查中无异常。
- 【撤回，见 12.58】原结论：残留的大部分（至少 80% 以上）与远圈外壳相关；外壳关闭后仍残留约 500 个。stale 计数只是视角外的 holder 数，其中包含外壳光环里正确的 holder，不是残留的度量，这个 A/B 需要重做。
- 限制：外壳开关会改变工作量（外壳会增加区段生成和元数据请求），所以两次运行不完全等价；另外残留的“仍在增长”需要更长的 walk 才能判断。
- 这说明：没有原版基线，也可以把残留拆成“外壳相关”和“外壳无关”两部分；但原版本身是否也有约 500 的残留，仍需要原版对照才能确定。

### 12.47 审计：追踪器等级与票据推导不一致的第一次出现（2026-11-28，audit138）

- 审计方法：每 100 tick（队列为空时）检查所有 holder（`updatingChunkMap`）。若追踪器等级 ≤ 44 而票据表推导等级不同，即为分歧。环形缓冲记录所有增、删、到期的票据操作。
- 结果：队列为空时约 940–970 个 holder 分歧（约占 holder 的 10%）。【更正，见 12.58】这个数字不是残留的度量：审计的推导只搜索 8 格（`TicketLog.impliedLevel`，`ring <= 8`），距离 9 格以外的源被忽略，分歧里包含误报。walk6/walk7 的审计结束时仍报告 1000–1030 个分歧。
- 【撤回，见 12.58】首个分歧样本（`[47489,12489]`）：追踪器 40，推导 41（推导只搜 8 格，40 很可能来自 9 格外的 31 级玩家票据）；该列及其 2 格内没有任何票据；3 格内的最近操作（均为 36 级）依次为：远圈外壳的增（d=1–3）、结构票据的增（d=2–3）、结构票据的删（8.2 秒前）、远圈外壳的删（4.2 秒前、1.1 秒前）。该列本身在 60 秒内没有任何操作。也就是说，分歧出现在邻列的移除之后，而 holder 自己未被触及。
- 复现尝试（均通过，GameTest 175 中）：
  - 外壳每次移动 3 格（已有探针）；
  - 外壳每 tick 移动 1 格（40 步，`fastMovingFarShellLeavesNoStaleLevel`）；
  - 外壳每 tick 移动 1 格，并在前沿加入、8 tick 后删除结构式票据（`fastShellWithStructureTicketsLeavesNoStaleLevel`）。
  三者都没有复现分歧。
- 未决：分歧发生在邻列移除传播之后，但单独的移除、到期、移动探针都正确。需要在 walk 中逐步二分（去掉结构票据或外壳中的一类），看哪一类操作是必要条件。
- 另一个问题：`viewStepsAcrossBoundaryWithoutReloadingSections` 在最近三次运行中有两次失败（一次通过）。它失败的信息是“区段被安装或拆除”，与本次的票据探针无关，但它是不稳定的，需要单独排查。

### 12.48 分歧的票据等级历史（2026-11-28，audit139）

- 探针：列 P 上两个 36 级源，近源距 4（或 3），远源距 5。移除近源后，P 为 41，结果与原版一致（GameTest 177 中通过，两个变体都通过）。所以隔离情形下的移除逻辑正确。
- 分歧列 `[47489,12491]` 的全部等级变化（holder 的 `setTicketLevel`，附调用方）：`45→44`（新建）→`44→42`→`42→41`→`41→40`→`40→37`→`37→45`（被移出，进入待卸载）→`45→39`（复活）→`39→45`（再次移出）→`45→40`（最终，`runDistanceUpdates` 的传播）。
- 【撤回，见 12.58】原结论：审计时该 holder 为 40，而票据推导为 41。最后一次改变是传播写入的 `45→40`，之后没有任何更新把它改回 41。这条结论建立在 8 格推导的误报上，不能证明残留。等级链 `37→45→39→45→40` 是两阶段更新的正常过程（12.56）。
- 线索：该 holder 经历了两次“移出再复活”（45 → 39、39 → 45 → 40）。最终等级是在复活后的传播中写入的，而复活前后的等级链没有被完整重算。这与之前的复活计数相符。
- 下一步：构造“移出（45）→ 复活”的探针：一个 holder 的源被移除（降到 45，进入待卸载），随后在 3 格处加入新源使其复活，再移除该源，检查最终等级是否为应有值。

### 12.49 MaxY 改动票据与持有者路线的清单（2026-11-28，尚不完整）

**已核对的路线。**
- 直接票据增删：外壳（`FarShell`）、结构票据（`SectionRuntime` 1077/1118/1362/1368）、`generateNow` / `loadForWrite` 的阻塞读取（UNKNOWN 票据，到期后不留等级，已用 GameTest 验证）。
- 票据到期：`purgeStaleTickets`，探针验证正常。
- 持有者的卸载：MaxY 代码中没有直接从 `updatingChunkMap` 移除或加入 `pendingUnloads` 的地方；只有 `ChunkMapMixin` 的 `scheduleUnload` 取消逻辑，默认关闭（`MAXY_UNLOAD_GUARD`）。

**尚未核对的路线（可能绕过“票据增删”这一层）。**
- `raisePlayerTicketThrottle`（`SectionRuntime` 约 746、820 行）：对托管维度直接修改原版 `ChunkTaskPriorityQueue` 的 `maxTasks`（由 `MANAGED_COLUMN_LOAD_CONCURRENCY` 决定，默认非 4）。它不写票据等级，但改变了加载/卸载任务的释放节奏，可能影响持有者何时完成 `processUnloads`、何时离开 `updatingChunkMap`，进而影响它在追踪器视角中的状态。这一条是 MaxY 特有的、尚未测试的路线。
- walk 工具自身：手动调用 `ChunkMap.move`，并设置假玩家视距（`setRequestedViewDistance`）。这两者只存在于测试工具中，不代表游戏中的路线，解释时应排除。
- `setChunkForced`（`MaxYCommands` 942/968）：只在命令中出现，walk 中不触发。
- 区段层的 `SectionDistanceManager` / `SectionLevelPropagator`：MaxY 自己的表，不影响原版追踪器。

**结论。** 目前不能说已经找全；上面列出的 throttle 路线是最直接的未测项。下一步是 A/B：只改 `MANAGED_COLUMN_LOAD_CONCURRENCY`（默认值与 4 对比），观察残留的分歧数量（`audit holdersChecked/diverged`）是否变化，而不是比较 holder 数量。

### 12.50 scheduleUnload 注入与复活路线（2026-11-28）

- `ChunkMapMixin` 的注入：`scheduleUnload` 的 HEAD 注入只有在环境变量 `MAXY_UNLOAD_GUARD=1` 时才会 `callback.cancel()`，默认关闭。其余分支只读：`isReadyForSaving`、`getAllFutures`、`getSaveSyncFuture`、`getLatestStatus`，以及 `SectionRuntime` 中的 `maxyTicketRelation` / `maxyBindingDistances` / `maxyLevelAt`（只遍历 `structureColumnTickets` / `neighbourStartTickets`，无写入）。`processUnloads` 与 `save` 的包装是计时，`save` 的包装在原版保存后会调用 `maxy$saveDirtySections`，属于存盘，不改变卸载流程。
- 结论：默认配置下，这些注入不改变原版卸载流程，`scheduleUnload` 不是残留的原因。
- `raisePlayerTicketThrottle` 只写每个队列的 `maxTasks`，不写票据等级，也不能单独造成 holder 卡住。
- 隔离探针（全部通过，GameTest 178 中）：
  - 近源距 4 / 距 3 的两源情形；
  - 移出（降到 45）后被近源复活，再移除近源，等级为远源的 41。
- 结论：移出与复活的 GameTest 路线在无生成状态的 holder 上正确。walk 中残留的 holder 还有进行中的生成任务、待存盘、玩家票据等状态，这些在探针中不存在。下一步需要记录分歧 holder 在最后一次等级变化时的生成与存盘状态（`tasksHolding`），而不是继续增加票据组合。
- 注意：`viewStepsAcrossBoundaryWithoutReloadingSections` 在本轮的运行中失败（20 次），它的不稳定性在加重，需要单独处理。

### 12.51 为什么追踪器与票据的差异会让 holder 遗留（原版字节码，2026-11-28）

- 卸载的唯一触发是追踪器的等级变化。`ChunkTicketTracker.setLevel` → `ChunkMap.updateChunkScheduling(pos, newLevel)`：写入 `holder.setTicketLevel(newLevel)`；若新等级不在加载范围内，就把 `pos` 加入 `toDrop`。`toDrop` 随后被处理：holder 从 `updatingChunkMap` 移出，进入 `pendingUnloads`，并调用 `scheduleUnload`（异步保存完成后才真正卸载）。
- 票据本身不触发卸载。票据只是追踪器的输入；追踪器只有在传播中“改变”某个位置的等级时，才会调用 `updateChunkScheduling`。
- 【撤回，见 12.58】原推论：若追踪器对某位置保留了加载等级（如 40），而票据表已经没有支撑它的源，但传播没有再次重算该位置，就不会有任何 `setLevel` 事件，`toDrop` 永远不会加入它，holder 留在 `updatingChunkMap`。这个推论的前提（票据表没有支撑）来自 8 格推导，不成立。上面的字节码事实（toDrop 只由 `setLevel` 触发）仍然正确。
- 所以差异不是“多留了一个票据”，而是“少了一次等级事件”。异步的部分（保存、`pendingUnloads`）只在事件之后发生；事件没有发生，异步流程就不会启动。
- 尚未证明的：为什么传播在 walk 中跳过了这个位置。它需要一个未触发的重算，这与探针里的正常路线不同。

### 12.52 把 40 分配给某列时，周围是否也错位（2026-11-28，assign143）

- 方法：在每次把某列的追踪器等级改为 40 时，记录该列的票据推导等级，以及它 8 个邻居的追踪器等级与推导等级是否一致；审计发现首个分歧列时，输出该列最后一次被设为 40 的快照。
- 首个分歧列 `[47489,12491]`（追踪器 40，无票据）：它最后一次被设为 40 的快照是邻列 `[47489,12492]`，`45→40`，该列自己的推导等级却是 41。同一时刻，邻居里有 5 个不一致：`(-1,-1)`、`(-1,0)`、`(-1,1)`、`(0,-1)` 的追踪器等级是 40，推导是 41–42；`(0,1)` 的追踪器是 45，推导是 41。
- 【撤回，见 12.58】原结论：把 40 分配到这一列时，错误已经存在于一小片区域（约 4–5 列）里，不是单列的问题。邻居的“推导不一致”同样来自 8 格推导，所以这片“低估区域”不成立。那一小片的等级比票据推导低 1–2 级，并且彼此之间保持一致。最后这次分配只是把错误的 40 写进了这片区域的一个格子。
- 尚未解决：这片低估区域是什么时候、由哪次操作形成的。下一步是记录所有“邻居不一致数 ≥ 3 且本列推导与新等级不同”的分配，找出第一次形成这片区域的操作。

### 12.53 多线程与重入的排除（2026-11-28，thread144 / reent145）

- 线程：walk 中票据增删与 `ChunkHolder.setTicketLevel`（即追踪器的所有写入）全部发生在服务端线程上，`offThreadOps=0`。追踪器的写入不存在线程竞争。
- 重入（传播过程中发生票据操作）：walk 中只有 5 次，并且采样的调用栈来自红石的 `CollectingNeighborUpdater.runUpdates`（方法名相同，并非追踪器的 `DynamicGraphMinFixedPoint.runUpdates`），所以不是追踪器内的重入。
- 结论：多线程和重入都不能解释 12.52 中的低估区域。追踪器的写入是单线程的，它的状态只能由传播本身改变。
- 未解决：低估区域是由哪次传播操作形成的，仍然没有定位。

### 12.54 首个低估区域的形成（2026-11-28，ring149）

- 按原始坐标的 PATCH 记录（`ASSIGN` 且本列推导与新等级不同、邻居不一致 ≥ 3）：首批 300 条都位于 `[47489..47495, 12489..12495]` 附近，即 walk 起点（760000 / 200000 方块，即区块 47500 / 12500）的西侧。
- 首个 PATCH 发生时，票据环里只有 1 条操作：`+start@30`，位于 PATCH 列东南方 (10,10) 处。也就是说，首个低估区域形成于 walker 的外壳和玩家票据加入之前，由世界自带的 START 票据（30 级）驱动。30 + 距离 10 = 40，与 PATCH 中的 40–43 吻合。
- 矛盾：PATCH 时推导等级为 46（该处已无票据），但环里没有记录到对应的 `-start` 删除。也就是说，START 票据的删除没有经过 `removeTicket(long, Ticket)` 这一原语，或者发生在环记录之外。
- 排除：此前对外壳、玩家票据、结构票据的覆盖结论不成立于这一刻，因为首个低估区域早于它们的操作。
- 下一步：找出谁加入 START@30、何时删除（确认删除路径是否绕过了原语）；若删除经过了 `removeTicket` 而环没有记录，检查环的写入时机；若删除确实没有发生，那么 START 票据的状态与推导的 46 之间的差异本身就是要找的遗漏。

### 12.55 更正 12.54：残留在 walk 开始后形成（2026-11-28，static150）

- 近静止的 walk（速度 1 格/秒，60 秒，`static150`）：walk 开始时的首次审计分歧为 0（8594 个 holder 全部一致），之后增至 840。残留在 walk 开始之后形成，而不是在世界初始化时。
- 更正：12.54 中“首个 PATCH 发生时环里只有一条操作，所以早于 walk 操作”的推断不成立。PATCH 日志的前 300 条是集中输出的，不能说明它们相对于 walk 开始的先后；环的计数也不能作为时间顺序的依据。`start@30` 与该区域的关联是可能的，但不是已证实的起点。
- 下一步：给首个 PATCH 与首次分歧记录相对于 walk 开始的时间，并在首次分歧之前列出票据操作，判断第一次偏离发生在哪一次操作。

### 12.56 原版传播核心的字节码（2026-11-28）

- `runAllUpdates` 调用 `ChunkTicketTracker.runDistanceUpdates(Integer.MAX_VALUE)`：传播不受预算限制，所以“部分完成”的状态不是由预算造成的。
- 存储的等级就是 holder 的票据等级：`getLevel` 读 holder；没有 holder 时等于 levelCount。`setLevel` 通过 `DistanceManager.updateChunkScheduling` 写回 holder，并在不加载的等级时加入 `toDrop`。
- `runUpdates` 的两阶段更新：若某节点的计算等级高于存储等级（移除源时的情形），先把它 `setLevel(levelCount)`（即先视为未加载），再入队到新等级，并调用 `checkNeighborsAfterUpdate`。因此 12.48 中的 `37→45→39→45→40` 是这一算法的正常过程，不是异常。
- 残留的可能条件：`checkNeighbor` / `checkEdge` 决定邻居是否入队。若某节点的新计算值与其存储值相等（而存储值的支撑来自另一个也尚未更新的旧值），传播就不会继续，该节点保持旧值。也就是两个相邻节点互相以旧值为依据。
- 尚未完成：`checkNeighbor` 字节码中 61–143 行的分支条件还没有逐条解码，所以“互相支撑”这一条件是假设，尚未验证。
- 下一步：解码这些分支，构造两个互为支撑的相邻 holder 的 GameTest。

### 12.57 checkNeighbor 分支与随机票据翻动的 GameTest（2026-11-28）

- `checkNeighbor(pos, n, level, removed)`：若 `removed` 为真，直接对 n 调用 `checkEdge`；否则只在“pos 的新等级给 n 的值”与 n 的当前（或已排队）等级相等时才调用 `checkEdge`。也就是只有原先依赖 pos 支撑的邻居会被重新检查。移除源时，`runUpdates` 以旧的存储等级调用 `checkNeighborsAfterUpdate`，因此依赖关系能被找到。
- 单次移除的逻辑在字节码上看是正确的；残留必须来自某个组合，而不是单个分支。
- `checkEdge` 中有一个分支：若计算等级与存储等级相等且该节点未排队，则出队并删除 `computedLevels` 中的记录。若一次取消掉了本该保留的待更新，就会留下旧值。这一点仍需确认，尚未证实。
- GameTest `randomTicketChurnLeavesNoStaleLevel`：固定种子，300 tick 内在 12×12 网格上随机增删 36 级票据（最多 40 个），最后全部移除。结果：180 个 GameTest 全部通过，网格与外圈内没有残留。这说明在没有区段生成、玩家票据、阻塞读取等真实状态的纯票据翻动中，残留不会出现。
- 结论：残留的触发条件依赖 walk 中的额外状态（holder 的生成与存盘、玩家票据、阻塞读取产生的 UNKNOWN 票据），还不能用纯票据探针复现。【注，见 12.58】这里的“残留”指 12.43–12.55 的审计分歧，那些分歧已撤回，所以这一结论也失去依据。

### 12.58 更正与重新整理：从分歧点重做（2026-11-28）

**撤回（由 12.39–12.55 的审计分歧而来）。**
1. 审计的分歧数（约 940–1030）和“卡住的 40”（12.47 的样本 `[47489,12489]`）不是残留的证据。原因：`TicketLog.impliedLevel`（`src/main/java/com/maxy/section/TicketLog.java` 第 124 行）只搜索距离 ≤ 8 的票据。等级 31 的玩家票据能支撑到 44，距离 9–13 的列在审计里会被算成“推导 46”。12.52 的“低估区域”、12.54/12.55 的 PATCH，都用了同一个推导，因此也撤回。（这是从代码推出的结论，尚待用搜索半径 14 重跑审计验证。）
2. 12.39 的 `nearest=none` 不能说明“没有支撑”，同样因为只搜 8 格。
3. 12.46 的“外壳关闭后残留约 500”不是残留：stale 是视角外的 holder 数，包含外壳光环里正确的 holder。census 中 `L40–L44 ... nearest=d4..d8 maxy_far_shell@36` 的等级恰为 36 + d，是正确的。A/B 需要重做。
4. 12.48、12.51、12.52 的“最后一次改变之后没有任何事件”建立在第 1 条的误报上，撤回。
5. 12.43 的“残留存在于追踪器内部”撤回。

**新的证据：链式支撑检查。**
- 方法：从日志取每个列的最后一次 `SET`（holder 等级的变化，来自 `ChunkTicketTracker.setLevel`）和最后一次票据源边（`edge` 的 from 为 `INVALID_CHUNK_POS`，即 `1875066,1875066`，取等级与 flag）。对最终等级 37–44 的列，沿 8 个邻居向下回溯 s → s−1 → …，直到找到等级不高于该值的票据源；找不到则记为断链。
- 字节码确认：`ChunkMap` 中 `setTicketLevel` 只有两处，都在 `updateChunkScheduling` 中；`DistanceManager` 及其子类没有写入。因此 `SET` 日志覆盖了所有 holder 等级的变化。
- 结果（walk7，120 秒，框 x 47480–47700、z 12420–12580，`run/logs/save-quit-trace-walk7-201300.log`）：walk 结束时（截断到 `VIEWTEST done` 的时间点），框内 1504 个等级 37–44 的列，全部有支撑链，断链为 0。
- 注意：`VIEWTEST done` 之后的日志是退出时的票据移除，holder 整体掉到 45，不能用来判断 walk 结束时的状态。
- 局限：每列只用最后一次 `SET`，源边只用最后一次；只有一次运行；框之外没有覆盖。

**仍然成立。**
- holder 数量增长（12.41 的直方图：`ChunkHolder` 8066 → 15282，`LevelChunk` 1286 → 11555，列级对象同步增长）。内存增长的事实没有被推翻。
- 随机增删票据的 GameTest（12.57）与 Python 模型（scratchpad `dgm_model.py`，800 + 100 次运行全部一致）：没有终态不一致。把增量路径的邻居重算关掉后，模型 40/40 失败，说明模型能发现这类错误。
- 单次移除、复活、两源、移动外壳的探针均正确（12.48、12.50）。

**需要重新定义的问题。** 内存增长是否来自追踪器等级残留，目前没有证据支持。剩下的候选都在卸载流程和持有者本身：
- A. 卸载滞留：`processUnloads` 的第一段循环对 `getGenerationRefCount() != 0` 的持有者跳过（12.8 的字节码），这些持有者留在 `toDrop`，不进入 `pendingUnloads`，因此不释放。
- B. 待卸载队列积压：`pendingUnloads` 与 `unloadQueue` 的长度，目前的 census 没有输出。
- C. 加载阈值：`ChunkLevel.isLoaded(level)` 为 `level <= MAX_LEVEL`，`MAX_LEVEL = 33 + RADIUS_AROUND_FULL_CHUNK`。这个数值还没有读出。如果 45 仍被视为已加载，等级 45 的持有者就永远不会进入 `toDrop`。
- D. 生成引用与存盘：`isReadyForSaving` 要求引用为 0 且保存完成，未完成的持有者不会卸载。

**下一步（按证据强度）。**
1. 确认 C：用 javap 读出 `ChunkLevel` 的 `MAX_LEVEL`，确认 `isLoaded(45)` 的结果。只需一次字节码读取。
2. 在 census 里输出 A、B、D：`updatingChunkMap` 中等级 45 与 ≤ 44 的数量，`getGenerationRefCount() != 0` 的数量，`pendingUnloads` 与 `toDrop` 的长度。
3. 把 `TicketLog.impliedLevel` 的搜索半径改为 14，重跑审计，验证第 1 条的推断。

### 12.59 holder 在卸载列表中的存活时间（2026-11-28，life3，TEMP 采样器）

- 方法：`ChunkLifecycleTrace` 每 5 tick 采样主世界（`updatingChunkMap` 最大的 ChunkMap）的 `updatingChunkMap`、`toDrop`、`pendingUnloads`，记录每个位置最早出现的 tick 并计算年龄；每 400 tick 输出列表大小与最老的 8 个位置（坐标与 holder 状态）。只读。日志 `run/logs/save-quit-life3-205045.log`，walk 120 秒，速度 16 格/秒，视距 8。
- 列表大小随时间（tick：unloadQueue / updatingChunkMap / toDrop / pendingUnloads）：
  - 400：138 / 9159 / 0 / 138
  - 800：444 / 9822 / 0 / 444
  - 1200：1253 / 10032 / 0 / 1202
  - 1600：2000 / 10102 / 0 / 1949
  - 2000：2000 / 10260 / 0 / 1966
  - 2400：2000 / 10193 / 0 / 1949
- 结论 1：`toDrop` 在所有采样点都是 0。卸载的入口没有积压，`processUnloads` 的第一段（把 `toDrop` 移入 `pendingUnloads`）没有成为瓶颈。
- 结论 2：`unloadQueue` 从 138 涨到 2000 后停在 2000，`pendingUnloads` 同步停在约 1950。第二阶段卸载队列的积压是稳定的，不是线性增长：每个进入 `pendingUnloads` 的持有者，要等到完成回调（保存与卸载）执行后才释放。`ChunkMap.processUnloads` 的第二段只处理超过 2000 的部分，所以队列稳定在 2000 附近。这与“每 tick 的空余时间不足以处理当次产生的卸载任务”的假设一致，但瓶颈是完成回调的吞吐，而不是 `toDrop` 的处理。
- 结论 3：没有发现常驻的、可以卸载却不卸载的持有者。`updatingChunkMap` 中最老的 8 个（年龄 2395 tick）都是 `ready=true`、`refs=0` 的持有者，位于世界出生点附近（`[0,0]` 为 level 31，`[-22,18]`、`[2,-30]` 等为 level 36），等级与玩家或票据一致。它们是真实客户端玩家在出生点附近持有的，不是残留。
- 待查：`pendingUnloads` 中年龄 ≥400 tick 的约 1100 个持有者在等什么。它们都是 walk 路线上的列（如 `[47529, 12480–12514]`，年龄 895，`no-holder`），已经不在 `updatingChunkMap` 中，但还没有完成保存与卸载。需要测量：完成回调每 tick 能完成多少个，保存（`saveChunkIfNeeded`）占多少时间，以及 walk 结束后这些持有者是否会在队列排空后释放。
- 尚未确定：`updatingChunkMap` 从 9159 增至 10260，增长是否与 walk 探索的面积一致（需要与外壳的半径和列数对照）。
- 与之前结论的关系：12.58 撤回的是追踪器等级残留；这里看到的是卸载流程的吞吐积压，它与 12.8 记录的 `processUnloads` 第一段跳过引用的持有者，以及第二段只处理超过 2000 的部分，是同一套机制。

### 12.60 汇总：内存与 holder 问题到底在哪（2026-11-28，复核 12.33–12.59 与 ptk1、sv14 日志）

**A. walk 期间的增长：原版按服务端视距 32 加载，有上限（12.33 的结论仍成立）。**
- 服务端视距被客户端配置固定在 32：`run/config/maxy-view-rings.properties` 中 `far=32`，`IntegratedServerViewRingMixin` 把集成服务端视距设为 `max(inner, outer, far)`；服务端单独设置会在几秒内被覆盖（sv14 的“视距 14”因此无效）。
- 玩家票据（ptk1，`PlayerTicketTrace`）：原版 `PlayerTicketTracker` 逐圈补齐 0–8 = 289、9–14 = 552、15–20 = 840、21–32 进行中（tick 6000 时 1149）；每圈都是完整的环，没有重复票据，上限每玩家 65² = 4225。
- `updatingChunkMap`：walk 中 9159 → 10478（life3、ptk1），idle 阶段随玩家票据补圈涨到 12218。
- 追踪器等级残留：没有证据（12.58，链式支撑检查断链 0）。等级 45 不是加载等级（`MAX_LEVEL = 44`）。

**B. 卸载第二段被钉住约 2000 个：原版规则，加上服务器一直落后。**
- `processUnloads` 的第二段（字节码 137–201）只在 `haveTime()` 为真，或 `unloadQueue` 超过 2000 时执行完成回调。walk 中服务器约 7–8 tps，idle 中约 16–17 tps（LIFE 时间戳：400 tick 用了 23–25 秒），`haveTime()` 一直为假。
- 结果：`unloadQueue` 停在约 2000，`pendingUnloads` 停在约 1900，这些 holder 及其区块一直不释放（ptk1 中 tick 5200–6000 完全不变：1916 / 1998）。有上限，但只要服务器落后就不释放。
- idle 中每 tick 约 60 ms 花在哪里，没有测量。

**C. 新发现：walker 离开后，约 2800–3100 个 holder 因生成引用不归零而永久留下（两次运行复现）。**
- ptk1：walker 离开后 census 为 `2760x d>120 L45 self[none] nearest=none - busy`，与同一时刻的 `toDrop = 2760` 完全相等；之后 800 tick（tick 5200 → 6000）`toDrop` 一直是 2760，年龄 ≥ 1000 tick 的也是 2760，即同一批没有动过。sv14：`3053x ... L45 ... busy`，`toDrop = 3053`，同样 800 tick 不变。
- 状态：等级 45（已不加载），`isReadyForSaving() = false`。`[MaxYSpin]` 的 8 个样本都是 `refs = 5–6`、`saveDone = true`、`status = structure_starts`：不能保存的原因是生成引用不为 0，而不是存盘未完成。
- 原版字节码（`processUnloads` 79–87）：`getGenerationRefCount() != 0` 时 `goto 12`，跳过 `it.remove()`，holder 留在 `toDrop` 与 `updatingChunkMap`，直到引用归零。引用只在 `ChunkGenerationTask` 结束或取消生效时（`releaseClaim`）释放，取消要等当前层的 future 完成。所以这批 holder 对应的是某些当前层一直不完成的生成任务。
- 停服：`ChunkMap.hasWork()` 要求 `toDrop` 与 `updatingChunkMap` 都为空，`saveAllChunks` 对每个 holder 等待 `isReadyForSaving`。引用不归零的 holder 会让两者都无法结束。ptk1 停服时 `toDrop = 8254`，日志在第一次 `[MaxYStopDiag]` 之后中断；life4、walk7 停服时出现 `[2, 4] refs=22`、`refs=40`。这与 12.4、12.5、12.32 的 `EXIT_TIMEOUT` 一致，但还没有确认就是同一原因。
- walk 期间 `toDrop` 在所有采样点都是 0，`LIFE hist` 中没有等级 45：walk 中掉到 45 的 holder 引用都为 0，当场就被移走。这批卡住的 holder 是在 walker 一次性离开时出现的。离开前 MaxY 视图任务已经全部完成（t=239–240 s 时 `inFlightTotal = 0`、`waiting = 0`；离开之后 t=241 s 才是 36），但原版的 32 格玩家环还在补（`sorterMain queued=49 byLevel[33:49]`，`player@31` 仍在增加）。`LIFE toDrop` 的 8 个样本都在 x = 47652，正好是 walker 所在区块（约 47620）+32，也就是 walker 视距 32 玩家环的边缘，`refs = 2–17`。只看了 8 个样本，2760 个是否都在环的边缘还不知道。
- 【更正】本节原先写的“离开前 `inFlightTotal = 36`”有误：36 出现在离开之后。
- 未知：是哪些任务持有这些引用，停在哪一层。`[MaxYSpinHolders] 0 live tasks` 不能作为证据：记录任务的 `GenerationTaskMeasureMixin` 不在 `maxy.mixins.json` 中，没有生效（`genTasks created=0`）。原版在同样情形下是否也会这样，同样未知。

**D. 字节增长的归属（更正 12.41）。**
- park121 的 start → t100（存活 0.66 → 2.93 GB）：`ChunkHolder` +1.7 MB，`LevelChunk` +1.4 MB，`LevelChunkSection` 约 +26 MB，调色板族约 +297 MB，`CarverReplay$Ellipsoid` +136 MB（12.35：LRU 上限 8192 列，已到上限），`ColumnFeaturePlan$Candidate` +95 MB（计划数 5056，接近外壳列数），`DeferredWrite` +25 MB，无类归属数组约 0.8–0.9 GB。
- 数组随加载区块同步增长（park121 各快照，start → t20 → t40 → t60 → t80 → t100）：`LevelChunk` 1286 → 2005 → 4254 → 7020 → 9730 → 11555；`[J` 34 → 79 → 127 → 161 → 192 → 217 MB，与 `SimpleBitStorage` 24K → 238K 同步；`[B` 79 → 248 MB，与 `DataLayer` 643 → 141K 同步；`[I` 25 → 150 → 191 → 229 → 262 → 290 MB（第一个 20 秒跳得最多，与外壳 ProtoChunk 4277 → 7487 同时）；`[D` 1 → 22 → 49 → 69 → 80 → 89 MB，增速在下降。“无类归属”只是直方图不显示持有者，本身不说明泄漏。是正常加载还是泄漏，取决于加载集合停止增长后数组是否也停，以及区块卸载后数组是否回落，这两点都没有测过。
- 数组的持有者没有测量。jcmd 附加在本会话中被拒绝（`AttachNotSupportedException`），没有堆转储，也没有引用链。
- 已知随探索面积线性增长、没有上限的只有一项：地下区段的待定写入（12.39，723,910 条，目标区段在视角纵向范围之外，永远不会被消费）。按直方图它只占约 25 MB 直接对象。

**结论。**
1. walk 中的内存增长主要是原版在视距 32 下加载（A），加上服务器落后时被钉住的约 2000 个待卸载 holder（B）。两者都有上限。
2. C 是一处真正被锁住、永不释放的 holder，很可能也是停服卡住的原因；它在 walker 离开（大片票据同时撤掉）时出现，两次运行都能复现。但它不是内存热点：park121 的直方图取自 walk 中（t100），那时 `toDrop` 为 0，这批 holder 还不存在，所以 C 解释不了直方图里的 2.27 GB 增长。它本身的内存只有估算：holder 对象很小，主要是它留住的 STRUCTURE_STARTS 区块（按 12.32，每个 maxy_tall ProtoChunk 约 34 KB），2760 × 34 KB ≈ 94 MB，没有实测。重复离开或传送时它会不会累积，也没有测。
3. 唯一已知的无上限增长是待定写入（D 的最后一条），量小。
4. 无类归属的数组约 0.9 GB，持有者未知；它们随加载区块同步增长，目前没有证据说明是泄漏，也没有证据说明不是。

**下一步。**
- 把 `GenerationTaskMeasureMixin` 加回 `maxy.mixins.json`，在 walker 离开后对卡住的 holder 列出持有引用的任务（目标位置、目标状态、当前层、在等哪个 future）。这能确定是原版路径还是 MaxY 的阶段替换（`ChunkStatusTasksMixin` 等）让当前层不完成。
- 让 jcmd 能附加（同一用户启动、`-XX:+EnableDynamicAgentLoading` 或 `-Djdk.attach.allowAttachSelf`），然后对 t100 做堆转储，查数组的引用链。

### 12.61 平台与释放测试：服务端视距 14（2026-11-29，v14plateau）

- **设置。** `run/config/maxy-view-rings.properties` 临时改为 far=14、outer=8（日志 `Changing view distance to 14, from 10`，这次服务端视距确实是 14；测试后已恢复为 far=32、outer=10）。`maxy viewwalk 760000 200000 6 16 60`，`MAXY_WALK_RINGS=6,8,14`，walk 60 s、idle 240 s、release 120 s；`heap-walk.sh` 每 30 s 一次 `GC.class_histogram`（完整 GC 后的存活对象）。日志 `run/logs/save-quit-heap-v14plateau-085836.log`，快照 `run/heap/v14plateau-*.txt`。结果 PASS，退出 5 s。
- **加载集合（LIFE，主世界 ChunkMap）。** `updatingChunkMap` 4097 → 6050（tick 2800），之后到 tick 6000 一直是 6050；walker 离开后降到 3025。`toDrop` 全程为 0。`pendingUnloads` 在 idle 中停在 1848（服务器落后，第二段不执行），walker 离开后 914 → 0，`unloadQueue` 0。
- **12.60 C（引用不归零的 holder）这次没有出现。** 视距 14 下 walker 离开后没有任何 holder 留在 `toDrop`。它不是每次都出现，触发条件未知（之前两次都在视距 32 下）。

| 快照 | 存活 | `[I` | `[J` | `[B` | `[D` | `Object[]` | LevelChunk | ProtoChunk | ChunkHolder |
|---|---|---|---|---|---|---|---|---|---|
| start | 477 MB | 43 | 17 | 82 | 2 | 37 | 1060 | 794 | 4026 |
| t60 | 1084 MB | 84 | 63 | 144 | 34 | 79 | 2528 | 2625 | 7041 |
| t150 | 1445 MB | 109 | 91 | 169 | 44 | 103 | 3943 | 4301 | 8739 |
| t300（idle 末） | 1494 MB | 109 | 89 | 164 | 44 | 109 | 3943 | 4301 | 8739 |
| t330（离开后） | 1074 MB | 85 | 70 | 165 | 12 | 83 | 2095 | 1311 | 3866 |
| done | 1104 MB | 86 | 69 | 166 | 12 | 87 | 2095 | 1311 | 3866 |

（数组单位 MB。）

**结论。**
1. 加载集合停止增长后，数组也停止增长：t150 → t300 区块数不变，`[I`、`[J`、`[D` 不变。之前 walk 中数组的增长是加载造成的，不是泄漏。
2. 区块释放时数组跟着回落：t300 → t330 存活 −420 MB，其中 `[D` −32、`Object[]` −26、`[I` −24、`[J` −19 MB，调色板族（`PalettedContainer`、锁、信号量、`ThreadingDetector`、`Data`、`Configuration`）各约 −15 到 −20 MB。
3. idle 中的另一项增长也是落后造成的：`ServerChunkCache.onLightUpdate` 投递到主线程执行器的任务（lambda 捕获 `SectionPos`）t150 为 1、t300 为 53,875，离开后回到 1，已排空。

**没有释放或仍在增长的。**
- **实体 NBT（唯一在没有加载时仍增长的一项）。** `IntArrayTag`（实体 UUID）17,450（t150）→ 30,622（t300）→ 32,613（t330）→ 40,149（done），离开后仍在涨。每个约 5 个 `DoubleTag`（Pos、Motion）、8 个 `FloatTag`（旋转、掉落概率）、9 个 `ListTag`，与生物实体的存档格式一致。idle 150 s 内连同 `HashMap` 相关对象约 +50 MB，离开后 90 s 内约 +30 MB。谁持有这些 NBT，没有查到。
- **光照 `DataLayer`。** 45,043（t300）→ 45,043（t330）→ 45,044（done）；离开时 holder 减少 4873 个，`DataLayer` 一个都没少，`[B` 也停在 165 MB。这些 `DataLayer` 是不是属于被卸载的列，没有确认（剩下的 2095 个 LevelChunk 也带光照）。
- **已知项。** `DeferredWrite` 183,726 条离开后不变（12.39，只增不减）；`CarverReplay$Ellipsoid` 44 MB（LRU 缓存，有上限）。
- **idle 中服务器仍落后。** idle 时 `tickServer` 60–100 ms/tick，其中 `tickChunks` 45–57 ms（约 10 tps）。`pendingUnloads` 被钉住和光照任务堆积都来自这里。

**下一步。** 在 idle 末和离开后用 `jcmd GC.heap_dump` 做两次堆转储（运行中 jcmd 可以附加），查 `IntArrayTag`（实体 NBT）和 `DataLayer` 的引用链，确定持有者。

### 12.62 探针清理（2026-11-29）

- 先提交现状（`b3b84be`，含探针），再删除 12.42–12.60 这一轮的全部探针：`TicketLog`、`TicketTrace`、`ChunkLifecycleTrace`、`PlayerTicketTrace` 和 7 个 mixin（`DistanceManagerTicketLogMixin`、`DistanceManagerPurgeLogMixin`、`ChunkHolderLevelLogMixin`、`DynamicGraphTraceMixin`、`TicketTrackerSetLevelTraceMixin`、`ChunkMapLifecycleMixin`、`DistanceManagerPlayerTicketMixin`），`maxy.mixins.json` 中对应的条目，`MaxYViewTest.holderCensus`（每秒遍历所有 holder 与票据表）及其调用，`SectionRuntime` 中只供普查用的三个方法，总线的 `parkedWriteCount`。
- 验证：单元测试通过，GameTest 180/180（mixin 配置加载正常）。
- 没有清理的是更早几轮的 TEMP 计时（`MaxYMeasure`、`SorterTraceMixin`、`SorterMeasureMixin`、`ChunkPollMeasureMixin`、`MainThreadTaskMeasureMixin`、`GenerationTaskMeasureMixin`（未注册）、`ChunkMapMixin` 与 `SectionRuntime` 中的 TEMP 计数），它们不是这一轮加的，提交前还需要单独清理。`MaxYViewTest` 的 walk 环境变量（`MAXY_WALK_*`）和 idle/release 阶段保留，作为测试工具。

### 12.63 稀疏区段表取代环形窗口（2026-11-29）

- **缺陷。** 环形窗口一列只有一个窗口：两名玩家在同一列的区段范围合起来超过窗口时，`ColumnWindow.slide` 把先卸载对方的区段再滑过去，窗口外的读取得到空气、写入丢失，另一名玩家下一次激活又滑回来。这在文档里被列为“未覆盖的边缘情况”，实际是设计缺陷。
- **做法。** 服务端区块不再有按高度的数组，区段放在按 Y 的 `SectionTable`（不可变快照，整体替换）；后处理列表、`ChunkHolder` 的待广播变化放在按 Y 的映射；下标恢复为 `Y - 最低区段`。删除窗口、滑动、驱逐、`outsideSection`、`ColumnWindow`。细节见 roadmap 的 A2 一节。
- **验证。** 单元测试通过；GameTest 第一次 181/182：`reextractionkeepsdatalevelsectionsmaterialized` 失败，原因是基类 `ChunkAccess.addPackedPostProcess` 和 `SectionRuntime.needsPostLoadProcessing` 还按长度为 0 的数组读后处理，测试自己也直接读数组（`Index 12 out of bounds for length 0`）；改成按 Y 的映射后 182/182，加入按列键索引后再跑一次 182/182。
- **abyss walk（`run/heap/abyss8-*`，设置与 abyss4 完全一致）。** 先后跑了 abyss5（命令超时 120 秒，walk 走完后空闲阶段被客户端判 TIMEOUT，不是游戏故障）、abyss6（快照计划只到 60 秒）、abyss7（多传了服务端视距参数，设置不同），abyss8 才可比。结果：PASS，日志里没有越界或空指针；`missingInner` 在 t120 是 9（环形版本 2048）；LevelChunk 3350、ProtoChunk 3509 的平台期存活堆 1.47 GB，释放后 1.11 GB（LevelChunk 1898）。区块和区段数比环形版本多是因为环形窗口把内圈的区段挤掉了，不是泄漏：每个区段内容容器 1.36 KB（环形 1.96 KB），释放阶段回落。
- **未验证。** 查表开销没有基准测试；客户端仍是整列数组。
