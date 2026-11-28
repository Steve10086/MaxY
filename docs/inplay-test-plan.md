# 游戏内实测计划：惰性区段槽位（A2）

> 派生的测试计划，不改变设计目标（见 `design.md`）。对象是服务端区块的惰性槽位（`ColumnWindow`，默认开启，`-PmaxyColumnWindow=false` 关闭）。
> 每项先写通过标准；“已有自动化”一栏列出已经能证明该项的 GameTest 或探针，实测只补充它们覆盖不到的部分。

## 0. 前置

- 构建：默认开启。对照组：`-PmaxyColumnWindow=false` 构建的同一存档（两份存档分开，不要互相覆盖）。
- 环境：Sodium 0.6.13 + Iris 1.8.12（与开发客户端一致）。
- 记录：每项写明 通过 / 失败 / 未测，失败附日志（`run/logs/latest.log` 中的 `MaxY` 行）和复现步骤。

## 1. 加载与视距

| 编号 | 操作 | 通过标准 | 已有自动化 |
|---|---|---|---|
| A1 | 出生点站立，视距内、外圈、远圈都拉到 12 | 地形完整，没有长时间（>5 秒）的空洞或灰色区段 | `forcedAndPlayerViewsKeepSeparateTickets`、`/maxy viewtest`（多玩家） |
| A2 | 传送到约 1000 格外（XZ），等待 | 15 秒内目标区域显示完整；旧区域卸载（不再占用内存） | `movingViewFromBottomToTopKeepsNewSectionsActive` |
| A3 | 传送到 Y=300 高空，再到 Y=-60 地下 | 两处的方块都正确显示；移动过程中无掉帧超过 1 秒 | `movingViewFromBottomToTopKeepsNewSectionsActive`、`tallDimensionExists` |
| A4 | 拖动视距滑条（内圈、外圈、远圈） | 立即生效，不崩溃，界面不卡顿 | 未覆盖（实测） |

## 2. 方块读写

| 编号 | 操作 | 通过标准 | 已有自动化 |
|---|---|---|---|
| B1 | 在远处未加载的区域（距离 >50 格）放置方块，然后走过去 | 放置的方块在走近后显示正确；远离后再回来仍在 | `writeToUnloadedSectionMaterializes`、`sectionBlockDataRoundTripsThroughStore` |
| B2 | 用 `/fill` 在地下和高空各填一个 64×64×64 的块 | 每处 `/execute if block` 与填入的一致（自动化脚本，见第 4 节） | RCON 脚本（第 4 节） |
| B3 | 箱子里放物品，走远再回来 | 物品数量与位置都不变 | `blockEntityRoundTripsThroughStore` |

## 3. 光照、实体、方块更新

| 编号 | 操作 | 通过标准 | 已有自动化 |
|---|---|---|---|
| C1 | 封闭洞穴（顶部无开口）进入 | 洞穴内没有天光 | `enclosedCaveKeepsSkyZeroAcrossRoofSectionReload` |
| C2 | 在洞顶挖开一个口子 | 天光沿口子进入，且只在可达处 | `loadedRoofBlocksSky`、`unloadedRoofDoesNotBlockSky` |
| C3 | 放置/拿走火把，靠近区段边界 | 光照随之更新，两边一致 | `sourceSectionUnloadStopsLightingActiveNeighbor`、`lateralSourceSectionUnloadStopsLightingActiveNeighbor`（偶发，见路线文档） |
| D1 | 实体（动物）在区段边界来回走 | 不重复、不消失 | `entityCrossSectionMoveDoesNotDuplicate` |
| D2 | 沙子、水、红石在区段边界上运行 | 行为与原版一致 | `sandDoesNotFallThroughLoadOnAccessSupport`、`redstoneAndFluidReadLoadsSupport` |

## 4. 结构、生成、存档

| 编号 | 操作 | 通过标准 | 已有自动化 |
|---|---|---|---|
| E1 | `/locate structure minecraft:village_plains` 找到的村庄走过去 | 村庄完整，没有缺块或重复的结构 | `structureStartsReferencesAndBoundingBoxSplitAcrossSections`、compat 探针（方块与群系与原版一致） |
| F1 | 修改后 `/save-all flush`，关服，重进 | 修改的方块与之前一致（B2 脚本验证） | `sectionStorePersistsBlocksBlockEntitiesAndEntities`、`saveSectionsForChunkPersistsDormantWithoutRestoringColumn` |
| F2 | 不保存直接关服（崩溃模拟） | 已经 `save-all` 的修改保留，未保存的可以丢失，但不能损坏存档 | 未覆盖（实测） |

