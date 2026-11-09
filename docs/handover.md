# MaxY 交接文档

> **非规范/派生状态，目标以 `docs/design.md` 与 `docs/readme.txt` 为准。** 本文只描述当前实现与测试证据，不构成设计目标或设计验收。

**最终状态（2026-11-08，取代下文旧 current-state 段落）**：D4/P1-P2 功能实现已完成并获准纳入主线；最终独立审计 **PASS WITH RISKS**，剩余风险不阻塞 D4 关闭。架构为 `SectionMap` 唯一 holder 表、`SectionDistanceManager` 紧凑 `levels` + BFS 至 `FULL_SECTION_LEVEL`、level 34..44 无 holder 行；source loss demote/dematerialize/recycle；view/entity/block simulation 分层 `33/31/32`；ACCESS 为 100 tick bounded lease。验证：115/115 单元测试、70/70 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0、`verifyProblems=0`、`restoreDrift=0`。`ChunkHolderMixin` 将增量 light packet 发给所有 tracking 玩家，目标 `(54,-29,46)` client/server sky 均为 `0`。Sodium/Iris 已通过用户游戏内初步验收；不声称 P4 standalone section-absent 渲染完成。H3 最新：view18 static p50 9.320 / p95 15.567 / p99 21.590ms；horizontal p50 22.878 / p95 53.720 / p99 64.379ms；vertical p50 36.225 / p95 88.083 / p99 146.002ms；H3b vertical 尾延迟为已接受残余，P3/P4 仍冻结/延后。下文 2026-11-07 及更早段落保留为历史。

最后更新：2026-11-08

当前分支：`d4-unified-holder`，从 `1aea640 Archive: D3 masked chunk sync` 开始。D4/P1-P2 已关闭并按当前范围纳入主线；提交后的实际 mainline HEAD 以 Git 记录为准。旧的 `1aea640` 仅为基线提交。

**历史状态（2026-11-07，已被上方最终状态取代）/ sparse source-row addendum**：D4/P1-P2 已采用稀疏 source-row holder（未提交），实现记录见 `docs/d4-implementation-record.md`。`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；level 34..44 不创建 holder 行；source ticket 消失后 demote/dematerialize 并回收；存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。最终独立审计 `docs/d4-audit-report.md` 为 **PASS WITH RISKS**：functional D4/P1-P2 sparse source-row contract 通过，独立证据 115/115 单元测试、66/66 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0 warnings=1、`verifyProblems=0`。Freecam 为纯客户端功能；严格 autotest 在偏移 -4/+4/+6/+8/+12 无服务端 holder/ticket/materialization，-3..+3 loaded/active。idle `viewDistance=3` 稳定后 p50 2.758ms / p95 4.102ms / p99 5.756ms，rested holders=343/storeSections=343；同场景 vanilla-like 对照 p50 5.4–7.3ms / p99 7.9–11.5ms。历史证据：审计时 113/65（修复前）、D4 前 106/63。剩余风险包括 Sodium/Iris 运行时、P3/P4、view-movement/larger-distance/write-heavy 性能、block-entity/inventory persistence、same-tick chunk churn、`Can't keep up!` 警告、`computedPositions` 簿记、`docs/design.md` 13/14 过期（D4 范围外）、残留 `processUnloads` 重入、pinned-row 扫描成本和部分覆盖缺口。**D4 不是最终完成**：Sodium/Iris 运行时、P3、P4 仍未完成；P3 仍冻结，不得声明 design 12 完成。

D4 设计见 `docs/design.md` 4.3/4.4 和 `docs/d4-section-holder-table.md`：`SectionMap` 只保存 source holder 行；传播位置只记录在 `SectionDistanceManager` 的紧凑 `levels` 表，BFS 在 `FULL_SECTION_LEVEL` 停止；level 34..44 没有 holder 行；只有 level <= `FULL_SECTION_LEVEL`（33）且 column 已加载的 source section 才物化；source ticket 消失后 holder demote/dematerialize 并进入 pending unload；ACCESS 是 100 tick 有界 lease。失败的 D4 holder-ring 候选已独立归档于 `ac3ed20 Archive: D4 failed holder-ring candidate`（分支 `archive/d4-failed-candidate`）。

