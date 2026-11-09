# D4 Section Holder Table 实施设计

> 本文档是 D4 的实现设计和任务清单，不是目标权威。目标权威是 `docs/design.md`，特别是 4.3 和 4.4。本文档只覆盖 D4/P1-P2 的 holder/level 生命周期，不设计 P3 生成步骤。

**最终状态（2026-11-08）**：D4/P1-P2 已按本文实现完成并获准纳入主线；最终独立审计为 **PASS WITH RISKS**，剩余风险不阻塞 D4 关闭。验证：115/115 单元测试、70/70 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0、`verifyProblems=0`、`restoreDrift=0`。Sodium/Iris 已通过用户游戏内初步验收；不声称 P4 standalone 已完成。下文实现前任务清单保留为历史设计记录。

## 1. 基线

- D3 已归档：`1aea640 Archive: D3 masked chunk sync`。
- 当前 D4 失败候选独立归档：`ac3ed20 Archive: D4 failed holder-ring candidate`，分支 `archive/d4-failed-candidate`。
- 新实现分支：`d4-unified-holder`，从 `1aea640` 开始。
- 不修改 D3 的 masked chunk packet 同步路径、`SectionSkyLightSources`、存储格式和 P3 冻结边界。

## 2. 目标

D4 只解决 section holder/level 生命周期，不实现 P3 生成：

1. ticket source 的每个可加载 section 位置恰好一个 `SectionHolder` 行。
2. 该行同时承载 level、full status、`SectionStatus`/future、引用计数。
3. `SectionMap` 是唯一 holder 表；允许独立的紧凑 `levels` 表保存传播 level，但不得存在第二套 holder 索引。
4. holder 行存在不等于 section data 已物化。
5. 纯传播位置只保留 level，不创建 holder 行；P3 生成依赖行在后续里程碑按需扩展。
6. 只有真实变化的位置进入 tick 处理；禁止每 tick 全量 level/holder 扫描。
7. ACCESS 是 100 tick 的有界 lease，不得成为永久 pin；存在真实玩家视图时，视图外访问不得新建 holder/ticket/materialization。

## 3. 不变量

### 3.1 holder/level

- `SectionMap.getSection(pos)` 返回 source ticket 对应的唯一 `SectionHolder`，或在该行已回收时返回 null。
- `SectionHolder.getTicketLevel()` 是该 source row 的真实 ticket level；`levels` 只保存传播 level，不复制 holder 状态。
- `SectionDistanceManager` 保存 ticket source 和紧凑 `levels` 表；BFS 在 `FULL_SECTION_LEVEL` 停止，只有 source 位置创建 holder。
- `SectionHolder` 的 `fullStatus` 始终由 ticket level 派生，不单独存储可变副本。
- 纯传播位置可以有 level，但不得有 holder 行；level 34..44 不保留空 holder。
- P3 需要的 status/future 挂载点在 source row 上；D4 不创建 column holder，也不创建 section/column 混合 holder。

### 3.2 物化

- section data 只允许在 source holder 的 `ticketLevel <= FULL_SECTION_LEVEL`、column 已加载、且没有 materialize guard 时物化。
- source ticket 释放后 holder 进入 pending unload；物化数据必须 dematerialize 成 empty shell，不得留下可再次读到的 stale access。
- `SectionRuntime.isSectionLoaded(pos)` 只在 holder 存在、level `<= FULL` 且 section data 已物化时返回 true。
- `snapshotLoadedSections` 继续以物化状态为准，不能被 level 表误导。

### 3.3 回收

- source holder 没有可加载 ticket、`referenceCount == 0` 且没有 P3 generation future 时，holder 行可以进入 pending unload。
- pending unload 只删除 holder 行/生命周期对象；不得删除仍然必需的 level/ticket source。
- 如果 holder 仍有引用或 future，保留行；后续 level/ticket 变化必须能唤醒它。
- 不允许“先 dematerialize 再在同一 tick 因 ACCESS 重新 materialize”的抖动；ACCESS 刷新必须在 materialize 判定之前完成。

### 3.4 ACCESS

- `SectionTicketType.ACCESS` 的 timeout 为 100 tick。
- `ensureSection` 添加/刷新 ACCESS，并立即运行一次 level 更新。
- block/fluid/BE/biome/write 访问通过现有 mixin 调用 `touchSectionAccess`；真实访问刷新 lease。
- `touchSectionAccess` 不得永久 pin；过期后由普通 view/level 决定 holder 是否物化。
- `onChunkUnload` 释放该 column 上由 chunk 生命周期持有的 ACCESS，不释放普通 ticket source。

## 4. 类与文件改动

### 4.1 `SectionHolder`

文件：`src/main/java/com/maxy/section/SectionHolder.java`

目标：成为统一 holder 行。

改动：