## 5. 性能

| 编号 | 操作 | 通过标准 | 已有自动化 |
|---|---|---|---|
| G1 | `/maxy slots x z 8` 统计新加载的 8×8 区块 | 已分配槽位远少于总数（开发测得 0/1536） | `serverChunkAllocatesSlotsOnUseAndKeepsIndexes` |
| G2 | 快速移动 60 秒 | 服务端没有 “Can't keep up” 日志；tick 不持续超过 100 ms | 未覆盖（实测，看 `latest.log`） |
| G3 | 同一操作在 `-PmaxyColumnWindow=false` 构建上对比 | G1、G2 不劣于关闭构建 | 未覆盖（实测） |

## 6. 自动化预检（开发侧，已完成）

- GameTest：163/163 通过（开启与关闭各一次）。
- 单元测试：207/207。
- compat 探针（同一服务器，开启）：litho、tb、ru、yung 各 16 列，0 方块、0 群系不一致。
- 结果见第 7 节（运行后填写）。

## 7. 预检结果（2026-11-23，开发侧，默认开启构建）

| 编号 | 结果 | 依据 |
|---|---|---|
| A1 | 通过（自动） | `/maxy viewtest 3000 3000 6`：PASS；三人（间距 32）PASS，无 ERROR |
| A2、A3、A4 | 未测（需实际移动/拖滑条） | 仅有 GameTest 覆盖 |
| B1 | 通过（GameTest） | 写入未加载区段测试通过；实机走近待测 |
| B2 | 通过 | `forceload` 后 `/fill` 32×32×32 地下金块、高空绿宝石块；32768 个地下金块全部通过；高空及两个额外区域 3000 个随机采样全部通过 |
| B3 | 未测（实机） | GameTest `blockEntityRoundTripsThroughStore` |
| C1–C3 | 未测（实机）；GameTest 通过 | 见第 3 节 |
| D1、D2 | 未测（实机）；GameTest 通过 | 见第 3 节 |
| E1 | 找到村庄，未走过去 | `/locate structure minecraft:village_plains` 最近在 (-208, 400) |
| F1 | 通过 | `save-all flush` + 关服 + 重开：三个区域 1800 个采样全部通过。其中一个区域是在关闭构建里写的，由开启构建读回，同样通过 |
| F2 | 未测（实机） | |
| G1 | 通过 | `/maxy slots 5000 5000 8`：新加载的 8×8 区块 0/1536 个槽位已分配 |
| G2 | **未通过（已有问题，不是惰性槽位引入）** | 两种构建在同一个 17000,17000 的视距测试开始时都出现服务器卡顿：开启 17748 ms（落后 354 tick），关闭 18188 ms（落后 363 tick）。开启构建在 3000,3000 另有一次 12499 ms。 |
| G3 | 持平 | 同样的视距测试，开启与关闭的卡顿时长相当 |

### 已知的测试注意事项

- `/fill` 紧跟在 `forceload` 之后，可能返回 “No blocks were filled”，但方块其实已经写入（之后再 fill 会返回 32768）。两种构建都有这个现象，不是惰性槽位引入的。判定时应等待数秒，再用 `execute if block` 采样。
- RCON 中 `/time`、`/execute ... run say` 等命令的返回内容并不总是可见，判定时以 `execute if block` 的 “Test passed/failed” 为准。

### 需要先解决的问题

G2：视距测试开始时服务器有约 18 秒的卡顿。这个卡顿在两种构建里都存在，所以不是本次改动造成的，但它是玩家能感觉到的问题。建议在游戏内实测前先确认它是不是只出现在 `viewtest` 这种一次性加载大范围的场景里。普通移动时的卡顿需要在实机上记录。

### G2 原因排查（2026-11-23，结论）

用 `jcmd Thread.print` 在视距测试期间每 3 秒采样服务器主线程（21000,21000，开启构建，卡顿约 14 秒），并用 `/maxy gen timing` 读取统计：

