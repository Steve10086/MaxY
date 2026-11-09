# MaxY P0-P2 收尾任务拆分与 Ensemble 测试计划

> **非规范/派生状态，目标以 `docs/design.md` 与 `docs/readme.txt` 为准。** 本文只记录任务拆分和当前证据，不构成设计目标或设计验收。

**最终状态（2026-11-08，取代下文旧 current-state 段落）**：P0-P2 与 D4/P1-P2 均已完成并按当前范围关闭；最终独立审计 **PASS WITH RISKS**，剩余风险不阻塞 D4 关闭。当前架构：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表，BFS 止于 `FULL_SECTION_LEVEL`，level 34..44 无 holder 行；source loss demote/dematerialize/recycle；view/entity/block simulation 为 `33/31/32`，simulation radius 与 view radius 取交集；ACCESS 为 100 tick bounded lease。证据：115/115 单元测试、70/70 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0、`verifyProblems=0`、`restoreDrift=0`；`ChunkHolderMixin` 将增量 light packet 发给所有 tracking 玩家，目标 `(54,-29,46)` client/server sky 均为 `0`。Sodium/Iris 已通过用户游戏内初步验收，不声称 P4 standalone 已完成。H3 最新：view18 static p50 9.320 / p95 15.567 / p99 21.590ms；horizontal p50 22.878 / p95 53.720 / p99 64.379ms；vertical p50 36.225 / p95 88.083 / p99 146.002ms；H3b vertical 尾延迟为已接受残余，P3/P4 仍冻结/延后。下文旧段落保留为历史。

基线：`d4-unified-holder` 分支从 `1aea640 Archive: D3 masked chunk sync` 开始，D4 实现位于当前未提交工作区。`docs/design.md` 4.3 已选定严格原版结构（方案 A），4.4 规定 D4 稀疏 source-row 结构；失败候选已归档于 `ac3ed20`（分支 `archive/d4-failed-candidate`）。D4/P1-P2 稀疏 source-row 实现已完成（见 `docs/d4-implementation-record.md`）；最终独立审计 `docs/d4-audit-report.md` 为 **PASS WITH RISKS**：functional D4/P1-P2 sparse source-row 合同通过，独立证据 115/115 单元测试、66/66 GameTest。历史证据：审计时 113/65（修复前）、D4 前 106/63。
**2026-11-07 sparse source-row addendum（取代旧 unified/full-ring 与“性能未测量”表述）**：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；level 34..44 不创建 holder 行；source ticket 消失后 demote/dematerialize 并回收；存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。Freecam 为纯客户端功能；严格 autotest 在偏移 -4/+4/+6/+8/+12 无服务端 holder/ticket/materialization，-3..+3 loaded/active；客户端 autotest `PASS_WITH_WARNINGS` failures=0 warnings=1、`verifyProblems=0`；idle `viewDistance=3` 稳定后 p50 2.758ms / p95 4.102ms / p99 5.756ms，rested holders=343/storeSections=343。剩余风险包括 Sodium/Iris 运行时、P3/P4、view-movement/larger-distance/write-heavy 性能、block-entity/inventory persistence、same-tick chunk churn、`Can't keep up!` 警告、`computedPositions` 簿记、`design.md` 13/14 过期（D4 范围外）、残留 `processUnloads` 重入、pinned-row 扫描成本和覆盖缺口。因此 P0-P2/D4 不能声明为最终完成。本文不含 P3 3D 生成和 P4 完整客户端 section 缓存/垂直渲染的完成声明；P3 仍冻结。

## 1. 当前缺口

### P0

- 契约、1024 维度、freecam、调试渲染、基础计时已完成。
- 已补：1024 benchmark 基线输出、`getSections()` dense 占位回归、ensemble 自动化入口。
- 仍属覆盖层验收，不代表 design 12 完整验收。

### P1

