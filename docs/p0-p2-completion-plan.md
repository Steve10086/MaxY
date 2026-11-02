# MaxY P0-P2 收尾任务拆分与 Ensemble 测试计划

基线：`d9dafb0`。目标：补齐 `docs/design.md` 的 P0-P2，不含 P3 3D 生成和 P4 完整客户端 section 缓存/垂直渲染。

## 1. 当前缺口

### P0

- 契约、1024 维度、freecam、调试渲染、基础计时已完成。
- 缺：正式的 1024 基线数据；column facade 兼容点的明确回归；ensemble 自动化入口。

### P1

- SectionHolder/SectionMap/SectionDistanceManager/TrackingView 已完成。
- section ticket/active 生命周期、强制加载、视图范围（chunk view distance）已完成。
- 缺：`SectionStatus` 的真实生命周期表达仍很薄。column facade 已由 `ColumnStore` 承接只读视图；保存/加载已由 S2 接入独立 section 存储。

### P2

- 方块/方块实体/实体的内存迁移、section 网络更新包、随机刻/计划刻入口门控、section 光照状态更新已完成。
- 已完成：
  - `ColumnStore`：heightmap、structure starts/references、biomes、attachments 的只读容器。
  - `SectionStore` 独立持久化：方块/群系/方块实体/实体/tick/light/postprocessing/attachments。
  - 保存/卸载/关闭路径接入 `SectionStore`，`restoreAllSections` 整列恢复路径已移除。
  - `getSections()` 固定返回原版 dense 数组、dormant 空占位且不物化，已有 GameTest 覆盖。
- 已完成：
  - section 级计划刻/流体刻数据的运行时生命周期（S3）。
  - section 级实体存储/加载/卸载的完整生命周期（S4）：跨 section 移动、文件缺失/损坏、载具边界已覆盖。
  - section 光照数据与 `updateSectionStatus` 的运行时采集/恢复协同（S3）。
- 缺：无（P2 收尾完成）。

## 2. 子线程任务

### S1：Section 数据模型与独立存储（已完成）

文件：
- `com/maxy/section/store/SectionData.java`
- 新建 `com/maxy/section/store/SectionSerializer.java`
- 新建 `com/maxy/section/store/SectionStorage.java`
- `com/maxy/section/store/SectionStore.java`
- 新建 `com/maxy/gametest/SectionStorageGameTests.java`

内容：
- `SectionData` 增加：block ticks、fluid ticks、light layers、postprocessing、attachments（可先 NBT 容器）、dirty。
- `SectionSerializer`：用 `LevelChunkSection.write/read` 的 byte[] 保存方块/群系；NBT 保存 BE/entity/ticks/light/postprocessing/attachments。
- `SectionStorage`：按 SectionPos 独立文件（世界目录下 `maxy_sections/<dimension>/<x>/<z>/<y>.nbt`），只读写目标 section，不遍历总高度；原子写入。
- `SectionStore`：`load(pos)`、`save(pos)`、`saveDirty()`、`flush()`、`delete(pos)`；dirty 标记。
- 测试：section/方块/BE/entity/tick/light/postprocessing 序列化往返；临时目录存储往返；空 section 删除。

验收：
- 单 section 存储/加载不读取其他 section 文件。
- `SectionStorageGameTests` 通过。
- 不修改 `SectionRuntime`/保存路径（S2 接入）。

### S2：ColumnStore 与运行时存储接入（已完成）

文件：
- 新建 `com/maxy/section/store/ColumnStore.java`
- `com/maxy/section/SectionRuntime.java`
- `com/maxy/mixin/ChunkMapMixin.java`
- `com/maxy/mixin/ChunkAccessAccessor.java`（如需）
- `com/maxy/gametest/MaxYGameTests.java`

内容：
- `ColumnStore` 包装 `LevelChunk`，暴露 heightmap、structure starts/references、biomes、attachments；先保持 vanilla 为底层，不破坏原版语义。
- `SectionRuntime` 在 chunk load 时按 active section 从 `SectionStore.load`；在 dematerialize/unload 时 `save`；server stop 时 `flush`。
- 移除 `ChunkMapMixin.save` 的 `restoreAllSections` 整列恢复；保存时只 flush 该 column 的 dormant/dirty section。
- 保证保存/卸载路径不再为了持久化把整列 section 物化到 `LevelChunk`。
- 测试：GameTest 放置方块/BE/entity 后 dematerialize、flush、重新 load，断言恢复；重启持久化由 ensemble 脚本覆盖。

验收：
- 保存路径不再调用 `restoreAllSections` 全列恢复。
- GameTest 存储 round-trip 通过。
- 真实客户端 selftest 仍 0 failed。

### S3：section tick 与 light 生命周期（已完成）

文件：
- `SectionData`/`SectionSerializer`（与 S1 协作）
- `SectionRuntime`
- 新建 `SectionTicks`/`LevelSectionTicks`（如需要）
- `MaxYGameTests`