- 主线程最多的时间花在 `SectionRuntime.farSurfaceRange` → `ensureFreshColumnMetadata` → `ColumnMetadata.generate` 上。远圈的每个新列要在主线程上生成列元数据（`FRESH_METADATA_PER_TICK = 2`，即每 tick 最多 2 列）。采样中 7 个样本里有 4 个在这里。
- 这些样本里有 4 个停在 `StructureManager.startsForStructure` → `ServerChunkCache.getChunk` 的阻塞等待上：Beardifier 需要邻近区块的结构起点，邻近区块在别的线程生成，主线程阻塞等待。
- 统计：`COLUMN_METADATA` 1254 次，平均墙钟 207.7 ms，但 CPU 只有 47.4 ms，说明大部分时间是等待。`-> structure_refs` 阶段的托管等待平均 16307 ms。

结论：卡顿主要是“远圈列元数据在主线程上同步生成，并阻塞等待邻近区块”，不是噪声计算本身。开启和关闭惰性槽位都有，所以不是惰性槽位引入的。

可选修法（都会改变远圈的加载策略，需要确认）：
1. 只在邻近区块已达到 `STRUCTURE_STARTS` 时才生成列元数据（非阻塞检查），否则延后；同时要为缺失的邻近区块申请加载，否则远圈边缘可能永远等不到。
2. 把 `FRESH_METADATA_PER_TICK` 从 2 降到 1，并给列元数据生成加时间预算。这只能减轻每 tick 的负担，无法消除单列的长时间阻塞。
3. 把列元数据生成挪到后台线程：需要区域范围的 `StructureManager` 和已生成的区域，改动最大。

### G2 修改记录（2026-11-23，未解决）

已做：
- `ensureFreshColumnMetadata` 在生成列元数据前，先检查列的结构邻域（`VanillaSectionStructureIndex.fromColumn`，不加载区块）；未就绪则延后。
- 先用确定性的结构放置检查（`StructurePlacement.isStructureChunk`，不加载区块）：邻域里没有可能的结构起点时，跳过邻域等待。
- 视距测试的起点改为非阻塞（`getChunkNow`）。

结果：
- GameTest 163/163，单元测试 207/207。
- 视距测试仍然 PASS，但在视距开始时仍然有单次 13–21 秒的 “Can't keep up”（三次运行：14.7、13.4、21.2 秒），没有明显改善。

复现时的主线程采样（16 次，每 3 秒）显示的不是单一阻塞点，而是多处主线程工作交替出现：
- `requestStructureColumn` → `ServerChunkCache.getChunkFuture`（邻近结构列的请求）。
- 列元数据：噪声计算、NBT 编码、`ColumnMetadataStore.get`（磁盘读取）。
- `ChunkMap.processUnloads` 与 `ServerEntity.sendChanges`。

结论：卡顿是多条路径的主线程 CPU 叠加，不是单个阻塞调用。要降低它，需要把列元数据的编码和持久化移出主线程，并给卸载处理加预算。这需要另行设计，不能只靠一处修改解决。

### 统一元数据路径（2026-11-23）

已做：
- 新增 `IndexStructureManager`：一个 `StructureManager` 子类，起点来自列的结构索引（`VanillaSectionStructureIndex`），不加载区块。原版 Beardifier 不改，直接用它。
- `SectionRuntime.requestColumnMetadata(列)` 是唯一的生成入口：在后台线程用 `ColumnMetadata.generate(…, 索引管理器)` 生成，服务器线程只发布结果（内存 + 异步保存）。没有结构起点的列跳过索引，直接用空管理器。
- 所有调用点改用这个入口：远圈的 `ensureFreshColumnMetadata`、区段访问请求（`requestGeneratedAccess`，用 `thenComposeAsync` 延后）、列加载时的元数据补生成、原版区块噪声步骤（`ChunkStatusTasksMixin` → `prepareColumnMetadataForGeneration`，不再传区域管理器）。
- 删除同步的 `initializeColumnMetadata` 与静态的 `ensureColumnMetadataForGeneration`。GameTest 固定装置保留同步路径（`initializeColumnMetadataSyncForTests`）。

验证：
- GameTest 163/163，单元测试 207/207。
- `maxy metacheck x z n`（新增的开发命令）：比较原版结构管理器与索引管理器生成的列元数据。近村庄的 4×4 列（-13,25）：0 处不一致；作为对照，不给起点时有 10/16 列不同，说明比较是有区分度的。远处 3×3 列：0 处不一致。
- compat 探针（litho/tb/ru/yung 之前已通过，本次在统一路径下复测 litho）：0 方块、0 群系不一致。
- 视距测试（27000、33000 等）仍然 PASS，但卡顿仍在：单次 5–21 秒。