环境：NeoForge 21.1.265 / Minecraft 1.21.1 / Java 21 / Gradle 9.2.1

## 1. 当前进度

### D4 已实现；最终独立审计 PASS WITH RISKS

- P0：`SectionStatus`/`FullSectionStatus`/`SectionLevel`/`SectionPosKey` 契约，且与 vanilla `ChunkLevel`/`ChunkStatus`/`SectionPos` 对照通过。
- 1024 高度维度 `maxy:maxy_tall`：minY=-64、height=1024，服务端实际加载验证通过。
- D4/P1-P2 holder/level：已实现并关闭稀疏 source-row holder；`SectionMap` 是唯一 holder 表，`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止，只有 source 位置创建 holder 行；`updatingSections`/`visibleSections`/`pendingUnloads` 三套 holder 索引已移除。`SectionRuntime.activeCounts`/`activeByChunk` 是增量派生缓存。
- 物化/回收：level 34..44 不创建 holder 行；level <= 33 且 column 已加载的 source section 才物化；source ticket 消失后 demote 到 `MAX_LEVEL + 1`、dematerialize 为空壳并回收；存在引用/生成 future 时保留行。存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。
- ACCESS：`SectionTicketType.ACCESS` 当前为 100 tick 有界 lease，真实 block/fluid/BE/biome/write 访问刷新。
- D4 审计跟进：sparse re-audit 已修复 source-loss holder 泄漏（无 source 的 holder demote/dematerialize/pending）、freecam 断言漏洞和 dirty-write 标记；B1 重提取、pending unload 重检、changed-set drain、物化 level guard 和 ACCESS 测试补强均通过。最终独立审计为 PASS WITH RISKS；functional D4/P1-P2 sparse contract 通过，D4 已关闭。
- section 激活范围直接使用玩家有效 chunk view distance（`requestedViewDistance` 与 server `view-distance` 的较小值），没有自定义范围配置。
- 垂直范围由同一视距派生，并限制为 `max(0, (sectionsCount - 2) / 2)`；任一 column active section 数硬上限为 `sectionsCount - 1`，多视图/forced chunk 超限进入 pending，容量释放后自动补位。
- P2 覆盖层：方块、方块实体、实体、计划刻、流体刻、光照的 section 级物化/反物化；`SectionTicks`/`SectionEntityBridge` 仍部分依赖 column 容器/管理器。
- 独立 section 存档：每个 `SectionPos` 一个 gzip NBT 文件，保存方块/群系、BE、实体、tick、light、postprocessing、attachments；保存/卸载前不再整列 `restoreAllSections`。
- `ColumnStore` 只读包装 vanilla column 的 heightmap/structure/biomes/attachments。
- 当前工作区未发现 `DormantSectionHolder`/read-through 符号；未物化 section 访问走 `SectionMap.ensureSection`/load-on-access。
- `getSections()` 按 design 10.2 固定返回原版世界范围的 dense 数组（长度 `level.getSectionsCount()`），未加载位置用空 `LevelChunkSection` 占位，不触发整列物化；`/maxy sections` 只保留 status|dump|verify。
- 客户端：air proxy（未加载 section 为空 `LevelChunkSection` 占位）、F6 freecam、section 边界调试渲染、F3 HUD；这是 design 9.1 的 Sodium/Iris 兼容路径，standalone 稀疏渲染尚未实现。
- 网络：最小 section 方块/方块实体更新包；初始区块包直接读取 dense section 数组，不触发物化。
- 工具：`/maxy selftest`、`/maxy persisttest`、`/maxy loadtest`、`/maxy benchmark`、`/maxy sections status|dump|verify`、`/maxy save`、`/maxy dim`。
- Ensemble 脚本：`scripts/ensemble-test.ps1`（L0-L2 自动化；L3/L4 手动步骤）。

### D4 已关闭的已知残余 / 风险

- **D4 已关闭**：最终独立审计为 PASS WITH RISKS，functional sparse source-row 合同通过；剩余风险不阻塞 D4 关闭。当前证据已是 115/115 单元测试、70/70 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0。
- **性能残余**：H3a view18 static 已接近 vanilla；H3b vertical 的尾延迟仍受整 chunk-with-light 包和 store save 影响，已接受为 D4 关闭残余；H3 性能任务本身仍未关闭。
- `SectionEntityBridge`、`SectionTicks`、`ServerLevelMixin` 仍部分依赖 column 容器/管理器，section 级实体/BE/tick/light 生命周期未完全由 `SectionHolder`/`FullSectionStatus` 驱动。
- 光照已闭合当前可见缺口：network queue additive、sky-light drain/retry、packet gate 和 `ChunkHolderMixin` 全 tracking recipient 已落地；更广的 light 边界场景仍按后续风险跟踪。
- 客户端已通过 Sodium/Iris 游戏内初步验收；design 9.2 standalone section-first、P4 完整缓存/渲染和 air proxy 之外的 section-absent 渲染仍未完成。
- P3：真正的 section 级 3D 生成管线（`SectionStep`/`SectionPyramid`/`SectionGenerationTask`，section 级 noise/surface/carvers/features/light/spawn/full），生成顺序确定性、同 seed 地形对照。P3 仍冻结，P1/P2 门禁通过前不开始。
- 旧世界/旧 section 格式迁移；计划刻 `pendingTicks`、light 异步线程、载具/乘客等边缘场景仍未完全覆盖。
- 服务端边界：跨 section 的 neighbor/shape update 时序、light 物化后同 tick 可见性、heightmap section 级重建仍待完善。


## 2. 关键架构（D4 已关闭并纳入主线；最终审计 PASS WITH RISKS）

```text
ServerLevel
 ├─ SectionRuntime                 每个维度一个聚合根；activeCounts/activeByChunk 是增量派生缓存
 │   ├─ SectionMap                 唯一 SectionHolder 表（仅 source 行）+ pendingUnloads/changed
 │   ├─ SectionDistanceManager     ticket source + 紧凑 levels 表 + 3D 26 邻域 BFS（止于 FULL）
 │   ├─ SectionTrackingView        玩家/forced chunk 的 3D 视图
 │   ├─ SectionStore               SectionData 稀疏内存 + 独立文件存储
 │   └─ ColumnStore                column 元数据只读视图
 ├─ SectionEntityBridge            section 实体提取/恢复/可见性；仍部分依赖 column 管理器
 ├─ SectionTicks                   block/fluid tick 采集/恢复；仍部分依赖 column 容器
 └─ SectionNetwork                 section 更新包