- 保留 `pos`、`ticketLevel`、`queueLevel`、`persistedStatus`、`referenceCount`。
- `futures` 改为惰性分配：只有第一次 `setFuture` 时创建 `AtomicReferenceArray`；`getFuture` 在未分配时返回 null。
- 增加行状态方法：
  - `boolean isInLevelGraph()`：level <= MAX。
  - `boolean isDataLevel()`：level <= FULL。
  - `boolean hasGenerationFuture()`：任一行 future 非 null。
- `getFullStatus()`、`isFullStatusAtLeast()` 保持由 level 派生。
- 不增加 per-section 的 column holder 字段。

### 4.2 `SectionMap`

文件：`src/main/java/com/maxy/section/SectionMap.java`

目标：单一 holder 表。

建议字段：

```java
Long2ObjectOpenHashMap<SectionHolder> holders;
LongLinkedOpenHashSet pendingUnloads;
LongLinkedOpenHashSet changed;
```

改动：

- 删除 `updatingSections`、`visibleSections`、`pendingUnloads` 三套 `LinkedHashMap` holder 索引。
- 增加：
  - `SectionHolder getOrCreate(long pos, int level)`
  - `SectionHolder getSection(long pos)`
  - `int getLevel(long pos)`（无行返回 `MAX_LEVEL + 1`）
  - `boolean setLevel(long pos, int level)`：更新行；返回 level 是否变化。
  - `boolean remove(long pos)`
  - `void markPendingUnload(long pos)`
  - `int processUnloads(int budget, Consumer<SectionHolder> action)`
  - `LongSet getChanged()` / `void clearChanged()`
- 迭代 API 不再返回每 tick 的全量 `List.copyOf`。需要全局检查的测试/调试接口可以显式提供 `getAllSections()`，但 `SectionRuntime.tick()` 不得调用。
- `promote()`、`scheduleUnload(pos, holder)` 的三态语义删除；由 level 和 pending unload 取代。

### 4.3 `SectionDistanceManager`

文件：`src/main/java/com/maxy/section/SectionDistanceManager.java`

目标：唯一 level 计算器；只为 source ticket 创建 holder。

改动：

- 构造函数接收 `SectionMap`：`SectionDistanceManager(SectionMap holders)`。
- 保留紧凑 `Map<Long,Integer> levels` 保存传播 level；不保存第二套 holder 索引。
- `getLevel(pos)` 返回 `levels` 表中的传播 level；缺失返回 `MAX_LEVEL + 1`。source row 的 level 由同一 BFS 结果驱动，已 demote 的 row 不影响该查询。
- `runAllUpdates()`：
  - 只在 `dirty` 非空时运行。
  - 从 ticket source 用 26 邻域 BFS 计算 `computed`，传播到 `FULL_SECTION_LEVEL` 即停止。
  - 对 `computed` 中带 source ticket 且 level <= FULL 的位置创建/更新 holder；传播位置只写 `levels`。
  - 对已有 holder 但已无 source/level 的位置记录 changed，交给 runtime 的 pending unload。
  - 返回 changed positions；不返回 `Map.copyOf` 全量快照。
- ticket add/remove 只更新 ticket source 和 `dirty`；不直接创建 holder。
- 保留 `getSourceLevels()` 供关闭/调试使用，但不得在 tick 中全量遍历。
- D4 允许 BFS 在 ticket source 变化时全量重算；硬要求是 **tick 不因 holder/level 全量扫描而变慢**。如果 BFS 被证明仍是瓶颈，再独立做增量 BFS；不得把 BFS 优化混入 holder 语义。

### 4.4 `SectionRuntime`

文件：`src/main/java/com/maxy/section/SectionRuntime.java`

#### tick

目标顺序：

```text
syncForcedViews()
update player views
distanceManager.purgeExpiredTickets(tickCount)
changed = distanceManager.runAllUpdates()
for pos in changed:
    applyChangedLevel(pos)
scheduleUnloads(changed)
processUnloads(budget)
light tick / sky flush
tickCount++
flushVisibility
```

`applyChangedLevel(pos)`：

- holder 不存在且 level > MAX：无动作。
- holder 存在且 level > MAX：
  - 如果引用/生成 future 存在，保留；
  - 否则 `sectionMap.markPendingUnload(pos)`。
- holder 存在且 `level > FULL`：dematerialize；
- holder 存在且 `level <= FULL`：若 column 存在则 materialize；更新 visibility/caches。
- 更新 active/block-ticking 增量缓存；不得调用全量 `rebuildActiveCaches`。

#### `ensureSection`

- `sectionMap.getSection(pos)` 必须返回 source holder，不得创建第二套 holder。
- 添加/刷新 ACCESS ticket；`distanceManager.runAllUpdates()`。
- level <= FULL 时才 materialize。
- 存在真实玩家视图时，视图外访问不得新建 ACCESS/holder/materialization；只返回已有 source holder。
- 禁止 `suppressSectionAccess` 期间递归创建 holder；现有 guard 语义保留。