结论：元数据生成现在完全在工作线程上，正确性验证通过；但卡顿没有消失，说明主线程上还有其他负担（区块卸载处理、结构邻域请求、实体同步等，见前面的采样）。卡顿需要分别处理，不能只靠元数据。

### G2 根因（2026-11-24，JFR 与线程分析）

- 服务器线程的 JFR 记录（约 800 秒，视距测试）：服务器线程在 `ServerChunkCache$MainThreadExecutor.managedBlock` 中停放约 16.5 秒，全部来自 `SectionRuntime.requestStructureColumn` → `ServerChunkCache.getChunkFuture(..., requireChunk = true)`。这个调用在主线程上 `managedBlock` 等待邻近结构列到达 `STRUCTURE_REFERENCES`，正是卡顿的直接原因。原来注释写的“不阻塞”是错的。
- 此外，DistanceManager 的票据数量很大：一个玩家约 1300–1500 张票（每列一张 START 票，加上结构邻域票）。`purgeStaleTickets` 每 tick 遍历全部票据，占服务器线程 CPU 约 22%；原版每个玩家只有一张票。这是“比原版负载小却卡”的原因之一，尚未处理。
- 视距测试的探针原先每 tick 遍历全部持有者，本身就加重主线程负担；已改为每 10 tick 一次（`PROBE_TICKS`）。

已做的改动：
- `requestStructureColumn` 的票据在请求完成前不再释放（原先失败的请求也会释放票据，导致列永远不生成）。
- 元数据与结构列的回调改由服务器任务队列执行（`level.getServer()`），而不是 MaxY 自己的完成队列；否则主线程阻塞在原版 `managedBlock` 时，回调无法执行，形成死锁。
- 尝试把 `requireChunk` 改为 `false`（非阻塞）：卡顿最短只有 2.5 秒，但视距测试在 SETTLE 阶段失败（外圈持有者长期不加载，`outer holders not loaded 632/1434`），且另一次卡顿达 23 秒。**已恢复为 `true`**，当前代码是阻塞版本，GameTest 163/163 通过，视距测试 PASS，但仍有约 14 秒的卡顿。

尚未解决：
- 非阻塞请求为什么不让外圈完成加载（推测：`getChunkFuture(false)` 的完成条件与票据驱动的生成之间存在缺口）。
- 票据数量过大（每列一张票），需要改为接近原版的票据模型。

### 非阻塞请求修复（2026-11-24）

根因（JFR 归因）：`ServerChunkCache.getChunkFuture` 在主线程上**无论 `requireChunk` 为何值都会** `managedBlock(future::isDone)`。之前把 `requireChunk` 改成 `false` 并没有去掉阻塞，所以卡顿仍然存在（JFR 中 `requestStructureColumn → getChunkFuture → managedBlock` 仍占 19.7 秒）。

修复：`requestStructureColumn` 不再调用 `getChunkFuture`，改为：
- 通过 `cache.chunkMap.getVisibleChunkIfPresent` 取得持有者；没有持有者时，票据会创建它，由 `pumpStructureColumns`（每 10 tick）重试。
- 有持有者时调用 `holder.scheduleChunkGenerationTask(STRUCTURE_REFERENCES, chunkMap)`，这是非阻塞的。
- 结果未完成时保留票据，并由 `pumpStructureColumns` 重新请求（之前的死锁原因：请求结束后没有人唤醒被延后的区段）。

验证：
- GameTest 163/163，单元测试 207/207。
- 视距测试（单人）：三次 PASS，其中一次零卡顿（之前 14–23 秒）。
- 视距测试（三人，间距 32）：PASS，零卡顿。
- compat 探针（litho，开启）：0 方块、0 群系不一致。

仍未解决：
- 票据数量（每列一张 START 票，单人约 600–1500 张），`purgeStaleTickets` 每 tick 遍历全部票据，仍是主线程的主要开销之一。这需要改为接近原版的票据模型，另行设计。（START 票已于 2026-11-24 移除，见“视距上限裁剪”一节）
- 测试中发现过服务器残留进程导致的端口冲突和日志膨胀（开发脚本问题，不是游戏问题）。