```

目标架构见 `docs/design.md` 4.1/4.2/4.3/4.4、7.1、9、10.2；D4 holder/level 结构以 4.4 和 `docs/d4-section-holder-table.md` 为准（稀疏 source-row，传播 level 只存紧凑 `levels` 表）。最终独立审计见 `docs/d4-audit-report.md`（PASS WITH RISKS；H3a/H3b view18 性能证据已补齐），实现记录见 `docs/d4-implementation-record.md`。

### 主要包与文件

- `com.maxy.section`
  - `SectionRuntime`：生命周期、视图、物化/反物化、BE 物化重入 guard、存档接入、命令统计；`activeCounts`/`activeByChunk` 是增量派生缓存。
  - `SectionStatus`/`FullSectionStatus`/`SectionLevel`/`SectionPosKey`/`SectionResult`。
  - `SectionHolder`/`SectionMap`/`SectionDistanceManager`/`SectionTrackingView`：D4 稀疏 source-row holder；`SectionMap` 是唯一 holder 表，`SectionDistanceManager` 保留紧凑 `levels` 表。
  - `SectionEntityBridge`、`SectionTicks`、`ColumnFacade`、`VanillaSectionAccess`。
  - 当前工作区未发现 `DormantSectionHolder`/read-through 符号。
- `com.maxy.section.store`
  - `SectionData`：section 数据模型。
  - `SectionSerializer`：NBT 序列化（`maxy_format=1`）。
  - `SectionStorage`：每 section 独立 gzip NBT 文件。
  - `SectionStore`：稀疏内存 + dirty + load/save/flush + 缺失文件负缓存。
  - `ColumnStore`：column 元数据只读包装。
- `com.maxy.network`
  - `SectionUpdatePayload`、`SectionNetwork`。
- `com.maxy.client`
  - `FreeCamera`、`MaxYClientEvents`、`SectionDebugRenderer`、`SectionClientHandler`（air proxy）。
- `com.maxy.selftest`
  - `MaxYSelfTest`：`/maxy selftest`。
  - `MaxYPersistTest`：`/maxy persisttest setup|check|clear`。
  - `MaxYEntityLoadTest`：`/maxy loadtest`。
- `com.maxy.gametest`
  - `MaxYGameTests`、`SectionStorageGameTests`、`SectionPersistenceGameTests`、`SectionEntityGameTests`、`SectionLoadOnAccessGameTests`。
- Mixin：
  - `ChunkAccessAccessor`、`ChunkAccessMixin`、`ChunkMapMixin`、`LevelChunkMixin`、
    `LevelChunkBlockAccessMixin`、`ServerLevelAccessor`、`ServerLevelMixin`、
    `PersistentEntitySectionManagerAccess`、`ThreadedLevelLightEngineMixin`、
    `ClientboundLevelChunkPacketDataMixin`、`client.CameraMixin`、`client.MouseHandlerMixin`、
    `MinecraftServerMixin`。
- 文档：
  - `docs/design.md`：唯一目标约束。
  - `docs/p0-p2-completion-plan.md`：覆盖层收尾、D4 与 R1-R4 拆分。
  - `docs/section-storage-format.md`：section 存档格式。
  - `docs/ensemble-test-plan.md`：L0-L5 测试矩阵。
  - `docs/acceptance-checklist.md`：玩家验收清单（覆盖层 demo）。
  - `docs/handover.md`：本文件。
- 脚本：`scripts/ensemble-test.ps1`。

## 3. Section 存档

路径：

```text
<worldRoot>/maxy_sections/<dimension namespace>/<dimension path>/<sectionX>/<sectionZ>/<sectionY>.nbt
```

格式：gzip NBT，`maxy_format=1`。字段包括：

- `status`、`last_access_tick`
- `section`：`LevelChunkSection.write` 的 byte[]（方块状态 + 群系）
- `block_entities`、`entities`
- `block_ticks`、`fluid_ticks`
- `block_light`、`sky_light`（2048 字节 DataLayer）
- `post_processing`、`post_processing_size`
- `attachments`

运行时行为：

- `materializeSection` 先查内存，未命中再 `SectionStore.load(pos)`，只读目标 section 文件；安装 section 后恢复 BE、计划刻、light、实体。
- `LevelChunk.getBlockEntity` 命中未物化 section 时先通过 `SectionMap.ensureSection` 物化；物化失败或 section 为空则返回 null，不创建新 BE。
- `SectionStore` 负缓存记录缺失 section 文件；`put`/`getOrCreate`/`save` 成功后失效，`delete` 后重新标记，`clear` 清空。
- `dematerializeSection` 采集 tick/light，迁移 BE/实体，保存 section 数据并替换空壳。
- `saveSectionsForChunk` 只处理该 chunk 的 store 条目，不把未物化 section 恢复回 `LevelChunk`。
- `onChunkUnload` 保存 + flush 后清理内存，不删除磁盘文件。
- `close`/server stop 保存 dirty section 并 flush。
- section 数据走独立 `SectionStore`；vanilla chunk 保存仍用于 column facade/兼容路径，不代表 section 生命周期已完成。

## 4. 命令

| 命令 | 权限 | 用途 |
|---|---|---|
| `/maxy selftest` | 2 | 一键自动验收：方块/BE/实体/强制加载/负载证明（覆盖层） |
| `/maxy persisttest setup\|check\|clear` | 2 | 跨重启持久化验收 |
| `/maxy loadtest [count]` | 2 | 召唤 N 个实体，对比 active / moved-out / restored 的实体数和 avgTickMs |
| `/maxy benchmark` | 2 | 输出 sectionsCount、maxPerColumn、lastTick、随机刻、guard、1024 基线 |
| `/maxy sections status` | 2 | 运行时 section 统计 |
| `/maxy sections dump` | 2 | 列出 active section（最多 100 条） |
| `/maxy sections verify` | 2 | 生命周期一致性检查（仅覆盖层） |
| `/maxy save` | 2 | `saveEverything(true,true,true)`，替代权限 4 的 `/save-all` |
| `/maxy dim` | 2 | 传送到 `maxy:maxy_tall` |

不要使用 `/save-all`：原版要求权限等级 4，测试玩家通常只有 `/maxy` 的等级 2，会显示未知命令。

## 5. 配置

文件：`run/config/maxy-common.toml`（正式实例为 `config/maxy-common.toml`）。

- `sectionLifecycleEnabled`：总开关。
- `sectionBlockMaterializationEnabled`：方块/BE section 物化。
- `sectionEntityMaterializationEnabled`：实体 section 物化。
- `sectionNetworkSyncEnabled`：section 更新包。
- `sectionTickBudgetMs`：section 生命周期每 tick 预算。
- `debugSectionBorders`：section 边界渲染。
- `debugSectionHud`：F3 section 统计。

section 加载范围不提供自定义半径配置；直接跟随玩家有效 chunk view distance。

## 6. 测试状态与入口

### 自动化

```powershell
.\gradlew.bat compileJava --console=plain
.\gradlew.bat test --console=plain
.\gradlew.bat runGameTestServer --console=plain
.\gradlew.bat build --console=plain
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ensemble-test.ps1 -SkipServer
```

当前结果（D4 已关闭并纳入主线；最终独立审计 PASS WITH RISKS）：

- 单元测试：115/115 passed（`build/test-results/test`，2026-11-07；实现记录 115/115）。
- GameTest：70/70 passed（`run/logs/gametest-current.log`，2026-11-08；实现记录 70/70）。
- 历史计数：审计时 113/65（修复前），D4 前 D3 基线 106/63。
- Ensemble L0/L1：最近一次完整记录仍是 `9f27064` 的 PASS；D3/D4 变更后未重跑完整 ensemble。
- L2 `runServer` 冒烟：需要 `run/eula.txt` 中 `eula=true`；未接受时为 SKIP。此前已单独验证 `maxy:maxy_tall` 实际加载、height=1024。

以上测试覆盖当前 D4 关闭状态。最终独立审计为 PASS WITH RISKS；性能已由 H3a/H3b view18 场景覆盖，H3b vertical 尾延迟仍作为已接受残余。Sodium/Iris 已通过用户游戏内初步验收；P3/P4 仍未完成。测试通过记录作为 D4 关闭的功能证据，不单独构成 design 12/P4 的完成声明。

### 真实客户端

```text
.\gradlew.bat runClient
```

- `/maxy selftest`：最近一次记录仍是 `9f27064` 的 26 passed / 0 failed、`load proof maxPerColumn=63/64`、无 DUMMY/ERROR；D4 后未重跑。
- D4 客户端 autotest（`scripts/client-autotest.ps1`，`viewDistance=3`）：`PASS_WITH_WARNINGS` failures=0 warnings=1（既有 rendered-section 抖动警告）、`verifyProblems=0`；freecam 严格断言在偏移 -4/+4/+6/+8/+12 无服务端 holder/ticket/materialization，-3..+3 loaded/active。
- `/maxy persisttest setup` → 重启 → `check`：最近一次记录为 PASS；石头、箱子、3 钻石、命名僵尸恢复；D3/D4 后未重跑。
- `/maxy loadtest 500`：最近一次记录为 PASS；实体数 active=500、moved-out=0、restored=500。`avgTickMs` 有波动，建议多跑几次看趋势。

### 已知测试噪声

- `avgTickMs` 受集成服务端传送、区块工作、GC 影响，不作为硬性 PASS 条件；实体数变化是确定性信号。
- 示例模型 `maxy:example_block`/`example_item` 缺失警告与 MaxY 生命周期无关。

## 7. 关键风险与后续建议

1. **D4 已关闭，design 12/P4 仍未完成**：当前实现使用稀疏 source-row holder，`SectionMap` 是唯一 holder 表，`SectionDistanceManager` 保留紧凑 `levels` 表，`activeCounts`/`activeByChunk` 是派生缓存；source-loss/freecam 断言/dirty-write 等问题已修复，最终独立审计为 PASS WITH RISKS。性能已由 H3a/H3b view18 场景覆盖，H3b vertical 尾延迟是已接受残余；Sodium/Iris 已通过游戏内初步验收，P3/P4 仍未完成。
2. **P3 生成仍是 vanilla column 生成**：P3 需要 `SectionStep`/`SectionPyramid`/`SectionGenerationTask`、3D 依赖/写半径、结构 bounding box、feature 垂直写半径。
3. **P4 客户端双模式未完成**：初始 chunk 包仍是整列结构；当前只有 design 9.1 air proxy，没有 `ClientSectionCache`、垂直 `RenderSection` 窗口、完整实体/光照 section 同步。
4. **保存路径**：section 数据已走独立 `SectionStore`，但 vanilla chunk 保存仍存在；若要求完全禁止整列 NBT，需要重写 `ChunkSerializer` 的 section 序列化路径。
5. **`getSections()` 语义**：按 design 10.2 固定返回原版 dense 数组，未物化位置是空 `LevelChunkSection` 占位，不整列物化；直接读数组的调用方需要接受空占位或走 `SectionMap` load-on-access。
6. **服务端边界**：跨 section 的 neighbor/shape update 时序、light 恢复异步队列、物化后同 tick 内 `getDataLayerData` 可能暂为 null、heightmap 仍是 column 级数据。以上需要延迟/跳过策略或 section 级重建。
7. **方块实体语义**：未物化 section 的 `getBlockEntity` 会触发 `SectionMap.ensureSection`/物化（含 BE/tick/light），调用方必须接受这次同步加载；空 section/无数据时返回 null，不会创建新 BE。
8. **边缘场景**：载具/乘客、pending ticks、light 异步线程、旧存档迁移仍未完整覆盖。
9. **Freecam**：纯客户端功能，冻结玩家且不创建服务端 holder/ticket/materialization；严格 autotest 已覆盖视图外偏移，服务器极端情况下仍可能回弹，载具/跨维度边界未完全处理。

## 8. 交接检查

- [x] 当前分支 `d4-unified-holder`，基线 `1aea640`；D4 已关闭并纳入主线。非权威文档已按最终状态对齐（`docs/design.md`、`docs/readme.txt` 未改）。
- [x] 最近记录：`build/test-results/test` 115/115 passed；`run/logs/gametest-current.log` 70/70 GameTest passed（2026-11-08）。
- [x] `docs/ensemble-test-plan.md`、`docs/acceptance-checklist.md` 可执行。
- [x] `run/`、`build/` 在 `.gitignore`，不提交测试世界/日志。
- [ ] 交接前确认没有游戏/服务端残留进程。
- [x] D4 性能已由 H3a/H3b view18 场景覆盖；H3b vertical 尾延迟作为已接受残余。Sodium/Iris 已通过游戏内初步验收；P3/P4 仍未完成，但不阻塞 D4 关闭。
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.