- `SectionHolder`/`SectionMap`/`SectionDistanceManager`/`SectionTrackingView` 的 D4 稀疏 source-row 结构已实现；`SectionMap` 是唯一 holder 表，`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；`SectionRuntime.activeCounts`/`activeByChunk` 是增量派生缓存。
- section ticket/active 生命周期、强制加载、视图范围（chunk view distance）已在覆盖层工作；存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。
- **最终审计 PASS WITH RISKS**：按 design 4.4 的稀疏 source-row、level 34..44 无 holder 行、level <= 33 物化、source loss demote/dematerialize/recycle、MAX_LEVEL 回收、ACCESS 100 tick 已实现并有测试记录；functional D4/P1-P2 sparse 合同通过。D4 已关闭并有 115/115 单元测试、70/70 GameTest、客户端 autotest 证据；holder full status 驱动生命周期仍需后续验证。H3a/H3b view18 性能证据已补齐；Sodium/Iris 已通过游戏内初步验收，P3/P4 仍未完成。

### P2

- 覆盖层已完成：方块/方块实体/实体的内存迁移、section 网络更新包、随机刻/计划刻入口门控、section 光照状态更新。
- 覆盖层已完成：
  - `ColumnStore`：heightmap、structure starts/references、biomes、attachments 的只读容器。
  - `SectionStore` 独立持久化：方块/群系/方块实体/实体/tick/light/postprocessing/attachments。
  - 保存/卸载/关闭路径接入 `SectionStore`，`restoreAllSections` 整列恢复路径已移除。
  - `getSections()` 按 design 10.2 固定返回原版 dense 数组、dormant 空占位且不物化，已有 GameTest 覆盖。
  - section 级计划刻/流体刻数据的运行时生命周期（S3）。
  - section 级实体存储/加载/卸载的覆盖层生命周期（S4）：跨 section 移动、文件缺失/损坏、载具边界已覆盖。
  - section 光照数据与 `updateSectionStatus` 的运行时采集/恢复协同（S3）。
- **已完成到实现记录范围**：
  - D4 稀疏 source-row holder（design 4.4）：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；level 34..44 不创建 holder 行，level <= 33 的 source section 才物化；source ticket 消失后 demote/dematerialize 并回收；MAX_LEVEL 回收；ACCESS 100 tick 有界 lease；存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。
  - `SectionMap` 权威化；当前工作区未发现 `DormantSectionHolder`/read-through 符号。
- **仍需完成 / PASS WITH RISKS 后续项**：
  - view-movement/larger-distance/write-heavy 性能（当前仅 idle `viewDistance=3`：p50 2.758ms / p95 4.102ms / p99 5.756ms，rested holders=343/storeSections=343）、`computedPositions`、残留 `processUnloads` 重入、pinned-row 扫描成本和覆盖缺口；`design.md` 13/14 过期文本属 D4 范围外。
  - section 级 tick/entity/BE/light 由 `SectionHolder`/`FullSectionStatus` 驱动；当前仍部分依赖 column 容器/管理器。
  - design 7.1 的 column 天空光 + chunk-like block light 完整模型。
  - 真正 chunk-like 的 load-on-access、卸载/恢复时序和 neighbor/shape update 语义。
  - 设计级 section 生命周期验收；后续门禁见 `docs/d4-section-holder-table.md` 和 R3/R4。

## 2. 已完成覆盖层任务（S1-S5，历史拆分）

### S1：Section 数据模型与独立存储（覆盖层完成）

- `SectionData`、`SectionSerializer`、`SectionStorage`、`SectionStore`。
- 每 `SectionPos` 一个独立 gzip NBT 文件；只读写目标 section，不遍历总高度。
- 覆盖序列化往返、临时目录存储、空 section 删除；`SectionStorageGameTests` 通过。

### S2：ColumnStore 与运行时存储接入（覆盖层完成）

- `ColumnStore` 只读包装 vanilla column 元数据。
- `SectionRuntime` 在 chunk load/unload/save/server stop 接入 `SectionStore`。
- `ChunkMapMixin.save` 不再调用整列 `restoreAllSections`。

### S3：section tick 与 light 生命周期（覆盖层完成，设计级未完成）

- dematerialize/materialize 搬运 block/fluid scheduled ticks。
- 采集/恢复 block/sky light DataLayer；与 `updateSectionStatus` 配合。
- 计划刻暂停/恢复、光照 round-trip、随机刻只作用于 active section 已有测试。
- 仍主要依赖 column tick 容器，未实现 design 7.1 完整光照模型。

### S4：section 实体存储/加载/卸载（覆盖层完成，设计级未完成）

- 实体 NBT 进入 `SectionStore`，按 `SectionPos` 持久化。
- 覆盖提取/恢复幂等、文件缺失/损坏、`onChunkUnload` 清内存保留文件、载具/乘客不拆分。
- `SectionEntityBridge` 仍依赖 column 实体管理器，未由 holder full status 驱动。

### S5：P0/P1 收尾与 ensemble 自动化（覆盖层完成）

- `/maxy benchmark` 输出 1024 基线。
- `getSections()` dense 占位回归。
- `scripts/ensemble-test.ps1` 汇总构建/单测/GameTest/服务端冒烟；客户端与重启为 MANUAL。
- `SectionStatus` 生命周期最小表达：holder persisted status 只反映 LOADED/FULL，不伪造生成阶段。

## 3. D4 与 R1-R4 重构任务（D4 已关闭，最终审计 PASS WITH RISKS）

`docs/design.md` 4.3 已选定严格原版结构（方案 A），4.4 规定 D4 稀疏 source-row 结构；旧“严格原版 vs 轻量覆写对比”不再作为当前门禁。D4 按 `docs/d4-section-holder-table.md` 实现并关闭（见 `docs/d4-implementation-record.md`）；最终独立审计为 PASS WITH RISKS，functional sparse source-row 合同通过，H3a/H3b view18 性能证据已补齐，Sodium/Iris 已通过游戏内初步验收，P3/P4 仍未完成。旧 R1/R2 的 holder/level 部分由 D4 具体化；R3/R4 仍作为后续工作。

### D4：稀疏 section holder 表（已关闭；最终审计 PASS WITH RISKS）

- `SectionMap` 是唯一 holder 表，只有 source 位置创建 `SectionHolder` 行；`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；三套 holder 索引已移除。
- level 34..44 不创建 holder 行；level <= `FULL_SECTION_LEVEL`（33）且 column 已加载的 source section 才物化。
- source ticket 消失后 holder demote 到 `MAX_LEVEL + 1`、dematerialize 为空壳并回收；存在引用/生成 future 时保留行。存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。
- ACCESS 为 100 tick 有界 lease，真实访问刷新，不得永久 pin。
- 实现与测试见 `docs/d4-implementation-record.md`；最终审计见 `docs/d4-audit-report.md`（PASS WITH RISKS）。D4 已关闭，P3/P4 和 design 12 完整验收仍待后续。