### 视距上限裁剪（2026-11-24）

规则（按原版逻辑）：裁剪上限 = 玩家的原版视距 `viewRadius` = clamp(玩家请求的视距, 2, 服务端 `view-distance`)。多人时即服务端 `view-distance` 的截断；单人时服务端视距取 `IntegratedServerViewRingMixin` 给出的三圈最大值，因此不裁剪。每个圈保持自己的大小，超出上限的部分直接裁掉：
- `ViewRings.of(视距, 外圈, 远圈, 模拟, 上限)`：内圈 = min(视距, 上限)，外圈 = min(max(内圈, 请求), 上限)，远圈 = min(max(外圈, 请求), 上限)。
- 例：远圈 31、外圈 16、内圈 5、服务器 10 → 远圈 10、外圈 10、内圈 5。
- 被裁空的圈（外圈 = 内圈）没有持有者；视图测试按此检查。

验证：
- 单元测试 210/210（新增上限裁剪的三个用例）。
- GameTest 163/163。
- 圈层发送测试（`/maxy viewrings <x> <z> <inner> <outer> <far>`，2026-11-24，srv-litho，列窗口关闭，服务端视距 12）：内 6、外 10、远 12（不裁剪）：内圈 2197/2197、外圈 5741/5741、远圈 184/184，离开后持有者清零，PASS。内 6、外 10、远 16（服务端 12 裁到 12）：结果相同，PASS。
- 同样两组在列窗口开启的 srv-view（视距 12）上：不裁剪 内 2197/2197、外 5537/5537、远 294/294，PASS；裁到 12 内 2197/2197、外 5678/5678、远 264/264，PASS。外圈和远圈在没有 START 票时，窗口开启与关闭下都能加载。
- 三人（间距 8，请求视距 10，服务端 6）：PASS，共享 2197，不一致 0，全部离开后清零。
- 票据数量（2026-11-24，`srv-view`，视距 6，假玩家 `fakeview hold` 停留 150 s，`/maxy tickets`）：当前构建 positions 170、total 394（player 169、start 1、unknown 224）；HEAD 构建 positions 962、total 1276（player 169、start 962、unknown 145）。START 保留票从 962 降到 1（只剩出生点）。unknown 比 HEAD 多 79，多半是未提交的结构邻居票，尚未细分。
- 视图测试（服务器上限 6）：请求视距 10 → PASS（外圈、远圈被裁空，没有持有者）；请求视距 4 → PASS。
- 冷启动后的第一次视图测试仍有约 30 秒的卡顿（第一个 tick 的 `addNewPlayer` 前后），第二次没有卡顿。这一点尚未查清。
- **已修复（2026-11-24）：全新主世界启动挂起。** 原因：`prepareColumnMetadataForGeneration` 与列元数据/结构邻居请求的完成回调投递到服务端自己的队列（`MinecraftServer.execute`），该队列只在 tick 中执行；出生点搜索在第一个 tick 之前、主线程在 `managedBlock` 中等待区块，因此完成回调永远不执行。另外，邻居结构请求的票据要由距离管理器在等待期间处理，只重试一次不够。修复：这些回调改投到区块缓存的主线程执行器（`ServerChunkCache.mainThreadProcessor`，经反射取得，`managedBlock` 会执行它）；等待期间的请求由 `pumpColumnRequests` 启动，并在 20 ms 后经同一执行器重试，直到没有等待。验证：全新空世界（视距 12）`Done (6.744s)`；HEAD 对照同样正常；单元测试 210/210；GameTest 163/163；列窗口开启的 srv-view 上 `viewrings` 两组仍 PASS（结果与修复前相同）。

已移除（2026-11-24）：每列的 START 保留票（`viewColumnRefs`）及其引用计数、共享记录中的列计数。圈层不超过玩家的原版视距，列由原版的玩家视图票覆盖，因此不再需要额外的票。

### 跨区段写入持久化（2026-11-24）

问题：远圈加载时，相邻区段只生成到 CARVERS（依赖约束仍然生效，调度器会创建 3x3x3 的 CARVERS 依赖任务）。特征写入这些相邻区段时，`VanillaSectionFeatureRegion.setBlock` 一律进入 `VanillaSectionDeferredWriteBus`，只有目标区段执行 FEATURES 时才 drain。远圈加载不会让空中、地下的相邻区段执行 FEATURES，所以这些写入不会被应用；卸载列时 `discardColumn` 又把它们丢弃。结果：树冠、巨树和黑曜石柱被截断，靠近后也无法恢复。