内容：
- dematerialize 时把该 section 的 block/fluid scheduled ticks 移入 SectionData；materialize 时恢复，保持触发时间/顺序。
- 采集/恢复 section 的 block/sky light DataLayer；与 `updateSectionStatus` 配合。
- 测试：计划刻暂停/恢复；光照数据 round-trip；随机刻只作用于 active section。

### S4：section 实体存储/加载/卸载（已完成）

文件：
- `SectionEntityBridge`
- `SectionRuntime`（实体分支）
- `SectionData`（无格式变更）
- 新建 `SectionEntityGameTests`

内容：
- 实体 NBT 进入 SectionStore，按 SectionPos 持久化；不再依赖 chunk unload 前的整列实体恢复。
- 提取/恢复路径补齐：
  - 提取成功即 `SectionData.markDirty()`，避免“非激活 section 提取后未写盘”。
  - dematerialize 不再要求 section 同时含方块；实体-only section 也会被提取。
  - `onChunkUnload` 保存后清理内存，文件保留。
  - 恢复前检查 `knownUuids` / `level.getEntity`，恢复成功从 SectionData 移除并标脏；重复 materialize 幂等。
  - 恢复时校验 NBT UUID 与 SectionData key 一致、实体位置仍属于目标 section；损坏 NBT 捕获后丢弃条目，不崩溃。
  - 文件缺失/损坏由 `SectionStorage` 捕获异常并视为空 section。
- 载具/乘客策略：含乘客的载具（`isVehicle()`）与乘客本身都不迁移，保持在原 section；恢复含 `Passengers` 的旧 NBT 时，若任一乘客已加载则跳过该载具条目，避免拆分/重复。
- 测试（`SectionEntityGameTests`）：
  - `entityCrossSectionMoveDoesNotDuplicate`：active→inactive 提取、inactive→active 恢复，UUID/名称唯一。
  - `entityPersistenceSurvivesStoreReload`：提取→写盘→清内存→磁盘 load→materialize；重复 materialize 不重复；缺失/损坏文件不崩溃。
  - `entityUnloadSaveClearsInMemoryWithoutLosingFile`：保存→`onChunkUnload` 清内存→文件仍可读→`onChunkLoad`+materialize 恢复。
  - `vehicleWithPassengerStaysInPlace`：载具+乘客在非激活 section 不被拆分提取。
- 测试使用反射调用 `SectionRuntime` 的私有 `updateView(UUID, long, int)` 以只激活单个 section；仅测试用途，生产路径不变。
- 验证：`compileJava`、`test`、`runGameTestServer`（31/31，含原 27 + 新增 4）、`build` 全绿。

### S5：P0/P1 收尾与 ensemble 自动化

文件：
- 新建 `ColumnStore`（与 S2 协调，避免冲突；可先只读骨架）
- `MaxYCommands`、`MaxYSelfTest`
- 新建 `scripts/ensemble-test.ps1`
- 新建 `docs/ensemble-test-plan.md`
- `MaxYGameTests`（仅新增基准/状态测试）

内容：
- `/maxy benchmark` 或 selftest 输出 1024 基线：active sections、maxPerColumn、lastTick、guardHits。
- column facade 回归：`getSections()` 固定返回 dense 数组，dormant 位置为空占位；保存/正常路径不物化。
- ensemble 脚本：构建→单测→GameTest→runServer 维度冒烟→runClient quickPlay→`/maxy selftest`→重启后持久化检查→汇总 PASS/FAIL；用户只看报告。
- `SectionStatus` 生命周期最小表达：holder persisted status 只反映 LOADED/FULL，不伪造生成阶段。

## 3. Ensemble 测试矩阵

| 层 | 命令/入口 | 覆盖 |
|---|---|---|
| L0 单元 | `gradlew test` | 契约、holder/map/distance/tracking/store/serializer |
| L1 GameTest | `gradlew runGameTestServer` | 维度、section 激活/物化/存储/实体/BE/tick/light/getSections dense 占位/load proof |
| L2 服务端 | `gradlew runServer` | 1024 维度实际加载、保存/停止无错误 |
| L3 客户端 | `scripts/ensemble-test.ps1` / `runClient` | quickPlay、`/maxy selftest`、freecam、网络 section 更新 |
| L4 重启 | 脚本重启客户端/服务端 | section 存档、BE、实体、tick/light 持久化 |
| L5 负载 | `/maxy selftest` load proof + `/maxy sections status` | 多视图/forced chunk 下 maxPerColumn < sectionsCount |

验收门槛：
- L0/L1/L2 全绿。
- L3 selftest `0 failed`，`maxPerColumn < sectionsCount`，无 DUMMY BE 警告。
- L4 重启后方块/BE/实体恢复，无重复/丢失。
- L5 `maxPerColumn < sectionsCount`，`guardHits` 可 >0。