### R1：SectionMap/SectionHolder/SectionDistanceManager 权威化（D4 已实现）

- `SectionMap`/`SectionHolder`/`SectionDistanceManager` 已成为 ticket、加载、full status 的唯一权威。
- `SectionRuntime.activeCounts`/`activeByChunk` 已降级为增量派生缓存，不再作为 holder/level 状态来源。
- `SectionHolder` 的 persisted status/full status 驱动 section 可见性、激活和卸载；最终独立审计为 PASS WITH RISKS，functional 行为已复核。
- 测试：3D ticket 传播、holder 提升/降级、load/unload、active 集合派生一致性；禁止用 `activeCounts` 作为状态断言。
- 对应 design 4.1/4.2/4.3/4.4。

### R2：删除 DormantSectionHolder/read-through 临时层（当前工作区未发现相关符号）

- `DormantSectionHolder` BitSet/read-through 符号已不在当前工作区；`LevelChunkBlockAccessMixin`/`ChunkAccessMixin` 走 `SectionMap.ensureSection`/load-on-access。
- 未加载 section 不再用“空气壳 + read-through”表达；需要数据时通过 `SectionMap.ensureSection(pos, FULL)` load-on-access。
- 保留 design 10.2：`getSections()` 返回原版大小 dense 数组，未加载位置空 `LevelChunkSection` 占位，不整列物化。
- 静态门禁：生产代码不得再出现 `DormantSectionHolder`、read-through 专用分支、`activeCounts`/`activeByChunk` 状态判断。
- 测试：无 holder 的 section 访问会 load-on-access；`getSections()` 空占位不物化；卸载后无残留 holder。最终独立审计未发现该层残留。

### R3：tick/entity/BE/light 由 full status 驱动