改动：
- `VanillaSectionDeferredWriteBus` 增加 `snapshot()`、`restore()` 和 `version()`：待定写入、晚到写入和已完成区段可以导出与恢复。
- 新增 `PendingWriteData`（`SavedData`，文件 `maxy_deferred_writes.dat`）：保存时写入当前状态，加载时恢复；`SectionRuntime` 在构造时绑定，状态变化时标记为脏。
- 列卸载与取消生成不再丢弃待定、晚到写入（重建 `discardSection` 仍然丢弃，那是有意的）。
- GameTest：`chunkUnloadDuringPendingRealGenerationCancelsAndClearsPartialState`、`chunkUnloadDuringLightPendingClearsLifecycleWindowAndLateWrites` 改为断言写入被保留并在卸载后清理；新增 `pendingWriteSurvivesSaveAndLoad`（存档往返）。

验证：单元测试 210/210；GameTest 164/164；视图测试（srv-view，列窗口开启，视距 6 与 12 的两组）结果与改动前相同；保存后 `world/data/maxy_deferred_writes.dat` 已生成，服务器日志无异常。

未做：
- 按原版方式直接写入相邻区段的 CARVERS 快照（需要处理并发：相邻区段的 FEATURES 可能正在 worker 线程执行）。当前是保存待定写入，在目标区段 FEATURES 或加载时应用，最终方块与顺序一致，但目标区段未生成时不会立即可见。
- `pendingWorldWrites`（传送门、命令等世界写入）仍是内存中的，没有持久化。
- 需要在游戏内确认：远圈树冠、巨树、黑曜石柱是否完整。

### 集成服务器保存卡死（2026-11-24，待游戏内复测）

现象：单人游戏中“保存并退出”后停在保存界面，等待 7 分钟以上，只能强制结束进程；游戏内新生成的世界也无法保存。

线程转储（卡住时，`C:/Users/User/Desktop/hang-jstack.txt`）：服务器线程为 RUNNABLE，位于 `MinecraftServer.stopServer` → `ServerChunkCache.tick` → `ChunkMap.processUnloads`，转储中没有任何 MaxY 帧。原版 `stopServer` 循环到 `ChunkMap.hasWork()` 为假才结束；`hasWork()` 在存在票据、排队的区块任务或待卸载项时为真。

原因（代码推断，尚未在游戏内复现）：本次会话新增的列请求重试（`scheduleColumnRetry` / `pumpColumnRequests`）在停服期间仍然运行。结构邻居票据没有加载成功时会一直保留，重试又会重新申请，于是票据一直存在，停服循环无法结束。元数据等待也会挂住依赖它的区块任务，同样使 `hasWork()` 为真。

修复：`SectionRuntime.close()` 先置 `closing`，`abandonColumnRequests()` 释放结构票据、清空元数据等待，并让仍在等待的元数据请求以异常完成；`closing` 后不再重新调度重试。

验证：单元测试 210/210；GameTest 164/164。尚未在单人游戏中复测。

### 垂直区段边界的截断：重建时的抑制（2026-11-24，待游戏内复测）

现象：只有跨垂直区段边界的特征被截断（水平跨区块正常）；对被截断的区段执行 rebuild 后仍然截断。

原因（代码）：`VanillaSectionDeferredWriteBus.publishInternal` 在某列存在重建目标时，丢弃写入该列其他区段的所有写入（`rebuildSuppressedWrites`）。被重建区段生成 FEATURES 时产生的树冠、柱顶写入的正是同一列的上方区段，因此被丢弃。`rebuildSection` 还调用 `discardSection`，丢掉其他区段已经写入它的待定与晚到写入（如下方区段树干的树冠）。水平相邻区块属于另一列，不受抑制，所以正常。

修复：去掉列级抑制；重建改为 `reopenSection`，保留写入该区段的待定与晚到写入（晚到写入转为待定），并清除已完成标记，由重新生成的 FEATURES 应用。

验证：单元测试 210/210；GameTest 165/165（`rebuildDoesNotSuppressWritesIntoOtherSectionsOfItsColumn` 为新增；`SectionRuntimeGenerationActivationGameTests` 的重建用例改为断言写入被保留）。尚未在游戏内复测。