#### `onChunkLoad`

- 记录 `ColumnStore`。
- `distanceManager.runAllUpdates()`。
- 只遍历该 column 的 section Y 范围，找到 holder 行并 materialize/attach ACCESS；不得遍历全局 holder 表。
- 保持 D3 的 `snapshotLoadedSections`、sky light sources、entity extract 队列顺序。

#### `onChunkUnload`

- 释放该 column 的 ACCESS lease。
- 保存 section、清空 column/store、移除 pending sky/entity 状态。
- holder 行按 level 决定保留或 pending unload；不得把 level 行和 column 数据混为一谈。

#### 缓存

- `activeCounts`、`activeByChunk`、`blockTickingByChunk` 只由 changed holder 增量更新。
- `getActiveSections()` 不得每次扫描全部 holder；从 `activeByChunk` 派生。
- `verify()` 可以保留全量检查，但只能由命令/测试调用，tick 不调用。

### 4.5 `SectionTicketType`

文件：`src/main/java/com/maxy/section/SectionTicketType.java`

- `ACCESS` timeout 改为 100L。
- 其他 ticket 类型不变。

### 4.6 访问 mixin

文件：

- `src/main/java/com/maxy/mixin/ChunkAccessMixin.java`
- `src/main/java/com/maxy/mixin/LevelChunkBlockAccessMixin.java`

改动：

- 确保真实 access 路径调用 `touchSectionAccess`，而不是每次创建永久 holder。
- 保持 D3 的读穿/物化 guard 行为；不得绕过 `ensureSection`。

### 4.7 测试

必须更新/新增：

- `src/test/java/com/maxy/section/SectionDistanceManagerTest.java`
- `src/test/java/com/maxy/section/SectionMapTest.java`
- `src/test/java/com/maxy/section/SectionHolderTest.java`
- `src/test/java/com/maxy/section/SectionMapLevelRowTest.java`
- `src/main/java/com/maxy/gametest/SectionEnsureSectionGameTests.java`
- `src/main/java/com/maxy/gametest/SectionLightLifecycleGameTests.java`
- `src/main/java/com/maxy/gametest/SectionSkyLightGameTests.java`
- `src/main/java/com/maxy/gametest/MaxYGameTests.java`

测试重点：

1. 同一 source 位置只有一个 holder 行；level 改变不产生第二行。
2. 纯传播位置有 level 但没有 holder 行；level 34..44 不保留空 holder。
3. source row 在 level <= 33 时物化；source 释放或离开可加载 level 后 dematerialize 并回收 holder。
4. source holder 无 ticket/引用/future 时 pending unload；有引用/future 不回收。
5. ACCESS 100 tick 过期；真实访问刷新；过期不造成同 tick 反复物化。
6. `snapshotLoadedSections` 只反映物化 section。
7. tick 不调用全量 holder/level 遍历（通过测试/代码检查验证）。
8. D3 masked chunk packet 同步测试保持通过。

## 5. 性能验收

在相同测试场景下记录：

- holder 行数；
- 单 tick 处理的 holder 数；
- `runAllUpdates` 调用次数和耗时；
- 静止玩家连续 tick 是否产生 level/holder 变化；
- `Can't keep up` 是否消失；
- 与 D3 基线比较 tick 时间和内存。

硬性要求：

- 静止玩家不应每 tick 创建/回收 holder。
- tick 不允许 `getAllSections()`、`getLevels()`、`Map.copyOf` 全量扫描。
- 同一 source 位置不产生重复 holder 行。
- holder 行存在不等于 `isSectionLoaded`。

历史证据（`viewDistance=3`，idle window `ticks=1000..1200`）：`p50Ms≈2.78–2.86`、`p95Ms≈4.15–4.82`、`p99Ms≈4.95–5.72`；rested `holders=343`、`storeSections=343`、`verifyProblems=0`。同场景 vanilla-like 对照记录为 `p50≈5.4–7.3ms`、`p99≈7.9–11.5ms`。D4 关闭时另以 H3a/H3b 的 view18 移动场景作为性能证据；不得把 D3 基线当作性能验收对照。

## 6. 记录与审核

实现线程必须在 `docs/d4-implementation-record.md` 同步维护：

- 每个改动文件及原因；
- 每个非显然选择的替代方案和拒绝原因；
- 测试命令、结果、失败日志；
- 与 `docs/design.md` 4.4 的对应关系；
- 未完成/风险项。

完成后，把工作区和 `docs/d4-implementation-record.md` 交给独立审核线程。审核线程必须检查：

1. 记录中的每个文件/行为是否与工作区一致；
2. 工作区是否满足本文件第 2、3、5 节；
3. `docs/design.md` 4.4 是否被实现，而不是被另一套结构替代；
4. 是否存在未记录的全量扫描、永久 ACCESS、混合 holder 或 P3 预设。
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.