- `SectionTicks`、`SectionEntityBridge`、`ServerLevelMixin` 改为由 `SectionHolder`/`FullSectionStatus` 驱动，不再主要依赖 column 容器/管理器。
- 实体、方块实体、计划刻、随机刻、光照数据随 section 激活/休眠正确启停。
- 实现 design 7.1：column 天空光 + chunk-like block light，卸载移除/重载恢复，活动 section 变化触发 column 光照更新。
- 测试：entity/BE/tick/light 在 full status 边界的行为；卸载/重载无丢失/重复；同 tick 可见性。
- 对应 design 6/7.1/4.3。

### R4：设计验收与后续兼容验证

- D4 结构已由 design 4.3/4.4 决定，不再需要严格原版/轻量覆写模型对比；保留 Sodium/Iris 兼容、mod 兼容、性能、1024 高度确定性和实体/BE/tick/light 边界验收。
- 客户端按 design 9 评估两模式：Sodium/Iris air proxy（9.1）与 standalone sparse（9.2）；不得把 air proxy 当 standalone 验收。
- 建立 D4/R1-R4 测试层和“禁止旧结构”门禁；映射 design 12 逐条验收。
- 只有 D4 与后续 lifecycle 完成并删除临时路径后，才能声明 D4 或设计级 section 生命周期完成。

## 4. Ensemble 测试矩阵

| 层 | 命令/入口 | 覆盖 |
|---|---|---|
| L0 单元 | `gradlew test` | 契约、holder/map/distance/tracking/store/serializer；当前源码 115 个（2026-11-07 记录 115/115） |
| L1 GameTest | `gradlew runGameTestServer` | 维度、section 激活/物化/存储/实体/BE/tick/light/getSections dense 占位/load proof、D4 holder/level；当前源码 70 个（2026-11-08 记录 70/70；66/65 为历史），脚本动态统计 |
| L2 服务端 | `gradlew runServer` | 1024 维度实际加载、保存/停止无错误 |
| L3 客户端 | `scripts/ensemble-test.ps1` / `runClient` | quickPlay、`/maxy selftest`（最近记录 26/0，`9f27064`；D3/D4 后未重跑）、freecam、网络 section 更新；air proxy 模式 |
| L4 重启 | 脚本重启客户端/服务端 | section 存档、BE、实体、tick/light 持久化 |
| L5 负载 | `/maxy selftest` load proof + `/maxy sections status` | 多视图/forced chunk 下 maxPerColumn < sectionsCount |
| D4 | 新增/扩展 GameTest + JUnit | 稀疏 source-row：只有 source 建 holder、传播位置仅存紧凑 `levels`、BFS 止于 `FULL_SECTION_LEVEL`、34..44 无 holder 行、33 物化/34 dematerialize、source loss demote/dematerialize/recycle、MAX_LEVEL 回收、ACCESS 100 tick、strict-view gate、tick 不全量扫描、B1 重提取回归；D4 已实现，最终审计 PASS WITH RISKS |
| R1 | 新增/扩展 GameTest + JUnit | SectionMap/SectionHolder authority、ticket/full status、active 集合派生；禁止 activeCounts 作为状态来源 |
| R2 | 新增/扩展 GameTest + 静态门禁 | load-on-access、getSections dense 空占位不物化、无 DormantSectionHolder/read-through |
| R3 | 新增/扩展 GameTest | full status 驱动 entity/BE/tick/light、design 7.1 light、卸载/重载 |
| R4 | 性能/兼容测试 + 设计映射 | design 4.4 D4 证据、design 9 两模式、design 12 逐条验收 |

验收门槛（覆盖层 demo）：

- L0/L1/L2 全绿。
- L3 selftest `0 failed`，`maxPerColumn < sectionsCount`，无 DUMMY BE 警告。
- L4 重启后方块/BE/实体恢复，无重复/丢失。
- L5 `maxPerColumn < sectionsCount`，`guardHits` 可 >0。

以上门槛只证明覆盖层 demo 与 D4 关闭状态，不等于 design 12 或 P4 完成。D4 最终独立审计为 PASS WITH RISKS；性能证据已由 H3a/H3b view18 补齐，Sodium/Iris 已通过游戏内初步验收；后续 lifecycle 工作、P3/P4 和 design 4.3/4.4/7.1/9/10.2 的逐条映射仍需继续。
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.