### 第二轮（2026-11-24）：保存卡死的根因更正，停服入口，tick 分相位计时

上一节对保存卡死的判断有误：`SectionRuntime.close()` 在 `MinecraftServer.stopServer` 的 `while (chunkMap.hasWork())` 循环之后才被关卡卸载时调用，循环期间 `closing` 仍是 false，列重试照常运行。

日志证据（`run/logs/latest.log` 与 `debug.log`，19:16 的测试）：`Stopping server`（19:16:30.329）→ `Saving worlds`（19:16:30.330）之后日志不再前进。`Saving chunks for level` 只在循环结束后的 `saveAllChunks` 里输出，所以卡在循环内。

根因（代码）：循环期间仍处于 NOISE 步骤的区块调用 `SectionRuntime.prepareColumnMetadataForGeneration`，新的列元数据请求依赖的结构邻居票据已被 `removeTicketsOnClosing` 移除，永远解析不完；`ChunkMap.hasWork()` 一直为真。

修复：
- `MinecraftServerMixin` 在 `stopServer` 入口调用 `SectionRuntime.beginShutdown()`：所有运行时立即进入 closing，释放结构票据，让等待中的元数据请求异常完成。
- closing 期间，`requestColumnMetadata`（已有元数据的列仍直接返回）、`requestStructureColumn` 和 `prepareColumnMetadataForGeneration` 快速失败，不再创建等待。
- 副作用：停服时仍在 NOISE 步骤的区块会失败，不会被保存。这是预期行为。

验证：单元测试 210/210；GameTest 165/165（2026-11-24 19:40）。之前的专用服务端保存与停服测试没有复现这个问题，所以只能在单人游戏中复测“保存并退出”。

### tick 分相位计时（诊断）

`SectionRuntime.tick()` 把每个阶段的耗时记入 `TICK_PHASES`（views、purgeAndRunUpdates、generation、materialize、changedApply、visibility、admit、unloads、flush）。开启 `maxy.benchmark.instrument`（movement benchmark 的运行配置已设置）后，每 100 tick 输出一行 `[MaxYBenchmark] tickPhases ...`，单位为每 tick 的平均毫秒。用于回答“慢 tick 慢在哪一段”。

### 系统性审计：用户列出的五项

1. 生成慢（<1 section/s）：未定位。外圈与远圈的生成由 `refreshVisibility` 的可见性搜索决定（`admitViewGeneration` 的输入）。搜索在 `visibilityDirty` 为真时每 tick 重跑，而 `visibilityDirty` 在任意区段层级变化时被置位（`SectionRuntime` 的 `visibilityDirty = true`），生成期间几乎每 tick 都会重跑。
   - 纯计算基准（`VisibilityOrder.depths`，全部区段已生成且开放，不含真实 `openFaces` 的开销）：半径 10 为 2 ms，16 为 6 ms，24 为 16 ms，32 为 36 ms。
   - 需要用 `tickPhases` 在游戏内确认 `visibility` 一段的真实耗时。
2. 客户端与服务端卡顿：日志中 “Can't keep up” 落后最多 217 tick（约 10.9 s），19:11–19:15 持续出现。候选原因是主线程上 O(外圈体积) 的可见性搜索；客户端的规律性卡顿未分析。
3. 三圈加载与卸载：内圈由 `updateView` 每 tick 更新，外圈由 `refreshVisibility`（5 tick 一次，或层级变化后的下一 tick），远圈由 `FarRingSections`（5 tick 一次），另外还有原版视距票据。四套更新器的节奏互不相同，这正是补丁式结构。未定位具体的卸载路径。
4. 保存卡死：见上，已修复，待单人游戏复测。
5. 测试管线：现有单元测试与 GameTest 检查的是某一时刻的状态（holder 数量、单次 `updateView` 之后），没有测量 tick 时长、持续飞行、停服耗时，也没有覆盖“停服循环期间仍有新请求”这种时序问题。
e. 雾：按要求未改动。

未完成：
- 三圈统一为单一权威更新器（设计级改动，待决定）。
- 可见性搜索的增量化或降频（会改变外圈与远圈的推进节奏，需要先用 `tickPhases` 数据确认）。
- 游戏内复测：保存并退出是否完成；`tickPhases` 中哪一段占用最多。
