# MaxY P0-P2 收尾任务拆分与 Ensemble 测试计划

> **非规范/派生状态，目标以 `docs/design.md` 与 `docs/readme.txt` 为准。** 本文只记录任务拆分和当前证据，不构成设计目标或设计验收。

基线：`9f27064`。当前状态是“原版 column 骨架 + section 覆盖层”的可运行 demo；`docs/design.md` 4.3 的 section 生命周期模型尚未决定，因此 P0-P2 不能声明为设计级完成。本文不含 P3 3D 生成和 P4 完整客户端 section 缓存/垂直渲染的完成声明。

## 1. 当前缺口

### P0

- 契约、1024 维度、freecam、调试渲染、基础计时已完成。
- 已补：1024 benchmark 基线输出、`getSections()` dense 占位回归、ensemble 自动化入口。
- 仍属覆盖层验收，不代表 design 12 完整验收。

### P1

- `SectionHolder`/`SectionMap`/`SectionDistanceManager`/`SectionTrackingView` 只是骨架；实际激活状态由 `SectionRuntime.activeCounts`/`activeByChunk` 维护。
- section ticket/active 生命周期、强制加载、视图范围（chunk view distance）已在覆盖层工作。
- **未完成**：`SectionMap`/`SectionHolder`/`SectionDistanceManager` 权威化，holder full status 驱动生命周期，`SectionStatus` 的真实生命周期表达。见 R1。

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
- **未完成**：
  - `SectionMap` 权威化，`DormantSectionHolder` BitSet/read-through 删除。
  - section 级 tick/entity/BE/light 由 `SectionHolder`/`FullSectionStatus` 驱动；当前仍主要依赖 column 容器/管理器。
  - design 7.1 的 column 天空光 + chunk-like block light 完整模型。
  - 真正 chunk-like 的 load-on-access、卸载/恢复时序和 neighbor/shape update 语义。
  - 设计级 section 生命周期验收；见 R1-R4。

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

## 3. R1-R4 重构任务（未完成）

最终采用“严格原版结构”还是“轻量覆写框架”以 `docs/design.md` 4.3 的对比结论为准。以下按严格原版路径拆分；R1/R2 是删除当前临时兼容层的必要工作。

### R1：SectionMap/SectionHolder/SectionDistanceManager 权威化

- 让 `SectionMap`/`SectionHolder`/`SectionDistanceManager` 成为 ticket、加载、full status 的唯一权威。
- `SectionRuntime.activeCounts`/`activeByChunk` 降级为统计快照或删除，不再作为实际状态来源。
- `SectionHolder` 的 persisted status/full status 驱动 section 可见性、激活和卸载。
- 测试：3D ticket 传播、holder 提升/降级、load/unload、active 集合派生一致性；禁止用 `activeCounts` 作为状态断言。
- 对应 design 4.1/4.2/4.3。

### R2：删除 DormantSectionHolder/read-through 临时层

- 删除 `DormantSectionHolder` BitSet、`LevelChunkMixin`/`LevelChunkBlockAccessMixin`/`ChunkAccessMixin` 中的 read-through 语义。
- 未加载 section 不再用“空气壳 + read-through”表达；需要数据时通过 `SectionMap.ensureSection(pos, FULL)` load-on-access。
- 保留 design 10.2：`getSections()` 返回原版大小 dense 数组，未加载位置空 `LevelChunkSection` 占位，不整列物化。
- 静态门禁：生产代码不得再出现 `DormantSectionHolder`、read-through 专用分支、`activeCounts`/`activeByChunk` 状态判断。
- 测试：无 holder 的 section 访问会 load-on-access；`getSections()` 空占位不物化；卸载后无残留 holder。

### R3：tick/entity/BE/light 由 full status 驱动

- `SectionTicks`、`SectionEntityBridge`、`ServerLevelMixin` 改为由 `SectionHolder`/`FullSectionStatus` 驱动，不再主要依赖 column 容器/管理器。
- 实体、方块实体、计划刻、随机刻、光照数据随 section 激活/休眠正确启停。
- 实现 design 7.1：column 天空光 + chunk-like block light，卸载移除/重载恢复，活动 section 变化触发 column 光照更新。
- 测试：entity/BE/tick/light 在 full status 边界的行为；卸载/重载无丢失/重复；同 tick 可见性。
- 对应 design 6/7.1/4.3。

### R4：生命周期模型对比与验收门禁

- 按 design 4.3 对比严格原版 vs 轻量覆写：原版语义一致性、Sodium/Iris 兼容、mod 兼容、代码量/维护成本、加载/生成/tick/保存/网络成本、1024 高度确定性、实体/BE/tick/light 边界、失败回退策略。
- 客户端按 design 9 评估两模式：Sodium/Iris air proxy（9.1）与 standalone sparse（9.2）；不得把 air proxy 当 standalone 验收。
- 建立 R1-R4 测试层和“禁止旧结构”门禁；映射 design 12 逐条验收。
- 只有完成对比并删除临时路径后，才能声明设计级 section 生命周期完成。

## 4. Ensemble 测试矩阵

| 层 | 命令/入口 | 覆盖 |
|---|---|---|
| L0 单元 | `gradlew test` | 契约、holder/map/distance/tracking/store/serializer；当前 77 个 |
| L1 GameTest | `gradlew runGameTestServer` | 维度、section 激活/物化/存储/实体/BE/tick/light/getSections dense 占位/load proof；当前 40 个，脚本动态统计 |
| L2 服务端 | `gradlew runServer` | 1024 维度实际加载、保存/停止无错误 |
| L3 客户端 | `scripts/ensemble-test.ps1` / `runClient` | quickPlay、`/maxy selftest`（当前 26/0）、freecam、网络 section 更新；air proxy 模式 |
| L4 重启 | 脚本重启客户端/服务端 | section 存档、BE、实体、tick/light 持久化 |
| L5 负载 | `/maxy selftest` load proof + `/maxy sections status` | 多视图/forced chunk 下 maxPerColumn < sectionsCount |
| R1 | 新增/扩展 GameTest + JUnit | SectionMap/SectionHolder authority、ticket/full status、active 集合派生；禁止 activeCounts 作为状态来源 |
| R2 | 新增/扩展 GameTest + 静态门禁 | load-on-access、getSections dense 空占位不物化、无 DormantSectionHolder/read-through |
| R3 | 新增/扩展 GameTest | full status 驱动 entity/BE/tick/light、design 7.1 light、卸载/重载 |
| R4 | 对比矩阵 + 性能/兼容测试 | design 4.3 对比、design 9 两模式、design 12 逐条验收 |

验收门槛（覆盖层 demo）：

- L0/L1/L2 全绿。
- L3 selftest `0 failed`，`maxPerColumn < sectionsCount`，无 DUMMY BE 警告。
- L4 重启后方块/BE/实体恢复，无重复/丢失。
- L5 `maxPerColumn < sectionsCount`，`guardHits` 可 >0。

以上门槛只证明覆盖层 demo 可用，不等于 design 12 设计验收。设计验收需要 R1-R4 完成并映射 design 4.3/7.1/9/10.2 的结论。
